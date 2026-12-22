# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import logging
from unittest.mock import patch
from urllib.parse import parse_qs

import pytest
from freezegun import freeze_time

from airbyte_cdk.models import FailureType, Status
from airbyte_cdk.sources.utils.schema_helpers import check_config_against_spec_or_exit
from airbyte_cdk.utils.datetime_helpers import ab_datetime_parse
from airbyte_cdk.utils.traced_exception import AirbyteTracedException

from .utils import make_source


REFRESH_URL = "https://github.com/login/oauth/access_token"
BRANCHES_URL = "https://api.github.com/repos/org/repo/branches"
EXPIRED = "2020-01-01T00:00:00Z"
NOT_EXPIRED = "2099-01-01T00:00:00Z"


def oauth_config(**credentials_overrides):
    return {
        "credentials": {
            "option_title": "OAuth Credentials",
            "access_token": "stored-access-token",
            "client_id": "client-id",
            "client_secret": "client-secret",
            "refresh_token": "stored-refresh-token",
            "token_expiry_date": EXPIRED,
            **credentials_overrides,
        },
        "repositories": ["org/repo"],
    }


def mock_repository(requests_mock):
    requests_mock.get("https://api.github.com/repos/org/repo", json={"full_name": "org/repo", "default_branch": "main"})
    return requests_mock.get(BRANCHES_URL, json=[{"name": "main", "commit": {"sha": "abc"}}])


def mock_refresh(requests_mock, **kwargs):
    kwargs.setdefault(
        "json",
        {
            "access_token": "new-access-token",
            "expires_in": 28800,
            "refresh_token": "new-refresh-token",
            "refresh_token_expires_in": 15897600,
            "scope": "",
            "token_type": "bearer",
        },
    )
    return requests_mock.post(REFRESH_URL, **kwargs)


def emitted_configs(capsys):
    messages = [json.loads(line) for line in capsys.readouterr().out.splitlines() if line.startswith('{"type":"CONTROL"')]
    return [message["control"]["connectorConfig"]["config"] for message in messages]


def read_branches(source):
    stream = next(stream for stream in source.streams(source._config) if stream.name == "branches")
    return [record for partition in stream.generate_partitions() for record in partition.read()]


_LEFTOVER_OAUTH_FIELDS = {
    "client_id": "client-id",
    "client_secret": "client-secret",
    "refresh_token": "stale-refresh-token",
    "token_expiry_date": EXPIRED,
}


@pytest.mark.parametrize(
    "config, expected",
    [
        pytest.param(oauth_config(), "enabled", id="oauth_with_refresh_token"),
        pytest.param(oauth_config(token_expiry_date=None), "enabled", id="oauth_with_refresh_token_and_no_expiry_date"),
        pytest.param(oauth_config(refresh_token=None), "disabled", id="oauth_with_null_refresh_token"),
        pytest.param(oauth_config(refresh_token=None, token_expiry_date=None), "disabled", id="oauth_with_null_refresh_outputs"),
        pytest.param(
            {**oauth_config(refresh_token=None), "oauth_token_refresh": "enabled"}, "disabled", id="stale_saved_selector_is_recomputed"
        ),
        pytest.param(oauth_config(refresh_token=""), "disabled", id="oauth_with_empty_refresh_token"),
        pytest.param(oauth_config(client_secret=""), "disabled", id="oauth_without_client_secret"),
        pytest.param(oauth_config(client_id=""), "disabled", id="oauth_without_client_id"),
        pytest.param({**oauth_config(), "access_token": "legacy-token"}, "disabled", id="legacy_root_access_token_wins"),
        pytest.param({**oauth_config(), "api_url": "https://github.example.com/api/v3"}, "disabled", id="github_enterprise_server_api_url"),
        pytest.param({**oauth_config(), "api_url": "https://api.octocorp.ghe.com"}, "disabled", id="data_residency_api_url"),
        pytest.param({**oauth_config(), "api_url": "https://api.github.com"}, "enabled", id="github_com_api_url_without_slash"),
        pytest.param({**oauth_config(), "api_url": "https://API.GITHUB.COM/"}, "enabled", id="github_com_api_url_upper_case"),
        pytest.param({**oauth_config(), "api_url": "https://api.github.com:443/"}, "enabled", id="github_com_api_url_with_port"),
        pytest.param(
            {**oauth_config(), "api_url": "https://api.github.com.example.net/"}, "disabled", id="host_that_starts_with_api_github_com"
        ),
        pytest.param({**oauth_config(), "api_url": "https://evilgithub.com/"}, "disabled", id="host_that_ends_with_github_com"),
        pytest.param({**oauth_config(), "api_url": "https://github.com/"}, "disabled", id="github_com_web_host"),
        pytest.param(
            {"credentials": {"option_title": "PAT Credentials", "personal_access_token": "pat"}, "repositories": ["org/repo"]},
            "disabled",
            id="personal_access_token",
        ),
        pytest.param(
            {
                "credentials": {"option_title": "PAT Credentials", "personal_access_token": "pat", **_LEFTOVER_OAUTH_FIELDS},
                "repositories": ["org/repo"],
            },
            "disabled",
            id="personal_access_token_with_leftover_oauth_fields",
        ),
        pytest.param(
            {"credentials": {"personal_access_token": "pat", **_LEFTOVER_OAUTH_FIELDS}, "repositories": ["org/repo"]},
            "disabled",
            id="personal_access_token_without_option_title_with_leftover_oauth_fields",
        ),
        pytest.param(
            {
                "credentials": {"option_title": "PAT Credentials", "access_token": "token", **_LEFTOVER_OAUTH_FIELDS},
                "repositories": ["org/repo"],
            },
            "disabled",
            id="pat_option_title_with_leftover_oauth_fields",
        ),
        pytest.param(
            oauth_config(personal_access_token="leftover-pat"), "enabled", id="oauth_option_title_with_leftover_personal_access_token"
        ),
    ],
)
def test_token_refresh_is_enabled_only_for_a_complete_github_com_oauth_config(config, expected):
    source = make_source(config=config)

    assert source._config["oauth_token_refresh"] == expected
    # The selector builds both authenticators for every config, so every case has to build its streams.
    assert source.streams(source._config)


def test_given_null_oauth_outputs_from_an_older_platform_when_check_then_config_is_valid_and_stored_token_is_used(
    requests_mock, rate_limit_mock_response, capsys
):
    """A platform without `optional_extract_output` support writes an OAuth output the token
    response did not have as null. The OAuth authenticator cannot parse a null expiry date, so the
    normalized config must leave both out and keep the token authenticator."""
    branches = mock_repository(requests_mock)
    refresh = mock_refresh(requests_mock)
    config = oauth_config(refresh_token=None, token_expiry_date=None)
    source = make_source(config=config)
    capsys.readouterr()

    spec = source.spec(logging.getLogger("airbyte"))
    # An older platform validates the config as it wrote it, nulls included, before the connector runs.
    check_config_against_spec_or_exit(oauth_config(refresh_token=None, token_expiry_date=None), spec)
    check_config_against_spec_or_exit(source._config, spec)
    status = source.check(logging.getLogger("airbyte"), config)

    assert status.status == Status.SUCCEEDED, status.message
    assert "refresh_token" not in source._config["credentials"]
    assert "token_expiry_date" not in source._config["credentials"]
    assert refresh.call_count == 0
    assert branches.last_request.headers["Authorization"] == "token stored-access-token"
    assert emitted_configs(capsys) == []


@freeze_time("2026-12-18T00:00:00Z")
def test_given_expired_token_when_check_then_token_is_refreshed_and_saved_without_check_overrides(requests_mock, capsys):
    """`check` runs with `config_overrides: {max_waiting_time: 1}`. The refreshed tokens must be
    saved, and the override must not be saved with them."""
    branches = mock_repository(requests_mock)
    refresh = mock_refresh(requests_mock)
    config = {**oauth_config(), "max_waiting_time": 30}
    source = make_source(config=config)
    capsys.readouterr()

    status = source.check(logging.getLogger("airbyte"), config)

    assert status.status == Status.SUCCEEDED, status.message
    assert refresh.call_count == 1
    assert parse_qs(refresh.last_request.text) == {
        "grant_type": ["refresh_token"],
        "client_id": ["client-id"],
        "client_secret": ["client-secret"],
        "refresh_token": ["stored-refresh-token"],
    }
    assert refresh.last_request.headers["Accept"] == "application/json"
    assert branches.last_request.headers["Authorization"] == "Bearer new-access-token"

    (emitted,) = emitted_configs(capsys)
    assert emitted["credentials"]["access_token"] == "new-access-token"
    assert emitted["credentials"]["refresh_token"] == "new-refresh-token"
    # `expires_in: 28800` seconds after the refresh.
    assert ab_datetime_parse(emitted["credentials"]["token_expiry_date"]) == ab_datetime_parse("2026-12-18T08:00:00Z")
    assert emitted["credentials"]["client_id"] == "client-id"
    assert emitted["credentials"]["client_secret"] == "client-secret"
    assert emitted["max_waiting_time"] == 30
    assert emitted["repositories"] == ["org/repo"]


def test_given_expired_token_when_read_then_token_is_refreshed_once_and_saved(requests_mock, capsys):
    branches = mock_repository(requests_mock)
    refresh = mock_refresh(requests_mock)
    source = make_source(config=oauth_config())
    capsys.readouterr()

    records = read_branches(source)

    assert [record["name"] for record in records] == ["main"]
    assert refresh.call_count == 1
    assert {request.headers["Authorization"] for request in requests_mock.request_history if request.method == "GET"} == {
        "Bearer new-access-token"
    }
    assert branches.called
    (emitted,) = emitted_configs(capsys)
    assert emitted["credentials"]["refresh_token"] == "new-refresh-token"


def test_given_valid_token_when_read_then_stored_token_is_used_and_nothing_is_refreshed(requests_mock, capsys):
    branches = mock_repository(requests_mock)
    refresh = mock_refresh(requests_mock)
    source = make_source(config=oauth_config(token_expiry_date=NOT_EXPIRED))
    capsys.readouterr()

    read_branches(source)

    assert refresh.call_count == 0
    assert branches.last_request.headers["Authorization"] == "Bearer stored-access-token"
    assert emitted_configs(capsys) == []


def test_given_oauth_config_without_refresh_token_when_read_then_stored_token_is_sent_as_before(
    requests_mock, rate_limit_mock_response, capsys
):
    """An OAuth app with expiring tokens turned off returns no refresh token. Such a source keeps
    the authenticator it always had: `token` scheme, quota tracking, no refresh request."""
    branches = mock_repository(requests_mock)
    refresh = mock_refresh(requests_mock)
    config = oauth_config()
    del config["credentials"]["refresh_token"], config["credentials"]["token_expiry_date"]
    source = make_source(config=config)
    capsys.readouterr()

    read_branches(source)

    assert refresh.call_count == 0
    assert branches.last_request.headers["Authorization"] == "token stored-access-token"
    assert emitted_configs(capsys) == []


@pytest.mark.parametrize("status_code", [200, 400, 401])
def test_given_rejected_refresh_token_when_read_then_config_error_and_nothing_is_saved(requests_mock, capsys, status_code):
    """GitHub reports a used or expired refresh token as `error: bad_refresh_token`. The stream
    has to stop with a config error. Another process of the same source may have spent the token
    and saved a new one, so the message asks for a rerun before authenticating again."""
    branches = mock_repository(requests_mock)
    refresh = mock_refresh(
        requests_mock,
        status_code=status_code,
        json={
            "error": "bad_refresh_token",
            "error_description": "The refresh token passed is incorrect or expired.",
            "error_uri": "https://docs.github.com/apps/managing-oauth-apps/troubleshooting-oauth-app-access-token-request-errors/",
        },
    )
    source = make_source(config=oauth_config())
    capsys.readouterr()

    with pytest.raises(AirbyteTracedException) as error:
        read_branches(source)

    assert error.value.failure_type == FailureType.config_error
    assert "run the sync again first" in error.value.message
    assert "authenticate the source again" in error.value.message
    assert refresh.call_count == 1
    assert not branches.called
    assert emitted_configs(capsys) == []


@pytest.mark.parametrize("status_code", [200, 400, 401])
def test_given_wrong_client_credentials_when_read_then_config_error_that_names_the_oauth_app(requests_mock, capsys, status_code):
    """GitHub answers a wrong client ID or secret with HTTP 200 and `error: incorrect_client_credentials`.
    Signing in again does not fix it, so the message has to point at the OAuth app credentials."""
    branches = mock_repository(requests_mock)
    refresh = mock_refresh(
        requests_mock,
        status_code=status_code,
        json={
            "error": "incorrect_client_credentials",
            "error_description": "The client_id and/or client_secret passed are incorrect.",
            "error_uri": "https://docs.github.com/apps/managing-oauth-apps/troubleshooting-oauth-app-access-token-request-errors/#incorrect-client-credentials",
        },
    )
    source = make_source(config=oauth_config())
    capsys.readouterr()

    with pytest.raises(AirbyteTracedException) as error:
        read_branches(source)

    assert error.value.failure_type == FailureType.config_error
    assert "Check the OAuth app credentials" in error.value.message
    assert refresh.call_count == 1
    assert not branches.called
    assert emitted_configs(capsys) == []


def test_given_unknown_client_id_when_read_then_config_error_that_names_the_oauth_app(requests_mock, capsys):
    """GitHub answers an unknown client ID (a deleted OAuth app or a typo) with HTTP 404 and
    `{"error": "Not Found"}` (checked live). It must be a config error that points at the OAuth app,
    not a system error about a failed request."""
    branches = mock_repository(requests_mock)
    refresh = mock_refresh(requests_mock, status_code=404, json={"error": "Not Found"})
    source = make_source(config=oauth_config())
    capsys.readouterr()

    with pytest.raises(AirbyteTracedException) as error:
        read_branches(source)

    assert error.value.failure_type == FailureType.config_error
    assert "Check that the OAuth app still exists" in error.value.message
    assert refresh.call_count == 1
    assert not branches.called
    assert emitted_configs(capsys) == []


def test_given_rejected_refresh_token_when_check_then_check_fails(requests_mock, capsys):
    mock_repository(requests_mock)
    mock_refresh(
        requests_mock, json={"error": "bad_refresh_token", "error_description": "The refresh token passed is incorrect or expired."}
    )
    config = oauth_config()
    source = make_source(config=config)
    capsys.readouterr()

    status = source.check(logging.getLogger("airbyte"), config)

    assert status.status == Status.FAILED
    assert emitted_configs(capsys) == []


def test_given_legacy_repository_string_when_token_is_refreshed_then_saved_config_keeps_the_list_form(requests_mock, capsys):
    """The saved config is the normalized one, so every value in it has to be JSON-serializable
    and the legacy `repository` key has to survive for a downgrade."""
    requests_mock.get("https://api.github.com/repos/org/repo", json={"full_name": "org/repo", "default_branch": "main"})
    requests_mock.get("https://api.github.com/repos/org/other", json={"full_name": "org/other", "default_branch": "main"})
    requests_mock.get(BRANCHES_URL, json=[{"name": "main", "commit": {"sha": "abc"}}])
    requests_mock.get("https://api.github.com/repos/org/other/branches", json=[])
    mock_refresh(requests_mock)
    config = oauth_config()
    del config["repositories"]
    config["repository"] = "org/repo org/other org/repo"
    config["branch"] = "org/repo/main"
    source = make_source(config=config)
    capsys.readouterr()

    read_branches(source)

    (emitted,) = emitted_configs(capsys)
    assert emitted["repositories"] == ["org/other", "org/repo"]
    assert emitted["repository"] == "org/repo org/other org/repo"
    assert emitted["branches"] == ["org/repo/main"]
    assert emitted["credentials"]["refresh_token"] == "new-refresh-token"


def test_given_empty_lists_next_to_legacy_strings_when_token_is_refreshed_then_saved_config_is_serializable(requests_mock, capsys):
    """An empty `repositories` or `branches` list next to its legacy string skips the config
    migration, and `ConfigNormalization` fills the list in. It must not fill in a set: the saved
    config is serialized to JSON."""
    mock_repository(requests_mock)
    mock_refresh(requests_mock)
    config = {
        **oauth_config(),
        "repositories": [],
        "repository": "org/repo org/repo",
        "branches": [],
        "branch": "org/repo/main org/repo/f org/repo/dev org/repo/e org/repo/b org/repo/main org/repo/c",
    }
    source = make_source(config=config)
    capsys.readouterr()

    read_branches(source)

    (emitted,) = emitted_configs(capsys)
    assert emitted["repositories"] == ["org/repo"]
    # Sorted, so the same input always saves the same config.
    assert emitted["branches"] == ["org/repo/b", "org/repo/c", "org/repo/dev", "org/repo/e", "org/repo/f", "org/repo/main"]
    assert emitted["credentials"]["refresh_token"] == "new-refresh-token"


@pytest.mark.parametrize(
    "config",
    [
        pytest.param(oauth_config(refresh_token=None, token_expiry_date="not-a-date"), id="oauth_without_refresh_token"),
        pytest.param(
            {
                "credentials": {"option_title": "PAT Credentials", "personal_access_token": "pat", "token_expiry_date": "not-a-date"},
                "repositories": ["org/repo"],
            },
            id="personal_access_token",
        ),
    ],
)
def test_given_unparseable_token_expiry_date_on_a_non_refreshing_config_when_streams_are_built_then_date_is_dropped(config):
    """The selector builds the OAuth authenticator for every config, and it parses the expiry date
    while it is built. A value that is not a date must not stop a source that never refreshes."""
    source = make_source(config=config)

    assert source._config["oauth_token_refresh"] == "disabled"
    assert "token_expiry_date" not in source._config["credentials"]
    assert source.streams(source._config)


def test_given_unparseable_token_expiry_date_when_read_then_token_is_refreshed_before_the_first_request(requests_mock, capsys):
    branches = mock_repository(requests_mock)
    refresh = mock_refresh(requests_mock)
    source = make_source(config=oauth_config(token_expiry_date="not-a-date"))
    capsys.readouterr()

    read_branches(source)

    assert refresh.call_count == 1
    assert branches.last_request.headers["Authorization"] == "Bearer new-access-token"


def test_given_no_token_expiry_date_when_read_then_token_is_refreshed_before_the_first_request(requests_mock, capsys):
    branches = mock_repository(requests_mock)
    refresh = mock_refresh(requests_mock)
    config = oauth_config()
    del config["credentials"]["token_expiry_date"]
    source = make_source(config=config)
    capsys.readouterr()

    read_branches(source)

    assert refresh.call_count == 1
    assert branches.last_request.headers["Authorization"] == "Bearer new-access-token"


def test_spec_declares_the_refresh_token_fields_as_hidden_and_optional():
    source = make_source()
    spec = source.spec(logging.getLogger("airbyte"))
    oauth_option = next(
        option
        for option in spec.connectionSpecification["properties"]["credentials"]["oneOf"]
        if option["properties"]["option_title"]["const"] == "OAuth Credentials"
    )

    assert oauth_option["required"] == ["access_token"]
    assert oauth_option["properties"]["refresh_token"]["airbyte_secret"] is True
    assert oauth_option["properties"]["refresh_token"]["airbyte_hidden"] is True
    assert oauth_option["properties"]["token_expiry_date"]["airbyte_hidden"] is True
    assert oauth_option["properties"]["refresh_token"]["type"] == ["string", "null"]
    assert oauth_option["properties"]["token_expiry_date"]["type"] == ["string", "null"]
    assert "oauth_token_refresh" not in spec.connectionSpecification["properties"]

    oauth_input = spec.advanced_auth.oauth_config_specification.oauth_connector_input_specification
    assert oauth_input.extract_output == ["access_token"]
    assert oauth_input.optional_extract_output == ["refresh_token", "expires_in"]
    output_properties = spec.advanced_auth.oauth_config_specification.complete_oauth_output_specification["properties"]
    assert output_properties["refresh_token"]["path_in_connector_config"] == ["credentials", "refresh_token"]
    assert output_properties["token_expiry_date"]["path_in_connector_config"] == ["credentials", "token_expiry_date"]


def test_given_token_expires_mid_sync_when_read_then_next_page_refreshes_once_and_uses_the_new_token(requests_mock, capsys):
    """The stored token is valid for the first page and expires before the second one."""
    requests_mock.get("https://api.github.com/repos/org/repo", json={"full_name": "org/repo", "default_branch": "main"})
    refresh = mock_refresh(requests_mock)
    with freeze_time("2026-12-18T00:00:00Z") as frozen_time:

        def branches_page(request, context):
            if "page" not in request.qs:
                context.headers["Link"] = f'<{BRANCHES_URL}?per_page=100&page=2>; rel="next"'
                frozen_time.move_to("2026-12-18T02:00:00Z")
                return [{"name": "main", "commit": {"sha": "abc"}}]
            return [{"name": "dev", "commit": {"sha": "def"}}]

        branches = requests_mock.get(BRANCHES_URL, json=branches_page)
        source = make_source(config=oauth_config(token_expiry_date="2026-12-18T01:00:00Z"))
        capsys.readouterr()

        records = read_branches(source)

    assert [record["name"] for record in records] == ["main", "dev"]
    assert refresh.call_count == 1
    assert [request.headers["Authorization"] for request in branches.request_history] == [
        "Bearer stored-access-token",
        "Bearer new-access-token",
    ]
    (emitted,) = emitted_configs(capsys)
    assert emitted["credentials"]["refresh_token"] == "new-refresh-token"
    assert ab_datetime_parse(emitted["credentials"]["token_expiry_date"]) == ab_datetime_parse("2026-12-18T10:00:00Z")


@patch("time.sleep")
def test_given_refreshing_source_when_rate_limited_then_request_is_retried_with_the_refreshed_token(sleep_mock, requests_mock, capsys):
    """A refreshing source has no quota tracking: an exhausted quota reaches the backoff strategies,
    which wait and retry the request without a `/rate_limit` call."""
    requests_mock.get("https://api.github.com/repos/org/repo", json={"full_name": "org/repo", "default_branch": "main"})
    branches = requests_mock.get(
        BRANCHES_URL,
        [
            {
                "status_code": 403,
                "headers": {"X-RateLimit-Remaining": "0", "X-RateLimit-Reset": "0"},
                "json": {"message": "API rate limit exceeded for user ID 1."},
            },
            {"json": [{"name": "main", "commit": {"sha": "abc"}}]},
        ],
    )
    rate_limit = requests_mock.get("https://api.github.com/rate_limit", json={})
    refresh = mock_refresh(requests_mock)
    source = make_source(config=oauth_config())
    capsys.readouterr()

    records = read_branches(source)

    assert [record["name"] for record in records] == ["main"]
    assert branches.call_count == 2
    assert {request.headers["Authorization"] for request in branches.request_history} == {"Bearer new-access-token"}
    assert refresh.call_count == 1
    assert not rate_limit.called
    assert sleep_mock.called


@pytest.mark.parametrize(
    "config, api_base, expected_authorization",
    [
        pytest.param(
            {**oauth_config(), "access_token": "legacy-token"},
            "https://api.github.com",
            "token legacy-token",
            id="legacy_root_access_token",
        ),
        pytest.param(
            {**oauth_config(), "api_url": "https://github.example.com/api/v3"},
            "https://github.example.com/api/v3",
            "token stored-access-token",
            id="github_enterprise_server",
        ),
    ],
)
def test_given_config_that_does_not_refresh_when_read_then_stored_token_is_sent_and_secrets_stay_local(
    requests_mock, capsys, config, api_base, expected_authorization
):
    """These configs hold a refresh token and client secret but must not send them to github.com."""
    rate_limit = {"resources": {name: {"limit": 5000, "remaining": 5000, "reset": 4070908800} for name in ("core", "graphql")}}
    requests_mock.get(f"{api_base}/rate_limit", json=rate_limit)
    requests_mock.get(f"{api_base}/repos/org/repo", json={"full_name": "org/repo", "default_branch": "main"})
    branches = requests_mock.get(f"{api_base}/repos/org/repo/branches", json=[{"name": "main", "commit": {"sha": "abc"}}])
    refresh = mock_refresh(requests_mock)
    source = make_source(config=config)
    capsys.readouterr()

    read_branches(source)

    assert branches.last_request.headers["Authorization"] == expected_authorization
    assert refresh.call_count == 0
    assert emitted_configs(capsys) == []


UNAUTHORIZED = {"status_code": 401, "json": {"message": "Bad credentials", "status": "401"}}


def test_given_unexpired_token_rejected_with_401_when_read_then_token_is_refreshed_once_and_request_retried(requests_mock, capsys):
    """GitHub can reject a token before its saved expiry (clock skew, a request at the eight-hour mark,
    early revocation). A refreshing source refreshes and retries instead of failing the sync."""
    requests_mock.get("https://api.github.com/repos/org/repo", json={"full_name": "org/repo", "default_branch": "main"})
    branches = requests_mock.get(BRANCHES_URL, [UNAUTHORIZED, {"json": [{"name": "main", "commit": {"sha": "abc"}}]}])
    refresh = mock_refresh(requests_mock)
    source = make_source(config=oauth_config(token_expiry_date=NOT_EXPIRED))
    capsys.readouterr()

    records = read_branches(source)

    assert [record["name"] for record in records] == ["main"]
    assert refresh.call_count == 1
    # The CDK resends the same request object, so the history shows only the header of the retry.
    assert branches.call_count == 2
    assert branches.last_request.headers["Authorization"] == "Bearer new-access-token"
    (emitted,) = emitted_configs(capsys)
    assert emitted["credentials"]["refresh_token"] == "new-refresh-token"


def test_given_refreshed_token_rejected_with_401_when_read_then_config_error_without_a_second_refresh(requests_mock, capsys):
    requests_mock.get("https://api.github.com/repos/org/repo", json={"full_name": "org/repo", "default_branch": "main"})
    branches = requests_mock.get(BRANCHES_URL, **UNAUTHORIZED)
    refresh = mock_refresh(requests_mock)
    source = make_source(config=oauth_config(token_expiry_date=NOT_EXPIRED))
    capsys.readouterr()

    with pytest.raises(AirbyteTracedException) as error:
        read_branches(source)

    assert error.value.failure_type == FailureType.config_error
    assert refresh.call_count == 1
    assert branches.call_count == 2


def test_given_401_and_spent_refresh_token_when_read_then_config_error(requests_mock, capsys):
    """Another process refreshed first: the refresh token this sync holds is already used."""
    requests_mock.get("https://api.github.com/repos/org/repo", json={"full_name": "org/repo", "default_branch": "main"})
    branches = requests_mock.get(BRANCHES_URL, **UNAUTHORIZED)
    refresh = mock_refresh(
        requests_mock, json={"error": "bad_refresh_token", "error_description": "The refresh token passed is incorrect or expired."}
    )
    source = make_source(config=oauth_config(token_expiry_date=NOT_EXPIRED))
    capsys.readouterr()

    with pytest.raises(AirbyteTracedException) as error:
        read_branches(source)

    assert error.value.failure_type == FailureType.config_error
    assert refresh.call_count == 1
    assert branches.call_count == 1
    assert emitted_configs(capsys) == []


@pytest.mark.parametrize(
    "config",
    [
        pytest.param(
            {"credentials": {"option_title": "PAT Credentials", "personal_access_token": "pat"}, "repositories": ["org/repo"]},
            id="personal_access_token",
        ),
        pytest.param(
            {"credentials": {"option_title": "OAuth Credentials", "access_token": "stored-access-token"}, "repositories": ["org/repo"]},
            id="oauth_without_refresh_token",
        ),
    ],
)
@patch("time.sleep")
def test_given_source_that_does_not_refresh_when_401_then_config_error_at_once_with_the_credentials_message(
    sleep_mock, requests_mock, rate_limit_mock_response, capsys, config
):
    """401 asks for a refresh, which the token authenticator cannot do. It must fail on the first
    401 with the guidance, not retry through the backoff."""
    requests_mock.get("https://api.github.com/repos/org/repo", json={"full_name": "org/repo", "default_branch": "main"})
    branches = requests_mock.get(BRANCHES_URL, **UNAUTHORIZED)
    refresh = mock_refresh(requests_mock)
    source = make_source(config=config)
    capsys.readouterr()

    with pytest.raises(AirbyteTracedException) as error:
        read_branches(source)

    assert error.value.failure_type == FailureType.config_error
    assert "GitHub authentication failed (HTTP 401)" in error.value.message
    assert branches.call_count == 1
    assert refresh.call_count == 0
    assert not sleep_mock.called


@patch("time.sleep")
def test_given_several_untracked_tokens_when_401_then_config_error_at_once_with_the_credentials_message(sleep_mock, requests_mock, capsys):
    """With no quota tracking (GHES without `/rate_limit`) the token authenticator rotates its tokens
    between requests. A rotation must not make the CDK skip the failing refresh hook and retry."""
    api = "https://ghes.example.com/api/v3"
    requests_mock.get(f"{api}/rate_limit", status_code=404)
    requests_mock.get(f"{api}/repos/org/repo", json={"full_name": "org/repo", "default_branch": "main"})
    branches = requests_mock.get(f"{api}/repos/org/repo/branches", **UNAUTHORIZED)
    config = {
        "api_url": api,
        "credentials": {"option_title": "PAT Credentials", "personal_access_token": "p1,p2"},
        "repositories": ["org/repo"],
    }
    source = make_source(config=config)
    capsys.readouterr()

    with pytest.raises(AirbyteTracedException) as error:
        read_branches(source)

    assert error.value.failure_type == FailureType.config_error
    assert "GitHub authentication failed (HTTP 401)" in error.value.message
    assert branches.call_count == 1
    assert not sleep_mock.called


def test_given_personal_access_token_with_leftover_oauth_fields_when_read_then_the_token_is_sent_and_nothing_is_refreshed(
    requests_mock, rate_limit_mock_response, capsys
):
    """A source moved from OAuth to a personal access token may keep the hidden OAuth fields. It must
    sync with the token, as before refresh support, instead of spending a stale refresh token."""
    branches = mock_repository(requests_mock)
    refresh = mock_refresh(requests_mock)
    config = {
        "credentials": {"option_title": "PAT Credentials", "personal_access_token": "pat", **_LEFTOVER_OAUTH_FIELDS},
        "repositories": ["org/repo"],
    }
    source = make_source(config=config)
    capsys.readouterr()

    read_branches(source)

    assert branches.last_request.headers["Authorization"] == "token pat"
    assert refresh.call_count == 0
    assert emitted_configs(capsys) == []
