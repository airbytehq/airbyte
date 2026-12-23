# Copyright (c) 2024 Airbyte, Inc., all rights reserved.

import json
from unittest.mock import MagicMock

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


@pytest.mark.parametrize(
    "json_response, expected_output",
    [
        pytest.param(
            {
                "issueChangeLogs": [
                    {
                        "issueId": "10001",
                        "changeHistories": [
                            {"id": "2", "created": 1738084154129, "items": [{"field": "status"}]},
                            {"id": "1", "created": 0, "items": []},
                        ],
                    },
                    {"issueId": "10002", "changeHistories": [{"id": "3", "created": 1705190400007}]},
                ],
            },
            [
                {"id": "2", "created": "2025-01-28T17:09:14.129+0000", "items": [{"field": "status"}], "issueId": "10001"},
                {"id": "1", "created": "1970-01-01T00:00:00.000+0000", "items": [], "issueId": "10001"},
                {"id": "3", "created": "2024-01-14T00:00:00.007+0000", "issueId": "10002"},
            ],
            id="epoch_milliseconds_become_utc_strings",
        ),
        pytest.param(
            {"issueChangeLogs": [{"issueId": "10001", "changeHistories": [{"id": "1", "created": "2021-01-25T11:08:44.542-0800"}]}]},
            [{"id": "1", "created": "2021-01-25T11:08:44.542-0800", "issueId": "10001"}],
            id="string_created_stays_unchanged",
        ),
        pytest.param(
            {
                "issueChangeLogs": [
                    {"issueId": "10001", "changeHistories": [{"id": "1", "created": None}, {"id": "2"}, {"id": "3", "created": True}]}
                ]
            },
            [
                {"id": "1", "created": None, "issueId": "10001"},
                {"id": "2", "issueId": "10001"},
                {"id": "3", "created": True, "issueId": "10001"},
            ],
            id="non_integer_created_stays_unchanged",
        ),
        pytest.param(
            {
                "issueChangeLogs": [
                    {"issueId": "10001"},
                    {"issueId": "10002", "changeHistories": None},
                    {"issueId": "10003", "changeHistories": []},
                ]
            },
            [],
            id="issues_without_entries_give_no_records",
        ),
        pytest.param({"issueChangeLogs": []}, [], id="empty_response"),
        pytest.param(
            {
                "issueChangeLogs": [
                    {"issueId": "10001", "changeHistories": [{"id": "1", "items": [{"field": "status"}]}]},
                    {"issueId": "10001", "changeHistories": [{"id": "1", "items": [{"field": "labels"}]}]},
                ]
            },
            [{"id": "1", "items": [{"field": "status"}, {"field": "labels"}], "issueId": "10001"}],
            id="two_parts_of_one_entry_in_one_page_give_one_record",
        ),
    ],
)
def test_issue_changelogs_extractor(json_response, expected_output, components_module):
    extractor = components_module.IssueChangelogsExtractor()

    response_mock = MagicMock(spec=requests.Response)
    response_mock.json.return_value = json_response
    response_mock.content = json.dumps(json_response).encode("utf-8")
    response_mock.text = json.dumps(json_response)
    response_mock.status_code = 200
    response_mock.request = MagicMock(body=b'{"issueIdsOrKeys": ["10001"], "maxResults": 10000}')

    assert list(extractor.extract_records(response_mock)) == expected_output


def test_issue_changelogs_extractor_reads_the_first_page_again(components_module):
    """A second read of page 1 must not join its entries with the entries held from the first read."""
    extractor = components_module.IssueChangelogsExtractor()

    def extract(request_token, response_token, field):
        json_response = {"issueChangeLogs": [{"issueId": "10001", "changeHistories": [{"id": "1", "items": [{"field": field}]}]}]}
        response_mock = MagicMock(spec=requests.Response, status_code=200)
        response_mock.json.return_value = {**json_response, "nextPageToken": response_token}
        response_mock.content = json.dumps(response_mock.json.return_value).encode("utf-8")
        response_mock.request = MagicMock(body=json.dumps({"issueIdsOrKeys": ["10001"], "nextPageToken": request_token}))
        return list(extractor.extract_records(response_mock))

    assert extract(None, "page-2-token", "status") == []
    assert extract(None, "page-2-token", "status") == []
    assert extract("page-2-token", None, "labels") == [{"id": "1", "items": [{"field": "status"}, {"field": "labels"}], "issueId": "10001"}]


def test_issue_changelogs_extractor_joins_an_entry_across_an_empty_page(components_module):
    """An empty page with a token must not release the held entries, because the next page can have their other `items`."""
    extractor = components_module.IssueChangelogsExtractor()

    def extract(request_token, response_token, change_histories):
        json_response = {"issueChangeLogs": [{"issueId": "10001", "changeHistories": change_histories}], "nextPageToken": response_token}
        response_mock = MagicMock(spec=requests.Response, status_code=200)
        response_mock.json.return_value = json_response
        response_mock.content = json.dumps(json_response).encode("utf-8")
        response_mock.request = MagicMock(body=json.dumps({"issueIdsOrKeys": ["10001"], "nextPageToken": request_token}))
        return list(extractor.extract_records(response_mock))

    assert extract(None, "page-2-token", [{"id": "1", "items": [{"field": "status"}]}]) == []
    assert extract("page-2-token", "page-3-token", []) == []
    assert extract("page-3-token", None, [{"id": "1", "items": [{"field": "labels"}]}]) == [
        {"id": "1", "items": [{"field": "status"}, {"field": "labels"}], "issueId": "10001"}
    ]
    assert extractor._held_pages == {}


def test_issue_changelogs_extractor_fails_without_the_held_page(components_module):
    """A page that is not page 1 needs the held entries of the page before it. Without them, the sync would skip those entries."""
    extractor = components_module.IssueChangelogsExtractor()

    def extract(issue_id, request_token, response_token):
        response_mock = MagicMock(spec=requests.Response, status_code=200)
        response_mock.json.return_value = {
            "issueChangeLogs": [{"issueId": issue_id, "changeHistories": [{"id": "1", "items": []}]}],
            "nextPageToken": response_token,
        }
        response_mock.request = MagicMock(body=json.dumps({"issueIdsOrKeys": [issue_id], "nextPageToken": request_token}))
        return list(extractor.extract_records(response_mock))

    # The extractor holds a page for the same token, but it is the page of another group.
    assert extract("10002", None, "page-2-token") == []
    with pytest.raises(AirbyteTracedException) as error:
        extract("10001", "page-2-token", None)

    assert error.value.failure_type == FailureType.system_error
    assert "lost a part of the issue changelogs" in error.value.message


def test_issue_changelogs_extractor_parses_a_page_one_time(components_module):
    """A page has up to 10000 rows, so a second parse costs time and memory."""
    response_mock = MagicMock(spec=requests.Response, status_code=200)
    response_mock.json.return_value = {"issueChangeLogs": [], "nextPageToken": "page-2-token"}
    response_mock.request = MagicMock(body=b'{"issueIdsOrKeys": ["10001"]}')

    assert list(components_module.IssueChangelogsExtractor().extract_records(response_mock)) == []
    response_mock.json.assert_called_once()


_PARENT_STATE = {"issues": {"updated": "2024-01-11T00:00:00+0000"}}
_GLOBAL_STATE = {"updated": "2024-01-10T00:00:00+0000"}
_PER_ISSUE_STATES = [{"partition": {"issue_id": "10001"}, "cursor": {"updated": "2024-01-10T00:00:00+0000"}}]


@pytest.mark.parametrize(
    "stream_state, expected_should_migrate, expected_state",
    [
        pytest.param(
            {
                "use_global_cursor": False,
                "states": _PER_ISSUE_STATES,
                "state": _GLOBAL_STATE,
                "parent_state": _PARENT_STATE,
                "lookback_window": 7,
            },
            True,
            {"use_global_cursor": True, "state": _GLOBAL_STATE, "parent_state": _PARENT_STATE, "lookback_window": 7},
            id="per_issue_state_keeps_global_and_parent_cursors",
        ),
        pytest.param(
            {"use_global_cursor": False, "states": _PER_ISSUE_STATES, "parent_state": _PARENT_STATE},
            True,
            {"use_global_cursor": True, "parent_state": _PARENT_STATE},
            id="per_issue_state_without_global_cursor",
        ),
        pytest.param(
            {"state": _GLOBAL_STATE, "parent_state": _PARENT_STATE},
            True,
            {"use_global_cursor": True, "state": _GLOBAL_STATE, "parent_state": _PARENT_STATE},
            id="missing_flag_is_set",
        ),
        pytest.param(
            {"use_global_cursor": True, "state": _GLOBAL_STATE, "parent_state": _PARENT_STATE, "lookback_window": 7},
            False,
            {"use_global_cursor": True, "state": _GLOBAL_STATE, "parent_state": _PARENT_STATE, "lookback_window": 7},
            id="global_state_stays_unchanged",
        ),
        pytest.param(
            {"updated": "2024-01-10T00:00:00+0000"}, False, {"updated": "2024-01-10T00:00:00+0000"}, id="plain_cursor_state_stays_unchanged"
        ),
        pytest.param({}, False, {}, id="empty_state_stays_unchanged"),
    ],
)
def test_per_issue_to_global_state_migration(stream_state, expected_should_migrate, expected_state, components_module):
    migration = components_module.PerIssueToGlobalStateMigration()

    assert migration.should_migrate(stream_state) is expected_should_migrate
    assert migration.migrate(stream_state) == expected_state


def _worklog(worklog_id, issue_id):
    return {"id": worklog_id, "issueId": issue_id}


def _projects_response(project_key_by_issue_id):
    response = MagicMock(spec=requests.Response)
    response.json.return_value = {
        "issues": [{"id": issue_id, "fields": {"project": {"key": key}}} for issue_id, key in project_key_by_issue_id.items()],
        "issueErrors": [],
    }
    return response


@pytest.mark.parametrize(
    "config",
    [
        pytest.param({}, id="no_projects_key"),
        pytest.param({"projects": []}, id="empty_projects"),
        pytest.param({"projects": None}, id="null_projects"),
    ],
)
def test_worklog_project_filter_without_projects_keeps_all_and_sends_no_request(config, components_module):
    requester = MagicMock()
    record_filter = components_module.WorklogProjectFilter(config=config, parameters={}, requester=requester)
    worklogs = [_worklog("1", "10001"), _worklog("2", "10002")]

    assert list(record_filter.filter_records(iter(worklogs), stream_state={})) == worklogs
    requester.send_request.assert_not_called()


@pytest.mark.parametrize(
    "project_key_by_issue_id, expected_worklog_ids",
    [
        pytest.param({"10001": "PROJ1", "10002": "OTHER", "10003": "PROJ2"}, ["1", "2", "4"], id="keeps_issues_of_configured_projects"),
        pytest.param({"10001": "PROJ1"}, ["1", "2"], id="drops_issues_that_the_response_does_not_contain"),
        pytest.param({"10001": "proj1", "10002": "PROJ10"}, [], id="project_key_must_be_equal"),
        pytest.param({}, [], id="no_issue_in_response"),
    ],
)
def test_worklog_project_filter_keeps_worklogs_of_configured_projects(project_key_by_issue_id, expected_worklog_ids, components_module):
    requester = MagicMock()
    requester.send_request.return_value = _projects_response(project_key_by_issue_id)
    record_filter = components_module.WorklogProjectFilter(config={"projects": ["PROJ1", "PROJ2"]}, parameters={}, requester=requester)
    worklogs = [_worklog("1", "10001"), _worklog("2", "10001"), _worklog("3", "10002"), _worklog("4", "10003"), {"id": "5"}]

    kept = list(record_filter.filter_records(iter(worklogs), stream_state={}))

    assert [worklog["id"] for worklog in kept] == expected_worklog_ids
    # One request for the page, with each issue ID one time.
    requester.send_request.assert_called_once_with(request_body_json={"issueIdsOrKeys": ["10001", "10002", "10003"], "fields": ["project"]})


def test_worklog_project_filter_sends_at_most_1000_issue_ids_per_request(components_module):
    issue_ids = [str(10000 + index) for index in range(1001)]
    requester = MagicMock()
    requester.send_request.side_effect = [
        _projects_response({issue_id: "PROJ1" for issue_id in issue_ids[:1000]}),
        _projects_response({issue_ids[1000]: "PROJ1"}),
    ]
    record_filter = components_module.WorklogProjectFilter(config={"projects": ["PROJ1"]}, parameters={}, requester=requester)
    worklogs = [_worklog(str(index), issue_id) for index, issue_id in enumerate(issue_ids)]

    assert list(record_filter.filter_records(iter(worklogs), stream_state={})) == worklogs
    assert [len(call.kwargs["request_body_json"]["issueIdsOrKeys"]) for call in requester.send_request.call_args_list] == [1000, 1]


@pytest.mark.parametrize(
    "issue_errors, expected_reason",
    [
        pytest.param([{"id": "10002", "errorMessage": "Timeout"}], "Jira error: Timeout", id="one_issue_error_fails_the_sync"),
        pytest.param([], None, id="empty_issue_errors_list"),
        pytest.param(None, None, id="null_issue_errors"),
    ],
)
def test_worklog_project_filter_fails_when_jira_returns_issue_errors(issue_errors, expected_reason, components_module):
    response = _projects_response({"10001": "PROJ1"})
    response.json.return_value["issueErrors"] = issue_errors
    requester = MagicMock()
    requester.send_request.return_value = response
    record_filter = components_module.WorklogProjectFilter(config={"projects": ["PROJ1"]}, parameters={}, requester=requester)
    worklogs = [_worklog("1", "10001"), _worklog("2", "10002")]

    if expected_reason:
        with pytest.raises(AirbyteTracedException) as error:
            list(record_filter.filter_records(iter(worklogs), stream_state={}))
        assert error.value.failure_type == FailureType.transient_error
        assert "could not return the project" in error.value.message
        assert "Projects field" in error.value.message
        assert expected_reason in error.value.message
        assert str(issue_errors[0]) in error.value.internal_message
    else:
        assert [worklog["id"] for worklog in record_filter.filter_records(iter(worklogs), stream_state={})] == ["1"]


def test_worklog_project_filter_fails_without_a_response(components_module):
    requester = MagicMock()
    requester.send_request.return_value = None
    record_filter = components_module.WorklogProjectFilter(config={"projects": ["PROJ1"]}, parameters={}, requester=requester)

    with pytest.raises(ValueError, match="no response"):
        list(record_filter.filter_records(iter([_worklog("1", "10001")]), stream_state={}))


def test_worklog_project_filter_fails_without_a_requester(components_module):
    record_filter = components_module.WorklogProjectFilter(config={"projects": ["PROJ1"]}, parameters={})

    with pytest.raises(ValueError, match="requester"):
        list(record_filter.filter_records(iter([_worklog("1", "10001")]), stream_state={}))


def _updated_worklogs_page(body):
    response = requests.Response()
    response.status_code = 200
    response._content = json.dumps(body).encode()
    return response


@pytest.mark.parametrize(
    "body, expected_token",
    [
        pytest.param({"since": 1000, "until": 2000, "lastPage": False}, 2000, id="next_page_starts_at_until"),
        pytest.param({"since": 1000, "until": 2000, "lastPage": True}, None, id="last_page"),
        pytest.param({"since": 1000, "until": 1000, "lastPage": True}, None, id="last_page_without_changes"),
    ],
)
def test_updated_worklogs_pagination_returns_until(body, expected_token, components_module):
    strategy = components_module.UpdatedWorklogsPaginationStrategy()

    assert strategy.next_page_token(_updated_worklogs_page(body), 1000, None, None) == expected_token


@pytest.mark.parametrize(
    "body",
    [
        pytest.param({"since": 1000, "until": 1000, "lastPage": False}, id="until_equal_to_since"),
        pytest.param({"since": 1000, "until": 999, "lastPage": False}, id="until_before_since"),
        pytest.param({"since": 1000, "lastPage": False}, id="no_until"),
        pytest.param({"until": 1000, "lastPage": False}, id="no_since"),
    ],
)
def test_updated_worklogs_pagination_fails_when_the_page_does_not_advance(body, components_module):
    strategy = components_module.UpdatedWorklogsPaginationStrategy()

    with pytest.raises(AirbyteTracedException) as error:
        strategy.next_page_token(_updated_worklogs_page(body), 1000, None, None)

    assert error.value.failure_type == FailureType.system_error


_PER_ISSUE_STATES = [{"partition": {"issue_id": "10001", "parent_slice": {}}, "cursor": {"updated": "2024-01-10T00:00:00+0000"}}]
_ISSUES_PARENT_STATE = {"issues": {"use_global_cursor": False, "state": {"updated": "2024-01-11T00:00:00+0000"}, "states": []}}
# 2024-01-10T00:00:00Z as epoch milliseconds
_JAN_10_MS = 1704844800000


@pytest.mark.parametrize(
    "stream_state, should_migrate, expected_state",
    [
        pytest.param(
            {
                "use_global_cursor": False,
                "state": {"updated": "2024-01-10T00:00:00+0000"},
                "lookback_window": 60,
                "states": _PER_ISSUE_STATES,
                "parent_state": _ISSUES_PARENT_STATE,
            },
            True,
            {
                "use_global_cursor": True,
                "state": {"updated": "2024-01-10T00:00:00+0000"},
                "lookback_window": 60,
                "parent_state": {"updated_worklog_ids": {"updatedTime": str(_JAN_10_MS - 60_000)}},
            },
            id="per_issue_state_starts_at_global_cursor_minus_lookback_window",
        ),
        pytest.param(
            {"use_global_cursor": False, "state": {"updated": "2024-01-09T16:00:00.250-0800"}, "states": _PER_ISSUE_STATES},
            True,
            {
                "use_global_cursor": True,
                "state": {"updated": "2024-01-09T16:00:00.250-0800"},
                "parent_state": {"updated_worklog_ids": {"updatedTime": str(_JAN_10_MS + 250)}},
            },
            id="time_zone_offset_and_milliseconds_without_lookback_window",
        ),
        pytest.param(
            {"use_global_cursor": True, "state": {"updated": "2024-01-10T00:00:00+0000"}, "lookback_window": 1.5, "parent_state": {}},
            True,
            {
                "use_global_cursor": True,
                "state": {"updated": "2024-01-10T00:00:00+0000"},
                "lookback_window": 1.5,
                "parent_state": {"updated_worklog_ids": {"updatedTime": str(_JAN_10_MS - 1500)}},
            },
            id="global_state_without_the_new_parent",
        ),
        pytest.param(
            {"use_global_cursor": False, "state": {"updated": "1970-01-01T00:00:10+0000"}, "lookback_window": 60},
            True,
            {
                "use_global_cursor": True,
                "state": {"updated": "1970-01-01T00:00:10+0000"},
                "lookback_window": 60,
                "parent_state": {"updated_worklog_ids": {"updatedTime": "0"}},
            },
            id="parent_cursor_is_not_negative",
        ),
        pytest.param(
            {"use_global_cursor": False, "states": _PER_ISSUE_STATES, "parent_state": _ISSUES_PARENT_STATE},
            True,
            {},
            id="state_without_global_cursor_is_removed",
        ),
        pytest.param(
            {"use_global_cursor": False, "state": {"updated": "not a date"}, "states": _PER_ISSUE_STATES},
            True,
            {},
            id="state_with_a_cursor_that_is_not_a_date_is_removed",
        ),
        pytest.param({"updated": "2024-01-10T00:00:00+0000"}, True, {}, id="legacy_flat_state_is_removed"),
        pytest.param(
            {
                "use_global_cursor": True,
                "state": {"updated": "2024-01-10T00:00:00+0000"},
                "lookback_window": 60,
                "parent_state": {"updated_worklog_ids": {"updatedTime": "1704844800000"}},
            },
            False,
            None,
            id="bulk_state_stays_unchanged",
        ),
        pytest.param({}, False, None, id="empty_state_stays_unchanged"),
    ],
)
def test_issue_worklogs_state_migration(stream_state, should_migrate, expected_state, components_module):
    migration = components_module.IssueWorklogsStateMigration()

    assert migration.should_migrate(stream_state) is should_migrate
    assert migration.migrate(stream_state) == (stream_state if expected_state is None else expected_state)
