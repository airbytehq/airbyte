# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from pathlib import Path
from typing import Iterator
from urllib.parse import parse_qs

import pytest
from conftest import get_source
from freezegun import freeze_time
from requests_mock import Mocker
from requests_mock.request import _RequestObjectProxy
from requests_mock.response import _Context

from airbyte_cdk.entrypoint import launch
from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


_CONFIG = {
    "client_id": "test-client-id",
    "client_secret": "test-client-secret",
    "refresh_token": "refresh-0",
    "pardot_business_unit_id": "test-business-unit",
    "start_date": "2024-01-01T00:00:00Z",
}
_CAMPAIGNS_URL = "https://pi.pardot.com/api/v5/objects/campaigns"


def _messages(stdout: str, message_type: str) -> Iterator[dict]:
    for line in stdout.splitlines():
        if line.startswith("{"):
            message = json.loads(line)
            if message.get("type") == message_type:
                yield message


def _updated_config(stdout: str) -> dict:
    [control] = [message["control"] for message in _messages(stdout, "CONTROL")]
    assert control["type"] == "CONNECTOR_CONFIG"
    return control["connectorConfig"]["config"]


def _check(config: dict, config_path: Path) -> None:
    config_path.write_text(json.dumps(config))
    launch(get_source(config.copy()), ["check", "--config", str(config_path)])


@pytest.mark.parametrize(("is_sandbox", "rotates"), [(False, True), (True, False)])
def test_refresh_token_across_check_and_read(
    is_sandbox: bool, rotates: bool, requests_mock: Mocker, capsys: pytest.CaptureFixture[str], tmp_path: Path
) -> None:
    domain = "test" if is_sandbox else "login"
    config = {**_CONFIG, "is_sandbox": is_sandbox}
    current_refresh_token = config["refresh_token"]
    refresh_requests = []
    rejected_tokens = []

    def refresh(request: _RequestObjectProxy, context: _Context) -> dict[str, str]:
        nonlocal current_refresh_token
        form = parse_qs(request.text)
        [submitted_token] = form.pop("refresh_token")
        assert form == {
            "grant_type": ["refresh_token"],
            "client_id": [config["client_id"]],
            "client_secret": [config["client_secret"]],
        }
        refresh_requests.append(submitted_token)
        if submitted_token != current_refresh_token:
            rejected_tokens.append(submitted_token)
            context.status_code = 400
            return {"error": "invalid_grant", "error_description": "expired access/refresh token"}

        response = {"access_token": f"access-{len(refresh_requests)}"}
        if rotates:
            current_refresh_token = f"refresh-{len(refresh_requests)}"
            response["refresh_token"] = current_refresh_token
        return response

    requests_mock.post(f"https://{domain}.salesforce.com/services/oauth2/token", json=refresh)
    for run in (1, 2):
        requests_mock.get(
            _CAMPAIGNS_URL,
            request_headers={"Authorization": f"Bearer access-{run}", "Pardot-Business-Unit-Id": config["pardot_business_unit_id"]},
            json={"values": [{"id": run}], "nextPageUrl": None},
        )

    with freeze_time("2025-01-01T00:00:00Z"):
        _check(config, tmp_path / "config.json")
    check_stdout = capsys.readouterr().out
    [status] = list(_messages(check_stdout, "CONNECTION_STATUS"))
    assert status["connectionStatus"]["status"] == "SUCCEEDED"
    saved_config = _updated_config(check_stdout)
    assert saved_config["access_token"] == "access-1"
    assert saved_config["refresh_token"] == ("refresh-1" if rotates else "refresh-0")

    catalog = CatalogBuilder().with_stream("campaigns", SyncMode.incremental).build()
    with freeze_time("2025-01-01T01:01:00Z"):
        output = read(get_source(saved_config, catalog), saved_config, catalog)
    assert not output.errors
    assert [record.record.data["id"] for record in output.records] == [2]
    updated_config = _updated_config(capsys.readouterr().out)
    assert updated_config["access_token"] == "access-2"
    assert updated_config["refresh_token"] == ("refresh-2" if rotates else "refresh-0")
    assert refresh_requests == ["refresh-0", "refresh-1" if rotates else "refresh-0"]
    assert not rejected_tokens

    if rotates:
        with freeze_time("2025-01-01T01:01:00Z"):
            _check(config, tmp_path / "config.json")
        stale_stdout = capsys.readouterr().out
        [status] = list(_messages(stale_stdout, "CONNECTION_STATUS"))
        assert status["connectionStatus"]["status"] == "FAILED"
        assert rejected_tokens == ["refresh-0"]
        assert not list(_messages(stale_stdout, "CONTROL"))
