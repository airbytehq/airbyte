#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import copy
import json
import logging
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, List, Mapping, Optional
from unittest.mock import Mock

import pytest
from requests_mock import Mocker
from source_zenloop import SourceZenloop
from source_zenloop.components import ZenloopPartitionRouter

from airbyte_cdk.models import AirbyteStateMessageSerializer, SyncMode
from airbyte_cdk.sources.declarative.partition_routers.substream_partition_router import ParentStreamConfig
from airbyte_cdk.sources.types import Record, StreamSlice


CONNECTOR_ROOT = Path(__file__).resolve().parents[1]
ANSWER_STREAMS = [("answers", "survey_id", "surveys"), ("answers_survey_group", "survey_group_id", "survey_groups")]


def _stream(stream_name: str, config: Mapping[str, Any], state: Optional[List[Mapping[str, Any]]] = None):
    # CDK 7 sources read config and state only from the constructor, as `run.py` passes them.
    state_messages = [AirbyteStateMessageSerializer.load(copy.deepcopy(message)) for message in state] if state else None
    source = SourceZenloop(catalog=None, config=config, state=state_messages)
    return next(stream for stream in source.streams(config) if stream.name == stream_name)


def _state_message(stream_name: str, stream_state: Mapping[str, Any]) -> Mapping[str, Any]:
    return {"type": "STREAM", "stream": {"stream_descriptor": {"name": stream_name}, "stream_state": stream_state}}


@pytest.mark.parametrize("config_field", ["survey_id", "survey_group_id"])
@pytest.mark.parametrize("parent_id", [None, "", "configured-parent"])
def test_partition_router(config_field: str, parent_id: Optional[str]) -> None:
    parent_slice = StreamSlice(partition={}, cursor_slice={})
    parent_partition = Mock()
    parent_partition.read.return_value = [
        Record(data={"public_hash_id": "parent-1"}, stream_name="parent", associated_slice=parent_slice),
        Record(data={"public_hash_id": "parent-2"}, stream_name="parent", associated_slice=parent_slice),
    ]
    parent = Mock()
    parent.generate_partitions.return_value = [parent_partition]
    config = {config_field: parent_id}
    router = ZenloopPartitionRouter(
        parent_stream_configs=[
            ParentStreamConfig(stream=parent, parent_key="public_hash_id", partition_field="id", config=config, parameters={})
        ],
        config=config,
        parameters={"config_parent_field": config_field},
    )

    slices = list(router.stream_slices())

    ids = [parent_id] if parent_id else ["parent-1", "parent-2"]
    assert slices == [StreamSlice(partition={"id": value, "parent_slice": {}}, cursor_slice={}) for value in ids]
    if parent_id:
        parent.generate_partitions.assert_not_called()
        parent_partition.read.assert_not_called()
    else:
        parent.generate_partitions.assert_called_once()
        parent_partition.read.assert_called_once()


def test_discover() -> None:
    config = {"api_token": "test-token"}
    catalog = SourceZenloop(catalog=None, config=config, state=None).discover(logging.getLogger(), config)
    assert [stream.name for stream in catalog.streams] == ["surveys", "survey_groups", "properties", "answers", "answers_survey_group"]
    for stream in catalog.streams:
        if stream.name in {"answers", "answers_survey_group"}:
            assert stream.default_cursor_field == ["inserted_at"]
            assert stream.supported_sync_modes == [SyncMode.full_refresh, SyncMode.incremental]


@pytest.mark.parametrize("stream_name,config_field,parent_path", ANSWER_STREAMS)
def test_legacy_partition_state_resumes_and_advances(stream_name: str, config_field: str, parent_path: str, requests_mock: Mocker) -> None:
    sample_state = json.loads((CONNECTOR_ROOT / "integration_tests/sample_state.json").read_text())
    legacy_message = next(item for item in sample_state if item["stream"]["stream_descriptor"]["name"] == stream_name)
    legacy_state = legacy_message["stream"]["stream_state"]
    parent_id = legacy_state["states"][0]["partition"]["id"]
    config = {"api_token": "test-token", config_field: parent_id, "date_from": "2021-08-01"}
    stream = _stream(stream_name, config, [legacy_message])
    assert stream.cursor.state["states"] == [
        {"partition": {"id": parent_id, "parent_slice": {}}, "cursor": {"inserted_at": "2021-08-18T08:35:49.540000Z"}}
    ]
    first_partition = next(iter(stream.generate_partitions()))
    first_slice = first_partition.to_slice()
    assert first_slice.partition == {"id": parent_id, "parent_slice": {}}
    assert first_slice.cursor_slice["start_time"] == "2021-08-18T08:35:49.540000Z"
    record = {"id": "answer-1", "inserted_at": "2021-08-20T09:00:00.000Z"}
    requests_mock.get(f"https://api.zenloop.com/v1/{parent_path}/{parent_id}/answers", json={"answers": [record]})
    records = list(first_partition.read())
    assert [dict(item.data) for item in records] == [record]
    for item in records:
        stream.cursor.observe(item)
    stream.cursor.close_partition(first_partition)
    # CDK 7 writes the cursor value in the cursor `datetime_format` and adds the global-cursor fields.
    assert stream.cursor.state == {
        "use_global_cursor": False,
        "states": [{"partition": {"id": parent_id, "parent_slice": {}}, "cursor": {"inserted_at": "2021-08-20T09:00:00.000000Z"}}],
        "lookback_window": 0,
    }
    resumed_stream = _stream(stream_name, config, [_state_message(stream_name, stream.cursor.state)])
    assert next(iter(resumed_stream.generate_partitions())).to_slice().cursor_slice["start_time"] == "2021-08-20T09:00:00.000000Z"


@pytest.mark.parametrize("stream_name,config_field,parent_path", ANSWER_STREAMS)
@pytest.mark.parametrize("date_from", [None, "", "2021-10-24", "2021-10-24T03:30:30Z"])
def test_date_from_compatibility(
    stream_name: str, config_field: str, parent_path: str, date_from: Optional[str], requests_mock: Mocker
) -> None:
    config = {"api_token": "test-token", config_field: "parent-1"}
    if date_from is not None:
        config["date_from"] = date_from
    stream = _stream(stream_name, config)
    first_partition = next(iter(stream.generate_partitions()))
    expected_start = "2021-10-24" if date_from else datetime.now(timezone.utc).strftime("%Y-%m-%d")
    assert first_partition.to_slice().cursor_slice["start_time"] == f"{expected_start}T00:00:00.000000Z"
    requests_mock.get(f"https://api.zenloop.com/v1/{parent_path}/parent-1/answers", json={"answers": []})
    assert list(first_partition.read()) == []
    assert requests_mock.last_request.qs["date_from"] == [f"{expected_start}t00:00:00.000000z"]
