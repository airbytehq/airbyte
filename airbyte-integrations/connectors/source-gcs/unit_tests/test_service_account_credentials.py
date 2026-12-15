# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import logging
from types import SimpleNamespace
from unittest.mock import patch

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from google.oauth2 import service_account
from source_gcs.config import Config, ServiceAccountCredentials
from source_gcs.helpers import (
    GOOGLE_TOKEN_URI,
    GOOGLE_UNIVERSE_DOMAIN,
    INVALID_SERVICE_ACCOUNT_MESSAGE,
    get_gcs_client,
    load_service_account_credentials,
)
from source_gcs.stream_reader import SourceGCSStreamReader

from airbyte_cdk.models import FailureType
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


@pytest.fixture(scope="module")
def private_key_pem() -> str:
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    return key.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption(),
    ).decode()


def _base_key(private_key_pem: str, **overrides) -> dict:
    payload = {
        "type": "service_account",
        "project_id": "test-project",
        "private_key_id": "test-key-id",
        "private_key": private_key_pem,
        "client_email": "test@test-project.iam.gserviceaccount.com",
        "client_id": "1234567890",
        "token_uri": GOOGLE_TOKEN_URI,
    }
    payload.update(overrides)
    return payload


@pytest.mark.parametrize(
    "token_uri_present, token_uri",
    [
        (False, None),
        (True, "https://oauth2.googleapis.com/token"),
        (True, "https://accounts.google.com/o/oauth2/token"),
    ],
)
def test_accepts_allowed_token_uri_and_forces_google_endpoint(private_key_pem, token_uri_present, token_uri):
    payload = _base_key(private_key_pem)
    if not token_uri_present:
        payload.pop("token_uri")
    else:
        payload["token_uri"] = token_uri

    creds = load_service_account_credentials(json.dumps(payload))

    assert creds._token_uri == GOOGLE_TOKEN_URI
    assert creds.universe_domain == GOOGLE_UNIVERSE_DOMAIN
    assert creds._always_use_jwt_access is False


@pytest.mark.parametrize(
    "universe_domain_present, universe_domain",
    [
        (False, None),
        (True, None),
        (True, ""),
        (True, "googleapis.com"),
    ],
)
def test_accepts_allowed_universe_domain_and_uses_google_default(private_key_pem, universe_domain_present, universe_domain):
    payload = _base_key(private_key_pem)
    if universe_domain_present:
        payload["universe_domain"] = universe_domain

    creds = load_service_account_credentials(json.dumps(payload))

    assert creds.universe_domain == GOOGLE_UNIVERSE_DOMAIN
    assert creds._token_uri == GOOGLE_TOKEN_URI
    assert creds._always_use_jwt_access is False


@pytest.mark.parametrize(
    "raw_json",
    [
        "not-json",
        "",
        "[]",
        '"just-a-string"',
        "123",
        "null",
    ],
)
def test_rejects_malformed_or_non_object_json_before_google_auth(raw_json):
    with patch.object(service_account.Credentials, "from_service_account_info") as mock_loader:
        with pytest.raises(AirbyteTracedException) as exc_info:
            load_service_account_credentials(raw_json)

    mock_loader.assert_not_called()
    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.__cause__ is None


@pytest.mark.parametrize(
    "type_present, credential_type, marker",
    [
        (False, None, None),
        (True, None, None),
        (True, "", None),
        (True, " ", None),
        (True, "external_account", "external_account"),
        (True, "impersonated_service_account", "impersonated_service_account"),
        (True, "authorized_user", "authorized_user"),
        (True, "SERVICE_ACCOUNT", "SERVICE_ACCOUNT"),
        (True, " service_account ", " service_account "),
        (True, 123, "123"),
        (True, True, None),
        (True, ["service_account"], None),
        (True, {"value": "service_account"}, None),
    ],
)
def test_rejects_unsupported_type_before_google_auth(private_key_pem, type_present, credential_type, marker):
    payload = _base_key(private_key_pem)
    if not type_present:
        payload.pop("type")
    else:
        payload["type"] = credential_type

    with patch.object(service_account.Credentials, "from_service_account_info") as mock_loader:
        with pytest.raises(AirbyteTracedException) as exc_info:
            load_service_account_credentials(json.dumps(payload))

    mock_loader.assert_not_called()
    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.__cause__ is None
    if marker:
        assert marker not in (exc_info.value.message or "")
        assert marker not in (exc_info.value.internal_message or "")


@pytest.mark.parametrize(
    "token_uri, marker",
    [
        (None, None),
        ("", None),
        (" ", None),
        ("\t", None),
        ("\u00a0", None),
        ("http://oauth2.googleapis.com/token", "http://oauth2.googleapis.com/token"),
        ("http://accounts.google.com/o/oauth2/token", "http://accounts.google.com/o/oauth2/token"),
        ("https://oauth2.googleapis.com/token/", "https://oauth2.googleapis.com/token/"),
        ("https://oauth2.googleapis.com/token?extra=1", "extra=1"),
        ("https://oauth2.googleapis.com/token#frag", "#frag"),
        ("https://evil.example/token", "evil.example"),
        ("https://oauth2.googleapis.com.evil.example/token", "evil.example"),
        ("https://oauth2.googleapis.com/token ", "https://oauth2.googleapis.com/token "),
        (123, "123"),
        (True, None),
        (["https://oauth2.googleapis.com/token"], None),
        ({"url": "https://oauth2.googleapis.com/token"}, None),
    ],
)
def test_rejects_unsupported_token_uri_before_google_auth(private_key_pem, token_uri, marker):
    payload = _base_key(private_key_pem, token_uri=token_uri)

    with patch.object(service_account.Credentials, "from_service_account_info") as mock_loader:
        with pytest.raises(AirbyteTracedException) as exc_info:
            load_service_account_credentials(json.dumps(payload))

    mock_loader.assert_not_called()
    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.__cause__ is None
    if marker:
        assert marker not in (exc_info.value.message or "")
        assert marker not in (exc_info.value.internal_message or "")


@pytest.mark.parametrize(
    "universe_domain, marker",
    [
        (" ", None),
        ("\t", None),
        ("\u00a0", None),
        ("\u2003", None),
        ("example.com", "example.com"),
        ("googleapis.com.evil.example", "evil.example"),
        (" googleapis.com ", " googleapis.com "),
        ("GOOGLEAPIS.COM", "GOOGLEAPIS.COM"),
        ("https://googleapis.com", "https://googleapis.com"),
        (123, "123"),
        (False, None),
        (0, None),
        (["googleapis.com"], None),
        ({"domain": "googleapis.com"}, None),
    ],
)
def test_rejects_unsupported_universe_domain_before_google_auth(private_key_pem, universe_domain, marker):
    payload = _base_key(private_key_pem, universe_domain=universe_domain)

    with patch.object(service_account.Credentials, "from_service_account_info") as mock_loader:
        with pytest.raises(AirbyteTracedException) as exc_info:
            load_service_account_credentials(json.dumps(payload))

    mock_loader.assert_not_called()
    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.__cause__ is None
    if marker:
        assert marker not in (exc_info.value.message or "")
        assert marker not in (exc_info.value.internal_message or "")


def test_stream_reader_get_credentials_forces_google_endpoint(private_key_pem):
    payload = _base_key(private_key_pem, token_uri="https://accounts.google.com/o/oauth2/token")
    reader = SourceGCSStreamReader()
    reader.config = Config(
        credentials=ServiceAccountCredentials(service_account=json.dumps(payload), auth_type="Service"),
        bucket="test_bucket",
        streams=[],
    )

    creds = reader._get_credentials()

    assert creds._token_uri == GOOGLE_TOKEN_URI
    assert creds.universe_domain == GOOGLE_UNIVERSE_DOMAIN


def test_stream_reader_get_matching_files_propagates_config_error(private_key_pem):
    payload = _base_key(private_key_pem, token_uri="https://evil.example/token")
    reader = SourceGCSStreamReader()
    reader.config = Config(
        credentials=ServiceAccountCredentials(service_account=json.dumps(payload), auth_type="Service"),
        bucket="test_bucket",
        streams=[],
    )

    with patch.object(service_account.Credentials, "from_service_account_info") as mock_loader:
        with pytest.raises(AirbyteTracedException) as exc_info:
            list(reader.get_matching_files(["**/*.csv"], None, logging.getLogger("airbyte")))

    mock_loader.assert_not_called()
    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.__cause__ is None
    assert "evil.example" not in (exc_info.value.message or "")
    assert "evil.example" not in (exc_info.value.internal_message or "")


def test_strips_unlisted_fields_before_google_auth(private_key_pem):
    payload = _base_key(
        private_key_pem,
        trust_boundary={"locations": ["us-central1"]},
        unexpected_field="should-not-pass",
    )

    with patch.object(
        service_account.Credentials,
        "from_service_account_info",
        wraps=service_account.Credentials.from_service_account_info,
    ) as spy_loader:
        creds = load_service_account_credentials(json.dumps(payload))

    passed_info = spy_loader.call_args.args[0]
    assert "trust_boundary" not in passed_info
    assert "unexpected_field" not in passed_info
    assert set(passed_info.keys()) == {
        "type",
        "client_email",
        "private_key",
        "private_key_id",
        "project_id",
        "token_uri",
        "universe_domain",
    }
    assert creds._token_uri == GOOGLE_TOKEN_URI
    assert creds.universe_domain == GOOGLE_UNIVERSE_DOMAIN


def test_legacy_get_gcs_client_validates_before_google_auth(private_key_pem):
    payload = _base_key(private_key_pem, token_uri="https://evil.example/token")
    legacy_config = SimpleNamespace(credentials=SimpleNamespace(auth_type="Service", service_account=json.dumps(payload)))

    with patch.object(service_account.Credentials, "from_service_account_info") as mock_loader:
        with pytest.raises(AirbyteTracedException) as exc_info:
            get_gcs_client(legacy_config)

    mock_loader.assert_not_called()
    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.__cause__ is None
    assert "evil.example" not in (exc_info.value.message or "")


def test_malformed_private_key_returns_constant_config_error(private_key_pem):
    payload = _base_key(private_key_pem, private_key="not-a-valid-pem-marker")

    with pytest.raises(AirbyteTracedException) as exc_info:
        load_service_account_credentials(json.dumps(payload))

    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.message == INVALID_SERVICE_ACCOUNT_MESSAGE
    assert exc_info.value.__cause__ is None
    assert exc_info.value.__suppress_context__ is True
    for text in (exc_info.value.message or "", exc_info.value.internal_message or ""):
        assert "not-a-valid-pem-marker" not in text
        assert "Could not deserialize" not in text
        assert "PEM" not in text


def test_missing_client_email_returns_constant_config_error(private_key_pem):
    payload = _base_key(private_key_pem)
    payload.pop("client_email")

    with pytest.raises(AirbyteTracedException) as exc_info:
        load_service_account_credentials(json.dumps(payload))

    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.message == INVALID_SERVICE_ACCOUNT_MESSAGE
    assert exc_info.value.__cause__ is None
    assert exc_info.value.__suppress_context__ is True
    for text in (exc_info.value.message or "", exc_info.value.internal_message or ""):
        assert "client_email" not in text
        assert "missing fields" not in text


def test_missing_private_key_returns_constant_config_error(private_key_pem):
    payload = _base_key(private_key_pem)
    payload.pop("private_key")

    with pytest.raises(AirbyteTracedException) as exc_info:
        load_service_account_credentials(json.dumps(payload))

    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.message == INVALID_SERVICE_ACCOUNT_MESSAGE
    assert exc_info.value.__cause__ is None
    assert exc_info.value.__suppress_context__ is True
    for text in (exc_info.value.message or "", exc_info.value.internal_message or ""):
        assert "private_key" not in text


@pytest.mark.parametrize(
    "loader_error",
    [
        ValueError("library-value-error-marker"),
        TypeError("library-type-error-marker"),
        KeyError("library-key-error-marker"),
    ],
)
def test_wraps_google_auth_load_errors_without_library_message(private_key_pem, loader_error):
    payload = _base_key(private_key_pem)

    with patch.object(service_account.Credentials, "from_service_account_info", side_effect=loader_error):
        with pytest.raises(AirbyteTracedException) as exc_info:
            load_service_account_credentials(json.dumps(payload))

    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.message == INVALID_SERVICE_ACCOUNT_MESSAGE
    assert exc_info.value.__cause__ is None
    assert exc_info.value.__suppress_context__ is True
    for text in (exc_info.value.message or "", exc_info.value.internal_message or ""):
        assert "marker" not in text


def test_stream_reader_get_matching_files_surfaces_config_error_for_malformed_private_key(private_key_pem):
    payload = _base_key(private_key_pem, private_key="malformed-key-marker")
    reader = SourceGCSStreamReader()
    reader.config = Config(
        credentials=ServiceAccountCredentials(service_account=json.dumps(payload), auth_type="Service"),
        bucket="test_bucket",
        streams=[],
    )

    with pytest.raises(AirbyteTracedException) as exc_info:
        list(reader.get_matching_files(["**/*.csv"], None, logging.getLogger("airbyte")))

    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.message == INVALID_SERVICE_ACCOUNT_MESSAGE
    assert exc_info.value.__cause__ is None
    for text in (exc_info.value.message or "", exc_info.value.internal_message or ""):
        assert "malformed-key-marker" not in text
        assert "Could not deserialize" not in text
