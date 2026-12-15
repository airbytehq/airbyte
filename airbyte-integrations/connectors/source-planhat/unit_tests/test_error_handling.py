# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from typing import List

import pytest

from airbyte_cdk.models import FailureType
from airbyte_cdk.test.mock_http import HttpMocker
from unit_tests.conftest import (
    STREAM_ENDPOINTS,
    json_response,
    list_request,
    read_full_refresh,
    records_of,
)


RETRIED_STATUS_CODES = [429, 500, 502, 503, 504]
RATE_LIMIT_AND_SERVER_UNAVAILABLE_STATUS_CODES = [429, 503]
CLIENT_ERROR_STATUS_CODES = [400, 403, 404]
ACCESS_DENIED_STATUS_CODES = [401, 403]
MAX_RETRIES_BEFORE_FAILING = 5
FIRST_BACKOFF_SECONDS_LOWER_BOUND = 5
REJECTED_ACCESS_TOKEN_MESSAGE = "Planhat rejected the access token because it is invalid, expired or revoked."


@pytest.mark.parametrize("retried_status_code", RETRIED_STATUS_CODES)
@pytest.mark.parametrize("stream_name", sorted(STREAM_ENDPOINTS))
def test_stream_retries_once_after_transient_error_then_reads_records(
    http_mocker: HttpMocker, recorded_backoff_seconds: List[float], stream_name: str, retried_status_code: int
) -> None:
    record = {"_id": f"{stream_name}-1"}

    http_mocker.get(list_request(stream_name), [json_response({}, retried_status_code), json_response([record])])

    output = read_full_refresh(stream_name)

    assert records_of(output, stream_name) == [record]
    assert not output.errors

    assert len(recorded_backoff_seconds) == 1
    assert recorded_backoff_seconds[0] >= FIRST_BACKOFF_SECONDS_LOWER_BOUND


@pytest.mark.parametrize("retried_status_code", RATE_LIMIT_AND_SERVER_UNAVAILABLE_STATUS_CODES)
@pytest.mark.parametrize("stream_name", sorted(STREAM_ENDPOINTS))
def test_stream_fails_after_max_retries_with_exponentially_growing_backoff(
    http_mocker: HttpMocker, recorded_backoff_seconds: List[float], stream_name: str, retried_status_code: int
) -> None:
    http_mocker.get(list_request(stream_name), [json_response({}, retried_status_code)] * (MAX_RETRIES_BEFORE_FAILING + 1))

    output = read_full_refresh(stream_name, expecting_exception=True)

    assert records_of(output, stream_name) == []
    assert output.errors

    assert len(recorded_backoff_seconds) == MAX_RETRIES_BEFORE_FAILING

    backoff_growth_factors = [later / earlier for earlier, later in zip(recorded_backoff_seconds, recorded_backoff_seconds[1:])]

    assert all(growth_factor > 1.5 for growth_factor in backoff_growth_factors)


@pytest.mark.parametrize("client_error_status_code", CLIENT_ERROR_STATUS_CODES)
@pytest.mark.parametrize("stream_name", sorted(STREAM_ENDPOINTS))
def test_stream_fails_on_client_error_without_retrying(
    http_mocker: HttpMocker, recorded_backoff_seconds: List[float], stream_name: str, client_error_status_code: int
) -> None:
    http_mocker.get(list_request(stream_name), json_response({"error": "client error"}, client_error_status_code))

    output = read_full_refresh(stream_name, expecting_exception=True)

    assert records_of(output, stream_name) == []
    assert output.errors

    assert recorded_backoff_seconds == []


@pytest.mark.parametrize("access_denied_status_code", ACCESS_DENIED_STATUS_CODES)
@pytest.mark.parametrize("stream_name", sorted(STREAM_ENDPOINTS))
def test_access_denied_fails_the_sync_as_config_error(http_mocker: HttpMocker, stream_name: str, access_denied_status_code: int) -> None:
    http_mocker.get(list_request(stream_name), json_response({"error": "access denied"}, access_denied_status_code))

    output = read_full_refresh(stream_name, expecting_exception=True)

    assert output.errors[-1].trace.error.failure_type == FailureType.config_error


def test_rejected_api_token_is_retried_with_backoff_then_fails_as_config_error(
    http_mocker: HttpMocker, recorded_backoff_seconds: List[float]
) -> None:
    companies_request = list_request("companies")
    http_mocker.get(companies_request, json_response({"message": "Invalid token"}, 401))

    output = read_full_refresh("companies", expecting_exception=True)

    error = output.errors[-1].trace.error
    assert records_of(output, "companies") == []
    assert error.failure_type == FailureType.config_error
    assert REJECTED_ACCESS_TOKEN_MESSAGE in error.message
    assert len(recorded_backoff_seconds) == MAX_RETRIES_BEFORE_FAILING
    http_mocker.assert_number_of_calls(companies_request, MAX_RETRIES_BEFORE_FAILING + 1)


def test_failing_stream_does_not_hide_records_of_a_healthy_stream(http_mocker: HttpMocker) -> None:
    company = {"_id": "company-1"}

    http_mocker.get(list_request("companies"), json_response([company]))
    http_mocker.get(list_request("tasks"), json_response({"error": "Bad Request"}, 400))

    output = read_full_refresh("companies", "tasks", expecting_exception=True)

    assert records_of(output, "companies") == [company]
    assert output.errors
