# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import pytest

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


_URL_BASE = "https://api.trustpilot.com/v1"
_NOT_EXPIRED = "2099-01-01T00:00:00Z"
_STREAMS = ("configured_business_units", "business_units")

_API_KEY_CREDENTIALS = {"auth_type": "apikey", "client_id": "key"}
_OAUTH_CREDENTIALS = {
    "auth_type": "oauth2.0",
    "client_id": "key",
    "client_secret": "secret",
    "access_token": "access",
    "token_expiry_date": _NOT_EXPIRED,
    "refresh_token": "refresh",
}


def _api_requests(get_source, requests_mock, stream_name: str, credentials: dict, **top_level) -> list:
    config = {"credentials": credentials, "start_date": "2024-01-01T00:00:00Z", "business_units": ["a.com"], **top_level}
    requests_mock.get(f"{_URL_BASE}/business-units/find", json={"id": "BU_A", "displayName": "A"})
    requests_mock.get(f"{_URL_BASE}/business-units/all", json={"businessUnits": [{"id": "BU_A", "displayName": "A"}]})
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()

    output = read(get_source(config, catalog), config, catalog)

    assert not output.errors
    assert [record.record.data["id"] for record in output.records] == ["BU_A"]
    assert requests_mock.request_history
    return requests_mock.request_history


@pytest.mark.parametrize("stream_name", _STREAMS)
def test_api_key_auth_sends_the_api_key_from_credentials(get_source, requests_mock, stream_name):
    for request in _api_requests(get_source, requests_mock, stream_name, _API_KEY_CREDENTIALS):
        assert request.headers["apikey"] == "key"
        assert "Authorization" not in request.headers


@pytest.mark.parametrize("stream_name", _STREAMS)
def test_oauth_sends_the_api_key_from_credentials_with_the_access_token(get_source, requests_mock, stream_name):
    for request in _api_requests(get_source, requests_mock, stream_name, _OAUTH_CREDENTIALS):
        assert request.headers["apikey"] == "key"
        assert request.headers["Authorization"] == "Bearer access"


@pytest.mark.parametrize("stream_name", _STREAMS)
@pytest.mark.parametrize("credentials", [pytest.param(_API_KEY_CREDENTIALS, id="api_key"), pytest.param(_OAUTH_CREDENTIALS, id="oauth")])
def test_top_level_client_id_is_not_used_as_the_api_key(get_source, requests_mock, stream_name, credentials):
    for request in _api_requests(get_source, requests_mock, stream_name, credentials, client_id="top-level-key"):
        assert request.headers["apikey"] == "key"
