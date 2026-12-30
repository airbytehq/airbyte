# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Mock tests for the `nasa_apod` stream on the science.nasa.gov `apod-basic` endpoint.

The endpoint ignores date filters and `per_page`. It returns the newest pictures first,
25 for each page, and answers a page number past the last page with 200 and an empty list.
"""

from datetime import date, timedelta
from typing import Any, Dict, List, Optional

import pytest
import requests_mock
from _helpers import get_source
from freezegun import freeze_time
from jsonschema import Draft7Validator

from airbyte_cdk.models import Status, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, discover, read
from airbyte_cdk.test.state_builder import StateBuilder


_URL = "https://science.nasa.gov/wp-json/wp/v2/apod-basic"
_TODAY = "2026-12-15"
_PAGE_SIZE = 25
_MAX_REQUESTS = 20

# A configuration saved by 0.3.x: every option of the old spec is set.
_OLD_CONFIG = {
    "api_key": "a-saved-api-key",
    "concept_tags": True,
    "count": 5,
    "end_date": "2026-12-01",
    "start_date": "2026-11-01",
    "thumbs": True,
}


def _record(day: date) -> Dict[str, Any]:
    iso = day.isoformat()
    return {
        "date": iso,
        "post_id": int(day.strftime("%Y%m%d")),
        "title": f"Picture of {iso}",
        "permalink": f"https://science.nasa.gov/image-article/apod-{iso}/",
        "media_type": "image",
        "explanation": "<strong>Explanation:</strong> A picture.",
        "credit": '<a href="https://example.com">Someone</a>',
        "copyright": "Someone",
        "alt": "A picture.",
        "url": f"https://science.nasa.gov/image-article/apod-{iso}/",
        "hdurl": f"https://assets.science.nasa.gov/apod/{iso}.jpg",
        "basic_html": "<!doctype html><html></html>",
        "basic_html_url": f"https://science.nasa.gov/wp-json/wp/v2/apod-basic/{day.strftime('%y%m%d')}/html",
    }


def _feed(newest: str, days: int) -> List[Dict[str, Any]]:
    """Return `days` daily records, newest first, as the endpoint orders them."""
    start = date.fromisoformat(newest)
    return [_record(start - timedelta(days=offset)) for offset in range(days)]


def _mock_feed(mocker: requests_mock.Mocker, records: List[Dict[str, Any]], served_per_page: int = _PAGE_SIZE) -> None:
    """Serve `records` as the endpoint does: the server sets the page size and ignores `per_page`."""

    def _page(request, context):
        if mocker.call_count > _MAX_REQUESTS:
            raise AssertionError("the connector did not stop paginating")
        page = int(request.qs.get("page", ["1"])[0])
        context.status_code = 200
        context.headers["X-WP-Total"] = str(len(records))
        return records[(page - 1) * served_per_page : page * served_per_page]

    mocker.get(_URL, json=_page)


def _read(config: Dict[str, Any], sync_mode: SyncMode, state: Optional[list] = None) -> EntrypointOutput:
    catalog = CatalogBuilder().with_stream("nasa_apod", sync_mode).build()
    return read(get_source(config, state), config, catalog, state)


def _pages(mocker: requests_mock.Mocker) -> List[int]:
    return [int(request.qs["page"][0]) for request in mocker.request_history]


def _dates(output: EntrypointOutput) -> List[str]:
    return [message.record.data["date"] for message in output.records]


def _final_cursor(output: EntrypointOutput) -> Optional[str]:
    return output.most_recent_state.stream_state.__dict__.get("date")


@freeze_time(_TODAY)
def test_full_refresh_without_start_date_reads_every_page_until_the_empty_page():
    feed = _feed(_TODAY, 60)
    with requests_mock.Mocker() as mocker:
        _mock_feed(mocker, feed)
        output = _read({}, SyncMode.full_refresh)

    # Page 3 has 10 records. The connector does not know the page size, so it reads page 4, which is empty.
    assert _pages(mocker) == [1, 2, 3, 4]
    assert all(set(request.qs) == {"page"} for request in mocker.request_history)
    assert _dates(output) == [record["date"] for record in feed]
    assert output.records[0].record.data == feed[0]


@freeze_time(_TODAY)
def test_full_refresh_stops_on_the_empty_page_after_the_last_full_page():
    feed = _feed(_TODAY, 2 * _PAGE_SIZE)
    with requests_mock.Mocker() as mocker:
        _mock_feed(mocker, feed)
        output = _read({}, SyncMode.full_refresh)

    assert _pages(mocker) == [1, 2, 3]
    assert len(output.records) == 2 * _PAGE_SIZE
    assert not output.errors


@freeze_time(_TODAY)
@pytest.mark.parametrize("served_per_page", [10, 20, 50])
def test_full_refresh_reads_every_record_when_the_server_changes_its_page_size(served_per_page):
    feed = _feed(_TODAY, 60)
    with requests_mock.Mocker() as mocker:
        _mock_feed(mocker, feed, served_per_page)
        output = _read({}, SyncMode.full_refresh)

    assert _dates(output) == [record["date"] for record in feed]
    assert not output.errors


@freeze_time(_TODAY)
def test_start_date_stops_the_pagination_and_drops_older_records():
    feed = _feed(_TODAY, 200)
    # 2026-10-31 is the 46th record, on page 2.
    config = {"start_date": "2026-10-31"}
    with requests_mock.Mocker() as mocker:
        _mock_feed(mocker, feed)
        output = _read(config, SyncMode.full_refresh)

    assert _pages(mocker) == [1, 2]
    dates = _dates(output)
    assert dates[0] == _TODAY
    assert min(dates) == "2026-10-31"
    assert len(dates) == 46


@freeze_time(_TODAY)
def test_incremental_resumes_from_0_3_x_state_with_the_lookback_window():
    feed = _feed(_TODAY, 200)
    # 0.3.32 wrote this state shape. The lookback window of 31 days moves the floor to 2026-10-20.
    state = StateBuilder().with_stream_state("nasa_apod", {"date": "2026-11-20"}).build()
    with requests_mock.Mocker() as mocker:
        _mock_feed(mocker, feed)
        output = _read({"api_key": "a-saved-api-key", "start_date": "2020-01-01"}, SyncMode.incremental, state)

    # Page 3 ends at 2026-10-02, below the floor, so it is the last page.
    assert _pages(mocker) == [1, 2, 3]
    dates = _dates(output)
    assert dates[0] == _TODAY
    assert min(dates) == "2026-10-20"
    assert len(dates) == 57
    assert _final_cursor(output) == _TODAY


@freeze_time(_TODAY)
def test_incremental_reads_a_late_picture_inside_the_lookback_window():
    # NASA publishes the picture of 2026-12-01 after the first sync saved a later cursor value.
    late = "2026-12-01"
    feed = _feed(_TODAY, 100)
    first_feed = [record for record in feed if record["date"] != late]
    with requests_mock.Mocker() as mocker:
        _mock_feed(mocker, first_feed)
        first = _read({}, SyncMode.incremental)
    assert late not in _dates(first)
    assert _final_cursor(first) == _TODAY

    state = StateBuilder().with_stream_state("nasa_apod", first.most_recent_state.stream_state.__dict__).build()
    with requests_mock.Mocker() as mocker:
        _mock_feed(mocker, feed)
        second = _read({}, SyncMode.incremental, state)

    assert late in _dates(second)
    assert min(_dates(second)) == "2026-11-14"


@freeze_time(_TODAY)
def test_incremental_from_the_state_of_a_previous_read_reads_only_the_newest_pages():
    first_feed = _feed("2026-12-14", 120)
    with requests_mock.Mocker() as mocker:
        _mock_feed(mocker, first_feed)
        first = _read({"start_date": "2026-10-01"}, SyncMode.incremental)
    assert _final_cursor(first) == "2026-12-14"

    state = StateBuilder().with_stream_state("nasa_apod", first.most_recent_state.stream_state.__dict__).build()
    second_feed = _feed(_TODAY, 121)
    with requests_mock.Mocker() as mocker:
        _mock_feed(mocker, second_feed)
        second = _read({"start_date": "2026-10-01"}, SyncMode.incremental, state)

    assert _pages(mocker) == [1, 2]
    assert min(_dates(second)) == "2026-11-13"
    assert _final_cursor(second) == _TODAY


@freeze_time(_TODAY)
def test_state_far_in_the_future_sends_no_request_and_emits_no_records():
    state = StateBuilder().with_stream_state("nasa_apod", {"date": "9999-12-31"}).build()
    with requests_mock.Mocker() as mocker:
        _mock_feed(mocker, _feed(_TODAY, 100))
        output = _read({}, SyncMode.incremental, state)

    assert _pages(mocker) == []
    assert output.records == []
    assert _final_cursor(output) == "9999-12-31"


@freeze_time(_TODAY)
def test_a_picture_published_during_the_read_repeats_one_record_and_loses_none():
    feed = _feed("2026-12-14", 60)
    feed_after_publication = _feed(_TODAY, 61)
    with requests_mock.Mocker() as mocker:
        mocker.get(
            _URL,
            [
                {"json": feed[0:25]},
                {"json": feed_after_publication[25:50]},
                {"json": feed_after_publication[50:75]},
                {"json": []},
            ],
        )
        output = _read({}, SyncMode.full_refresh)

    dates = _dates(output)
    assert len(dates) == 61
    assert sorted(set(dates)) == sorted(record["date"] for record in feed)
    assert dates.count(feed[24]["date"]) == 2


@freeze_time(_TODAY)
def test_configuration_saved_by_0_3_x_still_works_and_its_api_key_is_not_sent():
    feed = _feed(_TODAY, 60)
    with requests_mock.Mocker() as mocker:
        _mock_feed(mocker, feed)
        output = _read(_OLD_CONFIG, SyncMode.full_refresh)

    assert not output.errors
    # `end_date` was never used: records after it are still read.
    assert _dates(output)[0] == _TODAY
    assert min(_dates(output)) == "2026-11-01"
    for request in mocker.request_history:
        assert set(request.qs) == {"page"}
        assert "a-saved-api-key" not in request.url


@pytest.mark.parametrize("config", [{}, _OLD_CONFIG], ids=["empty", "saved_by_0_3_x"])
def test_check_succeeds_without_an_api_key_and_with_an_old_configuration(config):
    with requests_mock.Mocker() as mocker:
        _mock_feed(mocker, _feed(_TODAY, 30))
        output = get_source(config).check(logger=None, config=config)
    assert output.status == Status.SUCCEEDED


def test_spec_requires_no_field_and_hides_the_unused_options():
    spec = get_source({}).spec(logger=None).connectionSpecification
    assert not spec.get("required")
    assert spec["properties"]["api_key"]["airbyte_secret"] is True
    unused = {"api_key", "concept_tags", "count", "end_date", "thumbs"}
    assert set(spec["properties"]) == unused | {"start_date"}
    assert all(spec["properties"][name].get("airbyte_hidden") is True for name in unused)
    assert not spec["properties"]["start_date"].get("airbyte_hidden")


def _variant(**changes: Any) -> Dict[str, Any]:
    record = _record(date(2025, 3, 2))
    record.update(changes)
    return record


# Value shapes seen in the live archive: `media_type` is `image`, `video`, `iframe` or null,
# and some text fields are empty strings.
_LIVE_SHAPES = [
    _variant(),
    _variant(media_type="video"),
    _variant(media_type="iframe", alt=""),
    _variant(media_type=None, explanation="", copyright="", credit="", alt=""),
    _variant(hdurl=""),
]


@pytest.mark.parametrize("record", _LIVE_SHAPES, ids=["image", "video", "iframe", "null_media_type", "empty_hdurl"])
def test_schema_types_accept_the_value_shapes_of_the_live_archive(record):
    # This checks the types only. The validator ignores `format: uri` and an empty `hdurl` is not a URI,
    # so a format check would reject records of the live archive.
    output = discover(get_source({}), {})
    (stream,) = output.catalog.catalog.streams
    Draft7Validator(stream.json_schema).validate(record)
    assert set(record) <= set(stream.json_schema["properties"])


def test_schema_keeps_every_field_of_0_3_x():
    output = discover(get_source({}), {})
    (stream,) = output.catalog.catalog.streams
    properties = stream.json_schema["properties"]
    old_fields = {
        "concept_tags": ["null", "boolean"],
        "concepts": ["null", "object", "string"],
        "copyright": ["null", "string"],
        "date": ["null", "string"],
        "explanation": ["null", "string"],
        "hdurl": ["null", "string"],
        "media_type": ["null", "string"],
        "resource": ["null", "object"],
        "service_version": ["null", "string"],
        "thumbnail_url": ["null", "string"],
        "title": ["null", "string"],
        "url": ["null", "string"],
    }
    assert {name: properties[name]["type"] for name in old_fields} == old_fields
    assert properties["date"]["format"] == "%Y-%m-%d"
    assert stream.json_schema["additionalProperties"] is True


def test_discover_keeps_the_date_cursor_and_declares_no_primary_key():
    output = discover(get_source({}), {})
    (stream,) = output.catalog.catalog.streams
    assert stream.default_cursor_field == ["date"]
    assert stream.source_defined_cursor is True
    assert not stream.source_defined_primary_key
