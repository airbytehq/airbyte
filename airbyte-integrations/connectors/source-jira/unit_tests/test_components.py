# Copyright (c) 2024 Airbyte, Inc., all rights reserved.

import json
import urllib.error
import urllib.parse
from io import BytesIO
from unittest.mock import MagicMock, patch

import pytest
import requests

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.declarative.types import StreamSlice
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


@pytest.mark.parametrize(
    "domain",
    [
        pytest.param("airbyteio.atlassian.net", id="atlassian_net"),
        pytest.param("acme.atlassian.net", id="atlassian_net_other_tenant"),
        pytest.param("airbyteio.jira.com", id="jira_com"),
        pytest.param("jira.acme.com", id="custom_jira_subdomain"),
        pytest.param("jira.acme.co.uk", id="multi_label_tld"),
        pytest.param("tickets.springfield.com", id="atlassian_premium_custom_domain"),
        pytest.param("support.example.io", id="custom_io_domain"),
    ],
)
def test_validate_jira_domain_accepts_valid_hosts(domain, components_module):
    components_module.ValidateJiraDomain().validate(domain)


@pytest.mark.parametrize(
    "domain, expected_message_fragment",
    [
        pytest.param("airbyteio", "must include the full host", id="bare_subdomain"),
        pytest.param("https://airbyteio.atlassian.net", "Do not include 'https://'", id="https_scheme"),
        pytest.param("http://airbyteio.atlassian.net", "Do not include 'https://'", id="http_scheme"),
        pytest.param("airbyteio.atlassian.net/", "hostname only", id="trailing_slash"),
        pytest.param("airbyteio.atlassian.net/rest/api/3", "hostname only", id="trailing_path"),
        pytest.param("airbyteio.atlassian.net?foo=bar", "hostname only", id="query_string"),
        pytest.param("", "cannot be empty", id="empty_string"),
        pytest.param("   ", "cannot be empty", id="whitespace_only"),
        pytest.param("airbyte io.atlassian.net", "whitespace", id="internal_whitespace"),
        pytest.param("airbyteio.", "valid hostname", id="trailing_dot_no_tld"),
        pytest.param(".atlassian.net", "valid hostname", id="leading_dot"),
        pytest.param("airbyte..io.com", "valid hostname", id="consecutive_dots"),
        pytest.param("airbyte-.com", "valid hostname", id="label_trailing_hyphen"),
        pytest.param("-airbyte.com", "valid hostname", id="label_leading_hyphen"),
        pytest.param("airbyte.123", "valid hostname", id="numeric_tld"),
    ],
)
def test_validate_jira_domain_rejects_invalid_hosts(domain, expected_message_fragment, components_module):
    with pytest.raises(ValueError, match=expected_message_fragment):
        components_module.ValidateJiraDomain().validate(domain)


@pytest.mark.parametrize(
    "json_response, expected_output",
    [
        ({"values": ["label 1", "label 2", "label 3"]}, [{"label": "label 1"}, {"label": "label 2"}, {"label": "label 3"}]),
        (["label 1", "label 2", "label 3"], []),
        ([], []),  # Testing an empty response
    ],
)
def test_labels_record_extractor(json_response, expected_output, components_module):
    extractor = components_module.LabelsRecordExtractor(["values"], {}, {})

    response_mock = MagicMock(spec=requests.Response)
    response_mock.json.return_value = json_response
    response_mock.content = json.dumps(json_response).encode("utf-8")
    response_mock.text = json.dumps(json_response)
    response_mock.status_code = 200

    extracted = extractor.extract_records(response_mock)
    assert extracted == expected_output


@pytest.mark.parametrize(
    "fields_data, other_data, expected_fields, expected_partition",
    [
        # Test case with one field value and one record from other parent stream
        (
            [{"partition_id": "field_value"}],  # fields parent stream output
            [{"partition_id": "other_value"}],  # other parent stream output
            [1, "key", "status", "created", "updated"],  # expected fields value in stream slices
            2,  # expected partition value in stream slices
        )
    ],
)
def test_sprint_issues_substream_partition_router(fields_data, other_data, expected_fields, expected_partition, components_module):
    fields_parent_stream = MagicMock()
    fields_parent_stream_config = MagicMock(stream=fields_parent_stream, partition_field=MagicMock())
    fields_parent_stream_config.partition_field.eval.return_value = "partition_id"
    fields_parent_stream_config.parent_key.eval.return_value = "id"
    other_parent_stream = MagicMock()
    other_parent_stream_config = MagicMock(stream=other_parent_stream, partition_field=MagicMock())
    other_parent_stream_config.partition_field.eval.return_value = "partition_id"
    other_parent_stream_config.parent_key.eval.return_value = "id"

    # Initialize the router inside the test
    router = components_module.SprintIssuesSubstreamPartitionRouter(
        parent_stream_configs=[fields_parent_stream_config, other_parent_stream_config], config={}, parameters={}
    )

    # Mocking fields_parent_stream to return specific stream slices
    fields_parent_stream.stream_slices.return_value = [StreamSlice(partition={"partition_id": val}, cursor_slice={}) for val in fields_data]
    fields_parent_stream.read_only_records.return_value = [{"id": 1, "partition_id": val} for val in fields_data]

    # Mocking other_parent_stream to return specific stream slices
    other_parent_stream.stream_slices.return_value = [StreamSlice(partition={"partition_id": val}, cursor_slice={}) for val in other_data]
    other_parent_stream.read_only_records.return_value = [{"id": 2, "partition_id": val} for val in other_data]

    # Collecting results from stream_slices
    slices = list(router.stream_slices())

    assert slices, "There should be at least one slice generated"
    # Asserting the correct parent stream fields are set in slices
    assert all(
        _slice.extra_fields["fields"] == expected_fields for _slice in slices
    ), f"Expected parent stream fields {expected_fields}, but got {slices}"
    assert all(
        _slice.partition["partition_id"] == expected_partition for _slice in slices
    ), f"Expected partition ID {expected_partition}, but got {slices}"


_SA_OAUTH_CLOUD_ID = "12345678-1234-1234-1234-123456789abc"


def _sa_oauth_config():
    return {
        "domain": "airbyteio.atlassian.net",
        "credentials": {
            "auth_type": "Service Account (OAuth 2.0)",
            "client_id": "sa-client-id",
            "client_secret": "sa-client-secret",
        },
    }


class _FakeAtlassian:
    """Fake `urllib.request.urlopen` serving Atlassian tenant_info and token endpoints."""

    def __init__(self, tokens=("token-1", "token-2"), expires_in=3600, token_error=None, transient_failures=()):
        self._tokens = list(tokens)
        self._expires_in = expires_in
        self._token_error = token_error
        # Each entry is an exception, or a (status_code, headers) tuple raised as HTTPError, before a token is served.
        self._transient_failures = list(transient_failures)
        self.token_requests = []

    def __call__(self, req, timeout=None):
        if req.full_url.endswith("/_edge/tenant_info"):
            return BytesIO(json.dumps({"cloudId": _SA_OAUTH_CLOUD_ID}).encode())
        if req.full_url == "https://auth.atlassian.com/oauth/token":
            self.token_requests.append(urllib.parse.parse_qs(req.data.decode()))
            if self._token_error:
                raise urllib.error.HTTPError(req.full_url, self._token_error, "error", {}, None)
            if self._transient_failures:
                failure = self._transient_failures.pop(0)
                if isinstance(failure, Exception):
                    raise failure
                status_code, headers = failure
                raise urllib.error.HTTPError(req.full_url, status_code, "error", headers, None)
            body = {"access_token": self._tokens.pop(0), "expires_in": self._expires_in, "token_type": "Bearer"}
            return BytesIO(json.dumps(body).encode())
        raise AssertionError(f"Unexpected request to {req.full_url}")


@pytest.fixture
def sa_oauth_authenticator_cls(components_module):
    cls = components_module.JiraServiceAccountOAuthAuthenticator
    cls._token_cache.clear()
    yield cls
    cls._token_cache.clear()


def test_service_account_oauth_uses_client_credentials_and_resolves_cloud_id(sa_oauth_authenticator_cls):
    fake = _FakeAtlassian()
    config = _sa_oauth_config()
    with patch("urllib.request.urlopen", side_effect=fake):
        authenticator = sa_oauth_authenticator_cls(config=config, parameters={})
        header = authenticator.get_auth_header()

    assert config["credentials"]["cloud_id"] == _SA_OAUTH_CLOUD_ID
    assert header == {"Authorization": "Bearer token-1"}
    assert fake.token_requests == [
        {"grant_type": ["client_credentials"], "client_id": ["sa-client-id"], "client_secret": ["sa-client-secret"]}
    ]


def test_service_account_oauth_reuses_token_across_instances_until_expiry(sa_oauth_authenticator_cls):
    fake = _FakeAtlassian()
    with patch("urllib.request.urlopen", side_effect=fake), patch("time.time", return_value=1_000_000.0):
        first = sa_oauth_authenticator_cls(config=_sa_oauth_config(), parameters={}).get_auth_header()
        second = sa_oauth_authenticator_cls(config=_sa_oauth_config(), parameters={}).get_auth_header()
    assert first == second == {"Authorization": "Bearer token-1"}
    assert len(fake.token_requests) == 1

    # Token is re-requested with the client credentials (no refresh token) once within the expiry margin.
    with patch("urllib.request.urlopen", side_effect=fake), patch("time.time", return_value=1_000_000.0 + 3600 - 59):
        renewed = sa_oauth_authenticator_cls(config=_sa_oauth_config(), parameters={}).get_auth_header()
    assert renewed == {"Authorization": "Bearer token-2"}
    assert len(fake.token_requests) == 2
    assert fake.token_requests[1]["grant_type"] == ["client_credentials"]


@pytest.mark.parametrize("status_code", [400, 401, 403])
def test_service_account_oauth_invalid_credentials_is_config_error(sa_oauth_authenticator_cls, status_code):
    fake = _FakeAtlassian(token_error=status_code)
    with patch("urllib.request.urlopen", side_effect=fake):
        authenticator = sa_oauth_authenticator_cls(config=_sa_oauth_config(), parameters={})
        with pytest.raises(AirbyteTracedException) as exc_info:
            authenticator.get_auth_header()
    assert exc_info.value.failure_type == FailureType.config_error
    assert len(fake.token_requests) == 1


def test_service_account_oauth_retries_transient_token_errors(sa_oauth_authenticator_cls):
    fake = _FakeAtlassian(
        transient_failures=[(503, {"Retry-After": "7"}), (429, {}), urllib.error.URLError("connection reset")],
    )
    with patch("urllib.request.urlopen", side_effect=fake), patch("time.sleep") as sleep:
        header = sa_oauth_authenticator_cls(config=_sa_oauth_config(), parameters={}).get_auth_header()

    assert header == {"Authorization": "Bearer token-1"}
    assert len(fake.token_requests) == 4
    # Retry-After is honored; otherwise exponential backoff (2**attempt).
    assert [c.args[0] for c in sleep.call_args_list] == [7.0, 4.0, 8.0]


def test_service_account_oauth_gives_up_after_max_attempts(sa_oauth_authenticator_cls):
    max_attempts = sa_oauth_authenticator_cls._TOKEN_MAX_ATTEMPTS
    fake = _FakeAtlassian(transient_failures=[(502, {})] * max_attempts)
    with patch("urllib.request.urlopen", side_effect=fake), patch("time.sleep") as sleep:
        authenticator = sa_oauth_authenticator_cls(config=_sa_oauth_config(), parameters={})
        with pytest.raises(AirbyteTracedException) as exc_info:
            authenticator.get_auth_header()

    assert exc_info.value.failure_type == FailureType.transient_error
    assert len(fake.token_requests) == max_attempts
    assert sleep.call_count == max_attempts - 1


def test_service_account_oauth_skips_setup_for_other_auth_types(sa_oauth_authenticator_cls):
    config = {"domain": "airbyteio.atlassian.net", "credentials": {"auth_type": "API Token"}}
    with patch("urllib.request.urlopen", side_effect=AssertionError("no network expected")):
        sa_oauth_authenticator_cls(config=config, parameters={})
    assert "cloud_id" not in config["credentials"]


def test_service_account_resolves_cloud_id_once_for_shared_config(components_module):
    # The manifest builds one authenticator per stream, all sharing the same config.
    fake = _FakeAtlassian()
    config = {"domain": "airbyteio.atlassian.net", "credentials": {"auth_type": "Service Account", "service_account_token": "t"}}
    with patch("urllib.request.urlopen", side_effect=fake) as urlopen:
        for _ in range(3):
            components_module.JiraServiceAccountAuthenticator(config=config, parameters={})

    assert config["credentials"]["cloud_id"] == _SA_OAUTH_CLOUD_ID
    assert urlopen.call_count == 1
