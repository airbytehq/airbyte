#
# Copyright (c) 2024 Airbyte, Inc., all rights reserved.
#

import itertools
import logging
from datetime import datetime, timedelta, timezone
from unittest.mock import MagicMock, patch

import pytest
import requests
from freezegun import freeze_time
from requests_oauthlib import OAuth1
from source_netsuite.constraints import (
    INCREMENTAL_CURSOR,
    MAX_NETSUITE_AHEAD_OF_UTC_HOURS,
    MAX_NETSUITE_UTC_OFFSET_HOURS,
    META_PATH,
    NETSUITE_INPUT_DATE_FORMATS,
    NETSUITE_OUTPUT_DATETIME_FORMAT,
    RECORD_PATH,
    SCHEMA_HEADERS,
    SLICE_DATE_FORMAT,
)
from source_netsuite.errors import DateFormatExeption
from source_netsuite.streams import CustomIncrementalNetsuiteStream, IncrementalNetsuiteStream, NetsuiteStream

from airbyte_cdk import AirbyteTracedException
from airbyte_cdk.models import (
    AirbyteStream,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    FailureType,
    SyncMode,
)
from airbyte_cdk.models import Type as MessageType
from airbyte_cdk.sources.connector_state_manager import ConnectorStateManager
from airbyte_cdk.sources.streams.http import HttpStream
from airbyte_cdk.sources.utils.schema_helpers import InternalConfig
from airbyte_cdk.sources.utils.slice_logger import DebugSliceLogger


# Every whole-hour UTC offset a NetSuite account can be configured to, from Eniwetok to
# Kiritimati. The dead-zone guarantee has to hold across all of them.
NETSUITE_ACCOUNT_UTC_OFFSETS = list(range(-12, 15))

# Cursor values spanning the UTC day, including both sides of the point where backing off by
# MAX_NETSUITE_UTC_OFFSET_HOURS starts costing an extra day.
CURSORS_ACROSS_THE_DAY = [
    "2026-03-15T00:00:00Z",
    "2026-03-15T03:00:00Z",
    "2026-03-15T11:59:59Z",
    "2026-03-15T12:00:00Z",
    "2026-03-15T23:59:59Z",
]


def _make_stream(start_datetime: str = "2026-01-01T00:00:00Z", window_in_days: int = 1) -> IncrementalNetsuiteStream:
    auth = MagicMock(spec=OAuth1)
    return IncrementalNetsuiteStream(
        auth=auth,
        object_name="journalentry",
        base_url="https://1234.suitetalk.api.netsuite.com",
        start_datetime=start_datetime,
        window_in_days=window_in_days,
    )


def _queried_from_utc(slice_start: str, account_offset_hours: int) -> datetime:
    """
    Resolve a slice's start bound the way NetSuite does.

    A bare date in a `q` filter means midnight on that date *in the account's configured
    timezone*, so the instant the query actually opens at depends on the account.
    """
    account_tz = timezone(timedelta(hours=account_offset_hours))
    local_midnight = datetime.strptime(slice_start, SLICE_DATE_FORMAT).replace(tzinfo=account_tz)
    return local_midnight.astimezone(timezone.utc)


def _as_utc(cursor: str) -> datetime:
    return datetime.strptime(cursor, NETSUITE_OUTPUT_DATETIME_FORMAT).replace(tzinfo=timezone.utc)


@freeze_time("2026-03-16T10:00:00Z")
@pytest.mark.parametrize("account_offset_hours", NETSUITE_ACCOUNT_UTC_OFFSETS)
@pytest.mark.parametrize("cursor", CURSORS_ACROSS_THE_DAY)
def test_first_slice_opens_at_or_before_the_cursor_on_every_account_timezone(cursor, account_offset_hours):
    """
    The dead-zone guarantee: no record newer than the cursor may fall outside the query window.

    NetSuite resolves the slice's bare-date bound in the account's own timezone. If that
    resolved instant lands *after* the cursor, every record modified in between is skipped
    permanently. This must hold for any account timezone, not just UTC.
    """
    stream = _make_stream()

    slices = list(stream.stream_slices(stream_state={INCREMENTAL_CURSOR: cursor}))

    assert _queried_from_utc(slices[0]["start"], account_offset_hours) <= _as_utc(cursor)


@pytest.mark.parametrize("account_offset_hours", NETSUITE_ACCOUNT_UTC_OFFSETS)
def test_the_guarantee_above_would_fail_on_the_pre_fix_bound(account_offset_hours):
    """
    Proof that the test above has teeth.

    The pre-fix code truncated the cursor to its own date. On any account behind UTC that
    bound resolves to *after* the cursor, which is the reported defect. Asserting the failure
    here keeps the guarantee test from silently degrading into a tautology.
    """
    cursor = "2026-03-15T03:00:00Z"
    pre_fix_start = datetime.strptime(cursor, NETSUITE_OUTPUT_DATETIME_FORMAT).date().strftime(SLICE_DATE_FORMAT)

    resolved = _queried_from_utc(pre_fix_start, account_offset_hours)

    if account_offset_hours < -3:
        # e.g. US Pacific (-7): "03/15/2026" means 07:00Z, but the cursor is 03:00Z, so
        # anything modified in [03:00Z, 07:00Z) is never requested by any sync.
        assert resolved > _as_utc(cursor)
    else:
        assert resolved <= _as_utc(cursor)


@freeze_time("2026-03-16T10:00:00Z")
def test_reported_dead_zone_record_is_covered():
    """The reporter's exact scenario: PDT account, cursor 03:00Z, record modified at 04:15Z."""
    stream = _make_stream()
    slices = list(stream.stream_slices(stream_state={INCREMENTAL_CURSOR: "2026-03-15T03:00:00Z"}))

    opens_at = _queried_from_utc(slices[0]["start"], account_offset_hours=-7)
    dead_zone_record = datetime(2026, 3, 15, 4, 15, tzinfo=timezone.utc)

    assert opens_at <= dead_zone_record


@freeze_time("2026-03-16T10:00:00Z")
@pytest.mark.parametrize(
    "cursor,expected_first_start",
    [
        # Backing off 12h only costs an extra day when the cursor sits early in the UTC day.
        pytest.param("2026-03-15T00:00:00Z", "2026-03-14", id="midnight_cursor_reaches_back_one_day"),
        pytest.param("2026-03-15T03:00:00Z", "2026-03-14", id="early_cursor_reaches_back_one_day"),
        pytest.param("2026-03-15T11:59:59Z", "2026-03-14", id="just_before_noon_reaches_back_one_day"),
        pytest.param("2026-03-15T12:00:00Z", "2026-03-15", id="noon_cursor_costs_nothing"),
        pytest.param("2026-03-15T23:59:59Z", "2026-03-15", id="late_cursor_costs_nothing"),
    ],
)
def test_lookback_is_at_most_one_day_and_often_free(cursor, expected_first_start):
    """
    Cost control. Re-reading is bounded to a single extra day, and is skipped entirely when the
    cursor is late enough in the UTC day that no account timezone can overshoot it. This matters
    because `fetch_records` issues one sub-request per listed record before state filtering.
    """
    stream = _make_stream()

    slices = list(stream.stream_slices(stream_state={INCREMENTAL_CURSOR: cursor}))

    assert slices[0]["start"] == expected_first_start


@freeze_time("2026-03-16T10:00:00Z")
def test_slices_are_contiguous_and_do_not_overlap():
    """
    Overlapping slices would double-fetch and emit duplicates, since the state filter only
    drops records older than the cursor, not records already seen in a previous slice.
    """
    stream = _make_stream(window_in_days=3)

    slices = list(stream.stream_slices(stream_state={INCREMENTAL_CURSOR: "2026-03-10T12:30:00Z"}))

    assert slices[0]["start"] == "2026-03-10"
    for earlier, later in zip(slices, slices[1:]):
        assert earlier["end"] == later["start"]
    for window in slices:
        span = datetime.strptime(window["end"], SLICE_DATE_FORMAT) - datetime.strptime(window["start"], SLICE_DATE_FORMAT)
        assert span == timedelta(days=3)


@freeze_time("2026-03-16T10:00:00Z")
def test_slices_cover_through_today():
    stream = _make_stream()

    slices = list(stream.stream_slices(stream_state={INCREMENTAL_CURSOR: "2026-03-15T03:00:00Z"}))

    assert slices[-1]["end"] == "2026-03-17"


@freeze_time("2026-03-16T10:00:00Z")
def test_future_state_returns_no_slices():
    stream = _make_stream()

    assert list(stream.stream_slices(stream_state={INCREMENTAL_CURSOR: "2026-04-01T00:00:00Z"})) == []


@freeze_time("2026-03-16T10:00:00Z")
def test_configured_start_datetime_is_used_without_state():
    stream = _make_stream(start_datetime="2026-03-15T00:00:00Z")

    slices = list(stream.stream_slices(stream_state=None))

    assert slices[0]["start"] == "2026-03-14"


@pytest.mark.parametrize("format_index", range(len(NETSUITE_INPUT_DATE_FORMATS)))
def test_request_params_renders_bounds_in_the_accounts_date_format(format_index):
    """
    Slice bounds are stored timezone-neutrally and rendered at request time, so whichever
    format the account accepts is the one that reaches the `q` parameter.
    """
    stream = _make_stream()
    stream.index_datetime_format = format_index
    expected_format = NETSUITE_INPUT_DATE_FORMATS[format_index]

    params = stream.request_params(stream_slice={"start": "2026-03-14", "end": "2026-03-15"})

    expected_start = datetime(2026, 3, 14).strftime(expected_format)
    expected_end = datetime(2026, 3, 15).strftime(expected_format)
    assert params["q"] == f'{INCREMENTAL_CURSOR} AFTER "{expected_start}" AND {INCREMENTAL_CURSOR} BEFORE "{expected_end}"'


@pytest.mark.parametrize("format_index", range(len(NETSUITE_INPUT_DATE_FORMATS)))
def test_request_params_never_emits_a_datetime_literal(format_index):
    """
    NetSuite's N/query layer rejects datetime literals in `q`, replying `Parse of date/time
    "..." failed with date format "M/d/yy" in time zone <account tz>`. Guard against a
    datetime format being reintroduced into the query.
    """
    stream = _make_stream()
    stream.index_datetime_format = format_index

    query = stream.request_params(stream_slice={"start": "2026-03-14", "end": "2026-03-15"})["q"]

    assert "T00:00:00Z" not in query
    assert ":" not in query


@pytest.mark.parametrize("date_format", NETSUITE_INPUT_DATE_FORMATS)
def test_candidate_formats_carry_no_time_component(date_format):
    assert not any(directive in date_format for directive in ("%H", "%M", "%S", "%f", "%z", "T", "Z"))


def test_max_offset_covers_every_netsuite_timezone():
    assert MAX_NETSUITE_UTC_OFFSET_HOURS >= -min(NETSUITE_ACCOUNT_UTC_OFFSETS)
    assert MAX_NETSUITE_AHEAD_OF_UTC_HOURS >= max(NETSUITE_ACCOUNT_UTC_OFFSETS)


def test_rejected_date_format_re_reads_the_same_slice():
    """
    A rejected date format must not cost a slice.

    `should_retry` advances the format index and raises `DateFormatExeption`. Previously that
    exception was swallowed and the slice yielded nothing, with nothing to ever re-read it --
    silently losing every record in that window. The slice must be re-issued instead.
    """
    stream = _make_stream()
    stream_slice = {"start": "2026-03-14", "end": "2026-03-15"}
    listed_record = {"links": [{"href": _record_url(1)}]}
    record = {INCREMENTAL_CURSOR: "2026-03-15T04:15:00Z"}
    attempted_slices = []
    attempted_formats = []

    def fake_parent_read(*args, **kwargs):
        attempted_slices.append(kwargs["stream_slice"])
        attempted_formats.append(stream.default_datetime_format)
        if len(attempted_slices) == 1:
            # what should_retry does before raising
            stream.index_datetime_format += 1
            raise DateFormatExeption
        return iter([listed_record])

    with (
        patch.object(HttpStream, "read_records", side_effect=fake_parent_read),
        patch.object(stream, "fetch_record", return_value=[record]) as fetch_record,
    ):
        emitted = list(stream.read_records(stream_slice=stream_slice))

    assert emitted == [record], "the record in the rejected slice must still be emitted"
    fetch_record.assert_called_once_with(_record_url(1), {})
    assert attempted_slices == [stream_slice, stream_slice], "the same slice must be retried"
    assert attempted_formats == [NETSUITE_INPUT_DATE_FORMATS[0], NETSUITE_INPUT_DATE_FORMATS[1]]


def test_slice_is_skipped_only_once_every_format_is_exhausted():
    """The retry loop must terminate rather than spin when no format is accepted."""
    stream = _make_stream()
    stream_slice = {"start": "2026-03-14", "end": "2026-03-15"}
    attempts = []

    def always_rejected(*args, **kwargs):
        attempts.append(kwargs["stream_slice"])
        stream.index_datetime_format += 1
        raise DateFormatExeption

    with patch.object(HttpStream, "read_records", side_effect=always_rejected):
        emitted = list(stream.read_records(stream_slice=stream_slice))

    assert emitted == []
    assert len(attempts) == len(NETSUITE_INPUT_DATE_FORMATS)


def _make_base_stream(object_name: str = "journalentry") -> NetsuiteStream:
    """Build a minimal `NetsuiteStream` instance for testing."""
    stream = NetsuiteStream.__new__(NetsuiteStream)
    stream.object_name = object_name
    stream.base_url = "https://test.suitetalk.api.netsuite.com"
    stream.start_datetime = "2024-01-01T00:00:00Z"
    stream.window_in_days = 30
    stream.schemas = {}
    stream._records_attempted = 0
    stream._user_error_skipped = 0
    stream.index_datetime_format = 0
    stream.raise_on_http_errors = True
    stream._schema_session = MagicMock()
    stream._http_client = MagicMock()
    return stream


def _make_response(status_code: int, json_data: dict) -> MagicMock:
    """Build a mock `requests.Response`."""
    resp = MagicMock(spec=requests.Response)
    resp.status_code = status_code
    resp.json.return_value = json_data
    return resp


_USER_ERROR_JSON = {
    "o:errorDetails": [
        {
            "o:errorCode": "USER_ERROR",
            "detail": "Error while accessing a resource. This record has been locked by a user defined workflow.",
        }
    ]
}


# ---------------------------------------------------------------------------
# _track_skipped_record
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    "json_body, expected_skipped",
    [
        pytest.param(
            _USER_ERROR_JSON,
            1,
            id="user_error_increments_counter",
        ),
        pytest.param(
            {"o:errorDetails": [{"o:errorCode": "INVALID_PARAMETER", "detail": "some issue"}]},
            0,
            id="other_error_code_no_increment",
        ),
        pytest.param(
            {"o:errorDetails": []},
            0,
            id="empty_error_details_no_increment",
        ),
        pytest.param(
            {},
            0,
            id="missing_error_details_no_increment",
        ),
    ],
)
def test_track_skipped_record(json_body, expected_skipped):
    stream = _make_base_stream()
    response = _make_response(400, json_body)

    stream._track_skipped_record(response)

    assert stream._user_error_skipped == expected_skipped


def test_track_skipped_record_malformed_json():
    stream = _make_base_stream()
    response = MagicMock(spec=requests.Response)
    response.status_code = 400
    response.json.side_effect = ValueError("No JSON")

    stream._track_skipped_record(response)

    assert stream._user_error_skipped == 0


# ---------------------------------------------------------------------------
# fetch_record
# ---------------------------------------------------------------------------


def test_fetch_record_yields_on_200():
    stream = _make_base_stream()
    ok_resp = _make_response(200, {"id": "42", "type": "journalentry"})
    stream._http_client.send_request.return_value = (MagicMock(), ok_resp)
    url = "https://test/record/42"

    results = list(stream.fetch_record(url, {}))

    assert len(results) == 1
    assert results[0]["id"] == "42"
    assert stream._records_attempted == 1
    assert stream._user_error_skipped == 0
    stream._http_client.send_request.assert_called_once_with(
        http_method="GET",
        url=url,
        request_kwargs={},
        params={"expandSubResources": True},
    )


def test_fetch_record_skips_and_tracks_user_error():
    stream = _make_base_stream()
    err_resp = _make_response(400, _USER_ERROR_JSON)
    stream._http_client.send_request.return_value = (MagicMock(), err_resp)
    url = "https://test/record/99"

    results = list(stream.fetch_record(url, {}))

    assert results == []
    assert stream._records_attempted == 1
    assert stream._user_error_skipped == 1
    stream._http_client.send_request.assert_called_once_with(
        http_method="GET",
        url=url,
        request_kwargs={},
        params={"expandSubResources": True},
    )


def test_fetch_record_does_not_track_non_400():
    stream = _make_base_stream()
    resp_500 = _make_response(500, {})
    stream._http_client.send_request.return_value = (MagicMock(), resp_500)
    url = "https://test/record/1"

    results = list(stream.fetch_record(url, {}))

    assert results == []
    assert stream._records_attempted == 1
    assert stream._user_error_skipped == 0
    stream._http_client.send_request.assert_called_once_with(
        http_method="GET",
        url=url,
        request_kwargs={},
        params={"expandSubResources": True},
    )


# ---------------------------------------------------------------------------
# _emit_skipped_records_summary
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    "attempted, skipped, should_raise",
    [
        pytest.param(100, 0, False, id="no_skips_no_warning"),
        pytest.param(100, 10, False, id="10pct_skipped_warning_only"),
        pytest.param(200, 100, False, id="exactly_50pct_no_raise"),
        pytest.param(100, 51, True, id="51pct_raises_traced_exception"),
        pytest.param(200, 101, True, id="50.5pct_raises_traced_exception"),
        pytest.param(10, 10, True, id="100pct_raises_traced_exception"),
    ],
)
def test_emit_skipped_records_summary(attempted, skipped, should_raise):
    stream = _make_base_stream()
    stream._records_attempted = attempted
    stream._user_error_skipped = skipped

    if should_raise:
        with pytest.raises(AirbyteTracedException) as exc_info:
            stream._emit_skipped_records_summary()
        assert exc_info.value.failure_type == FailureType.system_error
        assert str(skipped) in exc_info.value.message
        assert "workflow locks" in exc_info.value.message
    else:
        stream._emit_skipped_records_summary()


def test_emit_skipped_records_summary_warning_content(caplog):
    stream = _make_base_stream("salesorder")
    stream._records_attempted = 10
    stream._user_error_skipped = 3

    with caplog.at_level(logging.WARNING, logger="airbyte"):
        stream._emit_skipped_records_summary()

    assert len(caplog.records) >= 1
    warning_msg = caplog.records[-1].message
    assert "salesorder" in warning_msg
    assert "3 of 10" in warning_msg
    assert "workflow" in warning_msg.lower()


# ---------------------------------------------------------------------------
# should_retry — typo fix verification
# ---------------------------------------------------------------------------


def test_should_retry_user_error_corrected_spelling(caplog):
    stream = _make_base_stream()
    response = _make_response(400, _USER_ERROR_JSON)

    with caplog.at_level(logging.ERROR, logger="airbyte"):
        result = stream.should_retry(response)

    assert result is False
    error_msgs = [r.message for r in caplog.records if r.levelno >= logging.ERROR]
    assert len(error_msgs) >= 1
    assert "occurred" in error_msgs[0]
    assert "occured" not in error_msgs[0]


@pytest.mark.parametrize(
    "status_code, json_data, expected",
    [
        (429, {}, True),
        (500, {}, True),
        (503, {}, True),
        (404, {}, False),
        (401, {}, False),
        (400, {"o:errorDetails": [{"o:errorCode": "SOME_OTHER"}]}, False),
        (403, {"o:errorDetails": "unexpected"}, False),
    ],
)
def test_should_retry_default_fallback(status_code, json_data, expected):
    stream = _make_base_stream()

    assert stream.should_retry(_make_response(status_code, json_data)) is expected


# ---------------------------------------------------------------------------
# Integration: mixed OK and USER_ERROR across multiple records
# ---------------------------------------------------------------------------


def test_fetch_record_accumulation_mixed_responses():
    stream = _make_base_stream()
    ok_resp = _make_response(200, {"id": "1", "type": "journalentry"})
    err_resp = _make_response(400, _USER_ERROR_JSON)
    call_count = 0

    def mock_send_request(**kwargs):
        nonlocal call_count
        call_count += 1
        return MagicMock(), ok_resp if call_count % 2 == 1 else err_resp

    stream._http_client.send_request.side_effect = mock_send_request

    all_results = []
    for i in range(6):
        all_results.extend(stream.fetch_record(f"https://test/record/{i}", {}))

    assert stream._records_attempted == 6
    assert stream._user_error_skipped == 3
    assert len(all_results) == 3


def _make_real_stream(stream_class=NetsuiteStream):
    return stream_class(
        auth=None,
        object_name="journalentry",
        base_url="https://1234.suitetalk.api.netsuite.com",
        start_datetime="2026-01-01T00:00:00Z",
        window_in_days=30,
    )


def _record_url(record_id):
    return f"https://1234.suitetalk.api.netsuite.com{RECORD_PATH}journalentry/{record_id}"


def test_full_refresh_reads_successful_record_and_skips_one_user_error(requests_mock):
    stream = _make_real_stream()
    collection_url = f"{stream.url_base}{RECORD_PATH}journalentry"
    requests_mock.get(
        collection_url,
        json={
            "items": [
                {"links": [{"href": _record_url(1)}]},
                {"links": [{"href": _record_url(2)}]},
            ],
            "hasMore": False,
        },
    )
    requests_mock.get(_record_url(1), json={"id": "1", "type": "journalentry"})
    requests_mock.get(_record_url(2), status_code=400, json=_USER_ERROR_JSON)

    records = list(stream.read_records(sync_mode=SyncMode.full_refresh, stream_slice=None))

    assert records == [{"id": "1", "type": "journalentry"}]
    assert stream._records_attempted == 2
    assert stream._user_error_skipped == 1
    record_requests = [request for request in requests_mock.request_history if request.url.startswith(_record_url(""))]
    assert [request.qs["expandsubresources"] for request in record_requests] == [["true"], ["true"]]


def test_full_refresh_fails_when_all_records_have_user_errors(requests_mock):
    stream = _make_real_stream()
    collection_url = f"{stream.url_base}{RECORD_PATH}journalentry"
    requests_mock.get(
        collection_url,
        json={
            "items": [
                {"links": [{"href": _record_url(1)}]},
                {"links": [{"href": _record_url(2)}]},
            ],
            "hasMore": False,
        },
    )
    requests_mock.get(_record_url(1), status_code=400, json=_USER_ERROR_JSON)
    requests_mock.get(_record_url(2), status_code=400, json=_USER_ERROR_JSON)

    with pytest.raises(AirbyteTracedException) as exc_info:
        list(stream.read_records(sync_mode=SyncMode.full_refresh, stream_slice=None))

    assert exc_info.value.failure_type == FailureType.system_error
    assert stream._records_attempted == 2
    assert stream._user_error_skipped == 2


def test_full_refresh_read_through_the_cdk_ends_after_the_last_page(requests_mock):
    """
    `Stream.read` drives this read, as it does in a sync. A stream without a cursor field that the
    CDK treats as resumable never completes: the pages are read again after the last one. The
    record cap turns that endless read into a failed assertion.
    """
    stream = _make_real_stream()
    collection_url = f"{stream.url_base}{RECORD_PATH}journalentry"

    def collection(request, context):
        if request.qs.get("offset") == ["2"]:
            return {"items": [{"links": [{"href": _record_url(3)}]}], "hasMore": False, "offset": 2, "count": 1}
        return {
            "items": [{"links": [{"href": _record_url(1)}]}, {"links": [{"href": _record_url(2)}]}],
            "hasMore": True,
            "offset": 0,
            "count": 2,
        }

    requests_mock.get(collection_url, json=collection)
    for record_id in (1, 2, 3):
        requests_mock.get(_record_url(record_id), json={"id": str(record_id), "type": "journalentry"})

    with patch.object(NetsuiteStream, "get_json_schema", return_value={"type": "object", "properties": {}}):
        records = list(itertools.islice(stream.read_only_records(), 20))

    assert records == [{"id": str(record_id), "type": "journalentry"} for record_id in (1, 2, 3)]
    collection_requests = [request for request in requests_mock.request_history if request.url.split("?")[0] == collection_url]
    assert [request.qs.get("offset") for request in collection_requests] == [None, ["2"]]


@pytest.mark.parametrize(
    "stream_class, expected",
    [
        pytest.param(NetsuiteStream, False, id="no cursor field: plain full refresh"),
        pytest.param(IncrementalNetsuiteStream, True, id="lastModifiedDate cursor: resumable"),
        pytest.param(CustomIncrementalNetsuiteStream, True, id="lastmodified cursor: resumable"),
    ],
)
def test_only_streams_with_a_cursor_field_are_resumable(stream_class, expected):
    assert _make_real_stream(stream_class).is_resumable is expected


def test_incremental_retries_rejected_date_format_on_same_slice(requests_mock):
    stream = _make_real_stream(IncrementalNetsuiteStream)
    collection_url = f"{stream.url_base}{RECORD_PATH}journalentry"
    date_error = {
        "o:errorDetails": [
            {
                "o:errorCode": "INVALID_PARAMETER",
                "detail": 'Parse of date/time "03/14/2026" failed with date format "M/d/yy" in time zone America/Los_Angeles',
            }
        ]
    }
    requests_mock.get(
        collection_url,
        response_list=[
            {"status_code": 400, "json": date_error},
            {
                "status_code": 200,
                "json": {"items": [{"links": [{"href": _record_url(1)}]}], "hasMore": False},
            },
        ],
    )
    requests_mock.get(_record_url(1), json={"id": "1", "lastModifiedDate": "2026-03-15T04:15:00Z"})

    records = list(
        stream.read_records(
            sync_mode=SyncMode.incremental,
            stream_slice={"start": "2026-03-14", "end": "2026-03-15"},
        )
    )

    expected_queries = [
        'lastmodifieddate after "03/14/2026" and lastmodifieddate before "03/15/2026"',
        'lastmodifieddate after "2026-03-14" and lastmodifieddate before "2026-03-15"',
    ]
    collection_requests = [
        request for request in requests_mock.request_history if request.path_url.startswith(f"{RECORD_PATH}journalentry?")
    ]
    assert records == [{"id": "1", "lastModifiedDate": "2026-03-15T04:15:00Z"}]
    assert [request.qs["q"][0] for request in collection_requests] == expected_queries


@pytest.mark.parametrize(
    "status_code, body, expected",
    [
        (404, None, {"title": "/missing-schema", "type": "string"}),
        (200, {"title": "journalentry", "type": "object"}, {"title": "journalentry", "type": "object"}),
    ],
)
def test_get_schema_uses_schema_headers(requests_mock, status_code, body, expected):
    stream = _make_real_stream()
    ref = "/missing-schema" if status_code == 404 else "/journalentry-schema"
    requests_mock.get(f"{stream.url_base}{ref}", status_code=status_code, json=body)

    assert stream.get_schema(ref) == expected
    assert requests_mock.last_request.headers["Accept"] == SCHEMA_HEADERS["Accept"]


def test_get_schema_signs_the_request(requests_mock):
    auth = OAuth1("consumer-key", "consumer-secret", "token-key", "token-secret", realm="1234", signature_method="HMAC-SHA256")
    stream = NetsuiteStream(
        auth=auth,
        object_name="journalentry",
        base_url="https://1234.suitetalk.api.netsuite.com",
        start_datetime="2026-01-01T00:00:00Z",
        window_in_days=30,
    )
    requests_mock.get(f"{stream.url_base}/journalentry-schema", json={"type": "object"})

    stream.get_schema("/journalentry-schema")

    authorization = requests_mock.last_request.headers["Authorization"]
    authorization = authorization.decode() if isinstance(authorization, bytes) else authorization
    assert authorization.startswith("OAuth ")
    assert 'oauth_token="token-key"' in authorization


class _FakeNetsuite:
    """
    An account whose records can change between the list request and the request for one record.

    `edits` maps the ID of a record to the edits that happen just before that record is fetched.
    `fail_from` is the start date of the first window whose list request fails.
    `utc_offset` is the timezone of the account, in which NetSuite resolves the dates of a window.
    """

    def __init__(self, requests_mock, modified, edits=None, fail_from=None, utc_offset=0):
        self.modified = dict(modified)
        self.edits = edits or {}
        self.fail_from = fail_from
        self.utc_offset = timedelta(hours=utc_offset)
        base_url = "https://1234.suitetalk.api.netsuite.com"
        requests_mock.get(f"{base_url}{META_PATH}journalentry", json={"type": "object", "properties": {}})
        requests_mock.get(f"{base_url}{RECORD_PATH}journalentry", json=self._list)
        for record_id in modified:
            requests_mock.get(_record_url(record_id), json=self._record(record_id))

    def _list(self, request, context):
        start, end = (datetime.strptime(bound, "%m/%d/%Y") for bound in request.qs["q"][0].split('"')[1::2])
        if self.fail_from and start >= datetime.strptime(self.fail_from, SLICE_DATE_FORMAT):
            context.status_code = 401
            return {"title": "Unauthorized"}
        listed = [
            record_id
            for record_id, modified in self.modified.items()
            if start <= datetime.strptime(modified, NETSUITE_OUTPUT_DATETIME_FORMAT) + self.utc_offset < end
        ]
        return {"items": [{"links": [{"href": _record_url(record_id)}]} for record_id in listed], "hasMore": False}

    def _record(self, record_id):
        def respond(request, context):
            self.modified.update(self.edits.pop(record_id, {}))
            return {"id": record_id, INCREMENTAL_CURSOR: self.modified[record_id]}

        return respond


def _sync(state=None, window_in_days=30):
    """Run one sync through `Stream.read`. Return the records, the saved states and the error, if any."""
    stream = IncrementalNetsuiteStream(
        auth=None,
        object_name="journalentry",
        base_url="https://1234.suitetalk.api.netsuite.com",
        start_datetime="2026-01-01T00:00:00Z",
        window_in_days=window_in_days,
    )
    configured_stream = ConfiguredAirbyteStream(
        stream=AirbyteStream(name=stream.name, json_schema={}, supported_sync_modes=[SyncMode.full_refresh, SyncMode.incremental]),
        sync_mode=SyncMode.incremental,
        destination_sync_mode=DestinationSyncMode.append,
    )
    records, states, error = [], [], None
    try:
        for message in stream.read(
            configured_stream, logging.getLogger("airbyte"), DebugSliceLogger(), state or {}, ConnectorStateManager(), InternalConfig()
        ):
            if isinstance(message, dict):
                records.append((message["id"], message[INCREMENTAL_CURSOR]))
            elif message.type == MessageType.STATE:
                states.append(dict(message.state.stream.stream_state.__dict__))
    except AirbyteTracedException as exc:
        error = exc
    return records, states, error


def test_edit_made_during_a_sync_is_read_by_the_next_sync(requests_mock):
    """
    "1" is edited after it was fetched, then "2" is edited before it is fetched. The cursor of "2" is
    newer than the edit of "1", so saving it as the state would drop that edit for good.
    """
    _FakeNetsuite(
        requests_mock,
        modified={"1": "2026-03-16T08:00:00Z", "2": "2026-03-16T08:30:00Z", "3": "2026-03-16T09:00:00Z"},
        edits={"2": {"1": "2026-03-16T10:10:00Z", "2": "2026-03-16T10:12:00Z"}},
    )

    with freeze_time("2026-03-16T10:05:00Z"):
        first_records, first_states, _ = _sync()
    with freeze_time("2026-03-16T11:05:00Z"):
        second_records, _, _ = _sync(first_states[-1])

    assert ("1", "2026-03-16T10:10:00Z") not in first_records
    assert first_states[-1] == {INCREMENTAL_CURSOR: "2026-03-16T10:00:00Z"}
    assert second_records == [("1", "2026-03-16T10:10:00Z"), ("2", "2026-03-16T10:12:00Z")]


@pytest.mark.parametrize(
    "utc_offset, window_in_days, state",
    [
        pytest.param(10, 1, "2026-03-16T04:00:00Z", id="UTC+10, windows of 1 day"),
        pytest.param(14, 2, "2026-03-16T04:00:00Z", id="UTC+14, windows of 2 days"),
        pytest.param(10, 30, "2026-02-15T13:00:00Z", id="UTC+10, default window that ends tomorrow"),
    ],
)
def test_record_changed_after_the_last_window_is_read_by_the_next_sync(requests_mock, utc_offset, window_in_days, state):
    """
    The last window ends at midnight in the timezone of the account, before the sync starts. "2" changed
    after that midnight, so it is not listed. The edit of "1" during the sync must not move the state past it.
    """
    _FakeNetsuite(
        requests_mock,
        modified={"1": "2026-03-16T05:00:00Z", "2": "2026-03-16T14:30:00Z"},
        edits={"1": {"1": "2026-03-16T15:10:00Z"}},
        utc_offset=utc_offset,
    )

    with freeze_time("2026-03-16T15:00:00Z"):
        first_records, first_states, _ = _sync({INCREMENTAL_CURSOR: state}, window_in_days=window_in_days)
    with freeze_time("2026-03-19T12:00:00Z"):
        second_records, _, _ = _sync(first_states[-1], window_in_days=window_in_days)

    assert first_records == [("1", "2026-03-16T15:10:00Z")]
    assert ("2", "2026-03-16T14:30:00Z") in second_records


def test_sync_resumed_after_a_failure_reads_the_remaining_windows(requests_mock):
    """
    "1" is listed in the first window and edited before it is fetched, so it arrives with today's
    cursor. The sync then fails in the second window, which holds "2".
    """
    netsuite = _FakeNetsuite(
        requests_mock,
        modified={"1": "2026-01-05T08:00:00Z", "2": "2026-02-10T08:00:00Z"},
        edits={"1": {"1": "2026-03-16T10:04:00Z"}},
        fail_from="2026-01-30",
    )

    with freeze_time("2026-03-16T10:00:00Z"):
        first_records, first_states, error = _sync()
        netsuite.fail_from = None
        second_records, _, _ = _sync(first_states[-1])

    assert error is not None
    assert first_records == [("1", "2026-03-16T10:04:00Z")]
    # the second window opens at 2026-01-30 in the timezone of the account
    saved_state = _as_utc(first_states[-1][INCREMENTAL_CURSOR])
    assert all(saved_state <= _queried_from_utc("2026-01-30", offset) for offset in NETSUITE_ACCOUNT_UTC_OFFSETS)
    assert ("2", "2026-02-10T08:00:00Z") in second_records


@freeze_time("2026-03-16T20:00:00Z")
def test_state_of_the_last_window_is_the_newest_cursor(requests_mock):
    _FakeNetsuite(requests_mock, modified={"1": "2026-03-16T19:00:00Z", "2": "2026-03-16T18:00:00Z"})

    _, states, _ = _sync({INCREMENTAL_CURSOR: "2026-03-16T17:00:00Z"}, window_in_days=1)

    assert states[-1] == {INCREMENTAL_CURSOR: "2026-03-16T19:00:00Z"}


@freeze_time("2026-03-16T10:00:00Z")
def test_state_never_moves_back():
    stream = _make_stream()
    newer_state = {INCREMENTAL_CURSOR: "2026-03-16T09:59:00Z"}

    assert stream.get_updated_state(newer_state, {INCREMENTAL_CURSOR: "2026-03-16T09:58:00Z"}) == newer_state


@pytest.mark.parametrize(
    "sync_start, slice_end, expected",
    [
        pytest.param("2026-03-16T10:00:00Z", "2026-03-16", "2026-03-15T10:00:00Z", id="window ends today"),
        pytest.param("2026-03-16T20:00:00Z", "2026-03-17", "2026-03-16T10:00:00Z", id="window ends tomorrow"),
        pytest.param(
            "2026-03-16T20:00:00Z", "2026-03-18", "2026-03-16T19:55:00Z", id="window ends after the start of the sync in all timezones"
        ),
        pytest.param("2026-03-14T10:00:00Z", "2026-03-16", "2026-03-14T09:55:00Z", id="window ends after the start of a long sync"),
    ],
)
def test_state_limit_of_a_window(sync_start, slice_end, expected):
    with freeze_time(sync_start):
        stream = _make_stream()
    with freeze_time("2026-03-16T20:00:00Z"):
        assert stream.get_state_limit({"start": "2026-03-01", "end": slice_end}) == _as_utc(expected)


@freeze_time("2026-03-16T10:00:00Z")
def test_state_limit_without_a_window():
    assert _make_stream().get_state_limit(None) == _as_utc("2026-03-16T09:55:00Z")


@freeze_time("2026-03-16T10:00:00Z")
@pytest.mark.parametrize("window_in_days", [1, 2, 3, 30])
def test_unchanged_records_are_not_read_again_by_every_sync(requests_mock, window_in_days):
    """
    "1" changed late in the UTC day, and all later windows are empty. The saved state must reach the
    cursor of "2", or each sync emits both records again.
    """
    _FakeNetsuite(requests_mock, modified={"1": "2026-03-10T18:00:00Z", "2": "2026-03-10T20:00:00Z"})

    first_records, first_states, _ = _sync(window_in_days=window_in_days)
    second_records, _, _ = _sync(first_states[-1], window_in_days=window_in_days)

    assert first_records == [("1", "2026-03-10T18:00:00Z"), ("2", "2026-03-10T20:00:00Z")]
    assert first_states[-1] == {INCREMENTAL_CURSOR: "2026-03-10T20:00:00Z"}
    assert ("1", "2026-03-10T18:00:00Z") not in second_records


def _paged_collection(deleted_after_first_page):
    """Serve pages of two IDs. The given IDs leave the collection once a record of it is fetched."""
    listed = ["1", "2", "3", "4"]
    fetched = []

    def collection(request, context):
        offset = int(request.qs.get("offset", ["0"])[0])
        remaining = [record_id for record_id in listed if not (fetched and record_id in deleted_after_first_page)]
        page = remaining[offset : offset + 2]
        return {
            "items": [{"links": [{"href": _record_url(record_id)}]} for record_id in page],
            "hasMore": offset + 2 < len(remaining),
            "offset": offset,
            "count": len(page),
        }

    def record(record_id):
        def respond(request, context):
            if fetched and record_id in deleted_after_first_page:
                context.status_code = 404
                return _NONEXISTENT_ID_JSON
            fetched.append(record_id)
            return {"id": record_id, INCREMENTAL_CURSOR: "2026-03-10T08:00:00Z"}

        return respond

    return collection, record


_NONEXISTENT_ID_JSON = {
    "title": "Not Found",
    "status": 404,
    "o:errorDetails": [{"detail": "The journalentry instance for ID '2' does not exist.", "o:errorCode": "NONEXISTENT_ID"}],
}


@pytest.mark.parametrize("stream_class", [NetsuiteStream, IncrementalNetsuiteStream])
@pytest.mark.parametrize(
    "deleted, expected",
    [
        pytest.param(["1"], ["1", "2", "3", "4"], id="record deleted after it was fetched"),
        pytest.param(["2"], ["1", "3", "4"], id="record deleted before it is fetched"),
    ],
)
def test_record_deleted_during_the_read_hides_no_other_record(requests_mock, stream_class, deleted, expected):
    """
    The deletion moves "3" back to the first page. If the second page is requested only now, "3" is
    on no page that the stream reads.
    """
    stream = _make_real_stream(stream_class)
    collection, record = _paged_collection(deleted)
    requests_mock.get(f"{stream.url_base}{RECORD_PATH}journalentry", json=collection)
    for record_id in ("1", "2", "3", "4"):
        requests_mock.get(_record_url(record_id), json=record(record_id))

    records = list(stream.read_records(sync_mode=SyncMode.full_refresh, stream_slice={"start": "2026-03-01", "end": "2026-03-31"}))

    assert [record["id"] for record in records] == expected


def test_deleted_records_do_not_hide_the_share_of_locked_records(requests_mock):
    """2 of the 3 records that still exist are locked. With the deleted ones in the total, the share is 2 of 5."""
    stream = _make_real_stream()
    requests_mock.get(
        f"{stream.url_base}{RECORD_PATH}journalentry",
        json={"items": [{"links": [{"href": _record_url(record_id)}]} for record_id in (1, 2, 3, 4, 5)], "hasMore": False},
    )
    requests_mock.get(_record_url(1), json={"id": "1"})
    for record_id in (2, 4):
        requests_mock.get(_record_url(record_id), status_code=404, json=_NONEXISTENT_ID_JSON)
    for record_id in (3, 5):
        requests_mock.get(_record_url(record_id), status_code=400, json=_USER_ERROR_JSON)

    with pytest.raises(AirbyteTracedException, match="2 of 3 records inaccessible"):
        list(stream.read_records(sync_mode=SyncMode.full_refresh, stream_slice=None))


def test_missing_record_type_fails_the_read(requests_mock):
    """NetSuite gives the error code of a deleted record also for a list of records of an unknown type."""
    stream = _make_real_stream()
    missing_type = {
        "title": "Not Found",
        "status": 404,
        "o:errorDetails": [{"detail": "Record type 'journalentry' does not exist.", "o:errorCode": "NONEXISTENT_ID"}],
    }
    listed = {"items": [{"links": [{"href": _record_url(1)}]}], "hasMore": False}
    requests_mock.get(
        f"{stream.url_base}{RECORD_PATH}journalentry",
        response_list=[{"json": listed}, {"status_code": 404, "json": missing_type}],
    )
    requests_mock.get(_record_url(1), status_code=404, json=_NONEXISTENT_ID_JSON)

    assert list(stream.read_records(sync_mode=SyncMode.full_refresh, stream_slice=None)) == []
    with pytest.raises(AirbyteTracedException):
        list(stream.read_records(sync_mode=SyncMode.full_refresh, stream_slice=None))


def test_other_errors_still_fail_after_a_deleted_record(requests_mock):
    stream = _make_real_stream()
    requests_mock.get(
        f"{stream.url_base}{RECORD_PATH}journalentry",
        json={"items": [{"links": [{"href": _record_url(record_id)}]} for record_id in (1, 2)], "hasMore": False},
    )
    requests_mock.get(_record_url(1), status_code=404, json=_NONEXISTENT_ID_JSON)
    requests_mock.get(_record_url(2), status_code=404, json={"title": "Not Found", "status": 404})

    with pytest.raises(AirbyteTracedException):
        list(stream.read_records(sync_mode=SyncMode.full_refresh, stream_slice=None))


@pytest.mark.parametrize("failure", [{"status_code": 429}, {"status_code": 500}, {"exc": requests.exceptions.ConnectionError}])
def test_retries_wait_with_growing_delays(requests_mock, failure):
    stream = _make_real_stream()
    requests_mock.get(
        f"{stream.url_base}{RECORD_PATH}journalentry",
        response_list=[failure] * 5 + [{"json": {"items": [{"links": [{"href": _record_url(1)}]}], "hasMore": False}}],
    )
    requests_mock.get(_record_url(1), response_list=[failure, {"json": {"id": "1"}}])

    with patch("time.sleep") as sleep:
        records = list(stream.read_records(sync_mode=SyncMode.full_refresh, stream_slice=None))

    assert records == [{"id": "1"}]
    delays = [call.args[0] for call in sleep.call_args_list if call.args[0]]
    assert delays == [6, 11, 21, 41, 81, 6], "each request starts again with the shortest delay"


def test_only_the_urls_of_the_listed_records_are_kept(requests_mock):
    """A full refresh lists the whole record type before the first record is fetched."""
    stream = _make_real_stream()
    items = [{"id": str(record_id), "links": [{"rel": "self", "href": _record_url(record_id)}]} for record_id in (1, 2, 3)]
    requests_mock.get(
        f"{stream.url_base}{RECORD_PATH}journalentry",
        response_list=[
            {"json": {"items": items[:2], "hasMore": True, "offset": 0, "count": 2}},
            {"json": {"items": items[2:], "hasMore": False, "offset": 2, "count": 1}},
        ],
    )

    with patch.object(stream, "fetch_records", return_value=[]) as fetch_records:
        assert list(stream.read_records(sync_mode=SyncMode.full_refresh, stream_slice=None)) == []

    assert fetch_records.call_args.args[0] == [_record_url(1), _record_url(2), _record_url(3)]
