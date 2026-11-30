#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#


import copy
import json
import sys
from pathlib import Path

import pytest
from source_google_ads import SourceGoogleAds
from source_google_ads.models import CustomerModel

from airbyte_cdk import YamlDeclarativeSource
from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.sources.streams import Stream
from airbyte_cdk.sources.streams.concurrent.default_stream import DefaultStream
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.state_builder import StateBuilder


@pytest.fixture(autouse=True, scope="session")
def cache_pre_processed_manifest():
    """
    Resolve the manifest's references once per session instead of once per source.

    Most tests build a new source from the ~8k-line manifest, and resolving its `$ref`s and propagating
    its parameters takes most of each test's run time. The result depends only on the manifest, so it is
    cached by the manifest's contents and every source gets its own deep copy.
    """
    pre_process = ConcurrentDeclarativeSource._pre_process_manifest
    cache = {}

    def cached_pre_process(self, manifest):
        key = json.dumps(manifest, sort_keys=True, default=str)
        if key not in cache:
            cache[key] = pre_process(self, manifest)
        return copy.deepcopy(cache[key])

    with pytest.MonkeyPatch.context() as monkeypatch:
        monkeypatch.setattr(ConcurrentDeclarativeSource, "_pre_process_manifest", cached_pre_process)
        yield


def _get_manifest_path() -> Path:
    # TODO: uncomment once migrated to manifest-only
    # source_declarative_manifest_path = Path("/airbyte/integration_code/source_declarative_manifest")
    # if source_declarative_manifest_path.exists():
    #     return source_declarative_manifest_path

    return Path(__file__).parent.parent / "source_google_ads"


_SOURCE_FOLDER_PATH = _get_manifest_path()
_YAML_FILE_PATH = "manifest.yaml"

# sys.path.append(str(_SOURCE_FOLDER_PATH))  # to allow loading custom components


def get_source(config, state=None) -> YamlDeclarativeSource:
    catalog = CatalogBuilder().build()
    state = StateBuilder().build() if not state else state
    # `SourceGoogleAds` rather than a bare `YamlDeclarativeSource`, so `_backfill_auth_type` runs
    # for the legacy fixtures here that pre-date the OAuth / Service Account `oneOf` split.
    return SourceGoogleAds(catalog=catalog, config=config, state=state)


def find_stream(stream_name, config, state=None):
    streams = SourceGoogleAds(None, config, state).streams(config=config)
    for stream in streams:
        if stream.name == stream_name:
            return stream
    raise ValueError(f"Stream {stream_name} not found")


def read_full_refresh(stream_instance: DefaultStream):
    res = []
    for partition in stream_instance.generate_partitions():
        for record in partition.read():
            res.append(record)
    return res


@pytest.fixture(name="config")
def test_config():
    config = {
        "credentials": {
            "developer_token": "test_token",
            "client_id": "test_client_id",
            "client_secret": "test_client_secret",
            "refresh_token": "test_refresh_token",
        },
        "customer_id": "1234567890",
        "start_date": "2021-01-01",
        "conversion_window_days": 14,
        "custom_queries_array": [
            {
                "query": "SELECT campaign.accessible_bidding_strategy, segments.ad_destination_type, campaign.start_date, campaign.end_date FROM campaign",
                "primary_key": None,
                "cursor_field": "campaign.start_date",
                "table_name": "happytable",
            },
            {
                "query": "SELECT segments.ad_destination_type, segments.ad_network_type, segments.day_of_week, customer.auto_tagging_enabled, customer.id, metrics.conversions, campaign.start_date FROM campaign",
                "primary_key": "customer.id",
                "cursor_field": None,
                "table_name": "unhappytable",
            },
            {
                "query": "SELECT ad_group.targeting_setting.target_restrictions FROM ad_group",
                "primary_key": "customer.id",
                "cursor_field": None,
                "table_name": "ad_group_custom",
            },
        ],
    }
    return config


@pytest.fixture(name="config_for_custom_query_tests")
def config_for_custom_query_tests():
    config = {
        "credentials": {
            "developer_token": "test_token",
            "client_id": "test_client_id",
            "client_secret": "test_client_secret",
            "refresh_token": "test_refresh_token",
        },
        "customer_id": "123",
        "start_date": "2021-01-01",
        "conversion_window_days": 14,
        "custom_queries_array": [
            {
                "query": "SELECT campaign_budget.name, campaign.name, metrics.interaction_event_types, segments.date FROM campaign_budget ORDER BY segments.date ASC",
                "table_name": "custom_ga_query",
            }
        ],
    }
    return config


@pytest.fixture(autouse=True)
def mock_oauth_call(requests_mock):
    yield requests_mock.post(
        "https://accounts.google.com/o/oauth2/token",
        json={"access_token": "access_token", "refresh_token": "refresh_token", "expires_in": 0},
    )


@pytest.fixture
def customers(config):
    return [CustomerModel(id=_id, time_zone="local", is_manager_account=False) for _id in config["customer_id"].split(",")]


@pytest.fixture
def additional_customers(config, customers):
    return customers + [CustomerModel(id="789", time_zone="local", is_manager_account=False)]


@pytest.fixture
def customers_manager(config):
    return [CustomerModel(id=_id, time_zone="local", is_manager_account=True) for _id in config["customer_id"].split(",")]


class Obj:
    def __init__(self, **entries):
        self.__dict__.update(entries)
