# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from pathlib import Path
from threading import Barrier
from types import SimpleNamespace
from typing import Any
from urllib.parse import parse_qs

import pytest
import requests
import requests_mock
import yaml

from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.sources.streams.call_rate import LimiterSession
from airbyte_cdk.sources.streams.http import rate_limiting
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read


_CI_MANIFEST = Path("/airbyte/integration_code/source_declarative_manifest/manifest.yaml")
_MANIFEST = _CI_MANIFEST if _CI_MANIFEST.exists() else Path(__file__).resolve().parents[2] / "manifest.yaml"
_BASE_URL = "https://api.airtable.com/v0"
_TOKEN_URL = "https://airtable.com/oauth2/v1/token"
_TABLE_IDS = ("tbl1", "tbl2")
_ROTATED_TOKEN = {"access_token": "new-access", "refresh_token": "new-refresh", "expires_in": 3600}
_INVALID_TOKEN = {
    "status_code": 401,
    "json": {"error": {"type": "AUTHENTICATION_REQUIRED", "message": "Invalid authentication token"}},
    "headers": {"WWW-Authenticate": 'Bearer error="invalid_token", error_description="The access token is invalid or expired"'},
}


@pytest.fixture
def airtable_api(requests_mock: requests_mock.Mocker) -> requests_mock.Mocker:
    requests_mock.get(
        f"{_BASE_URL}/meta/bases",
        json={"bases": [{"id": "app1", "name": "base", "permissionLevel": "create"}]},
    )
    requests_mock.get(
        f"{_BASE_URL}/meta/bases/app1/tables",
        json={
            "tables": [
                {"id": table_id, "name": table_id, "fields": [{"name": "Name", "type": "singleLineText"}]} for table_id in _TABLE_IDS
            ]
        },
    )
    return requests_mock


@pytest.fixture(autouse=True)
def skip_retry_sleep(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(rate_limiting, "time", SimpleNamespace(sleep=lambda _: None))


def _oauth_credentials() -> dict[str, str]:
    return {
        "auth_method": "oauth2.0",
        "client_id": "client-id",
        "client_secret": "client-secret",
        "access_token": "old-access",
        "refresh_token": "old-refresh",
        "token_expiry_date": "2099-01-01T00:00:00Z",
    }


def _read_tables(credentials: dict[str, str], table_ids: tuple[str, ...] = ("tbl1",)) -> EntrypointOutput:
    config = {"credentials": credentials}
    builder = CatalogBuilder()
    for table_id in table_ids:
        builder.with_stream(f"base/{table_id}/{table_id}", SyncMode.full_refresh)
    catalog = builder.build()
    source = ConcurrentDeclarativeSource(source_config=yaml.safe_load(_MANIFEST.read_text()), config=config, catalog=catalog, state=None)
    return read(source, config, catalog)


def _mock_table(http: requests_mock.Mocker, table_id: str, token: str, **response: object) -> Any:
    return http.get(f"{_BASE_URL}/app1/{table_id}", request_headers={"Authorization": f"Bearer {token}"}, **response)


def _table_records(table_id: str) -> dict[str, list[dict[str, str | dict[str, str]]]]:
    return {"records": [{"id": f"rec-{table_id}", "createdTime": "2024-05-01T00:00:00.000Z", "fields": {"Name": table_id}}]}


def _config_updates(capsys: pytest.CaptureFixture[str]) -> list[dict[str, str]]:
    messages = (json.loads(line) for line in capsys.readouterr().out.splitlines() if line.startswith("{"))
    return [
        message["control"]["connectorConfig"]["config"]["credentials"]
        for message in messages
        if message.get("type") == "CONTROL" and message["control"]["type"] == "CONNECTOR_CONFIG"
    ]


def _assert_config_error(output: EntrypointOutput, message: str) -> None:
    assert not output.records
    (error,) = [msg.trace.error for msg in output.errors if msg.trace.error.stream_descriptor is not None]
    assert error.failure_type == FailureType.config_error
    assert message in error.message


def test_oauth_401_refreshes_retries_and_persists_rotated_token(
    airtable_api: requests_mock.Mocker, capsys: pytest.CaptureFixture[str]
) -> None:
    rejected = _mock_table(airtable_api, "tbl1", "old-access", **_INVALID_TOKEN)
    refresh = airtable_api.post(_TOKEN_URL, json=_ROTATED_TOKEN)
    retried = _mock_table(airtable_api, "tbl1", "new-access", json=_table_records("tbl1"))

    output = _read_tables(_oauth_credentials())

    assert not output.errors, output.get_formatted_error_message()
    assert [record.record.data["_airtable_id"] for record in output.records] == ["rec-tbl1"]
    assert (rejected.call_count, refresh.call_count, retried.call_count) == (1, 1, 1)
    body = parse_qs(refresh.last_request.text)
    assert body["grant_type"] == ["refresh_token"]
    assert body["refresh_token"] == ["old-refresh"]
    (updated_credentials,) = _config_updates(capsys)
    assert updated_credentials["access_token"] == "new-access"
    assert updated_credentials["refresh_token"] == "new-refresh"


def test_concurrent_oauth_401s_share_one_refresh(
    airtable_api: requests_mock.Mocker, monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    rejected = [_mock_table(airtable_api, table_id, "old-access", **_INVALID_TOKEN) for table_id in _TABLE_IDS]
    retried = [_mock_table(airtable_api, table_id, "new-access", json=_table_records(table_id)) for table_id in _TABLE_IDS]
    refresh = airtable_api.post(_TOKEN_URL, json=_ROTATED_TOKEN)
    both_rejected = Barrier(len(_TABLE_IDS), timeout=10)
    send = LimiterSession.send

    def send_with_barrier(session: LimiterSession, request: requests.PreparedRequest, **kwargs: object) -> requests.Response:
        response = send(session, request, **kwargs)
        if response.status_code == 401:
            both_rejected.wait()
        return response

    monkeypatch.setattr(LimiterSession, "send", send_with_barrier)

    output = _read_tables(_oauth_credentials(), _TABLE_IDS)

    assert not output.errors, output.get_formatted_error_message()
    assert sorted(record.record.data["_airtable_id"] for record in output.records) == ["rec-tbl1", "rec-tbl2"]
    assert [call.call_count for call in rejected + retried] == [1, 1, 1, 1]
    assert refresh.call_count == 1
    (updated_credentials,) = _config_updates(capsys)
    assert updated_credentials["refresh_token"] == "new-refresh"


def test_oauth_second_401_fails_without_refreshing_again(airtable_api: requests_mock.Mocker) -> None:
    rejected = _mock_table(airtable_api, "tbl1", "old-access", **_INVALID_TOKEN)
    refresh = airtable_api.post(_TOKEN_URL, json=_ROTATED_TOKEN)
    retried = _mock_table(airtable_api, "tbl1", "new-access", **_INVALID_TOKEN)

    output = _read_tables(_oauth_credentials())

    assert (rejected.call_count, refresh.call_count, retried.call_count) == (1, 1, 1)
    _assert_config_error(output, "Refreshed OAuth access token is rejected by the API.")


@pytest.mark.parametrize("status_code", [400, 401])
def test_oauth_invalid_grant_fails_without_retrying_data(airtable_api: requests_mock.Mocker, status_code: int) -> None:
    rejected = _mock_table(airtable_api, "tbl1", "old-access", **_INVALID_TOKEN)
    refresh = airtable_api.post(_TOKEN_URL, status_code=status_code, json={"error": "invalid_grant"})

    output = _read_tables(_oauth_credentials())

    assert (rejected.call_count, refresh.call_count) == (1, 1)
    _assert_config_error(output, "Refresh token was rejected by the OAuth provider")


def test_pat_401_fails_without_refresh_or_retry(airtable_api: requests_mock.Mocker) -> None:
    rejected = _mock_table(airtable_api, "tbl1", "pat", **_INVALID_TOKEN)
    refresh = airtable_api.post(_TOKEN_URL, status_code=400)

    output = _read_tables({"auth_method": "api_key", "api_key": "pat"})

    assert (rejected.call_count, refresh.call_count) == (1, 0)
    _assert_config_error(output, "Invalid credentials were provided. Please re-authenticate to restore access to Airtable.")
