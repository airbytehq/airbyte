# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import re
from datetime import date, timedelta

import pytest
import requests_mock
from freezegun import freeze_time

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse


@pytest.fixture
def http_mocker():
    with HttpMocker() as mocker:
        yield mocker
        mocker._validate_all_matchers_called()


@pytest.mark.parametrize("empty", [False, True])
@freeze_time("2026-04-13")
def test_incremental_windows(source_builder, empty: bool, http_mocker: HttpMocker) -> None:
    config = {"url": "https://rest.example.com", "api_key": "test-key", "start_date": "2026-01-01"}
    catalog = CatalogBuilder().with_stream("kpi_daily_new_users", SyncMode.incremental).build()
    records = []
    for ending_at, length in [("2026-04-09", "99"), ("2026-04-13", "4")]:
        data = [] if empty else [{"time": ending_at, "new_users": 2}]
        records.extend(data)
        http_mocker.get(
            HttpRequest(
                "https://rest.example.com/kpi/new_users/data_series",
                query_params={"ending_at": ending_at, "length": length},
            ),
            HttpResponse(json.dumps({"data": data})),
        )
    output = read(source_builder(config=config, catalog=catalog), config, catalog)
    assert not output.errors
    assert sorted((message.record.data for message in output.records), key=lambda record: record["time"]) == records
    assert output.most_recent_state.stream_state.__dict__ == {"time": "2026-01-01" if empty else "2026-04-13"}
    if not empty:
        state = [message.state for message in output.state_messages[-1:]]
        http_mocker.get(
            HttpRequest(
                "https://rest.example.com/kpi/new_users/data_series",
                query_params={"ending_at": "2026-04-13", "length": "1"},
            ),
            HttpResponse(json.dumps({"data": [records[-1]]})),
        )
        resumed = read(source_builder(config=config, catalog=catalog, state=state), config, catalog, state)
        assert [message.record.data for message in resumed.records] == [records[-1]]
        assert resumed.most_recent_state.stream_state.__dict__ == {"time": "2026-04-13"}


ANALYTICS_STREAMS = [
    # stream, data_series path, maximum `length` of the endpoint, parent list path, parent response
    ("campaigns_analytics", "/campaigns/data_series", 100, "/campaigns/list", {"campaigns": [{"id": "1"}]}),
    ("canvases_analytics", "/canvas/data_series", 14, "/canvas/list", {"canvases": [{"id": "1"}]}),
    ("events_analytics", "/events/data_series", 100, "/events/list", {"events": ["purchase"]}),
    ("kpi_daily_new_users", "/kpi/new_users/data_series", 100, None, None),
    ("kpi_daily_active_users", "/kpi/dau/data_series", 100, None, None),
    ("kpi_daily_app_uninstalls", "/kpi/uninstalls/data_series", 100, None, None),
    ("cards_analytics", "/feed/data_series", 100, "/feed/list", {"cards": [{"id": "1"}]}),
    ("segments_analytics", "/segments/data_series", 100, "/segments/list", {"segments": [{"id": "1"}]}),
]


@pytest.mark.parametrize("multiplier", [2, 3])
@pytest.mark.parametrize("offset", [0, -1], ids=["old_step_multiple", "new_step_multiple"])
@pytest.mark.parametrize(
    "stream, path, max_length, parent_path, parent_response", ANALYTICS_STREAMS, ids=[row[0] for row in ANALYTICS_STREAMS]
)
def test_windows_have_no_gap_and_respect_the_length_limit(
    source_builder, stream: str, path: str, max_length: int, parent_path, parent_response, offset: int, multiplier: int
) -> None:
    """
    Braze returns the `length` days before `ending_at`. The last slice of the cursor keeps its full end date, so when
    the date range is an exact multiple of the step, that slice is one day longer than the other slices. It must not
    exceed the limit of the endpoint (HTTP 400 for /canvas/data_series) and must not be clamped (a day is lost).
    """
    today = date(2026, 12, 14)
    start = today - timedelta(days=multiplier * (max_length + offset))
    config = {"url": "https://rest.example.com", "api_key": "test-key", "start_date": start.isoformat()}
    catalog = CatalogBuilder().with_stream(stream, SyncMode.full_refresh).build()
    with freeze_time(today.isoformat()), requests_mock.Mocker() as mocker:
        if parent_path:
            mocker.get(f"https://rest.example.com{parent_path}", json=parent_response)
        mocker.get(re.compile(f"https://rest.example.com{path}"), json={"data": []})
        output = read(source_builder(config=config, catalog=catalog), config, catalog)
        windows = sorted(
            (date.fromisoformat(request.qs["ending_at"][0]), int(request.qs["length"][0]))
            for request in mocker.request_history
            if request.path == path
        )
    assert not output.errors
    assert len(windows) > 1
    assert max(length for _, length in windows) <= max_length
    assert windows[-1][0] == today
    covered_until = start - timedelta(days=1)
    for ending_at, length in windows:
        assert ending_at - timedelta(days=length) == covered_until
        covered_until = ending_at


@pytest.mark.parametrize("events", [["purchase"], []])
def test_events_extractor(source_builder, events: list[str], http_mocker: HttpMocker) -> None:
    config = {"url": "https://rest.example.com", "api_key": "test-key", "start_date": "2026-01-01"}
    catalog = CatalogBuilder().with_stream("events", SyncMode.full_refresh).build()
    http_mocker.get(
        HttpRequest("https://rest.example.com/events/list"),
        HttpResponse(json.dumps({"events": events})),
    )
    output = read(source_builder(config=config, catalog=catalog), config, catalog)
    assert not output.errors
    assert [message.record.data for message in output.records] == [{"event_name": event} for event in events]
