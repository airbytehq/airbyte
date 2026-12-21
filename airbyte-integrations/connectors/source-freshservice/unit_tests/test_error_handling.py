# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from pathlib import Path

import pytest

from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.mock_http.request import ANY_QUERY_PARAMS
from airbyte_cdk.test.models import ExpectedOutcome


CONFIG = {"domain_name": "example.freshservice.com", "api_key": "test-api-key", "start_date": "2024-01-01T00:00:00Z"}
BASE_URL = "https://example.freshservice.com/api/v2"


def parent_ticket_response() -> HttpResponse:
    return HttpResponse(body=json.dumps({"tickets": [{"id": 1, "updated_at": "2024-01-02T00:00:00Z"}]}))


@pytest.mark.parametrize(
    "stream_name,status_code", [("tickets", 403), ("requested_items", 403), ("requested_items", 404), ("requested_items", 429)]
)
def test_read_with_error_response(manifest_path: Path, monkeypatch: pytest.MonkeyPatch, stream_name: str, status_code: int) -> None:
    slept: list[float] = []
    monkeypatch.setattr("time.sleep", slept.append)
    monkeypatch.delenv("REQUEST_CACHE_PATH", raising=False)
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
    source = YamlDeclarativeSource(path_to_yaml=str(manifest_path), config=CONFIG, catalog=catalog)
    tickets_request = HttpRequest(url=f"{BASE_URL}/tickets", query_params=ANY_QUERY_PARAMS)
    with HttpMocker() as http_mocker:
        if stream_name == "requested_items":
            http_mocker.get(tickets_request, parent_ticket_response())
            error_request = HttpRequest(url=f"{BASE_URL}/tickets/1/requested_items", query_params=ANY_QUERY_PARAMS)
        else:
            error_request = tickets_request
        error_response = HttpResponse(body="{}", status_code=status_code, headers={"Retry-After": "9"})
        if status_code == 429:
            http_mocker.get(error_request, [error_response, HttpResponse(body='{"requested_items": [{"id": 2}]}')])
        else:
            http_mocker.get(error_request, error_response)

        output = read(source, CONFIG, catalog)

        assert not output.errors
        records = []
        for message in output.records:
            assert message.record is not None
            records.append(message.record.data)
        assert records == ([{"id": 2}] if status_code == 429 else [])
        http_mocker.assert_number_of_calls(error_request, 2 if status_code == 429 else 1)
        assert [delay for delay in slept if delay] == ([10] if status_code == 429 else [])
        if status_code == 404:
            assert "No data collected" in [message.log.message for message in output.logs if message.log is not None]


@pytest.mark.parametrize(
    "stream_name,forbidden_path",
    [
        ("tickets", "/tickets"),
        ("problems", "/problems"),
        ("changes", "/changes"),
        ("releases", "/releases"),
        ("requesters", "/requesters"),
        ("agents", "/agents"),
        ("locations", "/locations"),
        ("products", "/products"),
        ("vendors", "/vendors"),
        ("assets", "/assets"),
        ("software", "/applications"),
        ("purchase_orders", "/purchase_orders"),
        ("satisfaction_survey_responses", "/tickets"),
        ("satisfaction_survey_responses", "/tickets/1/csat_response"),
        ("requested_items", "/tickets"),
        ("requested_items", "/tickets/1/requested_items"),
    ],
)
def test_read_skips_403_on_every_live_requester(
    manifest_path: Path, monkeypatch: pytest.MonkeyPatch, stream_name: str, forbidden_path: str
) -> None:
    monkeypatch.delenv("REQUEST_CACHE_PATH", raising=False)
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
    source = YamlDeclarativeSource(path_to_yaml=str(manifest_path), config=CONFIG, catalog=catalog)
    forbidden_request = HttpRequest(url=f"{BASE_URL}{forbidden_path}", query_params=ANY_QUERY_PARAMS)
    with HttpMocker() as http_mocker:
        if forbidden_path.startswith("/tickets/1/"):
            http_mocker.get(HttpRequest(url=f"{BASE_URL}/tickets", query_params=ANY_QUERY_PARAMS), parent_ticket_response())
        http_mocker.get(forbidden_request, HttpResponse(body="{}", status_code=403))

        output = read(source, CONFIG, catalog)

        assert not output.errors
        assert output.records == []
        http_mocker.assert_number_of_calls(forbidden_request, 1)


def test_read_retries_persistent_500_five_times_then_fails(manifest_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    slept: list[float] = []
    monkeypatch.setattr("time.sleep", slept.append)
    monkeypatch.delenv("REQUEST_CACHE_PATH", raising=False)
    catalog = CatalogBuilder().with_stream("tickets", SyncMode.full_refresh).build()
    source = YamlDeclarativeSource(path_to_yaml=str(manifest_path), config=CONFIG, catalog=catalog)
    tickets_request = HttpRequest(url=f"{BASE_URL}/tickets", query_params=ANY_QUERY_PARAMS)
    with HttpMocker() as http_mocker:
        http_mocker.get(tickets_request, HttpResponse(body="{}", status_code=500))

        output = read(source, CONFIG, catalog, expected_outcome=ExpectedOutcome.EXPECT_EXCEPTION)

        http_mocker.assert_number_of_calls(tickets_request, 6)
    assert output.records == []
    ticket_errors = [
        message.trace.error
        for message in output.errors
        if message.trace is not None
        and message.trace.error is not None
        and message.trace.error.stream_descriptor is not None
        and message.trace.error.stream_descriptor.name == "tickets"
    ]
    assert [error.failure_type for error in ticket_errors] == [FailureType.transient_error]
    assert [delay for delay in slept if delay] == [1, 2, 4, 8, 16]
