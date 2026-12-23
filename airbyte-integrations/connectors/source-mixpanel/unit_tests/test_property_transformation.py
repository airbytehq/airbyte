#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

"""
Test case, when custom Export, ExportSchema properties contains names,
that will conflict in further data normalization, like:
`userName` and `username`
"""

from unittest.mock import MagicMock

import pytest
from source_mixpanel.streams import Export

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.declarative.types import StreamSlice

from .utils import get_url_to_mock, init_stream, setup_response


@pytest.fixture
def export_response():
    return setup_response(
        200,
        {
            "event": "Problem event",
            "properties": {
                "distinct_id": "1d694fd9-31a5-4b99-9eef-ae63112063ed",
                "$userName": "1",
                "userName": "2",
                "username": "3",
                "time": 1485302410,
            },
        },
    )


def test_export_stream_conflict_names(requests_mock, export_response, config):
    stream = Export(authenticator=MagicMock(), **config)
    # Remove requests limit for test
    stream.reqs_per_hour_limit = 0
    requests_mock.register_uri("GET", get_url_to_mock(stream), export_response)

    stream_slice = {"start_date": "2017-01-25T00:00:00Z", "end_date": "2017-02-25T00:00:00Z"}
    # read records for single slice
    records = stream.read_records(sync_mode=SyncMode.incremental, stream_slice=stream_slice)
    records = [record for record in records]
    assert len(records) == 1
    record = records[0]

    assert sorted(record.keys()) == sorted(
        [
            "event",
            "distinct_id",
            "userName",
            "_userName",
            "__username",
            "time",
        ]
    )
    assert record["userName"] == "1"
    assert record["_userName"] == "2"
    assert record["__username"] == "3"


def test_export_stream_uses_schema_mapping_for_case_colliding_properties(requests_mock, config):
    stream = Export(authenticator=MagicMock(), **config)
    stream.reqs_per_hour_limit = 0
    requests_mock.register_uri(
        "GET",
        "https://mixpanel.com/api/query/events/properties/top",
        setup_response(200, {"FOO": {}, "foo": {}}),
    )
    requests_mock.register_uri(
        "GET",
        get_url_to_mock(stream),
        setup_response(
            200,
            {
                "event": "Lowercase property only",
                "properties": {"distinct_id": "id", "foo": "value", "time": 1485302410},
            },
        ),
    )

    schema = stream.get_json_schema()
    records = list(
        stream.read_records(
            sync_mode=SyncMode.incremental,
            stream_slice={"start_date": "2017-01-25T00:00:00Z", "end_date": "2017-02-25T00:00:00Z"},
        )
    )

    assert "FOO" in schema["properties"]
    assert "_foo" in schema["properties"]
    assert records[0]["_foo"] == "value"
    assert "foo" not in records[0]


def test_export_stream_keeps_unknown_properties_distinct_from_schema_mapped_names(requests_mock, config):
    stream = Export(authenticator=MagicMock(), **config)
    stream.reqs_per_hour_limit = 0
    requests_mock.register_uri(
        "GET",
        "https://mixpanel.com/api/query/events/properties/top",
        setup_response(200, {"FOO": {}, "foo": {}}),
    )
    requests_mock.register_uri(
        "GET",
        get_url_to_mock(stream),
        setup_response(
            200,
            {
                "event": "Schema and unknown property collision",
                "properties": {"FOO": "upper", "foo": "lower", "_foo": "unknown", "time": 1485302410},
            },
        ),
    )

    stream.get_json_schema()
    record = next(
        iter(
            stream.read_records(
                sync_mode=SyncMode.incremental,
                stream_slice={"start_date": "2017-01-25T00:00:00Z", "end_date": "2017-02-25T00:00:00Z"},
            )
        )
    )

    assert record["FOO"] == "upper"
    assert record["_foo"] == "lower"
    assert record["__foo"] == "unknown"


def test_export_stream_uses_raw_time_for_cursor_when_schema_mapping_renames_time(requests_mock, config):
    stream = Export(authenticator=MagicMock(), **config)
    stream.reqs_per_hour_limit = 0
    requests_mock.register_uri(
        "GET",
        "https://mixpanel.com/api/query/events/properties/top",
        setup_response(200, {"TIME": {}, "time": {}}),
    )
    requests_mock.register_uri(
        "GET",
        get_url_to_mock(stream),
        setup_response(
            200,
            {
                "event": "Case-colliding cursor property",
                "properties": {"TIME": "uppercase", "time": 1485302410},
            },
        ),
    )

    stream.get_json_schema()
    record = next(
        iter(
            stream.read_records(
                sync_mode=SyncMode.incremental,
                stream_slice={"start_date": "2017-01-25T00:00:00Z", "end_date": "2017-02-25T00:00:00Z"},
            )
        )
    )

    assert record["TIME"] == "uppercase"
    assert record["_time"] == "1485302410"
    assert record["time"] == "2017-01-25T00:00:10Z"
