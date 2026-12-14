# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from unittest.mock import Mock, patch

import freezegun
import pytest

from airbyte_cdk.models import FailureType, Status
from airbyte_cdk.test.mock_http import HttpMocker
from airbyte_cdk.test.mock_http.request import ANY_QUERY_PARAMS, HttpRequest
from airbyte_cdk.utils import AirbyteTracedException

from .response_builder import customer_response
from .utils import config, get_source, read_output


EXPECTED_ERROR = (
    "Configuration field 'site' does not match the required format. "
    "Enter only the Chargebee site name (for example, acme for acme.chargebee.com) using letters, digits, and internal hyphens."
)
ACCEPTED_SITES = ["airbyte-test", "test-site", "Acme", "acme123", "a", "a" * 63]
REJECTED_SITES = [
    "example.com/",
    "example.com?",
    "example.com#",
    "example.com@acme",
    "acme/path",
    "acme?query",
    "acme#fragment",
    "acme@host",
    "acme.chargebee.com",
    "https://acme.chargebee.com",
    "https://example.com",
    " acme",
    "acme ",
    "acme_1",
    "-acme",
    "acme-",
    "a" * 64,
    "",
    None,
    123,
]


@pytest.mark.parametrize("site", REJECTED_SITES)
def test_streams_rejects_invalid_site_without_http_request(site):
    source_config = config().with_site(site).build()
    source = get_source(source_config)
    with patch("requests.sessions.Session.send", side_effect=AssertionError("Unexpected HTTP request")) as send:
        with pytest.raises(AirbyteTracedException) as error:
            source.streams(source_config)
    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == EXPECTED_ERROR
    send.assert_not_called()


@pytest.mark.parametrize("site", ["example.com/", "acme?query", "acme#fragment", "acme@host", "https://example.com", "acme.chargebee.com"])
def test_check_rejects_invalid_site_without_http_request(site):
    source_config = config().with_site(site).build()
    with patch("requests.sessions.Session.send", side_effect=AssertionError("Unexpected HTTP request")) as send:
        status = get_source(source_config).check(Mock(), source_config)
    assert status.status == Status.FAILED
    assert EXPECTED_ERROR in status.message
    send.assert_not_called()


@freezegun.freeze_time("2024-01-15T12:00:00Z")
@pytest.mark.parametrize("site", ACCEPTED_SITES)
def test_valid_site_reads_from_chargebee_host(site):
    request = HttpRequest(url=f"https://{site.lower()}.chargebee.com/api/v2/customers", query_params=ANY_QUERY_PARAMS)
    with HttpMocker() as http_mocker:
        http_mocker.get(request, customer_response())
        output = read_output(config_builder=config().with_site(site), stream_name="customer")
        assert [record.record.data["id"] for record in output.records] == ["cust_001"]
        assert not output.errors
        http_mocker.assert_number_of_calls(request, 1)
