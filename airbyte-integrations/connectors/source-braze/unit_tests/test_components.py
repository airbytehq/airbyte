#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

from pathlib import Path

import yaml

from airbyte_cdk.sources.declarative.transformations.add_fields import AddedFieldDefinition, AddFields
from airbyte_cdk.sources.types import StreamSlice


def test_string_to_dict_transformation(components_module):
    """
    Test that given string record transforms to dict with given name and value as a record itself.
    """
    TransformToRecordComponent = components_module.TransformToRecordComponent
    added_field = AddedFieldDefinition(value_type=str, path=["append_key"], value="{{ record }}", parameters={})
    transformation = TransformToRecordComponent(fields=[added_field], parameters={})
    record = transformation.transform(record="StringRecord", config={}, stream_state={}, stream_slice={})
    expected_record = {"append_key": "StringRecord"}
    assert record == expected_record


def test_events_analytics_includes_event_name(manifest_path: Path) -> None:
    manifest = yaml.safe_load(manifest_path.read_text(encoding="utf-8"))
    stream = manifest["definitions"]["streams"]["events_analytics"]
    [field_transform] = stream["transformations"]
    transform = AddFields(
        fields=[AddedFieldDefinition(**field, value_type=str, parameters={}) for field in field_transform["fields"]],
        parameters={},
    )
    record = {"time": "2026-02-02", "count": 3}
    stream_slice = StreamSlice(partition={"event": "trial_started"}, cursor_slice={})

    transform.transform(record=record, config={}, stream_slice=stream_slice)

    assert record["event_name"] == "trial_started"
    assert record["event_id"] == "trial_started"
