# Copyright (c) 2024 Airbyte, Inc., all rights reserved.

from datetime import datetime, timezone
from typing import Any, Dict, List, Optional
from unittest import TestCase

import freezegun
from conftest import get_source

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.state_builder import StateBuilder
from mock_server.config import ConfigBuilder
from mock_server.request_builder import JiraRequestBuilder
from mock_server.response_builder import JiraErrorResponseBuilder, JiraSimpleResponseBuilder


_NOW = datetime.now(timezone.utc)
_STREAM_NAME = "issue_worklogs"
_PARENT_STREAM_NAME = "updated_worklog_ids"
_DOMAIN = "airbyteio.atlassian.net"

_START_DATE = "2024-01-01T00:00:00Z"
_START_MS = 1704067200000
# 2024-01-10T00:00:00.000Z, 2024-01-12T00:00:00.000Z and 2024-01-14T00:00:00.123Z as epoch milliseconds
_JAN_10_MS = 1704844800000
_JAN_12_MS = 1705017600000
_JAN_14_MS = 1705190400123
_JAN_10 = "2024-01-10T00:00:00.000+0000"
_JAN_12 = "2024-01-12T00:00:00.000+0000"
_JAN_14 = "2024-01-14T00:00:00.123+0000"


def _config() -> ConfigBuilder:
    return ConfigBuilder().with_domain(_DOMAIN).with_start_date_str(_START_DATE)


def _worklog(worklog_id: int, issue_id: str, updated: str) -> Dict[str, Any]:
    return {
        "id": str(worklog_id),
        "issueId": issue_id,
        "self": f"https://{_DOMAIN}/rest/api/3/issue/{issue_id}/worklog/{worklog_id}",
        "author": {"accountId": "user1", "displayName": "User One", "active": True},
        "timeSpent": "2h",
        "timeSpentSeconds": 7200,
        "started": updated,
        "created": updated,
        "updated": updated,
    }


def _updated_request(since: int) -> HttpRequest:
    return JiraRequestBuilder.updated_worklog_ids_endpoint(_DOMAIN).with_query_param("since", str(since)).build()


def _updated_response(since: int, values: List[List[int]], until: Optional[int] = None, last_page: bool = True) -> HttpResponse:
    """`values` holds one [worklogId, updatedTime] pair per worklog, from the oldest to the newest."""
    if until is None:
        until = values[-1][1] if values else since
    body = {
        "values": [{"worklogId": worklog_id, "updatedTime": updated_time, "properties": []} for worklog_id, updated_time in values],
        "since": since,
        "until": until,
        "self": f"https://{_DOMAIN}/rest/api/3/worklog/updated?since={since}",
        "lastPage": last_page,
    }
    if not last_page:
        body["nextPage"] = f"https://{_DOMAIN}/rest/api/3/worklog/updated?since={until}"
    return JiraSimpleResponseBuilder().with_body(body).build()


def _list_request(worklog_ids: List[int]) -> HttpRequest:
    return JiraRequestBuilder.issue_worklogs_endpoint(_DOMAIN).with_body({"ids": worklog_ids}).build()


def _list_response(worklogs: List[Dict[str, Any]]) -> HttpResponse:
    return JiraSimpleResponseBuilder().with_body(worklogs).build()


def _projects_request(issue_ids: List[str]) -> HttpRequest:
    return JiraRequestBuilder.issue_bulkfetch_endpoint(_DOMAIN).with_body({"issueIdsOrKeys": issue_ids, "fields": ["project"]}).build()


def _projects_response(project_key_by_issue_id: Dict[str, str]) -> HttpResponse:
    issues = [
        {"id": issue_id, "key": f"{project_key}-{issue_id}", "fields": {"project": {"id": "1", "key": project_key}}}
        for issue_id, project_key in project_key_by_issue_id.items()
    ]
    return JiraSimpleResponseBuilder().with_body({"issues": issues, "issueErrors": []}).build()


def _bad_request() -> HttpResponse:
    return JiraErrorResponseBuilder().with_error_messages(["Bad request"]).with_status_code(400).build()


def _read(
    config: Dict[str, Any], sync_mode: SyncMode = SyncMode.full_refresh, state: Optional[Any] = None, expecting_exception: bool = False
):
    catalog = CatalogBuilder().with_stream(_STREAM_NAME, sync_mode).build()
    source = get_source(config=config, state=state)
    return read(source, config=config, catalog=catalog, state=state, expecting_exception=expecting_exception)


def _bulk_state(parent_cursor: int, cursor: str = _JAN_10) -> Any:
    return (
        StateBuilder()
        .with_stream_state(
            _STREAM_NAME,
            {
                "use_global_cursor": True,
                "state": {"updated": cursor},
                "lookback_window": 0,
                "parent_state": {_PARENT_STREAM_NAME: {"updatedTime": str(parent_cursor)}},
            },
        )
        .build()
    )


def _parent_cursor(stream_state: Dict[str, Any]) -> int:
    """The CDK writes the parent cursor as a string or as an integer, which depends on its version."""
    parent_state = stream_state["parent_state"]
    assert list(parent_state) == [_PARENT_STREAM_NAME]
    assert list(parent_state[_PARENT_STREAM_NAME]) == ["updatedTime"]
    return int(parent_state[_PARENT_STREAM_NAME]["updatedTime"])


@freezegun.freeze_time(_NOW.isoformat())
class TestIssueWorklogsStream(TestCase):
    """
    Tests for the Jira 'issue_worklogs' stream.

    The parent is a hidden stream on GET /rest/api/3/worklog/updated, which returns the IDs of the worklogs that
    changed after `since`. A GroupingPartitionRouter sends the IDs in groups of 1000 to POST /rest/api/3/worklog/list.
    When the config has `projects`, a record filter sends one POST /rest/api/3/issue/bulkfetch request per page.
    Cursor field: updated, kept as one global cursor. The parent cursor is `updatedTime` in epoch milliseconds.
    """

    @HttpMocker()
    def test_full_refresh_reads_all_updated_worklogs_with_one_request(self, http_mocker: HttpMocker):
        """Three worklog IDs go into one request. Without `projects`, the stream sends no project request."""
        http_mocker.get(
            _updated_request(_START_MS),
            _updated_response(_START_MS, [[100001, _JAN_10_MS], [100002, _JAN_12_MS], [200001, _JAN_14_MS]]),
        )
        http_mocker.post(
            _list_request([100001, 100002, 200001]),
            _list_response([_worklog(100001, "10001", _JAN_10), _worklog(100002, "10001", _JAN_12), _worklog(200001, "10002", _JAN_14)]),
        )

        output = _read(_config().build())

        records = {record.record.data["id"]: record.record.data for record in output.records}
        assert len(output.records) == 3
        assert {worklog_id: record["issueId"] for worklog_id, record in records.items()} == {
            "100001": "10001",
            "100002": "10001",
            "200001": "10002",
        }
        assert records["200001"]["updated"] == _JAN_14
        assert records["100001"]["timeSpentSeconds"] == 7200
        assert not any(log.log.level == "ERROR" for log in output.logs)

    @HttpMocker()
    def test_sends_one_request_per_1000_worklog_ids(self, http_mocker: HttpMocker):
        """1001 worklog IDs give two requests: one with 1000 IDs and one with the last ID."""
        worklog_ids = [20000 + index for index in range(1001)]
        http_mocker.get(
            _updated_request(_START_MS),
            _updated_response(_START_MS, [[worklog_id, _JAN_10_MS + index] for index, worklog_id in enumerate(worklog_ids)]),
        )
        http_mocker.post(_list_request(worklog_ids[:1000]), _list_response([_worklog(worklog_ids[0], "10001", _JAN_10)]))
        http_mocker.post(_list_request(worklog_ids[1000:]), _list_response([_worklog(worklog_ids[1000], "10002", _JAN_12)]))

        output = _read(_config().build())

        assert sorted((record.record.data["id"], record.record.data["issueId"]) for record in output.records) == [
            (str(worklog_ids[0]), "10001"),
            (str(worklog_ids[1000]), "10002"),
        ]

    @HttpMocker()
    def test_parent_pagination_starts_the_next_page_at_until(self, http_mocker: HttpMocker):
        """
        While `lastPage` is false, the next request sends `until` as `since`. `since` includes equal values, so the
        next page repeats the last ID. The request contains that ID one time.
        """
        http_mocker.get(
            _updated_request(_START_MS),
            _updated_response(_START_MS, [[100001, _JAN_10_MS], [100002, _JAN_12_MS]], last_page=False),
        )
        http_mocker.get(
            _updated_request(_JAN_12_MS),
            _updated_response(_JAN_12_MS, [[100002, _JAN_12_MS], [100003, _JAN_14_MS]]),
        )
        http_mocker.post(
            _list_request([100001, 100002, 100003]),
            _list_response([_worklog(100001, "10001", _JAN_10), _worklog(100002, "10001", _JAN_12), _worklog(100003, "10002", _JAN_14)]),
        )

        output = _read(_config().build())

        assert sorted(record.record.data["id"] for record in output.records) == ["100001", "100002", "100003"]

    @HttpMocker()
    def test_worklogs_at_a_page_boundary_are_emitted_one_time(self, http_mocker: HttpMocker):
        """
        The first page is full, and its last 3 worklogs have one `updatedTime`. The second page repeats them, after
        the router sent the first group. The second group does not contain them.
        """
        ids = [20000 + index for index in range(1002)]
        first_page = [[i, _JAN_10_MS] for i in ids[:997]] + [[i, _JAN_12_MS] for i in ids[997:1000]]
        second_page = [[i, _JAN_12_MS] for i in ids[997:1000]] + [[i, _JAN_14_MS] for i in ids[1000:]]
        http_mocker.get(_updated_request(_START_MS), _updated_response(_START_MS, first_page, last_page=False))
        http_mocker.get(_updated_request(_JAN_12_MS), _updated_response(_JAN_12_MS, second_page))
        http_mocker.post(_list_request(ids[:1000]), _list_response([_worklog(i, "10001", _JAN_12) for i in ids[997:1000]]))
        http_mocker.post(_list_request(ids[1000:]), _list_response([_worklog(i, "10002", _JAN_14) for i in ids[1000:]]))

        output = _read(_config().build())

        assert not output.errors
        assert sorted(record.record.data["id"] for record in output.records) == [str(i) for i in ids[997:]]

    @HttpMocker()
    def test_two_versions_of_a_worklog_in_one_group_are_requested_one_time(self, http_mocker: HttpMocker):
        """The API docs say that `ids` has unique items, so the request contains the ID of a changed worklog one time."""
        http_mocker.get(
            _updated_request(_START_MS),
            _updated_response(_START_MS, [[100001, _JAN_10_MS], [100002, _JAN_12_MS], [100001, _JAN_14_MS]]),
        )
        http_mocker.post(
            _list_request([100001, 100002]),
            _list_response([_worklog(100001, "10001", _JAN_14), _worklog(100002, "10001", _JAN_12)]),
        )

        output = _read(_config().build())

        assert not output.errors
        assert sorted(record.record.data["id"] for record in output.records) == ["100001", "100002"]

    @HttpMocker()
    def test_page_with_until_equal_to_since_fails_the_sync(self, http_mocker: HttpMocker):
        """
        More than 1000 worklogs have one `updatedTime`: the second page is full, its `until` is equal to the `since`
        of its request and `lastPage` is false. The next request would be the same request, so the stream fails. The
        parent cursor does not move past the worklogs that the stream did not read.
        """
        worklog_ids = [20000 + index for index in range(1000)]
        http_mocker.get(
            _updated_request(_JAN_10_MS), _updated_response(_JAN_10_MS, [[100001, _JAN_10_MS], [20000, _JAN_12_MS]], last_page=False)
        )
        full_page_request = _updated_request(_JAN_12_MS)
        http_mocker.get(
            full_page_request,
            _updated_response(_JAN_12_MS, [[worklog_id, _JAN_12_MS] for worklog_id in worklog_ids], last_page=False),
        )

        output = _read(_config().build(), sync_mode=SyncMode.incremental, state=_bulk_state(_JAN_10_MS), expecting_exception=True)

        assert any("does not move forward in time" in error.trace.error.message for error in output.errors)
        http_mocker.assert_number_of_calls(full_page_request, 1)
        assert len(output.records) == 0
        assert _parent_cursor(output.most_recent_state.stream_state.__dict__) == _JAN_10_MS

    @HttpMocker()
    def test_empty_page_that_is_not_the_last_fails_the_sync(self, http_mocker: HttpMocker):
        """An empty first page with `lastPage` false also has `until` equal to `since`."""
        http_mocker.get(_updated_request(_START_MS), _updated_response(_START_MS, [], last_page=False))

        output = _read(_config().build(), expecting_exception=True)

        assert len(output.records) == 0
        assert any("does not move forward in time" in error.trace.error.message for error in output.errors)

    @HttpMocker()
    def test_projects_filter_keeps_worklogs_of_configured_projects(self, http_mocker: HttpMocker):
        """
        With `projects`, one request reads the project of each issue on the page. The stream drops the worklogs of
        an issue in a different project and of an issue that the response does not contain.
        """
        http_mocker.get(
            _updated_request(_START_MS),
            _updated_response(_START_MS, [[100001, _JAN_10_MS], [100002, _JAN_10_MS + 1], [200001, _JAN_12_MS], [300001, _JAN_14_MS]]),
        )
        http_mocker.post(
            _list_request([100001, 100002, 200001, 300001]),
            _list_response(
                [
                    _worklog(100001, "10001", _JAN_10),
                    _worklog(100002, "10001", _JAN_10),
                    _worklog(200001, "10002", _JAN_12),
                    _worklog(300001, "10003", _JAN_14),
                ]
            ),
        )
        http_mocker.post(_projects_request(["10001", "10002", "10003"]), _projects_response({"10001": "PROJ1", "10002": "OTHER"}))

        output = _read(_config().with_projects(["PROJ1"]).build())

        assert sorted((record.record.data["id"], record.record.data["issueId"]) for record in output.records) == [
            ("100001", "10001"),
            ("100002", "10001"),
        ]

    @HttpMocker()
    def test_incremental_sync_migrates_per_issue_state(self, http_mocker: HttpMocker):
        """
        A state of the per-issue stream starts the parent at the old global cursor minus `lookback_window`.
        The new state has one global cursor, no per-issue entries and the cursor of the new parent.
        """
        state = (
            StateBuilder()
            .with_stream_state(
                _STREAM_NAME,
                {
                    "use_global_cursor": False,
                    "state": {"updated": "2024-01-10T00:00:00+0000"},
                    "lookback_window": 60,
                    "states": [
                        {"partition": {"issue_id": "10001", "parent_slice": {}}, "cursor": {"updated": "2024-01-10T00:00:00+0000"}},
                        {"partition": {"issue_id": "10002", "parent_slice": {}}, "cursor": {"updated": "2024-01-05T00:00:00+0000"}},
                    ],
                    "parent_state": {
                        "issues": {
                            "use_global_cursor": False,
                            "lookback_window": 2,
                            "state": {"updated": "2024-01-11T00:00:00+0000"},
                            "states": [{"partition": {}, "cursor": {"updated": "2024-01-11T00:00:00+0000"}}],
                        }
                    },
                },
            )
            .build()
        )
        migrated_since = _JAN_10_MS - 60_000
        http_mocker.get(_updated_request(migrated_since), _updated_response(migrated_since, [[100002, _JAN_12_MS], [200001, _JAN_14_MS]]))
        http_mocker.post(
            _list_request([100002, 200001]),
            _list_response([_worklog(100002, "10001", _JAN_12), _worklog(200001, "10002", _JAN_14)]),
        )

        output = _read(_config().build(), sync_mode=SyncMode.incremental, state=state)

        assert sorted(record.record.data["id"] for record in output.records) == ["100002", "200001"]
        final_state = output.most_recent_state.stream_state.__dict__
        assert final_state["use_global_cursor"] is True
        assert "states" not in final_state
        assert final_state["state"]["updated"].startswith("2024-01-14T00:00:00")
        assert _parent_cursor(final_state) == _JAN_14_MS

    @HttpMocker()
    def test_state_keeps_the_newest_updated_time_and_the_next_sync_starts_there(self, http_mocker: HttpMocker):
        """
        `worklog/updated` does not return the worklogs that changed in the minute before the request. The parent
        cursor is the newest `updatedTime` that the stream read, not the time of the request and not `until`.
        The next sync sends that value as `since`, so it reads a worklog that the first sync did not get.
        """
        request_time_ms = int(_NOW.timestamp() * 1000)
        http_mocker.get(
            _updated_request(_START_MS),
            _updated_response(_START_MS, [[100001, _JAN_10_MS], [100002, _JAN_12_MS]], until=request_time_ms),
        )
        http_mocker.post(
            _list_request([100001, 100002]), _list_response([_worklog(100001, "10001", _JAN_10), _worklog(100002, "10001", _JAN_12)])
        )

        first_output = _read(_config().build(), sync_mode=SyncMode.incremental)

        first_state = first_output.most_recent_state.stream_state.__dict__
        assert _parent_cursor(first_state) == _JAN_12_MS

        http_mocker.get(_updated_request(_JAN_12_MS), _updated_response(_JAN_12_MS, [[100002, _JAN_12_MS], [100003, _JAN_12_MS + 30_000]]))
        http_mocker.post(
            _list_request([100002, 100003]),
            _list_response([_worklog(100002, "10001", _JAN_12), _worklog(100003, "10001", "2024-01-12T00:00:30.000+0000")]),
        )
        state = StateBuilder().with_stream_state(_STREAM_NAME, first_state).build()

        second_output = _read(_config().build(), sync_mode=SyncMode.incremental, state=state)

        assert sorted(record.record.data["id"] for record in second_output.records) == ["100002", "100003"]
        second_state = second_output.most_recent_state.stream_state.__dict__
        assert _parent_cursor(second_state) == _JAN_12_MS + 30_000

    @HttpMocker()
    def test_lookback_window_minutes_moves_since_back(self, http_mocker: HttpMocker):
        """`lookback_window_minutes` from the config moves the start of the parent back from its cursor."""
        since = _JAN_12_MS - 10 * 60_000
        http_mocker.get(_updated_request(since), _updated_response(since, [[100002, _JAN_12_MS]]))
        http_mocker.post(_list_request([100002]), _list_response([_worklog(100002, "10001", _JAN_12)]))

        output = _read(_config().with_lookback_window_minutes(10).build(), sync_mode=SyncMode.incremental, state=_bulk_state(_JAN_12_MS))

        assert [record.record.data["id"] for record in output.records] == ["100002"]

    @HttpMocker()
    def test_no_updated_worklogs_send_no_worklog_request(self, http_mocker: HttpMocker):
        """Without updated worklog IDs, the stream sends no request to worklog/list and keeps the parent cursor."""
        http_mocker.get(_updated_request(_JAN_12_MS), _updated_response(_JAN_12_MS, []))

        output = _read(_config().build(), sync_mode=SyncMode.incremental, state=_bulk_state(_JAN_12_MS))

        assert len(output.records) == 0
        assert not any(log.log.level == "ERROR" for log in output.logs)
        assert _parent_cursor(output.most_recent_state.stream_state.__dict__) == _JAN_12_MS

    @HttpMocker()
    def test_deleted_worklog_gives_no_record(self, http_mocker: HttpMocker):
        """worklog/list leaves out an ID that no longer exists. The stream emits the worklogs that the response has."""
        http_mocker.get(_updated_request(_START_MS), _updated_response(_START_MS, [[100001, _JAN_10_MS], [100002, _JAN_12_MS]]))
        http_mocker.post(_list_request([100001, 100002]), _list_response([_worklog(100002, "10001", _JAN_12)]))

        output = _read(_config().build())

        assert [record.record.data["id"] for record in output.records] == ["100002"]
        assert not any(log.log.level == "ERROR" for log in output.logs)

    @HttpMocker()
    def test_http_400_on_updated_worklog_ids_fails_the_sync(self, http_mocker: HttpMocker):
        """The shared error handler ignores 400. The parent stream does not use it."""
        http_mocker.get(_updated_request(_START_MS), _bad_request())

        output = _read(_config().build(), expecting_exception=True)

        assert len(output.records) == 0
        assert len(output.errors) > 0

    @HttpMocker()
    def test_http_400_on_worklog_list_fails_the_sync(self, http_mocker: HttpMocker):
        """One ignored 400 would drop up to 1000 worklogs, so the stream fails."""
        http_mocker.get(_updated_request(_START_MS), _updated_response(_START_MS, [[100001, _JAN_10_MS]]))
        http_mocker.post(_list_request([100001]), _bad_request())

        output = _read(_config().build(), expecting_exception=True)

        assert len(output.records) == 0
        assert len(output.errors) > 0

    @HttpMocker()
    def test_issue_errors_on_project_request_fail_the_sync(self, http_mocker: HttpMocker):
        """
        Jira puts an issue in `issueErrors` when an error prevents its read. The stream fails, so that
        the cursor does not move past the worklogs of that issue.
        """
        http_mocker.get(_updated_request(_START_MS), _updated_response(_START_MS, [[100001, _JAN_10_MS], [100002, _JAN_10_MS]]))
        http_mocker.post(
            _list_request([100001, 100002]),
            _list_response([_worklog(100001, "10001", _JAN_10), _worklog(100002, "10002", _JAN_10)]),
        )
        http_mocker.post(
            _projects_request(["10001", "10002"]),
            JiraSimpleResponseBuilder()
            .with_body(
                {
                    "issues": [{"id": "10001", "key": "PROJ1-1", "fields": {"project": {"id": "1", "key": "PROJ1"}}}],
                    "issueErrors": [{"id": "10002", "errorMessage": "Timeout"}],
                }
            )
            .build(),
        )

        output = _read(_config().with_projects(["PROJ1"]).build(), sync_mode=SyncMode.incremental, expecting_exception=True)

        assert len(output.records) == 0
        assert len(output.errors) > 0
        assert not any(
            message.state.stream.stream_state.__dict__.get("parent_state") for message in output.state_messages
        ), "the parent cursor must not move past worklogs that the stream did not emit"

    @HttpMocker()
    def test_http_400_on_project_request_fails_the_sync(self, http_mocker: HttpMocker):
        """An ignored 400 on the project request would drop each worklog of the page, so the stream fails."""
        http_mocker.get(_updated_request(_START_MS), _updated_response(_START_MS, [[100001, _JAN_10_MS]]))
        http_mocker.post(_list_request([100001]), _list_response([_worklog(100001, "10001", _JAN_10)]))
        http_mocker.post(_projects_request(["10001"]), _bad_request())

        output = _read(_config().with_projects(["PROJ1"]).build(), expecting_exception=True)

        assert len(output.records) == 0
        assert len(output.errors) > 0

    @HttpMocker()
    def test_worklog_that_changes_during_the_sync_is_read_again(self, http_mocker: HttpMocker):
        """
        `worklog/updated` sorts by `updatedTime`, so a worklog that changes after its group was read comes again later.
        The stream must read it again, because the parent cursor moves past the new `updatedTime`.
        """
        worklog_ids = [20000 + index for index in range(1001)]
        first, last = worklog_ids[0], worklog_ids[1000]
        values = [[worklog_id, _JAN_10_MS] for worklog_id in worklog_ids[:1000]] + [[first, _JAN_12_MS], [last, _JAN_14_MS]]
        http_mocker.get(_updated_request(_START_MS), _updated_response(_START_MS, values))
        http_mocker.post(_list_request(worklog_ids[:1000]), _list_response([_worklog(first, "10001", _JAN_10)]))
        http_mocker.post(
            _list_request([first, last]),
            _list_response([_worklog(first, "10001", _JAN_12), _worklog(last, "10002", _JAN_14)]),
        )

        output = _read(_config().build())

        assert not output.errors
        assert sorted((record.record.data["id"], record.record.data["updated"]) for record in output.records) == [
            (str(first), _JAN_10),
            (str(first), _JAN_12),
            (str(last), _JAN_14),
        ]
