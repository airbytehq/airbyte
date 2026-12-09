# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import logging
from unittest.mock import patch

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from source_file.client import URLFile
from source_file.source import SourceFile

from airbyte_cdk.models import AirbyteStream, ConfiguredAirbyteCatalog, ConfiguredAirbyteStream, DestinationSyncMode, FailureType, SyncMode
from airbyte_cdk.utils import AirbyteTracedException


GOOGLE_TOKEN_URI = "https://oauth2.googleapis.com/token"


@pytest.fixture(scope="module")
def service_account_key():
    private_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    return {
        "type": "service_account",
        "project_id": "test-project",
        "private_key_id": "test-key",
        "private_key": private_key.private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()
        ).decode(),
        "client_email": "test@test-project.iam.gserviceaccount.com",
        "client_id": "123",
    }


@pytest.mark.parametrize("token_uri", [None, GOOGLE_TOKEN_URI, "https://accounts.google.com/o/oauth2/token"])
@pytest.mark.parametrize("universe_domain", [None, "", "googleapis.com"])
def test_normal_key_uses_fixed_google_endpoints(service_account_key, token_uri, universe_domain):
    key = dict(service_account_key)
    if token_uri is not None:
        key["token_uri"] = token_uri
    if universe_domain is not None:
        key["universe_domain"] = universe_domain
    provider = {"storage": "GCS", "service_account_json": json.dumps(key)}
    with patch("source_file.client.GCSClient") as client, patch("source_file.client.smart_open.open") as open_file:
        result = URLFile("gs://test-bucket/test.csv", provider)._open_gcs_url()
    credentials = client.call_args.kwargs["credentials"]
    assert credentials._token_uri == GOOGLE_TOKEN_URI
    assert credentials.universe_domain == "googleapis.com"
    assert credentials.service_account_email == key["client_email"]
    assert result == open_file.return_value


@pytest.mark.parametrize(
    "field,value",
    [
        ("type", value)
        for value in [None, "", "authorized_user", "external_account", "impersonated_service_account", "SERVICE_ACCOUNT", True, 123, [], {}]
    ]
    + [
        ("token_uri", value)
        for value in [
            None,
            "",
            " ",
            "\t",
            "https://example.com/token",
            "https://oauth2.googleapis.com/token/",
            "https://oauth2.googleapis.com/token?x=1",
            "https://oauth2.googleapis.com/token#fragment",
            "https://oauth2.googleapis.com:443/token",
            "http://oauth2.googleapis.com/token",
            "https://OAUTH2.GOOGLEAPIS.COM/token",
            " https://oauth2.googleapis.com/token",
            True,
            123,
            [],
            {},
        ]
    ]
    + [
        ("universe_domain", value)
        for value in [
            None,
            " ",
            "\t",
            "\u00a0",
            "\u2003",
            "example.com",
            "GOOGLEAPIS.COM",
            " googleapis.com",
            "googleapis.com.",
            True,
            123,
            [],
            {},
        ]
    ],
)
def test_rejects_unsupported_fields_before_loading_credentials(field, value):
    key = {"type": "service_account", field: value}
    provider = {"storage": "GCS", "service_account_json": json.dumps(key)}
    with (
        patch("source_file.client.service_account.Credentials.from_service_account_info") as load_key,
        patch("source_file.client.GCSClient") as client,
        patch("source_file.client.smart_open.open") as open_file,
    ):
        with pytest.raises(AirbyteTracedException) as raised:
            URLFile("gs://test-bucket/test.csv", provider)._open_gcs_url()
    assert raised.value.message == f"Invalid '{field}' in 'service_account_json'."
    assert raised.value.failure_type == FailureType.config_error
    load_key.assert_not_called()
    client.assert_not_called()
    open_file.assert_not_called()


@pytest.mark.parametrize("key", ["{private-data", "[]", "null", "{}", '{"type": "service_account"}'])
def test_rejects_invalid_keys_without_including_input(key):
    provider = {"storage": "GCS", "service_account_json": key}
    with patch("source_file.client.GCSClient") as client, pytest.raises(AirbyteTracedException) as raised:
        URLFile("gs://test-bucket/test.csv", provider)._open_gcs_url()
    assert raised.value.failure_type == FailureType.config_error
    assert "private-data" not in raised.value.message
    client.assert_not_called()


@pytest.mark.parametrize("operation", ["check", "discover", "read"])
def test_source_operations_reject_invalid_fields(operation):
    config = {
        "dataset_name": "test",
        "format": "csv",
        "url": "gs://test-bucket/test.csv",
        "provider": {
            "storage": "GCS",
            "service_account_json": json.dumps({"type": "service_account", "token_uri": "https://example.com/token"}),
        },
    }
    source = SourceFile()
    with patch("source_file.client.GCSClient") as client, pytest.raises(AirbyteTracedException) as raised:
        if operation == "read":
            list(
                source.read(
                    logging.getLogger(),
                    config,
                    ConfiguredAirbyteCatalog(
                        streams=[
                            ConfiguredAirbyteStream(
                                stream=AirbyteStream(
                                    name="test",
                                    json_schema={"type": "object", "properties": {}},
                                    supported_sync_modes=[SyncMode.full_refresh],
                                ),
                                sync_mode=SyncMode.full_refresh,
                                destination_sync_mode=DestinationSyncMode.overwrite,
                            )
                        ]
                    ),
                )
            )
        else:
            getattr(source, operation)(logging.getLogger(), config)
    assert raised.value.message == "Invalid 'token_uri' in 'service_account_json'."
    assert raised.value.failure_type == FailureType.config_error
    client.assert_not_called()


def test_missing_key_keeps_anonymous_gcs_access():
    with patch("source_file.client.GCSClient") as client, patch("source_file.client.smart_open.open"):
        URLFile("gs://test-bucket/test.csv", {"storage": "GCS"})._open_gcs_url()
    client.create_anonymous_client.assert_called_once_with()
