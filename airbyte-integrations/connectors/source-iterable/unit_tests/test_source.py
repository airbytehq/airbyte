#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import logging
import re

import pendulum
import pytest
import responses
from source_iterable.source import SourceIterable
from source_iterable.streams import IterableExportStream, IterableStream

from airbyte_cdk.models import FailureType, Status, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


@responses.activate
@pytest.mark.parametrize("body, status, expected_streams", [(b"alpha@gmail.com\nbeta@gmail.com", 200, 44)])
def test_source_streams(config, body, status, expected_streams):
    responses.get("https://api.iterable.com/api/lists", json={"lists": [{"id": 1}]})
    responses.add(responses.GET, "https://api.iterable.com/api/lists/getUsers?listId=1", body=body, status=status)

    streams = SourceIterable().streams(config=config)

    assert len(streams) == expected_streams


@responses.activate
@pytest.mark.parametrize(
    "region, expected_url_base",
    [
        pytest.param("US", "https://api.iterable.com/api/", id="us_region"),
        pytest.param("EU", "https://api.eu.iterable.com/api/", id="eu_region"),
    ],
)
def test_source_streams_region_propagation(config, region, expected_url_base):
    responses.get(expected_url_base + "lists", json={"lists": [{"id": 1}]})
    responses.add(responses.GET, expected_url_base + "lists/getUsers?listId=1", body=b"user@example.com", status=200)

    config_with_region = {**config, "region": region}
    streams = SourceIterable().streams(config=config_with_region)

    python_streams = [s for s in streams if isinstance(s, IterableStream)]
    assert len(python_streams) > 0
    for stream in python_streams:
        assert stream.url_base == expected_url_base, f"{stream.name} has url_base={stream.url_base}, expected {expected_url_base}"


@responses.activate
def test_source_check_connection_failed(config):
    responses.get("https://api.iterable.com/api/lists", json={}, status=401)

    assert SourceIterable(config=config).check(logging.getLogger("airbyte"), config=config).status == Status.FAILED


@responses.activate
def test_source_check_connection_ok(config):
    responses.get("https://api.iterable.com/api/lists", json={"lists": [{"id": 1}]})

    assert SourceIterable(config=config).check(logging.getLogger("airbyte"), config=config).status == Status.SUCCEEDED


_READ_CONFIG = {"api_key": "123", "start_date": "2021-04-01T00:00:00Z", "end_date": "2021-04-02T00:00:00Z"}


def _mock_templates():
    responses.get(
        re.compile(r"https://api\.iterable\.com/api/templates\?.*templateType=Base.*messageMedium=Email"),
        json={"templates": [{"templateId": 1, "createdAt": 1618417387119}]},
    )
    responses.get(re.compile(r"https://api\.iterable\.com/api/templates\?.*"), json={"templates": []})


@responses.activate
def test_read_sends_python_and_declarative_streams_to_their_readers():
    responses.get("https://api.iterable.com/api/lists", json={"lists": [{"id": 1, "name": "list"}]})
    _mock_templates()
    catalog = CatalogBuilder().with_stream("lists", SyncMode.full_refresh).with_stream("templates", SyncMode.incremental).build()

    output = read(SourceIterable(catalog=catalog, config=_READ_CONFIG, state=None), _READ_CONFIG, catalog)

    assert not output.errors
    assert [(record.record.stream, record.record.data) for record in output.records] == [
        ("lists", {"id": 1, "name": "list"}),
        # The record keeps the cursor format of the earlier CDK: ISO 8601 with `Z` for UTC.
        ("templates", {"templateId": 1, "createdAt": "2021-04-14T16:23:07.119000Z"}),
    ]
    assert output.most_recent_state.stream_descriptor.name == "templates"
    assert output.most_recent_state.stream_state.createdAt == "2021-04-14T16:23:07.119000+00:00"


@responses.activate
def test_read_reads_python_streams_when_a_declarative_stream_fails():
    responses.get("https://api.iterable.com/api/lists", json={}, status=401)
    _mock_templates()
    catalog = CatalogBuilder().with_stream("lists", SyncMode.full_refresh).with_stream("templates", SyncMode.incremental).build()

    output = read(SourceIterable(catalog=catalog, config=_READ_CONFIG, state=None), _READ_CONFIG, catalog, expecting_exception=True)

    assert [record.record.stream for record in output.records] == ["templates"]
    assert [error.trace.error.stream_descriptor.name for error in output.errors if error.trace.error.stream_descriptor] == ["lists"]
    # The sync fails after the Python streams are read, with the error of the declarative stream.
    assert "the following streams did not sync successfully: lists" in output.errors[-1].trace.error.message
    assert output.errors[-1].trace.error.failure_type == FailureType.config_error


@pytest.mark.parametrize(
    "value, expected",
    [
        pytest.param(pendulum.datetime(2021, 4, 14, 16, 52, 31), "2021-04-14T16:52:31Z", id="utc"),
        pytest.param(
            pendulum.datetime(2021, 4, 14, 16, 52, 31, 500000, tz=pendulum.tz.fixed_timezone(7200)),
            "2021-04-14T16:52:31.500000+02:00",
            id="offset",
        ),
    ],
)
def test_cursor_to_string_keeps_the_format_of_the_earlier_cdk(value, expected):
    assert IterableExportStream._cursor_to_string(value) == expected
