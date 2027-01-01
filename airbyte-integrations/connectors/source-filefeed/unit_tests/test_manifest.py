# Copyright (c) 2027 Airbyte, Inc., all rights reserved.

"""Behaviour tests for manifest.yaml against mocked FileFeed responses.

Every test reads through the airbyte-cdk declarative runtime and asserts on the
HTTP requests the connector makes and on the records and state it emits. The
response shapes are the ones the FileFeed API returns (version 2026-05-25).
"""

import datetime
import json
import logging
from pathlib import Path

import pytest
import requests
import yaml

from airbyte_cdk.models import (
    AirbyteStateBlob,
    AirbyteStateMessage,
    AirbyteStateType,
    AirbyteStreamState,
    FailureType,
    Status,
    StreamDescriptor,
    SyncMode,
)
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.sources.declarative.interpolation import jinja
from airbyte_cdk.test.catalog_builder import CatalogBuilder, ConfiguredAirbyteStreamBuilder
from airbyte_cdk.test.entrypoint_wrapper import discover, read


MANIFEST = yaml.safe_load((Path(__file__).parents[1] / "manifest.yaml").read_text())
CONFIG = {"api_key": "test-key"}
BASE = "https://api.sftpsync.io"
RUNS = f"{BASE}/pipeline-runs"
EVENTS = f"{BASE}/storage-events"
DELIVERIES = f"{BASE}/webhooks/deliveries"

STREAMS = {
    # name: (primary key, cursor field or None)
    "connections": ([["id"]], None),
    "pipelines": ([["id"]], None),
    "schemas": ([["id"]], None),
    "webhooks": ([["id"]], None),
    "pipeline_runs": ([["id"]], "updatedAt"),
    "pipeline_run_rows": ([], "pipelineRunProcessedAt"),
    "file_arrivals": ([["id"]], "detectedAt"),
    "webhook_deliveries": ([["id"]], "timestamp"),
}


MAX_REQUESTS_PER_TEST = 200
TRANSIENT_ROWS_ERROR = "Failed to retrieve file by pipeline run ID: Error retrieving JSON file: "
NO_ACTIVITY_LOG = "Cannot GET /storage-events?limit=200&from=2020-01-01T00%3A00%3A00.000Z"


@pytest.fixture(autouse=True)
def sleeps(monkeypatch):
    """No test waits. The seconds the connector wanted to wait are kept for the tests that look at them."""
    asked = []
    monkeypatch.setattr("time.sleep", asked.append)
    return asked


@pytest.fixture(autouse=True)
def request_cap(monkeypatch):
    """A paginator that does not stop must fail its test, not hang it."""
    send = requests.Session.send
    sent = []

    def capped(self, request, **kwargs):
        sent.append(request.url)
        if len(sent) > MAX_REQUESTS_PER_TEST:
            raise RuntimeError(f"more than {MAX_REQUESTS_PER_TEST} requests in one test: paging does not end")
        return send(self, request, **kwargs)

    monkeypatch.setattr(requests.Session, "send", capped)
    return sent


def _set_now(monkeypatch, iso):
    """Set the clock of the `now_utc()` macro that the manifest uses."""
    assert "now_utc" in jinja._ENVIRONMENT.globals, "the CDK moved its macros: find the new place"
    now = datetime.datetime.strptime(iso, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=datetime.timezone.utc)
    monkeypatch.setitem(jinja._ENVIRONMENT.globals, "now_utc", lambda: now)


def _state(stream, blob):
    return [
        AirbyteStateMessage(
            type=AirbyteStateType.STREAM,
            stream=AirbyteStreamState(
                stream_descriptor=StreamDescriptor(name=stream),
                stream_state=AirbyteStateBlob(**blob),
            ),
        )
    ]


def _read(stream, state=None, config=None, expecting_exception=False):
    config = config or CONFIG
    sync_mode = SyncMode.incremental if state is not None else SyncMode.full_refresh
    catalog = CatalogBuilder().with_stream(ConfiguredAirbyteStreamBuilder().with_name(stream).with_sync_mode(sync_mode)).build()
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=config, catalog=catalog, state=state)
    return read(source, config, catalog, state=state, expecting_exception=expecting_exception)


def _records(output):
    return [r.record.data for r in output.records]


def _final_state(output):
    return output.most_recent_state.stream_state.__dict__


def _calls(requests_mock, url):
    return [r for r in requests_mock.request_history if r.url.split("?")[0] == url]


def _param(requests_mock, url, name):
    return [r.qs.get(name, [None])[0] for r in _calls(requests_mock, url)]


def _run(i, status="completed", pipeline="p1", processed=True):
    stamp = f"2026-12-{(i % 28) + 1:02d}T10:00:{i % 60:02d}"
    return {
        "id": f"run-{i:04d}",
        "filename": f"file-{i}.csv",
        "path": f"acme/in/file-{i}.csv",
        "mimetype": "text/csv",
        "size": 10,
        "status": status,
        "errorMessage": None,
        "metadata": {"recordCount": 2, "format": "csv"},
        "clientId": "conn-1",
        "client": {"name": "Acme"},
        "schemaId": "schema-1",
        "pipelineId": pipeline,
        "pipeline": {"name": "employees", "direction": "inbound"} if pipeline else None,
        "isPipelineDeleted": False,
        "createdAt": f"{stamp}.000Z",
        "updatedAt": f"{stamp}.500Z",
        "processedAt": f"{stamp}.400Z" if processed else None,
    }


def _run_page(runs, page=1, limit=100, total=None):
    total = len(runs) if total is None else total
    return {"data": runs, "total": total, "page": page, "limit": limit, "totalPages": -(-total // limit)}


def _rows(rows, offset=0, limit=10000, total=None):
    total = len(rows) if total is None else total
    return {"data": rows, "pagination": {"total": total, "offset": offset, "limit": limit, "returned": len(rows)}}


# --- spec and catalog -------------------------------------------------------


def test_spec_has_a_secret_key_and_an_optional_start_date():
    spec = MANIFEST["spec"]["connection_specification"]
    assert spec["required"] == ["api_key"]
    assert spec["properties"]["api_key"]["airbyte_secret"] is True
    assert "start_date" in spec["properties"]
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=CONFIG, catalog=None, state=None)
    assert source.spec(None).connectionSpecification["required"] == ["api_key"]


def test_catalog_lists_every_stream_with_its_key_and_cursor():
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=CONFIG, catalog=None, state=None)
    streams = {s.name: s for s in discover(source, CONFIG).catalog.catalog.streams}

    assert sorted(streams) == sorted(STREAMS)
    for name, (primary_key, cursor) in STREAMS.items():
        stream = streams[name]
        assert (stream.source_defined_primary_key or []) == primary_key, name
        if cursor:
            assert stream.default_cursor_field == [cursor], name
            assert SyncMode.incremental in stream.supported_sync_modes, name
            assert stream.json_schema["properties"][cursor]["type"] == "string", name
        else:
            assert stream.supported_sync_modes == [SyncMode.full_refresh], name


def test_connections_declare_the_fields_that_the_api_returns_and_no_other():
    """The schema follows the answer of `GET /connections`. A field that is only an input of the API is not in it."""
    declared = set(MANIFEST["definitions"]["streams"]["connections"]["schema_loader"]["schema"]["properties"])

    assert declared == {
        "id",
        "type",
        "name",
        "createdAt",
        "updatedAt",
        "useHostedSFTP",
        "awsUserName",
        "awsPublicKey",
        "sftpUsername",
        "sftpServerDataId",
        "ipWhitelist",
        "inboundPollingEnabled",
        "lastModifiedById",
        "sftpServer",
        "emailInbox",
    }


def test_every_url_is_https_on_the_one_api_host():
    urls = []

    def walk(node):
        if isinstance(node, dict):
            for key, value in node.items():
                if key == "url" and isinstance(value, str):
                    urls.append(value)
                walk(value)
        elif isinstance(node, list):
            for item in node:
                walk(item)

    walk(MANIFEST)
    assert len(urls) >= 8
    assert all(url.startswith("https://api.sftpsync.io/") for url in urls)
    assert "http_method: POST" not in (Path(__file__).parents[1] / "manifest.yaml").read_text()


# --- check ------------------------------------------------------------------


def _check(config=None):
    config = config or CONFIG
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=config, catalog=None, state=None)
    return source.check(logging.getLogger("airbyte"), config)


@pytest.mark.parametrize("connections", [[{"id": "c1", "name": "Acme"}], []])
def test_check_succeeds_on_the_connections_list_even_when_it_is_empty(requests_mock, connections):
    requests_mock.get(f"{BASE}/connections", json=connections)
    status = _check()

    assert status.status == Status.SUCCEEDED
    assert [r.url for r in requests_mock.request_history] == [f"{BASE}/connections"]
    assert requests_mock.request_history[0].headers["x-api-key"] == "test-key"


def test_check_fails_with_a_wrong_key(requests_mock):
    requests_mock.get(f"{BASE}/connections", status_code=401, json={"message": "Invalid API key", "statusCode": 401})
    status = _check()

    assert status.status == Status.FAILED
    assert "rejected the API key" in status.message


def test_check_fails_with_a_key_that_may_not_read_the_route(requests_mock):
    requests_mock.get(f"{BASE}/connections", status_code=403, json={"message": "Forbidden resource", "statusCode": 403})
    status = _check()

    assert status.status == Status.FAILED
    assert "refused this request" in status.message
    assert "rejected the API key" not in status.message


# --- plain lists ------------------------------------------------------------


@pytest.mark.parametrize("stream", ["connections", "pipelines", "schemas", "webhooks"])
def test_plain_lists_read_the_root_array_with_the_api_headers(requests_mock, stream):
    requests_mock.get(f"{BASE}/{stream}", json=[{"id": "a", "name": "A"}, {"id": "b", "name": "B"}])
    output = _read(stream)

    assert [r["id"] for r in _records(output)] == ["a", "b"]
    assert not output.errors
    calls = _calls(requests_mock, f"{BASE}/{stream}")
    assert len(calls) == 1
    assert calls[0].method == "GET"
    assert calls[0].headers["x-api-key"] == "test-key"
    assert calls[0].headers["FileFeed-Version"] == "2026-05-25"
    assert calls[0].qs == {}


def test_connections_never_emit_a_credential(requests_mock):
    requests_mock.get(
        f"{BASE}/connections",
        json=[
            {
                "id": "c1",
                "type": "SFTP",
                "name": "Acme",
                "awsUserName": "acme",
                "awsPublicKey": "ssh-ed25519 AAAA acme@example.com",
                "awsPassword": "leak-1",
                "sftpPassword": "leak-2",
                "sftpPrivateKey": "leak-3",
                "sftpPassphrase": "leak-4",
                "sftpServer": {
                    "host": "sftp.filefeed.io",
                    "port": 22,
                    "password": "leak-5",
                    "privateKey": "leak-6",
                    "passphrase": "leak-7",
                },
            }
        ],
    )
    (record,) = _records(_read("connections"))

    assert "leak-" not in json.dumps(record)
    assert record["sftpServer"] == {"host": "sftp.filefeed.io", "port": 22}
    assert record["awsPublicKey"].startswith("ssh-ed25519")
    assert record["awsUserName"] == "acme"


def test_webhooks_never_emit_the_secret_or_the_custom_headers(requests_mock):
    requests_mock.get(
        f"{BASE}/webhooks",
        json=[
            {
                "id": "w1",
                "name": "Hook",
                "url": "https://example.com/hook",
                "secret": "leak-1",
                "headers": {"Authorization": "Bearer leak-2"},
            }
        ],
    )
    (record,) = _records(_read("webhooks"))

    assert record == {"id": "w1", "name": "Hook", "url": "https://example.com/hook"}


# --- errors -----------------------------------------------------------------


@pytest.mark.parametrize("status,words", [(401, "rejected the API key"), (403, "refused this request")])
@pytest.mark.parametrize(
    "stream,url",
    [("connections", f"{BASE}/connections"), ("webhooks", f"{BASE}/webhooks"), ("pipeline_runs", RUNS), ("file_arrivals", EVENTS)],
)
def test_a_rejected_key_fails_the_sync_as_a_config_error(requests_mock, status, words, stream, url):
    requests_mock.get(url, status_code=status, json={"message": "Unauthorized", "statusCode": status})
    output = _read(stream, expecting_exception=True)

    assert _records(output) == []
    assert output.errors, "the sync must fail, not finish with zero records"
    errors = [e.trace.error for e in output.errors]
    assert all(e.failure_type == FailureType.config_error for e in errors)
    assert any(words in e.message for e in errors)
    assert len(_calls(requests_mock, url)) == 1, "an auth failure is not retried"


@pytest.mark.parametrize("status,words", [(401, "rejected the API key"), (403, "refused this request")])
def test_a_rejected_key_on_the_rows_of_a_run_fails_the_sync(requests_mock, status, words):
    url = f"{BASE}/files/pipeline-runs/run-0001"
    requests_mock.get(RUNS, json=_run_page([_run(1)]))
    requests_mock.get(url, status_code=status, json={"message": "Unauthorized", "statusCode": status})
    output = _read("pipeline_run_rows", expecting_exception=True)

    assert any(words in e.trace.error.message for e in output.errors)
    assert len(_calls(requests_mock, url)) == 1


@pytest.mark.parametrize(
    "stream,url",
    [("connections", f"{BASE}/connections"), ("pipeline_runs", RUNS), ("webhook_deliveries", DELIVERIES), ("file_arrivals", EVENTS)],
)
@pytest.mark.parametrize("status,message", [(400, "Invalid cursor"), (404, "nope"), (422, "Unprocessable Entity")])
def test_another_4xx_on_a_list_fails_the_sync(requests_mock, stream, url, status, message):
    requests_mock.get(url, status_code=status, json={"message": message, "statusCode": status})
    output = _read(stream, expecting_exception=True)

    assert _records(output) == []
    assert output.errors
    # 400 and 404 fail at once. The CDK retries a status it has no rule for, such as 422, and then fails.
    assert len(_calls(requests_mock, url)) == (6 if status == 422 else 1)


@pytest.mark.parametrize(
    "first",
    [
        {"status_code": 429, "headers": {"Retry-After-short": "1"}, "json": {"message": "ThrottlerException: Too Many Requests"}},
        {"status_code": 429, "headers": {"Retry-After": "1"}},
        {"status_code": 429},
        {"status_code": 500, "json": {"message": "Internal server error"}},
        {"status_code": 503},
    ],
)
def test_rate_limits_and_server_errors_are_retried(requests_mock, first):
    requests_mock.get(f"{BASE}/schemas", [first, {"json": [{"id": "s1"}]}])
    output = _read("schemas")

    assert [r["id"] for r in _records(output)] == ["s1"]
    assert not output.errors
    assert len(_calls(requests_mock, f"{BASE}/schemas")) == 2


@pytest.mark.parametrize("header", ["Retry-After-long", "Retry-After-medium", "Retry-After-short", "Retry-After"])
def test_a_rate_limit_waits_as_long_as_the_header_says(requests_mock, sleeps, header):
    requests_mock.get(f"{BASE}/schemas", [{"status_code": 429, "headers": {header: "7"}}, {"json": [{"id": "s1"}]}])
    output = _read("schemas")

    assert not output.errors
    assert 8.0 in sleeps, "the CDK waits the seconds of the header plus one"


def test_a_rate_limit_without_a_header_backs_off_exponentially(requests_mock, sleeps):
    requests_mock.get(f"{BASE}/schemas", [{"status_code": 429}, {"status_code": 429}, {"json": [{"id": "s1"}]}])
    output = _read("schemas")

    assert not output.errors
    assert [s for s in sleeps if s] == [11.0, 21.0], "factor 5: 5 * 2 and 5 * 4 seconds, plus one each"


def test_a_server_error_that_stays_fails_the_sync_after_the_retries(requests_mock):
    requests_mock.get(f"{BASE}/schemas", status_code=500, json={"message": "Internal server error"})
    output = _read("schemas", expecting_exception=True)

    assert output.errors
    assert len(_calls(requests_mock, f"{BASE}/schemas")) == 6  # one request and max_retries=5


def test_the_rows_of_a_run_are_retried_like_a_list(requests_mock):
    url = f"{BASE}/files/pipeline-runs/run-0001"
    requests_mock.get(RUNS, json=_run_page([_run(1)]))
    requests_mock.get(url, [{"status_code": 503}, {"status_code": 429, "headers": {"Retry-After-short": "1"}}, {"json": _rows([{"n": 1}])}])
    output = _read("pipeline_run_rows")

    assert not output.errors
    assert [r["row"] for r in _records(output)] == [{"n": 1}]
    assert len(_calls(requests_mock, url)) == 3


def test_a_server_error_that_stays_on_the_rows_fails_the_sync_after_the_retries(requests_mock):
    url = f"{BASE}/files/pipeline-runs/run-0001"
    requests_mock.get(RUNS, json=_run_page([_run(1)]))
    requests_mock.get(url, status_code=500, json={"message": "Internal server error"})
    output = _read("pipeline_run_rows", expecting_exception=True)

    assert output.errors
    assert len(_calls(requests_mock, url)) == 6


def test_file_arrivals_are_retried_like_a_list(requests_mock):
    requests_mock.get(EVENTS, [{"status_code": 500}, {"json": {"data": [_event(1, "2026-12-30T10:01:00.000Z")], "nextCursor": None}}])
    output = _read("file_arrivals")

    assert not output.errors
    assert [r["id"] for r in _records(output)] == ["ev-1"]
    assert len(_calls(requests_mock, EVENTS)) == 2


def test_a_server_error_that_stays_on_file_arrivals_fails_the_sync_after_the_retries(requests_mock):
    requests_mock.get(EVENTS, status_code=500, json={"message": "Internal server error"})
    output = _read("file_arrivals", expecting_exception=True)

    assert output.errors
    assert len(_calls(requests_mock, EVENTS)) == 6


# --- pipeline_runs ----------------------------------------------------------


def test_pipeline_runs_page_until_the_first_short_page(requests_mock):
    runs = [_run(i) for i in range(237)]
    requests_mock.get(
        RUNS,
        [
            {"json": _run_page(runs[:100], 1, 100, 237)},
            {"json": _run_page(runs[100:200], 2, 100, 237)},
            {"json": _run_page(runs[200:], 3, 100, 237)},
            {"json": _run_page([], 4, 100, 237)},
        ],
    )
    output = _read("pipeline_runs")

    assert [r["id"] for r in _records(output)] == [r["id"] for r in runs]
    assert _param(requests_mock, RUNS, "page") == ["1", "2", "3"]
    assert _param(requests_mock, RUNS, "limit") == ["100", "100", "100"]


def test_pipeline_runs_stop_on_an_empty_page_when_the_total_is_a_multiple_of_the_page(requests_mock):
    runs = [_run(i) for i in range(100)]
    requests_mock.get(RUNS, [{"json": _run_page(runs, 1, 100, 100)}, {"json": _run_page([], 2, 100, 100)}])
    output = _read("pipeline_runs")

    assert len(_records(output)) == 100
    assert _param(requests_mock, RUNS, "page") == ["1", "2"]


def test_pipeline_runs_incremental_emits_what_changed_and_still_reads_every_page(requests_mock):
    """The list is sorted by createdAt, so a changed run can sit on any page."""
    old = [dict(_run(i), updatedAt="2026-12-01T00:00:00.000Z") for i in range(100)]
    page_two = [dict(_run(100 + i), updatedAt="2026-12-01T00:00:00.000Z") for i in range(50)]
    page_two[7]["updatedAt"] = "2026-12-20T08:00:00.123Z"  # acknowledged later
    page_two[8]["updatedAt"] = "2026-12-10T11:59:05.000Z"  # inside the one minute lookback, near its start
    page_two[9]["updatedAt"] = "2026-12-10T11:58:59.999Z"  # just before the lookback
    requests_mock.get(
        RUNS,
        [{"json": _run_page(old, 1, 100, 150)}, {"json": _run_page(page_two, 2, 100, 150)}, {"json": _run_page([], 3, 100, 150)}],
    )
    output = _read("pipeline_runs", state=_state("pipeline_runs", {"updatedAt": "2026-12-10T12:00:00.000Z"}))

    assert [r["id"] for r in _records(output)] == [page_two[7]["id"], page_two[8]["id"]]
    assert _param(requests_mock, RUNS, "page") == ["1", "2"]
    assert _final_state(output)["updatedAt"] == "2026-12-20T08:00:00.123Z"


def test_pipeline_runs_keep_the_state_when_nothing_changed(requests_mock):
    requests_mock.get(RUNS, json=_run_page([dict(_run(1), updatedAt="2026-12-01T00:00:00.000Z")]))
    output = _read("pipeline_runs", state=_state("pipeline_runs", {"updatedAt": "2026-12-10T12:00:00.000Z"}))

    assert _records(output) == []
    assert _final_state(output)["updatedAt"] == "2026-12-10T12:00:00.000Z"


def test_pipeline_runs_that_change_while_the_list_is_read_are_not_behind_the_cursor(requests_mock, monkeypatch):
    """Run 500 changes after page 1 was read. Run 501 on page 2 changed later still.

    The cursor must not reach the time of run 501, or the change of run 500 is never emitted.
    """
    _set_now(monkeypatch, "2026-12-05T12:00:00Z")
    before = dict(_run(500, status="processing"), updatedAt="2026-12-05T11:50:00.000Z")
    after = dict(_run(500), updatedAt="2026-12-05T12:00:10.000Z")
    late = dict(_run(501), updatedAt="2026-12-05T12:04:50.000Z")
    old = [dict(_run(i), updatedAt="2026-11-01T00:00:00.000Z") for i in range(99)]

    def five_minutes_later(request, context):
        _set_now(monkeypatch, "2026-12-05T12:05:00Z")
        return _run_page([late], 2, total=101)

    requests_mock.get(f"{RUNS}?page=1", json=_run_page([before, *old], 1, total=101))
    requests_mock.get(f"{RUNS}?page=2", json=five_minutes_later)
    first = _read("pipeline_runs", state=_state("pipeline_runs", {"updatedAt": "2026-12-01T00:00:00.000Z"}))

    _set_now(monkeypatch, "2026-12-05T13:05:00Z")
    requests_mock.get(f"{RUNS}?page=1", json=_run_page([after, *old], 1, total=101))
    requests_mock.get(f"{RUNS}?page=2", json=_run_page([late], 2, total=101))
    second = _read("pipeline_runs", state=_state("pipeline_runs", _final_state(first)))

    seen = {(r["id"], r["status"]) for r in _records(first) + _records(second)}
    assert ("run-0500", "completed") in seen
    assert ("run-0501", "completed") in seen


def test_start_date_drops_older_runs(requests_mock):
    runs = [dict(_run(1), updatedAt="2026-06-01T00:00:00.000Z"), dict(_run(2), updatedAt="2026-12-01T00:00:00.000Z")]
    requests_mock.get(RUNS, json=_run_page(runs))
    output = _read("pipeline_runs", config={**CONFIG, "start_date": "2026-09-01T00:00:00Z"})

    assert [r["id"] for r in _records(output)] == ["run-0002"]


# --- pipeline_run_rows ------------------------------------------------------


def test_rows_are_read_for_finished_runs_only_and_carry_their_run(requests_mock):
    runs = [
        _run(1),
        _run(2, status="failed"),
        _run(3, pipeline=None),
        _run(4, status="processing", processed=False),
        _run(5, status="pending", processed=False),
        _run(6, status="delivered", pipeline="p2"),
        _run(7, status="acknowledged"),
        _run(8, status="completed", processed=False),
    ]
    requests_mock.get(RUNS, json=_run_page(runs))
    for i in (1, 6, 7):
        requests_mock.get(f"{BASE}/files/pipeline-runs/run-{i:04d}", json=_rows([{"n": i, "name": "a"}, {"n": i, "name": "b"}]))
    output = _read("pipeline_run_rows")
    records = _records(output)

    assert not output.errors
    requested = sorted(r.url.split("?")[0].rsplit("/", 1)[1] for r in requests_mock.request_history if "/files/" in r.url)
    assert requested == ["run-0001", "run-0006", "run-0007"]
    assert len(records) == 6
    first = next(r for r in records if r["pipelineRunId"] == "run-0006" and r["row"]["name"] == "a")
    assert first == {
        "pipelineRunId": "run-0006",
        "pipelineId": "p2",
        "connectionId": "conn-1",
        "filename": "file-6.csv",
        "pipelineRunProcessedAt": runs[5]["processedAt"],
        "row": {"n": 6, "name": "a"},
    }


def test_a_row_keeps_its_values_and_types(requests_mock):
    row = {
        "employeeId": "1001",
        "zip": "00501",
        "flag": "true",
        "empty": "",
        "nothing": None,
        "text": 'O\'Brien said "hi"\n{{ not a template }}',
        "unicode": "Žarko Ćirić 日本",
        "amount": 118,
        "ratio": 0.5,
        "active": True,
        "nested": {"a": [1, "2", None], "b": {"c": "null"}},
        "row": "a column that is itself named row",
        "pipelineRunId": "a column that collides with a connector field",
    }
    requests_mock.get(RUNS, json=_run_page([_run(1)]))
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0001", json=_rows([row, {}]))
    records = _records(_read("pipeline_run_rows"))

    assert [r["row"] for r in records] == [row, {}]
    assert all(r["pipelineRunId"] == "run-0001" for r in records)
    assert set(records[0]) == {"pipelineRunId", "pipelineId", "connectionId", "filename", "pipelineRunProcessedAt", "row"}


def test_rows_page_by_offset_until_the_first_short_page(requests_mock):
    url = f"{BASE}/files/pipeline-runs/run-0001"
    rows = [{"n": i} for i in range(20005)]
    requests_mock.get(RUNS, json=_run_page([_run(1)]))
    requests_mock.get(
        url,
        [
            {"json": _rows(rows[:10000], 0, 10000, 20005)},
            {"json": _rows(rows[10000:20000], 10000, 10000, 20005)},
            {"json": _rows(rows[20000:], 20000, 10000, 20005)},
            {"json": _rows([], 30000, 10000, 20005)},
        ],
    )
    records = _records(_read("pipeline_run_rows"))

    assert [r["row"]["n"] for r in records] == list(range(20005))
    assert _param(requests_mock, url, "offset") == ["0", "10000", "20000"]
    assert _param(requests_mock, url, "limit") == ["10000", "10000", "10000"]


def test_rows_stop_on_an_empty_page_when_the_total_is_a_multiple_of_the_page(requests_mock):
    url = f"{BASE}/files/pipeline-runs/run-0001"
    requests_mock.get(RUNS, json=_run_page([_run(1)]))
    requests_mock.get(url, [{"json": _rows([{"n": i} for i in range(10000)], 0, 10000, 10000)}, {"json": _rows([], 10000, 10000, 10000)}])
    records = _records(_read("pipeline_run_rows"))

    assert len(records) == 10000
    assert _param(requests_mock, url, "offset") == ["0", "10000"]


def test_rows_read_the_list_of_runs_past_its_first_page(requests_mock):
    """The API returns 10 runs when no `limit` is sent, so the parent list must page as `pipeline_runs` does."""
    not_finished = [_run(i, status="processing", processed=False) for i in range(100)]
    finished = [_run(200), _run(201)]
    requests_mock.get(
        RUNS,
        [{"json": _run_page(not_finished, 1, 100, 102)}, {"json": _run_page(finished, 2, 100, 102)}, {"json": _run_page([], 3, 100, 102)}],
    )
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0200", json=_rows([{"n": 200}]))
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0201", json=_rows([{"n": 201}]))
    output = _read("pipeline_run_rows")

    assert not output.errors
    assert sorted(r["row"]["n"] for r in _records(output)) == [200, 201]
    assert _param(requests_mock, RUNS, "page") == ["1", "2"]
    assert _param(requests_mock, RUNS, "limit") == ["100", "100"]


@pytest.mark.parametrize(
    "status,message",
    [
        (400, "Failed to retrieve file by pipeline run ID: Error retrieving JSON file: The specified key does not exist."),
        (400, "Pipeline run has no associated pipeline"),
        (400, "Cannot resolve storage prefix for this connection"),
        (404, "Pipeline run with ID run-0001 not found"),
    ],
)
def test_a_run_without_a_processed_file_is_skipped(requests_mock, status, message):
    requests_mock.get(RUNS, json=_run_page([_run(1), _run(2)]))
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0001", status_code=status, json={"message": message, "statusCode": status})
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0002", json=_rows([{"n": 2}]))
    output = _read("pipeline_run_rows")

    assert not output.errors
    assert [r["pipelineRunId"] for r in _records(output)] == ["run-0002"]
    assert len(_calls(requests_mock, f"{BASE}/files/pipeline-runs/run-0001")) == 1


@pytest.mark.parametrize(
    "answer",
    [
        {"text": "<html>404 Not Found</html>"},
        {"text": ""},
        {"json": {"message": "Not Found", "error": "Not Found", "statusCode": 404}},
        {"json": {"message": "Cannot GET /files/pipeline-runs/run-0001?offset=0&limit=10000", "error": "Not Found", "statusCode": 404}},
    ],
)
def test_a_404_that_does_not_name_a_deleted_run_fails_the_sync(requests_mock, answer):
    """A 404 of a proxy or of a route that is gone says nothing about the run. Skipping the run would lose it for good."""
    requests_mock.get(RUNS, json=_run_page([_run(1)]))
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0001", status_code=404, **answer)
    output = _read("pipeline_run_rows", expecting_exception=True)

    assert output.errors


def test_another_400_on_the_rows_fails_the_sync(requests_mock):
    url = f"{BASE}/files/pipeline-runs/run-0001"
    requests_mock.get(RUNS, json=_run_page([_run(1)]))
    requests_mock.get(url, status_code=400, json={"message": "Limit must be a valid number", "statusCode": 400})
    output = _read("pipeline_run_rows", expecting_exception=True)

    assert output.errors
    assert len(_calls(requests_mock, url)) == 1, "a bad request is not retried"


@pytest.mark.parametrize(
    "reason",
    [
        "Please reduce your request rate.",
        "connect ETIMEDOUT 10.0.0.1:443",
        "File is too large to process",
        "Can't reach database server",
        "Access Denied",
        "NetworkingError: socket hang up",
        "The specified bucket does not exist",
    ],
)
def test_a_server_error_in_a_400_on_the_rows_fails_the_sync_and_the_next_sync_reads_the_run(requests_mock, reason):
    """The API wraps a storage or server error of this route in a 400. Skipping it would lose the run for good."""
    broken = f"{BASE}/files/pipeline-runs/run-0001"
    error = {"message": TRANSIENT_ROWS_ERROR + reason, "error": "Bad Request", "statusCode": 400}
    run_1 = dict(_run(1), processedAt="2026-12-05T10:00:00.000Z")
    run_2 = dict(_run(2), processedAt="2026-12-05T11:00:00.000Z")
    start = {
        "use_global_cursor": True,
        "state": {"pipelineRunProcessedAt": "2026-12-01T00:00:00.000Z"},
        "parent_state": {"processed_pipeline_runs": {"processedAt": "2026-12-01T00:00:00.000Z"}},
    }
    requests_mock.get(RUNS, json=_run_page([run_2, run_1]))
    requests_mock.get(broken, status_code=400, json=error)
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0002", json=_rows([{"n": 2}]))
    failed = _read("pipeline_run_rows", state=_state("pipeline_run_rows", start), expecting_exception=True)

    assert failed.errors, "the sync must fail: the run was not read"
    assert len(_calls(requests_mock, broken)) == 6, "one request and five retries"
    for message in failed.state_messages:
        parent = message.state.stream.stream_state.__dict__.get("parent_state", {})
        assert parent.get("processed_pipeline_runs", {}).get("processedAt", "") < run_1["processedAt"], "the cursor must not pass the run"

    requests_mock.get(broken, json=_rows([{"n": 1}]))
    again = _read("pipeline_run_rows", state=_state("pipeline_run_rows", start))

    assert not again.errors
    assert sorted(r["row"]["n"] for r in _records(again)) == [1, 2]
    assert _final_state(again)["parent_state"] == {"processed_pipeline_runs": {"processedAt": run_2["processedAt"]}}


def test_a_server_error_in_a_400_on_the_rows_that_passes_is_read_after_a_retry(requests_mock):
    url = f"{BASE}/files/pipeline-runs/run-0001"
    error = {"message": TRANSIENT_ROWS_ERROR + "Please reduce your request rate.", "error": "Bad Request", "statusCode": 400}
    requests_mock.get(RUNS, json=_run_page([_run(1)]))
    requests_mock.get(url, [{"status_code": 400, "json": error}, {"json": _rows([{"n": 1}])}])
    output = _read("pipeline_run_rows")

    assert not output.errors
    assert [r["row"] for r in _records(output)] == [{"n": 1}]
    assert len(_calls(requests_mock, url)) == 2


def test_a_processed_file_that_is_not_a_list_of_rows_gives_no_rows(requests_mock):
    requests_mock.get(RUNS, json=_run_page([_run(1)]))
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0001", json={"summary": {"count": 3}})
    output = _read("pipeline_run_rows")

    assert not output.errors
    assert _records(output) == []


def test_rows_incremental_reads_each_run_once(requests_mock):
    """First sync reads every finished run. The second reads only the runs that finished after it."""
    older = dict(_run(1), processedAt="2026-12-01T10:00:00.100Z")
    boundary = dict(_run(2), processedAt="2026-12-05T10:00:00.867Z")
    requests_mock.get(RUNS, json=_run_page([boundary, older]))
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0001", json=_rows([{"n": 1}]))
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0002", json=_rows([{"n": 2}, {"n": 22}]))
    first = _read("pipeline_run_rows", state=[])

    assert sorted(r["row"]["n"] for r in _records(first)) == [1, 2, 22]
    state = _final_state(first)
    assert state["parent_state"] == {"processed_pipeline_runs": {"processedAt": "2026-12-05T10:00:00.867Z"}}
    assert state["state"] == {"pipelineRunProcessedAt": "2026-12-05T10:00:00.867Z"}
    assert state["use_global_cursor"] is True
    assert "states" not in state or state["states"] == [], "no entry per run: the state must not grow with the number of runs"

    newer = dict(_run(3), processedAt="2026-12-06T09:00:00.001Z")
    still_running = _run(4, status="processing", processed=False)
    requests_mock.reset_mock()
    requests_mock.get(RUNS, json=_run_page([still_running, newer, boundary, older]))
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0003", json=_rows([{"n": 3}]))
    second = _read("pipeline_run_rows", state=_state("pipeline_run_rows", state))

    assert [r["row"]["n"] for r in _records(second)] == [3]
    requested = [r.url.split("?")[0].rsplit("/", 1)[1] for r in requests_mock.request_history if "/files/" in r.url]
    assert requested == ["run-0003"], "the run at the cursor is not read a second time"
    assert _final_state(second)["parent_state"] == {"processed_pipeline_runs": {"processedAt": "2026-12-06T09:00:00.001Z"}}

    requests_mock.reset_mock()
    third = _read("pipeline_run_rows", state=_state("pipeline_run_rows", _final_state(second)))

    assert _records(third) == []
    assert not [r for r in requests_mock.request_history if "/files/" in r.url]
    assert _final_state(third)["parent_state"] == {"processed_pipeline_runs": {"processedAt": "2026-12-06T09:00:00.001Z"}}


def test_rows_of_a_run_that_finishes_later_are_read_by_the_next_sync(requests_mock):
    """A run that is still processing does not move the cursor past itself."""
    done = dict(_run(1), processedAt="2026-12-05T10:00:00.000Z")
    running = dict(_run(2, status="processing", processed=False), createdAt="2026-12-05T10:00:01.000Z")
    requests_mock.get(RUNS, json=_run_page([running, done]))
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0001", json=_rows([{"n": 1}]))
    first = _read("pipeline_run_rows", state=[])

    finished = dict(running, status="completed", processedAt="2026-12-05T10:00:03.000Z")
    requests_mock.get(RUNS, json=_run_page([finished, done]))
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0002", json=_rows([{"n": 2}]))
    second = _read("pipeline_run_rows", state=_state("pipeline_run_rows", _final_state(first)))

    assert [r["row"]["n"] for r in _records(first)] == [1]
    assert [r["row"]["n"] for r in _records(second)] == [2]


def test_a_run_that_is_saved_late_is_not_behind_the_cursor(requests_mock, monkeypatch):
    """`processedAt` is set before the run is saved. A run can show up after a run with a later `processedAt`.

    So a run that finished less than a minute ago waits for the next sync, and the cursor stays behind it.
    """
    old = dict(_run(1), processedAt="2026-12-05T09:00:00.000Z")
    early_but_saved_late = dict(_run(2), processedAt="2026-12-05T10:00:00.300Z")
    late = dict(_run(3), processedAt="2026-12-05T10:00:00.500Z")
    for i in (1, 2, 3):
        requests_mock.get(f"{BASE}/files/pipeline-runs/run-{i:04d}", json=_rows([{"n": i}]))

    _set_now(monkeypatch, "2026-12-05T10:00:05Z")
    requests_mock.get(RUNS, json=_run_page([late, dict(early_but_saved_late, status="processing", processedAt=None), old]))
    first = _read("pipeline_run_rows", state=[])

    assert [r["row"]["n"] for r in _records(first)] == [1]
    assert _final_state(first)["parent_state"] == {"processed_pipeline_runs": {"processedAt": "2026-12-05T09:00:00.000Z"}}

    _set_now(monkeypatch, "2026-12-05T10:01:00Z")
    requests_mock.get(RUNS, json=_run_page([late, early_but_saved_late, old]))
    still_inside_the_minute = _read("pipeline_run_rows", state=_state("pipeline_run_rows", _final_state(first)))

    assert _records(still_inside_the_minute) == [], "10:00:00.300 is not yet a full minute before 10:01:00"

    _set_now(monkeypatch, "2026-12-05T10:01:01Z")
    second = _read("pipeline_run_rows", state=_state("pipeline_run_rows", _final_state(still_inside_the_minute)))

    assert sorted(r["row"]["n"] for r in _records(second)) == [2, 3]
    assert _final_state(second)["parent_state"] == {"processed_pipeline_runs": {"processedAt": "2026-12-05T10:00:00.500Z"}}

    third = _read("pipeline_run_rows", state=_state("pipeline_run_rows", _final_state(second)))

    assert _records(third) == []


def test_a_slow_read_of_the_list_of_runs_does_not_move_the_cursor_past_a_fresh_run(requests_mock, monkeypatch):
    """The margin of one minute counts from the start of the sync, not from the moment a page is read.

    Page 1 shows run 500 inside the last minute. Page 2 comes two minutes later and shows run 501, which finished
    after run 500. When run 501 is read now, the cursor passes run 500 and its rows are lost.
    """
    fresh = dict(_run(500), processedAt="2026-12-05T11:59:30.000Z")
    finished_later = dict(_run(501), processedAt="2026-12-05T11:59:45.000Z")
    old = [dict(_run(i), processedAt="2026-11-01T00:00:00.000Z") for i in range(99)]
    start = {
        "use_global_cursor": True,
        "state": {"pipelineRunProcessedAt": "2026-12-01T00:00:00.000Z"},
        "parent_state": {"processed_pipeline_runs": {"processedAt": "2026-12-01T00:00:00.000Z"}},
    }
    for i in (500, 501):
        requests_mock.get(f"{BASE}/files/pipeline-runs/run-{i:04d}", json=_rows([{"n": i}]))

    def two_minutes_later(request, context):
        _set_now(monkeypatch, "2026-12-05T12:02:00Z")
        return _run_page([finished_later], 2, total=101)

    _set_now(monkeypatch, "2026-12-05T12:00:00Z")
    requests_mock.get(f"{RUNS}?page=1", json=_run_page([fresh, *old], 1, total=101))
    requests_mock.get(f"{RUNS}?page=2", json=two_minutes_later)
    first = _read("pipeline_run_rows", state=_state("pipeline_run_rows", start))
    state = _final_state(first) if first.state_messages else start

    _set_now(monkeypatch, "2026-12-05T13:00:00Z")
    second = _read("pipeline_run_rows", state=_state("pipeline_run_rows", state))

    assert sorted(r["row"]["n"] for r in _records(first) + _records(second)) == [500, 501]


def test_start_date_limits_the_runs_whose_rows_are_read(requests_mock):
    before = dict(_run(1), processedAt="2026-06-01T00:00:00.000Z")
    after = dict(_run(2), processedAt="2026-12-01T00:00:00.000Z")
    requests_mock.get(RUNS, json=_run_page([after, before]))
    requests_mock.get(f"{BASE}/files/pipeline-runs/run-0002", json=_rows([{"n": 2}]))
    output = _read("pipeline_run_rows", config={**CONFIG, "start_date": "2026-09-01T00:00:00Z"})

    assert not output.errors
    assert [r["pipelineRunId"] for r in _records(output)] == ["run-0002"]
    assert not _calls(requests_mock, f"{BASE}/files/pipeline-runs/run-0001")


# --- file_arrivals ----------------------------------------------------------


def _event(i, detected):
    return {
        "id": f"ev-{i}",
        "connectionId": "conn-1",
        "connectionName": "Acme",
        "path": f"inbox/f{i}.csv",
        "filename": f"f{i}.csv",
        "size": 14,
        "etag": "9b2cf535f27731c974343645a3985328",
        "lastModified": "2026-12-30T10:00:00.000Z",
        "detectedAt": detected,
        "inPipelineFolder": False,
    }


def test_file_arrivals_follow_next_cursor_until_it_is_null(requests_mock):
    requests_mock.get(
        EVENTS,
        [
            {"json": {"data": [_event(3, "2026-12-30T10:03:00.000Z")], "nextCursor": "cursor-a"}},
            {"json": {"data": [_event(2, "2026-12-30T10:02:00.000Z")], "nextCursor": "cursor-b"}},
            {"json": {"data": [_event(1, "2026-12-30T10:01:00.000Z")], "nextCursor": None}},
        ],
    )
    output = _read("file_arrivals")

    assert [r["id"] for r in _records(output)] == ["ev-3", "ev-2", "ev-1"]
    assert _param(requests_mock, EVENTS, "cursor") == [None, "cursor-a", "cursor-b"]
    assert _param(requests_mock, EVENTS, "limit") == ["200", "200", "200"]
    assert _param(requests_mock, EVENTS, "from") == ["2020-01-01t00:00:00.000z"] * 3
    assert [sorted(r.qs) for r in _calls(requests_mock, EVENTS)] == [
        ["from", "limit"],
        ["cursor", "from", "limit"],
        ["cursor", "from", "limit"],
    ]


def test_file_arrivals_incremental_asks_the_api_for_newer_events(requests_mock):
    requests_mock.get(EVENTS, json={"data": [_event(9, "2026-12-31T08:00:00.250Z")], "nextCursor": None})
    output = _read("file_arrivals", state=_state("file_arrivals", {"detectedAt": "2026-12-30T10:03:00.351Z"}))

    assert [r["id"] for r in _records(output)] == ["ev-9"]
    # the saved cursor minus the one minute lookback, in the format the API returns
    assert [r.qs["from"][0].upper() for r in _calls(requests_mock, EVENTS)] == ["2026-12-30T10:02:00.351Z"]
    assert _final_state(output)["detectedAt"] == "2026-12-31T08:00:00.250Z"


def test_file_arrivals_start_date_is_sent_as_from(requests_mock):
    requests_mock.get(EVENTS, json={"data": [], "nextCursor": None})
    output = _read("file_arrivals", config={**CONFIG, "start_date": "2026-11-15T00:00:00Z"})

    assert not output.errors
    assert [r.qs["from"][0].upper() for r in _calls(requests_mock, EVENTS)] == ["2026-11-15T00:00:00.000Z"]


def test_file_arrivals_are_empty_when_the_activity_log_is_off(requests_mock):
    requests_mock.get(EVENTS, status_code=404, json={"message": NO_ACTIVITY_LOG, "error": "Not Found", "statusCode": 404})
    output = _read("file_arrivals")

    assert not output.errors
    assert _records(output) == []
    assert len(_calls(requests_mock, EVENTS)) == 1


def test_file_arrivals_keep_the_cursor_when_the_activity_log_is_off(requests_mock):
    requests_mock.get(EVENTS, status_code=404, json={"message": NO_ACTIVITY_LOG, "error": "Not Found", "statusCode": 404})
    output = _read("file_arrivals", state=_state("file_arrivals", {"detectedAt": "2026-12-30T10:03:00.351Z"}))

    assert not output.errors
    assert _final_state(output)["detectedAt"] == "2026-12-30T10:03:00.351Z"


def test_a_404_on_a_later_page_of_file_arrivals_fails_the_sync(requests_mock):
    """The list is newest first. Ending at a 404 on page 2 as a success would move the cursor past every older arrival."""
    later_page = "Cannot GET /storage-events?limit=200&from=2020-01-01T00%3A00%3A00.000Z&cursor=cursor-a"
    requests_mock.get(
        EVENTS,
        [
            {"json": {"data": [_event(3, "2026-12-30T10:03:00.000Z")], "nextCursor": "cursor-a"}},
            {"status_code": 404, "json": {"message": later_page, "error": "Not Found", "statusCode": 404}},
        ],
    )
    output = _read("file_arrivals", state=_state("file_arrivals", {"detectedAt": "2026-12-01T00:00:00.000Z"}), expecting_exception=True)

    assert output.errors, "the sync must fail: the older arrivals were not read"
    assert len(_calls(requests_mock, EVENTS)) == 2
    for message in output.state_messages:
        assert message.state.stream.stream_state.__dict__.get("detectedAt", "") <= "2026-12-01T00:00:00.000Z", "the cursor must not move"


def test_a_404_that_is_not_the_answer_of_a_closed_activity_log_fails_the_sync(requests_mock):
    requests_mock.get(EVENTS, status_code=404, json={"message": "Workspace not found", "error": "Not Found", "statusCode": 404})
    output = _read("file_arrivals", expecting_exception=True)

    assert output.errors


# --- webhook_deliveries -----------------------------------------------------


def _delivery(i, stamp):
    return {
        "id": f"d-{i}",
        "webhookId": "w1",
        "eventType": "FILE_PROCESSED",
        "success": True,
        "statusCode": 200,
        "errorMessage": None,
        "timestamp": stamp,
        "webhookName": "Hook",
        "webhookUrl": "https://example.com/hook",
    }


def test_webhook_deliveries_page_until_the_first_short_page(requests_mock):
    deliveries = [_delivery(i, f"2026-12-{28 - i // 10:02d}T10:00:00.000Z") for i in range(150)]
    requests_mock.get(
        DELIVERIES,
        [
            {"json": {"data": deliveries[:100], "total": 150, "page": 1, "limit": 100, "totalPages": 2}},
            {"json": {"data": deliveries[100:], "total": 150, "page": 2, "limit": 100, "totalPages": 2}},
            {"json": {"data": [], "total": 150, "page": 3, "limit": 100, "totalPages": 2}},
        ],
    )
    output = _read("webhook_deliveries")

    assert len(_records(output)) == 150
    assert _param(requests_mock, DELIVERIES, "page") == ["1", "2"]
    assert _param(requests_mock, DELIVERIES, "limit") == ["100", "100"]


def test_webhook_deliveries_incremental_stops_at_the_first_page_with_a_known_delivery(requests_mock):
    new = [_delivery(i, "2026-12-20T10:00:00.000Z") for i in range(100)]
    mixed = [_delivery(100 + i, "2026-12-19T10:00:00.000Z") for i in range(40)] + [
        _delivery(200 + i, "2026-12-01T10:00:00.000Z") for i in range(60)
    ]
    older = [_delivery(300 + i, "2026-11-01T10:00:00.000Z") for i in range(100)]
    requests_mock.get(
        DELIVERIES,
        [
            {"json": {"data": new, "total": 300, "page": 1, "limit": 100, "totalPages": 3}},
            {"json": {"data": mixed, "total": 300, "page": 2, "limit": 100, "totalPages": 3}},
            {"json": {"data": older, "total": 300, "page": 3, "limit": 100, "totalPages": 3}},
            {"json": {"data": [], "total": 300, "page": 4, "limit": 100, "totalPages": 3}},
        ],
    )
    output = _read("webhook_deliveries", state=_state("webhook_deliveries", {"timestamp": "2026-12-10T00:00:00.000Z"}))

    assert len(_records(output)) == 140
    assert _param(requests_mock, DELIVERIES, "page") == ["1", "2"], "page 3 holds only deliveries that were read before"
    assert _final_state(output)["timestamp"] == "2026-12-20T10:00:00.000Z"


def test_webhook_deliveries_read_one_minute_back_from_the_cursor(requests_mock):
    """A delivery is saved a moment after its timestamp, so the newest ones of the last sync are asked for again."""
    deliveries = [
        _delivery(4, "2026-12-10T12:30:00.000Z"),
        _delivery(3, "2026-12-10T11:59:05.000Z"),  # inside the minute before the cursor
        _delivery(2, "2026-12-10T11:58:59.999Z"),  # before it
        _delivery(1, "2026-12-01T00:00:00.000Z"),
    ]
    requests_mock.get(DELIVERIES, json={"data": deliveries, "total": 4, "page": 1, "limit": 100, "totalPages": 1})
    output = _read("webhook_deliveries", state=_state("webhook_deliveries", {"timestamp": "2026-12-10T12:00:00.000Z"}))

    assert [r["id"] for r in _records(output)] == ["d-4", "d-3"]
    assert _final_state(output)["timestamp"] == "2026-12-10T12:30:00.000Z"


def test_a_delivery_with_no_answer_keeps_its_status_zero(requests_mock):
    failed = dict(_delivery(1, "2026-12-10T12:30:00.000Z"), success=False, statusCode=0, errorMessage="connect ECONNREFUSED")
    requests_mock.get(DELIVERIES, json={"data": [failed], "total": 1, "page": 1, "limit": 100, "totalPages": 1})
    (record,) = _records(_read("webhook_deliveries"))

    assert record["statusCode"] == 0 and record["success"] is False


def test_start_date_drops_older_webhook_deliveries(requests_mock):
    deliveries = [_delivery(2, "2026-12-01T10:00:00.000Z"), _delivery(1, "2026-06-01T10:00:00.000Z")]
    requests_mock.get(DELIVERIES, json={"data": deliveries, "total": 2, "page": 1, "limit": 100, "totalPages": 1})
    output = _read("webhook_deliveries", config={**CONFIG, "start_date": "2026-09-01T00:00:00Z"})

    assert [r["id"] for r in _records(output)] == ["d-2"]
