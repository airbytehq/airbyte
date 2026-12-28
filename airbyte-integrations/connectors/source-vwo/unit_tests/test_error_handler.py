# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Mock-server tests for VWO stream error handlers."""

import json
from typing import Any, Dict
from unittest import TestCase
from unittest.mock import patch

import pytest

from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.mock_http.request import ANY_QUERY_PARAMS
from unit_tests.conftest import get_source


_STREAM_PATHS = {
    "accounts": "accounts",
    "accounts_feeds": "accounts/current/feeds",
    "users": "accounts/current/users",
    "smartcode": "accounts/current/smartcode",
    "campaigns": "accounts/current/campaigns",
    "custom_widgets": "accounts/current/changesets",
    "thresholds": "accounts/current/thresholds",
    "integrations": "accounts/current/integrations",
    "labels": "accounts/current/labels",
}
_STREAM_NAMES = list(_STREAM_PATHS)
# These streams send endTime={{ now_utc() }}, so their query string changes on every run.
_STREAMS_WITH_NOW_END_TIME = {"accounts", "accounts_feeds", "users", "campaigns", "custom_widgets"}
_STREAM_NAME = "labels"
_BASE_URL = "https://app.vwo.com/api/v2"
_CONFIG = {"api_key": "test-key", "start_date": "2024-01-01T00:00:00Z"}
_LABEL_REQUEST = HttpRequest(
    url=f"{_BASE_URL}/accounts/current/labels",
    query_params={"offset": "0", "limit": "50"},
)


def _label(label_id: int) -> Dict[str, Any]:
    return {"id": label_id, "name": f"label-{label_id}"}


def _labels_response(*labels: Dict[str, Any]) -> HttpResponse:
    return HttpResponse(body=json.dumps({"_data": list(labels)}), status_code=200)


def _request(stream_name: str) -> HttpRequest:
    query_params = ANY_QUERY_PARAMS if stream_name in _STREAMS_WITH_NOW_END_TIME else {"offset": "0", "limit": "50"}
    return HttpRequest(url=f"{_BASE_URL}/{_STREAM_PATHS[stream_name]}", query_params=query_params)


def _read(stream_name: str, expecting_exception: bool = False) -> EntrypointOutput:
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
    return read(
        get_source(config=_CONFIG),
        _CONFIG,
        catalog,
        expecting_exception=expecting_exception,
    )


def _read_labels(expecting_exception: bool = False) -> EntrypointOutput:
    return _read(_STREAM_NAME, expecting_exception=expecting_exception)


@patch("time.sleep", lambda _: None)
class TestVwoErrorHandler(TestCase):
    @HttpMocker()
    def test_labels_records_are_emitted(self, http_mocker: HttpMocker) -> None:
        http_mocker.get(_LABEL_REQUEST, _labels_response(_label(1)))

        output = _read_labels()

        assert [record.record.data["id"] for record in output.records] == [1]
        assert output.errors == []
        http_mocker.assert_number_of_calls(_LABEL_REQUEST, 1)


@pytest.mark.parametrize("stream_name", _STREAM_NAMES)
def test_429_is_retried_then_succeeds(stream_name: str) -> None:
    request = _request(stream_name)
    with HttpMocker() as http_mocker, patch("time.sleep"):
        http_mocker.get(request, [HttpResponse(body="", status_code=429), _labels_response(_label(1))])

        output = _read(stream_name)

        assert [record.record.data["id"] for record in output.records] == [1]
        assert output.errors == []
        http_mocker.assert_number_of_calls(request, 2)


@pytest.mark.parametrize("stream_name", _STREAM_NAMES)
def test_429_exhausts_retries(stream_name: str) -> None:
    request = _request(stream_name)
    with HttpMocker() as http_mocker, patch("time.sleep") as sleep:
        http_mocker.get(request, [HttpResponse(body="", status_code=429) for _ in range(4)])

        output = _read(stream_name, expecting_exception=True)

        error = output.errors[0].trace.error
        assert error.failure_type == FailureType.transient_error
        assert error.message == "API rate limit exceeded."
        # The CDK writes the prefix; the suffix is the configured error_message.
        assert error.internal_message.endswith("Last exception: Rate limits hit")
        assert [call.args[0] for call in sleep.call_args_list if call.args[0] >= 1] == [5, 9, 17]
        http_mocker.assert_number_of_calls(request, 4)
