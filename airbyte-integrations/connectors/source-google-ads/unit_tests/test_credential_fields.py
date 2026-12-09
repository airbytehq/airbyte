# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import copy
import json
from pathlib import Path
from unittest.mock import MagicMock, patch

import pytest
from google.ads.googleads.client import GoogleAdsClient
from jsonschema import validate
from source_google_ads.components import CustomGAQuerySchemaLoader
from source_google_ads.google_ads import API_VERSION, GoogleAds


@pytest.fixture
def credentials():
    return {
        "developer_token": "test-developer-token",
        "client_id": "test-client-id",
        "client_secret": "test-client-secret",
        "refresh_token": "test-refresh-token",
    }


@pytest.mark.parametrize(
    "field,value",
    [
        ("endpoint", "example.com:443"),
        ("http_proxy", "https://example.com/proxy"),
        ("json_key_file_path", "/nonexistent/key.json"),
        ("impersonated_email", "test@example.com"),
        ("use_application_default_credentials", True),
        ("logging", {"version": 1}),
        ("path_to_private_key_file", "/nonexistent/key.json"),
        ("delegated_account", "test@example.com"),
        ("login_customer_id", "1234567890"),
        ("linked_customer_id", "1234567890"),
        ("use_cloud_org_for_api_access", "true"),
        ("gaada", "test-version"),
        ("configuration_file_path", "/nonexistent/config.yaml"),
        ("unknown_option", "test-value"),
    ],
)
def test_extra_credential_fields_do_not_reach_google_ads(credentials, field, value):
    config = {"credentials": {**credentials, field: value}}
    original = copy.deepcopy(config)
    schema = json.loads((Path(__file__).parents[1] / "source_google_ads/spec.json").read_text())["connectionSpecification"]
    validate(config, schema)

    filtered = CustomGAQuerySchemaLoader.get_credentials(config)

    assert filtered == {**credentials, "use_proto_plus": True}
    assert config == original
    with (
        patch("google.ads.googleads.oauth2.get_credentials", return_value=MagicMock()) as load_credentials,
        patch.object(GoogleAdsClient, "get_service", return_value=MagicMock()),
    ):
        client = GoogleAds(filtered).clients["default"]
    load_credentials.assert_called_once_with(filtered)
    assert client.endpoint is None
    assert client.http_proxy is None
    assert client.login_customer_id is None
    assert client.linked_customer_id is None


@pytest.mark.parametrize("access_token", [None, "test-access-token"])
def test_normal_credentials_keep_spec_fields_and_enable_proto_plus(credentials, access_token):
    if access_token is not None:
        credentials["access_token"] = access_token
    original = dict(credentials)
    config = {"credentials": {**credentials, "use_proto_plus": False}}

    assert CustomGAQuerySchemaLoader.get_credentials(config) == {**original, "use_proto_plus": True}
    assert config["credentials"]["use_proto_plus"] is False
    assert credentials == original


def test_credential_allowlist_matches_spec():
    schema = json.loads((Path(__file__).parents[1] / "source_google_ads/spec.json").read_text())["connectionSpecification"]
    fields = schema["properties"]["credentials"]["properties"]
    config = {"credentials": {field: f"test-{field}" for field in fields}}

    assert set(CustomGAQuerySchemaLoader.get_credentials(config)) == set(fields) | {"use_proto_plus"}


def test_combined_client_options_are_removed_before_load_from_dict(credentials, monkeypatch):
    config = {
        "credentials": {
            **credentials,
            "logging": {"version": 1},
            "endpoint": "example.com:443",
            "http_proxy": "https://example.com/proxy",
            "json_key_file_path": "/nonexistent/key.json",
            "use_application_default_credentials": True,
        }
    }
    original = copy.deepcopy(config)
    monkeypatch.setattr(CustomGAQuerySchemaLoader, "_google_ads_client", None)
    with patch("source_google_ads.google_ads.GoogleAdsClient.load_from_dict") as load_client:
        CustomGAQuerySchemaLoader.google_ads_client(config)

    load_client.assert_called_once_with({**credentials, "use_proto_plus": True}, version=API_VERSION)
    assert config == original
