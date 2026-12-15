# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from pathlib import Path
from typing import Any, List, Mapping

import pytest

from airbyte_cdk.models import AirbyteStream, SyncMode
from airbyte_cdk.test.entrypoint_wrapper import discover
from airbyte_cdk.test.mock_http import HttpMocker
from unit_tests.conftest import CONFIG, STREAM_ENDPOINTS, get_source, json_response, list_request, read_full_refresh, records_of


PLANHAT_DOCUMENTED_PROPERTIES_PATH = Path(__file__).parent / "resource" / "planhat_documented_properties.json"
STREAMS_WITHOUT_PLANHAT_DOCUMENTATION = {"workflows"}


def planhat_documented_properties() -> Mapping[str, List[str]]:
    return json.loads(PLANHAT_DOCUMENTED_PROPERTIES_PATH.read_text())


def discovered_streams_by_name() -> Mapping[str, AirbyteStream]:
    return {stream.name: stream for stream in discover(get_source(CONFIG), CONFIG).catalog.catalog.streams}


def records_with_ids(stream_name: str, first_record_index: int, number_of_records: int) -> List[Mapping[str, Any]]:
    return [{"_id": f"{stream_name}-{record_index}"} for record_index in range(first_record_index, first_record_index + number_of_records)]


def test_discover_lists_exactly_the_planhat_streams() -> None:
    assert set(discovered_streams_by_name()) == set(STREAM_ENDPOINTS)


def test_every_stream_but_workflows_has_documented_planhat_properties() -> None:
    assert set(planhat_documented_properties()) == set(STREAM_ENDPOINTS) - STREAMS_WITHOUT_PLANHAT_DOCUMENTATION


@pytest.mark.parametrize("stream_name", sorted(set(STREAM_ENDPOINTS) - STREAMS_WITHOUT_PLANHAT_DOCUMENTATION))
def test_stream_schema_declares_every_property_planhat_documents(stream_name: str) -> None:
    declared_properties = set(discovered_streams_by_name()[stream_name].json_schema["properties"])

    undeclared_documented_properties = sorted(set(planhat_documented_properties()[stream_name]) - declared_properties)

    assert undeclared_documented_properties == []


@pytest.mark.parametrize("stream_name", sorted(STREAM_ENDPOINTS))
def test_stream_is_full_refresh_only_with_id_primary_key(stream_name: str) -> None:
    discovered_stream = discovered_streams_by_name()[stream_name]

    assert discovered_stream.supported_sync_modes == [SyncMode.full_refresh]
    assert discovered_stream.source_defined_primary_key == [["_id"]]


@pytest.mark.parametrize("stream_name", sorted(STREAM_ENDPOINTS))
def test_stream_schema_declares_nullable_id_and_allows_undeclared_fields(stream_name: str) -> None:
    stream_schema = discovered_streams_by_name()[stream_name].json_schema

    assert "null" in stream_schema["properties"]["_id"]["type"]
    assert stream_schema["additionalProperties"] is True


@pytest.mark.parametrize("stream_name", sorted(STREAM_ENDPOINTS))
def test_stream_requests_its_path_with_bearer_token_and_pages_by_its_page_size(http_mocker: HttpMocker, stream_name: str) -> None:
    page_size = STREAM_ENDPOINTS[stream_name].page_size

    http_mocker.get(
        list_request(stream_name, offset=0, with_auth_header=True),
        json_response(records_with_ids(stream_name, 0, page_size)),
    )
    http_mocker.get(
        list_request(stream_name, offset=page_size, with_auth_header=True),
        json_response(records_with_ids(stream_name, page_size, 1)),
    )

    output = read_full_refresh(stream_name)

    assert records_of(output, stream_name) == records_with_ids(stream_name, 0, page_size + 1)
    assert not output.errors


@pytest.mark.parametrize("stream_name", sorted(STREAM_ENDPOINTS))
def test_stream_emits_nothing_for_an_empty_response(http_mocker: HttpMocker, stream_name: str) -> None:
    http_mocker.get(list_request(stream_name), json_response([]))

    output = read_full_refresh(stream_name)

    assert records_of(output, stream_name) == []
    assert not output.errors


def test_all_streams_sync_together(http_mocker: HttpMocker) -> None:
    for stream_name in STREAM_ENDPOINTS:
        http_mocker.get(list_request(stream_name), json_response(records_with_ids(stream_name, 0, 2)))

    output = read_full_refresh(*STREAM_ENDPOINTS)

    for stream_name in STREAM_ENDPOINTS:
        assert records_of(output, stream_name) == records_with_ids(stream_name, 0, 2)

    assert not output.errors
