# Copyright (c) 2025 Airbyte, Inc., all rights reserved.

import json
import logging
from pathlib import Path
from typing import Any, Dict, List

import pytest
import requests
import yaml
from airbyte_protocol_dataclasses.models import AirbyteStream, ConfiguredAirbyteCatalog, ConfiguredAirbyteStream, DestinationSyncMode
from airbyte_protocol_dataclasses.models import Status as ConnectionStatus
from components import LinkedInAdsErrorHandler
from requests.exceptions import InvalidURL

from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.sources.declarative.requesters.error_handlers.backoff_strategies.exponential_backoff_strategy import (
    ExponentialBackoffStrategy,
)
from airbyte_cdk.sources.declarative.requesters.error_handlers.default_error_handler import DefaultErrorHandler
from airbyte_cdk.sources.declarative.requesters.error_handlers.http_response_filter import ResponseAction
from airbyte_cdk.sources.streams import Stream
from airbyte_cdk.sources.streams.http.error_handlers.http_status_error_handler import HttpStatusErrorHandler
from airbyte_cdk.sources.streams.http.requests_native_auth import TokenAuthenticator
from airbyte_cdk.sources.types import Record, StreamSlice
from airbyte_cdk.utils.traced_exception import AirbyteTracedException
from unit_tests.utils import run_read

from .conftest import _YAML_FILE_PATH, find_stream, get_source, load_json_file


logger = logging.getLogger("airbyte")


LINKEDIN_VERSION_API = 202404
EXPECTED_LINKEDIN_VERSION = "202609"

TEST_OAUTH_CONFIG: dict = {
    "start_date": "2021-08-01",
    "account_ids": [],
    "credentials": {
        "auth_method": "oAuth2.0",
        "client_id": "client_id",
        "client_secret": "client_secret",
        "refresh_token": "refresh_token",
    },
}

TEST_CONFIG: dict = {
    "start_date": "2021-01-01",
    "end_date": "2021-02-01",
    "account_ids": [1, 2],
    "credentials": {
        "auth_method": "access_token",
        "access_token": "access_token",
        "authenticator": TokenAuthenticator(token="123"),
    },
}

TEST_CONFIG_DUPLICATE_CUSTOM_AD_ANALYTICS_REPORTS: dict = {
    "start_date": "2021-01-01",
    "account_ids": [],
    "credentials": {
        "auth_method": "oAuth2.0",
        "client_id": "client_id",
        "client_secret": "client_secret",
        "refresh_token": "refresh_token",
    },
    "ad_analytics_reports": [
        {"name": "ShareAdByMonth", "pivot_by": "COMPANY", "time_granularity": "MONTHLY"},
        {"name": "ShareAdByMonth", "pivot_by": "COMPANY", "time_granularity": "MONTHLY"},
    ],
}


class TestAllStreams:
    @staticmethod
    def _mock_initialize_cache_for_parent_streams(stream_configs: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
        parent_streams = set()

        def update_with_cache_parent_configs(parent_configs: list[dict[str, Any]]) -> None:
            for parent_config in parent_configs:
                parent_streams.add(parent_config["stream"]["name"])
                parent_config["stream"]["retriever"]["requester"]["use_cache"] = False

        for stream_config in stream_configs:
            if stream_config.get("incremental_sync", {}).get("parent_stream"):
                parent_streams.add(stream_config["incremental_sync"]["parent_stream"]["name"])
                stream_config["incremental_sync"]["parent_stream"]["retriever"]["requester"]["use_cache"] = False

            elif stream_config.get("retriever", {}).get("partition_router", {}):
                partition_router = stream_config["retriever"]["partition_router"]

                if isinstance(partition_router, dict):
                    underlying_router = partition_router.get("underlying_partition_router", partition_router)
                    if underlying_router.get("parent_stream_configs"):
                        update_with_cache_parent_configs(underlying_router["parent_stream_configs"])
                elif isinstance(partition_router, list):
                    for router in partition_router:
                        if router.get("parent_stream_configs"):
                            update_with_cache_parent_configs(router["parent_stream_configs"])

        for stream_config in stream_configs:
            if stream_config["name"] in parent_streams:
                stream_config["retriever"]["requester"]["use_cache"] = False

        return stream_configs

    @pytest.mark.parametrize("error_code", [429, 500, 503])
    def test_should_retry_on_error(self, error_code, requests_mock, mocker):
        mocker.patch.object(
            ConcurrentDeclarativeSource, "_initialize_cache_for_parent_streams", side_effect=self._mock_initialize_cache_for_parent_streams
        )
        mocker.patch("time.sleep", lambda x: None)
        stream = find_stream("accounts", TEST_CONFIG)
        requests_mock.register_uri(
            "GET", "https://api.linkedin.com/rest/adAccounts", [{"status_code": error_code, "json": {"elements": []}}]
        )
        stream._stream_partition_generator._partition_factory._retriever.requester.exit_on_rate_limit = True
        with pytest.raises(AirbyteTracedException):
            list(run_read(stream))

    def test_manifest_instantiates_error_handlers_for_all_streams(self):
        """Verify accounts uses the stock handler and other streams retain the custom handler."""
        config = {
            **TEST_CONFIG,
            "ad_analytics_reports": [{"name": "ShareAdByMonth", "pivot_by": "COMPANY", "time_granularity": "MONTHLY"}],
        }
        streams = get_source(config).streams(config=config)

        assert {stream.name for stream in streams} >= {"ad_campaign_analytics", "creatives"}
        for stream in streams:
            requester = stream._stream_partition_generator._partition_factory._retriever.requester
            error_handler = requester.error_handler
            http_error_handler = requester._http_client._error_handler

            assert http_error_handler is not None
            if stream.name == "accounts":
                assert type(error_handler) is DefaultErrorHandler
                assert type(http_error_handler) is DefaultErrorHandler
            else:
                assert type(http_error_handler) not in (HttpStatusErrorHandler, DefaultErrorHandler)
                assert isinstance(error_handler, LinkedInAdsErrorHandler)

            assert any(
                isinstance(strategy, ExponentialBackoffStrategy) and float(strategy.factor) == 5
                for strategy in error_handler.backoff_strategies
            )

    def test_all_streams_send_expected_linkedin_version_header(self):
        """Verify every stream sends the pinned LinkedIn API version header."""
        config = {
            **TEST_CONFIG,
            "ad_analytics_reports": [{"name": "ShareAdByMonth", "pivot_by": "COMPANY", "time_granularity": "MONTHLY"}],
        }
        streams = get_source(config).streams(config=config)

        assert {stream.name for stream in streams} >= {"ad_campaign_analytics", "creatives", "custom_ShareAdByMonth"}
        for stream in streams:
            requester = stream._stream_partition_generator._partition_factory._retriever.requester
            headers = requester.get_request_headers(
                stream_state={}, stream_slice=StreamSlice(partition={}, cursor_slice={}), next_page_token=None
            )
            header_lookup = {key.lower(): value for key, value in headers.items()}
            assert str(header_lookup.get("linkedin-version")) == EXPECTED_LINKEDIN_VERSION, stream.name

    def test_manifest_pins_single_linkedin_version(self):
        """Verify every Linkedin-Version header in the manifest, including internal streams, uses the same version."""
        manifest = yaml.safe_load(_YAML_FILE_PATH.read_text())

        def collect_linkedin_version_values(node):
            values = []
            if isinstance(node, dict):
                for key, value in node.items():
                    if isinstance(key, str) and key.lower() == "linkedin-version":
                        values.append(value)
                    else:
                        values.extend(collect_linkedin_version_values(value))
            elif isinstance(node, list):
                for item in node:
                    values.extend(collect_linkedin_version_values(item))
            return values

        versions = collect_linkedin_version_values(manifest)
        assert len(versions) >= 23
        assert set(versions) == {EXPECTED_LINKEDIN_VERSION}

    @pytest.mark.parametrize(
        "status_code, action, failure_type",
        [
            (200, ResponseAction.SUCCESS, None),
            (400, ResponseAction.FAIL, FailureType.system_error),
            (401, ResponseAction.FAIL, FailureType.config_error),
            (403, ResponseAction.FAIL, FailureType.config_error),
            (404, ResponseAction.FAIL, FailureType.system_error),
            (410, ResponseAction.RETRY, FailureType.system_error),
            (429, ResponseAction.RATE_LIMITED, FailureType.transient_error),
            (500, ResponseAction.RETRY, FailureType.transient_error),
            (502, ResponseAction.RETRY, FailureType.transient_error),
            (503, ResponseAction.RETRY, FailureType.transient_error),
        ],
    )
    def test_creatives_error_handler_maps_http_responses(
        self, status_code: int, action: ResponseAction, failure_type: FailureType | None
    ) -> None:
        stream = find_stream("creatives", TEST_CONFIG)
        requester = stream._stream_partition_generator._partition_factory._retriever.requester
        response = requests.Response()
        response.status_code = status_code
        response._content = b"{}"

        resolution = requester.error_handler.interpret_response(response)

        assert resolution.response_action == action
        assert resolution.failure_type == failure_type

    @pytest.mark.parametrize(
        "message, expected_message",
        [
            ("Rate limit exceeded for LinkedIn API.", "HTTP Status Code: 429. Error: Too many requests."),
            (
                "The data request limit has been exceeded. More than 45 million metric values were requested in a 5-minute window.",
                "LinkedIn Ads metric-value rate limit is exceeded.",
            ),
        ],
        ids=["generic", "data-volume"],
    )
    def test_creatives_error_handler_rate_limit_messages(self, message: str, expected_message: str) -> None:
        stream = find_stream("creatives", TEST_CONFIG)
        requester = stream._stream_partition_generator._partition_factory._retriever.requester
        response = requests.Response()
        response.status_code = 429
        response._content = json.dumps({"message": message}).encode()

        resolution = requester.error_handler.interpret_response(response)

        assert resolution.response_action == ResponseAction.RATE_LIMITED
        assert resolution.failure_type == FailureType.transient_error
        assert resolution.error_message == expected_message

    def test_creatives_error_handler_invalid_url(self) -> None:
        stream = find_stream("creatives", TEST_CONFIG)
        requester = stream._stream_partition_generator._partition_factory._retriever.requester

        resolution = requester.error_handler.interpret_response(InvalidURL("Invalid URL"))

        assert resolution.response_action == ResponseAction.RETRY
        assert resolution.failure_type == FailureType.transient_error
        assert resolution.error_message == "source-linkedin-ads has faced a temporary DNS resolution issue. Retrying..."

    def test_creatives_error_handler_retry_configuration(self) -> None:
        stream = find_stream("creatives", TEST_CONFIG)
        requester = stream._stream_partition_generator._partition_factory._retriever.requester
        error_handler = requester.error_handler

        assert isinstance(error_handler, LinkedInAdsErrorHandler)
        assert error_handler.max_retries == 5
        assert error_handler.max_time == 600
        assert len(error_handler.backoff_strategies) == 1
        strategy = error_handler.backoff_strategies[0]
        assert isinstance(strategy, ExponentialBackoffStrategy)
        assert float(strategy.factor) == 5
        assert strategy.backoff_time(None, attempt_count=1) == 10

    def test_ad_analytics_error_handler_configuration(self):
        manifest_path = Path(__file__).parent.parent / "manifest.yaml"
        manifest = yaml.safe_load(manifest_path.read_text())
        analytics_error_handler = manifest["definitions"]["ad_analytics_error_handler"]
        expected_error_handler = {
            "type": "CustomErrorHandler",
            "class_name": "source_declarative_manifest.components.LinkedInAdsErrorHandler",
            "max_retries": 5,
            "max_time": 1800,
            "backoff_strategies": [
                {
                    "type": "CustomBackoffStrategy",
                    "class_name": "source_declarative_manifest.components.LinkedInAdsDataVolumeBackoffStrategy",
                },
                {"type": "ExponentialBackoffStrategy", "factor": 5},
            ],
        }

        assert analytics_error_handler == expected_error_handler
        assert manifest["definitions"]["custom_report_error_handler"] == expected_error_handler

        analytics_requesters = [
            stream["retriever"]["requester"]
            for stream in manifest["definitions"]["streams"].values()
            if stream.get("retriever", {}).get("requester", {}).get("path") == "adAnalytics"
        ]
        assert analytics_requesters
        assert all(
            requester.get("error_handler") == {"$ref": "#/definitions/ad_analytics_error_handler"}
            or requester.get("error_handler") == {"$ref": "#/definitions/custom_report_error_handler"}
            for requester in analytics_requesters
        )

    def test_member_demographic_analytics_configuration(self):
        manifest_path = Path(__file__).parent.parent / "manifest.yaml"
        streams = yaml.safe_load(manifest_path.read_text())["definitions"]["streams"]
        member_streams = {
            "ad_member_company_analytics": "MEMBER_COMPANY",
            "ad_member_company_size_analytics": "MEMBER_COMPANY_SIZE",
            "ad_member_country_analytics": "MEMBER_COUNTRY_V2",
            "ad_member_industry_analytics": "MEMBER_INDUSTRY",
            "ad_member_job_function_analytics": "MEMBER_JOB_FUNCTION",
            "ad_member_job_title_analytics": "MEMBER_JOB_TITLE",
            "ad_member_region_analytics": "MEMBER_REGION_V2",
            "ad_member_seniority_analytics": "MEMBER_SENIORITY",
        }

        for stream_name, pivot in member_streams.items():
            stream = streams[stream_name]
            request_parameters = stream["retriever"]["requester"]["request_parameters"]
            partition_router = stream["retriever"]["partition_router"]
            sponsored_campaign = stream["transformations"][0]["fields"][0]

            assert request_parameters["q"] == "analytics"
            assert request_parameters["pivot"] == f"(value:{pivot})"
            assert "pivots" not in request_parameters
            assert request_parameters["campaigns"] == ("List(urn%3Ali%3AsponsoredCampaign%3A{{ stream_partition.get('campaign_id') }})")
            assert partition_router["type"] == "SubstreamPartitionRouter"
            assert partition_router["parent_stream_configs"][0]["stream"] == {"$ref": "#/definitions/streams/campaigns"}
            assert sponsored_campaign["value"] == "{{ stream_partition.get('campaign_id') }}"

    def test_batched_analytics_response_limit_configuration(self):
        manifest_path = Path(__file__).parent.parent / "manifest.yaml"
        streams = yaml.safe_load(manifest_path.read_text())["definitions"]["streams"]
        batched_stream_names = [
            "ad_campaign_analytics",
            "ad_creative_analytics",
            "ad_impression_device_analytics",
        ]

        assert streams["ad_campaign_analytics"]["incremental_sync"]["step"] == "P30D"
        assert streams["ad_creative_analytics"]["incremental_sync"]["step"] == "P30D"
        assert streams["ad_impression_device_analytics"]["incremental_sync"]["step"] == "P30D"
        assert all(streams[stream_name]["incremental_sync"]["global_substream_cursor"] is True for stream_name in batched_stream_names)
        assert all(streams[stream_name]["retriever"]["paginator"]["type"] == "NoPagination" for stream_name in batched_stream_names)
        assert all(
            streams[stream_name]["retriever"]["partition_router"]["type"] == "GroupingPartitionRouter"
            for stream_name in batched_stream_names
        )
        assert all(streams[stream_name]["retriever"]["partition_router"]["group_size"] == 50 for stream_name in batched_stream_names)
        assert streams["ad_impression_device_analytics"]["primary_key"] == [
            "string_of_pivot_values",
            "end_date",
            "sponsoredCampaign",
        ]
        assert streams["ad_impression_device_analytics"]["retriever"]["record_selector"]["extractor"][
            "transform_campaign_statistics_pivots"
        ]
        assert all(
            "transform_campaign_statistics_pivots" not in streams[stream_name]["retriever"]["record_selector"].get("extractor", {})
            for stream_name in streams
            if stream_name != "ad_impression_device_analytics"
        )

    def test_custom_streams(self, requests_mock):
        config = {"ad_analytics_reports": [{"name": "ShareAdByMonth", "pivot_by": "COMPANY", "time_granularity": "MONTHLY"}], **TEST_CONFIG}
        streams = get_source(config).streams(config=config)
        custom_streams = [stream for stream in streams if "custom_" in stream.name]

        assert len(custom_streams) == 1

        custom_stream = custom_streams[0]
        requests_mock.get("https://api.linkedin.com/rest/adAccounts", json={"elements": [{"id": 1}]})
        requests_mock.get(
            "https://api.linkedin.com/rest/adAccounts/1/adCampaigns?q=search&search=(status:(values:List(ACTIVE,PAUSED,ARCHIVED,"
            "COMPLETED,CANCELED,DRAFT,PENDING_DELETION,REMOVED)))",
            json={"elements": [{"id": 1111, "lastModified": "2021-01-15"}]},
        )
        requests_mock.get(
            "https://api.linkedin.com/rest/adAnalytics?q=analytics&pivot=(value:COMPANY)&timeGranularity=(value:MONTHLY)&campaigns=List("
            "urn%3Ali%3AsponsoredCampaign%3A1111)&dateRange=(start:(year:2021,month:1,day:1),end:(year:2021,month:1,day:31))",
            [
                {"json": load_json_file("responses/ad_member_country_analytics/response_1.json")},
                {"json": load_json_file("responses/ad_member_country_analytics/response_2.json")},
                {"json": load_json_file("responses/ad_member_country_analytics/response_3.json")},
            ],
        )

        partitions = iter(custom_stream.generate_partitions())
        partition_1 = next(partitions)
        records = list(partition_1.read())

        assert len(records) == 2

    @pytest.mark.parametrize(
        "stream_name, expected",
        [
            ("accounts", "adAccounts"),
            ("account_users", "adAccountUsers"),
            ("campaign_groups", "adAccounts/{{stream_slice.get('account_id')}}/adCampaignGroups"),
            ("campaigns", "adAccounts/{{stream_slice.get('account_id')}}/adCampaigns"),
            ("creatives", "adAccounts/{{stream_slice.get('account_id')}}/creatives"),
            ("ad_campaign_analytics", "adAnalytics"),
            ("ad_creative_analytics", "adAnalytics"),
        ],
        ids=[
            "Accounts",
            "AccountUsers",
            "CampaignGroups",
            "Campaigns",
            "Creatives",
            "AdCampaignAnalytics",
            "AdCreativeAnalytics",
        ],
    )
    def test_path(self, stream_name, expected):
        stream = find_stream(stream_name, config=TEST_CONFIG)
        result = stream._stream_partition_generator._partition_factory._retriever.requester.path
        assert result == expected

    @pytest.mark.parametrize(
        ("status_code", "expected_connection_status", "error_msg"),
        (
            (
                400,
                ConnectionStatus.FAILED,
                "Stream accounts is not available: HTTP Status Code: 400. Error: Bad request. Please check your request parameters.",
            ),
            (
                403,
                ConnectionStatus.FAILED,
                "LinkedIn ad account access is denied. Re-authenticate with the r_ads scope and ensure the authorized member has access to the ad account.",
            ),
            (200, ConnectionStatus.SUCCEEDED, None),
        ),
    )
    def test_check_connection(self, requests_mock, status_code, expected_connection_status, error_msg, mocker):
        mocker.patch.object(
            ConcurrentDeclarativeSource, "_initialize_cache_for_parent_streams", side_effect=self._mock_initialize_cache_for_parent_streams
        )
        mocker.patch("time.sleep", lambda x: None)
        json = {"elements": [{"data": []}] * 500} if 200 >= status_code < 300 else {}
        requests_mock.register_uri(
            "GET",
            "https://api.linkedin.com/rest/adAccounts?q=search&pageSize=500",
            status_code=status_code,
            json=json,
        )
        connection_status = get_source(config=TEST_CONFIG).check(logger=logger, config=TEST_CONFIG)
        assert connection_status.status is expected_connection_status

        if error_msg:
            assert error_msg in connection_status.message


class TestLinkedinAdsStream:
    @pytest.fixture
    def accounts_stream(self) -> Stream:
        return find_stream("accounts", TEST_CONFIG)

    @pytest.fixture
    def accounts_stream_url(self, accounts_stream) -> str:
        return f"{accounts_stream._stream_partition_generator._partition_factory._retriever.requester.url_base}/{accounts_stream._stream_partition_generator._partition_factory._retriever.requester.path}"

    @pytest.mark.parametrize(
        "response_json, expected",
        (
            ({"elements": []}, None),
            (
                {"elements": [{"data": []}] * 500, "metadata": {"nextPageToken": "next_page_token"}, "paging": {"start": 0, "total": 600}},
                {"next_page_token": "next_page_token"},
            ),
        ),
    )
    def test_next_page_token(self, requests_mock, accounts_stream, accounts_stream_url, response_json, expected):
        """
        Test `_next_page_token` in `SimpleRetriever`.

        After reviewing `SimpleRetriever._next_page_token()`, I realized that `last_page_size`,
        `last_record`, and `last_page_token_value` are internal state variables that must be
        manually set or passed. Initially, I tried setting them manually within the state,
        but the tests still failed with:
        `TypeError: SimpleRetriever._next_page_token() missing 3 required positional arguments:
        'last_page_size', 'last_record', and 'last_page_token_value'`.

        To resolve this, I manually set and passed these variables as arguments to
        `_next_page_token`, which got the tests to pass, as shown here.
        """
        requests_mock.get(accounts_stream_url, json=response_json)
        test_response = requests.get(accounts_stream_url)

        last_page_size = len(response_json.get("elements", []))
        last_record = response_json.get("elements", [])[-1] if response_json.get("elements") else None
        last_page_token_value = None

        result = accounts_stream._stream_partition_generator._partition_factory._retriever._next_page_token(
            test_response, last_page_size, last_record, last_page_token_value
        )
        assert expected == result

    def test_ad_campaign_analytics_stream(self, requests_mock):
        # Test the built-in ad_campaign_analytics stream with mocked responses
        config = {**TEST_CONFIG}

        catalog = ConfiguredAirbyteCatalog(
            streams=[
                ConfiguredAirbyteStream(
                    stream=AirbyteStream(
                        name="ad_campaign_analytics",
                        json_schema={
                            "type": "object",
                            "properties": {
                                "id": {"type": ["null", "string"]},
                                "clicks": {"type": ["null", "number"]},
                                "impressions": {"type": ["null", "number"]},
                                "sponsoredCampaign": {"type": ["null", "number"]},
                            },
                        },
                        supported_sync_modes=[SyncMode.full_refresh],
                    ),
                    sync_mode=SyncMode.full_refresh,
                    destination_sync_mode=DestinationSyncMode.overwrite,
                )
            ]
        )

        expected_records = [
            Record(
                stream_name="ad_campaign_analytics",
                data={
                    "clicks": 100.0,
                    "impressions": 19090.0,
                    "pivotValues": ["urn:li:sponsoredCampaign:1111"],
                    "costInUsd": 209.449,
                    "start_date": "2023-01-02",
                    "end_date": "2023-01-02",
                    "string_of_pivot_values": "urn:li:sponsoredCampaign:1111",
                    "sponsoredCampaign": "1111",
                    "pivot": "CAMPAIGN",
                },
                associated_slice=StreamSlice(
                    cursor_slice={"end_time": "2021-01-31", "start_time": "2021-01-01"},
                    partition={"campaign_id": "urn%3Ali%3AsponsoredCampaign%3A1111", "parent_slice": {"account_id": 1, "parent_slice": {}}},
                    extra_fields={"query_properties": ["dateRange", "pivotValues", "clicks", "impressions"]},
                ),
            ),
            Record(
                stream_name="ad_campaign_analytics",
                data={
                    "clicks": 408.0,
                    "impressions": 20210.0,
                    "pivotValues": ["urn:li:sponsoredCampaign:1111"],
                    "costInUsd": 509.98,
                    "start_date": "2023-01-03",
                    "end_date": "2023-01-03",
                    "string_of_pivot_values": "urn:li:sponsoredCampaign:1111",
                    "sponsoredCampaign": "1111",
                    "pivot": "CAMPAIGN",
                },
                associated_slice=StreamSlice(
                    cursor_slice={"end_time": "2021-01-31", "start_time": "2021-01-01"},
                    partition={"campaign_id": "urn%3Ali%3AsponsoredCampaign%3A1111", "parent_slice": {"account_id": 1, "parent_slice": {}}},
                    extra_fields={"query_properties": ["dateRange", "pivotValues", "clicks", "impressions"]},
                ),
            ),
        ]

        streams = get_source(config=config, catalog=catalog).streams(config=config)
        ad_campaign_analytics_streams = [stream for stream in streams if stream.name == "ad_campaign_analytics"]

        assert len(ad_campaign_analytics_streams) == 1

        ad_campaign_analytics_stream = ad_campaign_analytics_streams[0]
        requests_mock.get("https://api.linkedin.com/rest/adAccounts", json={"elements": [{"id": 1}]})
        requests_mock.get(
            "https://api.linkedin.com/rest/adAccounts/1/adCampaigns?q=search&search=(status:(values:List(ACTIVE,PAUSED,ARCHIVED,"
            "COMPLETED,CANCELED,DRAFT,PENDING_DELETION,REMOVED)))",
            json={"elements": [{"id": 1111, "lastModified": "2021-01-15"}]},
        )
        requests_mock.get(
            "https://api.linkedin.com/rest/adAnalytics?q=analytics&campaigns=List(urn%3Ali%3AsponsoredCampaign%3A1111)&dateRange=(start:(year:2021,month:1,day:1),end:(year:2021,month:1,day:31))&fields=dateRange,pivotValues,clicks,impressions",
            [
                {"json": load_json_file("responses/ad_campaign_analytics/response_1.json")},
                {"json": load_json_file("responses/ad_campaign_analytics/response_2.json")},
                {"json": load_json_file("responses/ad_campaign_analytics/response_3.json")},
            ],
        )

        partitions = iter(ad_campaign_analytics_stream.generate_partitions())
        partition_1 = next(partitions)
        records = list(partition_1.read())

        assert len(records) == 2
        assert records == expected_records

    @pytest.mark.parametrize(
        (
            "stream_name",
            "query",
            "parent_path",
            "parent_records",
            "facet",
            "partition_field",
            "partition_values",
            "encoded_urns",
            "pivot_values",
            "expected_data",
        ),
        [
            pytest.param(
                "ad_campaign_analytics",
                "q=analytics&pivot=(value:CAMPAIGN)",
                "adCampaigns",
                [
                    {"id": 1111, "lastModified": "2021-01-15"},
                    {"id": 2222, "lastModified": "2021-01-16"},
                ],
                "campaigns",
                "campaign_id",
                [1111, 2222],
                "urn%3Ali%3AsponsoredCampaign%3A1111,urn%3Ali%3AsponsoredCampaign%3A2222",
                ["urn:li:sponsoredCampaign:1111"],
                {
                    "sponsoredCampaign": "1111",
                    "pivot": "CAMPAIGN",
                    "string_of_pivot_values": "urn:li:sponsoredCampaign:1111",
                },
                id="campaign_analytics",
            ),
            pytest.param(
                "ad_creative_analytics",
                "q=analytics&pivot=(value:CREATIVE)",
                "creatives",
                [
                    {"id": "urn:li:sponsoredCreative:1111", "lastModifiedAt": 1610668800000},
                    {"id": "urn:li:sponsoredCreative:2222", "lastModifiedAt": 1610755200000},
                ],
                "creatives",
                "creative_id",
                ["urn:li:sponsoredCreative:1111", "urn:li:sponsoredCreative:2222"],
                "urn%3Ali%3AsponsoredCreative%3A1111,urn%3Ali%3AsponsoredCreative%3A2222",
                ["urn:li:sponsoredCreative:2222"],
                {
                    "sponsoredCreative": "2222",
                    "pivot": "CREATIVE",
                    "string_of_pivot_values": "urn:li:sponsoredCreative:2222",
                },
                id="creative_analytics",
            ),
            pytest.param(
                "ad_impression_device_analytics",
                "q=statistics&pivots=List(CAMPAIGN,IMPRESSION_DEVICE_TYPE)",
                "adCampaigns",
                [
                    {"id": 1111, "lastModified": "2021-01-15"},
                    {"id": 2222, "lastModified": "2021-01-16"},
                ],
                "campaigns",
                "campaign_id",
                [1111, 2222],
                "urn%3Ali%3AsponsoredCampaign%3A1111,urn%3Ali%3AsponsoredCampaign%3A2222",
                ["urn:li:sponsoredCampaign:1111", "CONNECTED_TV"],
                {
                    "sponsoredCampaign": "1111",
                    "pivot": "IMPRESSION_DEVICE_TYPE",
                    "string_of_pivot_values": "CONNECTED_TV",
                },
                id="impression_device_statistics",
            ),
        ],
    )
    def test_analytics_streams_batch_campaign_partitions(
        self,
        requests_mock,
        stream_name,
        query,
        parent_path,
        parent_records,
        facet,
        partition_field,
        partition_values,
        encoded_urns,
        pivot_values,
        expected_data,
    ):
        config = {**TEST_CONFIG}
        stream = find_stream(stream_name, config)

        requests_mock.get("https://api.linkedin.com/rest/adAccounts", json={"elements": [{"id": 1}]})
        requests_mock.get(
            f"https://api.linkedin.com/rest/adAccounts/1/{parent_path}",
            complete_qs=False,
            json={"elements": parent_records},
        )
        requests_mock.get(
            "https://api.linkedin.com/rest/adAnalytics?"
            f"{query}&timeGranularity=(value:DAILY)&{facet}=List({encoded_urns})&"
            "dateRange=(start:(year:2021,month:1,day:1),end:(year:2021,month:1,day:31))",
            complete_qs=False,
            json={
                "elements": [
                    {
                        "clicks": 100,
                        "impressions": 19090,
                        "pivotValues": pivot_values,
                        "dateRange": {
                            "start": {"month": 1, "day": 2, "year": 2023},
                            "end": {"month": 1, "day": 2, "year": 2023},
                        },
                    }
                ]
            },
        )

        partition = next(iter(stream.generate_partitions()))
        records = list(partition.read())

        assert partition.to_slice()[partition_field] == partition_values
        assert len(records) == 1
        for field, value in expected_data.items():
            assert records[0].data[field] == value
