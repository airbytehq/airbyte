#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#
"""Unit tests for source-linear incremental sync support.

These tests verify that the 12 eligible streams declare incremental sync and
inject the correct GraphQL variables (`filter.updatedAt.gte`, `orderBy`, `after`)
when combined with pagination and the `DatetimeBasedCursor`. See oncall issue
https://github.com/airbytehq/oncall/issues/11998 for context.
"""

from __future__ import annotations

import json
import re
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Mapping
from unittest.mock import MagicMock

import pytest
import requests_mock
import yaml
from requests import Response
from test_incremental_boundary import _issue

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.declarative.incremental.concurrent_partition_cursor import ConcurrentPerPartitionCursor
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.sources.streams.call_rate import APIBudget
from airbyte_cdk.sources.streams.http.error_handlers import ResponseAction
from airbyte_cdk.sources.types import StreamSlice
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.state_builder import StateBuilder


MANIFEST_PATH = str(Path(__file__).resolve().parents[1] / "manifest.yaml")
CONFIG: Mapping[str, Any] = {
    "api_key": "test-api-key",
    "start_date": "2024-01-01T00:00:00.000Z",
}

DATE_ONLY_PROPERTIES_BY_STREAM = {
    "initiatives": {"targetDate"},
    "issue_history": {"fromDueDate", "toDueDate"},
}
DATETIME_FORMAT_STREAMS = {"initiatives", "initiative_to_projects", "issue_history", "project_updates"}

# Stream name -> top-level GraphQL field name that must receive `filter` and `orderBy`.
INCREMENTAL_STREAM_GRAPHQL_FIELDS: Mapping[str, str] = {
    "issues": "issues",
    "customers": "customers",
    "users": "users",
    "comments": "comments",
    "cycles": "cycles",
    "customer_needs": "customerNeeds",
    "projects": "projects",
    "project_milestones": "projectMilestones",
    "issue_labels": "issueLabels",
    "workflow_states": "workflowStates",
    "teams": "teams",
    "attachments": "attachments",
    "initiatives": "initiatives",
    "project_updates": "projectUpdates",
}
INCREMENTAL_STREAMS = list(INCREMENTAL_STREAM_GRAPHQL_FIELDS)

FULL_REFRESH_ONLY_STREAMS = [
    "project_statuses",
    "issue_relations",
    "customer_statuses",
    "customer_tiers",
    "initiative_to_projects",
]

STREAM_GRAPHQL_FIELDS: Mapping[str, str] = {
    **INCREMENTAL_STREAM_GRAPHQL_FIELDS,
    "project_statuses": "projectStatuses",
    "issue_relations": "issueRelations",
    "customer_statuses": "customerStatuses",
    "customer_tiers": "customerTiers",
    "initiative_to_projects": "initiativeToProjects",
    "issue_history": "history",
}


@pytest.fixture(scope="module")
def source() -> YamlDeclarativeSource:
    return YamlDeclarativeSource(path_to_yaml=MANIFEST_PATH, config=CONFIG)


@pytest.fixture(scope="module")
def streams_by_name(source: YamlDeclarativeSource) -> Mapping[str, Any]:
    return {s.name: s for s in source.streams(config=CONFIG)}


@pytest.fixture(scope="module")
def manifest() -> Mapping[str, Any]:
    return yaml.safe_load(Path(MANIFEST_PATH).read_text())


@pytest.mark.parametrize("stream_name", INCREMENTAL_STREAMS)
def test_stream_declares_incremental_cursor(stream_name: str, streams_by_name: Mapping[str, Any]) -> None:
    stream = streams_by_name[stream_name]
    assert stream.cursor_field == "updatedAt", f"stream {stream_name} should be incremental with cursor_field=updatedAt"


@pytest.mark.parametrize("stream_name", FULL_REFRESH_ONLY_STREAMS)
def test_full_refresh_only_stream_has_no_cursor(stream_name: str, streams_by_name: Mapping[str, Any]) -> None:
    stream = streams_by_name[stream_name]
    assert not stream.cursor_field, f"stream {stream_name} should not declare a cursor_field but got {stream.cursor_field!r}"


@pytest.mark.parametrize("stream_name, graphql_field", STREAM_GRAPHQL_FIELDS.items())
def test_every_stream_query_includes_archived_records(
    stream_name: str,
    graphql_field: str,
    streams_by_name: Mapping[str, Any],
) -> None:
    body = _build_full_request_body(streams_by_name[stream_name], next_page_token=None)
    call_site = _top_level_call_site(body["query"], graphql_field)
    assert "includeArchived: true" in call_site


@pytest.mark.parametrize("stream_name", STREAM_GRAPHQL_FIELDS)
def test_every_stream_schema_declares_archived_at(stream_name: str, manifest: Mapping[str, Any]) -> None:
    archived_at = manifest["schemas"][stream_name]["properties"]["archivedAt"]
    assert set(archived_at["type"]) == {"null", "string"}
    assert archived_at["format"] == "date-time"


@pytest.mark.parametrize("stream_name", STREAM_GRAPHQL_FIELDS)
def test_stream_schema_date_formats(stream_name: str, manifest: Mapping[str, Any]) -> None:
    properties = manifest["schemas"][stream_name]["properties"]
    date_only = DATE_ONLY_PROPERTIES_BY_STREAM.get(stream_name, set())

    for property_name in date_only:
        assert properties[property_name]["format"] == "date"

    if stream_name in DATETIME_FORMAT_STREAMS:
        for property_name, property_schema in properties.items():
            if property_name.endswith("At") and property_name not in date_only:
                assert property_schema["format"] == "date-time"


def test_issue_history_is_incremental_through_its_parent(streams_by_name: Mapping[str, Any]) -> None:
    child_stream = streams_by_name["issue_history"]
    assert child_stream.cursor_field == "issueUpdatedAt"
    assert set(child_stream.as_airbyte_stream().supported_sync_modes) == {
        SyncMode.full_refresh,
        SyncMode.incremental,
    }

    issues = streams_by_name["issues"]
    issues_body = _build_full_request_body(issues, next_page_token=None)
    assert issues_body["variables"]["filter"]["updatedAt"]["gte"].startswith("2024-01-01T00:00:00")


@pytest.mark.parametrize("stream_name", ["issues", "projects"])
def test_issues_and_projects_schemas_declare_trashed(stream_name: str, manifest: Mapping[str, Any]) -> None:
    trashed = manifest["schemas"][stream_name]["properties"]["trashed"]
    assert set(trashed["type"]) == {"boolean", "null"}


def _request(body: Mapping[str, Any]) -> HttpRequest:
    return HttpRequest("https://api.linear.app/graphql", body=body)


def _connection_response(
    field: str,
    records: list[Mapping[str, Any]],
    *,
    has_next_page: bool = False,
    end_cursor: str | None = None,
) -> HttpResponse:
    return HttpResponse(
        body=json.dumps(
            {
                "data": {
                    field: {
                        "nodes": records,
                        "pageInfo": {"hasNextPage": has_next_page, "endCursor": end_cursor},
                    }
                }
            }
        )
    )


ISSUE_HISTORY_FIRST_WINDOW_START = "2019-01-01T00:00:00.000000Z"


def _linear_datetime(value: datetime) -> str:
    return value.strftime("%Y-%m-%dT%H:%M:%S.") + f"{value.microsecond // 1000:03d}Z"


def _parse_datetime(value: str) -> datetime:
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def _matches_date_comparator(value: str | None, comparator: Mapping[str, Any]) -> bool:
    if "null" in comparator:
        return (value is None) == comparator["null"]
    if value is None:
        return False
    parsed = _parse_datetime(value)
    checks = {
        "gte": lambda bound: parsed >= bound,
        "lte": lambda bound: parsed <= bound,
        "gt": lambda bound: parsed > bound,
        "lt": lambda bound: parsed < bound,
    }
    return all(checks[operator](_parse_datetime(bound)) for operator, bound in comparator.items())


def _matches_issue_filter(issue: Mapping[str, Any], issue_filter: Mapping[str, Any]) -> bool:
    for key, condition in issue_filter.items():
        if key == "and":
            if not all(_matches_issue_filter(issue, nested) for nested in condition):
                return False
        elif key == "or":
            if not any(_matches_issue_filter(issue, nested) for nested in condition):
                return False
        elif not _matches_date_comparator(issue[key], condition):
            return False
    return True


class _FakeLinearIssueHistory:
    """Answers the `issue_history` parent query by evaluating its `IssueFilter`, and its child query per issue."""

    def __init__(
        self,
        issues: list[Mapping[str, Any]],
        history_pages: Mapping[str, list[list[Mapping[str, Any]]]] | None = None,
        missing_issue_ids: frozenset[str] = frozenset(),
        failing_issue_ids: frozenset[str] = frozenset(),
    ) -> None:
        self.issues = issues
        self.history_pages = history_pages or {}
        self.missing_issue_ids = missing_issue_ids
        self.failing_issue_ids = failing_issue_ids
        self.parent_bodies: list[Mapping[str, Any]] = []
        self.child_bodies: list[Mapping[str, Any]] = []

    def __call__(self, request: Any, context: Any) -> Mapping[str, Any]:
        body = request.json()
        variables = body["variables"]
        if "issueId" in variables:
            self.child_bodies.append(body)
            issue_id = variables["issueId"]
            if issue_id in self.missing_issue_ids:
                return {"data": {"issue": None}}
            if issue_id in self.failing_issue_ids:
                context.status_code = 401
                return {"errors": [{"message": "Authentication required", "extensions": {"code": "AUTHENTICATION_ERROR"}}]}
            pages = self.history_pages.get(issue_id, [[{"id": f"{issue_id}-history"}]])
            page_index = int(variables.get("after") or 0)
            has_next_page = page_index + 1 < len(pages)
            return {
                "data": {
                    "issue": {
                        "history": {
                            "nodes": pages[page_index],
                            "pageInfo": {
                                "hasNextPage": has_next_page,
                                "endCursor": str(page_index + 1) if has_next_page else None,
                            },
                        }
                    }
                }
            }
        self.parent_bodies.append(body)
        nodes = [issue for issue in self.issues if _matches_issue_filter(issue, variables["filter"])]
        return {"data": {"issues": {"nodes": nodes, "pageInfo": {"hasNextPage": False, "endCursor": None}}}}

    def child_issue_ids(self) -> list[str]:
        return [body["variables"]["issueId"] for body in self.child_bodies if "after" not in body["variables"]]


def _read_issue_history(
    fake_linear: _FakeLinearIssueHistory,
    sync_mode: SyncMode,
    stream_state: Mapping[str, Any] | None = None,
    expecting_exception: bool = False,
) -> Any:
    state = StateBuilder().with_stream_state("issue_history", stream_state).build() if stream_state else None
    with requests_mock.Mocker() as mocker:
        mocker.post("https://api.linear.app/graphql", json=fake_linear)
        source = YamlDeclarativeSource(path_to_yaml=MANIFEST_PATH, config=CONFIG, state=state)
        return read(
            source,
            config=CONFIG,
            catalog=CatalogBuilder().with_stream("issue_history", sync_mode).build(),
            state=state,
            expecting_exception=expecting_exception,
        )


@pytest.fixture
def unpaced_requests(monkeypatch: pytest.MonkeyPatch) -> None:
    """A full `issue_history` read sends one parent request per month since 2019, more than the API budget allows in a test."""
    monkeypatch.setattr(APIBudget, "acquire_call", lambda self, *args, **kwargs: None)


@pytest.fixture
def unthrottled_state_messages(monkeypatch: pytest.MonkeyPatch) -> None:
    """The cursor emits state at most every 10 minutes; emitting it at every opportunity makes checkpoints deterministic."""
    monkeypatch.setattr(ConcurrentPerPartitionCursor, "_throttle_state_message", lambda self: time.time())


def _final_stream_state(output: Any) -> Mapping[str, Any]:
    return output.state_messages[-1].state.stream.stream_state.__dict__


@pytest.mark.usefixtures("unpaced_requests")
def test_issue_history_full_refresh_reads_every_issue_once_across_monthly_windows() -> None:
    fake_linear = _FakeLinearIssueHistory(
        issues=[
            {"id": "updated-only", "updatedAt": "2024-03-10T00:00:00.000Z", "archivedAt": None},
            {"id": "archived-months-after-update", "updatedAt": "2023-02-01T00:00:00.000Z", "archivedAt": "2024-06-15T00:00:00.000Z"},
            {"id": "archived-same-month", "updatedAt": "2024-05-02T00:00:00.000Z", "archivedAt": "2024-05-20T00:00:00.000Z"},
            {"id": "updated-after-archive", "updatedAt": "2025-01-20T00:00:00.000Z", "archivedAt": "2024-11-01T00:00:00.000Z"},
            {"id": "older-than-start-date", "updatedAt": "2019-07-04T00:00:00.000Z", "archivedAt": None},
            {
                "id": "updated-during-sync",
                "updatedAt": _linear_datetime(datetime.now(timezone.utc) + timedelta(hours=1)),
                "archivedAt": None,
            },
        ],
        history_pages={"updated-only": [[{"id": "history-1"}], [{"id": "history-2"}]]},
    )

    output = _read_issue_history(fake_linear, SyncMode.full_refresh)

    first_window = fake_linear.parent_bodies[0]
    assert "includeArchived: true" in first_window["query"]
    assert first_window["variables"]["orderBy"] == "updatedAt"
    assert first_window["variables"]["filter"] == {
        "or": [
            {
                "and": [
                    {"updatedAt": {"gte": ISSUE_HISTORY_FIRST_WINDOW_START, "lte": "2019-01-31T23:59:59.999999Z"}},
                    {"or": [{"archivedAt": {"null": True}}, {"archivedAt": {"lte": "2019-01-31T23:59:59.999999Z"}}]},
                ]
            },
            {
                "and": [
                    {"archivedAt": {"gte": ISSUE_HISTORY_FIRST_WINDOW_START, "lte": "2019-01-31T23:59:59.999999Z"}},
                    {"updatedAt": {"lt": ISSUE_HISTORY_FIRST_WINDOW_START}},
                ]
            },
        ]
    }
    window_starts = [body["variables"]["filter"]["or"][0]["and"][0]["updatedAt"]["gte"] for body in fake_linear.parent_bodies]
    assert window_starts[1] == "2019-02-01T00:00:00.000000Z"
    assert window_starts == sorted(window_starts)
    last_window_end = fake_linear.parent_bodies[-1]["variables"]["filter"]["or"][0]["and"][0]["updatedAt"]["lte"]
    assert _parse_datetime(last_window_end) > datetime.now(timezone.utc) + timedelta(days=7)

    assert sorted(fake_linear.child_issue_ids()) == sorted(issue["id"] for issue in fake_linear.issues)
    records = {message.record.data["id"]: message.record.data for message in output.records}
    assert records["history-1"]["issueId"] == "updated-only"
    assert records["history-2"]["issueId"] == "updated-only"
    assert records["history-2"]["issueUpdatedAt"] == "2024-03-10T00:00:00.000Z"
    assert records["archived-months-after-update-history"]["issueUpdatedAt"] == "2023-02-01T00:00:00.000Z"


def test_issue_history_incremental_reads_only_issues_changed_since_parent_state() -> None:
    fake_linear = _FakeLinearIssueHistory(
        issues=[
            {"id": "unchanged", "updatedAt": "2026-10-02T00:00:00.000Z", "archivedAt": None},
            {"id": "updated-since", "updatedAt": "2026-11-20T00:00:00.000Z", "archivedAt": None},
            {"id": "archived-since", "updatedAt": "2026-09-01T00:00:00.000Z", "archivedAt": "2026-11-25T00:00:00.000Z"},
        ]
    )
    stream_state = {
        "use_global_cursor": True,
        "state": {"issueUpdatedAt": "2026-11-10T00:00:00.000000Z"},
        "lookback_window": 0,
        "parent_state": {"issue_history_parent_issues": {"updatedOrArchivedAt": "2026-11-10T00:00:00.000000Z"}},
    }

    output = _read_issue_history(fake_linear, SyncMode.incremental, stream_state)

    assert fake_linear.parent_bodies[0]["variables"]["filter"]["or"][0]["and"][0]["updatedAt"]["gte"] == "2026-11-10T00:00:00.000000Z"
    assert sorted(fake_linear.child_issue_ids()) == ["archived-since", "updated-since"]
    records = {message.record.data["id"]: message.record.data for message in output.records}
    assert set(records) == {"archived-since-history", "updated-since-history"}
    assert records["archived-since-history"]["issueUpdatedAt"] == "2026-09-01T00:00:00.000Z"
    assert _final_stream_state(output)["parent_state"] == {
        "issue_history_parent_issues": {"updatedOrArchivedAt": "2026-11-25T00:00:00.000000Z"}
    }


def test_issue_history_skips_missing_parent_issue() -> None:
    fake_linear = _FakeLinearIssueHistory(
        issues=[
            {"id": "issue-1", "updatedAt": "2026-11-20T00:00:00.000Z", "archivedAt": None},
            {"id": "issue-2", "updatedAt": "2026-11-21T00:00:00.000Z", "archivedAt": None},
        ],
        missing_issue_ids=frozenset({"issue-2"}),
    )
    stream_state = {
        "use_global_cursor": True,
        "lookback_window": 0,
        "parent_state": {"issue_history_parent_issues": {"updatedOrArchivedAt": "2026-11-10T00:00:00.000000Z"}},
    }

    output = _read_issue_history(fake_linear, SyncMode.incremental, stream_state)

    records = {message.record.data["id"]: message.record.data for message in output.records}
    assert set(records) == {"issue-1-history"}
    assert records["issue-1-history"]["issueId"] == "issue-1"
    assert sorted(fake_linear.child_issue_ids()) == ["issue-1", "issue-2"]


@pytest.mark.usefixtures("unpaced_requests", "unthrottled_state_messages")
def test_issue_history_resumes_after_a_failed_history_request_without_skipping_issues() -> None:
    issues = [
        {"id": "february", "updatedAt": "2024-02-10T00:00:00.000Z", "archivedAt": None},
        {"id": "may", "updatedAt": "2024-05-10T00:00:00.000Z", "archivedAt": None},
        {"id": "september", "updatedAt": "2024-09-10T00:00:00.000Z", "archivedAt": None},
        {"id": "january", "updatedAt": "2025-01-10T00:00:00.000Z", "archivedAt": None},
    ]
    failed_sync = _FakeLinearIssueHistory(issues=issues, failing_issue_ids=frozenset({"september"}))

    failed_output = _read_issue_history(failed_sync, SyncMode.incremental, expecting_exception=True)

    assert "september" in failed_sync.child_issue_ids()
    failed_sync_issue_ids = {message.record.data["issueId"] for message in failed_output.records}
    assert {"february", "may"} <= failed_sync_issue_ids
    assert "september" not in failed_sync_issue_ids
    checkpoint = _final_stream_state(failed_output)
    assert checkpoint["parent_state"] == {"issue_history_parent_issues": {"updatedOrArchivedAt": "2024-05-10T00:00:00.000000Z"}}

    resumed_sync = _FakeLinearIssueHistory(issues=issues)
    resumed_output = _read_issue_history(resumed_sync, SyncMode.incremental, checkpoint)

    resumed_window_starts = [body["variables"]["filter"]["or"][0]["and"][0]["updatedAt"]["gte"] for body in resumed_sync.parent_bodies]
    assert resumed_window_starts[0] == "2024-05-10T00:00:00.000000Z"
    assert min(resumed_window_starts) == resumed_window_starts[0]
    assert sorted(resumed_sync.child_issue_ids()) == ["january", "may", "september"]
    resumed_sync_issue_ids = {message.record.data["issueId"] for message in resumed_output.records}
    assert resumed_sync_issue_ids == {"january", "may", "september"}
    assert failed_sync_issue_ids | resumed_sync_issue_ids == {issue["id"] for issue in issues}


def test_initiative_to_projects_flattens_join_keys_and_paginates() -> None:
    source = YamlDeclarativeSource(path_to_yaml=MANIFEST_PATH, config=CONFIG)
    streams_by_name = {stream.name: stream for stream in source.streams(config=CONFIG)}
    stream = streams_by_name["initiative_to_projects"]
    page_2_body = _build_full_request_body(
        stream,
        next_page_token={"next_page_token": "ITP-PAGE-2"},
    )
    assert page_2_body["variables"]["after"] == "ITP-PAGE-2", "paginator must inject variables.after"
    page_1 = _request(_build_full_request_body(stream, next_page_token=None))
    page_2 = _request(page_2_body)

    with HttpMocker() as http_mocker:
        http_mocker.post(
            page_1,
            _connection_response(
                "initiativeToProjects",
                [{"id": "link-1", "initiative": {"id": "initiative-1"}, "project": {"id": "project-1"}}],
                has_next_page=True,
                end_cursor="ITP-PAGE-2",
            ),
        )
        http_mocker.post(
            page_2,
            _connection_response(
                "initiativeToProjects",
                [{"id": "link-2", "initiative": {"id": "initiative-2"}, "project": {"id": "project-2"}}],
            ),
        )

        output = read(
            source,
            config=CONFIG,
            catalog=CatalogBuilder().with_stream("initiative_to_projects", SyncMode.full_refresh).build(),
        )

    records = {message.record.data["id"]: message.record.data for message in output.records}
    assert set(records) == {"link-1", "link-2"}
    assert records["link-1"]["initiativeId"] == "initiative-1"
    assert records["link-1"]["projectId"] == "project-1"
    assert records["link-2"]["initiativeId"] == "initiative-2"
    assert records["link-2"]["projectId"] == "project-2"
    for request in (page_1, page_2):
        http_mocker.assert_number_of_calls(request, 1)


@pytest.mark.parametrize(
    ("response", "expected"),
    [
        pytest.param(
            {
                "id": "initiative-1",
                "creator": {"id": "user-1"},
                "owner": {"id": "user-2"},
                "parentInitiative": {"id": "parent-1"},
            },
            {"creatorId": "user-1", "ownerId": "user-2", "parentInitiativeId": "parent-1"},
            id="relationships-present",
        ),
        pytest.param(
            {"id": "initiative-2", "creator": None, "owner": None, "parentInitiative": None},
            {"creatorId": None, "ownerId": None, "parentInitiativeId": None},
            id="relationships-null",
        ),
    ],
)
def test_initiatives_flatten_nullable_relationships(
    response: Mapping[str, Any],
    expected: Mapping[str, Any],
) -> None:
    source = YamlDeclarativeSource(path_to_yaml=MANIFEST_PATH, config=CONFIG)
    streams_by_name = {stream.name: stream for stream in source.streams(config=CONFIG)}
    stream = streams_by_name["initiatives"]
    request = _request(_build_full_request_body(stream, next_page_token=None))

    with HttpMocker() as http_mocker:
        http_mocker.post(request, _connection_response("initiatives", [response]))

        output = read(
            source=source,
            config=CONFIG,
            catalog=CatalogBuilder().with_stream("initiatives", SyncMode.full_refresh).build(),
        )

    assert len(output.records) == 1
    record = output.records[0].record.data
    assert {field: record.get(field) for field in expected} == expected
    if any(value is None for value in expected.values()):
        selector = next(iter(stream.generate_partitions()))._retriever.record_selector
        transformed = list(selector.filter_and_transform([response], {}, stream.get_json_schema()))
        assert len(transformed) == 1
        assert {field: transformed[0].data[field] for field in expected} == expected


def _build_full_request_body(
    stream: Any,
    *,
    partition: Mapping[str, Any] | None = None,
    next_page_token: Mapping[str, Any] | None,
) -> Mapping[str, Any]:
    """Compose the HTTP request body that the retriever sends on a single page.

    Mirrors the flow in `SimpleRetriever._fetch_next_page` -> `HttpRequester.send_request`:
    the retriever contributes paginator/cursor options via `extra_body_json`, and the
    requester merges those with its static `request_body_json` (the GraphQL query +
    hard-coded variables) using `combine_mappings(allow_same_value_merge=True)`.
    """
    if stream.name == "issue_history":
        retriever = stream._stream_partition_generator._partition_factory._retriever
        stream_slice = StreamSlice(partition=partition or {"issue_id": "test-issue"}, cursor_slice={})
    else:
        partitions = list(stream.generate_partitions())
        assert partitions, f"expected at least one partition for stream {stream.name}"
        partition = partitions[0]
        retriever = partition._retriever
        slice_dict = partition.to_slice()
        stream_slice = StreamSlice(partition={}, cursor_slice=dict(slice_dict))

    extras = retriever._request_body_json(stream_slice=stream_slice, next_page_token=next_page_token)
    return retriever.requester._request_body_json(
        stream_state={},
        stream_slice=stream_slice,
        next_page_token=next_page_token,
        extra_body_json=extras,
    )


def _top_level_call_site(query: str, graphql_field: str) -> str:
    """Return the argument list of the top-level GraphQL field call.

    A substring match against the full query is not sufficient because `filter: $filter`
    and `orderBy: $orderBy` also appear in the query's variable *declaration*. This helper
    isolates the first `<field>(...)` call site so assertions can target it directly.
    """
    match = re.search(rf"(?<![A-Za-z_]){re.escape(graphql_field)}\(([^)]*)\)", query)
    assert match, f"could not find top-level {graphql_field}(...) call in query: {query!r}"
    return match.group(1)


@pytest.mark.parametrize("stream_name", INCREMENTAL_STREAMS)
def test_initial_request_body_has_updated_at_filter_and_order_by(
    stream_name: str,
    streams_by_name: Mapping[str, Any],
) -> None:
    """The first request must pass `filter` and `orderBy` at the call site and inject `filter.updatedAt.gte`."""
    graphql_field = INCREMENTAL_STREAM_GRAPHQL_FIELDS[stream_name]
    body = _build_full_request_body(streams_by_name[stream_name], next_page_token=None)

    call_site = _top_level_call_site(body["query"], graphql_field)
    assert "filter: $filter" in call_site, f"{graphql_field} call site must pass filter: $filter, got: {call_site!r}"
    assert "orderBy: $orderBy" in call_site, f"{graphql_field} call site must pass orderBy: $orderBy, got: {call_site!r}"

    variables = body["variables"]
    assert variables["orderBy"] == "updatedAt"
    assert variables["filter"]["updatedAt"]["gte"].startswith("2024-01-01T00:00:00")
    # Initial request: no pagination cursor yet.
    assert "after" not in variables


@pytest.mark.parametrize("stream_name", INCREMENTAL_STREAMS)
def test_paginated_request_body_includes_after_filter_and_order_by(
    stream_name: str,
    streams_by_name: Mapping[str, Any],
) -> None:
    """On subsequent pages, `after` must merge with `filter` and `orderBy` at the call site and under `variables`."""
    graphql_field = INCREMENTAL_STREAM_GRAPHQL_FIELDS[stream_name]
    body = _build_full_request_body(
        streams_by_name[stream_name],
        next_page_token={"next_page_token": "PAGE_CURSOR_TOKEN"},
    )

    call_site = _top_level_call_site(body["query"], graphql_field)
    assert "after: $after" in call_site, f"{graphql_field} call site must pass after: $after, got: {call_site!r}"
    assert "filter: $filter" in call_site, f"{graphql_field} call site must pass filter: $filter, got: {call_site!r}"
    assert "orderBy: $orderBy" in call_site, f"{graphql_field} call site must pass orderBy: $orderBy, got: {call_site!r}"

    variables = body["variables"]
    assert variables["after"] == "PAGE_CURSOR_TOKEN"
    assert variables["orderBy"] == "updatedAt"
    assert variables["filter"]["updatedAt"]["gte"].startswith("2024-01-01T00:00:00")


def test_start_date_override_flows_into_filter(tmp_path: Path) -> None:
    """Changing `config.start_date` must change the `filter.updatedAt.gte` value."""
    custom_config = {"api_key": "test", "start_date": "2025-06-15T00:00:00.000Z"}
    src = YamlDeclarativeSource(path_to_yaml=MANIFEST_PATH, config=custom_config)
    streams = {s.name: s for s in src.streams(config=custom_config)}
    body = _build_full_request_body(streams["issues"], next_page_token=None)
    assert body["variables"]["filter"]["updatedAt"]["gte"].startswith("2025-06-15T00:00:00")


def test_default_start_date_is_roughly_two_years_ago() -> None:
    """When `start_date` is not configured, the manifest falls back to `now_utc() - 2 years`.

    The fallback is rendered by Jinja at runtime, so assert the resulting datetime lands
    within a generous window around `today - 2 years` to avoid clock-skew flakiness.
    """
    config = {"api_key": "test"}
    src = YamlDeclarativeSource(path_to_yaml=MANIFEST_PATH, config=config)
    streams = {s.name: s for s in src.streams(config=config)}
    body = _build_full_request_body(streams["issues"], next_page_token=None)

    gte = body["variables"]["filter"]["updatedAt"]["gte"]
    parsed = datetime.strptime(gte, "%Y-%m-%dT%H:%M:%S.%fZ").replace(tzinfo=timezone.utc)
    expected = datetime.now(tz=timezone.utc) - timedelta(days=365 * 2)
    delta = abs((parsed - expected).total_seconds())
    # +/- 2 days tolerance for leap years and clock drift.
    assert delta < 2 * 24 * 3600, f"expected ~2 years ago, got {gte!r} (delta={delta}s)"


def test_flat_api_key_config_migrates_to_api_key_credentials() -> None:
    """Existing flat API key configs must keep using API key auth."""
    config = {"api_key": "test-api-key"}

    src = YamlDeclarativeSource(path_to_yaml=MANIFEST_PATH, config=config)

    assert src._config["credentials"] == {
        "auth_type": "API Key",
        "api_key": "test-api-key",
    }


def test_flat_api_key_config_after_migration_can_build_auth_header() -> None:
    """The migrated API key must be available to CHECK stream requests."""
    config = {"api_key": "test-api-key"}

    src = YamlDeclarativeSource(path_to_yaml=MANIFEST_PATH, config=config)
    streams = {s.name: s for s in src.streams(config=config)}
    stream = streams["issues"]
    partition = next(iter(stream.generate_partitions()))
    headers = partition._retriever.requester._request_headers()

    assert headers["Authorization"] == "test-api-key"


@pytest.mark.parametrize(
    "status_code, response_json, expected_action, expected_error_message",
    [
        pytest.param(
            400,
            {
                "errors": [
                    {"message": "Rate limit exceeded. Only 2500 requests are allowed per 1 hour.", "extensions": {"code": "RATELIMITED"}}
                ]
            },
            ResponseAction.RATE_LIMITED,
            "Rate limit exceeded for Linear API.",
            id="graphql_ratelimited_error",
        ),
        pytest.param(
            400,
            {"errors": [{"message": "Invalid input.", "extensions": {"code": "BAD_USER_INPUT"}}]},
            ResponseAction.FAIL,
            "Linear returned an error: Invalid input.",
            id="graphql_generic_error",
        ),
    ],
)
def test_graphql_error_handler_response_action(
    streams_by_name: Mapping[str, Any],
    status_code: int,
    response_json: Mapping[str, Any],
    expected_action: ResponseAction,
    expected_error_message: str,
) -> None:
    stream = streams_by_name["issues"]
    retriever = next(iter(stream.generate_partitions()))._retriever
    response = MagicMock(spec=Response, status_code=status_code)
    response.ok = status_code == 200
    response.headers = {"Content-Type": "application/json", "X-RateLimit-Requests-Reset": "1600000060000"}
    response.json.return_value = response_json

    result = retriever.requester.error_handler.interpret_response(response)

    assert result.response_action == expected_action
    assert result.error_message == expected_error_message
