# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json

import pytest

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.state_builder import StateBuilder

from .helpers import CONFIG, manifest_path, read_stream


URL = "https://example.trackhs.com/api/pms/reservations"
PARAMS = {"size": "50", "sortColumn": "id", "updatedSince": "1900-01-01T00:00:00+0000"}


def _page(ids: range) -> HttpResponse:
    records = [{"id": i, "updatedAt": "2024-01-01T00:00:00+0000"} for i in ids]
    return HttpResponse(json.dumps({"_embedded": {"reservations": records}, "scroll": "S"}))


def test_reservations_repeated_scroll_token_reads_every_page_once() -> None:
    scroll_request = HttpRequest(URL, query_params={**PARAMS, "scroll": "S"})
    with HttpMocker() as http_mocker:
        http_mocker.get(HttpRequest(URL, query_params={**PARAMS, "scroll": "1"}), _page(range(1, 101)))
        http_mocker.get(scroll_request, [_page(range(101, 201)), _page(range(201, 251)), _page(range(0))])

        output = read_stream("reservations")

        assert sorted(r.record.data["id"] for r in output.records) == list(range(1, 251))
        http_mocker.assert_number_of_calls(scroll_request, 3)


@pytest.mark.parametrize(
    "stream, url, size", [("reservations", URL, "50"), ("reservations_v2", "https://example.trackhs.com/api/v2/pms/reservations", "100")]
)
def test_reservations_expired_scroll_restarts_from_first_page(stream: str, url: str, size: str) -> None:
    params = {**PARAMS, "size": size}
    first_request = HttpRequest(url, query_params={**params, "scroll": "1"})
    scroll_request = HttpRequest(url, query_params={**params, "scroll": "S"})
    expired = HttpResponse(json.dumps({"status": 422, "detail": "Scroll ID has expired."}), status_code=422)
    with HttpMocker() as http_mocker:
        http_mocker.get(first_request, [_page(range(1, 101)), _page(range(1, 101))])
        http_mocker.get(scroll_request, [expired, _page(range(0))])

        output = read_stream(stream)

        assert {r.record.data["id"] for r in output.records} == set(range(1, 101))
        http_mocker.assert_number_of_calls(first_request, 2)
        http_mocker.assert_number_of_calls(scroll_request, 2)
        assert not output.errors


def test_reservations_incremental_expired_scroll_restarts_from_first_page() -> None:
    params = {**PARAMS, "updatedSince": "2024-06-01T00:00:00+0000"}
    first_request = HttpRequest(URL, query_params={**params, "scroll": "1"})
    scroll_request = HttpRequest(URL, query_params={**params, "scroll": "S"})
    expired = HttpResponse(json.dumps({"status": 422, "detail": "Scroll ID has expired."}), status_code=422)
    state = StateBuilder().with_stream_state("reservations", {"updatedAt": "2024-06-01T00:00:00+0000"}).build()
    catalog = CatalogBuilder().with_stream("reservations", SyncMode.incremental).build()
    with HttpMocker() as http_mocker:
        http_mocker.get(first_request, [_page(range(1, 101)), _page(range(1, 101))])
        http_mocker.get(scroll_request, [expired, _page(range(0))])

        source = YamlDeclarativeSource(path_to_yaml=str(manifest_path()), catalog=catalog, config=CONFIG, state=state)
        output = read(source, CONFIG, catalog, state=state)

        assert {r.record.data["id"] for r in output.records} == set(range(1, 101))
        http_mocker.assert_number_of_calls(first_request, 2)
        http_mocker.assert_number_of_calls(scroll_request, 2)
        assert not output.errors


def test_reservations_invalid_page_409_is_still_skipped(monkeypatch) -> None:
    """The scroll-expiry handler must not shadow the existing 409 "Invalid page provided" skip."""
    monkeypatch.setattr("time.sleep", lambda _: None)
    scroll_request = HttpRequest(URL, query_params={**PARAMS, "scroll": "S"})
    invalid_page = HttpResponse(json.dumps({"status": 409, "detail": "Invalid page provided"}), status_code=409)
    with HttpMocker() as http_mocker:
        http_mocker.get(HttpRequest(URL, query_params={**PARAMS, "scroll": "1"}), _page(range(1, 101)))
        http_mocker.get(scroll_request, invalid_page)

        output = read_stream("reservations")

        assert {r.record.data["id"] for r in output.records} == set(range(1, 101))
        assert not output.errors
        http_mocker.assert_number_of_calls(scroll_request, 1)
