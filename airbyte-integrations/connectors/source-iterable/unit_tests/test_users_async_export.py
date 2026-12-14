#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

"""Tests for the `users` stream on Iterable's asynchronous Export API:

- one export job per slice: `POST /api/export/start` with the window in the JSON body, polling
  `GET /api/export/{jobId}/files` until `completed`, paging the file list with `startAfter`
- download URLs are fetched without the API key, plain or gzip-compressed, one JSON object per line
- records are standardized like version 1.0.0 (managed fields on top, the rest under `data`)
- a job that ends `failed` or never completes fails the sync with a clear message; a truncated job is split in half
- download URLs are listed again before they expire
- a job that drops back to `enqueued` after `running` (an Iterable restart) is still waited for
- the saved cursor skips already-synced records and the state advances to the newest one
"""

import gzip
import json
from datetime import timedelta

import freezegun
import pendulum
import pytest
import requests
import responses
from source_iterable.slice_generators import RangeSliceGenerator, StreamSlice
from source_iterable.source import SourceIterable
from source_iterable.streams import Users

from airbyte_cdk import AirbyteTracedException
from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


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


def _read(stream: Users, state=None, stream_slice=SLICE) -> list:
    stream.state = state or {}
    return list(stream.read_records(sync_mode=SyncMode.incremental, cursor_field=None, stream_slice=stream_slice, stream_state=state or {}))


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
    """A compressed export file is detected by its magic bytes and read line by line, skipping blank lines."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-1.gz", "url": FILE_1}]))
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[]))
    responses.add(responses.GET, FILE_1, body=gzip.compress((_jsonl(_user("a@example.com", "2020-01-10 10:00:00 +00:00")) + "\n").encode()))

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
def test_truncated_export_is_split_into_halves(config):
    """A job over Iterable's 100 GB export limit is not read; each half of its window is exported separately."""
    responses.add(responses.POST, START_URL, json={"jobId": 1})
    responses.add(responses.POST, START_URL, json={"jobId": 2})
    responses.add(responses.POST, START_URL, json={"jobId": 3})
    truncated_file = "https://files.example.com/truncated.jsonl"
    responses.add(
        responses.GET, f"{BASE}export/1/files", json=_status("completed", files=[{"file": "file-0", "url": truncated_file}], truncated=True)
    )
    for job_id, file_url in ((2, FILE_1), (3, FILE_2)):
        responses.add(responses.GET, f"{BASE}export/{job_id}/files", json=_status("completed", files=[{"file": "file-1", "url": file_url}]))
        responses.add(responses.GET, f"{BASE}export/{job_id}/files", json=_status("completed", files=[]))
    responses.add(responses.GET, FILE_1, body=_jsonl(_user("a@example.com", "2020-01-10 10:00:00 +00:00")))
    responses.add(responses.GET, FILE_2, body=_jsonl(_user("b@example.com", "2020-03-10 10:00:00 +00:00")))

    records = _read(_users_stream(config))

    assert [record["email"] for record in records] == ["a@example.com", "b@example.com"]
    windows = [json.loads(call.request.body) for call in responses.calls if call.request.url == START_URL]
    assert [(window["startDateTime"], window["endDateTime"]) for window in windows] == [
        ("2020-01-01 00:00:00", "2020-03-31 00:00:00"),
        ("2020-01-01 00:00:00", "2020-02-15 00:00:00"),
        ("2020-02-15 00:00:00", "2020-03-31 00:00:00"),
    ]
    assert not [call for call in responses.calls if call.request.url == truncated_file], "the truncated job's files are never read"


@responses.activate
def test_truncated_one_second_window_fails_the_sync(config):
    """A window that cannot be split further fails with the export limit in the message instead of reading partial data."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-1", "url": FILE_1}], truncated=True))
    one_second = StreamSlice(start_date=SLICE.start_date, end_date=SLICE.start_date.add(seconds=1))

    with pytest.raises(AirbyteTracedException) as error:
        _read(_users_stream(config), stream_slice=one_second)

    assert "100 GB" in error.value.message
    assert not [call for call in responses.calls if call.request.url == FILE_1]


@responses.activate
def test_job_that_never_completes_times_out(config):
    """With the wait budget exhausted, a job still running is cancelled and fails the sync instead of polling forever."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("running"))
    responses.add(responses.DELETE, f"{BASE}export/3562", json={})
    stream = _users_stream(config)
    stream.max_wait_seconds = 0

    with pytest.raises(AirbyteTracedException) as error:
        _read(stream)

    assert "did not finish" in error.value.message
    cancels = [call for call in responses.calls if call.request.method == "DELETE"]
    assert len(cancels) == 1 and "Api-Key" in cancels[0].request.headers, "the abandoned job frees its export slot"


@responses.activate
def test_truncated_job_and_its_halves_share_one_wait_budget(config, mocker):
    """The platform heartbeat only counts records and state, so the jobs of a split window share the wait budget."""
    responses.add(responses.POST, START_URL, json={"jobId": 1})
    responses.add(responses.POST, START_URL, json={"jobId": 2})
    for _ in range(3):
        responses.add(responses.GET, f"{BASE}export/1/files", json=_status("running"))
    responses.add(responses.GET, f"{BASE}export/1/files", json=_status("completed", truncated=True))
    for _ in range(3):
        responses.add(responses.GET, f"{BASE}export/2/files", json=_status("running"))
    responses.add(responses.GET, f"{BASE}export/2/files", json=_status("completed", files=[{"file": "file-1", "url": FILE_1}]))
    responses.add(responses.GET, f"{BASE}export/2/files", json=_status("completed", files=[]))
    responses.add(responses.DELETE, f"{BASE}export/2", json={})
    responses.add(responses.GET, FILE_1, body=_jsonl(_user("a@example.com", "2020-01-10 10:00:00 +00:00")))
    stream = _users_stream(config)
    stream.max_wait_seconds = 60  # each job alone polls for 45 s; together they wait 90 s without a record

    with freezegun.freeze_time("2026-01-01") as clock:
        mocker.patch("time.sleep", side_effect=lambda seconds: clock.tick(timedelta(seconds=seconds)))
        with pytest.raises(AirbyteTracedException) as error:
            _read(stream)

    assert "did not finish" in error.value.message
    assert not [call for call in responses.calls if call.request.url == FILE_1]


@responses.activate
def test_generic_errors_between_successful_polls_do_not_add_up(config):
    """Iterable's occasional `500 GenericError` is retried per poll, not counted against the whole job."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    for _ in range(3):
        responses.add(responses.GET, FILES_URL, json=_status("running"))
        responses.add(responses.GET, FILES_URL, json={"code": "GenericError", "msg": "Please try again later"}, status=500)
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-1", "url": FILE_1}]))
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[]))
    responses.add(responses.GET, FILE_1, body=_jsonl(_user("a@example.com", "2020-01-10 10:00:00 +00:00")))

    assert [record["email"] for record in _read(_users_stream(config))] == ["a@example.com"]


SIGNED_FILE = "https://files.example.com/file-1.jsonl?X-Amz-Signature=secret-signature"


@responses.activate
@pytest.mark.parametrize(
    "failure, expected_message",
    [
        (dict(status=403), "may have expired"),
        (dict(body=requests.ConnectionError(f"Max retries exceeded with url: {SIGNED_FILE}")), "after 3 attempts"),
    ],
    ids=["refused", "connection_error"],
)
def test_failed_download_does_not_expose_the_signed_url(config, failure, expected_message):
    """A refused or unreachable download fails with a clear message and keeps the URL's signature out of the error."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-1", "url": SIGNED_FILE}]))
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[]))
    responses.add(responses.GET, SIGNED_FILE, **failure)

    with pytest.raises(AirbyteTracedException) as error:
        _read(_users_stream(config))

    assert expected_message in error.value.message
    assert "secret-signature" not in f"{error.value.message} {error.value.internal_message}"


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
@pytest.mark.parametrize(
    "failure", [{"status": 503}, {"body": requests.ConnectionError("connection reset")}], ids=["503", "connection_error"]
)
def test_download_recovers_after_a_transient_error(config, failure):
    """One 503 or dropped connection on the file host is retried and the file is still read."""
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-1", "url": FILE_1}]))
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[]))
    responses.add(responses.GET, FILE_1, **failure)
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
            {"email": "no-cursor@example.com"},
        ),
    )
    stream = _users_stream(config)

    records = _read(stream, state={"profileUpdatedAt": "2020-01-10T00:00:00+00:00"})

    assert [record["email"] for record in records] == ["new@example.com", "no-cursor@example.com"]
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


@responses.activate
def test_stale_download_urls_are_relisted(config):
    """Download URLs expire after 30 minutes: once a page is older than the refresh age, the next file
    is listed again after the last file read, so its URL is fresh."""
    stale_file_2 = "https://files.example.com/file-2-stale.jsonl"
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    responses.add(
        responses.GET,
        FILES_URL,
        json=_status("completed", files=[{"file": "file-1", "url": FILE_1}, {"file": "file-2", "url": stale_file_2}]),
    )
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-2", "url": FILE_2}]))
    responses.add(responses.GET, FILES_URL, json=_status("completed", files=[]))
    responses.add(responses.GET, stale_file_2, status=403)
    responses.add(responses.GET, FILE_2, body=_jsonl(_user("b@example.com", "2020-02-10 10:00:00 +00:00")))

    with freezegun.freeze_time("2020-06-01") as clock:

        def slow_file(request):
            clock.tick(timedelta(minutes=25))
            return 200, {}, _jsonl(_user("a@example.com", "2020-01-10 10:00:00 +00:00"))

        responses.add_callback(responses.GET, FILE_1, callback=slow_file)
        records = _read(_users_stream(config))

    assert [record["email"] for record in records] == ["a@example.com", "b@example.com"]
    polls = [call.request.url for call in responses.calls if call.request.url.startswith(FILES_URL)]
    assert "startAfter=file-1" in polls[1], "file-2 is listed again after file-1 for a fresh URL"
    assert not [call for call in responses.calls if call.request.url == stale_file_2]


@pytest.mark.parametrize("saved_cursor", ["2020-01-10T00:00:00+00:00", "2020-01-10 00:00:00 +00:00"], ids=["rfc3339", "iterable_raw"])
def test_slices_start_from_the_saved_cursor(config, saved_cursor):
    """The first window opens at the saved cursor, also for a state value in the raw format the 1.0.2 cursor accepted."""
    stream = _users_stream({**config, "end_date": "2020-03-01T00:00:00"})

    slices = list(stream.stream_slices(sync_mode=SyncMode.incremental, stream_state={"profileUpdatedAt": saved_cursor}))

    assert slices[0].start_date == pendulum.parse("2020-01-10T00:00:00+00:00")


@responses.activate
def test_second_sync_resumes_from_the_state_the_first_sync_emitted(config, monkeypatch):
    """Sync 2 runs from the STATE message sync 1 emitted: its job window opens at that cursor and the
    profile at the cursor is not emitted again."""
    # test_slice_generator.py leaves RANGE_LENGTH_DAYS changed; one window per sync keeps the mocks in order.
    monkeypatch.setattr(RangeSliceGenerator, "RANGE_LENGTH_DAYS", 90)
    config = {**config, "api_key": "123", "start_date": "2020-01-01T00:00:00Z", "end_date": "2020-03-01T00:00:00Z"}
    catalog = CatalogBuilder().with_stream("users", SyncMode.incremental).build()
    responses.add(responses.POST, START_URL, json={"jobId": 3562})
    for body in (
        _jsonl(_user("a@example.com", "2020-01-10 10:00:00 +00:00"), _user("b@example.com", "2020-02-01 10:00:00 +00:00")),
        _jsonl(_user("b@example.com", "2020-02-01 10:00:00 +00:00"), _user("c@example.com", "2020-02-20 10:00:00 +00:00")),
    ):
        responses.add(responses.GET, FILES_URL, json=_status("completed", files=[{"file": "file-1", "url": FILE_1}]))
        responses.add(responses.GET, FILES_URL, json=_status("completed", files=[]))
        responses.add(responses.GET, FILE_1, body=body)

    first = read(SourceIterable(), config, catalog)
    second = read(SourceIterable(), config, catalog, state=[first.state_messages[-1].state])

    assert [record.record.data["email"] for record in first.records] == ["a@example.com", "b@example.com"]
    assert [record.record.data["email"] for record in second.records] == ["c@example.com"]
    windows = [json.loads(call.request.body) for call in responses.calls if call.request.url == START_URL]
    assert windows[1]["startDateTime"] == "2020-02-01 10:00:00"
    assert pendulum.parse(second.most_recent_state.stream_state.profileUpdatedAt) == pendulum.parse("2020-02-20T10:00:00+00:00")
