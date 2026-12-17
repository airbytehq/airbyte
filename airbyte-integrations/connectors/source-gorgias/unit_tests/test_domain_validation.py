# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import logging
from unittest.mock import patch

import pytest
from _helpers import get_source

from airbyte_cdk.models import FailureType, Status, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.utils import AirbyteTracedException


_LOGGER = logging.getLogger("airbyte")
_MESSAGE = (
    "Configuration field 'domain_name' does not match the required format. "
    "Enter only your Gorgias subdomain (for example, acme), not the full domain or URL."
)


def _config(domain_name: str) -> dict[str, str]:
    return {
        "domain_name": domain_name,
        "username": "test-username",
        "password": "test-password",
        "start_date": "2026-01-01T00:00:00Z",
    }


@pytest.mark.parametrize(
    "domain_name",
    ["acme/path", "acme?query", "acme#fragment", "acme@invalid", "https://acme.gorgias.com", "acme.gorgias.com"],
)
@pytest.mark.parametrize("operation", ["check", "read"])
def test_invalid_domain_is_rejected_before_http(domain_name: str, operation: str) -> None:
    config = _config(domain_name)
    with patch("requests.sessions.Session.send", side_effect=AssertionError("Unexpected HTTP request")) as send:
        source = get_source(config)
        if operation == "check":
            result = source.check(_LOGGER, config)
            assert result.status == Status.FAILED
            assert result.message == f'"Encountered an error while discovering streams. Error: {_MESSAGE}"'
        else:
            catalog = CatalogBuilder().with_stream("account", SyncMode.full_refresh).build()
            with pytest.raises(AirbyteTracedException) as error:
                list(source.read(_LOGGER, config, catalog))
            assert error.value.failure_type == FailureType.config_error
            assert error.value.message == _MESSAGE
        send.assert_not_called()


@pytest.mark.parametrize("domain_name", ["acme", "acme-123", "a", "a" * 63])
def test_valid_domain_checks_account_on_gorgias(domain_name: str, requests_mock) -> None:
    config = _config(domain_name)
    account = requests_mock.get(f"https://{domain_name}.gorgias.com/api/account", json={"domain": domain_name})

    result = get_source(config).check(_LOGGER, config)

    assert result.status == Status.SUCCEEDED, result.message
    assert account.call_count == 1
