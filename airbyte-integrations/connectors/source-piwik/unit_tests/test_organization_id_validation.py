# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import logging

import pytest
from conftest import _YAML_FILE_PATH
from requests_mock import Mocker

from airbyte_cdk.models import FailureType, Status
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.utils import AirbyteTracedException


@pytest.fixture
def config() -> dict[str, str]:
    return {"organization_id": "tenant-123", "client_id": "client", "client_secret": "unused"}


def _get_source(config: dict[str, str]) -> YamlDeclarativeSource:
    return YamlDeclarativeSource(path_to_yaml=str(_YAML_FILE_PATH), config=config, catalog=CatalogBuilder().build(), state=[])


@pytest.mark.parametrize("organization_id", ["a/b", "a?b", "a#b", "a@b", "https://example.com", "acme.piwik.pro"])
def test_invalid_organization_id_prevents_http_requests(organization_id: str, config: dict[str, str], requests_mock: Mocker) -> None:
    config["organization_id"] = organization_id
    source = _get_source(config)
    expected_message = (
        "Configuration field 'organization_id' does not match the required format. "
        "Enter only your Piwik PRO account name, without a scheme or .piwik.pro. Use letters, digits, and internal hyphens."
    )

    status = source.check(logging.getLogger(__name__), config)

    assert requests_mock.call_count == 0
    assert status.status == Status.FAILED
    assert status.message == repr(f"Encountered an error while discovering streams. Error: {expected_message}")
    with pytest.raises(AirbyteTracedException) as error:
        source.streams(config)
    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == expected_message
    assert requests_mock.call_count == 0


def test_valid_organization_id_uses_piwik_account_for_oauth_and_api(config: dict[str, str], requests_mock: Mocker) -> None:
    account_url = f"https://{config['organization_id']}.piwik.pro"
    token = requests_mock.post(f"{account_url}/auth/token", json={"access_token": "access", "expires_in": 3600})
    users = requests_mock.get(f"{account_url}/api/users/v2", json={"data": [{"id": "one"}]})

    status = _get_source(config).check(logging.getLogger(__name__), config)

    assert status.status == Status.SUCCEEDED
    assert token.call_count == users.call_count == 1
    assert users.last_request.headers["Authorization"] == "Bearer access"
