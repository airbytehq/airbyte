# Copyright (c) 2027 Airbyte, Inc., all rights reserved.

"""Behaviour tests for manifest.yaml against mocked Smarfle responses."""

from pathlib import Path

import pytest
import yaml

from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder, ConfiguredAirbyteStreamBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.state_builder import StateBuilder


MANIFEST = yaml.safe_load((Path(__file__).parents[1] / "manifest.yaml").read_text())
CONFIG = {"api_key": "smk_test", "start_date": "2026-01-01T00:00:00Z"}
BASE = "https://www.smarfle.com/api/v1"
STREAMS = ["customers", "jobs", "invoices", "services"]


def _read(stream, sync_mode=SyncMode.full_refresh, state=None, config=CONFIG, expecting_exception=False):
    catalog = CatalogBuilder().with_stream(ConfiguredAirbyteStreamBuilder().with_name(stream).with_sync_mode(sync_mode)).build()
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=config, catalog=catalog, state=state)
    return read(source, config, catalog, state, expecting_exception)


def _row(number, updated_at="2026-11-20T10:00:00.123456+00:00"):
    return {"id": f"id-{number}", "created_at": "2026-11-01T10:00:00+00:00", "updated_at": updated_at}


def _page(rows, next_cursor=None):
    return {"object": "list", "data": rows, "has_more": bool(next_cursor), "next_cursor": next_cursor}


def _ids(output):
    return [r.record.data["id"] for r in output.records]


@pytest.mark.parametrize("stream", STREAMS)
def test_pages_by_cursor_until_there_is_none(requests_mock, stream):
    requests_mock.get(
        f"{BASE}/{stream}",
        [{"json": _page([_row(1), _row(2)], "next-page")}, {"json": _page([_row(3)])}],
    )
    output = _read(stream)

    assert not output.errors
    assert _ids(output) == ["id-1", "id-2", "id-3"]
    first, second = requests_mock.request_history
    assert first.headers["Authorization"] == "Bearer smk_test"
    assert first.qs["limit"] == ["100"]
    assert first.qs["updated_since"] == ["2026-01-01t00:00:00z"]
    assert "cursor" not in first.qs
    assert second.qs["cursor"] == ["next-page"]
    assert second.qs["updated_since"] == first.qs["updated_since"]


def test_start_date_is_optional(requests_mock):
    requests_mock.get(f"{BASE}/jobs", json=_page([]))
    assert not _read("jobs", config={"api_key": "smk_test"}).errors
    assert requests_mock.last_request.qs["updated_since"] == ["2020-01-01t00:00:00z"]


def test_next_sync_reads_the_last_day_again(requests_mock):
    # One timestamp with a fraction and one without: Smarfle returns both.
    rows = [_row(1, "2026-11-20T10:00:00.123456+00:00"), _row(2, "2026-11-20T12:00:00+00:00")]
    requests_mock.get(f"{BASE}/invoices", json=_page(rows))
    first = _read("invoices", SyncMode.incremental)
    assert _ids(first) == ["id-1", "id-2"]

    state = StateBuilder().with_stream_state("invoices", first.most_recent_state.stream_state.__dict__).build()
    _read("invoices", SyncMode.incremental, state)
    assert requests_mock.last_request.qs["updated_since"] == ["2026-11-19t12:00:00z"]


def test_change_during_a_sync_of_several_hours_is_read_next_time(requests_mock):
    # The first page is read at 10:00. id-1 changes at 10:01, and the last page, read hours later, moves the cursor to 15:30.
    requests_mock.get(
        f"{BASE}/jobs",
        [
            {"json": _page([_row(1, "2026-11-20T09:00:00+00:00")], "next-page")},
            {"json": _page([_row(2, "2026-11-20T15:30:00+00:00")])},
        ],
    )
    first = _read("jobs", SyncMode.incremental)
    state = StateBuilder().with_stream_state("jobs", first.most_recent_state.stream_state.__dict__).build()

    changed = "2026-11-20T10:01:00+00:00"

    def since(request, context):
        asked = request.qs["updated_since"][0].upper()
        return _page([_row(1, changed)] if asked <= "2026-11-20T10:01:00Z" else [])

    requests_mock.get(f"{BASE}/jobs", json=since)
    second = _read("jobs", SyncMode.incremental, state)
    assert [r.record.data["updated_at"] for r in second.records] == [changed]


@pytest.mark.parametrize("status, text", [(401, "rejected the API key"), (402, "cannot use the API"), (403, "cannot use the API")])
def test_account_problems_fail_as_config_errors(requests_mock, status, text):
    requests_mock.get(f"{BASE}/customers", status_code=status, json={"error": {"code": "x", "message": "y"}})
    output = _read("customers", expecting_exception=True)

    assert _ids(output) == []
    errors = [e.trace.error for e in output.errors]
    assert errors and all(e.failure_type == FailureType.config_error for e in errors)
    assert any(text in e.message for e in errors)


def test_rate_limit_is_retried(requests_mock):
    requests_mock.get(
        f"{BASE}/customers",
        [{"status_code": 429, "headers": {"Retry-After": "0"}, "json": {}}, {"json": _page([_row(1)])}],
    )
    output = _read("customers")
    assert not output.errors
    assert _ids(output) == ["id-1"]
