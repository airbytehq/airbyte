#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import json
from unittest.mock import patch

import pytest
import rsa
from destination_google_sheets.client import GOOGLE_TOKEN_URI, SCOPES, GoogleSheetsClient
from destination_google_sheets.destination import DestinationGoogleSheets
from google.auth.transport.requests import Request
from pyasn1.error import PyAsn1Error

from airbyte_cdk import AirbyteLogger
from airbyte_cdk.models import ConfiguredAirbyteCatalog, FailureType, Status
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


def configuration(key, as_json=True):
    return {
        "spreadsheet_id": "unit-test-sheet",
        "credentials": {"auth_type": "service", "service_account_info": json.dumps(key) if as_json else key},
    }


@pytest.mark.parametrize("as_json", [True, False])
@pytest.mark.parametrize("token_uri", [None, GOOGLE_TOKEN_URI, "https://accounts.google.com/o/oauth2/token"])
@pytest.mark.parametrize("universe_domain", [None, "", "googleapis.com"])
def test_normal_key_refreshes_at_google_endpoint(service_account_key, as_json, token_uri, universe_domain, requests_mock):
    key = {**service_account_key}
    if token_uri is None:
        key.pop("token_uri")
    else:
        key["token_uri"] = token_uri
    if universe_domain is not None:
        key["universe_domain"] = universe_domain
    original = key.copy()
    with patch("destination_google_sheets.client.pygsheets.authorize") as authorize:
        client = GoogleSheetsClient(configuration(key, as_json)).authorize()
        creds = authorize.call_args.kwargs["custom_credentials"]

    requests_mock.post(GOOGLE_TOKEN_URI, json={"access_token": "unit-test-token", "expires_in": 3600})
    creds.refresh(Request())

    assert creds.valid
    assert creds.scopes == SCOPES
    assert creds.universe_domain == "googleapis.com"
    assert requests_mock.call_count == 1
    assert requests_mock.last_request.url == GOOGLE_TOKEN_URI
    assert requests_mock.last_request.method == "POST"
    assert client.drive.retries == 100
    assert client.sheet.retries == 100
    assert key == original


@pytest.mark.parametrize("as_json", [True, False])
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
def test_rejects_invalid_fields_before_credential_loading(as_json, field, value, requests_mock):
    config = configuration({"type": "service_account", field: value}, as_json)
    with patch("destination_google_sheets.client.service_account.Credentials.from_service_account_info") as loader:
        with patch("destination_google_sheets.client.pygsheets.authorize") as authorize:
            with pytest.raises(AirbyteTracedException) as error:
                GoogleSheetsClient(config).authorize()
    assert error.value.message == f"Invalid service account key field: {field}."
    assert error.value.internal_message == error.value.message
    assert error.value.failure_type == FailureType.config_error
    assert error.value.__cause__ is None
    loader.assert_not_called()
    authorize.assert_not_called()
    assert requests_mock.call_count == 0


@pytest.mark.parametrize("as_json", [True, False])
def test_rejects_missing_type(as_json):
    with pytest.raises(AirbyteTracedException, match="Invalid service account key field: type."):
        GoogleSheetsClient(configuration({}, as_json)).authorize()


@pytest.mark.parametrize("value", ["", "{", '{"type":', "null", "[]", None, 123])
def test_rejects_invalid_key_shape(value, requests_mock):
    config = configuration({})
    config["credentials"]["service_account_info"] = value
    with patch("destination_google_sheets.client.service_account.Credentials.from_service_account_info") as loader:
        with patch("destination_google_sheets.client.pygsheets.authorize") as authorize:
            with pytest.raises(AirbyteTracedException) as error:
                GoogleSheetsClient(config).authorize()
    assert error.value.message == "Invalid service_account_info."
    assert error.value.internal_message == error.value.message
    assert error.value.failure_type == FailureType.config_error
    assert error.value.__cause__ is None
    loader.assert_not_called()
    authorize.assert_not_called()
    assert requests_mock.call_count == 0


@pytest.mark.parametrize("operation", ["check", "write"])
@pytest.mark.parametrize("as_json", [True, False])
@pytest.mark.parametrize("field", ["type", "token_uri", "universe_domain"])
def test_check_and_write_reject_invalid_fields_before_network(operation, as_json, field, requests_mock):
    config = configuration({"type": "service_account", field: "unsupported-value"}, as_json)
    destination = DestinationGoogleSheets()
    with patch("destination_google_sheets.client.service_account.Credentials.from_service_account_info") as loader:
        with patch("destination_google_sheets.client.pygsheets.authorize") as authorize:
            if operation == "check":
                status = destination.check(AirbyteLogger(), config)
                assert status.status == Status.FAILED
                assert status.message == f"An exception occurred: AirbyteTracedException('Invalid service account key field: {field}.')"
            else:
                with pytest.raises(AirbyteTracedException) as error:
                    list(destination.write(config, ConfiguredAirbyteCatalog(streams=[]), []))
                assert error.value.message == f"Invalid service account key field: {field}."
                assert error.value.failure_type == FailureType.config_error
    loader.assert_not_called()
    authorize.assert_not_called()
    assert requests_mock.call_count == 0


@pytest.fixture(params=["malformed_private_key", "truncated_private_key", "missing_client_email"])
def malformed_service_account_key(request, service_account_key):
    key = dict(service_account_key)
    if request.param == "malformed_private_key":
        key["private_key"] = "private-key-value-must-not-appear"
    elif request.param == "truncated_private_key":
        key["private_key"] = "-----BEGIN PRIVATE KEY-----\nMAMCAQ==\n-----END PRIVATE KEY-----\n"
    else:
        key.pop("client_email")
    return key


@pytest.mark.parametrize("as_json", [True, False])
def test_malformed_credentials_use_constant_config_error(malformed_service_account_key, as_json, requests_mock):
    with patch("destination_google_sheets.client.pygsheets.authorize") as authorize:
        with pytest.raises(AirbyteTracedException) as error:
            GoogleSheetsClient(configuration(malformed_service_account_key, as_json)).authorize()
    assert error.value.message == "Invalid service_account_info."
    assert error.value.internal_message == error.value.message
    assert error.value.failure_type == FailureType.config_error
    assert error.value.__cause__ is None
    assert error.value.__suppress_context__
    authorize.assert_not_called()
    assert requests_mock.call_count == 0


@pytest.mark.parametrize("error_type", [ValueError, TypeError, KeyError, PyAsn1Error])
def test_credential_loader_details_are_suppressed(error_type, service_account_key, requests_mock):
    import traceback

    detail = "library-detail-must-not-appear"
    with patch("destination_google_sheets.client.service_account.Credentials.from_service_account_info", side_effect=error_type(detail)):
        with patch("destination_google_sheets.client.pygsheets.authorize") as authorize:
            with pytest.raises(AirbyteTracedException) as error:
                GoogleSheetsClient(configuration(service_account_key)).authorize()
    assert error.value.message == "Invalid service_account_info."
    assert error.value.internal_message == error.value.message
    assert error.value.failure_type == FailureType.config_error
    assert error.value.__cause__ is None
    assert error.value.__suppress_context__
    assert detail not in "".join(traceback.format_exception(error.type, error.value, error.tb))
    authorize.assert_not_called()
    assert requests_mock.call_count == 0


@pytest.mark.parametrize("operation", ["check", "write"])
@pytest.mark.parametrize("as_json", [True, False])
def test_check_and_write_hide_credential_loader_errors(operation, as_json, malformed_service_account_key, requests_mock):
    config = configuration(malformed_service_account_key, as_json)
    destination = DestinationGoogleSheets()
    with patch("destination_google_sheets.client.pygsheets.authorize") as authorize:
        if operation == "check":
            status = destination.check(AirbyteLogger(), config)
            assert status.status == Status.FAILED
            assert status.message == "An exception occurred: AirbyteTracedException('Invalid service_account_info.')"
        else:
            with pytest.raises(AirbyteTracedException) as error:
                list(destination.write(config, ConfiguredAirbyteCatalog(streams=[]), []))
            assert error.value.message == "Invalid service_account_info."
            assert error.value.failure_type == FailureType.config_error
    authorize.assert_not_called()
    assert requests_mock.call_count == 0
