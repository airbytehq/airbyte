# Copyright (c) 2024 Airbyte, Inc., all rights reserved.

import email.utils
import json
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import InitVar, dataclass
from typing import Any, ClassVar, Dict, Iterable, List, Mapping, Optional, Tuple

from requests_cache import Response

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.declarative.extractors import DpathExtractor
from airbyte_cdk.sources.declarative.partition_routers.substream_partition_router import SubstreamPartitionRouter
from airbyte_cdk.sources.declarative.transformations import RecordTransformation
from airbyte_cdk.sources.declarative.types import Config, FieldPointer, StreamSlice, StreamState
from airbyte_cdk.sources.declarative.validators import ValidationStrategy
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


# One or more RFC 1123 hostname labels separated by single dots, followed by
# a 2+ letter TLD. Each label starts and ends with an alphanumeric character;
# hyphens are only allowed between alphanumerics. Catches `airbyteio.`
# (trailing dot), `.atlassian.net` (leading dot), `airbyte..io.com`
# (consecutive dots), and `airbyte-.com` (label ending in `-`) while still
# accepting Atlassian custom domains like `tickets.springfield.com`.
_DOMAIN_HOST_PATTERN = re.compile(r"^([A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\.)+[A-Za-z]{2,}$")
_ACCESSIBLE_RESOURCES_URL = "https://api.atlassian.com/oauth/token/accessible-resources"
_ATLASSIAN_TOKEN_ENDPOINT = "https://auth.atlassian.com/oauth/token"


@dataclass
class JiraOAuthAuthenticator:
    """OAuth2 authenticator that auto-resolves the Jira Cloud ID from the
    Atlassian accessible-resources API so users don't need to supply it.
    """

    # Class-level cache — shared across all instances in the same process
    _shared_access_token: ClassVar[Optional[str]] = None
    _shared_token_expiry: ClassVar[float] = 0.0
    _shared_refresh_token: ClassVar[Optional[str]] = None

    config: Mapping[str, Any]
    parameters: InitVar[Mapping[str, Any]]

    def __post_init__(self, parameters: Mapping[str, Any]) -> None:
        creds = self.config.get("credentials", {})
        if creds.get("auth_type") != "OAuth2.0":
            return
        if JiraOAuthAuthenticator._shared_refresh_token is None:
            JiraOAuthAuthenticator._shared_refresh_token = creds.get("refresh_token")
        if not creds.get("cloud_id"):
            self._fetch_token_and_resolve_cloud_id()

    def _token_request(self) -> dict:
        creds = self.config.get("credentials", {})
        data = urllib.parse.urlencode(
            {
                "grant_type": "refresh_token",
                "client_id": creds["client_id"],
                "client_secret": creds["client_secret"],
                "refresh_token": JiraOAuthAuthenticator._shared_refresh_token or creds["refresh_token"],
            }
        ).encode()
        req = urllib.request.Request(
            _ATLASSIAN_TOKEN_ENDPOINT,
            data=data,
            headers={"Content-Type": "application/x-www-form-urlencoded"},
        )
        with urllib.request.urlopen(req, timeout=30) as resp:
            token_data = json.load(resp)

        JiraOAuthAuthenticator._shared_access_token = token_data["access_token"]
        JiraOAuthAuthenticator._shared_token_expiry = time.time() + token_data.get("expires_in", 3600) - 60
        if "refresh_token" in token_data:
            JiraOAuthAuthenticator._shared_refresh_token = token_data["refresh_token"]
            self.config["credentials"]["refresh_token"] = token_data["refresh_token"]

        return token_data

    def _fetch_token_and_resolve_cloud_id(self) -> None:
        self._token_request()

        domain = self.config["domain"]
        req = urllib.request.Request(
            _ACCESSIBLE_RESOURCES_URL,
            headers={"Authorization": f"Bearer {JiraOAuthAuthenticator._shared_access_token}"},
        )
        with urllib.request.urlopen(req, timeout=30) as resp:
            resources = json.load(resp)

        for resource in resources:
            if domain in resource.get("url", ""):
                self.config["credentials"]["cloud_id"] = resource["id"]
                return

        available = [r.get("url") for r in resources]
        raise ValueError(f"No Jira Cloud instance found for domain '{domain}'. Available: {available}")

    def get_auth_header(self) -> Mapping[str, str]:
        if not JiraOAuthAuthenticator._shared_access_token or time.time() >= JiraOAuthAuthenticator._shared_token_expiry:
            self._token_request()
        return {"Authorization": f"Bearer {JiraOAuthAuthenticator._shared_access_token}"}

    def get_request_params(self, **kwargs) -> Mapping[str, Any]:
        return {}

    def get_request_body_data(self, **kwargs) -> Mapping[str, Any]:
        return {}

    def get_request_body_json(self, **kwargs) -> Mapping[str, Any]:
        return {}


@dataclass
class JiraServiceAccountAuthenticator:
    """Authenticator for Atlassian Service Account API tokens.

    Resolves the Jira Cloud ID from the user-provided `domain` via the
    unauthenticated `/_edge/tenant_info` endpoint so the connector can
    route requests through the Atlassian Platform API Gateway.
    """

    config: Mapping[str, Any]
    parameters: InitVar[Mapping[str, Any]]

    def __post_init__(self, parameters: Mapping[str, Any]) -> None:
        creds = self.config.get("credentials", {})
        if creds.get("auth_type") != "Service Account":
            return
        if not creds.get("cloud_id"):
            self.config["credentials"]["cloud_id"] = _resolve_cloud_id_from_domain(self.config["domain"])

    def get_auth_header(self) -> Mapping[str, str]:
        token = self.config["credentials"]["service_account_token"]
        return {"Authorization": f"Bearer {token}"}

    def get_request_params(self, **kwargs) -> Mapping[str, Any]:
        return {}

    def get_request_body_data(self, **kwargs) -> Mapping[str, Any]:
        return {}

    def get_request_body_json(self, **kwargs) -> Mapping[str, Any]:
        return {}


def _resolve_cloud_id_from_domain(domain: str) -> str:
    """Resolve the Jira Cloud ID via the unauthenticated `/_edge/tenant_info` endpoint."""
    url = f"https://{domain}/_edge/tenant_info"
    req = urllib.request.Request(url)
    with urllib.request.urlopen(req, timeout=30) as resp:
        tenant_info = json.load(resp)

    cloud_id = tenant_info.get("cloudId")
    if not cloud_id:
        raise ValueError(f"Could not resolve Cloud ID from {url}. Verify the domain is a valid Jira Cloud site.")
    return cloud_id


@dataclass
class JiraServiceAccountOAuthAuthenticator:
    """Authenticator for Atlassian Service Account OAuth 2.0 credentials.

    Uses the OAuth 2.0 client credentials grant (2LO): an access token is
    requested from Atlassian with the client ID and secret, and requested again
    shortly before it expires. There is no refresh token. Requests are routed
    through the Atlassian Platform API Gateway using the Cloud ID resolved from
    the `domain`.
    """

    AUTH_TYPE: ClassVar[str] = "Service Account (OAuth 2.0)"
    _EXPIRY_MARGIN_SECONDS: ClassVar[int] = 60
    _TOKEN_MAX_ATTEMPTS: ClassVar[int] = 5
    _TOKEN_RETRYABLE_STATUS_CODES: ClassVar[Tuple[int, ...]] = (429, 500, 502, 503, 504)
    _TOKEN_MAX_RETRY_DELAY_SECONDS: ClassVar[float] = 60.0

    # Shared across instances because the manifest builds one authenticator per requester/stream.
    _token_cache: ClassVar[Dict[str, Tuple[str, float]]] = {}
    _token_lock: ClassVar[threading.Lock] = threading.Lock()

    config: Mapping[str, Any]
    parameters: InitVar[Mapping[str, Any]]

    def __post_init__(self, parameters: Mapping[str, Any]) -> None:
        creds = self.config.get("credentials", {})
        if creds.get("auth_type") != self.AUTH_TYPE:
            return
        if not creds.get("cloud_id"):
            self.config["credentials"]["cloud_id"] = _resolve_cloud_id_from_domain(self.config["domain"])

    @classmethod
    def _token_retry_delay(cls, attempt: int, retry_after: Optional[str]) -> float:
        """Seconds to wait before the next token request: `Retry-After` if present, else exponential backoff."""
        if retry_after:
            try:
                delay = float(retry_after)
            except ValueError:
                try:
                    delay = email.utils.parsedate_to_datetime(retry_after).timestamp() - time.time()
                except (TypeError, ValueError):
                    delay = None
            if delay is not None:
                return min(max(delay, 0.0), cls._TOKEN_MAX_RETRY_DELAY_SECONDS)
        return min(float(2**attempt), cls._TOKEN_MAX_RETRY_DELAY_SECONDS)

    def _request_access_token(self) -> Tuple[str, float]:
        creds = self.config["credentials"]
        data = urllib.parse.urlencode(
            {
                "grant_type": "client_credentials",
                "client_id": creds["client_id"],
                "client_secret": creds["client_secret"],
            }
        ).encode()

        req = urllib.request.Request(
            _ATLASSIAN_TOKEN_ENDPOINT,
            data=data,
            headers={"Content-Type": "application/x-www-form-urlencoded"},
        )

        for attempt in range(1, self._TOKEN_MAX_ATTEMPTS + 1):
            try:
                with urllib.request.urlopen(req, timeout=30) as resp:
                    token_data = json.load(resp)
                break
            except urllib.error.HTTPError as error:
                if error.code in (400, 401, 403):
                    raise AirbyteTracedException(
                        message="Failed to obtain an access token for the Atlassian Service Account. Verify the client ID and client secret.",
                        internal_message=f"Atlassian token endpoint returned HTTP {error.code}.",
                        failure_type=FailureType.config_error,
                    ) from error
                if error.code not in self._TOKEN_RETRYABLE_STATUS_CODES or attempt == self._TOKEN_MAX_ATTEMPTS:
                    raise AirbyteTracedException(
                        message="Failed to obtain an access token for the Atlassian Service Account.",
                        internal_message=f"Atlassian token endpoint returned HTTP {error.code} after {attempt} attempt(s).",
                        failure_type=FailureType.transient_error,
                    ) from error
                time.sleep(self._token_retry_delay(attempt, error.headers.get("Retry-After") if error.headers else None))
            except (urllib.error.URLError, TimeoutError) as error:
                if attempt == self._TOKEN_MAX_ATTEMPTS:
                    raise AirbyteTracedException(
                        message="Failed to reach the Atlassian token endpoint.",
                        internal_message=f"Atlassian token endpoint unreachable after {attempt} attempt(s): {error}",
                        failure_type=FailureType.transient_error,
                    ) from error
                time.sleep(self._token_retry_delay(attempt, None))

        expires_at = time.time() + token_data.get("expires_in", 3600) - self._EXPIRY_MARGIN_SECONDS
        return token_data["access_token"], expires_at

    def _get_access_token(self) -> str:
        client_id = self.config["credentials"]["client_id"]
        with self._token_lock:
            cached = self._token_cache.get(client_id)
            if cached and time.time() < cached[1]:
                return cached[0]
            token, expires_at = self._request_access_token()
            self._token_cache[client_id] = (token, expires_at)
            return token

    def get_auth_header(self) -> Mapping[str, str]:
        return {"Authorization": f"Bearer {self._get_access_token()}"}

    def get_request_params(self, **kwargs) -> Mapping[str, Any]:
        return {}

    def get_request_body_data(self, **kwargs) -> Mapping[str, Any]:
        return {}

    def get_request_body_json(self, **kwargs) -> Mapping[str, Any]:
        return {}


@dataclass
class ValidateJiraDomain(ValidationStrategy):
    """Validate the `domain` config field for `source-jira`.

    The Jira connector builds its base URL by formatting `https://{domain}/rest/api/3/`,
    so `domain` must be a bare hostname like `acme.atlassian.net` (no scheme, path,
    query, fragment, or whitespace). When the value is invalid, the connector
    otherwise spends approximately 10 minutes retrying DNS-resolution failures before
    surfacing a vague backoff error; raising a `ValueError` here surfaces a clear
    `config_error` immediately via the CDK's normalization pipeline.

    Each failure mode raises a specific, actionable message rather than relying on a
    single regex, so that customers using Atlassian Premium / JSM Standard custom
    domains (e.g. `tickets.springfield.com`) are not rejected — the
    over-restrictive `^[a-zA-Z0-9._-]*\\.atlassian\\.net$` pattern was removed in
    PR #24636 for this reason.
    """

    def validate(self, value: Any) -> None:
        if not isinstance(value, str) or not value.strip():
            raise ValueError("Domain cannot be empty.")
        if any(ch.isspace() for ch in value):
            raise ValueError("Domain must not contain whitespace.")
        lowered = value.lower()
        if lowered.startswith("http://") or lowered.startswith("https://"):  # ignore-https-check
            raise ValueError("Do not include 'https://'. Enter just the host, e.g. acme.atlassian.net.")
        if any(ch in value for ch in ("/", "?", "#")):
            raise ValueError("Domain must be a hostname only — remove any '/', '?', or '#'.")
        if "." not in value:
            raise ValueError("Domain must include the full host. Examples: acme.atlassian.net, jira.your-domain.com.")
        if not _DOMAIN_HOST_PATTERN.match(value):
            raise ValueError("Domain must be a valid hostname. Examples: acme.atlassian.net, jira.your-domain.com.")


@dataclass
class LabelsRecordExtractor(DpathExtractor):
    """
    A custom record extractor is needed to handle cases when records are represented as list of strings insted of dictionaries.
    Example:
        -> ["label 1", "label 2", ..., "label n"]
        <- [{"label": "label 1"}, {"label": "label 2"}, ..., {"label": "label n"}]
    """

    def extract_records(self, response: Response) -> List[Mapping[str, Any]]:
        records = super().extract_records(response)
        return [{"label": record} for record in records]


class SprintIssuesSubstreamPartitionRouter(SubstreamPartitionRouter):
    """
    We often require certain data to be fully retrieved from the parent stream before we begin requesting data from the child stream.
    In this custom component, we execute stream slices twice: first, we retrieve all the parent_stream_fields,
    and then we call stream slices again, this time with the previously fetched fields.
    """

    def __post_init__(self, parameters: Mapping[str, Any]) -> None:
        super().__post_init__(parameters)
        fields_parent_stream_config, *parent_stream_configs = self.parent_stream_configs
        self.fields_parent_stream_config = fields_parent_stream_config
        self.parent_stream_configs = parent_stream_configs

    def stream_slices(self) -> Iterable[StreamSlice]:
        self.parent_stream_configs, parent_stream_configs = [self.fields_parent_stream_config], self.parent_stream_configs
        fields = [s.partition[self.fields_parent_stream_config.partition_field.eval(self.config)] for s in super().stream_slices()]
        fields += ["key", "status", "created", "updated"]
        self.parent_stream_configs = parent_stream_configs
        for stream_slice in super().stream_slices():
            stream_slice = StreamSlice(
                partition=stream_slice.partition, cursor_slice=stream_slice.cursor_slice, extra_fields={"fields": fields}
            )
            yield stream_slice


class SubstreamOrSinglePartitionRouter(SubstreamPartitionRouter):
    """
    Depending on the configuration option, we may or may not need to iterate over the parent stream.
    By default, if no projects are set, the child stream should produce records as a normal stream without the parent stream.

    If we do not specify a project in a child stream, it means we are requesting information for all of them,
    so there is no need to slice by all the projects and request data as many times as we have projects one by one.
    That's why an empty slice is returned.

    If projects are defined in the configuration,
    we need to iterate over the given projects and provide a child stream with a slice per project so that it can make a query per project.

    Therefore, if the option is not set, it does not necessarily mean there is no data.
    """

    def stream_slices(self) -> Iterable[StreamSlice]:
        if self.config.get("projects"):
            yield from super().stream_slices()
        else:
            yield from [StreamSlice(partition={}, cursor_slice={})]


@dataclass
class RemoveEmptyFields(RecordTransformation):
    """
    Removes key-value pairs with None values from specified nested dictionaries in a record.

    This transformation is used in the issues stream to clean up record data
    by eliminating empty fields that don't provide any useful information.
    It iterates through the specified field pointers and,
    for each dictionary found at those locations, filters out
    any entries where the value is None.

    Args:
        field_pointers: List of paths to dictionaries in the record that should be cleaned.
        parameters: Additional parameters for the transformation (unused).

    Returns:
        The record with None values removed from the specified dictionaries.
    """

    field_pointers: FieldPointer
    parameters: InitVar[Mapping[str, Any]]

    def transform(
        self,
        record: Mapping[str, Any],
        config: Optional[Config] = None,
        stream_state: Optional[StreamState] = None,
        stream_slice: Optional[StreamSlice] = None,
    ) -> Mapping[str, Any]:
        for pointer in self.field_pointers:
            if pointer in record:
                record[pointer] = {k: v for k, v in record[pointer].items() if v is not None}
        return record
