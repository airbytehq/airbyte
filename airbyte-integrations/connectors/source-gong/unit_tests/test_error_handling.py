# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Unit tests for the 1.4.0 error-handling semantics in `manifest.yaml`.

Every stream composes the same four response filters:

1. IGNORE on the Gong "no results" message (previously any 404 was ignored;
   now the body must contain "found corresponding to the provided filters").
2. `auth_error_filter`: 401/403 fail immediately with `config_error` so bad
   credentials surface to the user instead of being retried.
3. `rate_limit_filter`: 429 is retried honoring `Retry-After` and flagged as
   RATE_LIMITED so the platform reports the stream as rate limited.
4. `transient_error_filter`: 5xx are retried, honoring `Retry-After`.

Each test runs `read` against mocked Gong endpoints for every stream.
"""

from typing import TypedDict

import pytest
import requests_mock
from _helpers import get_source

from airbyte_cdk.models import FailureType, Level, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read


_CONFIG = {
    "credentials": {
        "auth_type": "APIKey",
        "access_key": "test_access_key",
        "access_key_secret": "test_access_key_secret",
    },
    "start_date": "2024-01-01T00:00:00Z",
}

_API = "https://api.gong.io/v2"
_STARTED = "2024-01-02T10:00:00Z"
_CALLS_RESPONSE = {
    "calls": [{"id": "c1", "started": _STARTED, "isPrivate": False}],
    "records": {"totalRecords": 1, "currentPageSize": 1, "currentPageNumber": 0},
}
_STREAMS = {
    "users": ("GET", "/users", {"users": [{"id": "u1"}]}, "id", "u1"),
    "calls": ("GET", "/calls", _CALLS_RESPONSE, "id", "c1"),
    "extensiveCalls": (
        "POST",
        "/calls/extensive",
        {"calls": [{"metaData": {"id": "e1", "started": _STARTED, "isPrivate": False}}]},
        "id",
        "e1",
    ),
    "scorecards": ("GET", "/settings/scorecards", {"scorecards": [{"scorecardId": "s1"}]}, "scorecardId", "s1"),
    "answeredScorecards": (
        "POST",
        "/stats/activity/scorecards",
        {"answeredScorecards": [{"answeredScorecardId": "a1", "reviewTime": _STARTED}]},
        "answeredScorecardId",
        "a1",
    ),
    "callTranscripts": ("POST", "/calls/transcript", {"callTranscripts": [{"callId": "c1", "transcript": []}]}, "callId", "c1"),
}


class _MockResponse(TypedDict, total=False):
    status_code: int
    headers: dict[str, str]
    json: dict[str, object]


@pytest.fixture
def slept(monkeypatch: pytest.MonkeyPatch) -> list[float]:
    waits: list[float] = []
    monkeypatch.setattr("time.sleep", waits.append)
    return waits


def _read(stream: str, responses: list[_MockResponse], expecting_exception: bool = False) -> tuple[EntrypointOutput, int]:
    method, path, *_ = _STREAMS[stream]
    with requests_mock.Mocker() as mocker:
        if stream == "callTranscripts":
            mocker.get(f"{_API}/calls", json=_CALLS_RESPONSE)
        mocker.register_uri(method, f"{_API}{path}", responses)
        catalog = CatalogBuilder().with_stream(stream, SyncMode.full_refresh).build()
        output = read(get_source(_CONFIG), _CONFIG, catalog, expecting_exception=expecting_exception)
        requests_made = sum(request.method == method and request.path == f"/v2{path}" for request in mocker.request_history)
    return output, requests_made


@pytest.mark.parametrize("stream", list(_STREAMS))
@pytest.mark.parametrize("status_code", [401, 403])
def test_auth_error_fails_immediately_with_config_error(stream: str, status_code: int) -> None:
    output, requests_made = _read(stream, [{"status_code": status_code, "json": {"errors": ["unauthorized"]}}], expecting_exception=True)

    assert requests_made == 1
    assert output.records == []
    assert output.errors, f"expected an error trace for HTTP {status_code}"
    error = output.errors[0].trace.error
    assert error.failure_type == FailureType.config_error
    assert error.message.startswith("Gong rejected the request as unauthorized.")


@pytest.mark.parametrize("stream", list(_STREAMS))
@pytest.mark.parametrize("status_code", [429, 500, 502, 503, 504])
def test_retryable_error_waits_for_retry_after_then_reads(stream: str, status_code: int, slept: list[float]) -> None:
    _, _, ok_body, id_field, record_id = _STREAMS[stream]
    output, requests_made = _read(
        stream,
        [
            {"status_code": status_code, "headers": {"Retry-After": "2"}, "json": {"errors": ["try later"]}},
            {"status_code": 200, "json": ok_body},
        ],
    )

    assert requests_made == 2
    # The CDK adds one second to the server's Retry-After value.
    assert [seconds for seconds in slept if seconds] == [3.0]
    assert [record.record.data[id_field] for record in output.records] == [record_id]
    assert not output.errors


@pytest.mark.parametrize("stream", list(_STREAMS))
def test_not_found_with_no_results_message_is_ignored(stream: str) -> None:
    output, requests_made = _read(
        stream, [{"status_code": 404, "json": {"errors": ["No calls found corresponding to the provided filters"]}}]
    )

    assert requests_made == 1
    assert output.records == []
    assert not output.errors
    assert not [log for log in output.logs if log.log.level == Level.ERROR]


@pytest.mark.parametrize("stream", list(_STREAMS))
def test_not_found_without_no_results_message_is_an_error(stream: str) -> None:
    output, requests_made = _read(stream, [{"status_code": 404, "json": {"errors": ["Call no longer exists"]}}], expecting_exception=True)

    assert requests_made == 1
    assert output.records == []
    assert output.errors, "expected an unmatched 404 to fail the sync instead of being ignored"
    assert output.errors[0].trace.error.failure_type == FailureType.system_error
