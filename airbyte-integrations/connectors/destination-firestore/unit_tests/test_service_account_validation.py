#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import http.server
import json
import logging
import threading
from types import SimpleNamespace
from unittest.mock import patch

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from destination_firestore.destination import DestinationFirestore
from destination_firestore.writer import (
    GOOGLE_TOKEN_ENDPOINT,
    GOOGLE_UNIVERSE_DOMAIN,
    INVALID_CREDENTIALS_JSON_MESSAGE,
    FirestoreWriter,
)
from google.oauth2 import service_account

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
    private_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    pem = private_key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    ).decode("ascii")
    return {
        "type": "service_account",
        "project_id": "test-project",
        "private_key_id": "test-key-id",
        "private_key": pem,
        "client_email": "service@test-project.iam.gserviceaccount.com",
        "client_id": "123456789",
        "token_uri": GOOGLE_TOKEN_ENDPOINT,
    }


@pytest.mark.parametrize(
    "token_uri",
    [
        None,
        GOOGLE_TOKEN_ENDPOINT,
        "https://accounts.google.com/o/oauth2/token",
    ],
)
@pytest.mark.parametrize("universe_domain", [None, "", GOOGLE_UNIVERSE_DOMAIN])
def test_valid_service_account_key_uses_google_endpoints(service_account_key, token_uri, universe_domain):
    key = dict(service_account_key)
    if token_uri is None:
        key.pop("token_uri")
    else:
        key["token_uri"] = token_uri
    if universe_domain is not None:
        key["universe_domain"] = universe_domain

    with patch("destination_firestore.writer.firestore.Client") as mock_client:
        FirestoreWriter(project_id="test-project", credentials_json=json.dumps(key))

    mock_client.assert_called_once()
    kwargs = mock_client.call_args.kwargs
    assert kwargs["project"] == "test-project"
    creds = kwargs["credentials"]
    assert isinstance(creds, service_account.Credentials)
    assert creds._token_uri == GOOGLE_TOKEN_ENDPOINT
    assert creds.universe_domain == GOOGLE_UNIVERSE_DOMAIN

    recorded_requests = []

    def fake_request(url, method="GET", body=None, headers=None, timeout=None, **extra):
        recorded_requests.append((method, url))
        return SimpleNamespace(status=200, data=b'{"access_token":"test-token","expires_in":3600}')

    creds.refresh(fake_request)
    assert creds.token == "test-token"
    assert recorded_requests == [("POST", GOOGLE_TOKEN_ENDPOINT)]


ABSENT = object()


@pytest.mark.parametrize("credentials_json", [ABSENT, None, "", "   ", 123])
def test_rejects_empty_or_absent_credentials_json(credentials_json):
    config = {"project_id": "test-project"}
    if credentials_json is not ABSENT:
        config["credentials_json"] = credentials_json

    destination = DestinationFirestore()
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(name="users", json_schema={}, supported_sync_modes=[SyncMode.full_refresh]),
                sync_mode=SyncMode.full_refresh,
                destination_sync_mode=DestinationSyncMode.append,
            )
        ]
    )

    with (
        patch("destination_firestore.writer.service_account.Credentials.from_service_account_info") as mock_loader,
        patch("destination_firestore.writer.firestore.Client") as mock_client,
    ):
        with pytest.raises(AirbyteTracedException) as exc_info:
            FirestoreWriter(**config)

        assert exc_info.value.message == INVALID_CREDENTIALS_JSON_MESSAGE
        assert exc_info.value.internal_message == INVALID_CREDENTIALS_JSON_MESSAGE
        assert exc_info.value.failure_type == FailureType.config_error
        assert exc_info.value.__cause__ is None

        status = destination.check(logging.getLogger("test"), config)
        assert status.status == Status.FAILED
        assert status.message == INVALID_CREDENTIALS_JSON_MESSAGE

        with pytest.raises(AirbyteTracedException) as write_exc:
            list(destination.write(config, catalog, []))
        assert write_exc.value.message == INVALID_CREDENTIALS_JSON_MESSAGE
        assert write_exc.value.failure_type == FailureType.config_error

    mock_loader.assert_not_called()
    mock_client.assert_not_called()


@pytest.mark.parametrize(
    "field,value",
    [
        ("type", "external_account"),
        ("type", "impersonated_service_account"),
        ("type", "authorized_user"),
        ("type", "SERVICE_ACCOUNT"),
        ("type", ""),
        ("type", " "),
        ("type", None),
        ("type", 123),
        ("type", True),
        ("type", ["service_account"]),
        ("type", {"type": "service_account"}),
        ("token_uri", "https://example.com/token"),
        ("token_uri", "http" + "://oauth2.googleapis.com/token"),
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
        ("token_uri", "\u00a0"),
        ("token_uri", None),
        ("token_uri", 123),
        ("token_uri", True),
        ("token_uri", [GOOGLE_TOKEN_ENDPOINT]),
        ("token_uri", {"endpoint": GOOGLE_TOKEN_ENDPOINT}),
        ("universe_domain", "example.com"),
        ("universe_domain", "GOOGLEAPIS.COM"),
        ("universe_domain", "googleapis.com."),
        ("universe_domain", " googleapis.com"),
        ("universe_domain", "googleapis.com.example.com"),
        ("universe_domain", " "),
        ("universe_domain", "\t"),
        ("universe_domain", "\u00a0"),
        ("universe_domain", "\u2003"),
        ("universe_domain", None),
        ("universe_domain", 123),
        ("universe_domain", True),
        ("universe_domain", False),
        ("universe_domain", [GOOGLE_UNIVERSE_DOMAIN]),
        ("universe_domain", {"domain": GOOGLE_UNIVERSE_DOMAIN}),
    ],
)
def test_rejects_invalid_service_account_fields_before_loading(field, value):
    payload = {"type": "service_account", field: value}
    with (
        patch("destination_firestore.writer.service_account.Credentials.from_service_account_info") as mock_loader,
        patch("destination_firestore.writer.firestore.Client") as mock_client,
    ):
        with pytest.raises(AirbyteTracedException) as exc_info:
            FirestoreWriter(project_id="test-project", credentials_json=json.dumps(payload))

    expected_message = f"Invalid service account key field: {field}."
    assert exc_info.value.message == expected_message
    assert exc_info.value.internal_message == expected_message
    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.__cause__ is None
    if isinstance(value, str) and value and value not in expected_message:
        assert value not in exc_info.value.message
        assert value not in exc_info.value.internal_message
    mock_loader.assert_not_called()
    mock_client.assert_not_called()


def test_rejects_missing_type_before_loading():
    with (
        patch("destination_firestore.writer.service_account.Credentials.from_service_account_info") as mock_loader,
        patch("destination_firestore.writer.firestore.Client") as mock_client,
    ):
        with pytest.raises(AirbyteTracedException) as exc_info:
            FirestoreWriter(project_id="test-project", credentials_json="{}")

    assert exc_info.value.message == "Invalid service account key field: type."
    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.__cause__ is None
    mock_loader.assert_not_called()
    mock_client.assert_not_called()


def test_rejects_local_token_uri_without_sending_http_request(service_account_key):
    requests_received = []

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_POST(self):
            requests_received.append(self.path)
            self.send_response(200)
            self.end_headers()

        def log_message(self, *args):
            pass

    server = http.server.HTTPServer(("127.0.0.1", 0), Handler)
    port = server.server_address[1]
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        local_token_uri = "http" + f"://127.0.0.1:{port}/token"
        key = {**service_account_key, "token_uri": local_token_uri}
        with pytest.raises(AirbyteTracedException) as exc_info:
            FirestoreWriter(project_id="test-project", credentials_json=json.dumps(key))

        assert exc_info.value.message == "Invalid service account key field: token_uri."
        assert exc_info.value.failure_type == FailureType.config_error
        assert f"127.0.0.1:{port}" not in exc_info.value.message
        assert requests_received == []
    finally:
        server.shutdown()
        server.server_close()


@pytest.mark.parametrize(
    "raw_json",
    [
        "{",
        "not-json",
        " ",
        "[]",
        "123",
        '"service_account"',
        "true",
        "null",
        "{}{}",
    ],
)
def test_rejects_malformed_or_non_object_credentials_json(raw_json):
    with (
        patch("destination_firestore.writer.service_account.Credentials.from_service_account_info") as mock_loader,
        patch("destination_firestore.writer.firestore.Client") as mock_client,
    ):
        with pytest.raises(AirbyteTracedException) as exc_info:
            FirestoreWriter(project_id="test-project", credentials_json=raw_json)

    assert exc_info.value.message == INVALID_CREDENTIALS_JSON_MESSAGE
    assert exc_info.value.internal_message == INVALID_CREDENTIALS_JSON_MESSAGE
    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.__cause__ is None
    mock_loader.assert_not_called()
    mock_client.assert_not_called()


@pytest.mark.parametrize("field", ["type", "token_uri", "universe_domain"])
def test_check_and_write_reject_invalid_fields_before_loading(field):
    sentinel = "unsupported-sentinel-value"
    config = {
        "project_id": "test-project",
        "credentials_json": json.dumps({"type": "service_account", field: sentinel}),
    }
    destination = DestinationFirestore()
    expected_message = f"Invalid service account key field: {field}."

    with (
        patch("destination_firestore.writer.service_account.Credentials.from_service_account_info") as mock_loader,
        patch("destination_firestore.writer.firestore.Client") as mock_client,
    ):
        status = destination.check(logging.getLogger("test"), config)
        assert status.status == Status.FAILED
        assert status.message == expected_message
        assert sentinel not in status.message

        catalog = ConfiguredAirbyteCatalog(
            streams=[
                ConfiguredAirbyteStream(
                    stream=AirbyteStream(name="users", json_schema={}, supported_sync_modes=[SyncMode.full_refresh]),
                    sync_mode=SyncMode.full_refresh,
                    destination_sync_mode=DestinationSyncMode.append,
                )
            ]
        )
        with pytest.raises(AirbyteTracedException) as exc_info:
            list(destination.write(config, catalog, []))

        assert exc_info.value.message == expected_message
        assert exc_info.value.failure_type == FailureType.config_error
        assert sentinel not in exc_info.value.message

    mock_loader.assert_not_called()
    mock_client.assert_not_called()


def test_strips_unlisted_fields_before_google_auth(service_account_key):
    payload = {
        **service_account_key,
        "trust_boundary": {"locations": ["in:us"]},
        "auth_uri": "https://example.com/auth",
        "quota_project_id": "other-project",
        "unexpected_field": "should-be-dropped",
    }

    with (
        patch(
            "destination_firestore.writer.service_account.Credentials.from_service_account_info",
            wraps=service_account.Credentials.from_service_account_info,
        ) as spy_loader,
        patch("destination_firestore.writer.firestore.Client"),
    ):
        FirestoreWriter(project_id="test-project", credentials_json=json.dumps(payload))

    spy_loader.assert_called_once()
    passed_info = spy_loader.call_args.args[0]
    assert set(passed_info.keys()) == {
        "type",
        "client_email",
        "private_key",
        "private_key_id",
        "project_id",
        "token_uri",
        "universe_domain",
    }
    assert passed_info["token_uri"] == GOOGLE_TOKEN_ENDPOINT
    assert passed_info["universe_domain"] == GOOGLE_UNIVERSE_DOMAIN


@pytest.mark.parametrize(
    "mutator,sentinel",
    [
        (lambda key: key.pop("private_key"), None),
        (lambda key: key.pop("client_email"), None),
        (lambda key: key.__setitem__("private_key", ["SENTINEL-SECRET-VALUE"]), "SENTINEL-SECRET-VALUE"),
        (lambda key: key.__setitem__("private_key", "SENTINEL-INVALID-PEM"), "SENTINEL-INVALID-PEM"),
        (lambda key: key.__setitem__("private_key", None), None),
    ],
)
def test_loader_errors_return_config_error_without_echoing_values(service_account_key, mutator, sentinel):
    payload = dict(service_account_key)
    mutator(payload)
    config = {"project_id": "test-project", "credentials_json": json.dumps(payload)}
    destination = DestinationFirestore()

    with patch("destination_firestore.writer.firestore.Client") as mock_client:
        with pytest.raises(AirbyteTracedException) as exc_info:
            FirestoreWriter(**config)

        assert exc_info.value.message == INVALID_CREDENTIALS_JSON_MESSAGE
        assert exc_info.value.internal_message == INVALID_CREDENTIALS_JSON_MESSAGE
        assert exc_info.value.failure_type == FailureType.config_error
        assert exc_info.value.__cause__ is None
        if sentinel:
            assert sentinel not in exc_info.value.message
            assert sentinel not in exc_info.value.internal_message

        status = destination.check(logging.getLogger("test"), config)
        assert status.status == Status.FAILED
        assert status.message == INVALID_CREDENTIALS_JSON_MESSAGE
        if sentinel:
            assert sentinel not in status.message

    mock_client.assert_not_called()


def test_run_entrypoint_invokes_destination_run(monkeypatch):
    from destination_firestore import run as run_module

    monkeypatch.setattr("sys.argv", ["destination-firestore", "spec"])
    with patch.object(run_module.DestinationFirestore, "run") as mock_run:
        run_module.run()

    mock_run.assert_called_once_with(["spec"])
