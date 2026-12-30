# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

from typing import Any, Callable, Iterable, Mapping, MutableMapping

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.streams import Stream
from airbyte_cdk.sources.streams.core import CheckpointMixin
from source_iotdb.config import IoTDBConfig
from source_iotdb.connection import IoTDBConnection
from source_iotdb.models import SourceRow, TableSchema
from source_iotdb.sql import build_keyset_predicate, build_select_query, build_time_floor_predicate
from source_iotdb.timestamps import TimestampCodec
from source_iotdb.types import build_json_schema


_TAG_STATE_KEY = "_airbyte_iotdb_tags"


class TableStream(Stream, CheckpointMixin):
    def __init__(
        self,
        schema: TableSchema,
        config: IoTDBConfig,
        timestamp_precision: str,
        connection_factory: Callable[[], IoTDBConnection],
    ) -> None:
        self._schema = schema
        self._config = config
        self._codec = TimestampCodec(timestamp_precision)
        self._connection_factory = connection_factory
        self._state: MutableMapping[str, Any] = {}
        self._fetch_size = config.fetch_size

    @property
    def name(self) -> str:
        return self._schema.table_name

    @property
    def primary_key(self) -> list[str]:
        return self._schema.primary_key

    @property
    def cursor_field(self) -> str:
        return self._schema.time_column_name

    @property
    def state_checkpoint_interval(self) -> int:
        return self._fetch_size

    @property
    def state(self) -> MutableMapping[str, Any]:
        return self._state

    @state.setter
    def state(self, value: MutableMapping[str, Any] | None) -> None:
        if value is None:
            self._state = {}
            return
        if not isinstance(value, Mapping):
            raise TypeError("IoTDB stream state must be a mapping.")
        self._state = dict(value)

    def get_json_schema(self) -> Mapping[str, Any]:  # type: ignore[override]
        return build_json_schema(self._schema)

    def read_records(
        self,
        sync_mode: SyncMode,
        cursor_field: list[str] | None = None,
        stream_slice: Mapping[str, Any] | None = None,
        stream_state: Mapping[str, Any] | None = None,
    ) -> Iterable[Mapping[str, Any]]:
        del cursor_field, stream_slice
        incremental = sync_mode == SyncMode.incremental
        if stream_state is not None:
            self.state = dict(stream_state)
        if not incremental:
            self._state = {}

        predicate = self._initial_predicate() if incremental else None
        connection = self._connection_factory()
        try:
            while True:
                sql = build_select_query(self._schema, predicate=predicate, limit=self._fetch_size)
                rows = connection.query_page(sql, self._schema, self._codec)
                if not rows:
                    break
                for row in rows:
                    if incremental:
                        self._state = self._state_for_row(row)
                    yield row.record
                if len(rows) < self._fetch_size:
                    break
                last_row = rows[-1]
                predicate = build_keyset_predicate(self._schema, last_row.time_raw, last_row.tag_values)
        finally:
            connection.close()

    def _initial_predicate(self) -> str | None:
        if not self._state:
            return None
        time_value = self._state.get(self.cursor_field)
        if time_value is None:
            return None
        if not isinstance(time_value, str):
            raise ValueError(f"Invalid IoTDB stream state for {self.name!r}: {self.cursor_field!r} must be a string.")
        time_raw = self._codec.parse(time_value)
        if not self._schema.tag_names:
            return build_keyset_predicate(self._schema, time_raw, ())

        tag_state = self._state.get(_TAG_STATE_KEY)
        if not isinstance(tag_state, Mapping):
            return build_time_floor_predicate(self._schema, time_raw)
        tag_values: list[str | None] = []
        for tag_name in self._schema.tag_names:
            if tag_name not in tag_state:
                return build_time_floor_predicate(self._schema, time_raw)
            tag_value = tag_state[tag_name]
            if tag_value is not None and not isinstance(tag_value, str):
                return build_time_floor_predicate(self._schema, time_raw)
            tag_values.append(tag_value)
        return build_keyset_predicate(self._schema, time_raw, tuple(tag_values))

    def _state_for_row(self, row: SourceRow) -> MutableMapping[str, Any]:
        state: MutableMapping[str, Any] = {self.cursor_field: row.record[self.cursor_field]}
        if self._schema.tag_names:
            state[_TAG_STATE_KEY] = {name: row.record[name] for name in self._schema.tag_names}
        return state
