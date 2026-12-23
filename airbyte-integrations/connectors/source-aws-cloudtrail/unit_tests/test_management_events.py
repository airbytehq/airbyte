# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import time
from datetime import datetime, timezone

import pytest

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.state_builder import StateBuilder


_CONFIG_WITHOUT_START_DATE = {
    "aws_key_id": "AKIAEXAMPLE",
    "aws_secret_key": "secret",
    "aws_region_name": "us-east-1",
}
_URL = "https://cloudtrail.us-east-1.amazonaws.com/"
_STREAM = "management_events"
_DAY = 24 * 60 * 60
# CloudTrail keeps the events of the last 90 days, and the connector does not start before them. Thus the start dates are relative to today.
_START_DAYS_BACK = 21


@pytest.fixture(autouse=True)
def utc_time_zone(monkeypatch):
    # The end of the read is `now_utc().strftime('%s')`, and `%s` uses the time zone of the machine. The connector image runs in UTC.
    monkeypatch.setenv("TZ", "UTC")
    time.tzset()
    yield
    monkeypatch.undo()
    time.tzset()


def _config_that_starts_days_back(days: int = _START_DAYS_BACK) -> tuple[dict, int]:
    """A config with a start date, and the start date as a timestamp of 00:00 UTC."""
    start = (int(time.time()) // _DAY - days) * _DAY
    start_date = datetime.fromtimestamp(start, tz=timezone.utc).strftime("%Y-%m-%d")
    return {**_CONFIG_WITHOUT_START_DATE, "start_date": start_date}, start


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


def _bodies(requests_mock):
    return [json.loads(request.body) for request in requests_mock.request_history]


def _windows(requests_mock):
    """The time windows of the requests, as sorted (StartTime, EndTime) pairs."""
    return sorted({(int(body["StartTime"]), int(body["EndTime"])) for body in _bodies(requests_mock)})


def _events_of_the_window(events):
    """Like LookupEvents, return only the events from StartTime to EndTime. The two limits are included."""

    def answer(request, _context):
        body = json.loads(request.body)
        return {"Events": [event for event in events if int(body["StartTime"]) <= event["EventTime"] <= int(body["EndTime"])]}

    return answer


def _read_incremental(get_source, requests_mock, config, events, saved_event_time=None):
    requests_mock.post(_URL, json=_events_of_the_window(events))
    catalog = CatalogBuilder().with_stream(_STREAM, SyncMode.incremental).build()
    state = StateBuilder().with_stream_state(_STREAM, {"EventTime": str(saved_event_time)}).build() if saved_event_time else None
    output = read(get_source(config, catalog, state), config, catalog, state)
    assert not output.errors
    return output, _windows(requests_mock)[0][0]


def test_records_come_from_the_events_field(get_source, requests_mock):
    config, start = _config_that_starts_days_back()

    def answer(request, _context):
        # LookupEvents is one POST endpoint. The next page token goes in the request body.
        body = json.loads(request.body)
        if int(body["StartTime"]) != start:
            return {"Events": []}
        if body.get("NextToken") == "page-2":
            return {"Events": [_event("c", start + 7200.0)]}
        return {"Events": [_event("a", start + 60.0), _event("b", start + 3600.0)], "NextToken": "page-2"}

    requests_mock.post(_URL, json=answer)
    catalog = CatalogBuilder().with_stream(_STREAM, SyncMode.full_refresh).build()

    output = read(get_source(config, catalog), config, catalog)

    assert [record.record.data["EventId"] for record in output.records] == ["a", "b", "c"]
    assert not output.errors
    assert [body.get("NextToken") for body in _bodies(requests_mock) if int(body["StartTime"]) == start] == [None, "page-2"]
    assert all(request.headers["x-amz-target"].endswith(".LookupEvents") for request in requests_mock.request_history)


def test_incremental_read_starts_at_the_saved_state_and_saves_the_newest_event_time(get_source, requests_mock):
    config, start = _config_that_starts_days_back()
    saved = start + _DAY
    events = [_event("a", saved + 60.0), _event("b", saved + 3600.5)]

    output, start_time = _read_incremental(get_source, requests_mock, config, events, saved_event_time=saved)

    assert start_time == saved
    assert [record.record.data["EventId"] for record in output.records] == ["a", "b"]
    assert output.most_recent_state.stream_state.EventTime == str(saved + 3600)


def test_first_read_starts_at_the_start_date(get_source, requests_mock):
    config, start = _config_that_starts_days_back()

    _, start_time = _read_incremental(get_source, requests_mock, config, [])

    assert start_time == start


def test_saved_state_of_an_earlier_day_is_the_start_when_the_config_has_no_start_date(get_source, requests_mock):
    saved = int(time.time()) - 2 * _DAY

    _, start_time = _read_incremental(get_source, requests_mock, _CONFIG_WITHOUT_START_DATE, [], saved_event_time=saved)

    assert start_time == saved


def test_first_read_starts_90_days_back_when_the_config_has_no_start_date(get_source, requests_mock):
    now = int(time.time())

    _, start_time = _read_incremental(get_source, requests_mock, _CONFIG_WITHOUT_START_DATE, [])

    # The start is 00:00 UTC of the day that is 90 days back
    assert now - 91 * _DAY <= start_time <= now - 90 * _DAY


@pytest.mark.parametrize("saved_days_back", [None, 400], ids=["no saved state", "saved state of 400 days back"])
def test_start_older_than_90_days_moves_to_90_days_back(get_source, requests_mock, saved_days_back):
    """CloudTrail keeps the events of the last 90 days. An older start gives one empty request for each older day."""
    now = int(time.time())
    config = {**_CONFIG_WITHOUT_START_DATE, "start_date": "2021-01-01"}
    saved = now - saved_days_back * _DAY if saved_days_back else None

    _, start_time = _read_incremental(get_source, requests_mock, config, [], saved_event_time=saved)

    # The start is 00:00 UTC of the day that is 90 days back
    assert now - 91 * _DAY <= start_time <= now - 90 * _DAY
    assert len(_windows(requests_mock)) <= 91


def test_read_uses_one_window_for_each_day(get_source, requests_mock):
    config, start = _config_that_starts_days_back(3)
    now = int(time.time())

    _read_incremental(get_source, requests_mock, config, [])

    windows = _windows(requests_mock)
    assert [window_start for window_start, _ in windows] == [start + day * _DAY for day in range(4)]
    # A window ends one second before the next window starts, because LookupEvents includes StartTime and EndTime
    assert [window_end for _, window_end in windows[:-1]] == [start + (day + 1) * _DAY - 1 for day in range(3)]
    assert now <= windows[-1][1] <= now + 60


def test_failed_read_keeps_the_days_before_the_failure(get_source, requests_mock):
    config, start = _config_that_starts_days_back(10)
    failed_day = 5
    events = [_event(f"day-{day}", start + day * _DAY + 3600.0) for day in range(10)]

    def answer(request, context):
        if int(json.loads(request.body)["StartTime"]) == start + failed_day * _DAY:
            context.status_code = 403
            return {"__type": "AccessDeniedException"}
        return _events_of_the_window(events)(request, context)

    requests_mock.post(_URL, json=answer)
    catalog = CatalogBuilder().with_stream(_STREAM, SyncMode.incremental).build()

    output = read(get_source(config, catalog), config, catalog, expecting_exception=True)

    assert output.errors
    emitted = {record.record.data["EventId"] for record in output.records}
    assert {f"day-{day}" for day in range(failed_day)} <= emitted
    assert f"day-{failed_day}" not in emitted
    # The state is the newest event of the last day before the failed day
    assert output.most_recent_state.stream_state.EventTime == str(start + (failed_day - 1) * _DAY + 3600)
