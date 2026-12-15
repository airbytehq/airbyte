#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import logging
from pathlib import Path
from unittest.mock import patch
from urllib.parse import parse_qs, urlparse

import pytest
import requests_mock as rm
import yaml
from source_facebook_pages.source import SourceFacebookPages

from airbyte_cdk.models import (
    AirbyteStream,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    FailureType,
    SyncMode,
)
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read


CONFIG = {"page_id": "1", "access_token": "token"}
ACCESS_TOKEN_URL = "https://graph.facebook.com/1?fields=access_token&access_token=token"
PAGE_URL = "https://graph.facebook.com/v26.0/1"
FEED_URL = "https://graph.facebook.com/v26.0/1/feed"
REELS_URL = "https://graph.facebook.com/v26.0/1/video_reels"
MANIFEST_PATH = Path(__file__).parents[1] / "source_facebook_pages" / "manifest.yaml"


def _make_catalog(stream_name, selected_fields):
    return ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(
                    name=stream_name,
                    json_schema={
                        "type": "object",
                        "properties": {field: {"type": ["string", "null"]} for field in selected_fields},
                    },
                    supported_sync_modes=[SyncMode.full_refresh],
                ),
                sync_mode=SyncMode.full_refresh,
                destination_sync_mode=DestinationSyncMode.overwrite,
            )
        ]
    )


def _get_fields_from_request(request_history, target_url_path):
    for req in request_history:
        parsed = urlparse(req.url)
        if parsed.path == target_url_path:
            params = parse_qs(parsed.query)
            if "fields" in params:
                return params["fields"][0]
    return None


def read_from_stream(config, stream: str, sync_mode, expecting_exception: bool = False) -> EntrypointOutput:
    catalog = CatalogBuilder().with_stream(stream, sync_mode).build()
    return read(SourceFacebookPages(catalog=catalog, config=config), config, catalog, expecting_exception=expecting_exception)


@pytest.mark.parametrize(
    "stream_name,selected_fields,mock_url,mock_response,url_path",
    [
        pytest.param(
            "page",
            ["id", "name", "category"],
            PAGE_URL,
            {"id": "1", "name": "Test Page", "category": "Business"},
            "/v26.0/1",
            id="page_stream_filters_to_3_fields",
        ),
        pytest.param(
            "post",
            ["id", "message", "created_time"],
            FEED_URL,
            {"data": [{"id": "1_123", "message": "Hello", "created_time": "2024-01-01T00:00:00+0000"}], "paging": {}},
            "/v26.0/1/feed",
            id="post_stream_filters_to_3_fields",
        ),
        pytest.param(
            "page",
            ["id", "fan_count"],
            PAGE_URL,
            {"id": "1", "fan_count": "100"},
            "/v26.0/1",
            id="page_stream_filters_to_2_fields",
        ),
        pytest.param(
            "reels",
            ["id", "description", "length"],
            REELS_URL,
            {"data": [{"id": "10", "description": "A reel", "length": 12.5}], "paging": {}},
            "/v26.0/1/video_reels",
            id="reels_stream_filters_to_3_fields",
        ),
    ],
)
def test_stream_filters_fields_to_configured_catalog(stream_name, selected_fields, mock_url, mock_response, url_path):
    catalog = _make_catalog(stream_name, selected_fields)

    with rm.Mocker() as m:
        m.get(ACCESS_TOKEN_URL, json={"access_token": "access"})
        m.get(mock_url, json=mock_response)

        source = SourceFacebookPages(catalog=catalog, config=CONFIG)
        logger = logging.getLogger("test")
        list(source.read(logger, CONFIG, catalog))

        raw_fields = _get_fields_from_request(m.request_history, url_path)
        assert raw_fields is not None, f"Expected a request to {url_path} with fields parameter"
        requested_fields = set(raw_fields.split(","))
        assert requested_fields == set(selected_fields), f"Expected fields {set(selected_fields)}, got {requested_fields}"


POST_ATTACHMENTS_FIELD = "attachments{description,description_tags,media,media_type,subattachments,target,title,type,unshimmed_url,url}"


def test_post_stream_requests_attachment_media_type():
    catalog = _make_catalog("post", ["id", "attachments"])
    feed_response = {
        "data": [
            {
                "id": "1_123",
                "created_time": "2024-01-01T00:00:00+0000",
                "attachments": {"data": [{"type": "share", "media_type": "video", "url": "https://example.com/video"}]},
            }
        ],
        "paging": {},
    }

    with rm.Mocker() as m:
        m.get(ACCESS_TOKEN_URL, json={"access_token": "access"})
        m.get(FEED_URL, json=feed_response)

        output = read(SourceFacebookPages(catalog=catalog, config=CONFIG), CONFIG, catalog)

        raw_fields = _get_fields_from_request(m.request_history, "/v26.0/1/feed")

    # The attachments entry contains commas itself, so compare the whole parameter.
    assert raw_fields == f"id,{POST_ATTACHMENTS_FIELD}"
    assert output.records[0].record.data["attachments"]["data"][0]["media_type"] == "video"
    # `attachments` is an edge, so the items arrive under `data`. Typed destinations drop keys the schema does not declare.
    post_schema = next(
        s for s in SourceFacebookPages(config=CONFIG).discover(logging.getLogger("test"), CONFIG).streams if s.name == "post"
    )
    assert set(output.records[0].record.data["attachments"]) <= set(post_schema.json_schema["properties"]["attachments"]["properties"])


def test_post_stream_omits_attachments_when_not_selected():
    catalog = _make_catalog("post", ["id", "message"])

    with rm.Mocker() as m:
        m.get(ACCESS_TOKEN_URL, json={"access_token": "access"})
        m.get(FEED_URL, json={"data": [{"id": "1_123", "message": "Hello", "created_time": "2024-01-01T00:00:00+0000"}], "paging": {}})

        list(SourceFacebookPages(catalog=catalog, config=CONFIG).read(logging.getLogger("test"), CONFIG, catalog))

        raw_fields = _get_fields_from_request(m.request_history, "/v26.0/1/feed")

    assert raw_fields == "id,message"


def test_without_catalog_at_init_requests_all_fields():
    with rm.Mocker() as m:
        m.get(ACCESS_TOKEN_URL, json={"access_token": "access"})
        m.get(PAGE_URL, json={"id": "1", "name": "Test Page"})

        source = SourceFacebookPages(config=CONFIG)
        catalog = _make_catalog("page", ["id"])
        logger = logging.getLogger("test")
        list(source.read(logger, CONFIG, catalog))

        raw_fields = _get_fields_from_request(m.request_history, "/v26.0/1")
        assert raw_fields is not None, "Expected a request to /v26.0/1 with fields parameter"
        requested_fields = raw_fields.split(",")
        assert (
            len(requested_fields) > 3
        ), f"Without catalog at init, expected all fields to be requested, but got only {len(requested_fields)}"


def test_facebook_bad_request_fails_without_retrying():
    with rm.Mocker() as m:
        m.get(ACCESS_TOKEN_URL, json={"access_token": "access"})
        page_request = m.get(
            PAGE_URL,
            json={
                "error": {
                    "message": "(#200) Requires pages_read_engagement permission to manage the object",
                    "type": "OAuthException",
                    "code": 100,
                }
            },
            status_code=400,
        )

        output = read_from_stream(CONFIG, "page", SyncMode.full_refresh, expecting_exception=True)

        assert not output.records
        assert page_request.call_count == 1
        assert output.errors
        assert output.errors[0].trace.error.failure_type == FailureType.config_error
        formatted_error_message = output.get_formatted_error_message()
        assert "Facebook API request contains invalid Page fields, metrics, or permissions." in formatted_error_message
        assert "Facebook returned: (#200) Requires pages_read_engagement permission" in formatted_error_message
        assert "pages_read_engagement" in output.errors[0].trace.error.internal_message


@pytest.mark.parametrize(
    "error",
    [
        pytest.param({"message": "(#4) Application request limit reached", "type": "OAuthException", "code": 4}, id="rate_limit_code"),
        pytest.param(
            {"message": "An unexpected error has occurred.", "type": "OAuthException", "code": 100, "is_transient": True},
            id="is_transient",
        ),
    ],
)
def test_facebook_transient_bad_request_is_retried(error):
    with rm.Mocker() as m:
        m.get(ACCESS_TOKEN_URL, json={"access_token": "access"})
        page_request = m.get(
            PAGE_URL,
            [
                {"json": {"error": error}, "status_code": 400},
                {"json": {"id": "1", "name": "page"}, "status_code": 200},
            ],
        )

        output = read_from_stream(CONFIG, "page", SyncMode.full_refresh)

        assert page_request.call_count == 2
        assert len(output.records) == 1
        assert not output.errors


def test_facebook_reduce_data_error_is_retried():
    with rm.Mocker() as m:
        m.get(ACCESS_TOKEN_URL, json={"access_token": "access"})
        feed_request = m.get(
            FEED_URL,
            [
                {
                    "json": {
                        "error": {
                            "code": 1,
                            "message": "Please reduce the amount of data you're asking for, then retry your request",
                        }
                    },
                    "status_code": 500,
                },
                {
                    "json": {
                        "data": [{"id": "1_123", "message": "Hello", "created_time": "2024-01-01T00:00:00+0000"}],
                        "paging": {},
                    },
                    "status_code": 200,
                },
            ],
        )

        output = read_from_stream(CONFIG, "post", SyncMode.full_refresh)

        assert feed_request.call_count == 2
        assert len(output.records) == 1
        assert not output.errors


def test_facebook_reduce_data_error_exhausts_retries_as_transient_error():
    with rm.Mocker() as m:
        m.get(ACCESS_TOKEN_URL, json={"access_token": "access"})
        feed_request = m.get(
            FEED_URL,
            json={
                "error": {
                    "code": 1,
                    "message": "Please reduce the amount of data you're asking for, then retry your request",
                }
            },
            status_code=500,
        )

        with patch("time.sleep"):
            output = read_from_stream(CONFIG, "post", SyncMode.full_refresh, expecting_exception=True)

        assert feed_request.call_count == 6
        assert not output.records
        assert output.errors[0].trace.error.failure_type == FailureType.transient_error
        formatted_error_message = output.get_formatted_error_message()
        assert "Please reduce the amount of data" in formatted_error_message
        assert "Page Size" in formatted_error_message


def test_facebook_app_approval_error_is_config_error():
    manifest = yaml.safe_load(MANIFEST_PATH.read_text())
    response_filter = next(
        f
        for f in manifest["definitions"]["requester"]["error_handler"]["response_filters"]
        if f.get("error_message_contains") == "This application has not been approved to use this API"
    )

    assert response_filter["error_message_contains"] == "This application has not been approved to use this API"
    assert response_filter["failure_type"] == FailureType.config_error.value
    assert response_filter["error_message"].startswith(
        "The application used to create the Facebook access token has not been approved to use this API."
    )


def test_invalid_insights_metric_error_is_not_retried():
    manifest = yaml.safe_load(MANIFEST_PATH.read_text())
    response_filters = manifest["definitions"]["requester"]["error_handler"]["response_filters"]

    invalid_metric_filters = [f for f in response_filters if f.get("error_message_contains") == "must be a valid insights metric"]
    assert len(invalid_metric_filters) == 1, "Expected exactly one response filter for Meta's invalid-metric error"

    invalid_metric_filter = invalid_metric_filters[0]
    assert invalid_metric_filter["action"] == "FAIL"
    assert invalid_metric_filter["failure_type"] == FailureType.config_error.value

    # An invalid metric is permanent, so the filter must be evaluated before the blanket 400 retry.
    blanket_400_index = next(i for i, f in enumerate(response_filters) if f.get("http_codes") == [400])
    assert response_filters.index(invalid_metric_filter) < blanket_400_index


def test_page_access_token_is_exchanged_once_per_sync():
    pages = [
        {
            "json": {
                "data": [{"id": f"1_{i}", "message": f"post {i}", "created_time": "2024-01-01T00:00:00+0000"}],
                "paging": {"cursors": {"after": f"cursor{i}"}, "next": f"{FEED_URL}?after=cursor{i}"},
            },
            "status_code": 200,
        }
        for i in range(4)
    ]
    pages.append(
        {
            "json": {"data": [{"id": "1_4", "message": "post 4", "created_time": "2024-01-01T00:00:00+0000"}], "paging": {}},
            "status_code": 200,
        }
    )

    with rm.Mocker() as m:
        token_request = m.get(ACCESS_TOKEN_URL, json={"access_token": "access"})
        feed_request = m.get(FEED_URL, pages)

        output = read_from_stream(CONFIG, "post", SyncMode.full_refresh)

        assert len(output.records) == 5
        assert feed_request.call_count == 5
        assert token_request.call_count == 1, "The page access token should be exchanged once per sync, not once per request"
        for req in feed_request.request_history:
            assert parse_qs(urlparse(req.url).query)["access_token"] == ["access"]
