# Copyright (c) 2027 Airbyte, Inc., all rights reserved.

"""Unit tests for the streams that follow Square's `cursor` and have no other pagination test."""

import json
from urllib.parse import parse_qs, urlsplit

import pytest
import requests_mock
from _helpers import get_source

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


_CONFIG = {
    "credentials": {
        "auth_type": "API Key",
        "api_key": "test_api_key",
    },
    "is_sandbox": False,
    "start_date": "2021-01-01",
    "include_deleted_objects": False,
}

_BASE_URL = "https://connect.squareup.com/v2"

# stream, method, path, field with the records, key of a record, largest `limit` Square accepts
_STREAMS = [
    ("team_members", "POST", "/team-members/search", "team_members", "id", 200),
    ("team_member_wages", "GET", "/labor/team-member-wages", "team_member_wages", "id", 200),
    ("inventory", "POST", "/inventory/counts/batch-retrieve", "counts", "catalog_object_id", 1000),
    ("cash_drawers", "GET", "/cash-drawers/shifts", "cash_drawer_shifts", "id", 1000),
    ("loyalty", "POST", "/loyalty/accounts/search", "loyalty_accounts", "id", 200),
]


def _options(request) -> dict:
    """The options of a request: in the body of a POST, in the query string of a GET."""
    if request.method == "POST":
        assert not request.query
        return json.loads(request.text)
    return {name: values[0] for name, values in parse_qs(urlsplit(request.url).query).items()}


def _sync(stream_name: str):
    source = get_source(config=_CONFIG)
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
    return read(source, _CONFIG, catalog)


@pytest.mark.parametrize("stream, method, path, field, key, limit", _STREAMS, ids=[row[0] for row in _STREAMS])
@pytest.mark.parametrize("page_count", [1, 3])
def test_stream_reads_every_page(page_count, stream, method, path, field, key, limit):
    locations = ["LOC1", "LOC2"] if stream == "cash_drawers" else [None]
    requests_sent = []

    def respond(request, context):
        options = _options(request)
        requests_sent.append(options)
        page = int(options.get("cursor", "page-1").removeprefix("page-"))
        prefix = f"{options['location_id']}-" if "location_id" in options else ""
        response = {field: [{key: f"{prefix}{page}-{i}"} for i in range(2)]}
        if page < page_count:
            response["cursor"] = f"page-{page + 1}"
        return response

    with requests_mock.Mocker() as mocker:
        mocker.get(f"{_BASE_URL}/locations", json={"locations": [{"id": location} for location in locations]})
        mocker.register_uri(method, f"{_BASE_URL}{path}", json=respond)
        output = _sync(stream)

    pages = range(1, page_count + 1)
    assert [record.record.data[key] for record in output.records] == [
        f"{location}-{page}-{i}" if location else f"{page}-{i}" for location in locations for page in pages for i in range(2)
    ]
    assert [(options.get("location_id"), options.get("cursor")) for options in requests_sent] == [
        (location, None if page == 1 else f"page-{page}") for location in locations for page in pages
    ]
    assert {int(options["limit"]) for options in requests_sent} == {limit}
    if stream == "team_member_wages":
        assert {(options["sort_field"], options["sort_order"]) for options in requests_sent} == {("CREATED_AT", "ASC")}
