# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

from collections import deque
from typing import Any, cast

from iotdb.table_session import TableSession
from source_iotdb.config import IoTDBConfig
from source_iotdb.connection import IoTDBConnection
from source_iotdb.models import TableSchema
from source_iotdb.timestamps import TimestampCodec


class _Field:
    def __init__(self, value: Any = None, *, is_null: bool = False) -> None:
        self._value = value
        self._is_null = is_null

    def is_null(self) -> bool:
        return self._is_null

    def get_long_value(self) -> Any:
        return self._value

    def get_string_value(self) -> Any:
        return self._value

    def get_double_value(self) -> Any:
        return self._value


class _Record:
    def __init__(self, fields: list[_Field]) -> None:
        self._fields = fields

    def get_fields(self) -> list[_Field]:
        return self._fields


class _Dataset:
    def __init__(self, records: list[_Record]) -> None:
        self._records = deque(records)
        self.closed = False

    def has_next(self) -> bool:
        return bool(self._records)

    def next(self) -> _Record:
        return self._records.popleft()

    def close_operation_handle(self) -> None:
        self.closed = True


class _Session:
    def __init__(self, dataset: _Dataset) -> None:
        self.dataset = dataset

    def execute_query_statement(self, sql: str) -> _Dataset:
        del sql
        return self.dataset

    def close(self) -> None:
        pass


def test_query_page_preserves_null_tag_values(parsed_config: IoTDBConfig) -> None:
    schema = TableSchema.from_describe_rows(
        "sensor_data",
        [
            ("time", "TIMESTAMP", "TIME"),
            ("device_id", "STRING", "TAG"),
            ("region", "STRING", "TAG"),
            ("value", "DOUBLE", "FIELD"),
        ],
    )
    dataset = _Dataset(
        [
            _Record(
                [
                    _Field(1_000),
                    _Field(is_null=True),
                    _Field("east"),
                    _Field(1.5),
                ]
            )
        ]
    )
    session = _Session(dataset)
    connection = IoTDBConnection(parsed_config, session_factory=lambda _: cast(TableSession, session))

    rows = connection.query_page("SELECT 1", schema, TimestampCodec("ms"))

    assert [row.record for row in rows] == [
        {
            "time": "1970-01-01T00:00:01.000Z",
            "device_id": None,
            "region": "east",
            "value": 1.5,
        }
    ]
    assert [row.tag_values for row in rows] == [(None, "east")]
    assert [row.time_raw for row in rows] == [1_000]
    assert dataset.closed is True
