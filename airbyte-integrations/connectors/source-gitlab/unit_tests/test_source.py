#
# Copyright (c) 2024 Airbyte, Inc., all rights reserved.
#


import logging

import pytest

from airbyte_cdk.models import Status
from airbyte_cdk.sources.streams.concurrent.default_stream import DefaultStream

from .conftest import get_source


def test_streams(config):
    source = get_source(config=config)
    migrated_config = source.configure(config=config, temp_dir="/not/a/real/path")
    streams = source.streams(migrated_config)
    assert len(streams) == 24
    assert all([isinstance(stream, DefaultStream) for stream in streams])


@pytest.mark.parametrize("api_url", ["https://gitlab.com", "http://gitlab.my.company.org"])
def test_connection_success(config, requests_mock, monkeypatch, api_url):
    monkeypatch.delenv("DEPLOYMENT_MODE", raising=False)
    monkeypatch.setenv("AIRBYTE_EDITION", "COMMUNITY")
    config = {**config, "api_url": api_url}
    requests_mock.get(url="/api/v4/groups", json=[{"id": "g1"}])
    requests_mock.get(url="/api/v4/groups/g1", json=[{"id": "g1", "projects": [{"id": "p1", "path_with_namespace": "p1"}]}])
    requests_mock.get(url="/api/v4/projects/p1", json={"id": "p1"})
    source = get_source(config=config)
    connection_status = source.check(logging.getLogger(), config)
    assert (connection_status.status, connection_status.message) == (Status.SUCCEEDED, None)


def test_connection_invalid_projects_and_projects(config_with_project_groups, requests_mock):
    requests_mock.register_uri("GET", "https://gitlab.com/api/v4/groups/g1?per_page=50", status_code=404)
    requests_mock.register_uri("GET", "https://gitlab.com/api/v4/groups/g1/descendant_groups?per_page=50", status_code=404)
    requests_mock.register_uri("GET", "https://gitlab.com/api/v4/projects/p1?per_page=50&statistics=1", status_code=404)
    source = get_source(config=config_with_project_groups)
    connection_status = source.check(logging.getLogger(), config_with_project_groups)
    assert connection_status.status == Status.FAILED
    assert "Groups and/or projects that you provide are invalid or you don't have permission to view it." in connection_status.message


def test_connection_fail_due_to_api_error(config, mocker, requests_mock):
    mocker.patch("time.sleep")
    error_code = 401
    requests_mock.get("/api/v4/groups", status_code=error_code)
    source = get_source(config=config)
    connection_status = source.check(logging.getLogger(), config)
    assert connection_status.status == Status.FAILED
    assert "Unable to refresh the `access_token`" in connection_status.message


def test_connection_fail_due_to_api_error_oauth(oauth_config, mocker, requests_mock):
    mocker.patch("time.sleep")
    test_response = {
        "access_token": "new_access_token",
        "expires_in": 7200,
        "created_at": 1735689600,
        # (7200 + 1735689600).timestamp().to_rfc3339_string() = "2025-01-01T02:00:00+00:00"
        "refresh_token": "new_refresh_token",
    }
    requests_mock.post("https://gitlab.com/oauth/token", status_code=200, json=test_response)
    requests_mock.get("/api/v4/groups", status_code=401)
    source = get_source(config=oauth_config)
    connection_status = source.check(logging.getLogger(), oauth_config)
    assert connection_status.status == Status.FAILED
    assert "Unable to refresh the `access_token`" in connection_status.message


@pytest.mark.parametrize(
    "api_url, edition, expected_message",
    (
        (
            "http://gitlab.my.company.org",
            "CLOUD",
            "Encountered an error while discovering streams. Error: Http scheme is not allowed in this environment. Please use `https` instead.",
        ),
        ("https://gitlab.com/api/v4", "CLOUD", "Encountered an error while discovering streams. Error: Invalid API resource locator."),
    ),
)
def test_connection_fail_due_to_config_error(monkeypatch, api_url, edition, expected_message):
    monkeypatch.delenv("DEPLOYMENT_MODE", raising=False)
    monkeypatch.setenv("AIRBYTE_EDITION", edition)
    config = {
        "start_date": "2021-01-01T00:00:00Z",
        "api_url": api_url,
        "credentials": {"auth_type": "access_token", "access_token": "token"},
    }
    source = get_source(config=config)
    connection_status = source.check(logging.getLogger(), config)
    assert connection_status.status == Status.FAILED
    assert expected_message in connection_status.message
