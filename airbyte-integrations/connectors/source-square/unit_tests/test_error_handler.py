# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from datetime import datetime, timedelta, timezone

import pytest
import requests_mock
from _helpers import get_source

from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.models import ExpectedOutcome


_STREAMS = (
    "customers",
    "locations",
    "shifts",
    "team_members",
    "team_member_wages",
    "items",
    "categories",
    "discounts",
    "taxes",
    "modifier_list",
    "refunds",
    "inventory",
    "payments",
    "orders",
    "bank_accounts",
    "cash_drawers",
    "loyalty",
)
_CONFIG = {
    "credentials": {
        "auth_type": "API Key",
        "api_key": "test_api_key",
    },
    "is_sandbox": False,
    "include_deleted_objects": False,
}
_AUTHORIZATION_ERROR = "Failed to authorize request. Please update your access token to continue using the source."


@pytest.fixture
def no_sleep(monkeypatch: pytest.MonkeyPatch) -> list[float]:
    slept: list[float] = []
    monkeypatch.setattr("time.sleep", lambda seconds=0, *_args, **_kwargs: slept.append(seconds))
    return slept


def _read_with_every_request_failing(stream_name: str, status_code: int) -> tuple[EntrypointOutput, int]:
    # Starting yesterday limits date-sliced streams to one slice. Orders and cash_drawers hit their parent locations first.
    start_date = (datetime.now(timezone.utc) - timedelta(days=1)).strftime("%Y-%m-%d")
    config = {**_CONFIG, "start_date": start_date}
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
    with requests_mock.Mocker() as mocker:
        mocker.register_uri(requests_mock.ANY, requests_mock.ANY, status_code=status_code, json={})
        output = read(get_source(config), config, catalog, expected_outcome=ExpectedOutcome.EXPECT_EXCEPTION)
    return output, mocker.call_count


@pytest.mark.parametrize("status_code", (403, 404))
@pytest.mark.parametrize("stream_name", _STREAMS)
def test_403_and_404_are_ignored_without_records_or_errors(stream_name: str, status_code: int) -> None:
    output, requests_sent = _read_with_every_request_failing(stream_name, status_code)

    assert requests_sent == 1
    assert output.records == []
    assert output.errors == []


@pytest.mark.parametrize("stream_name", _STREAMS)
def test_401_fails_once_as_config_error_with_auth_message(stream_name: str, no_sleep: list[float]) -> None:
    output, requests_sent = _read_with_every_request_failing(stream_name, 401)

    assert requests_sent == 1
    assert [seconds for seconds in no_sleep if seconds] == []
    error = output.errors[0].trace.error
    assert error.failure_type == FailureType.config_error
    assert error.message == _AUTHORIZATION_ERROR


@pytest.mark.parametrize("stream_name", _STREAMS)
def test_429_is_retried_five_times_with_30_second_backoff(stream_name: str, no_sleep: list[float]) -> None:
    output, requests_sent = _read_with_every_request_failing(stream_name, 429)

    assert requests_sent == 6
    # The CDK adds one second to the configured 30-second constant backoff.
    assert [seconds for seconds in no_sleep if seconds] == [31] * 5
    assert output.errors[0].trace.error.failure_type == FailureType.transient_error
