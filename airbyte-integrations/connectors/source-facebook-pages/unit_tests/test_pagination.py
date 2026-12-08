#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

"""Mocked reads through `facebook_post_paginator` with Graph API responses that do and don't carry a `paging` object."""

from typing import Any
from urllib.parse import parse_qs, urlparse

import pytest
import requests_mock as rm
from source_facebook_pages.source import SourceFacebookPages

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read


CONFIG = {"page_id": "1", "access_token": "token"}
ACCESS_TOKEN_URL = "https://graph.facebook.com/1?fields=access_token&access_token=token"
GRAPH_URL = "https://graph.facebook.com/v26.0"
FEED_URL = f"{GRAPH_URL}/1/feed"


def _read(stream: str, responses: dict[str, list[dict[str, Any]]]) -> tuple[EntrypointOutput, dict[str, list[dict[str, list[str]]]]]:
    """Read `stream` while each URL returns its bodies in order; also return the query string of every request per URL."""
    catalog = CatalogBuilder().with_stream(stream, SyncMode.full_refresh).build()
    with rm.Mocker() as m:
        m.get(ACCESS_TOKEN_URL, json={"access_token": "access"})
        mocks = {url: m.get(url, [{"json": body} for body in bodies]) for url, bodies in responses.items()}
        output = read(SourceFacebookPages(catalog=catalog, config=CONFIG), CONFIG, catalog)
        queries = {url: [parse_qs(urlparse(request.url).query) for request in mock.request_history] for url, mock in mocks.items()}
    return output, queries


@pytest.mark.parametrize(
    "stream,url",
    [
        ("post", FEED_URL),
        ("post_insights", FEED_URL),
        ("video_insights", f"{GRAPH_URL}/1/videos"),
        ("reel_insights", f"{GRAPH_URL}/1/video_reels"),
        ("reels", f"{GRAPH_URL}/1/video_reels"),
        ("rating", f"{GRAPH_URL}/1/ratings"),
    ],
)
def test_response_without_paging_ends_pagination(stream: str, url: str) -> None:
    output, queries = _read(stream, {url: [{"data": []}]})

    assert not output.errors
    assert len(queries[url]) == 1


def test_cursor_is_followed_until_a_page_without_paging() -> None:
    first_page = {
        "data": [{"id": "1_1", "created_time": "2024-01-01T00:00:00+0000"}],
        "paging": {"cursors": {"before": "cursor_0", "after": "cursor_1"}, "next": f"{FEED_URL}?after=cursor_1"},
    }
    last_page = {"data": [{"id": "1_2", "created_time": "2024-01-01T00:00:00+0000"}]}

    output, queries = _read("post", {FEED_URL: [first_page, last_page]})

    assert not output.errors
    assert [message.record.data["id"] for message in output.records] == ["1_1", "1_2"]
    assert [query.get("after") for query in queries[FEED_URL]] == [None, ["cursor_1"]]


def test_reels_follow_the_cursor_and_normalize_dates() -> None:
    reels_url = f"{GRAPH_URL}/1/video_reels"
    first_page = {
        "data": [
            {
                "id": "10",
                "created_time": "2024-01-01T00:00:00+0000",
                "updated_time": "2024-01-02T03:04:05+0000",
                "backdated_time": "2023-12-31T00:00:00+0000",
            }
        ],
        "paging": {"cursors": {"before": "cursor_0", "after": "cursor_1"}, "next": f"{reels_url}?after=cursor_1"},
    }

    output, queries = _read("reels", {reels_url: [first_page, {"data": [{"id": "11"}]}]})

    assert not output.errors
    assert [message.record.data["id"] for message in output.records] == ["10", "11"]
    assert [query.get("after") for query in queries[reels_url]] == [None, ["cursor_1"]]
    reel = output.records[0].record.data
    assert [reel["created_time"], reel["updated_time"], reel["backdated_time"]] == [
        "2024-01-01T00:00:00+00:00",
        "2024-01-02T03:04:05+00:00",
        "2023-12-31T00:00:00+00:00",
    ]


def test_paging_without_next_stops_after_one_request() -> None:
    last_page = {
        "data": [{"id": "1_1", "created_time": "2024-01-01T00:00:00+0000"}],
        "paging": {"cursors": {"before": "cursor_0", "after": "cursor_1"}},
    }

    output, queries = _read("post", {FEED_URL: [last_page, {"data": []}]})

    assert not output.errors
    assert len(output.records) == 1
    assert len(queries[FEED_URL]) == 1


def test_comment_stream_pages_through_comments_when_responses_have_no_paging() -> None:
    comments_with_two_pages = f"{GRAPH_URL}/1_10/comments"
    comments_empty = f"{GRAPH_URL}/1_11/comments"
    first_page = {
        "data": [{"id": "c1"}],
        "paging": {"cursors": {"before": "cursor_0", "after": "cursor_c1"}, "next": f"{comments_with_two_pages}?after=cursor_c1"},
    }

    output, queries = _read(
        "comment",
        {
            FEED_URL: [{"data": [{"id": "1_10"}, {"id": "1_11"}]}],
            comments_with_two_pages: [first_page, {"data": [{"id": "c2"}]}],
            comments_empty: [{"data": []}],
        },
    )

    assert not output.errors
    assert sorted((message.record.data["post_id"], message.record.data["id"]) for message in output.records) == [
        ("1_10", "c1"),
        ("1_10", "c2"),
    ]
    assert [query.get("after") for query in queries[comments_with_two_pages]] == [None, ["cursor_c1"]]
    assert len(queries[comments_empty]) == 1
