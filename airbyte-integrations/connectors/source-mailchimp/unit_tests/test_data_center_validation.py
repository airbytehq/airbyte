# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from unittest.mock import Mock, patch

import pytest

from airbyte_cdk.models import FailureType, Status
from airbyte_cdk.utils import AirbyteTracedException
from unit_tests.conftest import get_source


EXPECTED_MESSAGE = (
    "Configuration field 'data_center' does not match the required format. "
    "Use a single Mailchimp data center label such as us10, taken from the end of the API key, "
    "without a scheme or the api.mailchimp.com domain."
)
REJECTED_DATA_CENTERS = [
    "example.com/",
    "example.com?",
    "example.com#",
    "example.com@us10",
    "us10/path",
    "us10?query",
    "us10#fragment",
    "us10@host",
    "us10.api.mailchimp.com",
    "https://us10.api.mailchimp.com",
    "https://example.com",
    "us10 ",
    "us_10",
    "-us10",
]
REJECTED_API_KEY_SUFFIXES = ["example.com/", "us10?query", "us10#fragment", "us10@host", "us10.api.mailchimp.com", "https://example.com"]


def apikey_config(apikey, data_center=None):
    config = {"credentials": {"auth_type": "apikey", "apikey": apikey}}
    if data_center is not None:
        config["data_center"] = data_center
    return config


def assert_config_error(config):
    source = get_source(config)
    with patch("requests.sessions.Session.send", side_effect=AssertionError("Unexpected HTTP request")) as send:
        with pytest.raises(AirbyteTracedException) as error:
            source.streams(config)
    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == EXPECTED_MESSAGE
    send.assert_not_called()


@pytest.mark.parametrize("data_center", REJECTED_DATA_CENTERS)
def test_stored_data_center_is_rejected_before_any_request(data_center):
    assert_config_error(apikey_config("key-us10", data_center))


@pytest.mark.parametrize("suffix", REJECTED_API_KEY_SUFFIXES)
def test_data_center_from_api_key_is_rejected_before_any_request(suffix):
    assert_config_error(apikey_config(f"key-{suffix}"))


@pytest.mark.parametrize("data_center", ["example.com/", "us10.api.mailchimp.com", "https://example.com"])
def test_data_center_from_oauth_metadata_is_rejected_before_api_requests(data_center, requests_mock):
    metadata = requests_mock.get("https://login.mailchimp.com/oauth2/metadata", json={"dc": data_center})
    config = {"credentials": {"auth_type": "oauth2.0", "access_token": "token"}}
    with pytest.raises(AirbyteTracedException) as error:
        get_source(config).streams(config)
    assert error.value.message == EXPECTED_MESSAGE
    assert [request.url for request in requests_mock.request_history] == [metadata.last_request.url]


@pytest.mark.parametrize("data_center", ["example.com/", "us10?query", "us10#fragment", "us10@host", "https://example.com"])
def test_check_rejects_invalid_data_center_before_any_request(data_center):
    config = apikey_config("key-us10", data_center)
    with patch("requests.sessions.Session.send", side_effect=AssertionError("Unexpected HTTP request")) as send:
        status = get_source(config).check(Mock(), config)
    assert status.status == Status.FAILED
    assert EXPECTED_MESSAGE in status.message
    send.assert_not_called()


@pytest.mark.parametrize(
    "config",
    [apikey_config("key-us10", "us10"), apikey_config("key-us21")],
    ids=["stored_data_center", "api_key_suffix"],
)
def test_check_with_valid_data_center_requests_mailchimp(config, requests_mock):
    data_center = config.get("data_center") or config["credentials"]["apikey"].split("-")[-1]
    campaigns = requests_mock.get(f"https://{data_center}.api.mailchimp.com/3.0/campaigns", json={"campaigns": []})
    status = get_source(config).check(Mock(), config)
    assert status.status == Status.SUCCEEDED
    assert campaigns.called
