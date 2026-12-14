"""Requires the Kotlin PostgreSQL integration test; no GCP credentials needed."""
import base64
import json
import sys
import unittest
from dataclasses import replace
from pathlib import Path

from airbyte_secure_codec import encode
from airbyte_secure_codec.crypto import FieldDecryptionError, TinkFieldReader
from airbyte_secure_codec.envelope import EncryptionContext, JSON_PREFIX
from airbyte_secure_codec.reader import RowDecryptor

ROOT = Path(__file__).resolve().parents[3]
CONNECTOR = ROOT / "airbyte-integrations/connectors/destination-secure-postgres"
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tests"))
from fake_kms import FakeKek


class PostgresRoundTripTest(unittest.TestCase):
    def test_json_and_protobuf_secure_parse_outputs_from_postgres(self):
        path = CONNECTOR / "build/codec/secure-parse-postgres-vectors.json"
        self.assertTrue(path.exists(), "Run Gradle SecureParseWriteTest first")
        registry = {"version": 1, "profiles": {"gcp-v1": {
            "provider": "gcp-kms", "kms_key_uri": "gcp-kms://projects/test/locations/global/keyRings/test/cryptoKeys/pii",
            "dek_algorithm": "AES-256-GCM", "payload_version": 1,
        }}}
        reader = TinkFieldReader(registry, lambda _: FakeKek(encrypt_allowed=False))
        rows = json.loads(path.read_text())
        self.assertEqual(10, len(rows))
        for row in rows:
            with self.subTest(name=row["name"]):
                result = reader.decrypt(base64.b64decode(row["envelope_base64"]), EncryptionContext(**row["context"]), row["type"], encrypted_keyset=base64.b64decode(row["encrypted_keyset_base64"]))
                self.assertEqual(base64.b64decode(row["payload_base64"]), encode(result.value, row["type"]))

    def test_nested_json_nodes_from_json_and_protobuf_input_in_postgres(self):
        path = CONNECTOR / "build/codec/nested-postgres-vectors.json"
        self.assertTrue(path.exists(), "Run Gradle SecureParseWriteTest first")
        registry = {"version": 1, "profiles": {"gcp-v1": {
            "provider": "gcp-kms", "kms_key_uri": "gcp-kms://projects/test/locations/global/keyRings/test/cryptoKeys/pii",
            "dek_algorithm": "AES-256-GCM", "payload_version": 1,
        }}}
        reader = TinkFieldReader(registry, lambda _: FakeKek(encrypt_allowed=False))
        rows = json.loads(path.read_text())
        self.assertEqual(4, len(rows))
        for row in rows:
            result = reader.decrypt_json_node(row["node"], EncryptionContext(**row["context"]), row["type"], encrypted_keyset=base64.b64decode(row["encrypted_keyset_base64"]))
            self.assertEqual(base64.b64decode(row["payload_base64"]), encode(result.value, row["type"]))

    def test_raw_json_whole_and_nested_values_from_postgres(self):
        registry = {"version": 1, "profiles": {"gcp-v1": {
            "provider": "gcp-kms", "kms_key_uri": "gcp-kms://projects/test/locations/global/keyRings/test/cryptoKeys/pii",
            "dek_algorithm": "AES-256-GCM", "payload_version": 1,
        }}}
        kek = FakeKek(encrypt_allowed=False)
        reader = TinkFieldReader(registry, lambda _: kek)
        for name, expected_count in [("raw-whole-postgres-vectors.json", 10), ("raw-nested-postgres-vectors.json", 4)]:
            path = CONNECTOR / "build/codec" / name
            self.assertTrue(path.exists(), "Run Gradle SecureParseWriteTest first")
            rows = json.loads(path.read_text())
            self.assertEqual(expected_count, len(rows))
            for row in rows:
                context = EncryptionContext(**row["context"])
                if "node" in row:
                    result = reader.decrypt_json_node(row["node"], context, row["type"], encrypted_keyset=base64.b64decode(row["encrypted_keyset_base64"]))
                else:
                    result = reader.decrypt(base64.b64decode(row["envelope_base64"]), context, row["type"], encrypted_keyset=base64.b64decode(row["encrypted_keyset_base64"]))
                self.assertEqual(base64.b64decode(row["payload_base64"]), encode(result.value, row["type"]))
                for changed in [replace(context, concrete_path="/wrong"), replace(context, raw_id="00000000-0000-4000-8000-000000000099")]:
                    with self.assertRaises(FieldDecryptionError):
                        if "node" in row:
                            reader.decrypt_json_node(row["node"], changed, row["type"], encrypted_keyset=base64.b64decode(row["encrypted_keyset_base64"]))
                        else:
                            reader.decrypt(base64.b64decode(row["envelope_base64"]), changed, row["type"], encrypted_keyset=base64.b64decode(row["encrypted_keyset_base64"]))

        self.assertEqual(0, kek.encrypt_calls)

    def test_generic_mapping_reads_all_existing_postgres_export_vectors(self):
        registry = {"version": 1, "profiles": {"gcp-v1": {
            "provider": "gcp-kms", "kms_key_uri": "gcp-kms://projects/test/locations/global/keyRings/test/cryptoKeys/pii",
            "dek_algorithm": "AES-256-GCM", "payload_version": 1,
        }}}
        files = [("secure-parse-postgres-vectors.json", 10), ("nested-postgres-vectors.json", 4),
                 ("raw-whole-postgres-vectors.json", 10), ("raw-nested-postgres-vectors.json", 4)]
        for name, count in files:
            path = CONNECTOR / "build/codec" / name
            self.assertTrue(path.exists(), "Run Gradle SecureParseWriteTest first")
            rows = json.loads(path.read_text())
            self.assertEqual(count, len(rows))
            for row in rows:
                context = row["context"]
                field = {"field_id": context["field_id"], "column": "selected_column", "type": row["type"], "nullable": False, "profile_ids": ["gcp-v1"]}
                if context.get("concrete_path") is None:
                    field.update(storage="bytea", encoding="native")
                    value = memoryview(base64.b64decode(row["envelope_base64"]))
                else:
                    field.update(storage="jsonb_node", path="/selected_value", aad_path=context["concrete_path"])
                    value = {"selected_value": row.get("node") or JSON_PREFIX + row["envelope_base64"]}
                mapping = {"version": 1, "dataset_id": context["dataset_id"], "stream_id": context["stream_id"], "raw_id_column": "_airbyte_raw_id", "fields": [field]}
                result = RowDecryptor(registry, mapping, lambda _: FakeKek(encrypt_allowed=False)).decrypt_row({"_airbyte_raw_id": context["raw_id"], "selected_column": value, "_airbyte_encrypted_keyset": base64.b64decode(row["encrypted_keyset_base64"])})
                self.assertEqual(base64.b64decode(row["payload_base64"]), encode(result[context["field_id"]].value, row["type"]))

    def test_wildcard_json_and_protobuf_postgres_exports_rebuild_in_python(self):
        registry = {"version": 1, "profiles": {"gcp-v1": {
            "provider": "gcp-kms", "kms_key_uri": "gcp-kms://projects/test/locations/global/keyRings/test/cryptoKeys/pii",
            "dek_algorithm": "AES-256-GCM", "payload_version": 1,
        }}}
        for mode in ("typed", "raw"):
            path = CONNECTOR / "build/codec" / f"tree-{mode}-postgres-vectors.json"
            self.assertTrue(path.exists(), "Run wildcard SecureParseWriteTest first")
            vectors = json.loads(path.read_text())
            self.assertEqual(4, len(vectors))
            grouped = {}
            for vector in vectors:
                grouped.setdefault(vector["context"]["raw_id"], {})[vector["context"]["field_id"]] = vector
            self.assertEqual(2, len(grouped))  # JSON and Protobuf source records.
            for raw_id, fields in grouped.items():
                mapping = {"version": 2, "dataset_id": "dataset-v1", "stream_id": "users-v1",
                           "raw_id_column": "_airbyte_raw_id", "fields": [
                    {"field_id": "email-v1", "column": "fields", "storage": "jsonb_node", "path": "/items/*/email",
                     "aad_path": "/fields/items/*/email", "type": "auto", "nullable": False, "profile_ids": ["gcp-v1"]},
                    {"field_id": "age-v1", "column": "fields", "storage": "jsonb_node", "path": "/age",
                     "aad_path": "/fields/age", "type": "integer", "nullable": False, "profile_ids": ["gcp-v1"]}]}
                row = {"_airbyte_raw_id": raw_id,
                       "_airbyte_encrypted_keyset": base64.b64decode(fields["email-v1"]["encrypted_keyset_base64"]),
                       "fields": {"items": [{"email": fields["email-v1"]["node"]}], "age": fields["age-v1"]["node"]}}
                kek = FakeKek(encrypt_allowed=False)
                out = RowDecryptor(registry, mapping, lambda _: kek).decrypt_document(row)
                self.assertEqual("NESTED-CANARY\u0000🙂", out["fields"]["items"][0]["email"])
                self.assertEqual(123456789012345678901234567890, out["fields"]["age"])
                self.assertEqual(1, kek.decrypt_calls)

    def test_real_postgres_bytes_decrypt_to_all_30_typed_values(self):
        path = CONNECTOR / "build/codec/postgres-tink-vectors.json"
        self.assertTrue(path.exists(), "Run Gradle integrationTestNonDocker first")
        source = {v["name"]: v for v in json.loads((CONNECTOR / "src/test/resources/encryption/golden-v1.json").read_text())}
        registry = json.loads((CONNECTOR / "src/test/resources/encryption/tink-local-v1.json").read_text())["registry"]
        reader = TinkFieldReader(registry, lambda _: FakeKek(encrypt_allowed=False))
        rows = json.loads(path.read_text())
        self.assertEqual(set(source), {v["name"] for v in rows})
        for row in rows:
            with self.subTest(name=row["name"]):
                result = reader.decrypt(base64.b64decode(row["envelope_base64"]), EncryptionContext(**row["context"]), row["type"], encrypted_keyset=base64.b64decode(row["encrypted_keyset_base64"]))
                self.assertEqual(base64.b64decode(source[row["name"]]["protobuf_base64"]), encode(result.value, row["type"]))
