# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import sys
from pathlib import Path
from unittest import TestCase
from unittest.mock import patch

import pytest
from freezegun import freeze_time

from airbyte_cdk.models import FailureType, Level, SyncMode
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse


_CONNECTOR_DIR = Path(__file__).parent.parent
sys.path.append(str(_CONNECTOR_DIR))

_MANIFEST_PATH = _CONNECTOR_DIR / "manifest.yaml"
_ANNOTATIONS_REQUEST = HttpRequest(url="https://amplitude.com/api/2/annotations")
_CONFIG = {
    "api_key": "an-api-key",
    "secret_key": "a-secret-key",
    "start_date": "2024-01-01T00:00:00Z",
}


def _read_annotations(expecting_exception: bool = False) -> EntrypointOutput:
    catalog = CatalogBuilder().with_stream("annotations", SyncMode.full_refresh).build()
    source = YamlDeclarativeSource(config=_CONFIG, catalog=catalog, state=None, path_to_yaml=str(_MANIFEST_PATH))
    return read(source, _CONFIG, catalog, None, expecting_exception)


class DashboardErrorHandlingTest(TestCase):
    @HttpMocker()
    def test_given_400_when_read_then_config_error_with_amplitude_message(self, http_mocker: HttpMocker) -> None:
        # The body Amplitude returned in airbytehq/airbyte#46712.
        body = {
            "error": {
                "http_code": 400,
                "type": "invalid",
                "message": "Invalid chart definition",
                "metadata": {"details": "Invalid user property country"},
            }
        }
        http_mocker.get(_ANNOTATIONS_REQUEST, HttpResponse(json.dumps(body), status_code=400))

        output = _read_annotations(expecting_exception=True)

        assert output.errors[0].trace.error.failure_type == FailureType.config_error
        assert output.errors[0].trace.error.message == (
            "Amplitude rejected the request (HTTP 400): Invalid chart definition (Invalid user property country)"
        )

    @HttpMocker()
    def test_given_504_when_read_then_retried(self, http_mocker: HttpMocker) -> None:
        http_mocker.get(
            _ANNOTATIONS_REQUEST,
            [HttpResponse("Gateway Timeout", status_code=504), HttpResponse(json.dumps({"data": [{"id": 1, "label": "release"}]}))],
        )

        with patch("time.sleep"):  # skip the retry backoff
            output = _read_annotations()

        assert not output.errors
        assert [message.record.data["id"] for message in output.records] == [1]


_DASHBOARD_CONFIG = {**_CONFIG, "data_region": "Standard Server", "active_users_group_by_country": True}
_INCREMENTAL_STREAMS = ["average_session_length", "active_users"]
_DATE_RESTRICTED = {"type": "date restricted", "message": "Date too far back", "metadata": {"cutoff_date": "2024-01-04"}}


def _dashboard_request(stream: str, start: str, end: str) -> HttpRequest:
    query = {"start": start, "end": end}
    if stream == "active_users":
        query.update({"m": "active", "i": "1", "g": "country"})
        path = "/2/users"
    else:
        path = "/2/sessions/average"
    return HttpRequest(url=f"https://amplitude.com/api{path}", query_params=query)


def _read_dashboard(stream: str, expecting_exception: bool = False, start_date: str = "2024-01-01") -> EntrypointOutput:
    catalog = CatalogBuilder().with_stream(stream, SyncMode.incremental).build()
    config = {**_DASHBOARD_CONFIG, "start_date": f"{start_date}T00:00:00Z"}
    source = YamlDeclarativeSource(config=config, catalog=catalog, state=None, path_to_yaml=str(_MANIFEST_PATH))
    return read(source, config, catalog, None, expecting_exception)


@pytest.mark.parametrize("stream", _INCREMENTAL_STREAMS)
def test_date_restricted_window_entirely_before_cutoff_is_skipped_with_warning(stream: str) -> None:
    request = _dashboard_request(stream, "20240101", "20240102")
    with HttpMocker() as http_mocker, freeze_time("2024-01-02T12:00:00Z"):
        http_mocker.get(request, HttpResponse(json.dumps({"error": _DATE_RESTRICTED}), status_code=403))

        output = _read_dashboard(stream)

        http_mocker.assert_number_of_calls(request, 1)

    assert not output.errors
    assert not output.records
    assert any(
        message.log.level == Level.WARN and "2024-01-04" in message.log.message and "Start Date" in message.log.message
        for message in output.logs
    )


@pytest.mark.parametrize("stream", _INCREMENTAL_STREAMS)
def test_date_restricted_window_straddling_cutoff_is_split_to_read_the_cutoff_day(stream: str) -> None:
    rejected_requests = [
        _dashboard_request(stream, start, end)
        for start, end in [("20240101", "20240104"), ("20240101", "20240102"), ("20240103", "20240104"), ("20240103", "20240103")]
    ]
    allowed_request = _dashboard_request(stream, "20240104", "20240104")
    with HttpMocker() as http_mocker, freeze_time("2024-01-04T12:00:00Z"):
        for request in rejected_requests:
            http_mocker.get(request, HttpResponse(json.dumps(_DATE_RESTRICTED), status_code=403))
        http_mocker.get(
            allowed_request,
            HttpResponse(json.dumps({"data": {"xValues": ["2024-01-04"], "series": [[12]], "seriesLabels": ["1 Day Active"]}})),
        )

        output = _read_dashboard(stream)

        for request in [*rejected_requests, allowed_request]:
            http_mocker.assert_number_of_calls(request, 1)

    assert not output.errors
    metrics = {"statistics": {"1 Day Active": 12}} if stream == "active_users" else {"length": 12}
    assert [message.record.data for message in output.records] == [{"date": "2024-01-04", **metrics}]


@pytest.mark.parametrize("stream", _INCREMENTAL_STREAMS)
@pytest.mark.parametrize(
    "body, start_date, end_date",
    [
        pytest.param({"error": {"type": "forbidden"}}, "2024-01-01", "2024-01-02", id="forbidden"),
        pytest.param({"error": {"type": "date restricted"}}, "2024-01-01", "2024-01-02", id="missing-cutoff"),
        pytest.param({"error": _DATE_RESTRICTED}, "2024-01-04", "2024-01-05", id="cutoff-not-violated"),
    ],
)
def test_other_dashboard_403s_still_fail_with_existing_config_error(stream: str, body: dict, start_date: str, end_date: str) -> None:
    request = _dashboard_request(stream, start_date.replace("-", ""), end_date.replace("-", ""))
    with HttpMocker() as http_mocker, freeze_time(f"{end_date}T12:00:00Z"):
        http_mocker.get(request, HttpResponse(json.dumps(body), status_code=403))

        output = _read_dashboard(stream, expecting_exception=True, start_date=start_date)

        http_mocker.assert_number_of_calls(request, 1)

    assert not output.records
    assert output.errors[0].trace.error.failure_type == FailureType.config_error
    assert output.errors[0].trace.error.message == "Access denied due to lack of permission or invalid API/Secret key or wrong data region."
