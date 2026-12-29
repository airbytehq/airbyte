# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

import base64
import math
from typing import Any, Mapping

from source_iotdb.models import (
    ATTRIBUTE_CATEGORY,
    FIELD_CATEGORY,
    TAG_CATEGORY,
    TIME_CATEGORY,
    Column,
    TableSchema,
)
from source_iotdb.timestamps import TimestampCodec


def build_json_schema(schema: TableSchema) -> Mapping[str, Any]:
    properties: dict[str, Mapping[str, Any]] = {}
    required: list[str] = []
    for column in schema.columns:
        properties[column.name] = _json_schema_for_column(column, required=column.name in schema.primary_key)
        if column.name in schema.primary_key:
            required.append(column.name)
    return {
        "$schema": "http://json-schema.org/draft-07/schema#",
        "type": "object",
        "properties": properties,
        "required": required,
    }


def _json_schema_for_column(column: Column, *, required: bool) -> Mapping[str, Any]:
    def airbyte_type(type_name: str) -> Any:
        return type_name if required else ["null", type_name]

    if column.category == TIME_CATEGORY or column.data_type == "TIMESTAMP":
        return {
            "type": airbyte_type("string"),
            "format": "date-time",
            "airbyte_type": "timestamp_with_timezone",
        }
    if column.data_type == "DATE":
        return {"type": airbyte_type("string"), "format": "date"}
    if column.category in (TAG_CATEGORY, ATTRIBUTE_CATEGORY):
        return {"type": airbyte_type("string")}
    if column.data_type in ("TEXT", "STRING"):
        return {"type": airbyte_type("string")}
    if column.data_type == "BOOLEAN":
        return {"type": airbyte_type("boolean")}
    if column.data_type in ("INT32", "INT64"):
        return {"type": airbyte_type("integer")}
    if column.data_type in ("FLOAT", "DOUBLE"):
        return {"type": airbyte_type("number")}
    if column.data_type == "BLOB":
        return {
            "type": airbyte_type("string"),
            "description": "Base64-encoded binary value.",
        }
    raise ValueError(f"Unsupported IoTDB type {column.data_type!r} for column {column.name!r}.")


def field_to_airbyte_value(field: Any, data_type: str, codec: TimestampCodec) -> Any:
    if field is None or field.is_null():
        return None
    data_type = data_type.upper()
    if data_type in ("TIMESTAMP", "TIME"):
        return codec.format(int(field.get_long_value()))
    if data_type == "DATE":
        return str(field.get_string_value())
    if data_type == "BOOLEAN":
        return bool(field.get_bool_value())
    if data_type == "INT32":
        return int(field.get_int_value())
    if data_type == "INT64":
        return int(field.get_long_value())
    if data_type == "FLOAT":
        value = float(field.get_float_value())
        return _finite(value, data_type)
    if data_type == "DOUBLE":
        value = float(field.get_double_value())
        return _finite(value, data_type)
    if data_type in ("TEXT", "STRING"):
        return str(field.get_string_value())
    if data_type == "BLOB":
        binary_value = field.get_binary_value()
        return base64.b64encode(bytes(binary_value)).decode("ascii")
    raise ValueError(f"Unsupported IoTDB data type {data_type!r}.")


def _finite(value: float, data_type: str) -> float:
    if not math.isfinite(value):
        raise ValueError(f"IoTDB {data_type} value is not finite; Airbyte cannot represent NaN or infinity.")
    return value
