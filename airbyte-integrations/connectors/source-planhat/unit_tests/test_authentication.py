# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import logging
from typing import Any, Dict, List, Mapping

import pytest

from airbyte_cdk.models import FailureType, Status
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest
from unit_tests.config_builder import ConfigBuilder
from unit_tests.conftest import (
    API_TOKEN,
    full_refresh_catalog,
    get_source,
    json_response,
    list_request,
    load_raw_manifest,
    records_of,
)
from unit_tests.request_builders import OAuthRequestBuilder


CLIENT_ID = "pk_test_client_id"
CLIENT_SECRET = "sk_test_client_secret"
REFRESH_TOKEN = "old_refresh_token"
NEW_ACCESS_TOKEN = "new_access_token"
NEW_REFRESH_TOKEN = "new_refresh_token"
DIGIT_ONLY_API_TOKEN = "1234567890"
COMPANY = {"_id": "company-1", "name": "Acme"}


def oauth_config(**stored_tokens: str) -> Dict[str, Any]:
    config = ConfigBuilder().with_oauth(CLIENT_ID, CLIENT_SECRET, REFRESH_TOKEN).build()
    config["credentials"].update(stored_tokens)

    return config


def oauth_token_request() -> HttpRequest:
    return OAuthRequestBuilder().with_client_id(CLIENT_ID).with_client_secret(CLIENT_SECRET).with_refresh_token(REFRESH_TOKEN).build()


def mock_oauth(http_mocker: HttpMocker) -> HttpRequest:
    token_request = oauth_token_request()
    http_mocker.post(
        token_request,
        json_response({"access_token": NEW_ACCESS_TOKEN, "refresh_token": NEW_REFRESH_TOKEN, "expires_in": 3600, "token_type": "Bearer"}),
    )

    return token_request


def mock_companies(http_mocker: HttpMocker, bearer_token: str) -> HttpRequest:
    companies_request = list_request("companies", with_auth_header=True, bearer_token=bearer_token)
    http_mocker.get(companies_request, json_response([COMPANY]))

    return companies_request


def read_companies(config: Mapping[str, Any]) -> EntrypointOutput:
    catalog = full_refresh_catalog(["companies"])

    return read(get_source(config, catalog), config, catalog)


def emitted_configs(capsys: pytest.CaptureFixture[str]) -> List[Mapping[str, Any]]:
    messages = [json.loads(line) for line in capsys.readouterr().out.splitlines() if line.startswith("{")]

    return [message["control"]["connectorConfig"]["config"] for message in messages if message.get("type") == "CONTROL"]


def connection_specification() -> Mapping[str, Any]:
    return get_source(oauth_config()).spec(logging.getLogger("airbyte")).connectionSpecification


def credentials_option(auth_type: str) -> Mapping[str, Any]:
    options = connection_specification()["properties"]["credentials"]["oneOf"]

    return next(option for option in options if option["properties"]["auth_type"]["const"] == auth_type)


def test_spec_requires_credentials_with_api_token_or_oauth() -> None:
    specification = connection_specification()
    auth_types = {option["properties"]["auth_type"]["const"] for option in specification["properties"]["credentials"]["oneOf"]}

    assert specification["required"] == ["credentials"]
    assert auth_types == {"api_token", "oauth2.0"}


def test_spec_marks_every_credential_as_secret() -> None:
    api_token_properties = credentials_option("api_token")["properties"]
    oauth_properties = credentials_option("oauth2.0")["properties"]

    assert api_token_properties["api_token"]["airbyte_secret"] is True
    for secret_name in ["client_id", "client_secret", "refresh_token", "access_token"]:
        assert oauth_properties[secret_name]["airbyte_secret"] is True


def test_spec_requires_client_credentials_and_refresh_token_for_oauth() -> None:
    assert credentials_option("oauth2.0")["required"] == ["auth_type", "client_id", "client_secret", "refresh_token"]


def test_advanced_auth_uses_planhat_authorize_and_token_endpoints() -> None:
    advanced_auth = load_raw_manifest()["spec"]["advanced_auth"]
    connector_input = advanced_auth["oauth_config_specification"]["oauth_connector_input_specification"]

    assert advanced_auth["predicate_key"] == ["credentials", "auth_type"]
    assert advanced_auth["predicate_value"] == "oauth2.0"
    assert connector_input["consent_url"].startswith("https://ws.planhat.com/oauth/authorize?")
    assert "response_type=code" in connector_input["consent_url"]
    assert connector_input["scope"] == "inclusive"
    assert connector_input["access_token_url"] == "https://api.planhat.com/oauth/token"
    assert connector_input["access_token_params"]["grant_type"] == "authorization_code"


def test_advanced_auth_writes_tokens_and_client_credentials_into_credentials() -> None:
    oauth_specification = load_raw_manifest()["spec"]["advanced_auth"]["oauth_config_specification"]
    output_paths = {
        name: definition["path_in_connector_config"]
        for specification_name in ["complete_oauth_output_specification", "complete_oauth_server_output_specification"]
        for name, definition in oauth_specification[specification_name]["properties"].items()
    }

    assert output_paths == {
        "access_token": ["credentials", "access_token"],
        "refresh_token": ["credentials", "refresh_token"],
        "token_expiry_date": ["credentials", "token_expiry_date"],
        "client_id": ["credentials", "client_id"],
        "client_secret": ["credentials", "client_secret"],
    }


def test_api_token_in_credentials_authenticates_requests(capsys: pytest.CaptureFixture[str]) -> None:
    with HttpMocker() as http_mocker:
        companies_request = mock_companies(http_mocker, API_TOKEN)

        output = read_companies(ConfigBuilder().with_api_token(API_TOKEN).build())

        assert not output.errors
        assert records_of(output, "companies") == [COMPANY]
        assert not emitted_configs(capsys)
        http_mocker.assert_number_of_calls(companies_request, 1)


@pytest.mark.parametrize(
    "legacy_config",
    [
        ConfigBuilder().with_top_level_api_token(DIGIT_ONLY_API_TOKEN).build(),
        ConfigBuilder().with_top_level_api_token(DIGIT_ONLY_API_TOKEN).with_api_token(DIGIT_ONLY_API_TOKEN).build(),
    ],
    ids=["top_level_token_only", "top_level_token_next_to_credentials"],
)
def test_top_level_api_token_is_moved_into_credentials(legacy_config: Dict[str, Any], capsys: pytest.CaptureFixture[str]) -> None:
    with HttpMocker() as http_mocker:
        companies_request = mock_companies(http_mocker, DIGIT_ONLY_API_TOKEN)

        output = read_companies(legacy_config)

        assert not output.errors
        assert records_of(output, "companies") == [COMPANY]
        assert emitted_configs(capsys)[0] == {"credentials": {"auth_type": "api_token", "api_token": DIGIT_ONLY_API_TOKEN}}
        http_mocker.assert_number_of_calls(companies_request, 1)


def test_oauth_refreshes_access_token_and_authenticates_requests_with_it() -> None:
    with HttpMocker() as http_mocker:
        token_request = mock_oauth(http_mocker)
        companies_request = mock_companies(http_mocker, NEW_ACCESS_TOKEN)

        output = read_companies(oauth_config())

        assert not output.errors
        assert records_of(output, "companies") == [COMPANY]
        http_mocker.assert_number_of_calls(token_request, 1)
        http_mocker.assert_number_of_calls(companies_request, 1)


def test_oauth_refresh_persists_rotated_refresh_token(capsys: pytest.CaptureFixture[str]) -> None:
    with HttpMocker() as http_mocker:
        mock_oauth(http_mocker)
        mock_companies(http_mocker, NEW_ACCESS_TOKEN)

        output = read_companies(oauth_config())

        persisted_credentials = emitted_configs(capsys)[-1]["credentials"]
        assert not output.errors
        assert persisted_credentials["access_token"] == NEW_ACCESS_TOKEN
        assert persisted_credentials["refresh_token"] == NEW_REFRESH_TOKEN
        assert persisted_credentials["token_expiry_date"]


def test_oauth_reuses_unexpired_stored_access_token_without_spending_refresh_token() -> None:
    config = oauth_config(access_token="stored_access_token", token_expiry_date="2099-01-01T00:00:00Z")

    with HttpMocker() as http_mocker:
        companies_request = mock_companies(http_mocker, "stored_access_token")

        output = read_companies(config)

        assert not output.errors
        assert records_of(output, "companies") == [COMPANY]
        http_mocker.assert_number_of_calls(companies_request, 1)


def test_oauth_requests_one_token_for_all_streams() -> None:
    config = oauth_config()
    catalog = full_refresh_catalog(["companies", "endusers"])

    with HttpMocker() as http_mocker:
        token_request = mock_oauth(http_mocker)
        mock_companies(http_mocker, NEW_ACCESS_TOKEN)
        http_mocker.get(
            list_request("endusers", with_auth_header=True, bearer_token=NEW_ACCESS_TOKEN), json_response([{"_id": "enduser-1"}])
        )

        output = read(get_source(config, catalog), config, catalog)

        assert not output.errors
        assert {message.record.stream for message in output.records} == {"companies", "endusers"}
        http_mocker.assert_number_of_calls(token_request, 1)


@pytest.mark.parametrize(
    "rejected_status_code, oauth_error, user_facing_message",
    [
        (400, "invalid_grant", "Planhat rejected the OAuth refresh token"),
        (401, "invalid_client", "Planhat rejected the OAuth client ID or client secret"),
    ],
)
def test_oauth_rejected_refresh_asks_to_reauthenticate(rejected_status_code: int, oauth_error: str, user_facing_message: str) -> None:
    with HttpMocker() as http_mocker:
        http_mocker.post(oauth_token_request(), json_response({"error": oauth_error}, rejected_status_code))

        output = read_companies(oauth_config())

        error = output.errors[0].trace.error
        assert not output.records
        assert error.failure_type == FailureType.config_error
        assert user_facing_message in error.message
        assert "Re-authenticate with Planhat in the Airbyte source settings" in error.message


def test_oauth_check_succeeds_with_refreshed_access_token() -> None:
    config = oauth_config()

    with HttpMocker() as http_mocker:
        token_request = mock_oauth(http_mocker)
        for checked_stream_name in ["companies", "endusers"]:
            http_mocker.get(
                list_request(checked_stream_name, with_auth_header=True, bearer_token=NEW_ACCESS_TOKEN),
                json_response([{"_id": f"{checked_stream_name}-1"}]),
            )

        connection_status = get_source(config).check(logging.getLogger("airbyte"), config)

        assert connection_status.status == Status.SUCCEEDED
        http_mocker.assert_number_of_calls(token_request, 1)


def test_oauth_access_token_rejected_before_its_expiry_is_refreshed_once_then_retried() -> None:
    config = oauth_config(access_token="stored_access_token", token_expiry_date="2099-01-01T00:00:00Z")

    with HttpMocker() as http_mocker:
        rejected_request = list_request("companies", with_auth_header=True, bearer_token="stored_access_token")
        http_mocker.get(rejected_request, json_response({"message": "Invalid token"}, 401))
        token_request = mock_oauth(http_mocker)
        companies_request = mock_companies(http_mocker, NEW_ACCESS_TOKEN)

        output = read_companies(config)

        assert not output.errors
        assert records_of(output, "companies") == [COMPANY]
        for expected_single_call in [rejected_request, token_request, companies_request]:
            http_mocker.assert_number_of_calls(expected_single_call, 1)


def test_oauth_refreshed_access_token_rejected_again_fails_without_refreshing_twice() -> None:
    config = oauth_config(access_token="stored_access_token", token_expiry_date="2099-01-01T00:00:00Z")

    with HttpMocker() as http_mocker:
        http_mocker.get(
            list_request("companies", with_auth_header=True, bearer_token="stored_access_token"),
            json_response({"message": "Invalid token"}, 401),
        )
        token_request = mock_oauth(http_mocker)
        http_mocker.get(
            list_request("companies", with_auth_header=True, bearer_token=NEW_ACCESS_TOKEN),
            json_response({"message": "Invalid token"}, 401),
        )

        output = read_companies(config)

        assert not output.records
        assert output.errors[-1].trace.error.failure_type == FailureType.config_error
        http_mocker.assert_number_of_calls(token_request, 1)


def test_oauth_access_token_rejected_and_refresh_token_rejected_asks_to_reauthenticate() -> None:
    config = oauth_config(access_token="revoked_access_token", token_expiry_date="2099-01-01T00:00:00Z")

    with HttpMocker() as http_mocker:
        rejected_request = list_request("companies", with_auth_header=True, bearer_token="revoked_access_token")
        http_mocker.get(rejected_request, json_response({"message": "Invalid token"}, 401))
        token_request = oauth_token_request()
        http_mocker.post(token_request, json_response({"error": "invalid_grant"}, 400))

        output = read_companies(config)

        error = output.errors[0].trace.error
        assert not output.records
        assert error.failure_type == FailureType.config_error
        assert "Re-authenticate with Planhat in the Airbyte source settings" in error.message
        http_mocker.assert_number_of_calls(rejected_request, 1)
        http_mocker.assert_number_of_calls(token_request, 1)
