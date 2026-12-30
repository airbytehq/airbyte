# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

from typing import Any, Callable, Mapping, Sequence

from iotdb.table_session import TableSession, TableSessionConfig
from iotdb.utils.exception import StatementExecutionException

from source_iotdb.config import IoTDBConfig
from source_iotdb.models import SourceRow, TableSchema
from source_iotdb.sql import quote_identifier
from source_iotdb.timestamps import TimestampCodec, detect_timestamp_precision
from source_iotdb.types import field_to_airbyte_value


SessionFactory = Callable[[IoTDBConfig], TableSession]


class IoTDBConnection:
    def __init__(self, config: IoTDBConfig, *, session_factory: SessionFactory | None = None) -> None:
        self._config = config
        self._session = (session_factory or _create_session)(config)

    def close(self) -> None:
        self._session.close()

    def timestamp_precision(self) -> str:
        if self._config.timestamp_precision != "auto":
            return self._config.timestamp_precision
        try:
            precision = self._read_precision_from_variables()
        except (StatementExecutionException, ValueError):
            precision = None
        if precision is not None:
            return precision
        try:
            return self._read_precision_from_current_timestamp()
        except (StatementExecutionException, ValueError) as exc:
            raise ValueError(
                "Unable to determine the IoTDB server timestamp precision. "
                "Set timestamp_precision to 'ms', 'us', or 'ns' in the connector configuration."
            ) from exc

    def list_tables(self) -> list[str]:
        column_names, rows = self._query_rows("SHOW TABLES")
        table_index = _find_column(column_names, "TableName")
        return [str(row[table_index]) for row in rows if row[table_index] is not None]

    def describe_table(self, table_name: str) -> TableSchema:
        column_names, rows = self._query_rows(f"DESC {quote_identifier(table_name)}")
        name_index = _find_column(column_names, "ColumnName")
        type_index = _find_column(column_names, "DataType")
        category_index = _find_column(column_names, "Category")
        describe_rows = [
            (str(row[name_index]), str(row[type_index]), str(row[category_index]))
            for row in rows
            if row[name_index] is not None and row[type_index] is not None and row[category_index] is not None
        ]
        return TableSchema.from_describe_rows(table_name, describe_rows)

    def query_page(self, sql: str, schema: TableSchema, codec: TimestampCodec) -> list[SourceRow]:
        dataset = self._session.execute_query_statement(sql)
        if dataset is None:
            raise ValueError("IoTDB returned no result set.")
        try:
            result: list[SourceRow] = []
            while dataset.has_next():
                record = dataset.next()
                fields = record.get_fields() or []
                if len(fields) != len(schema.columns):
                    raise ValueError(f"IoTDB returned {len(fields)} values for {schema.table_name!r}; expected {len(schema.columns)}.")
                time_field = fields[schema.time_index]
                if time_field is None or time_field.is_null():
                    raise ValueError(f"IoTDB returned a row without a TIME value from {schema.table_name!r}.")
                record_data = {
                    column.name: field_to_airbyte_value(field, column.data_type, codec) for column, field in zip(schema.columns, fields)
                }
                tag_values = _tag_values(record_data, schema.tag_names)
                result.append(
                    SourceRow(
                        record=record_data,
                        time_raw=int(time_field.get_long_value()),
                        tag_values=tag_values,
                    )
                )
            return result
        finally:
            dataset.close_operation_handle()

    def _query_rows(self, sql: str) -> tuple[list[str], list[list[Any]]]:
        dataset = self._session.execute_query_statement(sql)
        if dataset is None:
            raise ValueError("IoTDB returned no result set.")
        try:
            column_names = [str(name) for name in dataset.get_column_names()]
            rows: list[list[Any]] = []
            while dataset.has_next():
                record = dataset.next()
                rows.append(
                    [None if field is None or field.is_null() else field.get_string_value() for field in (record.get_fields() or [])]
                )
            return column_names, rows
        finally:
            dataset.close_operation_handle()

    def _read_precision_from_variables(self) -> str | None:
        column_names, rows = self._query_rows("SHOW VARIABLES")
        variable_index = _find_column(column_names, "Variable")
        value_index = _find_column(column_names, "Value")
        for row in rows:
            if str(row[variable_index]).casefold() == "timestampprecision":
                precision = str(row[value_index]).casefold()
                if precision not in ("ms", "us", "ns"):
                    raise ValueError(f"Unsupported IoTDB timestamp precision: {precision!r}.")
                return precision
        return None

    def _read_precision_from_current_timestamp(self) -> str:
        column_names, rows = self._query_rows("SHOW CURRENT_TIMESTAMP")
        current_index = _find_column(column_names, "CurrentTimestamp")
        if not rows or rows[0][current_index] is None:
            raise ValueError("IoTDB returned no current timestamp.")
        return detect_timestamp_precision(str(rows[0][current_index]))


def _find_column(column_names: Sequence[str], expected: str) -> int:
    for index, name in enumerate(column_names):
        if name.casefold() == expected.casefold():
            return index
    raise ValueError(f"IoTDB response does not contain a {expected!r} column; got {list(column_names)!r}.")


def _tag_values(record_data: Mapping[str, Any], tag_names: Sequence[str]) -> tuple[str | None, ...]:
    values: list[str | None] = []
    for name in tag_names:
        value = record_data[name]
        if value is not None and not isinstance(value, str):
            raise ValueError(f"IoTDB TAG column {name!r} returned {type(value).__name__}; expected a string or null.")
        values.append(value)
    return tuple(values)


def _create_session(config: IoTDBConfig) -> TableSession:
    session_config = TableSessionConfig(
        node_urls=list(config.node_urls),
        username=config.username,
        password=config.password,
        database=config.database,
        fetch_size=config.fetch_size,
        time_zone="UTC",
        use_ssl=config.use_ssl,
        ca_certs=config.ca_certificate_path,
        connection_timeout_in_ms=config.connection_timeout_ms,
        client_cert=config.client_certificate_path,
        client_key=config.client_key_path,
    )
    return TableSession(session_config)
