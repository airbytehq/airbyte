# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


_CONFIG = {
    "aws_key_id": "AKIAEXAMPLE",
    "aws_secret_key": "secret",
    "aws_region_name": "us-east-1",
    "start_date": "2026-12-01",
}
_URL = "https://cloudtrail.us-east-1.amazonaws.com/"
_STREAM = "management_events"


def _event(event_id: str, event_time: float) -> dict:
    return {
        "EventId": event_id,
        "EventName": "ConsoleLogin",
        "EventSource": "signin.amazonaws.com",
        "EventTime": event_time,
        "ReadOnly": "false",
        "Username": "user",
        "Resources": [],
        "CloudTrailEvent": "{}",
    }


def _read(get_source, requests_mock, pages):
    # LookupEvents is one POST endpoint. The next page token goes in the request body.
    requests_mock.post(_URL, [{"json": page} for page in pages])
    catalog = CatalogBuilder().with_stream(_STREAM, SyncMode.full_refresh).build()
    return read(get_source(_CONFIG, catalog), _CONFIG, catalog)


def test_records_come_from_the_events_field(get_source, requests_mock):
    pages = [
        {"Events": [_event("a", 1764633600.0), _event("b", 1764637200.0)], "NextToken": "page-2"},
        {"Events": [_event("c", 1764640800.0)]},
    ]

    output = _read(get_source, requests_mock, pages)

    assert [record.record.data["EventId"] for record in output.records] == ["a", "b", "c"]
    assert not output.errors
    bodies = [json.loads(request.body) for request in requests_mock.request_history]
    assert [body.get("NextToken") for body in bodies] == [None, "page-2"]
    assert all(request.headers["x-amz-target"].endswith(".LookupEvents") for request in requests_mock.request_history)
