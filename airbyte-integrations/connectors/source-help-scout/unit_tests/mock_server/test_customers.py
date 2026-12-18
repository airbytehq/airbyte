# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from collections.abc import Iterator
from pathlib import Path
from urllib.parse import urlencode

import pytest

from airbyte_cdk.models import AirbyteStateBlob, AirbyteStateMessage, SyncMode
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse


_STREAM = "customers"
_API = "https://api.helpscout.net"
_CUSTOMERS_URL = f"{_API}/v3/customers"
_START_DATE = "2025-01-01T00:00:00Z"
_CONFIG = {"client_id": "test-id", "client_secret": "test-secret", "start_date": _START_DATE}


@pytest.fixture
def http_mocker() -> Iterator[HttpMocker]:
    with HttpMocker() as mocker:
        mocker.post(
            HttpRequest(
                f"{_API}/v2/oauth2/token",
                body="grant_type=client_credentials&client_id=test-id&client_secret=test-secret",
            ),
            HttpResponse(body=json.dumps({"access_token": "test-token", "expires_in": 3600}), status_code=200),
        )
        yield mocker


def _read_customers(manifest_path: Path, state: list[AirbyteStateMessage]) -> EntrypointOutput:
    catalog = CatalogBuilder().with_stream(_STREAM, SyncMode.incremental).build()
    source = YamlDeclarativeSource(path_to_yaml=str(manifest_path), catalog=catalog, config=_CONFIG, state=state)
    return read(source, config=_CONFIG, catalog=catalog, state=state)


def _page(records: list[dict[str, int | str]], next_url: str | None = None) -> HttpResponse:
    links = {"next": {"href": next_url}} if next_url is not None else {}
    return HttpResponse(body=json.dumps({"_embedded": {"customers": records}, "_links": links}), status_code=200)


def test_customers_follows_v3_next_link(manifest_path: Path, http_mocker: HttpMocker) -> None:
    first_page = HttpRequest(_CUSTOMERS_URL, query_params={"modifiedSince": _START_DATE})
    next_url = f"{_CUSTOMERS_URL}?{urlencode({'modifiedSince': _START_DATE, 'cursor': 'eyJpZCI6MTIzfQ=='})}"
    next_page = HttpRequest(next_url)
    http_mocker.get(first_page, _page([{"id": 123, "updatedAt": "2025-02-02T00:00:00Z"}], next_url))
    http_mocker.get(next_page, _page([{"id": 42, "updatedAt": "2025-02-01T00:00:00Z"}]))

    output = _read_customers(manifest_path, [])

    assert output.errors == []
    assert [message.record.data["id"] for message in output.records] == [123, 42]
    http_mocker.assert_number_of_calls(first_page, 1)
    http_mocker.assert_number_of_calls(next_page, 1)


def test_customers_resumes_from_latest_update_not_last_record(manifest_path: Path, http_mocker: HttpMocker) -> None:
    latest_update = "2025-02-03T00:00:00Z"
    subsequent_update = "2025-02-04T00:00:00Z"
    initial_request = HttpRequest(_CUSTOMERS_URL, query_params={"modifiedSince": _START_DATE})
    resume_request = HttpRequest(_CUSTOMERS_URL, query_params={"modifiedSince": latest_update})
    http_mocker.get(
        initial_request,
        _page(
            [
                {"id": 3, "updatedAt": "2025-02-01T00:00:00Z"},
                {"id": 2, "updatedAt": latest_update},
                {"id": 1, "updatedAt": "2025-02-02T00:00:00Z"},
            ]
        ),
    )
    http_mocker.get(resume_request, _page([{"id": 4, "updatedAt": subsequent_update}]))

    initial = _read_customers(manifest_path, [])

    assert initial.errors == []
    assert [message.record.data["id"] for message in initial.records] == [3, 2, 1]
    state = initial.state_messages[-1].state
    assert state.stream.stream_state == AirbyteStateBlob({"updatedAt": latest_update})

    resumed = _read_customers(manifest_path, [state])

    assert resumed.errors == []
    assert [message.record.data["id"] for message in resumed.records] == [4]
    assert resumed.state_messages[-1].state.stream.stream_state == AirbyteStateBlob({"updatedAt": subsequent_update})
    http_mocker.assert_number_of_calls(initial_request, 1)
    http_mocker.assert_number_of_calls(resume_request, 1)
