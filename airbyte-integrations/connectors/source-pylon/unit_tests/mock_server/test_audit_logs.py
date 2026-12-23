# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from datetime import datetime

import pytest
from conftest import get_source
from freezegun import freeze_time

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.entrypoint_wrapper import discover
from airbyte_cdk.test.state_builder import StateBuilder
from mock_server.helpers import BASE, CONFIG, NOW, START, TOKEN, fixture_record, run


FULL_HISTORY = {**CONFIG, "audit_logs_sync_mode": "incremental_full_history"}
LAST_30_DAYS = {**CONFIG, "audit_logs_sync_mode": "incremental_last_30_days"}


def serve(requests_mock, records):
    windows = []

    def respond(request, context):
        assert request.headers["Authorization"] == f"Bearer {TOKEN}"
        body = request.json()
        assert body["limit"] == 999
        time_filter = body["filter"]
        assert (time_filter["field"], time_filter["operator"]) == (
            "action_happened_at",
            "time_range",
        )
        lower, upper = time_filter["values"]
        windows.append((lower, upper))
        return {
            "data": [
                record
                for record in records
                if datetime.fromisoformat(lower) <= datetime.fromisoformat(record["action_happened_at"]) <= datetime.fromisoformat(upper)
            ]
        }

    requests_mock.post(f"{BASE}/audit-logs/search", json=respond)
    return windows


def audit_log(identifier, happened_at):
    return {
        **fixture_record("audit_logs"),
        "id": identifier,
        "action_happened_at": happened_at,
        "created_at": happened_at,
    }


@pytest.mark.parametrize(
    "mode,sync_modes",
    [
        (None, [SyncMode.full_refresh]),
        ("full_refresh", [SyncMode.full_refresh]),
        ("incremental_last_30_days", [SyncMode.full_refresh, SyncMode.incremental]),
        ("incremental_full_history", [SyncMode.full_refresh, SyncMode.incremental]),
    ],
)
def test_sync_mode_setting_selects_audit_log_catalog(mode, sync_modes):
    config = CONFIG if mode is None else {**CONFIG, "audit_logs_sync_mode": mode}
    catalog = discover(get_source(config), config).catalog.catalog
    audit_logs = [stream for stream in catalog.streams if stream.name == "audit_logs"]
    assert len(audit_logs) == 1
    assert audit_logs[0].supported_sync_modes == sync_modes
    if SyncMode.incremental in sync_modes:
        assert audit_logs[0].default_cursor_field == ["action_happened_at"]


@freeze_time(NOW)
def test_full_history_reads_from_start_date_in_seven_day_windows(requests_mock):
    records = [audit_log(f"log-{day}", f"2026-01-{day:02d}T12:00:00Z") for day in (1, 7, 8, 14)]
    windows = serve(requests_mock, records)
    output = run("audit_logs", cfg=FULL_HISTORY, mode=SyncMode.incremental)
    assert output.errors == []
    assert sorted(windows) == [
        (START, "2026-01-08T00:00:00Z"),
        ("2026-01-08T00:00:00Z", "2026-01-15T00:00:01Z"),
    ]
    assert sorted(message.record.data["id"] for message in output.records) == [
        "log-1",
        "log-14",
        "log-7",
        "log-8",
    ]
    assert output.most_recent_state.stream_state.__dict__["action_happened_at"] == "2026-01-14T12:00:00Z"


@freeze_time("2026-03-01T00:00:00Z")
def test_full_history_keeps_start_date_older_than_thirty_days(requests_mock):
    windows = serve(requests_mock, [])
    output = run("audit_logs", cfg=FULL_HISTORY, mode=SyncMode.incremental)
    assert output.errors == []
    assert min(windows)[0] == START


@freeze_time("2026-03-01T00:00:00Z")
@pytest.mark.parametrize(
    "state",
    [None, {"action_happened_at": "2026-01-10T00:00:00Z"}],
    ids=["start_date_older_than_thirty_days", "state_older_than_thirty_days"],
)
def test_last_30_days_never_searches_more_than_thirty_days_back(requests_mock, state):
    windows = serve(requests_mock, [audit_log("recent", "2026-02-20T00:00:00Z")])
    saved = StateBuilder().with_stream_state("audit_logs", state).build() if state else None
    output = run("audit_logs", cfg=LAST_30_DAYS, mode=SyncMode.incremental, state=saved)
    assert output.errors == []
    assert min(windows)[0] == "2026-01-30T01:00:00Z"
    assert [message.record.data["id"] for message in output.records] == ["recent"]


@freeze_time(NOW)
def test_last_30_days_keeps_start_date_within_thirty_days(requests_mock):
    windows = serve(requests_mock, [])
    output = run("audit_logs", cfg=LAST_30_DAYS, mode=SyncMode.incremental)
    assert output.errors == []
    assert min(windows)[0] == START


@pytest.mark.parametrize("config", [FULL_HISTORY, LAST_30_DAYS], ids=["full_history", "last_30_days"])
def test_next_sync_rereads_the_last_hour_for_late_written_logs(requests_mock, config):
    with freeze_time(NOW):
        serve(requests_mock, [audit_log("first", "2026-01-14T12:00:00Z")])
        first = run("audit_logs", cfg=config, mode=SyncMode.incremental)
    assert first.errors == []
    assert first.most_recent_state.stream_state.__dict__["action_happened_at"] == "2026-01-14T12:00:00Z"

    late = audit_log("late", "2026-01-14T11:30:00Z")
    late["created_at"] = "2026-01-14T12:05:00Z"
    with freeze_time("2026-01-14T13:00:00Z"):
        windows = serve(requests_mock, [late, audit_log("first", "2026-01-14T12:00:00Z")])
        second = run(
            "audit_logs",
            cfg=config,
            mode=SyncMode.incremental,
            state=[message.state for message in first.state_messages],
        )
    assert second.errors == []
    assert windows == [("2026-01-14T11:00:00Z", "2026-01-14T13:00:01Z")]
    assert sorted(message.record.data["id"] for message in second.records) == [
        "first",
        "late",
    ]


def test_final_window_filter_is_stable_across_pages(requests_mock):
    filters = []
    records = [audit_log(f"page-{index}", NOW) for index in range(3)]
    with freeze_time("2026-01-14T23:00:00Z"):

        def respond(request, context):
            body = request.json()
            index = len(filters)
            assert body.get("cursor") == (None if index == 0 else f"page-{index}")
            filters.append(body["filter"])
            return {
                "data": [records[index]],
                "pagination": {
                    "has_next_page": index < 2,
                    "cursor": f"page-{index + 1}",
                },
            }

        requests_mock.post(f"{BASE}/audit-logs/search", json=respond)
        state = StateBuilder().with_stream_state("audit_logs", {"action_happened_at": "2026-01-14T22:00:00Z"}).build()
        output = run("audit_logs", cfg=FULL_HISTORY, mode=SyncMode.incremental, state=state)
    assert output.errors == []
    assert (
        filters
        == [
            {
                "field": "action_happened_at",
                "operator": "time_range",
                "values": ["2026-01-14T21:00:00Z", "2026-01-14T23:00:01Z"],
            }
        ]
        * 3
    )
    assert [message.record.data["id"] for message in output.records] == [
        "page-0",
        "page-1",
        "page-2",
    ]


@freeze_time(NOW)
def test_search_403_reports_admin_role_guidance(requests_mock):
    requests_mock.post(
        f"{BASE}/audit-logs/search",
        status_code=403,
        json={"code": "forbidden", "message": "Synthetic API failure"},
    )
    output = run(
        "audit_logs",
        cfg=FULL_HISTORY,
        mode=SyncMode.incremental,
        expecting_exception=True,
    )
    assert any("requires an API token with the Admin role" in message.trace.error.message for message in output.errors)
