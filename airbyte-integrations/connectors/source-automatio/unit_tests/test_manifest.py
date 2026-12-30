# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Behaviour tests for manifest.yaml against mocked Automatio responses (https://automatio.ai/api-docs)."""

import logging
from pathlib import Path

import pytest
import yaml

from airbyte_cdk.models import FailureType, Status, SyncMode
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder, ConfiguredAirbyteStreamBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.state_builder import StateBuilder


MANIFEST = yaml.safe_load((Path(__file__).parents[1] / "manifest.yaml").read_text())
API = "https://automatio.ai/api/v1"
SEARCH = f"{API}/tools/web_search"
PAGE = f"{API}/tools/web_read_url"
JOBS = f"{API}/agent/jobs"
CONFIG = {"api_key": "test-key", "queries": ["one", "two"], "urls": ["https://a.example/", "https://b.example/"]}


def _read(stream, config=CONFIG, state=None, sync_mode=SyncMode.full_refresh, expecting_exception=False):
    catalog = CatalogBuilder().with_stream(ConfiguredAirbyteStreamBuilder().with_name(stream).with_sync_mode(sync_mode)).build()
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=config, catalog=catalog, state=state)
    return read(source, config, catalog, state=state, expecting_exception=expecting_exception)


def _records(output):
    return [r.record.data for r in output.records]


def _errors(output):
    return [e.trace.error for e in output.errors]


def _job(number, status="completed", **extra):
    return {
        "jobId": f"job-{number}",
        "title": f"Task {number}",
        "status": status,
        "creditsSpent": 5,
        "createdAt": f"2026-12-0{number}T08:00:00.000Z",
        "updatedAt": f"2026-12-0{number}T09:00:00.000Z",
        **extra,
    }


def _search(request, _context):
    query = request.json()["query"]
    results = [{"url": f"https://{query}.example/{n}", "title": f"{query} {n}", "description": "Text", "content": ""} for n in (1, 2)]
    return {"success": True, "data": {"results": results}}


def _page(request, _context):
    url = request.json()["url"]
    return {
        "success": True,
        "data": {"url": url, "title": "A page", "content": "# A page", "length": 8, "images": []},
        "automatio": {"credits_charged": 1},
    }


def test_search_results_one_request_per_query(requests_mock):
    requests_mock.post(SEARCH, json=_search)
    output = _read("search_results")

    records = _records(output)
    assert not output.errors
    assert {(r["query"], r["url"]) for r in records} == {(q, f"https://{q}.example/{n}") for q in ("one", "two") for n in (1, 2)}
    assert all("content" not in r and r["searched_at"].endswith("Z") for r in records)
    assert sorted(r.json()["query"] for r in requests_mock.request_history) == ["one", "two"]
    assert {r.headers["Authorization"] for r in requests_mock.request_history} == {"Bearer test-key"}


def test_country_and_language_are_sent_only_when_set(requests_mock):
    requests_mock.post(SEARCH, json=_search)
    _read("search_results", {**CONFIG, "queries": ["one"]})
    assert requests_mock.last_request.json() == {"query": "one"}

    _read("search_results", {**CONFIG, "queries": ["one"], "country": "de", "language": "en"})
    assert requests_mock.last_request.json() == {"query": "one", "country": "de", "language": "en"}


def test_a_query_with_quotes_arrives_unchanged(requests_mock):
    query = """it's "quoted" {{ 1 }} \\ 50%"""
    requests_mock.post(SEARCH, json={"success": True, "data": {"results": []}})
    output = _read("search_results", {**CONFIG, "queries": [query]})
    assert not output.errors
    assert requests_mock.last_request.json() == {"query": query}


@pytest.mark.parametrize("stream", ["search_results", "pages"])
def test_no_queries_or_urls_is_an_empty_stream_without_a_request(requests_mock, stream):
    output = _read(stream, {"api_key": "test-key"})
    assert not output.errors
    assert _records(output) == []
    assert requests_mock.request_history == []


def test_pages_have_flat_fields(requests_mock):
    requests_mock.post(PAGE, json=_page)
    output = _read("pages", {**CONFIG, "urls": ["https://a.example/"]})

    assert not output.errors
    (record,) = _records(output)
    assert record.pop("read_at").endswith("Z")
    assert record == {
        "requested_url": "https://a.example/",
        "url": "https://a.example/",
        "title": "A page",
        "content": "# A page",
        "length": 8,
    }


@pytest.mark.parametrize("status", [400, 500])
def test_a_page_that_cannot_be_read_is_left_out_and_logged(requests_mock, status):
    def answer(request, context):
        if "a.example" in request.json()["url"]:
            context.status_code = status
            return {"success": False, "error": "The domain could not be resolved"}
        return _page(request, context)

    requests_mock.post(PAGE, json=answer)
    output = _read("pages")

    assert not output.errors
    assert [r["requested_url"] for r in _records(output)] == ["https://b.example/"]
    assert any("The domain could not be resolved" in log.log.message for log in output.logs)
    assert len(requests_mock.request_history) == 2


@pytest.mark.parametrize("status", [502, 503, 504])
def test_an_outage_retries_the_page_instead_of_leaving_it_out(requests_mock, status):
    outage = {"status_code": status, "json": {"success": False, "error": "Service unavailable"}}
    requests_mock.post(PAGE, [outage, {"json": _page}])
    output = _read("pages", {**CONFIG, "urls": ["https://a.example/"]})

    assert not output.errors
    assert [r["requested_url"] for r in _records(output)] == ["https://a.example/"]
    assert len(requests_mock.request_history) == 2


def test_tasks_follow_the_cursor(requests_mock):
    requests_mock.get(
        JOBS,
        [{"json": {"jobs": [_job(3), _job(2, "running")], "nextCursor": "c1"}}, {"json": {"jobs": [_job(1)], "nextCursor": None}}],
    )
    output = _read("tasks")

    assert not output.errors
    assert [r["jobId"] for r in _records(output)] == ["job-3", "job-2", "job-1"]
    assert [r.qs for r in requests_mock.request_history] == [{"limit": ["100"]}, {"limit": ["100"], "cursor": ["c1"]}]


def test_tasks_incremental_leaves_out_unchanged_tasks(requests_mock):
    never_changed = _job(2, updatedAt=None)
    requests_mock.get(JOBS, json={"jobs": [_job(3), never_changed, _job(1)], "nextCursor": None})
    first = _read("tasks", sync_mode=SyncMode.incremental)
    assert [r["updatedAt"] for r in _records(first)] == ["2026-12-03T09:00:00.000Z", "2026-12-02T08:00:00.000Z", "2026-12-01T09:00:00.000Z"]

    state = StateBuilder().with_stream_state("tasks", {"updatedAt": "2026-12-02T12:00:00.000000Z"}).build()
    second = _read("tasks", state=state, sync_mode=SyncMode.incremental)
    assert [r["jobId"] for r in _records(second)] == ["job-3"]


def test_start_date_leaves_out_older_tasks(requests_mock):
    requests_mock.get(JOBS, json={"jobs": [_job(3), _job(1)], "nextCursor": None})
    output = _read("tasks", {**CONFIG, "start_date": "2026-12-02T00:00:00Z"})
    assert [r["jobId"] for r in _records(output)] == ["job-3"]


def test_task_results_only_for_completed_tasks(requests_mock):
    requests_mock.get(JOBS, json={"jobs": [_job(2, "running"), _job(1)], "nextCursor": None})
    requests_mock.get(f"{API}/agent/job-1", json={"jobId": "job-1", "status": "completed", "result": "Done", "creditsSpent": 5})
    requests_mock.get(f"{API}/agent/job-2", json={"jobId": "job-2", "status": "running"})
    output = _read("task_results")

    assert not output.errors
    assert _records(output) == [{"jobId": "job-1", "status": "completed", "result": "Done", "creditsSpent": 5}]


@pytest.mark.parametrize("status", [401, 402, 403])
def test_a_refusal_fails_as_a_config_error_with_the_api_sentence(requests_mock, status):
    requests_mock.post(SEARCH, status_code=status, json={"error": "Not allowed.", "remedy": {"action": "Do this."}})
    output = _read("search_results", expecting_exception=True)

    assert _records(output) == []
    assert _errors(output)
    assert all(e.failure_type == FailureType.config_error for e in _errors(output))
    text = " ".join(f"{e.message} {e.internal_message}" for e in _errors(output))
    assert "Not allowed. Do this." in text
    assert "test-key" not in text


def test_a_bad_setting_fails_as_a_config_error(requests_mock):
    requests_mock.post(SEARCH, status_code=400, json={"error": "Invalid params"})
    errors = _errors(_read("search_results", expecting_exception=True))
    assert errors and all(e.failure_type == FailureType.config_error for e in errors)


@pytest.mark.parametrize("status", [429, 500, 502, 503, 504])
def test_temporary_failures_are_retried(requests_mock, status):
    requests_mock.get(
        JOBS,
        [
            {"status_code": status, "headers": {"Retry-After": "0"}, "json": {"error": "Later"}},
            {"json": {"jobs": [_job(1)], "nextCursor": None}},
        ],
    )
    output = _read("tasks")
    assert not output.errors
    assert len(_records(output)) == 1


def test_check_reads_only_the_free_endpoint(requests_mock):
    requests_mock.get(f"{API}/me", json={"key": {"name": "Airbyte"}, "capabilities": {}, "limits": {}})
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=CONFIG, catalog=None, state=None)
    assert source.check(logging.getLogger("airbyte"), CONFIG).status == Status.SUCCEEDED
    assert {r.url for r in requests_mock.request_history} == {f"{API}/me"}


def test_check_fails_on_a_refused_key(requests_mock):
    requests_mock.get(f"{API}/me", status_code=401, json={"error": "Invalid API key"})
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=CONFIG, catalog=None, state=None)
    result = source.check(logging.getLogger("airbyte"), CONFIG)
    assert result.status == Status.FAILED
    assert "Invalid API key" in result.message
