#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import sys

import pendulum
import pytest
import requests_mock
from source_appsflyer.source import InAppEvents

from airbyte_cdk.models import SyncMode
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


URL = "https://hq1.appsflyer.com/api/raw-data/export/app/app.id/in_app_events_report/v5"
HEADER = "Event Time,Event Name"
MAX_ROWS = 5


def make_stream(maximum_rows=MAX_ROWS):
    stream = InAppEvents(
        authenticator=None,
        app_id="app.id",
        api_token="secret",
        timezone="UTC",
        start_date=pendulum.datetime(2026, 1, 1),
        end_date=pendulum.datetime(2026, 1, 3),
    )
    stream.maximum_rows = maximum_rows
    return stream


def csv_body(*event_times):
    return "\n".join([HEADER] + [f"{t},purchase" for t in event_times])


def read(stream, start, end):
    stream_slice = {"event_time": start, "event_time_end": end}
    return list(stream.read_records(SyncMode.incremental, stream_slice=stream_slice, stream_state={}))


def test_under_cap_response_is_not_split():
    start, end = pendulum.datetime(2026, 1, 1), pendulum.datetime(2026, 1, 3)
    with requests_mock.Mocker() as m:
        m.get(URL, text=csv_body("2026-01-01 01:00:00", "2026-01-02 01:00:00"))
        records = read(make_stream(), start, end)
    assert len(records) == 2
    assert m.call_count == 1
    assert m.request_history[0].qs["from"] == ["2026-01-01 00:00:00"]
    assert m.request_history[0].qs["to"] == ["2026-01-03 00:00:00"]


def test_capped_response_is_split_and_all_rows_are_emitted():
    start, end = pendulum.datetime(2026, 1, 1), pendulum.datetime(2026, 1, 3)
    full_window = csv_body(*[f"2026-01-02 0{i}:00:00" for i in range(MAX_ROWS)])
    first_half = csv_body("2026-01-01 01:00:00", "2026-01-01 02:00:00")
    second_half = csv_body("2026-01-02 01:00:00", "2026-01-02 02:00:00", "2026-01-02 03:00:00")

    def respond(request, context):
        window = (request.qs["from"][0], request.qs["to"][0])
        return {
            ("2026-01-01 00:00:00", "2026-01-03 00:00:00"): full_window,
            ("2026-01-01 00:00:00", "2026-01-02 00:00:00"): first_half,
            ("2026-01-02 00:00:00", "2026-01-03 00:00:00"): second_half,
        }[window]

    with requests_mock.Mocker() as m:
        m.get(URL, text=respond)
        records = read(make_stream(), start, end)

    assert m.call_count == 3
    assert [r["event_time"] for r in records] == [
        "2026-01-01 01:00:00",
        "2026-01-01 02:00:00",
        "2026-01-02 01:00:00",
        "2026-01-02 02:00:00",
        "2026-01-02 03:00:00",
    ]


def test_one_row_below_the_cap_counts_as_truncated():
    # AppsFlyer was seen returning maximum_rows - 1 data rows when it truncated.
    start, end = pendulum.datetime(2026, 1, 1), pendulum.datetime(2026, 1, 3)
    capped = csv_body(*[f"2026-01-02 0{i}:00:00" for i in range(MAX_ROWS - 1)])
    with requests_mock.Mocker() as m:
        m.register_uri("GET", URL, [{"text": capped}, {"text": csv_body("2026-01-01 01:00:00")}, {"text": csv_body("2026-01-02 01:00:00")}])
        records = read(make_stream(), start, end)
    assert m.call_count == 3
    assert len(records) == 2


def test_capped_response_at_the_minimum_window_fails():
    start, end = pendulum.datetime(2026, 1, 1, 10), pendulum.datetime(2026, 1, 1, 11)
    with requests_mock.Mocker() as m:
        m.get(URL, text=csv_body(*[f"2026-01-01 10:0{i}:00" for i in range(MAX_ROWS)]))
        with pytest.raises(AirbyteTracedException) as exc_info:
            read(make_stream(), start, end)
    assert m.call_count == 1
    assert "too small to split further" in exc_info.value.message


def test_split_stops_at_the_minimum_window_and_fails():
    start, end = pendulum.datetime(2026, 1, 1, 10), pendulum.datetime(2026, 1, 1, 12)
    with requests_mock.Mocker() as m:
        m.get(URL, text=csv_body(*[f"2026-01-01 10:0{i}:00" for i in range(MAX_ROWS)]))
        with pytest.raises(AirbyteTracedException):
            read(make_stream(), start, end)
    assert m.call_count == 2


def test_halves_are_read_after_the_truncated_response_is_released():
    start, end = pendulum.datetime(2026, 1, 1), pendulum.datetime(2026, 1, 3)
    full_window = csv_body(*[f"2026-01-02 0{i}:00:00" for i in range(MAX_ROWS)])
    active_exceptions = []

    def respond(request, context):
        if request.qs["from"][0] == "2026-01-01 00:00:00" and request.qs["to"][0] == "2026-01-03 00:00:00":
            return full_window
        active_exceptions.append(sys.exc_info()[1])
        return csv_body("2026-01-01 01:00:00")

    with requests_mock.Mocker() as m:
        m.get(URL, text=respond)
        read(make_stream(), start, end)

    assert m.call_count == 3
    assert active_exceptions == [None, None]
