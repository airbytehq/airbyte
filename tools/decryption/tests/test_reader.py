import base64
import copy
import json
import unittest
from dataclasses import replace
from decimal import Decimal
from pathlib import Path

from tink import aead

from airbyte_secure_codec import encode
from airbyte_secure_codec.compression import compress
from airbyte_secure_codec.envelope import EncryptionContext, EnvelopeCodec, EnvelopeHeader, JSON_PREFIX
from airbyte_secure_codec.reader import ReaderMappingError, RowDecryptionError, RowDecryptor, compile_mapping, strict_document
from fake_kms import FakeKek, new_session

CONNECTOR = Path(__file__).resolve().parents[3] / "airbyte-integrations/connectors/destination-secure-postgres"
RAW_ID = "00000000-0000-4000-8000-000000000001"
REGISTRY = {"version": 1, "profiles": {"gcp-v1": {
    "provider": "gcp-kms", "kms_key_uri": "gcp-kms://projects/test/locations/global/keyRings/test/cryptoKeys/pii",
    "dek_algorithm": "AES-256-GCM", "payload_version": 1,
}}}
MAPPING = {"version": 1, "dataset_id": "dataset-v1", "stream_id": "issues-v1", "raw_id_column": "_airbyte_raw_id", "fields": [
    {"field_id": "email-v1", "column": "email", "storage": "bytea", "encoding": "native", "type": "string", "nullable": True, "profile_ids": ["gcp-v1"]},
    {"field_id": "attachment-v1", "column": "fields", "storage": "jsonb_node", "path": "/attachment", "aad_path": "/fields/attachment", "type": "json", "nullable": True, "profile_ids": ["gcp-v1"]},
]}


_SESSIONS = {}
_KEYSETS = {}


def keyset_for(envelope):
    import hashlib
    return _KEYSETS[hashlib.sha256(envelope).digest()]


def encrypted(value, kind="string", field_id="email-v1", path=None, registry=REGISTRY, profile_id="gcp-v1", remote=None):
    import hashlib
    aead.register()
    context = EncryptionContext("dataset-v1", "issues-v1", field_id, RAW_ID, path)
    frames = EnvelopeCodec(registry)
    if remote is not None:
        primitive, encrypted_keyset, digest = new_session(remote, profile_id)
    else:
        if profile_id not in _SESSIONS:
            _SESSIONS[profile_id] = new_session(FakeKek(decrypt_allowed=False), profile_id)
        primitive, encrypted_keyset, digest = _SESSIONS[profile_id]
    header = EnvelopeHeader(profile_id, context.stream_id, field_id, keyset_sha256=digest)
    result = frames.encode(header, primitive.encrypt(compress(encode(value, kind)), frames.associated_data(header, context)), context)
    _KEYSETS[hashlib.sha256(result).digest()] = encrypted_keyset
    return result


def json_node(raw):
    return JSON_PREFIX + base64.b64encode(raw).decode("ascii")


class GenericReaderTest(unittest.TestCase):
    def setUp(self):
        self.kek = FakeKek(encrypt_allowed=False)
        self.reader = RowDecryptor(REGISTRY, MAPPING, lambda _: self.kek)
        self.attachment = [{"filename": "PRIVATE-CANARY.pdf", "size": 1024, "active": False,
                            "nil": None, "n": Decimal("12345678901234567890.1234567890")}]
        self.row = {"_airbyte_raw_id": RAW_ID, "email": encrypted("PRIVATE-CANARY"), "fields": {
            "attachment": json_node(encrypted(self.attachment, "json", "attachment-v1", "/fields/attachment")), "status": "open",
        }}

        self.row["_airbyte_encrypted_keyset"] = keyset_for(self.row["email"])

    def test_whole_attachment_and_bytea_are_restored_with_types_without_mutating_row(self):
        original = copy.deepcopy(self.row)
        result = self.reader.decrypt_row(self.row)
        self.assertEqual("PRIVATE-CANARY", result["email-v1"].value)
        self.assertEqual(self.attachment, result["attachment-v1"].value)
        self.assertIs(type(result["attachment-v1"].value[0]["n"]), Decimal)
        self.assertEqual("json", result["attachment-v1"].type)
        self.assertEqual(original, self.row)
        self.assertEqual(0, self.kek.encrypt_calls)

    def test_null_and_optional_missing_need_no_kms_but_missing_sql_column_is_an_error(self):
        result = self.reader.decrypt_row({"_airbyte_raw_id": RAW_ID, "email": None, "fields": {}})
        self.assertTrue(result["email-v1"].present)
        self.assertFalse(result["attachment-v1"].present)
        self.assertIsNone(result["email-v1"].value)
        self.assertEqual("string", result["email-v1"].type)
        self.assertEqual(0, self.kek.decrypt_calls)
        with self.assertRaises(RowDecryptionError):
            self.reader.decrypt_row({"_airbyte_raw_id": RAW_ID, "fields": {}})
        with self.assertRaises(RowDecryptionError):
            self.reader.decrypt_row({"email": None, "fields": {}})

    def test_validate_entire_row_before_provider_and_redact_errors(self):
        for wrong in ["PLAINTEXT-CANARY", {"attachment": "PLAINTEXT-CANARY"}, {"attachment": 42}]:
            row = dict(self.row, fields=wrong)
            with self.assertRaises(RowDecryptionError) as error:
                self.reader.decrypt_row(row)
            self.assertNotIn("CANARY", str(error.exception))
            self.assertIsNone(error.exception.__cause__)
        self.assertEqual(0, self.kek.decrypt_calls)
        for changed in [dict(self.row, _airbyte_raw_id="00000000-0000-4000-8000-000000000099"),
                        dict(self.row, email=self.row["email"][:-1] + bytes([self.row["email"][-1] ^ 1]))]:
            with self.assertRaises(RowDecryptionError):
                self.reader.decrypt_row(changed)

    def test_mapping_snapshot_and_profile_allowlist_cannot_be_selected_from_cell(self):
        registry, mapping = copy.deepcopy(REGISTRY), copy.deepcopy(MAPPING)
        registry["profiles"]["gcp-v2"] = copy.deepcopy(registry["profiles"]["gcp-v1"])
        reader = RowDecryptor(registry, mapping, lambda _: self.kek)
        registry["profiles"].clear()
        mapping["dataset_id"] = "changed"
        self.assertEqual("PRIVATE-CANARY", reader.decrypt_row(self.row)["email-v1"].value)
        registry = copy.deepcopy(REGISTRY)
        registry["profiles"]["gcp-v2"] = copy.deepcopy(registry["profiles"]["gcp-v1"])
        row = dict(self.row, email=encrypted("value", registry=registry, profile_id="gcp-v2"))
        before = self.kek.decrypt_calls
        reader = RowDecryptor(registry, MAPPING, lambda _: self.kek)
        with self.assertRaises(RowDecryptionError):
            reader.decrypt_row(row)
        self.assertEqual(before, self.kek.decrypt_calls)

    def test_encodings_and_json_text_array_root_and_escaped_keys(self):
        for encoding in ["base64", "postgres_hex", "native"]:
            mapping = copy.deepcopy(MAPPING)
            mapping["fields"][0]["encoding"] = encoding
            value = self.row["email"]
            source = base64.b64encode(value).decode() if encoding == "base64" else "\\x" + value.hex() if encoding == "postgres_hex" else memoryview(value)
            row = dict(self.row, email=source, fields=json.dumps(self.row["fields"]))
            self.assertEqual("PRIVATE-CANARY", RowDecryptor(REGISTRY, mapping, lambda _: self.kek).decrypt_row(row)["email-v1"].value)
        mapping = copy.deepcopy(MAPPING)
        mapping["fields"] = [dict(mapping["fields"][1], path="/0/a~1b/~0url", aad_path="/attachments/0/a~1b/~0url")]
        value = json_node(encrypted(self.attachment, "json", "attachment-v1", "/attachments/0/a~1b/~0url"))
        row = {"_airbyte_raw_id": RAW_ID, "_airbyte_encrypted_keyset": _SESSIONS["gcp-v1"][1], "fields": json.dumps([{"a/b": {"~url": value}}])}
        self.assertEqual(self.attachment, RowDecryptor(REGISTRY, mapping, lambda _: self.kek).decrypt_row(row)["attachment-v1"].value)
        mapping["fields"][0]["path"] = "/01/a~1b/~0url"
        with self.assertRaises(RowDecryptionError):
            RowDecryptor(REGISTRY, mapping, lambda _: self.kek).decrypt_row(row)

    def test_mapping_rejects_unknown_duplicate_overlap_wildcard_and_type_errors(self):
        invalid = []
        for change in [{"version": True}, {"dataset_id": "bad ID"}, {"extra": "CANARY"}]:
            invalid.append(dict(MAPPING, **change))
        for change in [{"nullable": "true"}, {"type": "unknown"}, {"profile_ids": ["missing"]}, {"path": "/attachment/*"}, {"aad_path": "/bad~2"}]:
            mapping = copy.deepcopy(MAPPING)
            mapping["fields"][1].update(change)
            invalid.append(mapping)
        mapping = copy.deepcopy(MAPPING)
        mapping["fields"].append(dict(mapping["fields"][1], field_id="other-v1", path="/attachment/0"))
        invalid.append(mapping)
        mapping = copy.deepcopy(MAPPING)
        mapping["fields"].append(copy.deepcopy(mapping["fields"][0]))
        invalid.append(mapping)
        for value in invalid:
            with self.assertRaises(ReaderMappingError):
                compile_mapping(value, REGISTRY)
        for raw in [b'{"version":1,"version":1}', b'{"x":NaN}', b'[]']:
            with self.assertRaises(ReaderMappingError):
                strict_document(raw)

    def test_wrong_logical_type_and_null_contract_are_rejected(self):
        mapping = copy.deepcopy(MAPPING)
        mapping["fields"][0]["type"] = "integer"
        with self.assertRaises(RowDecryptionError):
            RowDecryptor(REGISTRY, mapping, lambda _: self.kek).decrypt_row(self.row)
        mapping = copy.deepcopy(MAPPING)
        mapping["fields"][0]["nullable"] = False
        for value in [None, encrypted(None)]:
            with self.assertRaises(RowDecryptionError):
                RowDecryptor(REGISTRY, mapping, lambda _: self.kek).decrypt_row(dict(self.row, email=value))

    def test_reviewed_reader_examples_compile_against_shared_registry(self):
        examples = Path(__file__).resolve().parents[1] / "examples"
        registry = json.loads((CONNECTOR / "examples/profiles-v1.json").read_text())
        for path in examples.glob("*-reader.json"):
            mapping = json.loads(path.read_text())
            compiled = compile_mapping(mapping, registry)
            self.assertTrue(compiled.fields)
        typed = json.loads((examples / "users-bytea-reader.json").read_text())
        raw = json.loads((examples / "users-raw-reader.json").read_text())
        self.assertEqual(json.loads((CONNECTOR / "examples/encryption-config.json").read_text())["dataset_id"], typed["dataset_id"])
        self.assertEqual(json.loads((CONNECTOR / "examples/raw-destination-config.json").read_text())["encryption"]["dataset_id"], raw["dataset_id"])

    def test_all_30_kotlin_typed_vectors_through_generic_reader(self):
        registry = json.loads((CONNECTOR / "src/test/resources/encryption/tink-local-v1.json").read_text())["registry"]
        sources = {v["name"]: v for v in json.loads((CONNECTOR / "src/test/resources/encryption/golden-v1.json").read_text())}
        path = CONNECTOR / "build/codec/kotlin-tink-vectors.json"
        self.assertTrue(path.exists(), "Run Kotlin TinkFieldEncryptorTest first")
        vectors = json.loads(path.read_text())
        self.assertEqual(30, len(vectors))
        for vector in vectors:
            context = vector["context"]
            mapping = {"version": 1, "dataset_id": context["dataset_id"], "stream_id": context["stream_id"], "raw_id_column": "row_alias", "fields": [
                {"field_id": context["field_id"], "column": "arbitrary_sql_alias", "storage": "bytea", "encoding": "base64",
                 "type": vector["type"], "nullable": True, "profile_ids": list(registry["profiles"])},
            ]}
            result = RowDecryptor(registry, mapping, lambda _: self.kek).decrypt_row({"row_alias": context["raw_id"], "arbitrary_sql_alias": vector["envelope_base64"], "_airbyte_encrypted_keyset": "\\x" + base64.b64decode(vector["encrypted_keyset_base64"]).hex()})
            self.assertEqual(base64.b64decode(sources[vector["name"]]["protobuf_base64"]), encode(result[context["field_id"]].value, vector["type"]))
