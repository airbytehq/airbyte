# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Guards that the connector requests and declares the fields Rocketlane returns only on demand.

Rocketlane's list endpoints return a default subset of each object. The rest, such as
`budgetedHours` or `trackedHours` on projects, only comes back when the request asks for it with
`includeAllFields=true`, or with `includeFields=<comma-separated list>` on `time-entries`, which
has no `includeAllFields`. Requesting a field is not enough: a V2 destination drops any property
the stream schema does not declare, so each opt-in field must be both requested and declared.
"""

import json
from typing import Any, Mapping

import pytest

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import discover, read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from unit_tests.conftest import get_source


_CONFIG = {"api_key": "test-api-key"}
_BASE = "https://api.rocketlane.com/api/1.0"
_PAGE_SIZE = {"pageSize": "100"}
_INCLUDE_ALL_FIELDS = {"includeAllFields": "true"}
_TIME_ENTRY_FIELDS = "notes,sourceType,deleted,status,submittedBy,submittedAt,approvedBy,approvedAt,rejectedBy,rejectedAt,costRate,billRate"

_PROJECT = {
    "projectId": 1,
    "projectName": "Onboarding",
    "budgetedHours": 120.5,
    "trackedHours": 42,
    "trackedMinutes": 2530.0,
    "annualizedRecurringRevenue": 24000,
    "financials": {"contractType": "SUBSCRIPTION", "metrics": {"actualRevenue": 1000.0}},
}

# Every value of each endpoint's `includeFields` enum in the Rocketlane API reference, as the
# property it adds to the record. Some enum values differ from their property: `currentPhase`
# returns `currentPhases`, `plannedDuration` returns `plannedDurationInDays`, `metrics` is nested
# under `financials`, and the `fields` value `options` returns `fieldOptions`.
_OPT_IN_PROPERTIES = {
    "projects": [
        "allocatedHours",
        "allocatedMinutes",
        "annualizedRecurringRevenue",
        "autoAllocation",
        "billableHours",
        "billableMinutes",
        "budgetedHours",
        "currentPhases",
        "customersInvited",
        "customersJoined",
        "dueDateActual",
        "externalReferenceId",
        "financials.metrics",
        "inferredProgress",
        "nonBillableHours",
        "nonBillableMinutes",
        "percentageBudgetConsumed",
        "percentageBudgetedHoursConsumed",
        "plannedDurationInDays",
        "progressPercentage",
        "projectAgeInDays",
        "projectFee",
        "remainingHours",
        "remainingMinutes",
        "sources",
        "startDateActual",
        "trackedHours",
        "trackedMinutes",
    ],
    "tasks": [
        "assignees",
        "billable",
        "budgets",
        "csatEnabled",
        "dependencies",
        "dueDateActual",
        "externalReferenceId",
        "followers",
        "parent",
        "phase",
        "priority",
        "startDateActual",
        "taskPrivateNote",
        "timeEntryCategory",
        "type",
    ],
    "users": ["capacityInMinutes", "company", "holidayCalendar", "permission", "profilePictureUrl", "role"],
    "fields": ["fieldOptions"],
    "time-offs": ["note", "notifyUsers"],
    "phases": ["budgets", "dueDateActual", "startDateActual"],
    "time-entries": _TIME_ENTRY_FIELDS.split(","),
}

_PRIMARY_KEYS = {
    "tasks": "taskId",
    "users": "userId",
    "projects": "projectId",
    "fields": "fieldId",
    "time-offs": "timeOffId",
    "spaces": "spaceId",
    "phases": "phaseId",
    "time-entries": "timeEntryId",
    "space-documents": "spaceDocumentId",
}


def _page(records: list, next_page_token: str = None) -> HttpResponse:
    pagination = {"pageSize": 100, "hasMore": next_page_token is not None}
    if next_page_token is not None:
        pagination["nextPageToken"] = next_page_token
    return HttpResponse(body=json.dumps({"data": records, "pagination": pagination}))


def _request(path: str, **extra_params: str) -> HttpRequest:
    return HttpRequest(url=f"{_BASE}/{path}", query_params={**_PAGE_SIZE, **extra_params})


def _read(stream: str):
    return read(
        get_source(_CONFIG),
        config=_CONFIG,
        catalog=CatalogBuilder().with_stream(stream, SyncMode.full_refresh).build(),
    )


@pytest.fixture(scope="module")
def schemas() -> Mapping[str, Mapping[str, Any]]:
    output = discover(get_source(_CONFIG), config=_CONFIG)
    return {stream.name: stream.json_schema for stream in output.catalog.catalog.streams}


def _property(schema: Mapping[str, Any], dotted_path: str) -> Mapping[str, Any]:
    node = schema
    for key in dotted_path.split("."):
        node = node["properties"][key]
    return node


def _walk(schema: Mapping[str, Any], prefix: str = ""):
    for name, node in schema.get("properties", {}).items():
        path = f"{prefix}.{name}" if prefix else name
        yield path, node
        yield from _walk(node, path)
        if "items" in node:
            yield from _walk(node["items"], f"{path}[]")


@pytest.mark.parametrize(
    "stream, path, record",
    [
        ("projects", "projects", _PROJECT),
        ("tasks", "tasks", {"taskId": 1, "type": "MILESTONE", "phase": {"phaseId": 7, "phaseName": "Kickoff"}}),
        ("users", "users", {"userId": 1, "capacityInMinutes": 2400, "role": {"roleId": 3, "roleName": "CSM"}}),
        ("fields", "fields", {"fieldId": 1, "fieldOptions": [{"optionValue": 1, "optionLabel": "Yes", "optionColor": "GREEN"}]}),
        ("time-offs", "time-offs", {"timeOffId": 1, "note": "Off", "notifyUsers": {"projectOwners": True, "others": []}}),
    ],
)
def test_top_level_streams_request_all_fields(stream: str, path: str, record: dict) -> None:
    """Without `includeAllFields=true` the request does not match, and the opt-in fields never arrive."""
    with HttpMocker() as http_mocker:
        http_mocker.get(_request(path, **_INCLUDE_ALL_FIELDS), _page([record]))

        output = _read(stream)

    assert [message.record.data for message in output.records] == [record]


def test_every_page_requests_all_fields() -> None:
    """The opt-in fields must not stop at the first page: the next page carries the parameter too."""
    second = {**_PROJECT, "projectId": 2}
    with HttpMocker() as http_mocker:
        http_mocker.get(_request("projects", **_INCLUDE_ALL_FIELDS), _page([_PROJECT], next_page_token="next"))
        http_mocker.get(_request("projects", pageToken="next", **_INCLUDE_ALL_FIELDS), _page([second]))

        output = _read("projects")

    assert [message.record.data for message in output.records] == [_PROJECT, second]


def test_time_entries_request_every_opt_in_field() -> None:
    """`time-entries` has no `includeAllFields`, so it names each opt-in field instead."""
    record = {"timeEntryId": 1, "minutes": 30, "status": "APPROVED", "billRate": {"rate": 100.0, "currency": "USD"}}
    with HttpMocker() as http_mocker:
        http_mocker.get(_request("time-entries", includeFields=_TIME_ENTRY_FIELDS), _page([record]))

        output = _read("time-entries")

    assert [message.record.data for message in output.records] == [record]


def test_phases_request_all_fields_for_each_parent_project() -> None:
    """Both the parent `projects` read and the `phases` read carry `includeAllFields=true`."""
    record = {"phaseId": 1, "startDateActual": "2026-01-05", "budgets": [{"budgetId": 2, "budgetName": "Setup"}]}
    with HttpMocker() as http_mocker:
        http_mocker.get(_request("projects", **_INCLUDE_ALL_FIELDS), _page([_PROJECT]))
        http_mocker.get(_request("phases", projectId="1", **_INCLUDE_ALL_FIELDS), _page([record]))

        output = _read("phases")

    assert [message.record.data for message in output.records] == [record]


@pytest.mark.parametrize("stream, path", [("spaces", "spaces"), ("space-documents", "space-documents")])
def test_endpoints_without_opt_in_fields_keep_their_request(stream: str, path: str) -> None:
    """`spaces` and `space-documents` accept neither parameter, so their own request is unchanged."""
    record = {_PRIMARY_KEYS[stream]: 1}
    with HttpMocker() as http_mocker:
        http_mocker.get(_request("projects", **_INCLUDE_ALL_FIELDS), _page([_PROJECT]))
        http_mocker.get(_request(path, projectId="1"), _page([record]))

        output = _read(stream)

    assert [message.record.data for message in output.records] == [record]


@pytest.mark.parametrize(
    "stream, dotted_path",
    [(stream, path) for stream, paths in _OPT_IN_PROPERTIES.items() for path in paths],
)
def test_opt_in_properties_are_declared(schemas: Mapping[str, Mapping[str, Any]], stream: str, dotted_path: str) -> None:
    """An opt-in field that is requested but not declared is dropped by V2 destinations."""
    node = _property(schemas[stream], dotted_path)

    assert "null" in node["type"], f"`{stream}.{dotted_path}` must be nullable: {node['type']!r}"


@pytest.mark.parametrize("stream", sorted(_PRIMARY_KEYS))
def test_every_property_but_the_primary_key_is_nullable(schemas: Mapping[str, Mapping[str, Any]], stream: str) -> None:
    """The API sends `null` for unset values, which a non-nullable declaration would reject."""
    not_nullable = [path for path, node in _walk(schemas[stream]) if path != _PRIMARY_KEYS[stream] and "null" not in node.get("type", [])]

    assert not_nullable == []
