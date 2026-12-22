# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import re
from urllib.parse import parse_qs, urlparse

import requests_mock
from freezegun import freeze_time

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder, ConfiguredAirbyteStreamBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.state_builder import StateBuilder


API = "https://api-partner.spotify.com/ads/v3/ad_accounts"
ACCOUNT_A = "03561a07-cb0a-4354-b751-88512a6f4d79"
ACCOUNT_B = "7b2e1f4a-9c3d-4e5f-8a6b-1c2d3e4f5a6b"
CAMPAIGNS = {ACCOUNT_A: "campaign-a", ACCOUNT_B: "campaign-b"}
CONFIG = {
    "client_id": "client-id",
    "client_secret": "client-secret",
    "refresh_token": "refresh-token",
    "ad_account_id": ACCOUNT_A,
    "start_date": "2026-11-24",
    "fields": ["IMPRESSIONS"],
}


def _report(request, context):
    query = parse_qs(urlparse(request.url).query)
    day = query["report_start"][0][:10]
    stats = [{"field_type": "IMPRESSIONS", "field_value": 1.0}]
    return {"rows": [{"entity_id": query["entity_ids"][0], "start_time": f"{day}T00:00:00Z", "stats": stats}]}


def _read(manifest_path, config, stream, state=None):
    sync_mode = SyncMode.incremental if stream == "campaign_performance" else SyncMode.full_refresh
    catalog = CatalogBuilder().with_stream(ConfiguredAirbyteStreamBuilder().with_name(stream).with_sync_mode(sync_mode)).build()
    state = StateBuilder().with_stream_state(stream, state).build() if state else None
    with requests_mock.Mocker() as mocker:
        mocker.post("https://accounts.spotify.com/api/token", json={"access_token": "token", "expires_in": 3600})
        for account, campaign in CAMPAIGNS.items():
            mocker.get(f"{API}/{account}/campaigns", json={"campaigns": [{"id": campaign, "ad_account_id": None}]})
        reports = mocker.get(re.compile(f"{API}/.+/aggregate_reports"), json=_report)
        source = YamlDeclarativeSource(path_to_yaml=str(manifest_path), catalog=catalog, config=config, state=state)
        output = read(source, config, catalog, state)
    assert not output.errors
    requests = [(urlparse(r.url).path.split("/")[4], parse_qs(urlparse(r.url).query)) for r in reports.request_history]
    return output.records, requests


def test_campaigns_merge_both_account_fields_and_tag_records(manifest_path):
    config = {**CONFIG, "ad_account_ids": [ACCOUNT_A, ACCOUNT_B]}

    records, _ = _read(manifest_path, config, "campaigns")

    assert sorted((r.record.data["id"], r.record.data["ad_account_id"]) for r in records) == [
        ("campaign-a", ACCOUNT_A),
        ("campaign-b", ACCOUNT_B),
    ]


@freeze_time("2026-11-24T12:00:00Z")
def test_campaign_performance_reads_each_campaign_under_its_own_account(manifest_path):
    config = {**CONFIG, "ad_account_ids": [ACCOUNT_A, ACCOUNT_B]}

    records, requests = _read(manifest_path, config, "campaign_performance")

    assert sorted((account, query["entity_ids"][0]) for account, query in requests) == [
        (ACCOUNT_A, "campaign-a"),
        (ACCOUNT_B, "campaign-b"),
    ]
    assert sorted((r.record.data["campaign_id"], r.record.data["ad_account_id"]) for r in records) == [
        ("campaign-a", ACCOUNT_A),
        ("campaign-b", ACCOUNT_B),
    ]


@freeze_time("2026-11-25T12:00:00Z")
def test_resume_from_0_0_49_state_requests_whole_utc_days(manifest_path):
    # 0.0.49 keyed partitions by `parent_slice: {}`; the account router changes the key, so every campaign
    # falls back to the global cursor minus `lookback_window` (seconds). Spotify DAY reports need UTC midnight.
    state = {
        "use_global_cursor": False,
        "states": [{"partition": {"campaign_id": "campaign-a", "parent_slice": {}}, "cursor": {"day": "2026-11-24T00:00:00Z"}}],
        "state": {"day": "2026-11-24T00:00:00Z"},
        "lookback_window": 600,
        "parent_state": {},
    }

    _, requests = _read(manifest_path, {**CONFIG, "start_date": "2026-11-01"}, "campaign_performance", state)

    assert sorted((account, query["report_start"][0], query["report_end"][0]) for account, query in requests) == [
        (ACCOUNT_A, "2026-11-23T00:00:00Z", "2026-11-23T00:00:00Z"),
        (ACCOUNT_A, "2026-11-24T00:00:00Z", "2026-11-25T00:00:00Z"),
    ]
