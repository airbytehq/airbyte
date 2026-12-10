# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import logging
from unittest.mock import patch

import pytest
from conftest import get_source

from airbyte_cdk.models import FailureType, Status, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.utils import AirbyteTracedException


INVALID_SUBDOMAINS = [
    "acme.zendesk.com",
    "https://acme.zendesk.com",
    "acme.example",
    "example.com/path#",
    "acme/path",
    "acme?query",
    "acme#fragment",
    "acme@host",
    "acme:443",
    " acme",
    "acme ",
    "acme name",
    "acme\t",
    "acme\n",
    "acme\r\n",
    "acme\u00a0",
    "acme_1",
    "acmé",
    "-acme",
    "acme-",
    "a" * 64,
    "",
    None,
    123,
    True,
    [],
    {},
]
AUTH_MODES = ["api_token", "oauth2.0", "oauth2_refresh", "legacy_api_token"]
MESSAGE = "Invalid subdomain. Enter only your Zendesk subdomain, for example 'acme' for acme.zendesk.com."
LOGGER = logging.getLogger("airbyte")


def settings(subdomain, auth_mode):
    credentials = {
        "auth_type": auth_mode,
        "email": "user@example.com",
        "api_token": "token",
        "access_token": "access",
        "client_id": "client",
        "client_secret": "secret",
        "refresh_token": "refresh",
        "token_expiry_date": "2000-01-01T00:00:00Z",
    }
    config = {"subdomain": subdomain, "start_date": "2024-01-01T00:00:00Z"}
    if auth_mode == "legacy_api_token":
        return {**config, "access_token": "token", "email": "user@example.com"}
    return {**config, "credentials": credentials}


@pytest.mark.parametrize("subdomain", INVALID_SUBDOMAINS)
@pytest.mark.parametrize("auth_mode", AUTH_MODES)
@pytest.mark.parametrize("operation", ["check", "discover", "read"])
def test_invalid_subdomain_is_rejected_before_http(subdomain, auth_mode, operation):
    config = settings(subdomain, auth_mode)
    with patch("requests.sessions.Session.send", side_effect=AssertionError("Unexpected HTTP request")) as send:
        source = get_source(config)
        if operation == "check":
            result = source.check(LOGGER, config)
            assert result.status == Status.FAILED
            assert MESSAGE in result.message
        else:
            with pytest.raises(AirbyteTracedException) as error:
                if operation == "discover":
                    source.discover(LOGGER, config)
                else:
                    catalog = CatalogBuilder().with_stream("account_overview", SyncMode.full_refresh).build()
                    list(source.read(LOGGER, config, catalog))
            assert error.value.failure_type == FailureType.config_error
            assert error.value.message == MESSAGE
            assert error.value.internal_message is None
        send.assert_not_called()


@pytest.mark.parametrize("subdomain", ["acme", "Acme-123", "12345", "a", "a" * 63])
@pytest.mark.parametrize("auth_mode", AUTH_MODES)
def test_valid_subdomain_keeps_token_and_api_urls(subdomain, auth_mode, requests_mock):
    config = settings(subdomain, auth_mode)
    base = f"https://{subdomain.lower()}.zendesk.com"
    token = requests_mock.post(
        f"{base}/oauth/tokens", json={"access_token": "new-access", "refresh_token": "new-refresh", "expires_in": 7200}
    )
    api = requests_mock.get(f"{base}/api/v2/channels/voice/stats/account_overview", json={"account_overview": {"total_calls": 1}})
    result = get_source(config).check(LOGGER, config)
    assert result.status == Status.SUCCEEDED, result.message
    assert api.called
    assert token.call_count == (1 if auth_mode == "oauth2_refresh" else 0)
    assert config["subdomain"] == subdomain


def test_subdomain_spec_keeps_existing_string_inputs_compatible():
    schema = get_source(settings("acme", "api_token")).spec(LOGGER).connectionSpecification["properties"]["subdomain"]
    assert schema["type"] == "string"
    assert "pattern" not in schema
