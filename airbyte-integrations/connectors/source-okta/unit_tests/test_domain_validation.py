# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from unittest.mock import Mock, patch

import pytest
from conftest import get_source
from test_manifest import START, read_stream

from airbyte_cdk.models import FailureType, Status
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.utils import AirbyteTracedException


ACCEPTED_DOMAINS = ["tenant", "Tenant-123", "12345", "a", "a" * 63]
REJECTED_DOMAINS = [
    "example.com/",
    "example.com?",
    "example.com#",
    "example.com@tenant",
    "tenant.okta.com",
    "https://tenant.okta.com",
    "tenant/path",
    "tenant?query",
    "tenant#fragment",
    "tenant@host",
    " tenant",
    "tenant ",
    "tenant name",
    "tenant\t",
    "tenant\n",
    "tenant\r\n",
    "tenant\u00a0",
    "tenant_1",
    "ténant",
    "-tenant",
    "tenant-",
    "a" * 64,
    "",
    None,
    123,
    True,
    [],
    {},
]


def settings(domain):
    return {
        "domain": domain,
        "start_date": START,
        "credentials": {"auth_type": "oauth2.0", "client_id": "client", "client_secret": "secret", "refresh_token": "refresh"},
    }


def test_domain_spec_keeps_existing_string_inputs_compatible():
    schema = get_source(settings("tenant")).spec(Mock()).connectionSpecification["properties"]["domain"]
    assert schema["type"] == "string"
    assert "pattern" not in schema


@pytest.mark.parametrize("domain", REJECTED_DOMAINS)
def test_runtime_rejects_invalid_domain_before_building_streams(domain):
    config = settings(domain)
    source = get_source(config)
    with patch("requests.sessions.Session.send", side_effect=AssertionError("Unexpected HTTP request")) as send:
        with pytest.raises(AirbyteTracedException) as error:
            source.streams(config)
    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == (
        "Configuration field 'domain' does not match the required format. "
        "Enter a single Okta tenant name with letters, digits, and internal hyphens."
    )
    assert error.value.internal_message is None
    send.assert_not_called()


@pytest.mark.parametrize("domain", ["example.com/", "tenant?query", "tenant#fragment", "tenant@host", "tenant.okta.com", "tenant name"])
@pytest.mark.parametrize("auth_type", ["oauth2.0", "oauth2.0_private_key", "api_token"])
def test_check_rejects_invalid_domain_before_authentication(domain, auth_type):
    config = settings(domain)
    if auth_type == "api_token":
        config["credentials"] = {"auth_type": auth_type, "api_token": "token"}
    elif auth_type == "oauth2.0_private_key":
        config["credentials"] = {
            "auth_type": auth_type,
            "client_id": "client",
            "key_id": "key",
            "private_key": "unused",
            "scope": "okta.users.read",
        }
    with patch("requests.sessions.Session.send", side_effect=AssertionError("Unexpected HTTP request")) as send:
        status = get_source(config).check(Mock(), config)
    assert status.status == Status.FAILED
    assert "Configuration field 'domain' does not match the required format." in status.message
    send.assert_not_called()


@pytest.mark.parametrize("domain", ACCEPTED_DOMAINS)
def test_valid_tenant_keeps_oauth_and_api_requests_under_okta(domain):
    base = f"https://{domain.lower()}.okta.com"
    with HttpMocker() as http:
        token = HttpRequest(f"{base}/oauth2/v1/token", body="grant_type=refresh_token&refresh_token=refresh")
        api = HttpRequest(f"{base}/api/v1/iam/roles", query_params={"limit": "200"})
        http.post(token, HttpResponse('{"access_token":"access","expires_in":3600}', 200))
        http.get(api, HttpResponse('{"roles": [{"id": "one"}]}', 200))
        output = read_stream(settings(domain))
        assert [message.record.data["id"] for message in output.records] == ["one"]
        assert not output.errors
        http.assert_number_of_calls(token, 1)
        http.assert_number_of_calls(api, 1)
