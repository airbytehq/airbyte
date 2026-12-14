# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from typing import Any, Mapping, Optional
from urllib.parse import urlencode

import pytest
import yaml
from conftest import _YAML_FILE_PATH, get_source
from freezegun import freeze_time

from airbyte_cdk.models import AirbyteStateBlob, AirbyteStateMessage, SyncMode
from airbyte_cdk.sources.declarative.parsers.manifest_reference_resolver import ManifestReferenceResolver
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.state_builder import StateBuilder


CONFIG = {"api_key": "test", "start_date": "2024-01-01T00:00:00Z", "page_limit": "50"}
START_DATE_EPOCH = 1704067200  # 2024-01-01T00:00:00Z
STATE_EPOCH = 1706745600  # 2024-02-01T00:00:00Z
ONE_DAY = 24 * 60 * 60
NOW = "2024-03-01T00:00:00Z"
BASE_URL = "https://api2.frontapp.com"
COMPANY_URL = "https://acme.api.frontapp.com"

API_FILTERED_STREAMS = [
    pytest.param("events", "emitted_at", "q[after]", id="events"),
    pytest.param("contacts", "updated_at", "q[updated_after]", id="contacts"),
]


def _response(records: list[Mapping[str, Any]]) -> HttpResponse:
    return HttpResponse(body=json.dumps({"_results": records, "_pagination": {"next": None}}), status_code=200)


def _request(path: str, query_params: Mapping[str, str]) -> HttpRequest:
    return HttpRequest(url=f"{BASE_URL}/{path}", query_params=dict(query_params))


def _read(stream_name: str, sync_mode: SyncMode, state: Optional[list[AirbyteStateMessage]] = None) -> EntrypointOutput:
    catalog = CatalogBuilder().with_stream(stream_name, sync_mode).build()
    return read(get_source(CONFIG, state), CONFIG, catalog, state)


@freeze_time(NOW)
@pytest.mark.parametrize("stream_name, cursor_field, filter_param", API_FILTERED_STREAMS)
def test_sync_without_state_filters_from_start_date(stream_name: str, cursor_field: str, filter_param: str) -> None:
    request = _request(stream_name, {"limit": "50", filter_param: str(START_DATE_EPOCH)})
    with HttpMocker() as http_mocker:
        http_mocker.get(request, _response([{"id": "rec_1", cursor_field: START_DATE_EPOCH + ONE_DAY}]))

        output = _read(stream_name, SyncMode.incremental)

        assert not output.errors
        assert len(output.records) == 1
        http_mocker.assert_number_of_calls(request, 1)


@freeze_time(NOW)
@pytest.mark.parametrize(
    "state_value",
    [str(STATE_EPOCH), STATE_EPOCH, str(STATE_EPOCH * 1000), STATE_EPOCH * 1000],
    ids=["seconds_string", "seconds_int", "milliseconds_string", "milliseconds_int"],
)
@pytest.mark.parametrize("stream_name, cursor_field, filter_param", API_FILTERED_STREAMS)
def test_sync_with_state_filters_from_state_minus_lookback_window(
    stream_name: str, cursor_field: str, filter_param: str, state_value: Any
) -> None:
    state = StateBuilder().with_stream_state(stream_name, {cursor_field: state_value}).build()
    request = _request(stream_name, {"limit": "50", filter_param: str(STATE_EPOCH - ONE_DAY)})
    newest_cursor_value = STATE_EPOCH + ONE_DAY
    with HttpMocker() as http_mocker:
        http_mocker.get(request, _response([{"id": "rec_1", cursor_field: newest_cursor_value + 0.25}]))

        output = _read(stream_name, SyncMode.incremental, state)

        assert not output.errors
        assert len(output.records) == 1
        http_mocker.assert_number_of_calls(request, 1)
        assert output.most_recent_state.stream_state == AirbyteStateBlob({cursor_field: str(newest_cursor_value)})


@freeze_time(NOW)
@pytest.mark.parametrize("next_url_has_filter", [False, True], ids=["next_url_without_filter", "next_url_with_filter"])
@pytest.mark.parametrize("stream_name, cursor_field, filter_param", API_FILTERED_STREAMS)
def test_next_pages_keep_the_filter(stream_name: str, cursor_field: str, filter_param: str, next_url_has_filter: bool) -> None:
    state = StateBuilder().with_stream_state(stream_name, {cursor_field: str(STATE_EPOCH)}).build()
    filter_value = str(STATE_EPOCH - ONE_DAY)
    first_page = _request(stream_name, {"limit": "50", filter_param: filter_value})
    second_page_params = {"limit": "50", "page_token": "page_2", filter_param: filter_value}
    # Front's next URL is on the company host and can carry the original query; the filter must still be sent only once.
    next_query = second_page_params if next_url_has_filter else {"limit": "50", "page_token": "page_2"}
    second_page = HttpRequest(url=f"{COMPANY_URL}/{stream_name}", query_params=second_page_params)
    with HttpMocker() as http_mocker:
        http_mocker.get(
            first_page,
            HttpResponse(
                body=json.dumps(
                    {
                        "_results": [{"id": "rec_1", cursor_field: STATE_EPOCH + ONE_DAY}],
                        "_pagination": {"next": f"{COMPANY_URL}/{stream_name}?{urlencode(next_query)}"},
                    }
                ),
                status_code=200,
            ),
        )
        http_mocker.get(second_page, _response([{"id": "rec_2", cursor_field: STATE_EPOCH + 2 * ONE_DAY}]))

        output = _read(stream_name, SyncMode.incremental, state)

        assert not output.errors
        assert len(output.records) == 2
        http_mocker.assert_number_of_calls(first_page, 1)
        http_mocker.assert_number_of_calls(second_page, 1)


@freeze_time(NOW)
@pytest.mark.parametrize("stream_name, cursor_field, filter_param", API_FILTERED_STREAMS)
def test_lookback_window_does_not_reach_before_start_date(stream_name: str, cursor_field: str, filter_param: str) -> None:
    state = StateBuilder().with_stream_state(stream_name, {cursor_field: str(START_DATE_EPOCH + 3600)}).build()
    request = _request(stream_name, {"limit": "50", filter_param: str(START_DATE_EPOCH)})
    with HttpMocker() as http_mocker:
        http_mocker.get(request, _response([]))

        output = _read(stream_name, SyncMode.incremental, state)

        assert not output.errors
        http_mocker.assert_number_of_calls(request, 1)


@freeze_time(NOW)
@pytest.mark.parametrize("stream_name, cursor_field, filter_param", API_FILTERED_STREAMS)
def test_full_refresh_filters_from_start_date(stream_name: str, cursor_field: str, filter_param: str) -> None:
    request = _request(stream_name, {"limit": "50", filter_param: str(START_DATE_EPOCH)})
    with HttpMocker() as http_mocker:
        http_mocker.get(request, _response([{"id": "rec_1", cursor_field: START_DATE_EPOCH + ONE_DAY}]))

        output = _read(stream_name, SyncMode.full_refresh)

        assert not output.errors
        assert len(output.records) == 1
        http_mocker.assert_number_of_calls(request, 1)


@freeze_time(NOW)
def test_contacts_notes_still_lists_every_contact_as_parent() -> None:
    contacts_request = _request("contacts", {"limit": "50"})
    notes_request = _request("contacts/crd_1/notes", {"limit": "50"})
    with HttpMocker() as http_mocker:
        http_mocker.get(contacts_request, _response([{"id": "crd_1", "updated_at": START_DATE_EPOCH - ONE_DAY}]))
        http_mocker.get(notes_request, _response([{"body": "note", "created_at": START_DATE_EPOCH + ONE_DAY}]))

        output = _read("contacts_notes", SyncMode.incremental)

        assert not output.errors
        assert len(output.records) == 1
        http_mocker.assert_number_of_calls(contacts_request, 1)
        http_mocker.assert_number_of_calls(notes_request, 1)


def test_contacts_notes_parent_cursor_mirrors_contacts_cursor() -> None:
    manifest = ManifestReferenceResolver().preprocess_manifest(yaml.safe_load(_YAML_FILE_PATH.read_text()))
    streams = manifest["definitions"]["streams"]
    contacts_cursor = streams["contacts"]["incremental_sync"]
    parent_stream = streams["contacts_notes"]["retriever"]["partition_router"]["parent_stream_configs"][0]["stream"]

    assert parent_stream["name"] == "contacts"
    assert parent_stream["incremental_sync"] == {
        key: value for key, value in contacts_cursor.items() if key not in ("start_time_option", "lookback_window")
    }
