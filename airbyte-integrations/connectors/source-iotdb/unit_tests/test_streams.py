# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

from collections import deque
from dataclasses import replace
from typing import Any, Iterable, Mapping, cast

import pytest
from source_iotdb.config import IoTDBConfig
from source_iotdb.connection import IoTDBConnection
from source_iotdb.models import SourceRow, TableSchema
from source_iotdb.streams import TableStream

from airbyte_cdk.models import SyncMode


class FakeConnection:
    def __init__(self, pages: Iterable[list[SourceRow]]) -> None:
        self.pages = deque(pages)
        self.queries: list[str] = []
        self.closed = False

    def query_page(self, sql: str, schema: TableSchema, codec: Any) -> list[SourceRow]:
        self.queries.append(sql)
        return self.pages.popleft() if self.pages else []

    def close(self) -> None:
        self.closed = True


def _row(time_iso: str, time_raw: int, device_id: str | None, region: str | None) -> SourceRow:
    return SourceRow(
        record={"time": time_iso, "device_id": device_id, "region": region},
        time_raw=time_raw,
        tag_values=(device_id, region),
    )


def _stream(
    sensor_schema: TableSchema,
    parsed_config: IoTDBConfig,
    connection: FakeConnection,
    *,
    fetch_size: int = 2,
) -> TableStream:
    config = replace(parsed_config, fetch_size=fetch_size)
    return TableStream(sensor_schema, config, "ms", lambda: cast(IoTDBConnection, connection))


def _read(stream: TableStream, *, sync_mode: SyncMode, state: dict[str, Any] | None = None) -> list[Mapping[str, Any]]:
    return list(
        stream.read_records(
            sync_mode=sync_mode,
            stream_state=state,
        )
    )


def test_full_refresh_reads_all_pages(sensor_schema: TableSchema, parsed_config: IoTDBConfig) -> None:
    connection = FakeConnection(
        [
            [
                _row("1970-01-01T00:00:01.000Z", 1000, "d1", "east"),
                _row("1970-01-01T00:00:01.000Z", 1000, "d1", "west"),
            ],
            [_row("1970-01-01T00:00:02.000Z", 2000, "d1", "west")],
        ]
    )
    stream = _stream(sensor_schema, parsed_config, connection, fetch_size=2)
    rows = _read(stream, sync_mode=SyncMode.full_refresh)
    assert [row["device_id"] for row in rows] == ["d1", "d1", "d1"]
    assert len(connection.queries) == 2
    assert "WHERE" in connection.queries[1]
    assert stream.state == {}
    assert connection.closed is True


def test_full_refresh_ignores_state(sensor_schema: TableSchema, parsed_config: IoTDBConfig) -> None:
    connection = FakeConnection([[_row("1970-01-01T00:00:01.000Z", 1000, "d1", "east")]])
    stream = _stream(sensor_schema, parsed_config, connection, fetch_size=2)
    state = {
        "time": "2023-01-02T00:00:00.000Z",
        "_airbyte_iotdb_tags": {"device_id": "d1", "region": "east"},
    }
    _read(stream, sync_mode=SyncMode.full_refresh, state=state)
    assert "WHERE" not in connection.queries[0]
    assert stream.state == {}


def test_incremental_read_tracks_composite_state(sensor_schema: TableSchema, parsed_config: IoTDBConfig) -> None:
    connection = FakeConnection([[_row("1970-01-01T00:00:01.000Z", 1000, "d1", "east")]])
    stream = _stream(sensor_schema, parsed_config, connection, fetch_size=2)
    _read(stream, sync_mode=SyncMode.incremental)
    assert stream.state == {
        "time": "1970-01-01T00:00:01.000Z",
        "_airbyte_iotdb_tags": {"device_id": "d1", "region": "east"},
    }
    assert stream.state_checkpoint_interval == 2


def test_incremental_read_resumes_from_composite_state(sensor_schema: TableSchema, parsed_config: IoTDBConfig) -> None:
    connection = FakeConnection([[_row("1970-01-01T00:00:02.000Z", 2000, "d1", "west")]])
    stream = _stream(sensor_schema, parsed_config, connection, fetch_size=2)
    state = {
        "time": "1970-01-01T00:00:01.000Z",
        "_airbyte_iotdb_tags": {"device_id": "d1", "region": "east"},
    }
    _read(stream, sync_mode=SyncMode.incremental, state=state)
    assert 'WHERE ("time" > 1000' in connection.queries[0]
    assert "\"device_id\" > 'd1'" in connection.queries[0]
    assert "\"region\" > 'east'" in connection.queries[0]
    assert '("region" > \'east\' OR "region" IS NULL)' in connection.queries[0]
    assert stream.state["time"] == "1970-01-01T00:00:02.000Z"


def test_incremental_read_resumes_from_null_tag_state(sensor_schema: TableSchema, parsed_config: IoTDBConfig) -> None:
    connection = FakeConnection([[_row("1970-01-01T00:00:02.000Z", 2000, "d1", "west")]])
    stream = _stream(sensor_schema, parsed_config, connection, fetch_size=2)
    state = {
        "time": "1970-01-01T00:00:01.000Z",
        "_airbyte_iotdb_tags": {"device_id": None, "region": None},
    }
    _read(stream, sync_mode=SyncMode.incremental, state=state)
    assert 'WHERE ("time" > 1000)' in connection.queries[0]
    assert 'WHERE "time" >= 1000' not in connection.queries[0]


def test_incremental_read_resumes_from_mixed_null_tag_state(sensor_schema: TableSchema, parsed_config: IoTDBConfig) -> None:
    connection = FakeConnection([[_row("1970-01-01T00:00:02.000Z", 2000, "d1", "west")]])
    stream = _stream(sensor_schema, parsed_config, connection, fetch_size=2)
    state = {
        "time": "1970-01-01T00:00:01.000Z",
        "_airbyte_iotdb_tags": {"device_id": None, "region": "east"},
    }
    _read(stream, sync_mode=SyncMode.incremental, state=state)
    assert '"device_id" IS NULL' in connection.queries[0]
    assert '("region" > \'east\' OR "region" IS NULL)' in connection.queries[0]


def test_incremental_state_without_tag_values_replays_the_time_boundary(sensor_schema: TableSchema, parsed_config: IoTDBConfig) -> None:
    connection = FakeConnection([[_row("1970-01-01T00:00:02.000Z", 2000, "d1", "west")]])
    stream = _stream(sensor_schema, parsed_config, connection, fetch_size=2)
    _read(
        stream,
        sync_mode=SyncMode.incremental,
        state={"time": "1970-01-01T00:00:01.000Z"},
    )
    assert 'WHERE "time" >= 1000' in connection.queries[0]


def test_incremental_state_with_missing_tag_key_replays_the_time_boundary(sensor_schema: TableSchema, parsed_config: IoTDBConfig) -> None:
    connection = FakeConnection([[_row("1970-01-01T00:00:02.000Z", 2000, "d1", "west")]])
    stream = _stream(sensor_schema, parsed_config, connection, fetch_size=2)
    state = {
        "time": "1970-01-01T00:00:01.000Z",
        "_airbyte_iotdb_tags": {"device_id": "d1"},
    }
    _read(stream, sync_mode=SyncMode.incremental, state=state)
    assert 'WHERE "time" >= 1000' in connection.queries[0]


def test_incremental_read_tracks_null_composite_state(sensor_schema: TableSchema, parsed_config: IoTDBConfig) -> None:
    connection = FakeConnection([[_row("1970-01-01T00:00:01.000Z", 1000, None, None)]])
    stream = _stream(sensor_schema, parsed_config, connection, fetch_size=2)
    _read(stream, sync_mode=SyncMode.incremental)
    assert stream.state == {
        "time": "1970-01-01T00:00:01.000Z",
        "_airbyte_iotdb_tags": {"device_id": None, "region": None},
    }


def test_incremental_read_without_tags(parsed_config: IoTDBConfig) -> None:
    schema = TableSchema.from_describe_rows(
        "plain_table",
        [("time", "TIMESTAMP", "TIME"), ("value", "DOUBLE", "FIELD")],
    )
    connection = FakeConnection(
        [
            [SourceRow(record={"time": "1970-01-01T00:00:01.000Z", "value": 1.0}, time_raw=1000, tag_values=())],
        ]
    )
    stream = _stream(schema, parsed_config, connection, fetch_size=1)
    _read(stream, sync_mode=SyncMode.incremental)
    assert stream.state == {"time": "1970-01-01T00:00:01.000Z"}


def test_invalid_state_is_rejected(sensor_schema: TableSchema, parsed_config: IoTDBConfig) -> None:
    connection = FakeConnection([])
    stream = _stream(sensor_schema, parsed_config, connection)
    with pytest.raises(ValueError, match="must be a string"):
        _read(stream, sync_mode=SyncMode.incremental, state={"time": 1000})


def test_connection_is_closed_when_query_fails(sensor_schema: TableSchema, parsed_config: IoTDBConfig) -> None:
    class FailingConnection(FakeConnection):
        def query_page(self, sql: str, schema: TableSchema, codec: Any) -> list[SourceRow]:
            raise RuntimeError("query failed")

    connection = FailingConnection([])
    stream = _stream(sensor_schema, parsed_config, connection)
    with pytest.raises(RuntimeError, match="query failed"):
        _read(stream, sync_mode=SyncMode.full_refresh)
    assert connection.closed is True


def test_stream_metadata(sensor_schema: TableSchema, parsed_config: IoTDBConfig) -> None:
    connection = FakeConnection([])
    stream = _stream(sensor_schema, parsed_config, connection)
    assert stream.name == "sensor_data"
    assert stream.primary_key == ["time", "device_id", "region"]
    assert stream.cursor_field == "time"
    assert stream.get_json_schema()["required"] == ["time"]
