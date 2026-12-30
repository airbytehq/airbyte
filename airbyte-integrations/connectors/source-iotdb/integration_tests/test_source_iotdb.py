# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

import base64
import logging
import uuid
from datetime import date
from typing import Any, Iterator, Mapping

import pytest
from iotdb.table_session import TableSession
from iotdb.utils.IoTDBConstants import TSDataType
from iotdb.utils.Tablet import ColumnType, Tablet
from source_iotdb import SourceIotdb
from source_iotdb.config import IoTDBConfig
from source_iotdb.connection import IoTDBConnection
from source_iotdb.sql import quote_identifier
from source_iotdb.timestamps import TimestampCodec

from airbyte_cdk.models import (
    AirbyteMessage,
    AirbyteMessageSerializer,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    SyncMode,
    Type,
)


LOGGER = logging.getLogger("airbyte")
BASE_MS = 1_700_000_000_000
TABLE_COLUMNS = [
    ("device_id", "STRING TAG", TSDataType.STRING, ColumnType.TAG),
    ("region", "STRING TAG", TSDataType.STRING, ColumnType.TAG),
    ("model", "STRING ATTRIBUTE", TSDataType.STRING, ColumnType.ATTRIBUTE),
    ("temperature", "FLOAT FIELD", TSDataType.FLOAT, ColumnType.FIELD),
    ("humidity", "DOUBLE FIELD", TSDataType.DOUBLE, ColumnType.FIELD),
    ("active", "BOOLEAN FIELD", TSDataType.BOOLEAN, ColumnType.FIELD),
    ("count", "INT32 FIELD", TSDataType.INT32, ColumnType.FIELD),
    ("total", "INT64 FIELD", TSDataType.INT64, ColumnType.FIELD),
    ("note", "TEXT FIELD", TSDataType.TEXT, ColumnType.FIELD),
    ("received_at", "TIMESTAMP FIELD", TSDataType.TIMESTAMP, ColumnType.FIELD),
    ("reading_date", "DATE FIELD", TSDataType.DATE, ColumnType.FIELD),
    ("payload", "BLOB FIELD", TSDataType.BLOB, ColumnType.FIELD),
]


@pytest.fixture
def iotdb_test_table(
    base_config: Mapping[str, Any], table_session: TableSession
) -> Iterator[tuple[str, dict[str, Any], TimestampCodec, int, int]]:
    config = IoTDBConfig.from_mapping(base_config)
    connection = IoTDBConnection(config)
    try:
        precision = connection.timestamp_precision()
    finally:
        connection.close()
    factor = {"ms": 1, "us": 1_000, "ns": 1_000_000}[precision]
    base_raw = BASE_MS * factor
    codec = TimestampCodec(precision)
    table_name = f"airbyte_it_{uuid.uuid4().hex[:12]}"

    definitions = [
        "event_time TIMESTAMP TIME",
        *(f"{name} {definition}" for name, definition, _, _ in TABLE_COLUMNS),
    ]
    table_session.execute_non_query_statement(f"CREATE TABLE {quote_identifier(table_name)} ({', '.join(definitions)})")
    try:
        _insert_rows(table_session, table_name, base_raw, factor)
        source_config = dict(base_config)
        source_config["tables"] = [table_name]
        source_config["fetch_size"] = 1
        yield table_name, source_config, codec, base_raw, factor
    finally:
        table_session.execute_non_query_statement(f"DROP TABLE IF EXISTS {quote_identifier(table_name)}")


def _insert_rows(table_session: TableSession, table_name: str, base_raw: int, factor: int) -> None:
    column_names = [name for name, _, _, _ in TABLE_COLUMNS]
    data_types = [data_type for _, _, data_type, _ in TABLE_COLUMNS]
    column_types = [column_type for _, _, _, column_type in TABLE_COLUMNS]
    values = [
        [
            "d1",
            "east",
            "m1",
            21.5,
            40.25,
            True,
            3,
            1_234_567_890_123,
            "alpha",
            base_raw + 500 * factor,
            date(2024, 1, 2),
            b"\x00\x01abc",
        ],
        [
            "d1",
            "west",
            "m1",
            -1.5,
            None,
            False,
            -3,
            -1_234_567_890_123,
            None,
            None,
            None,
            None,
        ],
        [
            "d2",
            "east",
            None,
            0.0,
            0.0,
            True,
            0,
            0,
            "",
            0,
            date(2024, 1, 3),
            b"",
        ],
        ["d2", None, None, 1.0, None, None, 10, None, None, None, None, None],
        [None, "west", None, 2.0, None, None, 20, None, None, None, None, None],
        [None, None, None, 3.0, None, None, 30, None, None, None, None, None],
    ]
    table_session.insert(
        Tablet(
            table_name,
            column_names,
            data_types,
            values,
            [
                base_raw,
                base_raw,
                base_raw + 1_000 * factor,
                base_raw + 1_000 * factor,
                base_raw + 1_000 * factor,
                base_raw + 1_000 * factor,
            ],
            column_types,
        )
    )


def _configured_catalog(streams: list[Any], table_name: str, sync_mode: SyncMode) -> ConfiguredAirbyteCatalog:
    return ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=stream,
                sync_mode=sync_mode,
                destination_sync_mode=DestinationSyncMode.append,
            )
            for stream in streams
            if stream.name == table_name
        ]
    )


def _record_messages(messages: list[AirbyteMessage]) -> list[dict[str, Any]]:
    return [message.record.data for message in messages if message.type == Type.RECORD and message.record]


def _state_messages(messages: list[AirbyteMessage]) -> list[AirbyteMessage]:
    return [message for message in messages if message.type == Type.STATE and message.state]


def _state_value(message: AirbyteMessage) -> dict[str, Any]:
    dumped = AirbyteMessageSerializer.dump(message)
    return dumped["state"]["stream"]["stream_state"]


def test_full_refresh_and_incremental_sync(
    base_config: Mapping[str, Any],
    table_session: TableSession,
    iotdb_test_table: tuple[str, dict[str, Any], TimestampCodec, int, int],
) -> None:
    table_name, source_config, codec, base_raw, factor = iotdb_test_table
    source = SourceIotdb()
    assert source.check_connection(LOGGER, source_config) == (True, None)

    catalog = source.discover(LOGGER, source_config)
    streams = catalog.streams
    assert [stream.name for stream in streams] == [table_name]
    stream = streams[0]
    assert stream.source_defined_primary_key == [
        ["event_time"],
        ["device_id"],
        ["region"],
    ]
    assert stream.default_cursor_field == ["event_time"]
    assert stream.json_schema["properties"]["event_time"]["airbyte_type"] == "timestamp_with_timezone"
    assert stream.json_schema["properties"]["payload"]["description"] == "Base64-encoded binary value."
    assert stream.json_schema["required"] == ["event_time"]
    assert stream.json_schema["properties"]["device_id"] == {"type": ["null", "string"]}
    assert stream.json_schema["properties"]["region"] == {"type": ["null", "string"]}

    base_iso = codec.format(base_raw)
    next_iso = codec.format(base_raw + 1_000 * factor)
    expected_records = [
        {
            "event_time": base_iso,
            "device_id": "d1",
            "region": "east",
            "model": "m1",
            "temperature": 21.5,
            "humidity": 40.25,
            "active": True,
            "count": 3,
            "total": 1_234_567_890_123,
            "note": "alpha",
            "received_at": codec.format(base_raw + 500 * factor),
            "reading_date": "2024-01-02",
            "payload": base64.b64encode(b"\x00\x01abc").decode("ascii"),
        },
        {
            "event_time": base_iso,
            "device_id": "d1",
            "region": "west",
            "model": "m1",
            "temperature": -1.5,
            "humidity": None,
            "active": False,
            "count": -3,
            "total": -1_234_567_890_123,
            "note": None,
            "received_at": None,
            "reading_date": None,
            "payload": None,
        },
        {
            "event_time": next_iso,
            "device_id": "d2",
            "region": "east",
            "model": None,
            "temperature": 0.0,
            "humidity": 0.0,
            "active": True,
            "count": 0,
            "total": 0,
            "note": "",
            "received_at": codec.format(0),
            "reading_date": "2024-01-03",
            "payload": "",
        },
        {
            "event_time": next_iso,
            "device_id": "d2",
            "region": None,
            "model": None,
            "temperature": 1.0,
            "humidity": None,
            "active": None,
            "count": 10,
            "total": None,
            "note": None,
            "received_at": None,
            "reading_date": None,
            "payload": None,
        },
        {
            "event_time": next_iso,
            "device_id": None,
            "region": "west",
            "model": None,
            "temperature": 2.0,
            "humidity": None,
            "active": None,
            "count": 20,
            "total": None,
            "note": None,
            "received_at": None,
            "reading_date": None,
            "payload": None,
        },
        {
            "event_time": next_iso,
            "device_id": None,
            "region": None,
            "model": None,
            "temperature": 3.0,
            "humidity": None,
            "active": None,
            "count": 30,
            "total": None,
            "note": None,
            "received_at": None,
            "reading_date": None,
            "payload": None,
        },
    ]

    full_messages = list(
        source.read(
            LOGGER,
            source_config,
            _configured_catalog(streams, table_name, SyncMode.full_refresh),
            state=None,
        )
    )
    assert _record_messages(full_messages) == expected_records

    incremental_catalog = _configured_catalog(streams, table_name, SyncMode.incremental)
    first_messages = list(source.read(LOGGER, source_config, incremental_catalog, state=None))
    assert _record_messages(first_messages) == expected_records
    first_states = _state_messages(first_messages)
    assert first_states
    last_state = first_states[-1].state
    assert last_state is not None
    assert _state_value(first_states[-1]) == {
        "event_time": next_iso,
        "_airbyte_iotdb_tags": {"device_id": None, "region": None},
    }

    repeated_messages = list(source.read(LOGGER, source_config, incremental_catalog, state=[last_state]))
    assert _record_messages(repeated_messages) == []

    _insert_new_row(table_session, table_name, base_raw + 2_000 * factor, factor)
    next_messages = list(source.read(LOGGER, source_config, incremental_catalog, state=[last_state]))
    assert _record_messages(next_messages) == [
        {
            "event_time": codec.format(base_raw + 2_000 * factor),
            "device_id": "d3",
            "region": "north",
            "model": "m2",
            "temperature": 5.5,
            "humidity": 60.5,
            "active": False,
            "count": 1,
            "total": 1,
            "note": "new",
            "received_at": codec.format(base_raw + 2_500 * factor),
            "reading_date": "2024-01-04",
            "payload": "eg==",
        }
    ]
    next_states = _state_messages(next_messages)
    assert next_states
    assert _state_value(next_states[-1]) == {
        "event_time": codec.format(base_raw + 2_000 * factor),
        "_airbyte_iotdb_tags": {"device_id": "d3", "region": "north"},
    }


def _insert_new_row(table_session: TableSession, table_name: str, time_raw: int, factor: int) -> None:
    column_names = [name for name, _, _, _ in TABLE_COLUMNS]
    data_types = [data_type for _, _, data_type, _ in TABLE_COLUMNS]
    column_types = [column_type for _, _, _, column_type in TABLE_COLUMNS]
    values = [
        [
            "d3",
            "north",
            "m2",
            5.5,
            60.5,
            False,
            1,
            1,
            "new",
            time_raw + 500 * factor,
            date(2024, 1, 4),
            b"z",
        ]
    ]
    table_session.insert(
        Tablet(
            table_name,
            column_names,
            data_types,
            values,
            [time_raw],
            column_types,
        )
    )
