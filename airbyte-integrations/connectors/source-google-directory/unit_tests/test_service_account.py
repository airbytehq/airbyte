#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import json
import logging

import pytest
import rsa
from google.auth.transport.requests import Request
from source_google_directory.api import API, GOOGLE_TOKEN_URI, SCOPES
from source_google_directory.source import SourceGoogleDirectory

from airbyte_cdk.models import (
    AirbyteStream,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    FailureType,
    Status,
    SyncMode,
)
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


@pytest.fixture(scope="module")
def service_account_key():
    _, private_key = rsa.newkeys(1024)
    return {
        "type": "service_account",
        "client_email": "service@example.iam.gserviceaccount.com",
        "private_key": private_key.save_pkcs1().decode(),
        "token_uri": GOOGLE_TOKEN_URI,
    }


@pytest.mark.parametrize("token_uri", [None, GOOGLE_TOKEN_URI, "https://accounts.google.com/o/oauth2/token"])
@pytest.mark.parametrize("universe_domain", [None, "", "googleapis.com"])
def test_normal_key_refreshes_at_google_endpoint(service_account_key, token_uri, universe_domain, requests_mock):
    key = {**service_account_key}
    if token_uri is None:
        key.pop("token_uri")
    else:
        key["token_uri"] = token_uri
    if universe_domain is not None:
        key["universe_domain"] = universe_domain
    api = API({"credentials_json": json.dumps(key), "email": "admin@example.com"})
    api._obtain_service_account_creds()

    requests_mock.post(GOOGLE_TOKEN_URI, json={"access_token": "unit-test-token", "expires_in": 3600})
    api._creds.refresh(Request())

    assert api._creds.valid
    assert api._creds.scopes == SCOPES
    assert api._creds.universe_domain == "googleapis.com"
    assert requests_mock.call_count == 1
    assert requests_mock.last_request.url == GOOGLE_TOKEN_URI
    assert requests_mock.last_request.method == "POST"


@pytest.mark.parametrize(
    "field,value",
    [
        ("type", "external_account"),
        ("type", "impersonated_service_account"),
        ("type", "authorized_user"),
        ("type", "SERVICE_ACCOUNT"),
        ("type", ""),
        ("type", None),
        ("type", 123),
        ("type", ["service_account"]),
        ("token_uri", "https://example.com/token"),
        ("token_uri", "http://oauth2.googleapis.com/token"),
        ("token_uri", "https://oauth2.googleapis.com/other"),
        ("token_uri", "https://oauth2.googleapis.com/token/"),
        ("token_uri", "https://oauth2.googleapis.com/token?key=value"),
        ("token_uri", "https://oauth2.googleapis.com/token#fragment"),
        ("token_uri", "https://oauth2.googleapis.com:443/token"),
        ("token_uri", "https://OAUTH2.GOOGLEAPIS.COM/token"),
        ("token_uri", " https://oauth2.googleapis.com/token"),
        ("token_uri", "https://oauth2.googleapis.com.example.com/token"),
        ("token_uri", ""),
        ("token_uri", " "),
        ("token_uri", "\t"),
        ("token_uri", None),
        ("token_uri", 123),
        ("token_uri", [GOOGLE_TOKEN_URI]),
        ("token_uri", {"endpoint": GOOGLE_TOKEN_URI}),
        ("universe_domain", "example.com"),
        ("universe_domain", "GOOGLEAPIS.COM"),
        ("universe_domain", "googleapis.com.example.com"),
        ("universe_domain", " googleapis.com"),
        ("universe_domain", " "),
        ("universe_domain", "\t"),
        ("universe_domain", "\u00a0"),
        ("universe_domain", "\u2003"),
        ("universe_domain", None),
        ("universe_domain", 123),
        ("universe_domain", ["googleapis.com"]),
        ("universe_domain", {"domain": "googleapis.com"}),
    ],
)
def test_rejects_invalid_fields_before_credential_loading(field, value, mocker, requests_mock):
    loader = mocker.patch("source_google_directory.api.service_account.Credentials.from_service_account_info")
    api = API({"credentials_json": json.dumps({"type": "service_account", field: value}), "email": "admin@example.com"})

    with pytest.raises(AirbyteTracedException) as error:
        api._obtain_service_account_creds()

    assert error.value.message == f"Invalid service account key field: {field}."
    assert error.value.failure_type == FailureType.config_error
    assert error.value.__cause__ is None
    loader.assert_not_called()
    assert requests_mock.call_count == 0


def test_rejects_missing_type():
    with pytest.raises(AirbyteTracedException, match="Invalid service account key field: type."):
        API._load_account_info("{}")


@pytest.mark.parametrize("value", [[], None, "service_account", 123])
def test_rejects_non_object_key(value):
    with pytest.raises(AirbyteTracedException) as error:
        API._load_account_info(json.dumps(value))
    assert error.value.message == "Invalid credentials_json."
    assert error.value.failure_type == FailureType.config_error


@pytest.mark.parametrize("value", ["", "{", '{"type":', None, 123])
def test_rejects_malformed_key(value):
    with pytest.raises(AirbyteTracedException) as error:
        API._load_account_info(value)
    assert error.value.message == "Invalid credentials_json."
    assert error.value.internal_message == "Invalid credentials_json."
    assert error.value.failure_type == FailureType.config_error
    assert error.value.__cause__ is None
    assert error.value.__suppress_context__


@pytest.mark.parametrize("operation", ["check", "read"])
@pytest.mark.parametrize("legacy_config", [False, True])
@pytest.mark.parametrize("field", ["type", "token_uri", "universe_domain"])
def test_check_and_read_reject_invalid_fields_before_network(operation, legacy_config, field, mocker, requests_mock):
    credentials = {"credentials_json": json.dumps({"type": "service_account", field: "unsupported-value"}), "email": "admin@example.com"}
    config = credentials if legacy_config else {"credentials": credentials}
    source = SourceGoogleDirectory()
    loader = mocker.patch("source_google_directory.api.service_account.Credentials.from_service_account_info")
    build = mocker.patch("source_google_directory.api.build")
    logger = logging.getLogger("test")

    if operation == "check":
        status = source.check(logger, config)
        assert status.status == Status.FAILED
        assert status.message == f"AirbyteTracedException('Invalid service account key field: {field}.')"
    else:
        catalog = ConfiguredAirbyteCatalog(
            streams=[
                ConfiguredAirbyteStream(
                    stream=AirbyteStream(name="users", json_schema={}, supported_sync_modes=[SyncMode.full_refresh]),
                    sync_mode=SyncMode.full_refresh,
                    destination_sync_mode=DestinationSyncMode.append,
                )
            ]
        )
        with pytest.raises(AirbyteTracedException) as error:
            list(source.read(logger, config, catalog))
        assert error.value.message == f"Invalid service account key field: {field}."
        assert error.value.failure_type == FailureType.config_error

    loader.assert_not_called()
    build.assert_not_called()
    assert requests_mock.call_count == 0
