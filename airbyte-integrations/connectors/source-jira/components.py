# Copyright (c) 2024 Airbyte, Inc., all rights reserved.

import json
import re
import time
import urllib.parse
import urllib.request
from dataclasses import InitVar, dataclass
from datetime import datetime, timezone
from typing import Any, ClassVar, Dict, Iterable, List, Mapping, MutableMapping, Optional, Tuple

from requests_cache import Response

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.declarative.extractors import DpathExtractor
from airbyte_cdk.sources.declarative.extractors.record_extractor import RecordExtractor
from airbyte_cdk.sources.declarative.extractors.record_filter import RecordFilter
from airbyte_cdk.sources.declarative.migrations.state_migration import StateMigration
from airbyte_cdk.sources.declarative.partition_routers.substream_partition_router import SubstreamPartitionRouter
from airbyte_cdk.sources.declarative.requesters.paginators.strategies.pagination_strategy import PaginationStrategy
from airbyte_cdk.sources.declarative.requesters.requester import Requester
from airbyte_cdk.sources.declarative.transformations import RecordTransformation
from airbyte_cdk.sources.declarative.types import Config, FieldPointer, Record, StreamSlice, StreamState
from airbyte_cdk.sources.declarative.validators import ValidationStrategy
from airbyte_cdk.utils.datetime_helpers import ab_datetime_try_parse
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
        self._resolve_cloud_id()

    def _resolve_cloud_id(self) -> None:
        domain = self.config["domain"]
        url = f"https://{domain}/_edge/tenant_info"
        req = urllib.request.Request(url)
        with urllib.request.urlopen(req, timeout=30) as resp:
            tenant_info = json.load(resp)

        cloud_id = tenant_info.get("cloudId")
        if not cloud_id:
            raise ValueError(f"Could not resolve Cloud ID from {url}. Verify the domain is a valid Jira Cloud site.")
        self.config["credentials"]["cloud_id"] = cloud_id

    def get_auth_header(self) -> Mapping[str, str]:
        token = self.config["credentials"]["service_account_token"]
        return {"Authorization": f"Bearer {token}"}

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


@dataclass
class IssueChangelogsExtractor(RecordExtractor):
    """
    Flattens the `POST /changelog/bulkfetch` response into one record per changelog entry.

    The response groups the entries by issue:
        -> {"issueChangeLogs": [{"issueId": "10001", "changeHistories": [{"id": "1", "created": 1738084154129, ...}]}]}
        <- [{"id": "1", "created": "2025-01-28T17:09:14.129+0000", ..., "issueId": "10001"}]

    The bulk endpoint returns `created` as epoch milliseconds. `GET /issue/{id}/changelog`, which this
    stream read before, returns a date-time string, and the schema declares one. The extractor converts
    the number to a UTC date-time string. It does not change a value that is not an integer.

    `maxResults` counts the rows in `items`, not the entries. When a page is full inside an entry, the next page
    has the other `items` of that entry, with the same `id`. The extractor holds the entries of a page until it
    gets the next page of the same group of issues, and joins the `items`. A failed page fails the stream, so the
    held entries are not lost: the next sync reads the group again.
    """

    def __post_init__(self) -> None:
        # Partitions run in parallel and share this extractor, so the key has the page token and the issue IDs.
        self._held_pages: Dict[Tuple[Optional[str], str], Dict[str, MutableMapping[str, Any]]] = {}

    def extract_records(self, response: Response) -> Iterable[Mapping[str, Any]]:
        request_body = json.loads(response.request.body)
        issue_ids = json.dumps(request_body["issueIdsOrKeys"])
        page_token = request_body.get("nextPageToken")
        if page_token and (page_token, issue_ids) not in self._held_pages:
            raise AirbyteTracedException(
                message="The connector lost a part of the issue changelogs between two pages. The sync stops so that it does not skip changelogs.",
                internal_message=f"No held page for the nextPageToken of a request with {len(request_body['issueIdsOrKeys'])} issues.",
                failure_type=FailureType.system_error,
            )
        held = self._held_pages.pop((page_token, issue_ids), {})

        # One parse gives the entries and the token. A full page has several MB.
        body = response.json()
        page: Dict[str, MutableMapping[str, Any]] = {}
        for changelog in self._extract_page(body):
            changelog_id = changelog["id"]
            first_part = held.pop(changelog_id, None) or page.get(changelog_id)
            if first_part is not None:
                first_part["items"] = [*first_part["items"], *changelog["items"]]
                changelog = first_part
            # A joined entry moves to this page, because the page after it can have more of its `items`.
            page[changelog_id] = changelog

        if not page:
            # The page after an empty page can have the other `items` of a held entry.
            page, held = held, {}
        yield from held.values()

        next_page_token = body.get("nextPageToken")
        if next_page_token:
            self._held_pages[(next_page_token, issue_ids)] = page
        else:
            yield from page.values()

    def _extract_page(self, body: Mapping[str, Any]) -> Iterable[MutableMapping[str, Any]]:
        for issue in body.get("issueChangeLogs") or []:
            issue_id = issue.get("issueId")
            for changelog in issue.get("changeHistories") or []:
                created = changelog.get("created")
                if isinstance(created, int) and not isinstance(created, bool):
                    changelog["created"] = self._epoch_ms_to_datetime_string(created)
                yield {**changelog, "issueId": issue_id}

    @staticmethod
    def _epoch_ms_to_datetime_string(epoch_ms: int) -> str:
        seconds, milliseconds = divmod(epoch_ms, 1000)
        return f"{datetime.fromtimestamp(seconds, tz=timezone.utc):%Y-%m-%dT%H:%M:%S}.{milliseconds:03d}+0000"


class PerIssueToGlobalStateMigration(StateMigration):
    """
    Converts a state with one cursor per issue into a state with one global cursor.

    A stream that reads its parent through `GroupingPartitionRouter` keeps one global cursor. A state
    from a version that read one issue per request has `use_global_cursor: false` and a `states` list
    with one entry per issue. The CDK reads that flag from the state, so without this migration it
    keeps one `states` entry per group of issue IDs.

    The migration removes `states` and sets `use_global_cursor`. It keeps the global `state` and
    `parent_state`. `parent_state` holds the cursor of the `issues` stream, which selects the issues
    of the next sync, so the stream continues from the same point.
    """

    def should_migrate(self, stream_state: Mapping[str, Any]) -> bool:
        if not stream_state or stream_state.get("use_global_cursor") is True:
            return False
        return "states" in stream_state or "state" in stream_state

    def migrate(self, stream_state: Mapping[str, Any]) -> Mapping[str, Any]:
        if not self.should_migrate(stream_state):
            return stream_state
        return {**{key: value for key, value in stream_state.items() if key != "states"}, "use_global_cursor": True}


@dataclass
class WorklogProjectFilter(RecordFilter):
    """
    Keeps the worklogs of issues that are in the projects of the config.

    `GET /worklog/updated` and `POST /worklog/list` return the worklogs of the full site and have no project
    parameter. A worklog has an `issueId` but no project. For each page of worklogs, this filter sends one
    `POST /issue/bulkfetch` request with the issue IDs of the page and reads the project key of each issue.

    The filter sends no request when the config has no `projects`. The filter drops a worklog when the response
    does not contain its issue, because the project of that issue is not known. Jira leaves out an issue that
    does not exist or that the user cannot see.

    Jira puts an issue in `issueErrors` when a retriable error or a payload limit prevents the read of that issue.
    The filter then fails the sync. If it dropped the worklogs of that issue, the cursor would move past them and no later sync
    would read them.
    """

    # 1000 is the documented maximum of `issueIdsOrKeys` when the request names its fields.
    ISSUES_PER_REQUEST: ClassVar[int] = 1000

    requester: Optional[Requester] = None

    def filter_records(
        self,
        records: Iterable[Mapping[str, Any]],
        stream_state: StreamState,
        stream_slice: Optional[StreamSlice] = None,
        next_page_token: Optional[Mapping[str, Any]] = None,
    ) -> Iterable[Mapping[str, Any]]:
        projects = self.config.get("projects")
        if not projects:
            yield from records
            return

        worklogs = list(records)
        issue_ids = sorted({str(worklog["issueId"]) for worklog in worklogs if worklog.get("issueId")})
        allowed_issue_ids = self._issue_ids_in_projects(issue_ids, set(projects))
        for worklog in worklogs:
            if str(worklog.get("issueId")) in allowed_issue_ids:
                yield worklog

    def _issue_ids_in_projects(self, issue_ids: List[str], projects: set) -> set:
        if self.requester is None:
            raise ValueError("WorklogProjectFilter needs a `requester` to read the project of each issue.")
        allowed = set()
        for index in range(0, len(issue_ids), self.ISSUES_PER_REQUEST):
            response = self.requester.send_request(
                request_body_json={"issueIdsOrKeys": issue_ids[index : index + self.ISSUES_PER_REQUEST], "fields": ["project"]}
            )
            if response is None:
                raise ValueError("Jira returned no response for the projects of the worklog issues.")
            body = response.json()
            issue_errors = body.get("issueErrors") or []
            if issue_errors:
                first_error = issue_errors[0]
                raise AirbyteTracedException(
                    message=(
                        "Jira could not return the project of some issues. The sync stops so that it does not skip their worklogs. "
                        f"Run the sync again. If it fails again, clear the Projects field to sync the worklogs of all projects. Jira error: {first_error.get('errorMessage')}"
                    ),
                    internal_message=f"issue/bulkfetch returned {len(issue_errors)} issueErrors. First entry: {first_error}",
                    failure_type=FailureType.transient_error,
                )
            for issue in body.get("issues") or []:
                project = (issue.get("fields") or {}).get("project") or {}
                if project.get("key") in projects:
                    allowed.add(str(issue.get("id")))
        return allowed


@dataclass
class UpdatedWorklogsPaginationStrategy(PaginationStrategy):
    """
    Pages through `GET /worklog/updated`, where the `until` value of one page is the `since` value of the next page.

    `since` includes equal values. If a full page of worklogs has one `updatedTime`, `until` is equal to `since`
    and the next request is the same request again. The endpoint has no other parameter that can move past such a
    page. The strategy then fails the sync: another request would repeat without end, and a stop would skip each
    worklog after that time without an error.
    """

    @property
    def initial_token(self) -> Optional[Any]:
        return None

    def next_page_token(
        self,
        response: Response,
        last_page_size: int,
        last_record: Optional[Record],
        last_page_token_value: Optional[Any] = None,
    ) -> Optional[Any]:
        body = response.json()
        # The last page can have `until` equal to `since`, for example when no worklog changed.
        if body.get("lastPage"):
            return None

        since, until = body.get("since"), body.get("until")
        if since is None or until is None or until <= since:
            raise AirbyteTracedException(
                message=(
                    "Jira returned a page of updated worklogs that does not move forward in time, so the connector cannot read the "
                    "worklogs after it. This occurs when 1,000 or more worklogs have the same update time. The sync stops so "
                    "that it does not skip worklogs."
                ),
                internal_message=(
                    f"worklog/updated returned lastPage={body.get('lastPage')}, since={since}, until={until} and {last_page_size} values."
                ),
                failure_type=FailureType.system_error,
            )
        return until

    def get_page_size(self) -> Optional[int]:
        return None


class IssueWorklogsStateMigration(StateMigration):
    """
    Changes the state of the per-issue `issue_worklogs` stream to the state of the bulk stream.

    Before, the stream had one partition per issue and the `issues` stream was the parent. Now the parent is the
    list of updated worklog IDs, and its cursor is a UNIX time in milliseconds.

    The new parent cursor is the old global cursor minus `lookback_window`. The old global cursor is the newest
    `updated` value of the last sync that completed, and `lookback_window` is the duration of that sync in
    seconds. The result is at or before the start of that sync, so the stream skips no worklog.

    A state without a global cursor has no safe start point. The migration removes it and the stream reads from
    the start date again.
    """

    PARENT_STREAM_NAME: ClassVar[str] = "updated_worklog_ids"
    PARENT_CURSOR_FIELD: ClassVar[str] = "updatedTime"
    CURSOR_FIELD: ClassVar[str] = "updated"

    def should_migrate(self, stream_state: Mapping[str, Any]) -> bool:
        if not stream_state:
            return False
        return self.PARENT_STREAM_NAME not in (stream_state.get("parent_state") or {})

    def migrate(self, stream_state: Mapping[str, Any]) -> Mapping[str, Any]:
        if not self.should_migrate(stream_state):
            return stream_state

        global_state = stream_state.get("state")
        cursor_value = global_state.get(self.CURSOR_FIELD) if isinstance(global_state, Mapping) else None
        cursor_datetime = ab_datetime_try_parse(cursor_value) if isinstance(cursor_value, str) else None
        if cursor_datetime is None:
            return {}

        lookback_window = stream_state.get("lookback_window")
        lookback_seconds = lookback_window if isinstance(lookback_window, (int, float)) and not isinstance(lookback_window, bool) else 0
        parent_cursor = int(cursor_datetime.timestamp() * 1000) - int(lookback_seconds * 1000)

        migrated_state = {
            "use_global_cursor": True,
            "state": {self.CURSOR_FIELD: cursor_value},
            "parent_state": {self.PARENT_STREAM_NAME: {self.PARENT_CURSOR_FIELD: str(max(parent_cursor, 0))}},
        }
        if lookback_window is not None:
            migrated_state["lookback_window"] = lookback_window
        return migrated_state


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
