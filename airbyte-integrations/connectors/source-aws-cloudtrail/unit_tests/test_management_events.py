# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import time

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.state_builder import StateBuilder


_CONFIG = {
    "aws_key_id": "AKIAEXAMPLE",
    "aws_secret_key": "secret",
    "aws_region_name": "us-east-1",
    "start_date": "2026-12-01",
}
_CONFIG_WITHOUT_START_DATE = {key: value for key, value in _CONFIG.items() if key != "start_date"}
_URL = "https://cloudtrail.us-east-1.amazonaws.com/"
_STREAM = "management_events"
_DAY = 24 * 60 * 60


def _event(event_id: str, event_time: float) -> dict:
    return {
        "EventId": event_id,
        "EventName": "ConsoleLogin",
        "EventSource": "signin.amazonaws.com",
        "EventTime": event_time,
        "ReadOnly": "false",
        "Username": "user",
        "Resources": [],
        "CloudTrailEvent": "{}",
    }


def _read(get_source, requests_mock, pages):
    # LookupEvents is one POST endpoint. The next page token goes in the request body.
    requests_mock.post(_URL, [{"json": page} for page in pages])
    catalog = CatalogBuilder().with_stream(_STREAM, SyncMode.full_refresh).build()
    return read(get_source(_CONFIG, catalog), _CONFIG, catalog)


def _read_incremental(get_source, requests_mock, config, events, saved_event_time=None):
    requests_mock.post(_URL, json={"Events": events})
    catalog = CatalogBuilder().with_stream(_STREAM, SyncMode.incremental).build()
    state = StateBuilder().with_stream_state(_STREAM, {"EventTime": str(saved_event_time)}).build() if saved_event_time else None
    output = read(get_source(config, catalog, state), config, catalog, state)
    assert not output.errors
    start_time = int(json.loads(requests_mock.request_history[0].body)["StartTime"])
    return output, start_time


def test_records_come_from_the_events_field(get_source, requests_mock):
    pages = [
        {"Events": [_event("a", 1764633600.0), _event("b", 1764637200.0)], "NextToken": "page-2"},
        {"Events": [_event("c", 1764640800.0)]},
    ]

    output = _read(get_source, requests_mock, pages)

    assert [record.record.data["EventId"] for record in output.records] == ["a", "b", "c"]
    assert not output.errors
    bodies = [json.loads(request.body) for request in requests_mock.request_history]
    assert [body.get("NextToken") for body in bodies] == [None, "page-2"]
    assert all(request.headers["x-amz-target"].endswith(".LookupEvents") for request in requests_mock.request_history)


def test_incremental_read_starts_at_the_saved_state_and_saves_the_newest_event_time(get_source, requests_mock):
    saved = 1796169600  # 2026-12-02 00:00 UTC, one day after the start date
    events = [_event("a", saved + 60.0), _event("b", saved + 3600.5)]

    output, start_time = _read_incremental(get_source, requests_mock, _CONFIG, events, saved_event_time=saved)

    assert start_time == saved
    assert [record.record.data["EventId"] for record in output.records] == ["a", "b"]
    assert output.most_recent_state.stream_state.EventTime == str(saved + 3600)


def test_first_read_starts_at_the_start_date(get_source, requests_mock):
    _, start_time = _read_incremental(get_source, requests_mock, _CONFIG, [])

    assert start_time == 1796083200  # 2026-12-01 00:00 UTC


def test_saved_state_of_an_earlier_day_is_the_start_when_the_config_has_no_start_date(get_source, requests_mock):
    saved = int(time.time()) - 2 * _DAY

    _, start_time = _read_incremental(get_source, requests_mock, _CONFIG_WITHOUT_START_DATE, [], saved_event_time=saved)

    assert start_time == saved


def test_first_read_starts_90_days_back_when_the_config_has_no_start_date(get_source, requests_mock):
    now = int(time.time())

    _, start_time = _read_incremental(get_source, requests_mock, _CONFIG_WITHOUT_START_DATE, [])

    # The start is 00:00 UTC of the day that is 90 days back
    assert now - 91 * _DAY <= start_time <= now - 90 * _DAY
