# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from unittest.mock import Mock, patch

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from google.oauth2 import service_account
from source_google_drive import SourceGoogleDrive
from source_google_drive.spec import SourceGoogleDriveSpec
from source_google_drive.stream_permissions_reader import SourceGoogleDriveStreamPermissionsReader
from source_google_drive.stream_reader import SourceGoogleDriveStreamReader
from source_google_drive.utils import INVALID_SERVICE_ACCOUNT_INFO_MESSAGE, parse_service_account_info

from airbyte_cdk import AirbyteTracedException, FailureType


GOOGLE_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"


@pytest.fixture(scope="module")
def service_account_info():
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    return {
        "type": "service_account",
        "client_email": "test@example.iam.gserviceaccount.com",
        "private_key": key.private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()
        ).decode(),
        "token_uri": GOOGLE_TOKEN_ENDPOINT,
    }


@pytest.fixture(
    params=[
        (SourceGoogleDriveStreamReader, "stream_reader", "drive", "v3"),
        (SourceGoogleDriveStreamPermissionsReader, "stream_permissions_reader", "drive", "v3"),
        (SourceGoogleDriveStreamPermissionsReader, "stream_permissions_reader", "admin", "directory_v1"),
    ]
)
def reader_context(request):
    return request.param


def configured_reader(reader_cls, info):
    reader = reader_cls()
    reader.config = SourceGoogleDriveSpec(
        folder_url="https://drive.google.com/drive/folders/test",
        streams=[],
        credentials={"auth_type": "Service", "service_account_info": json.dumps(info)},
    )
    return reader


@pytest.mark.parametrize(
    "field,value",
    [
        ("type", None),
        ("type", "authorized_user"),
        ("type", "external_account"),
        ("type", "impersonated_service_account"),
        ("type", "SERVICE_ACCOUNT"),
        ("type", ""),
        ("type", 1),
        ("type", {}),
        ("token_uri", "https://example.com/token"),
        ("token_uri", GOOGLE_TOKEN_ENDPOINT.replace("https:", "http:")),
        ("token_uri", "https://oauth2.googleapis.com/token/"),
        ("token_uri", "https://oauth2.googleapis.com/token?query=value"),
        ("token_uri", "https://oauth2.googleapis.com/token#fragment"),
        ("token_uri", "https://oauth2.googleapis.com:443/token"),
        ("token_uri", "https://OAUTH2.GOOGLEAPIS.COM/token"),
        ("token_uri", " https://oauth2.googleapis.com/token"),
        ("token_uri", ""),
        ("token_uri", " "),
        ("token_uri", "\t"),
        ("token_uri", None),
        ("token_uri", True),
        ("token_uri", [GOOGLE_TOKEN_ENDPOINT]),
        ("token_uri", {}),
        ("universe_domain", "example.com"),
        ("universe_domain", "GOOGLEAPIS.COM"),
        ("universe_domain", "googleapis.com."),
        ("universe_domain", " googleapis.com"),
        ("universe_domain", " "),
        ("universe_domain", "\t"),
        ("universe_domain", "\u00a0"),
        ("universe_domain", None),
        ("universe_domain", False),
        ("universe_domain", ["googleapis.com"]),
        ("universe_domain", {}),
    ],
)
def test_invalid_fields_fail_before_credential_loading(reader_context, field, value):
    reader_cls, module, service, version = reader_context
    reader = configured_reader(reader_cls, {"type": "service_account", field: value})
    with (
        patch(f"source_google_drive.{module}.service_account.Credentials.from_service_account_info") as load,
        patch(f"source_google_drive.{module}.build") as build,
    ):
        with pytest.raises(AirbyteTracedException) as error:
            reader._build_google_service(service, version)
    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == f"Invalid service account field: {field}."
    assert error.value.internal_message is None
    load.assert_not_called()
    build.assert_not_called()


@pytest.mark.parametrize("info", [{}, {"token_uri": GOOGLE_TOKEN_ENDPOINT}])
def test_missing_type_is_rejected(info):
    with pytest.raises(AirbyteTracedException, match="^Invalid service account field: type\\.$"):
        parse_service_account_info(json.dumps(info))


@pytest.mark.parametrize("value", ["{", "not-json", "null", "[]", '"text"', "1"])
def test_invalid_json_has_a_field_only_error(value):
    with pytest.raises(AirbyteTracedException, match="^Invalid service_account_info\\.$") as error:
        parse_service_account_info(value)
    assert error.value.__cause__ is None


@pytest.mark.parametrize("token_uri", [None, GOOGLE_TOKEN_ENDPOINT, "https://accounts.google.com/o/oauth2/token"])
@pytest.mark.parametrize("universe_domain", [None, "", "googleapis.com"])
def test_normal_key_uses_fixed_google_endpoints(reader_context, service_account_info, token_uri, universe_domain):
    reader_cls, module, service, version = reader_context
    info = dict(service_account_info)
    if token_uri is None:
        info.pop("token_uri")
    else:
        info["token_uri"] = token_uri
    if universe_domain is not None:
        info["universe_domain"] = universe_domain
    reader = configured_reader(reader_cls, info)
    scopes = ["https://www.googleapis.com/auth/drive.readonly"]
    with patch(f"source_google_drive.{module}.build") as build:
        assert reader._build_google_service(service, version, scopes) is build.return_value
    creds = build.call_args.kwargs["credentials"]
    assert isinstance(creds, service_account.Credentials)
    assert creds._token_uri == GOOGLE_TOKEN_ENDPOINT
    assert creds.universe_domain == "googleapis.com"
    assert creds.scopes == scopes
    response = Mock(status=200, data=b'{"access_token":"test-token","expires_in":3600}')
    request = Mock(return_value=response)
    creds.refresh(request)
    assert request.call_args.kwargs["url"] == GOOGLE_TOKEN_ENDPOINT


@pytest.mark.parametrize("domain,expected", [("", "googleapis.com"), (" ", " "), ("\t", "\t"), ("\u00a0", "\u00a0")])
def test_universe_blank_rule_matches_google_auth(service_account_info, domain, expected):
    creds = service_account.Credentials.from_service_account_info({**service_account_info, "universe_domain": domain})
    assert creds.universe_domain == expected


@pytest.mark.parametrize(
    "field,value", [("type", "external_account"), ("token_uri", "https://example.com/token"), ("universe_domain", "example.com")]
)
def test_check_rejects_invalid_fields_before_google_calls(field, value):
    config = {
        "folder_url": "https://drive.google.com/drive/folders/test",
        "streams": [{"name": "test", "globs": ["**"], "format": {"filetype": "jsonl"}}],
        "credentials": {"auth_type": "Service", "service_account_info": json.dumps({"type": "service_account", field: value})},
    }
    source = SourceGoogleDrive(catalog=None, config=None, state=None)
    with (
        patch("source_google_drive.stream_reader.build") as build,
        patch("source_google_drive.stream_reader.service_account.Credentials.from_service_account_info") as load,
    ):
        with pytest.raises(AirbyteTracedException) as error:
            source.check_connection(Mock(), config)
    assert error.value.failure_type == FailureType.config_error
    assert field in error.value.message
    load.assert_not_called()
    build.assert_not_called()


@pytest.mark.parametrize(
    "field,value", [("type", "external_account"), ("token_uri", "https://example.com/token"), ("universe_domain", "example.com")]
)
def test_file_listing_rejects_invalid_fields_before_google_calls(field, value):
    reader = configured_reader(SourceGoogleDriveStreamReader, {"type": "service_account", field: value})
    with (
        patch("source_google_drive.stream_reader.build") as build,
        patch("source_google_drive.stream_reader.service_account.Credentials.from_service_account_info") as load,
    ):
        with pytest.raises(AirbyteTracedException) as error:
            list(reader.get_matching_files(["**"], None, Mock()))
    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == f"Invalid service account field: {field}."
    load.assert_not_called()
    build.assert_not_called()


def test_malformed_private_key_returns_constant_config_error(reader_context, service_account_info):
    reader_cls, module, service, version = reader_context
    info = {**service_account_info, "private_key": "not-a-valid-pem-marker"}
    reader = configured_reader(reader_cls, info)

    with patch(f"source_google_drive.{module}.build") as build:
        with pytest.raises(AirbyteTracedException) as error:
            reader._build_google_service(service, version)

    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == INVALID_SERVICE_ACCOUNT_INFO_MESSAGE
    assert error.value.internal_message is None
    assert error.value.__cause__ is None
    assert error.value.__suppress_context__ is True
    assert "not-a-valid-pem-marker" not in (error.value.message or "")
    assert "Could not deserialize" not in (error.value.message or "")
    build.assert_not_called()


def test_missing_client_email_returns_constant_config_error(reader_context, service_account_info):
    reader_cls, module, service, version = reader_context
    info = dict(service_account_info)
    info.pop("client_email")
    reader = configured_reader(reader_cls, info)

    with patch(f"source_google_drive.{module}.build") as build:
        with pytest.raises(AirbyteTracedException) as error:
            reader._build_google_service(service, version)

    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == INVALID_SERVICE_ACCOUNT_INFO_MESSAGE
    assert error.value.internal_message is None
    assert error.value.__cause__ is None
    assert error.value.__suppress_context__ is True
    assert "client_email" not in (error.value.message or "")
    build.assert_not_called()


def test_missing_private_key_returns_constant_config_error(reader_context, service_account_info):
    reader_cls, module, service, version = reader_context
    info = dict(service_account_info)
    info.pop("private_key")
    reader = configured_reader(reader_cls, info)

    with patch(f"source_google_drive.{module}.build") as build:
        with pytest.raises(AirbyteTracedException) as error:
            reader._build_google_service(service, version)

    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == INVALID_SERVICE_ACCOUNT_INFO_MESSAGE
    assert error.value.internal_message is None
    assert error.value.__cause__ is None
    assert error.value.__suppress_context__ is True
    build.assert_not_called()


@pytest.mark.parametrize(
    "loader_error",
    [
        ValueError("library-value-error-marker"),
        TypeError("library-type-error-marker"),
        KeyError("library-key-error-marker"),
    ],
)
def test_wraps_google_auth_load_errors_without_library_message(reader_context, service_account_info, loader_error):
    reader_cls, module, service, version = reader_context
    reader = configured_reader(reader_cls, service_account_info)

    with (
        patch(f"source_google_drive.{module}.service_account.Credentials.from_service_account_info", side_effect=loader_error),
        patch(f"source_google_drive.{module}.build") as build,
    ):
        with pytest.raises(AirbyteTracedException) as error:
            reader._build_google_service(service, version)

    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == INVALID_SERVICE_ACCOUNT_INFO_MESSAGE
    assert error.value.internal_message is None
    assert error.value.__cause__ is None
    assert error.value.__suppress_context__ is True
    assert "marker" not in (error.value.message or "")
    build.assert_not_called()


def test_check_returns_constant_config_error_for_malformed_private_key(service_account_info):
    info = {**service_account_info, "private_key": "not-a-valid-pem-marker"}
    config = {
        "folder_url": "https://drive.google.com/drive/folders/test",
        "streams": [{"name": "test", "globs": ["**"], "format": {"filetype": "jsonl"}}],
        "credentials": {"auth_type": "Service", "service_account_info": json.dumps(info)},
    }
    source = SourceGoogleDrive(catalog=None, config=None, state=None)

    with patch("source_google_drive.stream_reader.build") as build:
        with pytest.raises(AirbyteTracedException) as error:
            source.check_connection(Mock(), config)

    assert error.value.failure_type == FailureType.config_error
    assert INVALID_SERVICE_ACCOUNT_INFO_MESSAGE in (error.value.message or "")
    for text in (error.value.message or "", error.value.internal_message or ""):
        assert "not-a-valid-pem-marker" not in text
        assert "Could not deserialize" not in text
    build.assert_not_called()
