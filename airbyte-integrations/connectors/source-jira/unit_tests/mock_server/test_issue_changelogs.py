# Copyright (c) 2024 Airbyte, Inc., all rights reserved.

from datetime import datetime, timezone
from typing import Any, Dict, List, Tuple
from unittest import TestCase
from unittest.mock import patch

import freezegun
from conftest import get_source

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker
from airbyte_cdk.test.state_builder import StateBuilder
from mock_server.config import ConfigBuilder
from mock_server.request_builder import JiraRequestBuilder
from mock_server.response_builder import JiraChangelogBulkResponseBuilder, JiraJqlResponseBuilder, JiraPaginatedResponseBuilder


_NOW = datetime.now(timezone.utc)
_STREAM_NAME = "issue_changelogs"
_DOMAIN = "airbyteio.atlassian.net"
_MAX_RESULTS = 10000

# 2024-01-10T00:00:00.000Z, 2024-01-12T00:00:00.000Z and 2024-01-14T00:00:00.123Z as epoch milliseconds
_JAN_10_MS = 1704844800000
_JAN_12_MS = 1705017600000
_JAN_14_MS = 1705190400123


def _issue(issue_id: str, updated: str = "2024-01-15T00:00:00.000+0000") -> Dict[str, Any]:
    return {
        "id": issue_id,
        "key": f"PROJ-{issue_id}",
        "fields": {
            "summary": f"Test Issue {issue_id}",
            "project": {"id": "10001", "key": "PROJ1"},
            "created": "2024-01-01T00:00:00.000+0000",
            "updated": updated,
        },
    }


def _changelog_with_fields(changelog_id: str, fields: List[str]) -> Dict[str, Any]:
    return {**_changelog(changelog_id, _JAN_10_MS), "items": [{"field": field, "fieldtype": "jira"} for field in fields]}


def _fields_by_record(output) -> List[Tuple[str, str, List[str]]]:
    return sorted(
        (r.record.data["issueId"], r.record.data["id"], [item["field"] for item in r.record.data["items"]]) for r in output.records
    )


# A state that this version writes: one global cursor and the cursor of the parent stream.
_PARENT_CURSOR = "2024-01-11T00:00:00.000+0000"
_GLOBAL_STATE = {
    "use_global_cursor": True,
    "state": {"updated": "2024-01-10T00:00:00+0000"},
    "lookback_window": 0,
    "parent_state": {
        "issues": {
            "use_global_cursor": False,
            "lookback_window": 0,
            "state": {"updated": _PARENT_CURSOR},
            "states": [{"partition": {}, "cursor": {"updated": _PARENT_CURSOR}}],
        }
    },
}


def _two_projects_state() -> Dict[str, Any]:
    parent_states = [
        {"partition": {"project_id": project_id, "parent_slice": {}}, "cursor": {"updated": _PARENT_CURSOR}}
        for project_id in ("10001", "10002")
    ]
    return {**_GLOBAL_STATE, "parent_state": {"issues": {**_GLOBAL_STATE["parent_state"]["issues"], "states": parent_states}}}


def _changelog(changelog_id: str, created_ms: int) -> Dict[str, Any]:
    return {
        "id": changelog_id,
        "author": {"accountId": "user1", "displayName": "User One", "active": True},
        "created": created_ms,
        "items": [
            {"field": "status", "fieldtype": "jira", "from": "10000", "fromString": "To Do", "to": "10001", "toString": "In Progress"}
        ],
    }


def _mock_issues(http_mocker: HttpMocker, issues: List[Dict[str, Any]]) -> None:
    http_mocker.get(
        JiraRequestBuilder.issues_endpoint(_DOMAIN).with_any_query_params().build(),
        JiraJqlResponseBuilder().with_records(issues).with_pagination(start_at=0, max_results=50, total=len(issues), is_last=True).build(),
    )


def _bulk_request(issue_ids: List[str], next_page_token: str = None):
    body: Dict[str, Any] = {"issueIdsOrKeys": issue_ids, "maxResults": _MAX_RESULTS}
    if next_page_token:
        body["nextPageToken"] = next_page_token
    return JiraRequestBuilder.issue_changelogs_endpoint(_DOMAIN).with_body(body).build()


@freezegun.freeze_time(_NOW.isoformat())
class TestIssueChangelogsStream(TestCase):
    """
    Tests for the Jira 'issue_changelogs' stream.

    This is an incremental substream of issues. A GroupingPartitionRouter sends the issue IDs in groups of 1000.
    Endpoint: POST /rest/api/3/changelog/bulkfetch
    Parent stream: issues (via JQL search), with incremental_dependency: true
    Cursor field: updated (a copy of created), kept as one global cursor
    """

    @HttpMocker()
    def test_full_refresh_reads_all_parent_issues_with_one_request(self, http_mocker: HttpMocker):
        """Two parent issues go into one request, and each record gets the issueId of its group in the response."""
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        _mock_issues(http_mocker, [_issue("10001"), _issue("10002")])
        http_mocker.post(
            _bulk_request(["10001", "10002"]),
            JiraChangelogBulkResponseBuilder()
            .with_issue("10001", [_changelog("100001", _JAN_10_MS), _changelog("100002", _JAN_12_MS)])
            .with_issue("10002", [_changelog("200001", _JAN_14_MS)])
            .build(),
        )

        source = get_source(config=config)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.full_refresh).build()
        output = read(source, config=config, catalog=catalog)

        records = {record.record.data["id"]: record.record.data for record in output.records}
        assert len(output.records) == 3
        assert {changelog_id: record["issueId"] for changelog_id, record in records.items()} == {
            "100001": "10001",
            "100002": "10001",
            "200001": "10002",
        }
        # The bulk endpoint returns epoch milliseconds. The stream emits a date-time string, as its schema declares.
        assert records["100001"]["created"] == "2024-01-10T00:00:00.000+0000"
        assert records["200001"]["created"] == "2024-01-14T00:00:00.123+0000"
        assert all(record["updated"] == record["created"] for record in records.values())
        assert records["100001"]["author"] == {"accountId": "user1", "displayName": "User One", "active": True}
        assert records["100001"]["items"][0]["toString"] == "In Progress"

    @HttpMocker()
    def test_sends_one_request_per_1000_issues(self, http_mocker: HttpMocker):
        """1001 parent issues give two requests: one with 1000 issue IDs and one with the last ID."""
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        issue_ids = [str(20000 + index) for index in range(1001)]
        _mock_issues(http_mocker, [_issue(issue_id) for issue_id in issue_ids])
        http_mocker.post(
            _bulk_request(issue_ids[:1000]),
            JiraChangelogBulkResponseBuilder().with_issue(issue_ids[0], [_changelog("1", _JAN_10_MS)]).build(),
        )
        http_mocker.post(
            _bulk_request(issue_ids[1000:]),
            JiraChangelogBulkResponseBuilder().with_issue(issue_ids[1000], [_changelog("2", _JAN_12_MS)]).build(),
        )

        source = get_source(config=config)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.full_refresh).build()
        output = read(source, config=config, catalog=catalog)

        assert sorted((record.record.data["id"], record.record.data["issueId"]) for record in output.records) == [
            ("1", issue_ids[0]),
            ("2", issue_ids[1000]),
        ]

    @HttpMocker()
    def test_pagination_sends_next_page_token_in_body(self, http_mocker: HttpMocker):
        """The stream reads the next page while the response has a nextPageToken, and sends the token in the body."""
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        _mock_issues(http_mocker, [_issue("10001"), _issue("10002")])
        http_mocker.post(
            _bulk_request(["10001", "10002"]),
            JiraChangelogBulkResponseBuilder()
            .with_issue("10001", [_changelog("100001", _JAN_10_MS), _changelog("100002", _JAN_12_MS)])
            .with_next_page_token("page-2-token")
            .build(),
        )
        http_mocker.post(
            _bulk_request(["10001", "10002"], next_page_token="page-2-token"),
            JiraChangelogBulkResponseBuilder().with_issue("10002", [_changelog("200001", _JAN_14_MS)]).build(),
        )

        source = get_source(config=config)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.full_refresh).build()
        output = read(source, config=config, catalog=catalog)

        assert sorted(record.record.data["id"] for record in output.records) == ["100001", "100002", "200001"]

    @HttpMocker()
    def test_entry_split_between_pages_gives_one_record(self, http_mocker: HttpMocker):
        """
        Jira counts the rows in `items`, so a page can end inside an entry. Here entry 2 is on three pages, and its
        second and third parts are not the first entry of their page.
        """
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        issue_ids = ["10001", "10002"]
        _mock_issues(http_mocker, [_issue(issue_id) for issue_id in issue_ids])
        http_mocker.post(
            _bulk_request(issue_ids),
            JiraChangelogBulkResponseBuilder()
            .with_issue("10001", [_changelog_with_fields("1", ["summary"]), _changelog_with_fields("2", ["status"])])
            .with_next_page_token("page-2-token")
            .build(),
        )
        http_mocker.post(
            _bulk_request(issue_ids, next_page_token="page-2-token"),
            JiraChangelogBulkResponseBuilder()
            .with_issue("10001", [_changelog_with_fields("3", ["labels"]), _changelog_with_fields("2", ["timespent", "WorklogId"])])
            .with_next_page_token("page-3-token")
            .build(),
        )
        http_mocker.post(
            _bulk_request(issue_ids, next_page_token="page-3-token"),
            JiraChangelogBulkResponseBuilder()
            .with_issue("10002", [_changelog_with_fields("4", ["priority"])])
            .with_issue("10001", [_changelog_with_fields("2", ["resolution"]), _changelog_with_fields("5", ["Rank"])])
            .build(),
        )

        source = get_source(config=config)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.full_refresh).build()
        output = read(source, config=config, catalog=catalog)

        assert not output.errors
        assert _fields_by_record(output) == [
            ("10001", "1", ["summary"]),
            ("10001", "2", ["status", "timespent", "WorklogId", "resolution"]),
            ("10001", "3", ["labels"]),
            ("10001", "5", ["Rank"]),
            ("10002", "4", ["priority"]),
        ]

    @HttpMocker()
    def test_split_entries_of_two_groups_with_the_same_token(self, http_mocker: HttpMocker):
        """The groups of issues share one extractor. Each part joins the entry of its own group and page token."""
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        issue_ids = [str(20000 + index) for index in range(1001)]
        _mock_issues(http_mocker, [_issue(issue_id) for issue_id in issue_ids])
        # The two groups also use the same entry ID, so only the group separates the held entries.
        for group, prefix in ((issue_ids[:1000], "a"), (issue_ids[1000:], "b")):
            http_mocker.post(
                _bulk_request(group),
                JiraChangelogBulkResponseBuilder()
                .with_issue(group[0], [_changelog_with_fields("1", [f"{prefix}1"])])
                .with_next_page_token("page-2-token")
                .build(),
            )
            http_mocker.post(
                _bulk_request(group, next_page_token="page-2-token"),
                JiraChangelogBulkResponseBuilder().with_issue(group[0], [_changelog_with_fields("1", [f"{prefix}2"])]).build(),
            )

        source = get_source(config=config)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.full_refresh).build()
        output = read(source, config=config, catalog=catalog)

        assert not output.errors
        assert _fields_by_record(output) == [(issue_ids[0], "1", ["a1", "a2"]), (issue_ids[1000], "1", ["b1", "b2"])]

    @HttpMocker()
    def test_pagination_inside_the_second_group(self, http_mocker: HttpMocker):
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        issue_ids = [str(20000 + index) for index in range(1001)]
        _mock_issues(http_mocker, [_issue(issue_id) for issue_id in issue_ids])
        http_mocker.post(
            _bulk_request(issue_ids[:1000]),
            JiraChangelogBulkResponseBuilder().with_issue(issue_ids[0], [_changelog("1", _JAN_10_MS)]).build(),
        )
        http_mocker.post(
            _bulk_request(issue_ids[1000:]),
            JiraChangelogBulkResponseBuilder()
            .with_issue(issue_ids[1000], [_changelog("2", _JAN_12_MS)])
            .with_next_page_token("page-2-token")
            .build(),
        )
        http_mocker.post(
            _bulk_request(issue_ids[1000:], next_page_token="page-2-token"),
            JiraChangelogBulkResponseBuilder().with_issue(issue_ids[1000], [_changelog("3", _JAN_14_MS)]).build(),
        )

        source = get_source(config=config)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.full_refresh).build()
        output = read(source, config=config, catalog=catalog)

        assert not output.errors
        assert sorted(record.record.data["id"] for record in output.records) == ["1", "2", "3"]

    def test_failed_request_keeps_the_parent_cursor(self):
        """
        If one request fails, the parent cursor must stay at the saved value. The next sync then reads the same
        issues again. The cases: the first group, the second group, and page 2 of the first group.
        """
        issue_ids = [str(20000 + index) for index in range(1001)]
        first_group, second_group = issue_ids[:1000], issue_ids[1000:]
        error = JiraChangelogBulkResponseBuilder().with_status_code(400).build()

        def page(issue_id: str, changelog_id: str, token: str = None):
            builder = JiraChangelogBulkResponseBuilder().with_issue(issue_id, [_changelog(changelog_id, _JAN_14_MS)])
            return builder.with_next_page_token(token).build()

        cases = {
            "first_group": ({(0, None): error, (1, None): page(second_group[0], "2")}, ["2"]),
            "second_group": ({(0, None): page(first_group[0], "1"), (1, None): error}, ["1"]),
            "second_page": (
                {(0, None): page(first_group[0], "1", "page-2-token"), (0, "page-2-token"): error, (1, None): page(second_group[0], "2")},
                ["2"],
            ),
        }
        for name, (responses, expected_ids) in cases.items():
            with self.subTest(name), HttpMocker() as http_mocker:
                config = ConfigBuilder().with_domain(_DOMAIN).build()
                state = StateBuilder().with_stream_state(_STREAM_NAME, _GLOBAL_STATE).build()
                _mock_issues(http_mocker, [_issue(issue_id) for issue_id in issue_ids])
                for (group, token), response in responses.items():
                    http_mocker.post(_bulk_request([first_group, second_group][group], next_page_token=token), response)

                source = get_source(config=config, state=state)
                catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.incremental).build()
                output = read(source, config=config, catalog=catalog, state=state, expecting_exception=True)

                assert output.errors
                # An entry of a page before the failed page is not emitted, because it can be incomplete.
                assert [record.record.data["id"] for record in output.records] == expected_ids
                parent_cursors = [
                    message.state.stream.stream_state.__dict__["parent_state"]["issues"]["state"]["updated"]
                    for message in output.state_messages
                ]
                assert parent_cursors
                assert all(cursor.startswith("2024-01-11T00:00:00") for cursor in parent_cursors)

    def test_failed_request_with_two_projects_keeps_the_cursor_of_an_unread_project(self):
        """
        With `projects`, the parent has one cursor per project, and the first group has issues of the two projects.
        The cursor of a project must not move when the stream did not read each of its issues.
        """
        first_project = [str(20000 + index) for index in range(600)]
        second_project = [str(30000 + index) for index in range(401)]
        groups = [first_project + second_project[:400], second_project[400:]]
        cases = {"first_group": (0, ["10001", "10002"]), "second_group": (1, ["10002"])}
        for name, (failed_group, projects_that_must_not_move) in cases.items():
            with self.subTest(name), HttpMocker() as http_mocker:
                config = ConfigBuilder().with_domain(_DOMAIN).with_projects(["PROJ1", "PROJ2"]).build()
                state = StateBuilder().with_stream_state(_STREAM_NAME, _two_projects_state()).build()
                http_mocker.get(
                    JiraRequestBuilder.projects_endpoint(_DOMAIN).with_any_query_params().build(),
                    JiraPaginatedResponseBuilder("values")
                    .with_records([{"id": "10001", "key": "PROJ1"}, {"id": "10002", "key": "PROJ2"}])
                    .with_pagination(start_at=0, max_results=50, total=2, is_last=True)
                    .build(),
                )
                for project_id, issue_ids in (("10001", first_project), ("10002", second_project)):
                    http_mocker.get(
                        # The requests start at the saved parent cursor: 2024-01-11T00:00:00Z is 1704931200000.
                        JiraRequestBuilder.issues_endpoint(_DOMAIN)
                        .with_fields("*all")
                        .with_jql(f"updated >= 1704931200000 and project in ({project_id}) ORDER BY updated asc")
                        .with_expand("renderedFields,transitions,changelog")
                        .with_max_results(50)
                        .build(),
                        JiraJqlResponseBuilder()
                        .with_records([_issue(issue_id) for issue_id in issue_ids])
                        .with_pagination(start_at=0, max_results=50, total=len(issue_ids), is_last=True)
                        .build(),
                    )
                for index, group in enumerate(groups):
                    response = JiraChangelogBulkResponseBuilder().with_issue(group[0], [_changelog(str(index), _JAN_14_MS)])
                    http_mocker.post(_bulk_request(group), (response.with_status_code(400) if index == failed_group else response).build())

                source = get_source(config=config, state=state)
                catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.incremental).build()
                output = read(source, config=config, catalog=catalog, state=state, expecting_exception=True)

                assert output.errors
                assert [record.record.data["id"] for record in output.records] == [str(1 - failed_group)]
                assert output.state_messages
                for message in output.state_messages:
                    parent_state = message.state.stream.stream_state.__dict__["parent_state"]["issues"]
                    cursors = {entry["partition"]["project_id"]: entry["cursor"]["updated"] for entry in parent_state["states"]}
                    for project_id in projects_that_must_not_move:
                        assert cursors[project_id].startswith("2024-01-11T00:00:00")

    @HttpMocker()
    def test_retries_a_server_error_ten_times(self, http_mocker: HttpMocker):
        """The stream does not use the shared error handler, so it must set the same number of retries."""
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        _mock_issues(http_mocker, [_issue("10001")])
        error = JiraChangelogBulkResponseBuilder().with_status_code(503).build()
        success = JiraChangelogBulkResponseBuilder().with_issue("10001", [_changelog("1", _JAN_10_MS)]).build()
        bulk_request = _bulk_request(["10001"])
        http_mocker.post(bulk_request, [error] * 10 + [success])

        source = get_source(config=config)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.full_refresh).build()
        with patch("time.sleep"):
            output = read(source, config=config, catalog=catalog)

        assert not output.errors
        assert [record.record.data["id"] for record in output.records] == ["1"]
        http_mocker.assert_number_of_calls(bulk_request, 11)

    @HttpMocker()
    def test_incremental_sync_resumes_from_global_state(self, http_mocker: HttpMocker):
        """A state that this version writes selects the parent issues by the saved parent cursor."""
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        state = StateBuilder().with_stream_state(_STREAM_NAME, _GLOBAL_STATE).build()
        # The parent request starts at the saved parent cursor: 2024-01-11T00:00:00Z is 1704931200000.
        http_mocker.get(
            JiraRequestBuilder.issues_endpoint(_DOMAIN)
            .with_fields("*all")
            .with_jql("updated >= 1704931200000 ORDER BY updated asc")
            .with_expand("renderedFields,transitions,changelog")
            .with_max_results(50)
            .build(),
            JiraJqlResponseBuilder()
            .with_records([_issue("10001")])
            .with_pagination(start_at=0, max_results=50, total=1, is_last=True)
            .build(),
        )
        http_mocker.post(
            _bulk_request(["10001"]),
            JiraChangelogBulkResponseBuilder().with_issue("10001", [_changelog("100003", _JAN_14_MS)]).build(),
        )

        source = get_source(config=config, state=state)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.incremental).build()
        output = read(source, config=config, catalog=catalog, state=state)

        assert [record.record.data["id"] for record in output.records] == ["100003"]
        final_state = output.most_recent_state.stream_state.__dict__
        assert final_state["use_global_cursor"] is True
        assert "states" not in final_state
        assert final_state["state"] == {"updated": "2024-01-14T00:00:00+0000"}
        assert final_state["parent_state"]["issues"]["state"]["updated"].startswith("2024-01-15T00:00:00")

    @HttpMocker()
    def test_incremental_sync_migrates_per_issue_state(self, http_mocker: HttpMocker):
        """
        A state from a version that read one issue per request has one cursor per issue.

        The stream must read the parent from the saved parent cursor, and must emit a state with one
        global cursor and no per-issue entries.
        """
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        state = (
            StateBuilder()
            .with_stream_state(
                _STREAM_NAME,
                {
                    "use_global_cursor": False,
                    "state": {"updated": "2024-01-10T00:00:00+0000"},
                    "lookback_window": 0,
                    "states": [
                        {"partition": {"issue_id": "10001"}, "cursor": {"updated": "2024-01-10T00:00:00+0000"}},
                        {"partition": {"issue_id": "10002"}, "cursor": {"updated": "2024-01-08T00:00:00+0000"}},
                    ],
                    "parent_state": {
                        "issues": {
                            "use_global_cursor": False,
                            "lookback_window": 0,
                            "state": {"updated": "2024-01-11T00:00:00.000+0000"},
                            "states": [{"partition": {}, "cursor": {"updated": "2024-01-11T00:00:00.000+0000"}}],
                        }
                    },
                },
            )
            .build()
        )
        # The parent request starts at the saved parent cursor: 2024-01-11T00:00:00Z is 1704931200000.
        http_mocker.get(
            JiraRequestBuilder.issues_endpoint(_DOMAIN)
            .with_fields("*all")
            .with_jql("updated >= 1704931200000 ORDER BY updated asc")
            .with_expand("renderedFields,transitions,changelog")
            .with_max_results(50)
            .build(),
            JiraJqlResponseBuilder()
            .with_records([_issue("10001", updated="2024-01-15T00:00:00.000+0000")])
            .with_pagination(start_at=0, max_results=50, total=1, is_last=True)
            .build(),
        )
        http_mocker.post(
            _bulk_request(["10001"]),
            # The endpoint returns all entries of the issue, and the stream emits them all, as before.
            JiraChangelogBulkResponseBuilder()
            .with_issue("10001", [_changelog("100003", _JAN_14_MS), _changelog("100001", _JAN_10_MS)])
            .build(),
        )

        source = get_source(config=config, state=state)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.incremental).build()
        output = read(source, config=config, catalog=catalog, state=state)

        assert sorted(record.record.data["id"] for record in output.records) == ["100001", "100003"]
        final_state = output.most_recent_state.stream_state.__dict__
        assert final_state["use_global_cursor"] is True
        assert "states" not in final_state
        assert final_state["state"] == {"updated": "2024-01-14T00:00:00+0000"}
        # The parent cursor moves to the `updated` value of the issue that the sync read.
        parent_cursor = final_state["parent_state"]["issues"]["state"]["updated"]
        assert parent_cursor.startswith("2024-01-15T00:00:00")

    @HttpMocker()
    def test_empty_parent_issues_send_no_changelog_request(self, http_mocker: HttpMocker):
        """Without parent issues the stream sends no bulk request (HttpMocker fails on a request with no mock)."""
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        _mock_issues(http_mocker, [])

        source = get_source(config=config)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.full_refresh).build()
        output = read(source, config=config, catalog=catalog)

        assert len(output.records) == 0
        assert not output.errors
        assert not any(log.log.level == "ERROR" for log in output.logs)

    @HttpMocker()
    def test_issue_with_no_changelogs(self, http_mocker: HttpMocker):
        """The endpoint leaves out an issue that has no changelog entries."""
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        _mock_issues(http_mocker, [_issue("10001")])
        http_mocker.post(_bulk_request(["10001"]), JiraChangelogBulkResponseBuilder().build())

        source = get_source(config=config)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.full_refresh).build()
        output = read(source, config=config, catalog=catalog)

        assert len(output.records) == 0
        assert not output.errors
        assert not any(log.log.level == "ERROR" for log in output.logs)

    @HttpMocker()
    def test_http_400_fails_the_sync(self, http_mocker: HttpMocker):
        """One ignored 400 would drop the changelogs of up to 1000 issues, so the stream does not ignore it."""
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        _mock_issues(http_mocker, [_issue("10001")])
        http_mocker.post(
            _bulk_request(["10001"]),
            JiraChangelogBulkResponseBuilder().with_status_code(400).build(),
        )

        source = get_source(config=config)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.full_refresh).build()
        output = read(source, config=config, catalog=catalog, expecting_exception=True)

        assert len(output.records) == 0
        assert output.errors

    @HttpMocker()
    def test_issue_that_changes_during_the_sync_is_read_again(self, http_mocker: HttpMocker):
        """
        Jira sorts the issues by `updated`, so an issue that changes after its group was read comes again later.
        The stream must read it again, because the parent cursor moves past the new `updated` value.
        """
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        issue_ids = [str(20000 + index) for index in range(1001)]
        issues = [_issue(issue_id) for issue_id in issue_ids[:1000]]
        issues += [_issue(issue_ids[0], "2024-01-16T00:00:00.000+0000"), _issue(issue_ids[1000], "2024-01-17T00:00:00.000+0000")]
        _mock_issues(http_mocker, issues)
        http_mocker.post(
            _bulk_request(issue_ids[:1000]),
            JiraChangelogBulkResponseBuilder().with_issue(issue_ids[0], [_changelog("1", _JAN_10_MS)]).build(),
        )
        http_mocker.post(
            _bulk_request([issue_ids[0], issue_ids[1000]]),
            JiraChangelogBulkResponseBuilder().with_issue(issue_ids[0], [_changelog("1", _JAN_10_MS), _changelog("2", _JAN_14_MS)]).build(),
        )

        source = get_source(config=config)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.full_refresh).build()
        output = read(source, config=config, catalog=catalog)

        assert not output.errors
        assert {record.record.data["id"] for record in output.records} == {"1", "2"}

    @HttpMocker()
    def test_issue_that_comes_two_times_in_one_group_is_requested_one_time(self, http_mocker: HttpMocker):
        """The API docs do not say how Jira answers a repeated ID, so the request contains each ID one time."""
        config = ConfigBuilder().with_domain(_DOMAIN).build()
        _mock_issues(http_mocker, [_issue("10001"), _issue("10002"), _issue("10001", "2024-01-16T00:00:00.000+0000")])
        http_mocker.post(
            _bulk_request(["10001", "10002"]),
            JiraChangelogBulkResponseBuilder()
            .with_issue("10001", [_changelog("1", _JAN_10_MS)])
            .with_issue("10002", [_changelog("2", _JAN_12_MS)])
            .build(),
        )

        source = get_source(config=config)
        catalog = CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.full_refresh).build()
        output = read(source, config=config, catalog=catalog)

        assert not output.errors
        assert _fields_by_record(output) == [("10001", "1", ["status"]), ("10002", "2", ["status"])]
