#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import json
from unittest import mock

import pendulum
import pytest
import responses
from source_iterable.slice_generators import StreamSlice
from source_iterable.source import SourceIterable

from airbyte_cdk.models import SyncMode


@pytest.fixture
def session_mock():
    with mock.patch("airbyte_cdk.sources.streams.http.http.requests") as requests_mock:
        session_mock = mock.MagicMock()
        response_mock = mock.MagicMock()
        requests_mock.Session.return_value = session_mock
        session_mock.send.return_value = response_mock
        response_mock.status_code = 200
        yield session_mock


@responses.activate
def test_stream_correct(config):
    """`users` reads one asynchronous export job per slice: start, poll until completed, download the file."""
    start_date = pendulum.parse("2020-01-01 00:00:00+00:00")
    end_date = pendulum.parse("2021-01-01 00:00:00+00:00")
    stream_slice = StreamSlice(start_date=start_date, end_date=end_date)
    record_js = {"profileUpdatedAt": "2020-01-01 00:00:00 +00:00"}
    number_of_records = 10**2
    resp_body = "\n".join([json.dumps(record_js)] * number_of_records)

    responses.add(responses.POST, "https://api.iterable.com/api/export/start", json={"jobId": 1})
    responses.add(
        responses.GET,
        "https://api.iterable.com/api/export/1/files",
        json={
            "jobId": 1,
            "jobState": "completed",
            "exportTruncated": False,
            "files": [{"file": "f-1", "url": "https://files.example.com/f-1"}],
        },
    )
    responses.add(
        responses.GET,
        "https://api.iterable.com/api/export/1/files",
        json={"jobId": 1, "jobState": "completed", "exportTruncated": False, "files": []},
    )
    responses.add(responses.GET, "https://files.example.com/f-1", body=resp_body)

    stream_name = "users"
    source_iterable = SourceIterable()
    stream = next(filter(lambda x: x.name == stream_name, source_iterable.streams(config=config)))
    stream.state = {}
    records = list(stream.read_records(sync_mode=SyncMode.full_refresh, cursor_field=None, stream_slice=stream_slice, stream_state={}))

    assert len(records) == number_of_records
