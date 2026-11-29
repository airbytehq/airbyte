#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

"""Tests for the `users` stream on Iterable's asynchronous Export API:

- one export job per slice: `POST /api/export/start` with the window in the JSON body, polling
  `GET /api/export/{jobId}/files` until `completed`, paging the file list with `startAfter`
- download URLs are fetched without the API key, plain or gzip-compressed, one JSON object per line
- records are standardized like version 1.0.0 (managed fields on top, the rest under `data`)
- a job that ends `failed`, is truncated, or never completes fails the sync with a clear message
- a job that drops back to `enqueued` after `running` (an Iterable restart) is still waited for
- the saved cursor skips already-synced records and the state advances to the newest one
"""

import gzip
import json

import pendulum
import pytest
import responses
from source_iterable.slice_generators import RangeSliceGenerator, StreamSlice
from source_iterable.source import SourceIterable
from source_iterable.streams import Users

from airbyte_cdk import AirbyteTracedException
from airbyte_cdk.models import SyncMode


BASE = "https://api.iterable.com/api/"
START_URL = f"{BASE}export/start"
FILES_URL = f"{BASE}export/3562/files"
FILE_1 = "https://files.example.com/file-1.jsonl"
FILE_2 = "https://files.example.com/file-2.jsonl"

SLICE = StreamSlice(start_date=pendulum.parse("2020-01-01T00:00:00+00:00"), end_date=pendulum.parse("2020-03-31T00:00:00+00:00"))


def _user(email: str, updated: str, **custom) -> dict:
    record = {"email": email, "userId": email.split("@")[0], "profileUpdatedAt": updated, "itblInternal.emailDomain": "example.com"}
    record.update(custom)
    return record


def _jsonl(*records: dict) -> str:
    return "\n".join(json.dumps(record) for record in records) + "\n"


def _status(state: str, files=None, truncated: bool = False) -> dict:
    return {"jobId": 3562, "jobState": state, "exportTruncated": truncated, "files": files or []}


def _users_stream(config) -> Users:
    stream = next(stream for stream in SourceIterable().streams(config=config) if stream.name == "users")
    assert isinstance(stream, Users)
    return stream


def _read(stream: Users, state=None) -> list:
    stream.state = state or {}
    return list(stream.read_records(sync_mode=SyncMode.incremental, cursor_field=None, stream_slice=SLICE, stream_state=state or {}))


def test_source_exposes_users_as_the_python_stream(config):
    """`users` comes from `streams.py` now, and the manifest no longer defines a second one."""
    users = [stream for stream in SourceIterable().streams(config=config) if stream.name == "users"]
    assert len(users) == 1
    assert isinstance(users[0], Users)


@responses.activate
def test_export_job_flow(config):
    """Start, poll until completed, page the files, download them without the API key, standardize the records."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("enqueued"))
    responses.add(responses.GET, FILES_URL, json=_status("running"))
    responses.add(
        responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-1", "url": FILE_1}, {"file": "file-2", "url": FILE_2}])
    )
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[]))
    responses.add(responses.GET, FILE_1, body=_jsonl(_user("a@example.com", "2020-01-10 10:00:00 +00:00", plan="pro")))
    responses.add(responses.GET, FILE_2, body=_jsonl(_user("b@example.com", "2020-02-10 10:00:00 +00:00", aov=12.5)))

    records = _read(_users_stream(config))

    assert [record["email"] for record in records] == ["a@example.com", "b@example.com"]
    first = records[0]
    assert first["profileUpdatedAt"] == "2020-01-10T10:00:00+00:00", "timestamps are normalized to RFC 3339"
    assert first["itblInternal.emailDomain"] == "example.com", "documented dotted keys stay at the top level"
    assert first["data"] == {"plan": "pro"}, "custom fields move under data"
    assert "plan" not in first

    calls = responses.calls
    start = calls[0].request
    assert start.method == "POST" and start.url == START_URL
    # TokenAuthenticator with an empty auth method sends the token behind a space; Iterable accepts it.
    assert start.headers["Api-Key"].strip() == "123"
    assert json.loads(start.body) == {
        "outputFormat": "application/x-json-stream",
        "dataTypeName": "user",
        "startDateTime": "2020-01-01 00:00:00",
        "endDateTime": "2020-03-31 00:00:00",
    }
    polls = [call.request for call in calls if call.request.url.startswith(FILES_URL)]
    assert len(polls) == 4, "three status polls, then one page after the last file name"
    assert all(poll.headers["Api-Key"].strip() == "123" for poll in polls)
    assert "startAfter" not in polls[0].url and "startAfter" not in polls[2].url
    assert "startAfter=file-2" in polls[3].url
    downloads = [call.request for call in calls if call.request.url in (FILE_1, FILE_2)]
    assert len(downloads) == 2
    assert all("Api-Key" not in download.headers for download in downloads), "pre-signed URLs must not receive the API key"
    assert all(download.headers["Accept-Encoding"] == "identity" for download in downloads)


@responses.activate
def test_gzip_compressed_file(config):
    """A compressed export file is detected by its magic bytes and read line by line."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-1.gz", "url": FILE_1}]))
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[]))
    responses.add(responses.GET, FILE_1, body=gzip.compress(_jsonl(_user("a@example.com", "2020-01-10 10:00:00 +00:00")).encode()))

    records = _read(_users_stream(config))

    assert [record["email"] for record in records] == ["a@example.com"]


@responses.activate
def test_restart_from_running_to_enqueued_is_waited_for(config):
    """Iterable can move a running job back to enqueued; the stream keeps polling until completed."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    for state in ("running", "enqueued", "running", "completed"):
        responses.add(
            responses.GET, FILES_URL, json=_status(state, files=[{"file": "file-1", "url": FILE_1}] if state == "completed" else None)
        )
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[]))
    responses.add(responses.GET, FILE_1, body=_jsonl(_user("a@example.com", "2020-01-10 10:00:00 +00:00")))

    records = _read(_users_stream(config))

    assert len(records) == 1
    assert len([call for call in responses.calls if call.request.url.startswith(FILES_URL)]) == 5


@responses.activate
@pytest.mark.parametrize("state", ["failed", "cancelling"])
def test_failed_job_fails_the_sync(config, state):
    """A job that ends in `failed` or `cancelling` raises with the job id and state, and downloads nothing."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("running"))
    responses.add(responses.GET, FILES_URL, json=_status(state))

    with pytest.raises(AirbyteTracedException) as error:
        _read(_users_stream(config))

    assert "3562" in error.value.message and state in error.value.message
    assert not [call for call in responses.calls if call.request.url in (FILE_1, FILE_2)]


@responses.activate
def test_truncated_export_fails_the_sync(config):
    """A completed job flagged `exportTruncated` must not be read as complete data."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-1", "url": FILE_1}], truncated=True))

    with pytest.raises(AirbyteTracedException) as error:
        _read(_users_stream(config))

    assert "truncated" in error.value.message
    assert not [call for call in responses.calls if call.request.url == FILE_1]


@responses.activate
def test_job_that_never_completes_times_out(config):
    """With the wait budget exhausted, a job still running fails the sync instead of polling forever."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("running"))
    stream = _users_stream(config)
    stream.max_wait_seconds = 0

    with pytest.raises(AirbyteTracedException) as error:
        _read(stream)

    assert "did not finish" in error.value.message


@responses.activate
def test_download_retries_then_gives_up(config):
    """A file host that keeps answering 503 fails the sync after the configured attempts."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-1", "url": FILE_1}]))
    for _ in range(3):
        responses.add(responses.GET, FILE_1, status=503)

    with pytest.raises(AirbyteTracedException) as error:
        _read(_users_stream(config))

    assert "3 attempts" in error.value.message
    assert len([call for call in responses.calls if call.request.url == FILE_1]) == 3


@responses.activate
def test_download_recovers_after_a_transient_error(config):
    """One 503 on the file host is retried and the file is still read."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-1", "url": FILE_1}]))
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[]))
    responses.add(responses.GET, FILE_1, status=503)
    responses.add(responses.GET, FILE_1, body=_jsonl(_user("a@example.com", "2020-01-10 10:00:00 +00:00")))

    records = _read(_users_stream(config))

    assert len(records) == 1


@responses.activate
def test_state_skips_synced_records_and_advances(config):
    """Records at or before the saved cursor are skipped (inclusive export window) and the state moves to the newest."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-1", "url": FILE_1}]))
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[]))
    responses.add(
        responses.GET,
        FILE_1,
        body=_jsonl(
            _user("old@example.com", "2020-01-05 00:00:00 +00:00"),
            _user("boundary@example.com", "2020-01-10 00:00:00 +00:00"),
            _user("new@example.com", "2020-02-01 00:00:00 +00:00"),
        ),
    )
    stream = _users_stream(config)

    records = _read(stream, state={"profileUpdatedAt": "2020-01-10T00:00:00+00:00"})

    assert [record["email"] for record in records] == ["new@example.com"]
    assert pendulum.parse(stream.state["profileUpdatedAt"]) == pendulum.parse("2020-02-01T00:00:00+00:00")


def test_slices_follow_the_ranged_export_windows(config):
    """The stream uses the same fixed windows as the other ranged export streams: contiguous, each at most the range length."""
    stream = _users_stream({**config, "start_date": "2020-01-01T00:00:00", "end_date": "2020-07-01T00:00:00"})

    slices = list(stream.stream_slices(sync_mode=SyncMode.incremental))

    range_days = RangeSliceGenerator.RANGE_LENGTH_DAYS
    assert len(slices) == -(-182 // range_days), "182 days split into windows of the generator's range length"
    assert slices[0].start_date == pendulum.parse("2020-01-01T00:00:00")
    assert slices[-1].end_date == pendulum.parse("2020-07-01T00:00:00")
    for earlier, later in zip(slices, slices[1:]):
        assert earlier.end_date == later.start_date
    assert all((window.end_date - window.start_date).in_days() <= range_days for window in slices)
