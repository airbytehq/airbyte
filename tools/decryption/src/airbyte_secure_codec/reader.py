"""Configured row reader. SQL access, trusted mappings and IAM belong to the caller."""
from __future__ import annotations

import base64
import binascii
import copy
import hashlib
import hmac
import json
import re
from collections.abc import Mapping
from dataclasses import dataclass
from decimal import Decimal
from typing import Any

from .codec import CodecError
from .compression import CompressionError
from .crypto import FieldDecryptionError, FieldOperationError, KeyAccessError, TinkFieldReader
from .envelope import JSON_PREFIX, MAX_ENVELOPE_BYTES, EncryptionContext, EnvelopeCodec, EnvelopeError

MAX_ROW_BYTES = 64 * 1024 * 1024
_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,127}\Z", re.ASCII)
_RAW_ID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\Z", re.ASCII)
_TYPES = frozenset(("string", "integer", "decimal", "boolean", "json", "binary", "date",
                    "time_local", "time_tz", "timestamp_local", "timestamp_tz"))
_MISSING = object()


class ReaderMappingError(ValueError):
    def __init__(self):
        super().__init__("Invalid or unsupported reader mapping")


class RowDecryptionError(ValueError):
    def __init__(self):
        super().__init__("Row decryption failed; verify mapping, context, ciphertext and key access")


class RowKeyAccessError(RowDecryptionError):
    def __init__(self, code):
        self.code = code
        super().__init__()


class RowOperationError(RowDecryptionError):
    """The failure cannot safely be classified as invalid data in this row."""


def _require(condition):
    if not condition:
        raise ReaderMappingError()


def _identifier(value):
    return isinstance(value, str) and _ID.fullmatch(value) is not None


def _column(value):
    return isinstance(value, str) and 0 < len(value) <= 1024 and "\x00" not in value


def pointer(value, *, wildcard=False):
    _require(isinstance(value, str) and value.startswith("/") and len(value.encode("utf-8")) <= 2048)
    tokens = value[1:].split("/")
    _require(len(tokens) <= 32)
    decoded = []
    for token in tokens:
        _require(re.search(r"~(?![01])", token) is None)
        token = token.replace("~1", "/").replace("~0", "~")
        _require((wildcard or token != "*") and "\x00" not in token)
        decoded.append(token)
    return tuple(decoded)


def strict_document(raw: bytes, limit=MAX_ROW_BYTES, *, allow_array=False):
    """Bounded JSON with exact numbers, no duplicate keys or non-finite literals."""
    def pairs(items):
        result = {}
        for key, value in items:
            if key in result:
                raise ReaderMappingError()
            result[key] = value
        return result

    def invalid_constant(_):
        raise ReaderMappingError()

    try:
        _require(type(raw) is bytes and len(raw) <= limit)
        value = json.loads(raw.decode("utf-8"), object_pairs_hook=pairs, parse_float=Decimal,
                           parse_constant=invalid_constant)
        _require(isinstance(value, dict) or allow_array and isinstance(value, list))
        return value
    except Exception:
        raise ReaderMappingError() from None


@dataclass(frozen=True)
class FieldMapping:
    field_id: str
    column: str
    storage: str
    type: str
    nullable: bool
    profile_ids: tuple[str, ...]
    encoding: str | None = None
    path: tuple[str, ...] = ()
    aad_path: str | None = None
    aad_segments: tuple[str, ...] = ()


@dataclass(frozen=True)
class ReaderMapping:
    dataset_id: str
    stream_id: str
    raw_id_column: str
    fields: tuple[FieldMapping, ...]


@dataclass(frozen=True)
class DecodedCell:
    type: str
    present: bool
    value: Any


def compile_mapping(value, registry):
    try:
        EnvelopeCodec(registry)
        _require(isinstance(value, dict) and set(value) == {"version", "dataset_id", "stream_id", "raw_id_column", "fields"})
        _require(type(value["version"]) is int and value["version"] in (1, 2))
        _require(_identifier(value["dataset_id"]) and _identifier(value["stream_id"]) and _column(value["raw_id_column"]))
        _require(isinstance(value["fields"], list) and 0 < len(value["fields"]) <= 1024)
        fields = []
        for item in value["fields"]:
            common = {"field_id", "column", "storage", "type", "nullable", "profile_ids"}
            _require(isinstance(item, dict))
            storage = item.get("storage")
            _require(storage in ("bytea", "jsonb_node"))
            _require(set(item) == common | ({"encoding"} if storage == "bytea" else {"path", "aad_path"}))
            _require(_identifier(item["field_id"]) and _column(item["column"]) and item["column"] != value["raw_id_column"])
            _require((item["type"] in _TYPES or value["version"] == 2 and item["type"] == "auto") and type(item["nullable"]) is bool)
            profiles = item["profile_ids"]
            _require(isinstance(profiles, list) and bool(profiles) and all(_identifier(p) and p in registry["profiles"] for p in profiles))
            _require(len(set(profiles)) == len(profiles))
            if storage == "bytea":
                _require(item["encoding"] in ("native", "base64", "postgres_hex"))
                path, aad_path, aad_tokens = (), None, ()
            else:
                path, aad_path = pointer(item["path"], wildcard=value["version"] == 2), item["aad_path"]
                aad_tokens = pointer(aad_path, wildcard=value["version"] == 2)
                _require(path.count("*") == aad_tokens.count("*"))
            spec = FieldMapping(item["field_id"], item["column"], storage, item["type"], item["nullable"],
                                tuple(profiles), item.get("encoding"), path, aad_path, aad_tokens)
            for other in fields:
                _require(other.field_id != spec.field_id)
                if other.column == spec.column:
                    length = min(len(other.path), len(spec.path))
                    _require(not all(a == b or a == "*" or b == "*" for a, b in zip(other.path[:length], spec.path[:length])))
            fields.append(spec)
        return ReaderMapping(value["dataset_id"], value["stream_id"], value["raw_id_column"], tuple(fields))
    except Exception:
        raise ReaderMappingError() from None


def _select(value, path):
    for segment in path:
        if value is None:
            return _MISSING
        if isinstance(value, dict):
            if segment not in value:
                return _MISSING
            value = value[segment]
        elif isinstance(value, list):
            if re.fullmatch(r"0|[1-9][0-9]*", segment) is None or len(segment) > 10:
                raise RowDecryptionError()
            index = int(segment)
            if index >= len(value):
                return _MISSING
            value = value[index]
        else:
            raise RowDecryptionError()
    return value


def _binary(value, encoding):
    if encoding == "native":
        if not isinstance(value, (bytes, bytearray, memoryview)) or len(value) > MAX_ENVELOPE_BYTES:
            raise RowDecryptionError()
        return bytes(value)
    if not isinstance(value, str) or len(value) > 2 * MAX_ENVELOPE_BYTES + 2:
        raise RowDecryptionError()
    try:
        if encoding == "base64":
            raw = base64.b64decode(value, validate=True)
            if base64.b64encode(raw).decode("ascii") != value:
                raise RowDecryptionError()
        else:
            if not value.startswith("\\x"):
                raise RowDecryptionError()
            raw = bytes.fromhex(value[2:])
            if "\\x" + raw.hex() != value:
                raise RowDecryptionError()
    except ValueError:
        raise RowDecryptionError() from None
    if len(raw) > MAX_ENVELOPE_BYTES:
        raise RowDecryptionError()
    return raw


class RowDecryptor:
    def close(self):
        self._reader.close()

    def __init__(self, registry, mapping, remote_factory):
        # Snapshot both artifacts. Neither cell headers nor caller mutations can rebind keys.
        registry, mapping = copy.deepcopy(registry), copy.deepcopy(mapping)
        self.mapping = compile_mapping(mapping, registry)
        self._frames = EnvelopeCodec(registry)
        self._reader = TinkFieldReader(registry, remote_factory)

    def _decrypt_matches(self, row):
        try:
            if not isinstance(row, Mapping):
                raise RowDecryptionError()
            raw_id = row.get(self.mapping.raw_id_column)
            if not isinstance(raw_id, str) or _RAW_ID.fullmatch(raw_id) is None:
                raise RowDecryptionError()
            cells, pending, total = {}, [], 0
            encrypted_keyset = None
            documents, budget = {}, [0, 0]
            for spec in self.mapping.fields:
                if spec.column not in row:
                    raise RowDecryptionError()
                value = row[spec.column]
                if spec.storage == "jsonb_node":
                    if spec.column not in documents:
                        documents[spec.column] = strict_document(value.encode("utf-8"), allow_array=True) if isinstance(value, str) else value
                    candidates = _matches(documents[spec.column], spec.path, budget)
                else:
                    candidates = [((), value)]
                cells[spec.field_id] = []
                for concrete, value in candidates:
                    if value is _MISSING or value is None:
                        if not spec.nullable:
                            raise RowDecryptionError()
                        cells[spec.field_id].append((concrete, DecodedCell(spec.type, value is not _MISSING, None)))
                        continue
                    if spec.storage == "jsonb_node":
                        if not isinstance(value, str) or not value.startswith(JSON_PREFIX):
                            raise RowDecryptionError()
                        envelope = _binary(value[len(JSON_PREFIX):], "base64")
                        indices = iter(c for token, c in zip(spec.path, concrete) if token == "*")
                        aad_path = "/" + "/".join(_escape(next(indices) if token == "*" else token) for token in spec.aad_segments)
                    else:
                        envelope, aad_path = _binary(value, spec.encoding), None
                    total += len(envelope)
                    if total > MAX_ROW_BYTES:
                        raise RowDecryptionError()
                    context = EncryptionContext(self.mapping.dataset_id, self.mapping.stream_id, spec.field_id, raw_id, aad_path)
                    parsed = self._frames.decode(envelope, context)
                    if encrypted_keyset is None:
                        from .crypto import KEYSET_COLUMN, MAX_KEYSET_BYTES
                        source_keyset = row.get(KEYSET_COLUMN)
                        encoding = "native" if isinstance(source_keyset, (bytes, bytearray, memoryview)) else "postgres_hex"
                        encrypted_keyset = _binary(source_keyset, encoding)
                        if len(encrypted_keyset) > MAX_KEYSET_BYTES:
                            raise RowDecryptionError()
                        total += len(encrypted_keyset)
                        if total > MAX_ROW_BYTES:
                            raise RowDecryptionError()
                    if not hmac.compare_digest(hashlib.sha256(encrypted_keyset).digest(), parsed.header.keyset_sha256):
                        raise RowDecryptionError()
                    if parsed.header.profile_id not in spec.profile_ids:
                        raise RowDecryptionError()
                    # Placeholder preserves array order, including nulls and missing fields.
                    position = len(cells[spec.field_id])
                    cells[spec.field_id].append((concrete, None))
                    pending.append((spec, concrete, position, envelope, context))
            for spec, concrete, position, envelope, context in pending:
                decoded = self._reader.decrypt(envelope, context, None if spec.type == "auto" else spec.type, encrypted_keyset)
                if decoded.value is None and not spec.nullable:
                    raise RowDecryptionError()
                cells[spec.field_id][position] = (concrete, DecodedCell(decoded.type, True, decoded.value))
            return cells, documents
        except KeyAccessError as error:
            raise RowKeyAccessError(error.code) from None
        except FieldOperationError:
            raise RowOperationError() from None
        except RowDecryptionError:
            raise
        except (EnvelopeError, FieldDecryptionError, CodecError, CompressionError, ReaderMappingError,
                binascii.Error, UnicodeError):
            raise RowDecryptionError() from None
        except Exception:
            raise RowOperationError() from None

    def decrypt_row(self, row) -> dict[str, DecodedCell]:
        """Exact paths retain the original API. Wildcards return JSON lists with path/type/value."""
        matches, _ = self._decrypt_matches(row)
        result = {}
        for spec in self.mapping.fields:
            items = matches[spec.field_id]
            if "*" in spec.path:
                result[spec.field_id] = DecodedCell("json", True, [
                    {"path": "/" + "/".join(_escape(p) for p in path), "type": cell.type,
                     "present": cell.present, "value": cell.value} for path, cell in items])
            else:
                result[spec.field_id] = items[0][1]
        return result

    def decrypt_document(self, row):
        """Return a copy of the selected SQL row, rebuilding configured JSON nodes in place."""
        matches, documents = self._decrypt_matches(row)
        result = copy.deepcopy(dict(row))
        for column, value in documents.items():
            result[column] = copy.deepcopy(value)
        for spec in self.mapping.fields:
            for path, cell in matches[spec.field_id]:
                if not cell.present:
                    continue
                if spec.storage == "bytea" or not path:
                    result[spec.column] = cell.value
                    continue
                parent = result[spec.column]
                for token in path[:-1]:
                    parent = parent[int(token)] if isinstance(parent, list) else parent[token]
                if isinstance(parent, list):
                    parent[int(path[-1])] = cell.value
                else:
                    parent[path[-1]] = cell.value
        return result


def _escape(token):
    return token.replace("~", "~0").replace("/", "~1")


def _matches(value, path, budget):
    """Bounded path-directed expansion, matching the writer's array-only wildcard rules."""
    def visit(node, offset, concrete):
        budget[0] += 1
        if budget[0] > 1_000_000:
            raise RowDecryptionError()
        if offset == len(path):
            budget[1] += 1
            if budget[1] > 100_000:
                raise RowDecryptionError()
            yield concrete, node
            return
        if node is _MISSING or node is None:
            if "*" not in path[offset:]:
                yield concrete + path[offset:], _MISSING
            return
        token = path[offset]
        if token == "*":
            if not isinstance(node, list):
                raise RowDecryptionError()
            for i, item in enumerate(node):
                yield from visit(item, offset + 1, concrete + (str(i),))
        elif isinstance(node, dict):
            yield from visit(node.get(token, _MISSING), offset + 1, concrete + (token,))
        elif isinstance(node, list):
            if re.fullmatch(r"0|[1-9][0-9]*", token) is None or len(token) > 10:
                raise RowDecryptionError()
            index = int(token)
            yield from visit(node[index] if index < len(node) else _MISSING, offset + 1, concrete + (token,))
        else:
            raise RowDecryptionError()
    return visit(value, 0, ())
