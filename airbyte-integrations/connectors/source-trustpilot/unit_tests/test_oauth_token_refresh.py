# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from urllib.parse import parse_qs

import pytest

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


_TOKEN_URL = "https://api.trustpilot.com/v1/oauth/oauth-business-users-for-applications/accesstoken"
_FIND_URL = "https://api.trustpilot.com/v1/business-units/find"
_STREAM = "configured_business_units"
_EXPIRED = "2020-01-01T00:00:00Z"
_NOT_EXPIRED = "2099-01-01T00:00:00Z"
_KEYS_SAVED_BY_0_4_X = ("client_refresh_token", "oauth_access_token", "oauth_token_expiry_date")


def _config(access_token: str, token_expiry_date: str, refresh_token: str, **top_level) -> dict:
    return {
        "credentials": {
            "auth_type": "oauth2.0",
            "client_id": "key",
            "client_secret": "secret",
            "access_token": access_token,
            "token_expiry_date": token_expiry_date,
            "refresh_token": refresh_token,
        },
        "start_date": "2024-01-01T00:00:00Z",
        "business_units": ["a.com"],
        **top_level,
    }


def _read(get_source, requests_mock, config):
    requests_mock.get(_FIND_URL, json={"id": "BU_A", "displayName": "A"})
    catalog = CatalogBuilder().with_stream(_STREAM, SyncMode.full_refresh).build()
    output = read(get_source(config, catalog), config, catalog)
    assert not output.errors
    assert [record.record.data["id"] for record in output.records] == ["BU_A"]
    return output


def _mock_refresh(requests_mock):
    return requests_mock.post(_TOKEN_URL, json={"access_token": "new-access", "refresh_token": "new-refresh", "expires_in": "359999"})


def _bearer_tokens(requests_mock) -> set:
    return {request.headers["Authorization"] for request in requests_mock.request_history if request.url.startswith(_FIND_URL)}


def _last_saved_config(capsys) -> dict:
    messages = [json.loads(line) for line in capsys.readouterr().out.splitlines() if line.startswith('{"type":"CONTROL"')]
    return messages[-1]["control"]["connectorConfig"]["config"]


@pytest.mark.parametrize(
    "top_level",
    [
        pytest.param({}, id="config_from_the_spec"),
        pytest.param(dict.fromkeys(_KEYS_SAVED_BY_0_4_X), id="null_top_level_keys"),
        pytest.param(dict.fromkeys(_KEYS_SAVED_BY_0_4_X, ""), id="empty_top_level_keys"),
    ],
)
def test_refresh_sends_the_refresh_token_from_credentials_and_saves_the_new_tokens_there(get_source, requests_mock, capsys, top_level):
    refresh = _mock_refresh(requests_mock)

    _read(get_source, requests_mock, _config("old-access", _EXPIRED, "entered-refresh", **top_level))

    assert parse_qs(refresh.last_request.text)["refresh_token"] == ["entered-refresh"]
    assert _bearer_tokens(requests_mock) == {"Bearer new-access"}
    saved = _last_saved_config(capsys)
    assert saved["credentials"]["refresh_token"] == "new-refresh"
    assert saved["credentials"]["access_token"] == "new-access"
    assert saved["credentials"]["token_expiry_date"] > "2026"
    assert not set(_KEYS_SAVED_BY_0_4_X) & set(saved)


def test_access_token_that_is_not_expired_is_used_without_a_refresh(get_source, requests_mock):
    refresh = _mock_refresh(requests_mock)

    _read(get_source, requests_mock, _config("entered-access", _NOT_EXPIRED, "entered-refresh"))

    assert not refresh.called
    assert _bearer_tokens(requests_mock) == {"Bearer entered-access"}


def test_tokens_that_0_4_x_saved_at_the_top_level_replace_the_ones_in_credentials(get_source, requests_mock, capsys):
    refresh = _mock_refresh(requests_mock)
    config = _config(
        "old-access",
        _EXPIRED,
        "used-refresh",
        client_refresh_token="rotated-refresh",
        oauth_access_token="rotated-access",
        oauth_token_expiry_date=_EXPIRED,
    )

    _read(get_source, requests_mock, config)

    assert parse_qs(refresh.last_request.text)["refresh_token"] == ["rotated-refresh"]
    saved = _last_saved_config(capsys)
    assert saved["credentials"]["refresh_token"] == "new-refresh"
    assert not set(_KEYS_SAVED_BY_0_4_X) & set(saved)


def test_access_token_that_0_4_x_saved_at_the_top_level_is_used_until_it_expires(get_source, requests_mock, capsys):
    refresh = _mock_refresh(requests_mock)
    config = _config(
        "old-access",
        _EXPIRED,
        "used-refresh",
        client_refresh_token="1234567890",
        oauth_access_token="9876543210",
        oauth_token_expiry_date=_NOT_EXPIRED,
    )

    _read(get_source, requests_mock, config)

    assert not refresh.called
    assert _bearer_tokens(requests_mock) == {"Bearer 9876543210"}
    saved = _last_saved_config(capsys)
    assert saved["credentials"]["refresh_token"] == "1234567890"
    assert saved["credentials"]["access_token"] == "9876543210"
    assert saved["credentials"]["token_expiry_date"] == _NOT_EXPIRED
    assert not set(_KEYS_SAVED_BY_0_4_X) & set(saved)
