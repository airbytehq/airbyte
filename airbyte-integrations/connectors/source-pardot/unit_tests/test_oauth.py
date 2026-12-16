# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from pathlib import Path
from urllib.parse import parse_qs

import pytest
from conftest import get_source
from freezegun import freeze_time
from requests_mock import Mocker
from requests_mock.adapter import _Matcher
from requests_mock.request import _RequestObjectProxy
from requests_mock.response import _Context

from airbyte_cdk.entrypoint import launch
from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.models.scenario import ExpectedOutcome


_CONFIG = {
    "client_id": "test-client-id",
    "client_secret": "test-client-secret",
    "refresh_token": "refresh-0",
    "pardot_business_unit_id": "test-business-unit",
    "start_date": "2024-01-01T00:00:00Z",
}
_TOKEN_URL = "https://{domain}.salesforce.com/services/oauth2/token"
_CAMPAIGNS_URL = "https://pi.pardot.com/api/v5/objects/campaigns"
_INVALID_GRANT = {"error": "invalid_grant", "error_description": "expired access/refresh token"}
_INVALID_GRANT_MESSAGE = (
    "Refresh token was rejected by the OAuth provider (invalid, expired, or already used). "
    "Re-authenticate this source's credentials in its connection settings. Provider error: invalid_grant"
)


def _messages(stdout: str, message_type: str) -> list[dict]:
    messages = (json.loads(line) for line in stdout.splitlines() if line.startswith("{"))
    return [message for message in messages if message.get("type") == message_type]


def _updated_configs(stdout: str) -> list[dict]:
    return [
        control["connectorConfig"]["config"]
        for message in _messages(stdout, "CONTROL")
        if (control := message["control"])["type"] == "CONNECTOR_CONFIG"
    ]


def _check(config: dict, config_path: Path) -> None:
    config_path.write_text(json.dumps(config))
    launch(get_source(config.copy()), ["check", "--config", str(config_path)])


def _mock_refresh_endpoint(requests_mock: Mocker, config: dict, domain: str, *, rotates: bool) -> tuple[_Matcher, list[str]]:
    current_refresh_token: str | None = config["refresh_token"]
    spent_refresh_tokens: set[str] = set()
    refresh_requests: list[str] = []

    def refresh(request: _RequestObjectProxy, context: _Context) -> dict[str, str]:
        nonlocal current_refresh_token
        form = parse_qs(request.text, keep_blank_values=True)
        [submitted_token] = form.pop("refresh_token")
        assert form == {
            "grant_type": ["refresh_token"],
            "client_id": [config["client_id"]],
            "client_secret": [config["client_secret"]],
        }
        refresh_requests.append(submitted_token)
        if submitted_token != current_refresh_token:
            if submitted_token in spent_refresh_tokens:
                current_refresh_token = None
            context.status_code = 400
            return _INVALID_GRANT

        response = {"access_token": f"access-{len(refresh_requests)}"}
        if rotates:
            spent_refresh_tokens.add(submitted_token)
            current_refresh_token = f"refresh-{len(refresh_requests)}"
            response["refresh_token"] = current_refresh_token
        return response

    token_request = requests_mock.post(_TOKEN_URL.format(domain=domain), complete_qs=True, json=refresh)
    return token_request, refresh_requests


@pytest.mark.parametrize(("domain", "rotates"), [("login", True), ("test", False)], ids=["production-rotation", "sandbox-no-rotation"])
def test_refresh_token_across_check_and_read(
    domain: str, rotates: bool, requests_mock: Mocker, capsys: pytest.CaptureFixture[str], tmp_path: Path
) -> None:
    config = {**_CONFIG, "is_sandbox": domain == "test"}
    token_request, refresh_requests = _mock_refresh_endpoint(requests_mock, config, domain, rotates=rotates)
    campaigns_requests = [
        requests_mock.get(
            _CAMPAIGNS_URL,
            request_headers={"Authorization": f"Bearer access-{run}", "Pardot-Business-Unit-Id": config["pardot_business_unit_id"]},
            json={"values": [{"id": run, "updatedAt": "2024-01-01T01:00:00Z"}], "nextPageUrl": None},
        )
        for run in (1, 2)
    ]

    with freeze_time("2025-01-01T00:00:00Z"):
        _check(config, tmp_path / "config.json")
    check_stdout = capsys.readouterr().out
    [status] = _messages(check_stdout, "CONNECTION_STATUS")
    assert status["connectionStatus"]["status"] == "SUCCEEDED"
    check_configs = _updated_configs(check_stdout)

    catalog = CatalogBuilder().with_stream("campaigns", SyncMode.incremental).build()
    saved_config = check_configs[0] if check_configs else config
    with freeze_time("2025-01-01T01:01:00Z"):
        output = read(get_source(saved_config.copy(), catalog), saved_config, catalog)

    assert not output.errors, [message.trace.error.internal_message for message in output.errors]
    assert [record.record.data["id"] for record in output.records] == [2]
    assert token_request.call_count == 2
    assert [matcher.call_count for matcher in campaigns_requests] == [1, 1]
    expected_refresh_1 = "refresh-1" if rotates else "refresh-0"
    expected_refresh_2 = "refresh-2" if rotates else "refresh-0"
    assert refresh_requests == ["refresh-0", expected_refresh_1]
    assert len(check_configs) == 1, "check did not emit exactly one CONNECTOR_CONFIG control message"
    [check_config] = check_configs
    assert check_config["access_token"] == "access-1"
    assert check_config["refresh_token"] == expected_refresh_1
    [read_config] = _updated_configs(capsys.readouterr().out)
    assert read_config["access_token"] == "access-2"
    assert read_config["refresh_token"] == expected_refresh_2


def test_first_read_after_create_fails_when_check_update_is_discarded(
    requests_mock: Mocker, capsys: pytest.CaptureFixture[str], tmp_path: Path, sleeps: list[float]
) -> None:
    """Document the platform limitation when check runs before the source has an ID."""
    config = {**_CONFIG, "is_sandbox": False}
    _, refresh_requests = _mock_refresh_endpoint(requests_mock, config, "login", rotates=True)
    campaigns_request = requests_mock.get(
        _CAMPAIGNS_URL,
        request_headers={"Authorization": "Bearer access-1", "Pardot-Business-Unit-Id": config["pardot_business_unit_id"]},
        json={"values": [{"id": 1, "updatedAt": "2024-01-01T01:00:00Z"}], "nextPageUrl": None},
    )
    _check(config, tmp_path / "config.json")
    check_stdout = capsys.readouterr().out
    [status] = _messages(check_stdout, "CONNECTION_STATUS")
    assert status["connectionStatus"]["status"] == "SUCCEEDED"
    [check_config] = _updated_configs(check_stdout)
    assert check_config["refresh_token"] == "refresh-1"

    catalog = CatalogBuilder().with_stream("campaigns", SyncMode.incremental).build()
    output = read(get_source(config, catalog), config, catalog, expected_outcome=ExpectedOutcome.EXPECT_EXCEPTION)

    assert output.errors
    error = output.errors[0].trace.error
    assert error.failure_type == FailureType.config_error
    assert error.message == _INVALID_GRANT_MESSAGE
    assert not _updated_configs(capsys.readouterr().out)
    assert refresh_requests == ["refresh-0", "refresh-0"]
    assert campaigns_request.call_count == 1
    assert sleeps == []


def test_read_refreshes_rejected_saved_access_token(requests_mock: Mocker, capsys: pytest.CaptureFixture[str], sleeps: list[float]) -> None:
    config = {
        **_CONFIG,
        "is_sandbox": False,
        "access_token": "rejected-access",
        "token_expiry_date": "2025-01-01T01:00:00Z",
    }
    headers = {"Pardot-Business-Unit-Id": config["pardot_business_unit_id"]}
    requests_mock.get(
        _CAMPAIGNS_URL,
        request_headers={**headers, "Authorization": "Bearer rejected-access"},
        status_code=401,
        json={"code": 184, "message": "access_token is invalid, unknown, or malformed"},
    )
    token_request = requests_mock.post(
        _TOKEN_URL.format(domain="login"), complete_qs=True, json={"access_token": "new-access", "refresh_token": "refresh-1"}
    )
    requests_mock.get(
        _CAMPAIGNS_URL,
        request_headers={**headers, "Authorization": "Bearer new-access"},
        json={"values": [{"id": 1, "updatedAt": "2024-01-01T01:00:00Z"}], "nextPageUrl": None},
    )
    catalog = CatalogBuilder().with_stream("campaigns", SyncMode.incremental).build()

    output = read(get_source(config, catalog), config, catalog)

    assert not output.errors, [message.trace.error.internal_message for message in output.errors]
    assert [record.record.data["id"] for record in output.records] == [1]
    assert [request.method for request in requests_mock.request_history] == ["GET", "POST", "GET"]
    assert parse_qs(token_request.last_request.text) == {
        "grant_type": ["refresh_token"],
        "client_id": [config["client_id"]],
        "client_secret": [config["client_secret"]],
        "refresh_token": ["refresh-0"],
    }
    [updated_config] = _updated_configs(capsys.readouterr().out)
    assert updated_config["access_token"] == "new-access"
    assert updated_config["refresh_token"] == "refresh-1"
    assert sleeps == [2]


def test_invalid_grant_is_a_config_error(requests_mock: Mocker, capsys: pytest.CaptureFixture[str]) -> None:
    token_request = requests_mock.post(_TOKEN_URL.format(domain="login"), complete_qs=True, status_code=400, json=_INVALID_GRANT)
    catalog = CatalogBuilder().with_stream("campaigns", SyncMode.incremental).build()
    config = {**_CONFIG, "is_sandbox": False}

    output = read(get_source(config, catalog), config, catalog, expected_outcome=ExpectedOutcome.EXPECT_EXCEPTION)

    assert output.errors
    error = output.errors[0].trace.error
    assert error.failure_type == FailureType.config_error
    assert error.message == _INVALID_GRANT_MESSAGE
    assert not _updated_configs(capsys.readouterr().out)
    assert token_request.call_count == 1
