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
