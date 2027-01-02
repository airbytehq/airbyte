# Copyright (c) 2027 Airbyte, Inc., all rights reserved.

"""Unit tests for the pagination of `source-gainsight-px`.

`/users` and `/accounts` return a `scrollId`, which can still be set on the last page.
The other lists take a zero-based `pageNumber`. See https://px-apidocs.gainsight.com.
"""

import pytest
import requests_mock
from _helpers import get_source

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


_CONFIG = {"api_key": "test_api_key"}
_BASE_URL = "https://api.aptrinsic.com/v1"


def _sync(stream: str, path: str, respond):
    """Read a stream, and return the number of records and the options of each request."""
    with requests_mock.Mocker() as mocker:
        mocker.get(f"{_BASE_URL}{path}", json=respond)
        catalog = CatalogBuilder().with_stream(stream, SyncMode.full_refresh).build()
        output = read(get_source(config=_CONFIG), _CONFIG, catalog)
        requests_sent = [{name: values[0] for name, values in request.qs.items()} for request in mocker.request_history]

    ids = [record.record.data["id"] for record in output.records]
    assert ids == [str(i) for i in range(len(ids))]
    return len(ids), requests_sent


def _rows(total: int, start: int, size: int) -> list[dict]:
    return [{"id": str(i)} for i in range(start, min(start + size, total))]


@pytest.mark.parametrize("stream", ["users", "accounts"])
@pytest.mark.parametrize(
    "total, request_count",
    [(0, 1), (30, 1), (1000, 2), (2300, 3)],
)
@pytest.mark.parametrize("same_scroll_id", [True, False])
def test_scroll_streams_read_every_page(same_scroll_id, total, request_count, stream):
    served = []

    def respond(request, context):
        size = int(request.qs.get("pagesize", ["25"])[0])
        start = sum(served) if "scrollid" in request.qs else 0
        rows = _rows(total, start, size)
        served.append(len(rows))
        return {stream: rows, "totalHits": total, "scrollId": "scroll" if same_scroll_id else f"scroll-{len(served)}"}

    count, requests_sent = _sync(stream, f"/{stream}", respond)

    assert count == total
    assert [request.get("scrollid") for request in requests_sent] == [
        None if i == 0 else "scroll" if same_scroll_id else f"scroll-{i}" for i in range(request_count)
    ]
    assert {request["pagesize"] for request in requests_sent} == {"1000"}


@pytest.mark.parametrize(
    "stream, path, field",
    [
        ("articles", "/articles", "articleExternalViewList"),
        ("feature", "/feature", "features"),
        ("kcbot", "/kcbot", "kcList"),
        ("segments", "/segment", "segments"),
    ],
)
@pytest.mark.parametrize("total, request_count", [(30, 1), (200, 2), (450, 3)])
def test_page_number_streams_read_every_page(total, request_count, stream, path, field):
    def respond(request, context):
        size = int(request.qs.get("pagesize", ["25"])[0])
        page = int(request.qs.get("pagenumber", ["0"])[0])
        return {field: _rows(total, page * size, size), "pageNumber": page, "isLastPage": (page + 1) * size >= total}

    count, requests_sent = _sync(stream, path, respond)

    assert count == total
    assert [int(request.get("pagenumber", 0)) for request in requests_sent] == list(range(request_count))
    assert {request["pagesize"] for request in requests_sent} == {"200"}
