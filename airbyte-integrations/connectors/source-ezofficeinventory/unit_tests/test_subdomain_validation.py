# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import logging

import pytest
from requests_mock import Mocker
from unit_tests.conftest import get_source

from airbyte_cdk.models import FailureType, Status
from airbyte_cdk.utils import AirbyteTracedException


_CONFIG = {"api_key": "test-api-key", "start_date": "2024-01-01T00:00:00Z"}
_VALIDATION_MESSAGE = (
    "Configuration field 'subdomain' does not match the required format. "
    "Enter only your EZOfficeInventory subdomain (letters, digits, and internal hyphens), not the full domain or URL."
)


@pytest.mark.parametrize("subdomain", ["a/b", "a?b", "a#b", "a@b", "https://x.ezofficeinventory.com", "x.ezofficeinventory.com"])
def test_check_rejects_invalid_subdomains_before_http(subdomain: str, requests_mock: Mocker) -> None:
    config = {**_CONFIG, "subdomain": subdomain}
    source = get_source(config)

    status = source.check(logging.getLogger(__name__), config)

    assert status.status == Status.FAILED
    assert _VALIDATION_MESSAGE in status.message
    assert subdomain not in status.message
    with pytest.raises(AirbyteTracedException) as error:
        source.streams(config)
    assert error.value.failure_type == FailureType.config_error
    assert requests_mock.call_count == 0


@pytest.mark.parametrize("subdomain", ["x", "test-company1"])
def test_check_requests_vendor_host_for_valid_subdomain(subdomain: str, requests_mock: Mocker) -> None:
    config = {**_CONFIG, "subdomain": subdomain}
    request = requests_mock.get(
        f"https://{subdomain}.ezofficeinventory.com/members.api",
        request_headers={"token": _CONFIG["api_key"]},
        json={"members": [{"id": 1}]},
    )

    status = get_source(config).check(logging.getLogger(__name__), config)

    assert status.status == Status.SUCCEEDED
    assert request.called_once
