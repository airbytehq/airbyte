#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

"""Behavior of the GraphQL streams migrated to the manifest in Step 9.

These streams replaced `streams.GitHubGraphQLStream` and its subclasses. Two things are
asserted throughout: the records keep the REST-compatible shape the Python classes produced
(destinations already have those columns), and the page-size reduction that used to live in
the legacy `GitHubGraphQLErrorHandler` now actually reaches GitHub.
"""

import json
import logging
from unittest.mock import patch

import pytest

from airbyte_cdk.models import (
    AirbyteStateBlob,
    AirbyteStateMessage,
    AirbyteStateType,
    AirbyteStream,
    AirbyteStreamState,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    StreamDescriptor,
    SyncMode,
    Type,
)

from .utils import make_source


GRAPHQL_URL = "https://api.github.com/graphql"
# `graphql_page_size_reduction.minimum_page_size`.
_MINIMUM_GRAPHQL_PAGE_SIZE = 1
REPOSITORY = "airbytehq/airbyte"

_TOKEN_CONFIG = {"credentials": {"personal_access_token": "token"}}


def _config(**overrides):
    return {**_TOKEN_CONFIG, "repositories": [REPOSITORY], "start_date": "2000-01-01T00:00:00Z", **overrides}


def _catalog(stream_name):
    return ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(name=stream_name, json_schema={}, supported_sync_modes=[SyncMode.full_refresh]),
                sync_mode=SyncMode.full_refresh,
                destination_sync_mode=DestinationSyncMode.overwrite,
            )
        ]
    )


# GitHub reports a query it could not finish in time both ways: sometimes with an empty body,
# sometimes with the explanation in `errors` - on a 502/504 as well as on a 200. The reduction
# tests are parametrised over both, because a body-bearing 502 is the shape the ordering of the
# error handler's filters gets wrong if `graphql_reduce_page_size_filter` is not on top of the
# generic body filter.
_TIMEOUT_BODIES = [
    pytest.param({"message": "Gateway Timeout"}, id="empty_body"),
    pytest.param(
        {"errors": [{"message": "Something went wrong while executing your query. This may be the result of a timeout."}]},
        id="errors_in_body",
    ),
]


@pytest.fixture
def page_size_reduction_waits(monkeypatch):
    """Record the waits the page-size reducer takes instead of sleeping them away.

    `graphql_page_size_reduction` asks for a 10s base backoff, so a run down to the floor waits
    two minutes. Every reduction test would pay that.
    """
    waits: list = []
    monkeypatch.setattr(
        "airbyte_cdk.sources.declarative.retrievers.page_size_reducer.time.sleep",
        waits.append,
    )
    return waits


@pytest.fixture(autouse=True)
def _no_page_size_reduction_waits(page_size_reduction_waits):
    return page_size_reduction_waits


def _mock_repository_resolution(requests_mock):
    requests_mock.get(
        f"https://api.github.com/repos/{REPOSITORY}",
        json={"id": 1, "full_name": REPOSITORY, "organization": {"login": REPOSITORY.split("/")[0]}},
    )


def _read_messages(config, stream_name, state=None):
    catalog = _catalog(stream_name)
    source = make_source(config=dict(config), catalog=catalog, state=state or [])
    messages, error = [], None
    try:
        for message in source.read(logging.getLogger("airbyte"), dict(config), catalog, state or []):
            messages.append(message)
    except Exception as exc:  # noqa: BLE001 - assertions inspect the failure
        error = exc
    return messages, error


def _read(config, stream_name, state=None):
    messages, error = _read_messages(config, stream_name, state=state)
    return _records(messages), error


def _records(messages):
    return [message.record.data for message in messages if message.type == Type.RECORD]


def _trace_error_messages(messages):
    """The user-facing failure text. Once the concurrent source aggregates stream failures only
    the internal message survives into `str(error)`, so the message a user sees has to be read
    from the emitted TRACE errors."""
    return [message.trace.error.message or "" for message in messages if message.type == Type.TRACE and message.trace.error]


def _graphql_requests(requests_mock):
    return [request for request in requests_mock.request_history if request.path == "/graphql"]


def _variables(request):
    return json.loads(request.body)["variables"]


def _repository_envelope(connection, nodes, has_next_page=False, end_cursor=None, repository=REPOSITORY):
    owner, name = repository.split("/")
    return {
        "data": {
            "repository": {
                "name": name,
                "owner": {"login": owner},
                connection: {
                    "nodes": nodes,
                    "pageInfo": {"hasNextPage": has_next_page, "endCursor": end_cursor},
                },
            }
        }
    }


def _release_node(node_id="RE_1", database_id=11, tag="v1.0.0", created_at="2022-01-01T00:00:00Z"):
    return {
        "node_id": node_id,
        "id": database_id,
        "name": "release one",
        "tag_name": tag,
        "created_at": created_at,
        "published_at": "2022-01-01T00:00:00Z",
        "updated_at": "2022-01-02T00:00:00Z",
        "draft": False,
        "prerelease": False,
        "body": "notes",
        "body_html": "<p>notes</p>",
        "html_url": f"https://github.com/{REPOSITORY}/releases/tag/{tag}",
        "tagCommit": {"target_commitish": "abc123"},
        "author": {"__typename": "User", "node_id": "U_1", "id": 7, "login": "octocat"},
        "assets": {
            # `RA_kwDOAbcDEf4AAAAB` decodes to a msgpack array whose last 4 bytes are the
            # asset's numeric database ID.
            "nodes": [{"node_id": "RA_kwDOAbcDEf4AAAAB", "name": "asset.zip", "uploader": {"id": 7}}],
            "pageInfo": {"hasNextPage": False},
        },
        "reaction_groups": [
            {"content": "THUMBS_UP", "reactors": {"totalCount": 3}},
            {"content": "HEART", "reactors": {"totalCount": 1}},
        ],
        "mentions_connection": {"totalCount": 2},
    }


# --- Releases ---------------------------------------------------------------------------


def _legacy_releases_state(**per_repository_cursor):
    return [
        AirbyteStateMessage(
            type=AirbyteStateType.STREAM,
            stream=AirbyteStreamState(
                stream_descriptor=StreamDescriptor(name="releases"),
                stream_state=AirbyteStateBlob({repository: {"created_at": cursor} for repository, cursor in per_repository_cursor.items()}),
            ),
        )
    ]


def test_releases_record_keeps_the_rest_compatible_shape(rate_limit_mock_response, requests_mock):
    """`ReleasesRecordTransformation` is a port of `streams.Releases.parse_response`, so every
    field that transformation used to synthesize must still be present and identical."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(GRAPHQL_URL, json=_repository_envelope("releases", [_release_node()]))

    records, error = _read(_config(), "releases")

    assert error is None
    assert len(records) == 1
    record = records[0]
    assert record["repository"] == REPOSITORY
    assert record["target_commitish"] == "abc123"
    assert record["mentions_count"] == 2
    assert record["author"]["type"] == "User"
    # Reaction groups collapse to the REST counts, including zeros for unused reactions.
    assert record["reactions"] == {
        "plus_one": 3,
        "minus_one": 0,
        "laugh": 0,
        "hooray": 0,
        "confused": 0,
        "heart": 1,
        "rocket": 0,
        "eyes": 0,
        "total_count": 4,
    }
    # Assets are unwrapped, the uploader is flattened, and the numeric id is recovered from
    # the node id because GraphQL's ReleaseAsset has no databaseId.
    assert len(record["assets"]) == 1
    assert record["assets"][0]["uploader_id"] == 7
    assert record["assets"][0]["id"] == 1
    # GraphQL returns none of these; they are synthesized to match the old REST payload.
    assert record["url"] == f"https://api.github.com/repos/{REPOSITORY}/releases/11"
    assert record["assets_url"] == f"https://api.github.com/repos/{REPOSITORY}/releases/11/assets"
    assert record["upload_url"] == f"https://uploads.github.com/repos/{REPOSITORY}/releases/11/assets{{?name,label}}"
    assert record["tarball_url"] == f"https://api.github.com/repos/{REPOSITORY}/tarball/v1.0.0"
    assert record["zipball_url"] == f"https://api.github.com/repos/{REPOSITORY}/zipball/v1.0.0"


def test_releases_sends_owner_and_name_as_graphql_variables(rate_limit_mock_response, requests_mock):
    """The legacy sgqlc builders inlined owner/name/first/after into the query text, which is
    why a retry could never change the page size. They are variables now."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(GRAPHQL_URL, json=_repository_envelope("releases", [_release_node()]))

    _read(_config(), "releases")

    variables = _variables(_graphql_requests(requests_mock)[0])
    assert variables["owner"] == "airbytehq"
    assert variables["name"] == "airbyte"
    assert variables["first"] == 10
    assert "after" not in variables


def test_releases_paginates_on_end_cursor(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"json": _repository_envelope("releases", [_release_node("RE_1", 11, "v1")], has_next_page=True, end_cursor="CURSOR")},
            {"json": _repository_envelope("releases", [_release_node("RE_2", 12, "v2")])},
        ],
    )

    records, error = _read(_config(), "releases")

    assert error is None
    assert len(records) == 2
    requests = _graphql_requests(requests_mock)
    assert "after" not in _variables(requests[0])
    assert _variables(requests[1])["after"] == "CURSOR"


def test_releases_query_orders_newest_first_by_creation_time(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    requests_mock.post(GRAPHQL_URL, json=_repository_envelope("releases", [_release_node()]))

    _read(_config(), "releases")

    request = _graphql_requests(requests_mock)[0]
    assert "orderBy: {field: CREATED_AT, direction: DESC}" in json.loads(request.body)["query"]


def test_releases_stop_paginating_after_a_page_ending_below_the_state_cursor(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {
                "json": _repository_envelope(
                    "releases",
                    [
                        _release_node("RE_3", 13, created_at="2022-09-01T00:00:00Z"),
                        _release_node("RE_2", 12, created_at="2022-07-01T00:00:00Z"),
                        _release_node("RE_1", 11, created_at="2022-03-01T00:00:00Z"),
                    ],
                    has_next_page=True,
                    end_cursor="CURSOR",
                )
            },
            {
                "json": _repository_envelope(
                    "releases",
                    [_release_node("RE_0", 10, created_at="2021-01-01T00:00:00Z")],
                )
            },
        ],
    )

    messages, error = _read_messages(
        _config(),
        "releases",
        state=_legacy_releases_state(**{REPOSITORY: "2022-06-01T00:00:00Z"}),
    )

    assert error is None
    assert len(_graphql_requests(requests_mock)) == 1
    assert [record["id"] for record in _records(messages)] == [13, 12]


def test_releases_first_sync_stops_at_the_page_reaching_start_date(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {
                "json": _repository_envelope(
                    "releases",
                    [
                        _release_node("RE_3", 13, created_at="2022-09-01T00:00:00Z"),
                        _release_node("RE_2", 12, created_at="2022-08-01T00:00:00Z"),
                    ],
                    has_next_page=True,
                    end_cursor="C1",
                )
            },
            {
                "json": _repository_envelope(
                    "releases",
                    [
                        _release_node("RE_1", 11, created_at="2022-07-01T00:00:00Z"),
                        _release_node("RE_0", 10, created_at="2022-05-01T00:00:00Z"),
                    ],
                    has_next_page=True,
                    end_cursor="C2",
                )
            },
            {
                "json": _repository_envelope(
                    "releases",
                    [_release_node("RE_old", 9, created_at="2021-01-01T00:00:00Z")],
                )
            },
        ],
    )

    records, error = _read(_config(start_date="2022-06-01T00:00:00Z"), "releases")

    assert error is None
    requests = _graphql_requests(requests_mock)
    assert len(requests) == 2
    assert _variables(requests[1])["after"] == "C1"
    assert [record["id"] for record in records] == [13, 12, 11]


def test_releases_incremental_sync_without_new_releases_makes_one_request_per_repository(rate_limit_mock_response, requests_mock):
    repositories = [REPOSITORY, "airbytehq/other"]
    cursor = "2022-09-01T00:00:00Z"
    for index, repository in enumerate(repositories, start=1):
        requests_mock.get(
            f"https://api.github.com/repos/{repository}",
            json={"id": index, "full_name": repository, "organization": {"login": repository.split("/")[0]}},
        )

    release_ids = {"airbyte": (13, 12), "other": (23, 22)}

    def releases_page(request, context):
        variables = _variables(request)
        repository = f"{variables['owner']}/{variables['name']}"
        if variables.get("after"):
            return _repository_envelope("releases", [], repository=repository)
        boundary_id, older_id = release_ids[variables["name"]]
        return _repository_envelope(
            "releases",
            [
                _release_node(f"RE_{boundary_id}", boundary_id, created_at=cursor),
                _release_node(f"RE_{older_id}", older_id, created_at="2022-08-01T00:00:00Z"),
            ],
            has_next_page=True,
            end_cursor="CURSOR",
            repository=repository,
        )

    requests_mock.post(GRAPHQL_URL, json=releases_page)

    messages, error = _read_messages(
        _config(repositories=repositories),
        "releases",
        state=_legacy_releases_state(**{repository: cursor for repository in repositories}),
    )

    assert error is None
    requests_by_repository = {}
    for request in _graphql_requests(requests_mock):
        name = _variables(request)["name"]
        requests_by_repository[name] = requests_by_repository.get(name, 0) + 1
    assert requests_by_repository == {"airbyte": 1, "other": 1}

    records_by_repository = {}
    for record in _records(messages):
        records_by_repository.setdefault(record["repository"], []).append(record)
    for repository, (boundary_id, older_id) in zip(repositories, release_ids.values()):
        repository_records = records_by_repository[repository]
        assert [record["id"] for record in repository_records] == [boundary_id]
        assert [record["created_at"] for record in repository_records] == [cursor]
        assert older_id not in [record["id"] for record in repository_records]


def test_releases_draft_with_null_tag_has_no_tarball_urls(rate_limit_mock_response, requests_mock):
    """Ported from `test_releases_draft_release_null_tag`. A draft has no tag, so the two
    URLs built from the tag must stay null rather than render the string "None"."""
    _mock_repository_resolution(requests_mock)
    node = _release_node(node_id="RE_draft", database_id=10, tag=None)
    node.update({"draft": True, "tagCommit": None})
    requests_mock.post(GRAPHQL_URL, json=_repository_envelope("releases", [node]))

    records, error = _read(_config(), "releases")

    assert error is None
    record = records[0]
    assert record["tag_name"] is None
    assert record["draft"] is True
    assert record["target_commitish"] is None
    assert record["tarball_url"] is None
    assert record["zipball_url"] is None
    # The two URLs built from the release id are unaffected.
    assert record["url"] == f"https://api.github.com/repos/{REPOSITORY}/releases/10"
    assert record["assets_url"] == f"https://api.github.com/repos/{REPOSITORY}/releases/10/assets"


def test_releases_warns_when_a_release_has_more_than_100_assets(rate_limit_mock_response, requests_mock, caplog):
    """Ported from `test_releases_asset_truncation_warning`. The query asks for
    `releaseAssets(first: 100)` and nothing sub-paginates them, so the truncation has to be
    visible in the logs."""
    _mock_repository_resolution(requests_mock)
    node = _release_node()
    node["assets"] = {
        "nodes": [{"node_id": f"RA_{index}", "name": f"asset_{index}.zip", "uploader": {"id": 1}} for index in range(100)],
        "pageInfo": {"hasNextPage": True},
    }
    requests_mock.post(GRAPHQL_URL, json=_repository_envelope("releases", [node]))

    records, error = _read(_config(), "releases")

    assert error is None
    assert len(records[0]["assets"]) == 100
    assert any(">100 assets" in message for message in caplog.messages)


def test_releases_without_reaction_groups_reports_null_reactions(rate_limit_mock_response, requests_mock):
    """`reaction_groups: null` meant "unknown", not "zero of everything" -- the legacy
    transformation returned None for it and the schema allows null."""
    _mock_repository_resolution(requests_mock)
    node = _release_node()
    node.pop("reaction_groups")
    requests_mock.post(GRAPHQL_URL, json=_repository_envelope("releases", [node]))

    records, error = _read(_config(), "releases")

    assert error is None
    assert records[0]["reactions"] is None


# --- Page-size reduction ------------------------------------------------------------------


@pytest.mark.parametrize("timeout_body", _TIMEOUT_BODIES)
def test_gateway_timeout_refetches_the_same_page_with_a_halved_page_size(timeout_body, rate_limit_mock_response, requests_mock):
    """The behavior Step 9 depends on. The legacy handler halved `stream.page_size` and
    returned RETRY, but HttpClient replays the same PreparedRequest, so the reduced size never
    reached GitHub for the failing page. Here the request is rebuilt."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"status_code": 504, "json": timeout_body},
            {"json": _repository_envelope("releases", [_release_node()])},
        ],
    )

    records, error = _read(_config(), "releases")

    assert error is None
    assert len(records) == 1
    requests = _graphql_requests(requests_mock)
    assert len(requests) == 2
    assert _variables(requests[0])["first"] == 10
    assert _variables(requests[1])["first"] == 5
    # Same page: neither request carries a cursor, so no records were skipped over.
    assert "after" not in _variables(requests[0])
    assert "after" not in _variables(requests[1])


@pytest.mark.parametrize("status_code", [502, 504])
@pytest.mark.parametrize("timeout_body", _TIMEOUT_BODIES)
def test_both_gateway_statuses_trigger_reduction(status_code, timeout_body, rate_limit_mock_response, requests_mock):
    """The body shape matters as much as the status. A 502/504 whose body carries `errors` is
    the shape GitHub uses for a query timeout, and it is also what `graphql_body_error_filter`
    matches, so the two filters compete for it: the reduce filter has to win or the page is
    re-sent at the same size."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"status_code": status_code, "json": timeout_body},
            {"json": _repository_envelope("releases", [_release_node()])},
        ],
    )

    records, error = _read(_config(), "releases")

    assert error is None
    assert len(records) == 1
    assert _variables(_graphql_requests(requests_mock)[1])["first"] == 5


def test_reduction_repeats_until_the_page_succeeds(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"status_code": 504, "json": {"message": "Gateway Timeout"}},
            {"status_code": 504, "json": {"message": "Gateway Timeout"}},
            {"json": _repository_envelope("releases", [_release_node()])},
        ],
    )

    records, error = _read(_config(), "releases")

    assert error is None
    assert len(records) == 1
    assert [_variables(request)["first"] for request in _graphql_requests(requests_mock)] == [10, 5, 2]


def test_reduced_page_size_is_kept_for_the_following_page(rate_limit_mock_response, requests_mock):
    """`reset_policy: NEVER`. Restoring the configured size after a good page would re-trigger
    the timeout on every subsequent page, which is what the legacy handler did."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"status_code": 504, "json": {"message": "Gateway Timeout"}},
            {"json": _repository_envelope("releases", [_release_node("RE_1", 11, "v1")], has_next_page=True, end_cursor="CURSOR")},
            {"json": _repository_envelope("releases", [_release_node("RE_2", 12, "v2")])},
        ],
    )

    records, error = _read(_config(), "releases")

    assert error is None
    assert len(records) == 2
    assert [_variables(request)["first"] for request in _graphql_requests(requests_mock)] == [10, 5, 5]


def test_persistent_gateway_timeout_fails_the_stream_instead_of_looping(page_size_reduction_waits, rate_limit_mock_response, requests_mock):
    """`minimum_page_size: 1` plus `retries_at_minimum_page_size: 3` bounds the reduction.
    Without a bound a permanently timing-out repository would request forever. The terminal
    message pairs the CDK's statement of what happened with the connector's `failure_message`,
    which points at the page-size setting the way the legacy `get_error_display_message` did."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(GRAPHQL_URL, status_code=504, json={"message": "Gateway Timeout"})

    messages, error = _read_messages(_config(), "releases")

    assert error is not None
    assert _records(messages) == []
    sizes = [_variables(request)["first"] for request in _graphql_requests(requests_mock)]
    # 10 -> 5 -> 2 -> 1, then three more attempts at the floor, where waiting is all that is
    # left to try: a 502/504 is also how GitHub reports a problem that has nothing to do with
    # how expensive the page is.
    assert sizes == [10, 5, 2, 1, 1, 1, 1]
    # `backoff_seconds: 10`, multiplied by the attempt number, and restarted for the floor
    # retries because they are a budget of their own.
    assert page_size_reduction_waits == [10, 20, 30, 10, 20, 30]
    assert _trace_error_messages(messages) == [
        "The source keeps rejecting pages of stream releases at the smallest page size the connector is allowed to "
        "request (1 records per page). GitHub kept rejecting this query at every page size the connector asked "
        "for, so a smaller page is not what it is waiting for. This is usually a transient condition on GitHub's "
        "side and the next sync succeeds; if one repository fails this way on every attempt, removing it from the "
        "source configuration lets the others sync."
    ]


def test_a_stream_starting_at_a_hundred_exhausts_max_attempts_before_reaching_the_floor(
    page_size_reduction_waits, rate_limit_mock_response, requests_mock
):
    """The other end of the reduction ladder, and the reason no message here may claim the
    floor was reached.

    `releases` starts at 10 and walks down to `minimum_page_size`, so its retries at the floor
    are what end the read. A stream starting at 100 never gets there: `max_attempts: 5` is
    spent one reduction earlier, so the smallest page it ever asks for is 3 and
    `retries_at_minimum_page_size` never applies. Raising the budget to 6 would close the gap;
    until something does, this is the behaviour, and the failure message is worded for both."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(GRAPHQL_URL, status_code=504, json={"message": "Gateway Timeout"})

    messages, error = _read_messages(_config(), "reviews")

    assert error is not None
    assert _records(messages) == []
    sizes = [_variables(request)["first"] for request in _graphql_requests(requests_mock)]
    assert sizes == [100, 50, 25, 12, 6, 3]
    # No repeat of the smallest size: the budget runs out on the reduction that would have
    # produced 1, so the floor retries never happen.
    assert sizes[-1] != _MINIMUM_GRAPHQL_PAGE_SIZE
    assert page_size_reduction_waits == [10, 20, 30, 40, 50]


def test_graphql_body_errors_are_retried_instead_of_ending_the_partition(rate_limit_mock_response, requests_mock):
    """GitHub's GraphQL API answers 200 and puts the complaint in the body. `success_filter`
    matches on status alone, so without a body filter ahead of it such a page is consumed as an
    empty success: the extractor yields nothing, the paginator sees no next page, and the sync
    ends green having skipped every record behind that page. Ported from the deleted
    `test_graphql_rate_limited` and `test_stream_projects_v2_graphql_retry`; the second of those
    is why `{"errors": "not found"}` — a string, not a list of objects — is in here.
    """
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"json": _repository_envelope("releases", [_release_node("RE_1", 11)], has_next_page=True, end_cursor="CUR")},
            {"json": {"data": None, "errors": [{"type": "RATE_LIMITED", "message": "API rate limit exceeded"}]}},
            {"json": {"errors": "not found"}},
            {"json": _repository_envelope("releases", [_release_node("RE_2", 12, tag="v2.0.0")])},
        ],
    )

    records, error = _read(_config(), "releases")

    assert error is None
    assert sorted(record["id"] for record in records) == [11, 12], "the page behind the errors must still be read"
    assert len(_graphql_requests(requests_mock)) == 4


def test_persistent_graphql_body_errors_fail_the_stream(rate_limit_mock_response, requests_mock):
    """The other half of the same guarantee: errors that never clear must surface as a failure
    rather than as a short, successful sync."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(GRAPHQL_URL, json={"errors": [{"message": "Something went wrong while executing your query."}]})

    messages, error = _read_messages(_config(), "releases")

    assert error is not None
    assert _records(messages) == []
    assert len(_graphql_requests(requests_mock)) > 1, "a body error must be retried, not consumed once and dropped"
    assert any("GitHub GraphQL returned errors in the response body" in message for message in _trace_error_messages(messages))


# A 200 whose body was cut off in transit, or arrived empty (airbytehq/oncall#13264: bodies cut
# off at a consistent ~215-219K characters, and one empty body). The CDK hands every filter
# predicate `{}` for a body it cannot parse, and its JSON decoder yields `{}` for the records, so
# before `graphql_unparseable_body_reduce_page_size_filter` this page read as an empty success.
_JSON_HEADERS = {"Content-Type": "application/json; charset=utf-8"}
_UNPARSEABLE_BODIES = [
    pytest.param('{"data": {"repository": {"name": "airbyte", "owner": {"login": "airby', id="truncated_body"),
    pytest.param("", id="empty_body"),
]


@pytest.mark.parametrize("body", _UNPARSEABLE_BODIES)
def test_unparseable_graphql_page_is_retried_on_the_same_cursor_with_a_smaller_page(body, rate_limit_mock_response, requests_mock):
    """Before the filter, `releases` ended the partition at the bad page and the sync reported
    success with every later page missing and nothing logged. The cursor comes from the body, so
    unlike REST there was no next page to fall through to."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"json": _repository_envelope("releases", [_release_node("RE_1", 11)], has_next_page=True, end_cursor="CUR")},
            {"text": body, "headers": _JSON_HEADERS},
            {"json": _repository_envelope("releases", [_release_node("RE_2", 12, tag="v2.0.0")])},
        ],
    )

    records, error = _read(_config(), "releases")

    assert error is None
    assert sorted(record["id"] for record in records) == [11, 12], "the page behind the unparseable body must still be read"
    requests = _graphql_requests(requests_mock)
    assert len(requests) == 3
    assert [_variables(request).get("after") for request in requests[1:]] == ["CUR", "CUR"], "the retry must resend the same cursor"
    assert [_variables(request)["first"] for request in requests[1:]] == [10, 5], "the retry must ask for a smaller page"


@pytest.mark.parametrize("body", _UNPARSEABLE_BODIES)
def test_unparseable_graphql_page_on_a_nested_stream_is_retried(body, rate_limit_mock_response, requests_mock):
    """`reviews` paginates through `NestedGraphQLPaginationStrategy`, which used to call
    `response.json()` on the bad page and crash the stream with an uncaught JSONDecodeError."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {
                "json": _reviews_listing(
                    [_pull_request_node(4, [_review_node("PRR_1", 101)])],
                    has_next_page=True,
                    end_cursor="LIST_CUR",
                )
            },
            {"text": body, "headers": _JSON_HEADERS},
            {"json": _reviews_listing([_pull_request_node(5, [_review_node("PRR_2", 102)])])},
        ],
    )

    records, error = _read(_config(), "reviews")

    assert error is None
    assert sorted(record["id"] for record in records) == [101, 102]
    requests = _graphql_requests(requests_mock)
    assert [_variables(request).get("after") for request in requests[1:]] == ["LIST_CUR", "LIST_CUR"]
    assert [_variables(request)["first"] for request in requests[1:]] == [100, 50]


@pytest.mark.parametrize("stream_name", ["releases", "reviews"])
def test_size_dependent_cut_off_recovers_by_reducing_the_page_size(stream_name, rate_limit_mock_response, requests_mock):
    """The oncall's bodies were cut at nearly the same length every time, which is what a
    size-dependent cut looks like (GitHub terminates expensive queries with partial results).
    Here every page at the starting size is cut off, as that would be. A same-size `RETRY` resent
    the identical request until the attempts ran out and failed the stream; reducing the page
    size gets the page through on the same cursor."""
    _mock_repository_resolution(requests_mock)
    first_page = {
        "releases": _repository_envelope("releases", [_release_node("RE_1", 11)], has_next_page=True, end_cursor="CUR"),
        "reviews": _reviews_listing([_pull_request_node(4, [_review_node("PRR_1", 101)])], has_next_page=True, end_cursor="CUR"),
    }[stream_name]
    last_page = {
        "releases": _repository_envelope("releases", [_release_node("RE_2", 12, tag="v2.0.0")]),
        "reviews": _reviews_listing([_pull_request_node(5, [_review_node("PRR_2", 102)])]),
    }[stream_name]
    starting_sizes = []

    def respond(request, context):
        variables = _variables(request)
        starting_sizes.append(variables["first"])
        context.headers.update(_JSON_HEADERS)
        if variables.get("after") is None:
            return json.dumps(first_page)
        if variables["first"] >= starting_sizes[0]:
            return '{"data": {"repository": {"name": "airbyte", "owner": {"login": "airby'
        return json.dumps(last_page)

    requests_mock.post(GRAPHQL_URL, text=respond)

    records, error = _read(_config(), stream_name)

    assert error is None
    assert len(records) == 2
    requests = _graphql_requests(requests_mock)
    assert [_variables(request).get("after") for request in requests[1:]] == ["CUR", "CUR"]
    assert [_variables(request)["first"] for request in requests[1:]] == [starting_sizes[0], starting_sizes[0] // 2]


def test_persistent_unparseable_graphql_body_fails_the_stream(rate_limit_mock_response, requests_mock):
    """If GitHub keeps cutting the page off at every size, the sync must fail rather than succeed
    short. The reduction budget is shared with 502/504, so the terminal message is the same."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"json": _repository_envelope("releases", [_release_node("RE_1", 11)], has_next_page=True, end_cursor="CUR")},
            {"text": '{"data": {"repos', "headers": _JSON_HEADERS},
        ],
    )

    messages, error = _read_messages(_config(), "releases")

    assert error is not None
    assert len(_graphql_requests(requests_mock)) > 2, "an unparseable body must be retried, not consumed once and dropped"
    assert [_variables(request)["first"] for request in _graphql_requests(requests_mock)] == [10, 10, 5, 2, 1, 1, 1, 1]
    assert any("GitHub kept rejecting this query at every page size" in message for message in _trace_error_messages(messages))


def test_unparseable_graphql_body_without_a_json_content_type_fails_instead_of_ending_the_partition(
    rate_limit_mock_response, requests_mock
):
    """The filter only claims bodies GitHub labelled JSON. A cut-off body without that label
    passes `success_filter`; the nested paginator must then fail loudly rather than read the page
    as the last one."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"json": _reviews_listing([_pull_request_node(4, [_review_node("PRR_1", 101)])], has_next_page=True, end_cursor="LIST_CUR")},
            {"text": '{"data": {"repos', "headers": {"Content-Type": "text/plain"}},
        ],
    )

    messages, error = _read_messages(_config(), "reviews")

    assert error is not None
    assert any("not a JSON object" in message for message in _trace_error_messages(messages))


def test_page_size_for_large_streams_config_is_inert(rate_limit_mock_response, requests_mock):
    """The deprecated knob no longer changes the page size, and reduction starts from the
    connector's own value rather than from whatever the config carried.

    `page_size_for_large_streams` left the spec in 1.0.1, so a config still setting it was
    built through the API or Terraform. Honoring it meant one key steering both the REST
    streams and these two, in opposite directions: raising it for REST throughput pushed
    `releases` back into the resolver timeouts this reduction ladder exists to survive."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"status_code": 504, "json": {"message": "Gateway Timeout"}},
            {"json": _repository_envelope("releases", [_release_node()])},
        ],
    )

    _read(_config(page_size_for_large_streams=40), "releases")

    assert [_variables(request)["first"] for request in _graphql_requests(requests_mock)] == [10, 5]


# --- ProjectsV2 --------------------------------------------------------------------------


def test_projects_v2_flattens_owner_and_stamps_repository(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    node = {
        "node_id": "PVT_1",
        "id": 5,
        "number": 1,
        "title": "board",
        "updated_at": "2022-05-05T00:00:00Z",
        "created_at": "2022-05-01T00:00:00Z",
        "closed": False,
        "owner": {"id": "O_1"},
    }
    requests_mock.post(GRAPHQL_URL, json=_repository_envelope("projectsV2", [node]))

    records, error = _read(_config(), "projects_v2")

    assert error is None
    assert len(records) == 1
    assert records[0]["owner_id"] == "O_1"
    assert records[0]["repository"] == REPOSITORY
    assert "owner" not in records[0]


def test_projects_v2_uses_the_default_page_size(rate_limit_mock_response, requests_mock):
    """Not a `large_stream` in the Python code, so it keeps constants.DEFAULT_PAGE_SIZE."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(GRAPHQL_URL, json=_repository_envelope("projectsV2", []))

    _read(_config(), "projects_v2")

    assert _variables(_graphql_requests(requests_mock)[0])["first"] == 100


# --- PullRequestStats ----------------------------------------------------------------------


def test_pull_request_stats_aggregates_the_connection_counts(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    node = {
        "node_id": "PR_1",
        "id": 21,
        "number": 3,
        "updated_at": "2022-06-06T00:00:00Z",
        "changed_files": 4,
        "deletions": 1,
        "additions": 2,
        "merged": True,
        "mergeable": "MERGEABLE",
        "comments": {"totalCount": 6},
        "commits": {"totalCount": 9},
        "review_comments": {"totalCount": 2, "nodes": [{"comments": {"totalCount": 3}}, {"comments": {"totalCount": 4}}]},
        # The query aliases `__typename` to `type`, matching the legacy record shape.
        "merged_by": {"type": "User", "node_id": "U_1", "id": 7, "login": "octocat"},
    }
    requests_mock.post(GRAPHQL_URL, json=_repository_envelope("pullRequests", [node]))

    records, error = _read(_config(), "pull_request_stats")

    assert error is None
    assert len(records) == 1
    record = records[0]
    # The Python stream summed the per-review comment counts rather than taking totalCount.
    assert record["review_comments"] == 7
    assert record["comments"] == 6
    assert record["commits"] == 9
    assert record["repository"] == REPOSITORY
    assert record["merged_by"]["type"] == "User"
    assert "__typename" not in record["merged_by"]
    assert record["merged_by"]["id"] == 7


def test_pull_request_stats_leaves_merged_by_null_when_not_merged(rate_limit_mock_response, requests_mock):
    """Writing `type` into a null `merged_by` would materialize an object where the legacy
    record had null."""
    _mock_repository_resolution(requests_mock)
    node = {
        "node_id": "PR_2",
        "id": 22,
        "number": 4,
        "updated_at": "2022-06-07T00:00:00Z",
        "comments": {"totalCount": 0},
        "commits": {"totalCount": 1},
        "review_comments": {"totalCount": 0, "nodes": []},
        "merged_by": None,
    }
    requests_mock.post(GRAPHQL_URL, json=_repository_envelope("pullRequests", [node]))

    records, error = _read(_config(), "pull_request_stats")

    assert error is None
    assert records[0]["merged_by"] is None
    assert records[0]["review_comments"] == 0


# --- Shared behavior ------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("stream_name", "connection"),
    [("releases", "releases"), ("projects_v2", "projectsV2"), ("pull_request_stats", "pullRequests")],
)
def test_inaccessible_repository_ends_the_partition_without_raising(stream_name, connection, rate_limit_mock_response, requests_mock):
    """GitHub answers 200 with `data.repository: null` *and* an `errors` entry explaining why
    when the token cannot see the repo. Two things have to hold: the repository is skipped the
    way every REST stream of this connector skips a 404, rather than retried until the stream
    fails, and the null-guarded pagination expressions end the partition rather than raise."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        json={
            "data": {"repository": None},
            "errors": [
                {
                    "type": "NOT_FOUND",
                    "path": ["repository"],
                    "message": f"Could not resolve to a Repository with the name '{REPOSITORY}'.",
                }
            ],
        },
    )

    records, error = _read(_config(), stream_name)

    assert error is None
    assert records == []
    assert len(_graphql_requests(requests_mock)) == 1, "a skipped repository must not be retried"


@pytest.mark.parametrize("error_type", ["NOT_FOUND", "FORBIDDEN"])
def test_repository_the_token_cannot_read_is_skipped_rather_than_retried(error_type, rate_limit_mock_response, requests_mock):
    """`not_found_skip_filter` and `forbidden_skip_filter` match on status alone, and GraphQL
    reports both of these with a 200, so the body filter is the only thing that can skip them.
    Without it the generic body filter retries the same unreadable repository until the
    attempts run out and then fails the whole stream."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        json={"data": {"repository": None}, "errors": [{"type": error_type, "message": "nope"}]},
    )

    messages, error = _read_messages(_config(), "releases")

    assert error is None
    assert _records(messages) == []
    assert len(_graphql_requests(requests_mock)) == 1


@pytest.mark.parametrize("stream_name", ["releases", "projects_v2", "pull_request_stats"])
def test_streams_post_to_the_graphql_endpoint(stream_name, rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    requests_mock.post(GRAPHQL_URL, json={"data": {"repository": None}})

    _read(_config(), stream_name)

    requests = _graphql_requests(requests_mock)
    assert len(requests) == 1
    assert requests[0].method == "POST"
    assert "query" in json.loads(requests[0].body)


# --- GitHub Enterprise Server --------------------------------------------------------------

_GHES_HOST = "ghe.example.com"
_GHES_REST_URL = f"https://{_GHES_HOST}/api/v3"
_GHES_GRAPHQL_URL = f"https://{_GHES_HOST}/api/graphql"
_GRAPHQL_STREAMS = [
    "releases",
    "projects_v2",
    "pull_request_stats",
    "reviews",
    "issue_reactions",
    "pull_request_comment_reactions",
]


def _mock_github_enterprise(requests_mock):
    """REST on GHES lives under `/api/v3`, so quota seeding and repository resolution stay there."""
    quota = {"limit": 5000, "used": 0, "remaining": 5000, "reset": 4070908800}
    requests_mock.get(f"{_GHES_REST_URL}/rate_limit", json={"resources": {"core": dict(quota), "graphql": dict(quota)}})
    requests_mock.get(
        f"{_GHES_REST_URL}/repos/{REPOSITORY}",
        json={"id": 1, "full_name": REPOSITORY, "organization": {"login": REPOSITORY.split("/")[0]}},
    )


@pytest.mark.parametrize("api_url", [_GHES_REST_URL, f"{_GHES_REST_URL}/"])
@pytest.mark.parametrize("stream_name", _GRAPHQL_STREAMS)
def test_graphql_streams_post_to_the_github_enterprise_graphql_endpoint(stream_name, api_url, requests_mock):
    """GHES serves GraphQL at `/api/graphql`, outside the `/api/v3` REST prefix. Appending
    `graphql` to `api_url` gives `/api/v3/graphql`, which GHES answers with 404, and the 404
    skip filter turns that into a COMPLETE sync with no records."""
    _mock_github_enterprise(requests_mock)
    requests_mock.post(_GHES_GRAPHQL_URL, json={"data": {"repository": None}})

    _, error = _read(_config(api_url=api_url), stream_name)

    assert error is None
    requests = [request for request in requests_mock.request_history if request.method == "POST"]
    assert len(requests) == 1
    assert requests[0].url == _GHES_GRAPHQL_URL
    rest_paths = {request.path for request in requests_mock.request_history if request.method == "GET"}
    assert rest_paths == {"/api/v3/rate_limit", f"/api/v3/repos/{REPOSITORY}"}
    assert {request.hostname for request in requests_mock.request_history} == {_GHES_HOST}


def test_pull_request_stats_reads_records_from_github_enterprise(requests_mock):
    """The user-visible symptom: on GHES `pull_request_stats` used to finish with 0 records."""
    _mock_github_enterprise(requests_mock)
    node = {
        "node_id": "PR_1",
        "id": 21,
        "number": 3,
        "updated_at": "2022-06-06T00:00:00Z",
        "changed_files": 4,
        "deletions": 1,
        "additions": 2,
        "comments": {"totalCount": 0},
        "commits": {"totalCount": 1},
        "review_comments": {"totalCount": 0, "nodes": []},
        "merged_by": None,
    }
    requests_mock.post(_GHES_GRAPHQL_URL, json=_repository_envelope("pullRequests", [node]))

    records, error = _read(_config(api_url=_GHES_REST_URL), "pull_request_stats")

    assert error is None
    assert [(record["number"], record["additions"], record["deletions"]) for record in records] == [(3, 2, 1)]


# --- Reviews (two-level traversal) ---------------------------------------------------------


def _review_node(node_id="PRR_1", database_id=101):
    return {
        "node_id": node_id,
        "id": database_id,
        "body": "looks good",
        "state": "APPROVED",
        "html_url": f"https://github.com/{REPOSITORY}/pull/1#pullrequestreview-{database_id}",
        "author_association": "MEMBER",
        "submitted_at": "2022-03-01T00:00:00Z",
        "created_at": "2022-03-01T00:00:00Z",
        "updated_at": "2022-03-02T00:00:00Z",
        "commit": {"oid": "deadbeef"},
        "user": {"type": "User", "node_id": "U_1", "id": 7, "login": "octocat"},
    }


def _pull_request_node(number, reviews, reviews_has_next=False, reviews_cursor=None):
    return {
        "number": number,
        "url": f"https://github.com/{REPOSITORY}/pull/{number}",
        "reviews": {"pageInfo": {"hasNextPage": reviews_has_next, "endCursor": reviews_cursor}, "nodes": reviews},
    }


def _reviews_listing(pull_requests, has_next_page=False, end_cursor=None):
    return {
        "data": {
            "repository": {
                "name": REPOSITORY.split("/")[1],
                "owner": {"login": REPOSITORY.split("/")[0]},
                "pullRequests": {"pageInfo": {"hasNextPage": has_next_page, "endCursor": end_cursor}, "nodes": pull_requests},
            }
        }
    }


def _reviews_drilldown(pull_request):
    return {
        "data": {
            "repository": {
                "name": REPOSITORY.split("/")[1],
                "owner": {"login": REPOSITORY.split("/")[0]},
                "pullRequest": pull_request,
            }
        }
    }


def test_reviews_record_keeps_the_rest_compatible_shape(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    requests_mock.post(GRAPHQL_URL, json=_reviews_listing([_pull_request_node(4, [_review_node()])]))

    records, error = _read(_config(), "reviews")

    assert error is None
    assert len(records) == 1
    record = records[0]
    assert record["repository"] == REPOSITORY
    assert record["pull_request_url"] == f"https://github.com/{REPOSITORY}/pull/4"
    # `commit { oid }` collapsed to the REST field name, and the nested object removed.
    assert record["commit_id"] == "deadbeef"
    assert "commit" not in record
    # `_links` never came from GraphQL; it is rebuilt for backward compatibility.
    assert record["_links"] == {
        "html": {"href": record["html_url"]},
        "pull_request": {"href": record["pull_request_url"]},
    }


def test_reviews_drills_into_a_pull_request_with_more_reviews(rate_limit_mock_response, requests_mock):
    """The traversal the legacy `self.reviews_cursors` dict drove, now carried in the token."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {
                "json": _reviews_listing(
                    [_pull_request_node(4, [_review_node("PRR_1", 101)], reviews_has_next=True, reviews_cursor="REVIEW_CUR")]
                )
            },
            {"json": _reviews_drilldown(_pull_request_node(4, [_review_node("PRR_2", 102)]))},
        ],
    )

    records, error = _read(_config(), "reviews")

    assert error is None
    assert sorted(record["id"] for record in records) == [101, 102]
    # The drill-down record is stamped from the single pull request it was rooted at.
    drilled = next(record for record in records if record["id"] == 102)
    assert drilled["pull_request_url"] == f"https://github.com/{REPOSITORY}/pull/4"
    assert drilled["repository"] == REPOSITORY
    assert "original_record" not in drilled
    requests = _graphql_requests(requests_mock)
    assert len(requests) == 2
    # The second request roots at the single pull request and carries the review cursor.
    second = json.loads(requests[1].body)
    assert "pullRequest(number: 4)" in second["query"]
    assert second["variables"]["after"] == "REVIEW_CUR"


def test_reviews_resumes_the_listing_after_the_drilldowns(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {
                "json": _reviews_listing(
                    [_pull_request_node(4, [_review_node("PRR_1", 101)], reviews_has_next=True, reviews_cursor="REVIEW_CUR")],
                    has_next_page=True,
                    end_cursor="LIST_CUR",
                )
            },
            {"json": _reviews_drilldown(_pull_request_node(4, [_review_node("PRR_2", 102)]))},
            {"json": _reviews_listing([_pull_request_node(5, [_review_node("PRR_3", 103)])])},
        ],
    )

    records, error = _read(_config(), "reviews")

    assert error is None
    assert sorted(record["id"] for record in records) == [101, 102, 103]
    requests = _graphql_requests(requests_mock)
    assert len(requests) == 3
    # Third request is back on the listing, resuming from the parked cursor.
    third = json.loads(requests[2].body)
    assert "pullRequests(" in third["query"]
    assert third["variables"]["after"] == "LIST_CUR"


def test_reviews_reduces_the_page_size_on_gateway_timeout(rate_limit_mock_response, requests_mock):
    """Proves REDUCE_PAGE_SIZE reaches a CustomPaginationStrategy. The CDK originally
    allowlisted strategies by type, which excluded every custom one."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"status_code": 504, "json": {"message": "Gateway Timeout"}},
            {"json": _reviews_listing([_pull_request_node(4, [_review_node()])])},
        ],
    )

    records, error = _read(_config(), "reviews")

    assert error is None
    assert len(records) == 1
    assert [_variables(request)["first"] for request in _graphql_requests(requests_mock)] == [100, 50]


# --- IssueReactions (two-level traversal) ---------------------------------------------------


def _reaction_node(node_id="REA_1", database_id=201):
    return {
        "node_id": node_id,
        "id": database_id,
        "content": "THUMBS_UP",
        "created_at": "2022-04-01T00:00:00Z",
        "user": {"type": "User", "node_id": "U_1", "id": 7, "login": "octocat"},
    }


def _issue_node(number, reactions, has_next=False, cursor=None):
    return {"number": number, "reactions": {"pageInfo": {"hasNextPage": has_next, "endCursor": cursor}, "nodes": reactions}}


def _issues_listing(issues, has_next_page=False, end_cursor=None):
    return {
        "data": {
            "repository": {
                "name": REPOSITORY.split("/")[1],
                "owner": {"login": REPOSITORY.split("/")[0]},
                "issues": {"pageInfo": {"hasNextPage": has_next_page, "endCursor": end_cursor}, "nodes": issues},
            }
        }
    }


def test_issue_reactions_stamps_repository_and_issue_number(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    requests_mock.post(GRAPHQL_URL, json=_issues_listing([_issue_node(12, [_reaction_node()])]))

    records, error = _read(_config(), "issue_reactions")

    assert error is None
    assert len(records) == 1
    assert records[0]["repository"] == REPOSITORY
    assert records[0]["issue_number"] == 12
    assert records[0]["user"]["type"] == "User"


def test_issue_reactions_drills_into_an_issue_with_more_reactions(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    drilldown = {
        "data": {
            "repository": {
                "name": REPOSITORY.split("/")[1],
                "owner": {"login": REPOSITORY.split("/")[0]},
                "issue": _issue_node(12, [_reaction_node("REA_2", 202)]),
            }
        }
    }
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"json": _issues_listing([_issue_node(12, [_reaction_node("REA_1", 201)], has_next=True, cursor="REACT_CUR")])},
            {"json": drilldown},
        ],
    )

    records, error = _read(_config(), "issue_reactions")

    assert error is None
    assert sorted(record["id"] for record in records) == [201, 202]
    assert {record["issue_number"] for record in records} == {12}
    assert all("original_record" not in record for record in records)
    second = json.loads(_graphql_requests(requests_mock)[1].body)
    assert "issue(number: 12)" in second["query"]
    assert second["variables"]["after"] == "REACT_CUR"


# --- PullRequestCommentReactions (four-level traversal) --------------------------------------


def _pr_comment(node_id, database_id, reactions, has_next=False, cursor=None):
    return {
        "node_id": node_id,
        "id": database_id,
        "reactions": {"pageInfo": {"hasNextPage": has_next, "endCursor": cursor}, "totalCount": len(reactions), "nodes": reactions},
    }


def _pr_review(node_id, database_id, comments, has_next=False, cursor=None):
    return {
        "node_id": node_id,
        "id": database_id,
        "comments": {"pageInfo": {"hasNextPage": has_next, "endCursor": cursor}, "totalCount": len(comments), "nodes": comments},
    }


def _pr_with_reviews(node_id, reviews, has_next=False, cursor=None):
    return {
        "node_id": node_id,
        "reviews": {"pageInfo": {"hasNextPage": has_next, "endCursor": cursor}, "totalCount": len(reviews), "nodes": reviews},
    }


def _deep_listing(pull_requests, has_next_page=False, end_cursor=None):
    return {
        "data": {
            "repository": {
                "name": REPOSITORY.split("/")[1],
                "owner": {"login": REPOSITORY.split("/")[0]},
                "pullRequests": {
                    "pageInfo": {"hasNextPage": has_next_page, "endCursor": end_cursor},
                    "totalCount": len(pull_requests),
                    "nodes": pull_requests,
                },
            }
        }
    }


def test_pull_request_comment_reactions_reads_the_four_level_listing(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    payload = _deep_listing(
        [_pr_with_reviews("PR_1", [_pr_review("PRR_1", 11, [_pr_comment("PRRC_1", 21, [_reaction_node("REA_1", 301)])])])]
    )
    requests_mock.post(GRAPHQL_URL, json=payload)

    records, error = _read(_config(), "pull_request_comment_reactions")

    assert error is None
    assert len(records) == 1
    assert records[0]["id"] == 301
    assert records[0]["repository"] == REPOSITORY
    # The comment the reaction hangs off, by database id -- as the legacy record had it.
    assert records[0]["comment_id"] == 21


def test_pull_request_comment_reactions_drills_deepest_first(rate_limit_mock_response, requests_mock):
    """Depth-first is the property that matters: a comment's remaining reactions are drained
    before the pull request listing advances, so nothing is left behind when the sync ends."""
    _mock_repository_resolution(requests_mock)
    listing = _deep_listing(
        [
            _pr_with_reviews(
                "PR_1",
                [
                    _pr_review(
                        "PRR_1",
                        11,
                        [_pr_comment("PRRC_1", 21, [_reaction_node("REA_1", 301)], has_next=True, cursor="REACT_CUR")],
                        has_next=True,
                        cursor="COMMENT_CUR",
                    )
                ],
                has_next=True,
                cursor="REVIEW_CUR",
            )
        ],
        has_next_page=True,
        end_cursor="LIST_CUR",
    )
    empty_comment = {
        "data": {
            "node": {
                "__typename": "PullRequestReviewComment",
                "node_id": "PRRC_1",
                "id": 21,
                "repository": {"name": REPOSITORY.split("/")[1], "owner": {"login": REPOSITORY.split("/")[0]}},
                "reactions": {"pageInfo": {"hasNextPage": False, "endCursor": None}, "totalCount": 0, "nodes": []},
            }
        }
    }
    empty_review = {
        "data": {
            "node": {
                "__typename": "PullRequestReview",
                "node_id": "PRR_1",
                "id": 11,
                "repository": {"name": REPOSITORY.split("/")[1], "owner": {"login": REPOSITORY.split("/")[0]}},
                "comments": {"pageInfo": {"hasNextPage": False, "endCursor": None}, "totalCount": 0, "nodes": []},
            }
        }
    }
    empty_pull_request = {
        "data": {
            "node": {
                "__typename": "PullRequest",
                "node_id": "PR_1",
                "repository": {"name": REPOSITORY.split("/")[1], "owner": {"login": REPOSITORY.split("/")[0]}},
                "reviews": {"pageInfo": {"hasNextPage": False, "endCursor": None}, "totalCount": 0, "nodes": []},
            }
        }
    }
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"json": listing},
            {"json": empty_comment},
            {"json": empty_review},
            {"json": empty_pull_request},
            {"json": _deep_listing([])},
        ],
    )

    records, error = _read(_config(), "pull_request_comment_reactions")

    assert error is None
    assert [record["id"] for record in records] == [301]
    queries = [json.loads(request.body)["query"] for request in _graphql_requests(requests_mock)]
    assert len(queries) == 5
    # Reaction -> comment -> review -> pull request listing: deepest pending first.
    assert 'node(id: "PRRC_1")' in queries[1]
    assert 'node(id: "PRR_1")' in queries[2]
    assert 'node(id: "PR_1")' in queries[3]
    assert "pullRequests(" in queries[4]
    cursors = [_variables(request).get("after") for request in _graphql_requests(requests_mock)]
    assert cursors == [None, "REACT_CUR", "COMMENT_CUR", "REVIEW_CUR", "LIST_CUR"]


def _deep_node(typename, node):
    repository = {"name": REPOSITORY.split("/")[1], "owner": {"login": REPOSITORY.split("/")[0]}}
    return {"data": {"node": {**node, "__typename": typename, "repository": repository}}}


@pytest.mark.parametrize(
    ("listing_pull_request", "drilldown"),
    [
        pytest.param(
            _pr_with_reviews("PR_1", [], has_next=True, cursor="REVIEW_CUR"),
            _deep_node(
                "PullRequest",
                _pr_with_reviews("PR_1", [_pr_review("PRR_1", 11, [_pr_comment("PRRC_1", 21, [_reaction_node("REA_2", 302)])])]),
            ),
            id="pull_request",
        ),
        pytest.param(
            _pr_with_reviews("PR_1", [_pr_review("PRR_1", 11, [], has_next=True, cursor="COMMENT_CUR")]),
            _deep_node("PullRequestReview", _pr_review("PRR_1", 11, [_pr_comment("PRRC_1", 21, [_reaction_node("REA_2", 302)])])),
            id="review",
        ),
        pytest.param(
            _pr_with_reviews("PR_1", [_pr_review("PRR_1", 11, [_pr_comment("PRRC_1", 21, [], has_next=True, cursor="REACT_CUR")])]),
            _deep_node("PullRequestReviewComment", _pr_comment("PRRC_1", 21, [_reaction_node("REA_2", 302)])),
            id="comment",
        ),
    ],
)
def test_pull_request_comment_reactions_reads_every_drilldown_root(
    listing_pull_request, drilldown, rate_limit_mock_response, requests_mock
):
    """Each root the traversal re-roots at nests the comments at a different depth."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(GRAPHQL_URL, [{"json": _deep_listing([listing_pull_request])}, {"json": drilldown}])

    records, error = _read(_config(), "pull_request_comment_reactions")

    assert error is None
    assert len(records) == 1
    record = records[0]
    assert record["id"] == 302
    assert record["comment_id"] == 21
    assert record["repository"] == REPOSITORY
    assert "original_record" not in record


def test_pull_request_comment_reactions_sets_the_user_type_when_there_is_a_user(rate_limit_mock_response, requests_mock):
    """The legacy record carried `user.type`, which the `user` field of these documents does not return."""
    _mock_repository_resolution(requests_mock)
    with_user = {**_reaction_node("REA_1", 301), "user": {"node_id": "U_1", "id": 7, "login": "octocat"}}
    without_user = {**_reaction_node("REA_2", 302), "user": None}
    requests_mock.post(
        GRAPHQL_URL,
        json=_deep_listing([_pr_with_reviews("PR_1", [_pr_review("PRR_1", 11, [_pr_comment("PRRC_1", 21, [with_user, without_user])])])]),
    )

    records, error = _read(_config(), "pull_request_comment_reactions")

    assert error is None
    assert {record["id"]: record["user"] for record in records} == {
        301: {"node_id": "U_1", "id": 7, "login": "octocat", "type": "User"},
        302: None,
    }


def test_pull_request_comment_reactions_omits_owner_and_name_on_drilldowns(rate_limit_mock_response, requests_mock):
    """The drill-down documents root at `node(id:)` and declare no `$owner`/`$name`. GraphQL
    rejects a document sent variables it does not declare, so they must not be sent."""
    _mock_repository_resolution(requests_mock)
    listing = _deep_listing(
        [_pr_with_reviews("PR_1", [_pr_review("PRR_1", 11, [_pr_comment("PRRC_1", 21, [], has_next=True, cursor="REACT_CUR")])])]
    )
    empty_comment = {
        "data": {
            "node": {
                "__typename": "PullRequestReviewComment",
                "node_id": "PRRC_1",
                "id": 21,
                "repository": {"name": REPOSITORY.split("/")[1], "owner": {"login": REPOSITORY.split("/")[0]}},
                "reactions": {"pageInfo": {"hasNextPage": False, "endCursor": None}, "totalCount": 0, "nodes": []},
            }
        }
    }
    requests_mock.post(GRAPHQL_URL, [{"json": listing}, {"json": empty_comment}])

    _read(_config(), "pull_request_comment_reactions")

    requests = _graphql_requests(requests_mock)
    assert set(_variables(requests[0])) == {"owner", "name", "first"}
    assert set(_variables(requests[1])) == {"after", "first"}


def test_pull_request_comment_reactions_keeps_owner_and_name_on_the_listing_continuation(rate_limit_mock_response, requests_mock):
    """The pull request listing paginates like any other connection, and its continuation still
    runs the repository document, which declares `$owner`/`$name`. Dropping them there made
    GitHub answer `200` with `data: null` and `errors: [Variable $owner ... invalid value]`,
    which the extractor reads as an empty page, so only the first `page_size` pull requests of a
    repository were ever scanned for reactions -- silent data loss on any repository with more.
    """
    _mock_repository_resolution(requests_mock)
    first_page = _deep_listing(
        [_pr_with_reviews("PR_1", [_pr_review("PRR_1", 11, [_pr_comment("PRRC_1", 21, [_reaction_node("REA_1", 301)])])])],
        has_next_page=True,
        end_cursor="LIST_CUR",
    )
    second_page = _deep_listing(
        [_pr_with_reviews("PR_2", [_pr_review("PRR_2", 12, [_pr_comment("PRRC_2", 22, [_reaction_node("REA_2", 302)])])])]
    )
    requests_mock.post(GRAPHQL_URL, [{"json": first_page}, {"json": second_page}])

    records, error = _read(_config(), "pull_request_comment_reactions")

    assert error is None
    assert sorted(record["id"] for record in records) == [301, 302]
    requests = _graphql_requests(requests_mock)
    assert len(requests) == 2
    assert "pullRequests(" in json.loads(requests[1].body)["query"]
    assert _variables(requests[1]) == {
        "owner": REPOSITORY.split("/")[0],
        "name": REPOSITORY.split("/")[1],
        "after": "LIST_CUR",
        "first": 100,
    }


def test_pull_request_comment_reactions_reduces_the_page_size_on_gateway_timeout(rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    requests_mock.post(
        GRAPHQL_URL,
        [
            {"status_code": 502, "json": {"message": "Bad Gateway"}},
            {"json": _deep_listing([])},
        ],
    )

    records, error = _read(_config(), "pull_request_comment_reactions")

    assert error is None
    assert records == []
    assert [_variables(request)["first"] for request in _graphql_requests(requests_mock)] == [100, 50]


# --- Default page size ------------------------------------------------------------------


@pytest.mark.parametrize(
    "stream_name, envelope",
    [
        pytest.param("reviews", lambda: _reviews_listing([]), id="reviews"),
        pytest.param("issue_reactions", lambda: _issues_listing([]), id="issue_reactions"),
        pytest.param("pull_request_comment_reactions", lambda: _deep_listing([]), id="pull_request_comment_reactions"),
    ],
)
def test_non_large_graphql_streams_use_the_default_page_size(stream_name, envelope, rate_limit_mock_response, requests_mock):
    """Only `releases` and `pull_request_stats` were `large_stream = True` in the legacy code.
    Every other GraphQL stream ran at constants.DEFAULT_PAGE_SIZE, so migrating them at 10 was
    a 10x increase in GraphQL requests -- against the same resolver deadline that makes those
    requests fail."""
    _mock_repository_resolution(requests_mock)
    requests_mock.post(GRAPHQL_URL, json=envelope())

    _read(_config(), stream_name)

    assert _variables(_graphql_requests(requests_mock)[0])["first"] == 100


_UNAUTHORIZED = {"status_code": 401, "json": {"message": "Bad credentials"}}


@patch("time.sleep")
def test_graphql_401_on_a_refreshing_source_refreshes_once_and_retries(sleep_mock, requests_mock):
    """GraphQL streams share `unauthorized_fail_filter`: a token GitHub rejects before its saved
    expiry is refreshed and the query is retried."""
    _mock_repository_resolution(requests_mock)
    graphql = requests_mock.post(GRAPHQL_URL, [_UNAUTHORIZED, {"json": _repository_envelope("releases", [_release_node()])}])
    refresh = requests_mock.post(
        "https://github.com/login/oauth/access_token",
        json={"access_token": "new-access-token", "expires_in": 28800, "refresh_token": "new-refresh-token", "token_type": "bearer"},
    )
    config = _config(
        credentials={
            "option_title": "OAuth Credentials",
            "access_token": "stored-access-token",
            "client_id": "client-id",
            "client_secret": "client-secret",
            "refresh_token": "stored-refresh-token",
            "token_expiry_date": "2099-01-01T00:00:00Z",
        }
    )

    records, error = _read(config, "releases")

    assert error is None
    assert len(records) == 1
    assert refresh.call_count == 1
    assert graphql.call_count == 2
    assert graphql.last_request.headers["Authorization"] == "Bearer new-access-token"


@patch("time.sleep")
def test_graphql_401_on_a_token_source_fails_at_once_with_the_credentials_message(sleep_mock, rate_limit_mock_response, requests_mock):
    _mock_repository_resolution(requests_mock)
    graphql = requests_mock.post(GRAPHQL_URL, **_UNAUTHORIZED)

    messages, error = _read_messages(_config(), "releases")

    assert graphql.call_count == 1
    assert not sleep_mock.called
    trace_messages = [message.trace.error.message for message in messages if message.type == Type.TRACE and message.trace.error]
    failure = " ".join(trace_messages) + (str(getattr(error, "message", "")) if error else "")
    assert "GitHub authentication failed (HTTP 401)" in failure
