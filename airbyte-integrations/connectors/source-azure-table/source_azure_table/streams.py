#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import copy
from datetime import datetime
from typing import Any, Iterable, List, Mapping, MutableMapping, Optional
from uuid import UUID

from azure.data.tables import EntityProperty

from airbyte_cdk.models import AirbyteMessage, AirbyteRecordMessage, SyncMode, Type
from airbyte_cdk.sources.streams import Stream

from . import constants


def _to_json_value(value: Any) -> Any:
    """
    The Azure SDK returns `TablesEntityDatetime` for `Edm.DateTime`, `bytes` for `Edm.Binary`, `UUID` for `Edm.Guid`
    and the `EntityProperty` tuple for `Edm.Int64`. The CDK cannot serialize every combination of these types,
    so emit the JSON values that the connector emitted before CDK 7: an ISO 8601 string, the UTF-8 text,
    the GUID string and a `[value, type]` list. Binary data that is not UTF-8 raises `UnicodeDecodeError`, as before.
    """
    if isinstance(value, datetime):
        return value.isoformat()
    if isinstance(value, bytes):
        return value.decode()
    if isinstance(value, UUID):
        return str(value)
    if isinstance(value, EntityProperty):
        return list(value)
    return value


def _to_record_data(row: Mapping[str, Any]) -> Mapping[str, Any]:
    return {key: _to_json_value(value) for key, value in row.items()}


class AzureTableStream(Stream):
    primary_key = None
    cursor_field = None

    def __init__(self, stream_name: str, reader: object, **kwargs):
        super(Stream, self).__init__(**kwargs)
        self.stream_name = stream_name
        self.azure_table_reader = reader
        self._state: Optional[Mapping[str, Any]] = None

    @property
    def name(self):
        return self.stream_name

    def get_json_schema(self) -> Mapping[str, Any]:
        return copy.deepcopy(constants.table_json_schema)

    @property
    def is_resumable(self) -> bool:
        return bool(self.cursor_field)

    def get_updated_state(self, current_stream_state: MutableMapping[str, Any], latest_record: Mapping[str, Any]):
        return {self.cursor_field[0]: latest_record.data.get(self.cursor_field[0])}

    def _update_state(self, latest_cursor):
        self._state = latest_cursor

    def read_records(
        self,
        sync_mode: SyncMode,
        cursor_field: List[str] = None,
        stream_slice: Mapping[str, Any] = None,
        stream_state: Mapping[str, Any] = None,
    ) -> Iterable[Mapping[str, Any]]:
        """
        Create and retrieve the report.
        Decrypt and parse the report is its fully proceed, then yield the report document records.
        """
        table_client = self.azure_table_reader.get_table_client(self.stream_name)
        if sync_mode == SyncMode.full_refresh:
            for row in self.azure_table_reader.read_table(table_client, filter_query=None):
                yield AirbyteMessage(
                    type=Type.RECORD,
                    record=AirbyteRecordMessage(
                        stream=self.stream_name, data=_to_record_data(row), emitted_at=int(datetime.now().timestamp()) * 1000
                    ),
                )
        if sync_mode == SyncMode.incremental:
            cursor_field = cursor_field[0]
            cursor_value = 0 if stream_state.get(cursor_field) is None else stream_state.get(cursor_field)
            rows = self.azure_table_reader.read_table(table_client, filter_query=f"{cursor_field} gt '{cursor_value}'")
            for row in rows:
                yield AirbyteMessage(
                    type=Type.RECORD,
                    record=AirbyteRecordMessage(
                        stream=self.stream_name, data=_to_record_data(row), emitted_at=int(datetime.now().timestamp()) * 1000
                    ),
                )

            if len(list(rows)) > 0:
                self._update_state(latest_cursor=row[cursor_field])
