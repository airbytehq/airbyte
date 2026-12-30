# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

import base64
from typing import Any

import pytest
from source_iotdb.models import Column, TableSchema
from source_iotdb.timestamps import TimestampCodec
from source_iotdb.types import build_json_schema, field_to_airbyte_value


class FakeField:
    def __init__(self, value: Any, *, is_null: bool = False) -> None:
        self.value = value
        self.null = is_null

    def is_null(self) -> bool:
        return self.null

    def get_long_value(self) -> int:
        return self.value

    def get_int_value(self) -> int:
        return self.value

    def get_bool_value(self) -> bool:
        return self.value

    def get_float_value(self) -> float:
        return self.value

    def get_double_value(self) -> float:
        return self.value

    def get_string_value(self) -> str:
        return self.value

    def get_binary_value(self) -> bytes:
        return self.value


def test_schema_primary_key_and_schema(sensor_schema: TableSchema) -> None:
    assert sensor_schema.time_column_name == "time"
    assert sensor_schema.primary_key == ["time", "device_id", "region"]
    schema = build_json_schema(sensor_schema)
    assert schema["required"] == ["time"]
    assert schema["properties"]["time"] == {
        "type": "string",
        "format": "date-time",
        "airbyte_type": "timestamp_with_timezone",
    }
    assert schema["properties"]["device_id"] == {"type": ["null", "string"]}
    assert schema["properties"]["region"] == {"type": ["null", "string"]}
    assert schema["properties"]["temperature"] == {"type": ["null", "number"]}
    assert schema["properties"]["reading_date"]["format"] == "date"
    assert schema["properties"]["payload"]["description"] == "Base64-encoded binary value."


def test_custom_time_column() -> None:
    schema = TableSchema.from_describe_rows(
        "custom_time",
        [("event_time", "TIMESTAMP", "TIME"), ("id", "STRING", "TAG"), ("value", "DOUBLE", "FIELD")],
    )
    assert schema.time_column_name == "event_time"
    assert schema.primary_key == ["event_time", "id"]


@pytest.mark.parametrize(
    "rows",
    [
        [("id", "STRING", "TAG"), ("value", "DOUBLE", "FIELD")],
        [("time", "TIMESTAMP", "TIME"), ("time2", "TIMESTAMP", "TIME")],
        [("time", "TIMESTAMP", "TIME"), ("time", "STRING", "TAG")],
        [("time", "TIMESTAMP", "TIME"), ("id", "INT32", "TAG")],
        [("time", "TIMESTAMP", "TIME"), ("value", "UNSUPPORTED", "FIELD")],
    ],
)
def test_invalid_schemas(rows: list[tuple[str, str, str]]) -> None:
    with pytest.raises(ValueError):
        TableSchema.from_describe_rows("bad_table", rows)


@pytest.mark.parametrize(
    ("data_type", "field", "expected"),
    [
        ("TIMESTAMP", FakeField(1_700_000_000_123), "2023-11-14T22:13:20.123Z"),
        ("TIME", FakeField(1_700_000_000_123), "2023-11-14T22:13:20.123Z"),
        ("DATE", FakeField("2024-01-02"), "2024-01-02"),
        ("BOOLEAN", FakeField(True), True),
        ("INT32", FakeField(7), 7),
        ("INT64", FakeField(1_234_567_890_123), 1_234_567_890_123),
        ("FLOAT", FakeField(1.5), 1.5),
        ("DOUBLE", FakeField(2.25), 2.25),
        ("TEXT", FakeField("hello"), "hello"),
        ("STRING", FakeField("world"), "world"),
        ("BLOB", FakeField(b"\x00\x01abc"), base64.b64encode(b"\x00\x01abc").decode("ascii")),
    ],
)
def test_field_to_airbyte_value(data_type: str, field: FakeField, expected: Any) -> None:
    assert field_to_airbyte_value(field, data_type, TimestampCodec("ms")) == expected


def test_null_field() -> None:
    assert field_to_airbyte_value(FakeField(1, is_null=True), "INT32", TimestampCodec("ms")) is None


def test_non_finite_float_is_rejected() -> None:
    with pytest.raises(ValueError, match="finite"):
        field_to_airbyte_value(FakeField(float("nan")), "DOUBLE", TimestampCodec("ms"))


def test_column_normalizes_case() -> None:
    column = Column(name="device_id", data_type="string", category="tag")
    assert column.data_type == "STRING"
    assert column.category == "TAG"
