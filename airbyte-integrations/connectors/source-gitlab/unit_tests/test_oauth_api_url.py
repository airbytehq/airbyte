#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import json
import logging
import re

import pytest

from airbyte_cdk.models import FailureType, Status
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.utils import AirbyteTracedException

from .conftest import get_source


OAUTH_API_URL_MESSAGE = "OAuth sign-in is available for gitlab.com only. Use a personal access token for a self-hosted instance."
OTHER_HOSTS = [
    "gitlab.example.com",
    "https://gitlab.example.com",
    "gitlab.com.example.com",
    "example.com#gitlab.com",
    "example.com?gitlab.com",
    "gitlab.com@example.com",
    "gitlab.com:8443",
    "www.gitlab.com",
]
TOKEN_RESPONSE = {
    "access_token": "new_access_token",
    "expires_in": 7200,
    "created_at": 1735689600,
    "refresh_token": "new_refresh_token",
}


@pytest.mark.parametrize("api_url", OTHER_HOSTS)
def test_check_rejects_other_host_with_oauth(oauth_config, requests_mock, api_url):
    config = oauth_config | {"api_url": api_url}

    connection_status = get_source(config=config).check(logging.getLogger(), config)

    assert connection_status.status == Status.FAILED
    assert OAUTH_API_URL_MESSAGE in connection_status.message
    assert api_url not in connection_status.message
    assert requests_mock.request_history == []


@pytest.mark.parametrize("api_url", OTHER_HOSTS)
def test_discover_rejects_other_host_with_oauth(oauth_config, requests_mock, api_url):
    config = oauth_config | {"api_url": api_url}

    with pytest.raises(AirbyteTracedException) as error:
        get_source(config=config).discover(logging.getLogger(), config)

    assert error.value.message == OAUTH_API_URL_MESSAGE
    assert error.value.failure_type == FailureType.config_error
    assert requests_mock.request_history == []


@pytest.mark.parametrize("api_url", OTHER_HOSTS)
def test_read_rejects_other_host_with_oauth(oauth_config, requests_mock, api_url):
    config = oauth_config | {"api_url": api_url}
    catalog = CatalogBuilder().build()

    with pytest.raises(AirbyteTracedException) as error:
        list(get_source(config=config).read(logging.getLogger(), config, catalog, []))

    assert error.value.message == OAUTH_API_URL_MESSAGE
    assert error.value.failure_type == FailureType.config_error
    assert requests_mock.request_history == []


@pytest.mark.parametrize(
    "api_url, groups_url",
    [
        ("gitlab.com", "https://gitlab.com/api/v4/groups"),
        ("https://gitlab.com", "https://gitlab.com/api/v4/groups"),
        ("GitLab.com", "https://GitLab.com/api/v4/groups"),
    ],
)
def test_check_accepts_gitlab_com_with_oauth(oauth_config, requests_mock, api_url, groups_url):
    config = oauth_config | {"api_url": api_url}
    token_request = requests_mock.post("https://gitlab.com/oauth/token", json=TOKEN_RESPONSE)
    groups_request = requests_mock.get(re.compile(f"^{re.escape(groups_url)}", re.IGNORECASE), json=[{"id": "g1", "projects": []}])

    connection_status = get_source(config=config).check(logging.getLogger(), config)

    assert connection_status.status == Status.SUCCEEDED
    assert token_request.call_count == 1
    assert groups_request.called


def test_check_accepts_default_api_url_with_oauth(oauth_config, requests_mock):
    token_request = requests_mock.post("https://gitlab.com/oauth/token", json=TOKEN_RESPONSE)
    requests_mock.get(re.compile("^https://gitlab.com/api/v4/groups"), json=[{"id": "g1", "projects": []}])

    connection_status = get_source(config=oauth_config).check(logging.getLogger(), oauth_config)

    assert connection_status.status == Status.SUCCEEDED
    assert token_request.call_count == 1


@pytest.mark.parametrize(
    "api_url, groups_url",
    [
        ("gitlab.example.com", "https://gitlab.example.com/api/v4/groups"),
        ("https://gitlab.example.com", "https://gitlab.example.com/api/v4/groups"),
    ],
)
def test_check_accepts_self_hosted_api_url_with_access_token(config, requests_mock, api_url, groups_url):
    config = config | {"api_url": api_url}
    groups_request = requests_mock.get(re.compile(f"^{re.escape(groups_url)}", re.IGNORECASE), json=[{"id": "g1", "projects": []}])

    connection_status = get_source(config=config).check(logging.getLogger(), config)

    assert connection_status.status == Status.SUCCEEDED
    assert groups_request.called
    assert [request.hostname for request in requests_mock.request_history] == ["gitlab.example.com"] * len(requests_mock.request_history)


def test_oauth_api_url_is_not_saved_with_access_token(config, requests_mock, tmp_path, capsys):
    config = config | {"api_url": "gitlab.example.com"}
    config_path = tmp_path / "config.json"
    config_path.write_text(json.dumps(config))
    requests_mock.get(re.compile("^https://gitlab.example.com/api/v4/groups"), json=[{"id": "g1", "projects": []}])

    connection_status = get_source(config=config, config_path=str(config_path)).check(logging.getLogger(), config)

    assert connection_status.status == Status.SUCCEEDED
    assert "oauth_api_url" not in config_path.read_text()
    assert "oauth_api_url" not in capsys.readouterr().out


@pytest.mark.parametrize("credentials", [None, "access_token"])
def test_source_is_built_when_credentials_is_not_an_object(config, credentials):
    source = get_source(config=config | {"credentials": credentials})

    assert isinstance(source, YamlDeclarativeSource)
