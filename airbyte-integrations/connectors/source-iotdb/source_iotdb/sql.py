# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

from typing import Sequence

from source_iotdb.models import TableSchema


def quote_identifier(identifier: str) -> str:
    return '"' + identifier.replace('"', '""') + '"'


def quote_string_literal(value: str) -> str:
    return "'" + value.replace("'", "''") + "'"


def build_select_query(schema: TableSchema, *, predicate: str | None, limit: int) -> str:
    if limit < 1:
        raise ValueError("Query limit must be positive.")
    columns = ", ".join(quote_identifier(column.name) for column in schema.columns)
    order_columns = [f"{quote_identifier(schema.time_column_name)} ASC"]
    order_columns.extend(f"{quote_identifier(name)} ASC NULLS LAST" for name in schema.tag_names)
    order_by = ", ".join(order_columns)
    where = f" WHERE {predicate}" if predicate else ""
    return f"SELECT {columns} FROM {quote_identifier(schema.table_name)}{where} ORDER BY {order_by} LIMIT {limit}"


def build_keyset_predicate(schema: TableSchema, time_raw: int, tag_values: Sequence[str | None]) -> str:
    if len(tag_values) != len(schema.tag_columns):
        raise ValueError("The number of tag values does not match the table schema.")
    for tag_value in tag_values:
        if tag_value is not None and not isinstance(tag_value, str):
            raise ValueError("IoTDB TAG values must be strings or null.")
    time_column = quote_identifier(schema.time_column_name)
    tag_columns = [quote_identifier(name) for name in schema.tag_names]
    clauses = [f"{time_column} > {time_raw}"]
    for tag_index, tag_column in enumerate(tag_columns):
        greater_than = _tag_greater_than(tag_column, tag_values[tag_index])
        if greater_than is None:
            continue
        conditions = [f"{time_column} = {time_raw}"]
        for previous_index in range(tag_index):
            conditions.append(_tag_equals(tag_columns[previous_index], tag_values[previous_index]))
        conditions.append(greater_than)
        clauses.append("(" + " AND ".join(conditions) + ")")
    return "(" + " OR ".join(clauses) + ")"


def build_time_floor_predicate(schema: TableSchema, time_raw: int) -> str:
    return f"{quote_identifier(schema.time_column_name)} >= {time_raw}"


def _tag_equals(tag_column: str, value: str | None) -> str:
    if value is None:
        return f"{tag_column} IS NULL"
    return f"{tag_column} = {quote_string_literal(value)}"


def _tag_greater_than(tag_column: str, value: str | None) -> str | None:
    if value is None:
        return None
    return f"({tag_column} > {quote_string_literal(value)} OR {tag_column} IS NULL)"
