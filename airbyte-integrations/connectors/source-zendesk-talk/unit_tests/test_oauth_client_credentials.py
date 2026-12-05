# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""
Tests for the `oauth2_client_credentials` authentication option.

The connector exchanges the OAuth client's ID and secret for an access token with Zendesk's client credentials grant.
Zendesk returns no refresh token, so the connector never writes anything back to the config: a source recreated from
the same values (for example by Terraform) keeps working.
https://developer.zendesk.com/api-reference/ticketing/oauth/grant_type_tokens/#client-credentials-grant-type
"""

import logging
from copy import deepcopy

import jsonschema
import requests_mock
from conftest import get_source

from airbyte_cdk.models import Status, SyncMode, Type
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


LOGGER = logging.getLogger("airbyte")
VOICE_API = "https://example.zendesk.com/api/v2/channels/voice"
TOKEN_URL = "https://example.zendesk.com/oauth/tokens"
ACCESS_TOKEN = "client-credentials-access-token"
CONFIG = {
    "subdomain": "example",
    "start_date": "2024-01-01T00:00:00Z",
    "credentials": {"auth_type": "oauth2_client_credentials", "client_id": "client", "client_secret": "secret"},
}


def _mock_zendesk(mocker: requests_mock.Mocker) -> None:
    # Zendesk's response to this grant carries no refresh token.
    mocker.post(TOKEN_URL, json={"access_token": ACCESS_TOKEN, "token_type": "bearer", "scope": "read", "expires_in": 7200})
    mocker.get(requests_mock.ANY, json={})
    mocker.get(f"{VOICE_API}/addresses", json={"addresses": [{"id": 1, "name": "Main"}]})


def test_config_is_valid_against_the_spec() -> None:
    jsonschema.validate(CONFIG, get_source({}).spec(LOGGER).connectionSpecification)


def test_client_credentials_option_takes_only_the_client_id_and_secret() -> None:
    options = {
        option["properties"]["auth_type"]["const"]: option
        for option in get_source({}).spec(LOGGER).connectionSpecification["properties"]["credentials"]["oneOf"]
    }

    option = options["oauth2_client_credentials"]
    assert option["required"] == ["client_id", "client_secret"]
    assert set(option["properties"]) == {"auth_type", "client_id", "client_secret"}
    assert "airbyte_hidden" not in option


def test_check_discover_and_read_use_the_access_token() -> None:
    config = deepcopy(CONFIG)

    with requests_mock.Mocker() as mocker:
        _mock_zendesk(mocker)
        source = get_source(config)
        status = source.check(LOGGER, config)
        catalog = source.discover(LOGGER, config)
        output = read(source, config, CatalogBuilder().with_stream("addresses", SyncMode.full_refresh).build())
        history = list(mocker.request_history)

    assert status.status == Status.SUCCEEDED, status.message
    assert catalog.streams
    assert not output.errors
    assert [record.record.data["id"] for record in output.records] == [1]
    assert [request for request in history if request.url == TOKEN_URL]
    data_requests = [request for request in history if request.method == "GET"]
    assert data_requests
    assert {request.headers["Authorization"] for request in data_requests} == {f"Bearer {ACCESS_TOKEN}"}


def test_read_never_updates_the_config() -> None:
    """Nothing rotates, so a read must not emit a config update or change the config it was given."""
    config = deepcopy(CONFIG)

    with requests_mock.Mocker() as mocker:
        _mock_zendesk(mocker)
        output = read(get_source(config), config, CatalogBuilder().with_stream("addresses", SyncMode.full_refresh).build())

    assert [record.record.data["id"] for record in output.records] == [1]
    assert not output.get_message_by_types([Type.CONTROL])
    assert config == CONFIG
