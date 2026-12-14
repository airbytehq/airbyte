#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

"""Behavior of the server-side incremental REST streams migrated to the manifest.

`comments`, `issues` and `review_comments` were the connector's `IncrementalMixin` streams:
`GithubStream` sliced on the resolved repository list, sent `since=max(start_date, state)` so
GitHub filtered by `updated_at` server-side, paginated on the `rel="next"` link header, stamped
`repository` onto every record and renamed the `+1`/`-1` reaction counts. Each test below asserts
parity with that implementation.

The shared repo-scoped error contract (404/403/409/410 skip the repository, 502 fails the stream,
secondary-limit 403 is retried) is pinned once in `test_manifest_repo_scoped_streams.py`; these
three streams reuse the same `skip_inaccessible_error_handler`, so only `comments`'s raised retry
budget is re-asserted here.
"""

import json
import logging
import time
from unittest.mock import patch
from urllib.parse import parse_qs, urlparse

import pytest
import requests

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
from airbyte_cdk.sources.streams.call_rate import HttpAPIBudget

from .utils import make_source


# (stream name, endpoint segment under repos/{repository}/)
MIGRATED_STREAMS = [
    ("comments", "issues/comments"),
    ("issues", "issues"),
    ("review_comments", "pulls/comments"),
]
_EXPECTED_PER_PAGE = {"comments": "10", "issues": "10", "review_comments": "100"}

_TOKEN_CONFIG = {"credentials": {"personal_access_token": "token"}}
_START_DATE = "2022-02-02T10:10:01Z"


def _config(*repositories, **overrides):
    return {**_TOKEN_CONFIG, "repositories": list(repositories), "start_date": _START_DATE, **overrides}


def _catalog(*stream_names):
    return ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(
                    name=stream_name,
                    json_schema={},
                    supported_sync_modes=[SyncMode.full_refresh, SyncMode.incremental],
                ),
                sync_mode=SyncMode.incremental,
                destination_sync_mode=DestinationSyncMode.append,
            )
            for stream_name in stream_names
        ]
    )


def _read_messages(config, *stream_names, state=None):
    catalog = _catalog(*stream_names)
    source = make_source(config=dict(config), catalog=catalog, state=state)
    messages, error = [], None
    try:
        # Appended one at a time so the messages emitted before a failure are still available.
        for message in source.read(logging.getLogger("airbyte"), dict(config), catalog, state or []):
            messages.append(message)
    except Exception as exc:  # noqa: BLE001 - the assertions inspect the failure
        error = exc
    return messages, error


def _read(config, stream_name, state=None):
    messages, error = _read_messages(config, stream_name, state=state)
    records = [message.record.data for message in messages if message.type == Type.RECORD]
    statuses = [
        message.trace.stream_status.status.value for message in messages if message.type == Type.TRACE and message.trace.stream_status
    ]
    states = [message.state for message in messages if message.type == Type.STATE]
    return records, statuses, states, error


def _mock_repository_resolution(requests_mock, *repositories):
    """Explicit `org/repo` entries resolve through the manifest's `repository_stats` stream."""
    for index, repository in enumerate(repositories, start=1):
        requests_mock.get(
            f"https://api.github.com/repos/{repository}",
            json={"id": index, "full_name": repository, "organization": {"login": repository.split("/")[0]}},
        )


def _legacy_state(stream_name, **per_repository_cursor):
    """The state shape the Python streams wrote: `{repository: {updated_at: ...}}`."""
    return [
        AirbyteStateMessage(
            type=AirbyteStateType.STREAM,
            stream=AirbyteStreamState(
                stream_descriptor=StreamDescriptor(name=stream_name),
                stream_state=AirbyteStateBlob({repository: {"updated_at": cursor} for repository, cursor in per_repository_cursor.items()}),
            ),
        )
    ]


def _next_link(url):
    return {"Link": f'<{url}>; rel="next"'}


def _listings(requests_mock, endpoint):
    return [request for request in requests_mock.request_history if request.path.endswith(f"/{endpoint}")]


def _sleep_times(sleep_mock):
    return [call.args[0] for call in sleep_mock.call_args_list]


@pytest.mark.parametrize(("stream_name", "endpoint"), MIGRATED_STREAMS)
def test_stream_reads_every_repository_and_injects_repository(stream_name, endpoint, rate_limit_mock_response, requests_mock):
    config = _config("airbytehq/airbyte", "docker/compose")
    _mock_repository_resolution(requests_mock, *config["repositories"])
    for repository in config["repositories"]:
        requests_mock.get(
            f"https://api.github.com/repos/{repository}/{endpoint}",
            json=[{"id": 1, "updated_at": "2022-03-01T00:00:00Z"}, {"id": 2, "updated_at": "2022-03-02T00:00:00Z"}],
        )

    records, statuses, _, error = _read(config, stream_name)

    assert error is None
    assert statuses[-1] == "COMPLETE"
    assert len(records) == 4
    # `repository` is absent from the GitHub payload, so it can only come from the manifest's
    # AddFields transformation — the replacement for `GithubStream.transform` (streams.py).
    assert sorted({record["repository"] for record in records}) == ["airbytehq/airbyte", "docker/compose"]


@pytest.mark.parametrize(("stream_name", "endpoint"), MIGRATED_STREAMS)
def test_endpoint_path_matches_legacy(stream_name, endpoint, rate_limit_mock_response, requests_mock):
    """Two of the three paths do not follow from the stream name: `comments` reads
    `issues/comments` (plain `comments` is `commit_comments`) and `review_comments` reads
    `pulls/comments`. Legacy overrode `path()` for both."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    requests_mock.get(f"https://api.github.com/repos/docker/compose/{endpoint}", json=[{"id": 1, "updated_at": "2022-03-01T00:00:00Z"}])

    records, _, _, error = _read(config, stream_name)

    assert error is None
    assert len(records) == 1
    assert [request.path for request in _listings(requests_mock, endpoint)] == [f"/repos/docker/compose/{endpoint}"]


@pytest.mark.parametrize(("stream_name", "endpoint"), MIGRATED_STREAMS)
def test_start_date_is_sent_as_since_on_a_first_sync(stream_name, endpoint, rate_limit_mock_response, requests_mock):
    """`since` is the whole point of this group: GitHub filters by `updated_at >= since`
    server-side, so losing the parameter would make every sync a full re-read."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    requests_mock.get(f"https://api.github.com/repos/docker/compose/{endpoint}", json=[])

    _, _, _, error = _read(config, stream_name)

    assert error is None
    assert [request.qs["since"] for request in _listings(requests_mock, endpoint)] == [[_START_DATE.lower()]]


@pytest.mark.parametrize(("stream_name", "endpoint"), MIGRATED_STREAMS)
def test_missing_start_date_sends_2008(stream_name, endpoint, rate_limit_mock_response, requests_mock):
    """Legacy sent no `since` at all with no `start_date` (`get_starting_point` returned "").
    `DatetimeBasedCursor` requires a start, so the manifest falls back to 2008-01-01, which predates
    every GitHub repository and selects the same records. Not the epoch: GitHub answers
    `since=1970-01-01T00:00:00Z` on the issues endpoint with an empty list. A present-but-null
    `start_date` must take that path too rather than rendering as the literal "None"."""
    config = {**_config("docker/compose"), "start_date": None}
    _mock_repository_resolution(requests_mock, "docker/compose")
    requests_mock.get(f"https://api.github.com/repos/docker/compose/{endpoint}", json=[])

    _, _, _, error = _read(config, stream_name)

    assert error is None
    assert [request.qs["since"] for request in _listings(requests_mock, endpoint)] == [["2008-01-01t00:00:00z"]]


@pytest.mark.parametrize(("stream_name", "endpoint"), MIGRATED_STREAMS)
def test_emitted_state_is_per_repository_and_resumes_the_next_sync(stream_name, endpoint, rate_limit_mock_response, requests_mock):
    """The cursor must be tracked per repository, not globally: legacy kept one `updated_at` per
    repository, and a single shared value would skip records in every repository but the most
    recently updated one."""
    config = _config("airbytehq/airbyte", "docker/compose")
    _mock_repository_resolution(requests_mock, *config["repositories"])
    requests_mock.get(
        f"https://api.github.com/repos/airbytehq/airbyte/{endpoint}",
        json=[{"id": 1, "updated_at": "2022-03-01T00:00:00Z"}],
    )
    requests_mock.get(
        f"https://api.github.com/repos/docker/compose/{endpoint}",
        json=[{"id": 2, "updated_at": "2022-04-01T00:00:00Z"}],
    )

    _, _, states, error = _read(config, stream_name)

    assert error is None
    assert states, f"the {stream_name} stream emitted no state message"
    assert sorted(states[-1].stream.stream_state.states, key=lambda entry: entry["partition"]["repository"]) == [
        {"partition": {"repository": "airbytehq/airbyte"}, "cursor": {"updated_at": "2022-03-01T00:00:00Z"}},
        {"partition": {"repository": "docker/compose"}, "cursor": {"updated_at": "2022-04-01T00:00:00Z"}},
    ]

    _, _, _, error = _read(config, stream_name, state=[states[-1]])

    assert error is None
    # Each repository resumes from its own cursor, exactly as `get_starting_point` did.
    assert sorted(request.qs["since"][0] for request in _listings(requests_mock, endpoint)[-2:]) == [
        "2022-03-01t00:00:00z",
        "2022-04-01t00:00:00z",
    ]


@pytest.mark.parametrize(("stream_name", "endpoint"), MIGRATED_STREAMS)
def test_legacy_state_migrates_to_per_partition_state(stream_name, endpoint, rate_limit_mock_response, requests_mock):
    """Existing connections carry `{repository: {updated_at: ...}}`. Without
    `LegacyToPerPartitionStateMigration` the CDK would not recognise it, drop it, and re-read
    every repository from `start_date`."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    requests_mock.get(f"https://api.github.com/repos/docker/compose/{endpoint}", json=[])

    state = _legacy_state(stream_name, **{"docker/compose": "2025-06-01T00:00:00Z"})
    _, _, states, error = _read(config, stream_name, state=state)

    assert error is None
    assert [request.qs["since"] for request in _listings(requests_mock, endpoint)] == [["2025-06-01t00:00:00z"]]
    assert states[-1].stream.stream_state.states == [
        {"partition": {"repository": "docker/compose"}, "cursor": {"updated_at": "2025-06-01T00:00:00Z"}}
    ]


@pytest.mark.parametrize(
    "page_size_config",
    [
        pytest.param({}, id="no_config"),
        pytest.param({"page_size_for_large_streams": 42}, id="deprecated_key_present"),
        pytest.param({"page_size_for_large_streams": None}, id="deprecated_key_null"),
    ],
)
@pytest.mark.parametrize(("stream_name", "endpoint"), MIGRATED_STREAMS)
def test_page_size_is_the_large_stream_page_size(stream_name, endpoint, page_size_config, rate_limit_mock_response, requests_mock):
    """`comments` and `issues` retain the reduced page size; `review_comments` overrides it
    with 100. The deprecated `page_size_for_large_streams` key stays inert.

    The key left the spec in 1.0.1, so a config still carrying it was set through the API or
    Terraform, and a null there used to reach GitHub as `per_page=None`."""
    config = _config("docker/compose", **page_size_config)
    _mock_repository_resolution(requests_mock, "docker/compose")
    requests_mock.get(f"https://api.github.com/repos/docker/compose/{endpoint}", json=[])

    _, _, _, error = _read(config, stream_name)

    assert error is None
    assert [request.qs["per_page"] for request in _listings(requests_mock, endpoint)] == [[_EXPECTED_PER_PAGE[stream_name]]]


def test_review_comments_requests_100_per_page(rate_limit_mock_response, requests_mock):
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    url = "https://api.github.com/repos/docker/compose/pulls/comments"
    requests_mock.get(
        url,
        [
            {
                "json": [{"id": 1, "updated_at": "2022-03-01T00:00:00Z"}],
                "headers": _next_link(f"{url}?per_page=100&page=2&since={_START_DATE}"),
            },
            {"json": [{"id": 2, "updated_at": "2022-03-02T00:00:00Z"}]},
        ],
    )

    records, _, _, error = _read(config, "review_comments")

    assert error is None
    assert [record["id"] for record in records] == [1, 2]
    listings = _listings(requests_mock, "pulls/comments")
    assert len(listings) == 2
    assert [request.qs["per_page"] for request in listings] == [["100"], ["100"]]


@pytest.mark.parametrize(("stream_name", "endpoint"), MIGRATED_STREAMS)
def test_pagination_follows_link_header(stream_name, endpoint, rate_limit_mock_response, requests_mock):
    """GitHub's end-of-data signal is the absence of `rel="next"`, not a short page — and every
    page must keep carrying `since`, or page 2 would be unfiltered."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    requests_mock.get(
        f"https://api.github.com/repos/docker/compose/{endpoint}",
        [
            {
                "json": [{"id": 1, "updated_at": "2022-03-01T00:00:00Z"}],
                "headers": _next_link(f"https://api.github.com/repos/docker/compose/{endpoint}?page=2"),
            },
            {"json": [{"id": 2, "updated_at": "2022-03-02T00:00:00Z"}]},
        ],
    )

    records, _, _, error = _read(config, stream_name)

    assert error is None
    assert [record["id"] for record in records] == [1, 2]
    listings = _listings(requests_mock, endpoint)
    assert [request.qs.get("page") for request in listings] == [None, ["2"]]
    assert all(request.qs["since"] == [_START_DATE.lower()] for request in listings)


@pytest.mark.parametrize(("stream_name", "endpoint"), MIGRATED_STREAMS)
def test_pagination_follows_next_link_with_after_cursor(stream_name, endpoint, rate_limit_mock_response, requests_mock):
    """Regression test for GitHub's large-dataset HTTP 422: past GitHub's result-set threshold the
    `rel="next"` link carries an opaque `after` cursor, and re-requesting with `page=N` alone is
    rejected with "Pagination with the page parameter is not supported for large datasets".
    The whole next URL must be followed, with `after` decoded exactly once."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    page_size = _EXPECTED_PER_PAGE[stream_name]
    next_url = (
        f"https://api.github.com/repositories/1/{endpoint}"
        f"?per_page={page_size}&state=all&sort=updated&direction=asc&since=2022-02-02T10%3A10%3A01Z"
        "&page={page}&after={cursor}"
    )
    after_cursors = {
        2: "Y3Vyc29yOnYyOpLPAAABgJu9UEjOQuMqZQ==",
        3: "Y3Vyc29yOnYyOpLPAAABgJ910CDOSSsTvQ==",
    }
    requests_mock.get(
        f"https://api.github.com/repos/docker/compose/{endpoint}",
        [
            {
                "json": [{"id": 1, "updated_at": "2022-03-01T00:00:00Z"}],
                "headers": _next_link(next_url.format(page=2, cursor="Y3Vyc29yOnYyOpLPAAABgJu9UEjOQuMqZQ%3D%3D")),
            },
            # Reached only when the paginator re-requests the stream path with `page=2` instead
            # of following the next URL — the pre-fix behaviour this test guards against.
            {"json": [{"id": 99, "updated_at": "2022-03-09T00:00:00Z"}]},
        ],
    )
    requests_mock.get(
        f"https://api.github.com/repositories/1/{endpoint}",
        [
            {
                "json": [{"id": 2, "updated_at": "2022-03-02T00:00:00Z"}],
                "headers": _next_link(next_url.format(page=3, cursor="Y3Vyc29yOnYyOpLPAAABgJ910CDOSSsTvQ%3D%3D")),
            },
            {"json": [{"id": 3, "updated_at": "2022-03-03T00:00:00Z"}]},
        ],
    )

    records, _, _, error = _read(config, stream_name)

    assert error is None
    assert [record["id"] for record in records] == [1, 2, 3]
    listings = _listings(requests_mock, endpoint)
    assert len(listings) == 3
    for page, request in zip((2, 3), listings[1:]):
        assert request.path == f"/repositories/1/{endpoint}"
        assert "%253D" not in request.url
        query = parse_qs(urlparse(request.url).query)
        assert query["after"] == [after_cursors[page]]
        assert query["page"] == [str(page)]
        # The requester's request_parameters are appended on top of the ones already in the next
        # URL with identical values; GitHub accepts the duplication.
        assert set(query["since"]) == {_START_DATE}
        assert set(query["state"]) == {"all"}
        assert set(query["sort"]) == {"updated"}
        assert set(query["direction"]) == {"asc"}
        assert set(query["per_page"]) == {page_size}


def test_issues_sends_the_legacy_base_params(rate_limit_mock_response, requests_mock):
    """`Issues.stream_base_params`. `state=all` is the load-bearing one: without it GitHub
    returns open issues only and every closed issue silently disappears from the stream."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    requests_mock.get("https://api.github.com/repos/docker/compose/issues", json=[])

    _, _, _, error = _read(config, "issues")

    assert error is None
    (request,) = _listings(requests_mock, "issues")
    assert request.qs["state"] == ["all"]
    assert request.qs["sort"] == ["updated"]
    assert request.qs["direction"] == ["asc"]
    # Restating `request_parameters` on the stream replaces the requester's dict rather than
    # merging into it, so `per_page` has to be restated with it.
    assert request.qs["per_page"] == ["10"]


@pytest.mark.parametrize(("stream_name", "endpoint"), MIGRATED_STREAMS)
def test_reaction_counts_are_renamed(stream_name, endpoint, rate_limit_mock_response, requests_mock):
    """`GithubStream.transform` renamed `+1`/`-1` to `plus_one`/`minus_one` and popped the
    originals. The inline `reactions` schema declares only the renamed keys, so dropping
    the rename would lose both counts."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    requests_mock.get(
        f"https://api.github.com/repos/docker/compose/{endpoint}",
        json=[
            {
                "id": 1,
                "updated_at": "2022-03-01T00:00:00Z",
                "reactions": {"total_count": 5, "+1": 2, "-1": 1, "heart": 2},
            }
        ],
    )

    records, _, _, error = _read(config, stream_name)

    assert error is None
    (reactions,) = [record["reactions"] for record in records]
    assert reactions == {"total_count": 5, "plus_one": 2, "minus_one": 1, "heart": 2}


@pytest.mark.parametrize(
    ("reactions", "expected"),
    [
        pytest.param({"total_count": 0, "+1": 0, "-1": 0}, {"total_count": 0, "plus_one": 0, "minus_one": 0}, id="zero_counts_are_kept"),
        pytest.param({"total_count": 3, "heart": 3}, {"total_count": 3, "heart": 3}, id="absent_counts_are_not_invented"),
        pytest.param({}, {}, id="empty_reactions_object_is_left_alone"),
    ],
)
def test_reaction_rename_edge_cases(reactions, expected, rate_limit_mock_response, requests_mock):
    """A count of 0 renders as "0" and must survive the `value is not none` condition, and a
    record with no `+1`/`-1` must not gain them — `dpath.new` would otherwise create the keys
    (and the parent object) out of nothing."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    requests_mock.get(
        "https://api.github.com/repos/docker/compose/issues/comments",
        json=[{"id": 1, "updated_at": "2022-03-01T00:00:00Z", "reactions": reactions}],
    )

    records, _, _, error = _read(config, "comments")

    assert error is None
    assert [record["reactions"] for record in records] == [expected]


def test_reaction_less_record_does_not_gain_a_reactions_object(rate_limit_mock_response, requests_mock):
    """Legacy's transform was guarded by `if "reactions" in record and record["reactions"]`."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    requests_mock.get(
        "https://api.github.com/repos/docker/compose/pulls/comments",
        json=[{"id": 1, "updated_at": "2022-03-01T00:00:00Z"}],
    )

    records, _, _, error = _read(config, "review_comments")

    assert error is None
    assert "reactions" not in records[0]


_JSON_HEADERS = {"Content-Type": "application/json; charset=utf-8"}
_TRUNCATED_PAGE = '[{"id": 2, "updated_at": "2022-03-02T00:0'


@patch("time.sleep")
@pytest.mark.parametrize("body", [_TRUNCATED_PAGE, ""], ids=["truncated_body", "empty_body"])
def test_unparseable_page_is_retried_instead_of_ending_the_partition(sleep_mock, body, rate_limit_mock_response, requests_mock):
    """airbytehq/oncall#13264 on the REST side. The CDK reads a body it cannot parse as `{}`, so
    `success_filter` used to accept a cut-off 200 and the page yielded no records. Its headers
    arrive intact, so the `Link` header still led to page 3: that one page was dropped and the sync
    reported success. `review_comments` is not cached, so the retry reaches GitHub and the page is
    read."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    url = "https://api.github.com/repos/docker/compose/pulls/comments"
    # Keyed by `page`, consumed in order: page 2 is cut off once, then served whole.
    pages = {
        "1": [([{"id": 1, "updated_at": "2022-03-01T00:00:00Z"}], _next_link(f"{url}?page=2"))],
        "2": [
            (body, {**_JSON_HEADERS, **_next_link(f"{url}?page=3")}),
            ([{"id": 2, "updated_at": "2022-03-02T00:00:00Z"}], _next_link(f"{url}?page=3")),
        ],
        "3": [([{"id": 3, "updated_at": "2022-03-03T00:00:00Z"}], {})],
    }

    def respond(request, context):
        queue = pages[(request.qs.get("page") or ["1"])[0]]
        content, headers = queue.pop(0) if len(queue) > 1 else queue[0]
        context.headers.update(headers)
        return content if isinstance(content, str) else json.dumps(content)

    requests_mock.get(url, text=respond)

    records, statuses, _, error = _read(config, "review_comments")

    assert error is None
    assert statuses[-1] == "COMPLETE"
    assert [record["id"] for record in records] == [1, 2, 3]
    assert [request.qs.get("page") for request in _listings(requests_mock, "pulls/comments")] == [None, ["2"], ["2"], ["3"]]


@patch("time.sleep")
def test_persistent_unparseable_page_fails_the_stream(sleep_mock, rate_limit_mock_response, requests_mock):
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    listing = requests_mock.get("https://api.github.com/repos/docker/compose/pulls/comments", text=_TRUNCATED_PAGE, headers=_JSON_HEADERS)

    records, statuses, _, error = _read(config, "review_comments")

    assert records == []
    assert statuses[-1] == "INCOMPLETE"
    assert error is not None
    assert listing.call_count == 6  # the first attempt plus the default five retries


@patch("time.sleep")
def test_unparseable_page_on_a_cached_stream_fails_instead_of_ending_the_partition(sleep_mock, rate_limit_mock_response, requests_mock):
    """`issues` has `use_cache: true`, and the CDK request cache stores the cut-off 200, so every
    retry is answered with the same bad page without reaching GitHub. The filter cannot recover
    here within the attempt; what it guarantees is that the attempt fails rather than reporting
    success with that page's records missing."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    url = "https://api.github.com/repos/docker/compose/issues"
    requests_mock.get(
        url,
        [
            {"json": [{"id": 1, "updated_at": "2022-03-01T00:00:00Z"}], "headers": _next_link(f"{url}?page=2")},
            {"text": _TRUNCATED_PAGE, "headers": {**_JSON_HEADERS, **_next_link(f"{url}?page=3")}},
            {"json": [{"id": 3, "updated_at": "2022-03-03T00:00:00Z"}]},
        ],
    )

    _, statuses, _, error = _read(config, "issues")

    assert statuses[-1] == "INCOMPLETE"
    assert error is not None


def test_empty_page_is_still_a_success(rate_limit_mock_response, requests_mock):
    """A valid empty listing (`[]`) is not an unparseable body and must not be retried."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    listing = requests_mock.get("https://api.github.com/repos/docker/compose/issues", json=[], headers=_JSON_HEADERS)

    records, statuses, _, error = _read(config, "issues")

    assert error is None
    assert records == []
    assert statuses[-1] == "COMPLETE"
    assert listing.call_count == 1


@patch("time.sleep")
def test_comments_retries_seven_times(sleep_mock, rate_limit_mock_response, requests_mock):
    """`Comments.max_retries = 7`, against the base 5 every other repo-scoped stream used.
    `DefaultErrorHandler` defaults to 5, so `comments_error_handler` exists only to keep this."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    listing = requests_mock.get(
        "https://api.github.com/repos/docker/compose/issues/comments",
        status_code=502,
        json={"message": "Server Error"},
    )

    _, statuses, _, error = _read(config, "comments")

    assert statuses[-1] == "INCOMPLETE"
    assert error is not None
    assert listing.call_count == 8  # the first attempt plus seven retries


@patch("time.sleep")
def test_review_comments_retries_five_times(sleep_mock, rate_limit_mock_response, requests_mock):
    """The raised budget is `comments`-only; the other two keep the CDK default, which matches
    the `GithubStreamABC.max_retries` they inherited."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    listing = requests_mock.get(
        "https://api.github.com/repos/docker/compose/pulls/comments",
        status_code=502,
        json={"message": "Server Error"},
    )

    _, statuses, _, error = _read(config, "review_comments")

    assert statuses[-1] == "INCOMPLETE"
    assert error is not None
    assert listing.call_count == 6  # the first attempt plus five retries


@patch("time.sleep")
def test_review_comments_500_with_reset_header_uses_exponential_backoff(sleep_mock, rate_limit_mock_response, requests_mock):
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    requests_mock.get(
        "https://api.github.com/repos/docker/compose/pulls/comments",
        [
            {
                "status_code": 500,
                "headers": {
                    "X-RateLimit-Reset": str(int(time.time()) + 3000),
                    "X-RateLimit-Remaining": "4000",
                },
                "json": {"message": "Server Error"},
            },
            {"json": []},
        ],
    )

    _, statuses, _, error = _read(config, "review_comments")

    assert error is None
    assert statuses[-1] == "COMPLETE"
    assert _sleep_times(sleep_mock)
    assert all(wait < 600 for wait in _sleep_times(sleep_mock))
    assert not any(2990 <= wait <= 3001 for wait in _sleep_times(sleep_mock))


@patch("time.sleep")
def test_review_comments_primary_rate_limit_waits_for_reset(sleep_mock, rate_limit_mock_response, requests_mock):
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    reset_at = int(time.time()) + 3000
    requests_mock.get(
        "https://api.github.com/repos/docker/compose/pulls/comments",
        [
            {
                "status_code": 403,
                "headers": {
                    "X-RateLimit-Remaining": "0",
                    "X-RateLimit-Reset": str(reset_at),
                },
                "json": {"message": "API rate limit exceeded."},
            },
            {"json": []},
        ],
    )

    _, statuses, _, error = _read(config, "review_comments")

    assert error is None
    assert statuses[-1] == "COMPLETE"
    assert any(2990 <= wait <= 3001 for wait in _sleep_times(sleep_mock))


@patch("time.sleep")
def test_review_comments_429_waits_for_retry_after(sleep_mock, rate_limit_mock_response, requests_mock):
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    listing = requests_mock.get(
        "https://api.github.com/repos/docker/compose/pulls/comments",
        [
            {"status_code": 429, "headers": {"Retry-After": "120"}, "json": {"message": "Rate limited"}},
            {"json": []},
        ],
    )

    update_from_response = HttpAPIBudget.update_from_response

    def update_budget(api_budget, request, response):
        if response.status_code != 429:
            update_from_response(api_budget, request, response)

    with patch.object(HttpAPIBudget, "update_from_response", autospec=True, side_effect=update_budget):
        _, statuses, _, error = _read(config, "review_comments")

    assert error is None
    assert statuses[-1] == "COMPLETE"
    assert listing.call_count == 2
    # The CDK adds one second to Retry-After to cover fractional-second differences.
    assert 121 in _sleep_times(sleep_mock)


@pytest.mark.parametrize("status_code", [502, 504])
@patch("time.sleep")
def test_review_comments_headerless_server_errors_use_exponential_backoff(sleep_mock, status_code, rate_limit_mock_response, requests_mock):
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    listing = requests_mock.get(
        "https://api.github.com/repos/docker/compose/pulls/comments",
        status_code=status_code,
        json={"message": "Server Error"},
    )

    _, statuses, _, error = _read(config, "review_comments")

    assert statuses[-1] == "INCOMPLETE"
    assert error is not None
    assert listing.call_count == 6
    assert _sleep_times(sleep_mock)
    assert all(wait < 60 for wait in _sleep_times(sleep_mock))


@patch("time.sleep")
def test_review_comments_read_timeout_uses_exponential_backoff(sleep_mock, rate_limit_mock_response, requests_mock):
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    listing = requests_mock.get(
        "https://api.github.com/repos/docker/compose/pulls/comments",
        exc=requests.exceptions.ReadTimeout("Read timed out"),
    )

    _, statuses, _, error = _read(config, "review_comments")

    assert statuses[-1] == "INCOMPLETE"
    assert error is not None
    assert listing.call_count == 6
    assert _sleep_times(sleep_mock)
    assert all(wait < 60 for wait in _sleep_times(sleep_mock))


@pytest.mark.parametrize(("stream_name", "endpoint"), MIGRATED_STREAMS)
def test_stream_primary_key_and_sync_modes_match_legacy(stream_name, endpoint):
    """`GithubStreamABC.primary_key = "id"` and `cursor_field = "updated_at"`. Changing either
    would make existing destinations deduplicate on a different key."""
    config = _config("docker/compose")
    source = make_source(config=config)
    manifest_streams = {stream.name: stream for stream in source.streams(config=config)}

    airbyte_stream = manifest_streams[stream_name].as_airbyte_stream()
    assert airbyte_stream.source_defined_primary_key == [["id"]]
    assert airbyte_stream.default_cursor_field == ["updated_at"]
    assert set(airbyte_stream.supported_sync_modes) == {SyncMode.full_refresh, SyncMode.incremental}


def test_streams_are_served_by_the_manifest_only(rate_limit_mock_response, requests_mock):
    """The Python `streams()` override must no longer return these three, and `discover` must
    still report each of them exactly once."""
    config = _config("docker/compose")
    _mock_repository_resolution(requests_mock, "docker/compose")
    requests_mock.get("https://api.github.com/repos/docker/compose/branches", json=[{"name": "master"}])

    migrated = {name for name, _ in MIGRATED_STREAMS}
    discovered = [stream.name for stream in make_source(config=dict(config)).discover(logging.getLogger("airbyte"), dict(config)).streams]
    for name in migrated:
        assert discovered.count(name) == 1


def test_comments_two_sync_parity_with_legacy(rate_limit_mock_response, requests_mock):
    """The scenario `test_stream_comments` used to drive through the Python `Comments` class:
    two repositories and three linked pages on the second sync. The legacy test shrank the page
    size to 2 to get them; the pages here come from the mocked `link` headers instead, since the
    page size is no longer configurable.

    Two syncs, and the first sync's state drives the second — the same shape the legacy test
    asserted, with one deliberate difference called out below.
    """
    config = _config("organization/repository", "airbytehq/airbyte")
    _mock_repository_resolution(requests_mock, *config["repositories"])

    # `updated_at` values per repository, ordered ascending, as GitHub serves them.
    data = {
        "organization/repository": [
            {"id": 1, "updated_at": "2022-02-02T10:10:02Z"},
            {"id": 2, "updated_at": "2022-02-02T10:10:04Z"},
            {"id": 3, "updated_at": "2022-02-02T10:12:06Z"},
            {"id": 4, "updated_at": "2022-02-02T10:12:08Z"},
            {"id": 5, "updated_at": "2022-02-02T10:12:10Z"},
            {"id": 6, "updated_at": "2022-02-02T10:12:12Z"},
        ],
        "airbytehq/airbyte": [
            {"id": 1, "updated_at": "2022-02-02T10:11:02Z"},
            {"id": 2, "updated_at": "2022-02-02T10:11:04Z"},
            {"id": 3, "updated_at": "2022-02-02T10:13:06Z"},
            {"id": 4, "updated_at": "2022-02-02T10:13:08Z"},
            {"id": 5, "updated_at": "2022-02-02T10:13:10Z"},
            {"id": 6, "updated_at": "2022-02-02T10:13:12Z"},
        ],
    }

    for repository, records in data.items():
        url = f"https://api.github.com/repos/{repository}/issues/comments"
        second_sync_since = records[1]["updated_at"]
        # First sync: `since` is the config start date and GitHub answers one unlinked page.
        requests_mock.get(f"{url}?per_page=10&since={_START_DATE}", json=records[0:2])
        # Second sync: `since` is the cursor the first sync stored, and the listing is three
        # linked pages. GitHub's `since` is inclusive, so the boundary record comes back.
        requests_mock.get(f"{url}?per_page=10&since={second_sync_since}", json=records[1:3], headers=_next_link(f"{url}?page=2"))
        requests_mock.get(f"{url}?per_page=10&page=2&since={second_sync_since}", json=records[3:5], headers=_next_link(f"{url}?page=3"))
        requests_mock.get(f"{url}?per_page=10&page=3&since={second_sync_since}", json=records[5:])

    records, statuses, states, error = _read(config, "comments")

    assert error is None
    assert statuses[-1] == "COMPLETE"
    assert sorted((record["repository"], record["id"]) for record in records) == [
        ("airbytehq/airbyte", 1),
        ("airbytehq/airbyte", 2),
        ("organization/repository", 1),
        ("organization/repository", 2),
    ]
    assert sorted(states[-1].stream.stream_state.states, key=lambda entry: entry["partition"]["repository"]) == [
        {"partition": {"repository": "airbytehq/airbyte"}, "cursor": {"updated_at": "2022-02-02T10:11:04Z"}},
        {"partition": {"repository": "organization/repository"}, "cursor": {"updated_at": "2022-02-02T10:10:04Z"}},
    ]

    records, statuses, states, error = _read(config, "comments", state=[states[-1]])

    assert error is None
    assert statuses[-1] == "COMPLETE"
    # DELIBERATE DIVERGENCE from the legacy test, which expected ids 3-6 per repository. `since`
    # is inclusive, so id 2 — whose `updated_at` is exactly the stored cursor — is on the first
    # page again. Legacy dropped it in `SemiIncrementalMixin.read_records` (`cursor_value >
    # start_point`, strictly greater); the manifest carries no client-side filter because the
    # CDK's is inclusive at the start and so would not drop it either. The record is unchanged
    # and destinations dedupe it on `id`. See `server_side_since_cursor` in the manifest.
    assert sorted((record["repository"], record["id"]) for record in records) == [
        ("airbytehq/airbyte", 2),
        ("airbytehq/airbyte", 3),
        ("airbytehq/airbyte", 4),
        ("airbytehq/airbyte", 5),
        ("airbytehq/airbyte", 6),
        ("organization/repository", 2),
        ("organization/repository", 3),
        ("organization/repository", 4),
        ("organization/repository", 5),
        ("organization/repository", 6),
    ]
    assert sorted(states[-1].stream.stream_state.states, key=lambda entry: entry["partition"]["repository"]) == [
        {"partition": {"repository": "airbytehq/airbyte"}, "cursor": {"updated_at": "2022-02-02T10:13:12Z"}},
        {"partition": {"repository": "organization/repository"}, "cursor": {"updated_at": "2022-02-02T10:12:12Z"}},
    ]
