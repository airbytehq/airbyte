"""Typed payload v1: explicit types, exact numbers, safe fixed diagnostics.

The generated encrypted_field_pb2 module comes from the connector's .proto;
regenerate with :destination-secure-postgres:syncPythonProto, never edit it.
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from datetime import date, datetime, time
from decimal import Decimal
from typing import Any

from .encrypted_field_pb2 import EncryptedFieldValue

MAX_PAYLOAD_BYTES = 16 * 1024 * 1024
_INTEGER = re.compile(r"-?(?:0|[1-9][0-9]*)\Z")
_DECIMAL = re.compile(r"[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?\Z")
_KINDS = {
    "string_value": "string", "int_value": "integer", "long_value": "integer",
    "big_integer_value": "integer", "boolean_value": "boolean", "decimal_value": "decimal",
    "date_value": "date", "timestamp_value": "timestamp_tz",
    "local_timestamp_value": "timestamp_local", "time_value": "time_local",
    "offset_time_value": "time_tz", "json_value": "json", "binary_value": "binary",
}


class CodecError(ValueError):
    """Unsupported input; deliberately contains neither plaintext nor parser diagnostics."""


@dataclass(frozen=True)
class DecodedField:
    type: str | None
    value: Any


def _invalid() -> None:
    raise CodecError("Invalid or unsupported typed payload")


def _pairs(values):
    result = {}
    for key, value in values:
        if key in result:
            _invalid()
        result[key] = value
    return result


def parse_json(value: bytes | str) -> dict | list:
    try:
        raw = value.encode("utf-8") if isinstance(value, str) else value
        if len(raw) > MAX_PAYLOAD_BYTES:
            _invalid()
        result = json.loads(raw.decode("utf-8", errors="strict"), parse_float=Decimal,
                            parse_int=int, parse_constant=lambda _: _invalid(), object_pairs_hook=_pairs)
        if not isinstance(result, (dict, list)):
            _invalid()
        return result
    except Exception:
        raise CodecError("Invalid or unsupported typed payload") from None


def _json_text(value) -> str:
    if value is None:
        return "null"
    if type(value) is bool:
        return "true" if value else "false"
    if isinstance(value, str):
        return json.dumps(value, ensure_ascii=False)
    if type(value) is int:
        return str(value)
    if isinstance(value, Decimal) and value.is_finite():
        return str(value)
    if isinstance(value, list):
        return "[" + ",".join(_json_text(item) for item in value) + "]"
    if isinstance(value, dict) and all(isinstance(key, str) for key in value):
        return "{" + ",".join(json.dumps(key, ensure_ascii=False) + ":" + _json_text(item)
                              for key, item in value.items()) + "}"
    _invalid()  # No float (including NaN/Infinity), implicit stringification, or lossy coercion.


def _temporal(value: str, logical_type: str):
    if not isinstance(value, str) or re.search(r"\.\d{7,}", value):
        _invalid()  # Python would silently truncate nanoseconds.
    if logical_type == "date":
        if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", value):
            _invalid()
        return date.fromisoformat(value)
    is_timestamp = logical_type in ("timestamp_local", "timestamp_tz")
    if is_timestamp and not re.match(r"\d{4}-\d{2}-\d{2}T", value):
        _invalid()
    parsed = datetime.fromisoformat(value) if is_timestamp else time.fromisoformat(value)
    offset = parsed.utcoffset()
    wants_offset = logical_type in ("timestamp_tz", "time_tz")
    if wants_offset != (offset is not None):
        _invalid()
    if offset is not None and (abs(offset.total_seconds()) > 18 * 3600 or offset.total_seconds() % 60):
        _invalid()
    return parsed


def encode(value: Any, logical_type: str) -> bytes:
    try:
        if logical_type not in set(_KINDS.values()):
            _invalid()
        message = EncryptedFieldValue(format_version=1)
        if value is None:
            message.null_value = 0
        elif logical_type == "string" and isinstance(value, str):
            message.string_value = value
        elif logical_type == "boolean" and type(value) is bool:
            message.boolean_value = value
        elif logical_type == "integer" and type(value) is int:
            if len(str(abs(value))) > 4096:
                _invalid()
            if -(2**31) <= value < 2**31:
                message.int_value = value
            elif -(2**63) <= value < 2**63:
                message.long_value = value
            else:
                message.big_integer_value = str(value)
        elif logical_type == "decimal" and isinstance(value, Decimal) and value.is_finite():
            # Java BigDecimal has no signed zero; canonicalize without changing its scale.
            message.decimal_value = str(value.copy_abs() if value.is_zero() else value)
        elif logical_type == "binary" and isinstance(value, bytes):
            message.binary_value = value
        elif logical_type == "json":
            if isinstance(value, (str, bytes)):
                value = parse_json(value)
            if not isinstance(value, (dict, list)):
                _invalid()
            message.json_value = _json_text(value).encode("utf-8", errors="strict")
        elif logical_type in ("date", "timestamp_tz", "timestamp_local", "time_local", "time_tz"):
            if isinstance(value, (date, datetime, time)):
                value = value.isoformat()
            parsed = _temporal(value, logical_type)
            canonical = parsed.isoformat() if logical_type == "date" else parsed.isoformat(timespec="microseconds")
            attribute = {"date": "date_value", "timestamp_tz": "timestamp_value",
                         "timestamp_local": "local_timestamp_value", "time_local": "time_value",
                         "time_tz": "offset_time_value"}[logical_type]
            setattr(message, attribute, canonical)
        else:
            _invalid()
        raw = message.SerializeToString()
        if len(raw) > MAX_PAYLOAD_BYTES:
            _invalid()
        return raw
    except Exception:
        raise CodecError("Invalid or unsupported typed payload") from None


def decode(raw: bytes, expected_type: str | None = None) -> DecodedField:
    try:
        if expected_type is not None and expected_type not in set(_KINDS.values()):
            _invalid()
        if not raw or len(raw) > MAX_PAYLOAD_BYTES:
            _invalid()
        message = EncryptedFieldValue()
        message.ParseFromString(raw)
        clean = EncryptedFieldValue()
        clean.CopyFrom(message)
        clean.DiscardUnknownFields()
        if clean.SerializeToString() != message.SerializeToString() or message.format_version != 1:
            _invalid()
        kind = message.WhichOneof("data")
        if kind == "null_value":
            if message.null_value != 0:
                _invalid()
            return DecodedField(None, None)
        logical_type = _KINDS.get(kind)
        if logical_type is None or expected_type is not None and expected_type != logical_type:
            _invalid()
        value = getattr(message, kind)
        if kind == "big_integer_value":
            if not _INTEGER.fullmatch(value) or len(value.removeprefix("-")) > 4096:
                _invalid()
            value = int(value)
        elif kind == "decimal_value":
            if not _DECIMAL.fullmatch(value):
                _invalid()
            value = Decimal(value)
        elif kind == "json_value":
            value = parse_json(value)
        elif kind in ("date_value", "timestamp_value", "local_timestamp_value", "time_value", "offset_time_value"):
            value = _temporal(value, logical_type)
        return DecodedField(logical_type, value)
    except Exception:
        raise CodecError("Invalid or unsupported typed payload") from None
