"""Resolve pinned metadata with typed file-local and dependency failures."""

import copy
import os
import uuid
from contextlib import ExitStack

from psycopg import sql

from .config import canonical_uuid, document, identifier, require
from .errors import AttachmentMetadataError
from .metadata_errors import classify_metadata_error


def validate_attachment_path(path):
    require(isinstance(path, str), "INVALID_MAPPING")
    require(len(path) <= 2048, "INVALID_MAPPING")
    require(path == "" or path.startswith("/"), "INVALID_MAPPING")
    for token in path.split("/")[1:]:
        require("~" not in token.replace("~0", "").replace("~1", ""), "INVALID_MAPPING")


def validate_array_index(value, index):
    require(isinstance(value, list), "ATTACHMENT_NOT_FOUND")
    require(type(index) is int, "ATTACHMENT_NOT_FOUND")
    require(index >= 0, "ATTACHMENT_NOT_FOUND")
    require(index < len(value), "ATTACHMENT_NOT_FOUND")


def parse_array_index(value, token):
    require(token.isascii(), "ATTACHMENT_NOT_FOUND")
    require(token.isdigit(), "ATTACHMENT_NOT_FOUND")
    require(len(token) < 9, "ATTACHMENT_NOT_FOUND")
    index = int(token)
    validate_array_index(value, index)
    return index


def pointer(value, path):
    validate_attachment_path(path)
    for token in path.split("/")[1:] if path else []:
        token = token.replace("~1", "/").replace("~0", "~")
        if isinstance(value, dict):
            require(token in value, "ATTACHMENT_NOT_FOUND")
            value = value[token]
        elif isinstance(value, list):
            value = value[parse_array_index(value, token)]
        else:
            require(False, "ATTACHMENT_NOT_FOUND")
    return value


def validate_registry(data):
    require(isinstance(data, dict), "INVALID_MAPPING")
    require(set(data) == {"version", "mappings"}, "INVALID_MAPPING")
    require(type(data["version"]) is int, "INVALID_MAPPING")
    require(data["version"] == 1, "INVALID_MAPPING")
    require(isinstance(data["mappings"], dict), "INVALID_MAPPING")
    require(0 < len(data["mappings"]) <= 256, "INVALID_MAPPING")


def validate_columns(columns):
    require(isinstance(columns, list), "INVALID_MAPPING")
    require(0 < len(columns) <= 64, "INVALID_MAPPING")
    for column in columns:
        identifier(column)
    require(len(set(columns)) == len(columns), "INVALID_MAPPING")


def validate_reader_mapping(mapping):
    reader = mapping["reader_mapping"]
    if reader is None:
        return
    require(isinstance(reader, dict), "INVALID_MAPPING")
    require(reader.get("version") == 2, "INVALID_MAPPING")
    require(reader.get("raw_id_column") == mapping["raw_id_column"], "INVALID_MAPPING")
    fields = reader.get("fields", [])
    require(isinstance(fields, list), "INVALID_MAPPING")
    for field in fields:
        require(isinstance(field, dict), "INVALID_MAPPING")
        require(field.get("column") in mapping["columns"], "INVALID_MAPPING")


def validate_mapping(key, mapping, provider):
    require(isinstance(key, str), "INVALID_MAPPING")
    require(isinstance(mapping, dict), "INVALID_MAPPING")
    expected = {"source_type", "schema", "table", "raw_id_column", "columns", "attachment_path", "reader_mapping"}
    require(set(mapping) == expected, "INVALID_MAPPING")
    require(mapping["source_type"] == provider, "INVALID_MAPPING")
    for field in ("schema", "table", "raw_id_column"):
        identifier(mapping[field])
    validate_columns(mapping["columns"])
    validate_attachment_path(mapping["attachment_path"])
    validate_reader_mapping(mapping)


def validate_reference(ref, mappings):
    require(isinstance(ref, dict), "INVALID_REFERENCE")
    require(set(ref) <= {"mapping_id", "raw_id", "item_index"}, "INVALID_REFERENCE")
    require({"mapping_id", "raw_id"} <= set(ref), "INVALID_REFERENCE")
    require(isinstance(ref["mapping_id"], str), "INVALID_REFERENCE")
    require(ref["mapping_id"] in mappings, "INVALID_REFERENCE")


class RecordResolver:
    def __init__(self, config, connection, mappings=None, *, decryptor_factory=None):
        self.config, self.conn = config, connection
        self.mappings, self.readers = {}, {}
        self.rows, self.uses, self.documents = {}, {}, {}
        self.remote = None
        try:
            if mappings is None:
                mappings = config.mappings
            data = (
                mappings if mappings is not None else document(os.environ.get("AIRBYTE_ATTACHMENT_MAPPINGS_PATH", ""))
            )
            validate_registry(data)
            self.mappings = data["mappings"]
            for key, mapping in self.mappings.items():
                validate_mapping(key, mapping, config.provider)
                self.configure_reader(key, mapping, decryptor_factory)
        except Exception as error:
            try:
                self.close()
            finally:
                raise classify_metadata_error(error) from None

    def configure_reader(self, key, mapping, decryptor_factory):
        reader_mapping = mapping["reader_mapping"]
        if reader_mapping is None:
            return
        if decryptor_factory is not None:
            self.readers[key] = decryptor_factory(reader_mapping)
            return
        from airbyte_secure_codec.kms import RemoteKek
        from airbyte_secure_codec.reader import RowDecryptor

        if self.remote is None:
            self.remote = RemoteKek()
        profiles = document(os.environ.get("AIRBYTE_ATTACHMENT_PROFILES_PATH", ""))
        self.readers[key] = RowDecryptor(profiles, reader_mapping, self.remote)

    def check(self):
        try:
            for mapping in self.mappings.values():
                self.conn.execute(
                    sql.SQL("SELECT {} FROM {} LIMIT 0").format(
                        sql.SQL(",").join(sql.Identifier(column) for column in self.columns(mapping)),
                        sql.Identifier(mapping["schema"], mapping["table"]),
                    )
                )
        except Exception as error:
            raise classify_metadata_error(error) from None

    @staticmethod
    def columns(mapping):
        return list(
            dict.fromkeys(
                [
                    mapping["raw_id_column"],
                    *mapping["columns"],
                    *(["_airbyte_encrypted_keyset"] if mapping["reader_mapping"] is not None else []),
                ]
            )
        )

    def reference(self, ref):
        """Validate a file's pinned reference without turning it into a source configuration error."""
        try:
            validate_reference(ref, self.mappings)
            return ref["mapping_id"], canonical_uuid(ref["raw_id"])
        except Exception as error:
            raise classify_metadata_error(error) from None

    def select(self, mapping, raw_ids):
        try:
            return self.conn.execute(
                sql.SQL("SELECT {} FROM {} WHERE {}::uuid = ANY(%s::uuid[])").format(
                    sql.SQL(",").join(sql.Identifier(column) for column in self.columns(mapping)),
                    sql.Identifier(mapping["schema"], mapping["table"]),
                    sql.Identifier(mapping["raw_id_column"]),
                ),
                (list(raw_ids),),
            ).fetchall()
        except Exception as error:
            raise classify_metadata_error(error) from None

    def prefetch(self, refs):
        """Read bounded metadata groups without claiming or decrypting files."""
        self.rows.clear(), self.uses.clear(), self.documents.clear()
        wanted = {}
        for ref in refs:
            try:
                mapping_id, raw = self.reference(ref)
            except AttachmentMetadataError:
                continue
            counts = wanted.setdefault(mapping_id, {})
            counts[raw] = counts.get(raw, 0) + 1
        try:
            for mapping_id, counts in wanted.items():
                mapping = self.mappings[mapping_id]
                found = {}
                for row in self.select(mapping, counts):
                    raw = str(uuid.UUID(str(row[mapping["raw_id_column"]])))
                    found.setdefault(raw, []).append(dict(row))
                for raw, count in counts.items():
                    self.rows[mapping_id, raw] = found.get(raw, [])
                    self.uses[mapping_id, raw] = count
        except Exception as error:
            raise classify_metadata_error(error) from None

    def read(self, mapping_id, raw):
        if (mapping_id, raw) in self.rows:
            return self.rows[mapping_id, raw]
        return [dict(row) for row in self.select(self.mappings[mapping_id], [raw])]

    def decode(self, mapping_id, raw, rows):
        key = (mapping_id, raw)
        if key not in self.rows:
            return self.decrypt(mapping_id, rows[0])
        if key not in self.documents:
            self.documents[key] = self.decrypt(mapping_id, rows[0])
        return self.documents[key]

    def release_record(self, mapping_id, raw):
        key = (mapping_id, raw)
        if key not in self.uses:
            return
        self.uses[key] -= 1
        if self.uses[key] <= 0:
            self.rows.pop(key, None)
            self.uses.pop(key, None)
            self.documents.pop(key, None)

    def decrypt(self, mapping_id, row):
        try:
            mapping = self.mappings[mapping_id]
            row = dict(row)
            row[mapping["raw_id_column"]] = str(row[mapping["raw_id_column"]])
            if mapping_id in self.readers:
                row = self.readers[mapping_id].decrypt_document(row)
            return row
        except Exception as error:
            raise classify_metadata_error(error) from None

    def resolve(self, work):
        try:
            mapping_id, raw = self.reference(work.source_ref)
            try:
                return self.resolve_reference(work.source_ref, mapping_id, raw)
            finally:
                self.release_record(mapping_id, raw)
        except Exception as error:
            raise classify_metadata_error(error) from None

    def resolve_reference(self, reference, mapping_id, raw):
        rows = self.read(mapping_id, raw)
        require(len(rows) == 1, "SOURCE_RECORD_MISSING")
        value = pointer(self.decode(mapping_id, raw, rows), self.mappings[mapping_id]["attachment_path"])
        if "item_index" in reference:
            index = reference["item_index"]
            validate_array_index(value, index)
            value = value[index]
        require(isinstance(value, dict), "ATTACHMENT_NOT_FOUND")
        return copy.deepcopy(value)

    def close(self):
        try:
            with ExitStack() as resources:
                if self.remote is not None:
                    resources.callback(self.remote.close)
                for reader in self.readers.values():
                    resources.callback(reader.close)
        finally:
            self.rows.clear(), self.uses.clear(), self.documents.clear()
