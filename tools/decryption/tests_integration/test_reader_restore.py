"""Disposable PostgreSQL pg_dump/pg_restore with Kotlin ciphertext; requires cached Docker image."""
import base64
import json
import os
import subprocess
import sys
import tempfile
import time
import unittest
import uuid
from pathlib import Path

from airbyte_secure_codec import encode
from airbyte_secure_codec.reader import RowDecryptor, strict_document

ROOT = Path(__file__).resolve().parents[3]
CONNECTOR = ROOT / "airbyte-integrations/connectors/destination-secure-postgres"
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tests"))
from fake_kms import FakeKek
from test_reader import REGISTRY


def docker(*args, input=None, timeout=30):
    return subprocess.run(["docker", *args], input=input, capture_output=True, check=True, timeout=timeout).stdout


class ReaderRestoreTest(unittest.TestCase):
    def test_real_postgres_backup_restore_with_saved_mapping_and_registry(self):
        vectors = json.loads((CONNECTOR / "build/codec/secure-parse-postgres-vectors.json").read_text())
        typed = next(v for v in vectors if v["type"] == "json")
        nested = json.loads((CONNECTOR / "build/codec/raw-nested-postgres-vectors.json").read_text())
        raw = next(v for v in nested if v["type"] == "string")
        name = "secure-reader-restore-" + uuid.uuid4().hex
        try:
            # No host ports, network, real credentials, registry pulls or user databases.
            docker("run", "--rm", "--pull=never", "-d", "--network", "none", "--name", name,
                   "-e", "POSTGRES_HOST_AUTH_METHOD=trust", "postgres:16-alpine")
            deadline = time.monotonic() + 30
            while True:
                ready = subprocess.run(["docker", "exec", name, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"], capture_output=True, timeout=10)
                if ready.returncode == 0:
                    break
                if time.monotonic() >= deadline:
                    self.fail("Disposable PostgreSQL did not become ready")
                time.sleep(0.25)
            docker("exec", name, "createdb", "-U", "postgres", "original")
            docker("exec", name, "createdb", "-U", "postgres", "restored")
            # Inputs are repository-generated ciphertext/context, not user-supplied SQL.
            sql = f"""CREATE TABLE typed_rows (_airbyte_raw_id varchar NOT NULL, ciphertext bytea NOT NULL, _airbyte_encrypted_keyset bytea NOT NULL);
INSERT INTO typed_rows VALUES ('{typed['context']['raw_id']}', decode('{typed['envelope_base64']}', 'base64'), decode('{typed['encrypted_keyset_base64']}', 'base64'));
CREATE TABLE raw_rows (_airbyte_raw_id varchar NOT NULL, _airbyte_data jsonb NOT NULL, _airbyte_encrypted_keyset bytea NOT NULL);
INSERT INTO raw_rows VALUES ('{raw['context']['raw_id']}', '{json.dumps({'fields': {'email': raw['node']}})}'::jsonb, decode('{raw['encrypted_keyset_base64']}', 'base64'));
"""
            docker("exec", "-i", name, "psql", "-U", "postgres", "-d", "original", "-X", "-v", "ON_ERROR_STOP=1", input=sql.encode())
            backup = docker("exec", name, "pg_dump", "-U", "postgres", "-Fc", "original")
            self.assertTrue(backup.startswith(b"PGDMP"))
            docker("exec", "-i", name, "pg_restore", "-U", "postgres", "--exit-on-error", "--no-owner", "-d", "restored", input=backup)
            with tempfile.TemporaryDirectory() as temporary:
                folder = Path(temporary)
                (folder / "postgres.dump").write_bytes(backup)
                os.chmod(folder / "postgres.dump", 0o600)
                (folder / "profiles.json").write_text(json.dumps(REGISTRY))
                for table, vector, field in [
                    ("typed_rows", typed, {"column": "ciphertext", "storage": "bytea", "encoding": "postgres_hex"}),
                    ("raw_rows", raw, {"column": "_airbyte_data", "storage": "jsonb_node", "path": "/fields/email", "aad_path": raw["context"]["concrete_path"]}),
                ]:
                    context = vector["context"]
                    field.update(field_id=context["field_id"], type=vector["type"], nullable=False, profile_ids=["gcp-v1"])
                    mapping = {"version": 1, "dataset_id": context["dataset_id"], "stream_id": context["stream_id"], "raw_id_column": "_airbyte_raw_id", "fields": [field]}
                    mapping_path = folder / (table + ".json")
                    mapping_path.write_text(json.dumps(mapping))
                    if table == "typed_rows":
                        query = "SELECT json_build_object('_airbyte_raw_id', _airbyte_raw_id, 'ciphertext', encode(ciphertext,'hex'), '_airbyte_encrypted_keyset', _airbyte_encrypted_keyset) FROM typed_rows"
                    else:
                        query = "SELECT json_build_object('_airbyte_raw_id', _airbyte_raw_id, '_airbyte_data', _airbyte_data, '_airbyte_encrypted_keyset', _airbyte_encrypted_keyset) FROM raw_rows"
                    exported = docker("exec", name, "psql", "-U", "postgres", "-d", "restored", "-X", "-At", "-c", query)
                    row = strict_document(exported)
                    if table == "typed_rows":
                        row["ciphertext"] = "\\x" + row["ciphertext"]
                    # New reader instance loads only restored rows and saved reader artifacts.
                    reader = RowDecryptor(json.loads((folder / "profiles.json").read_text()), json.loads(mapping_path.read_text()), lambda _: FakeKek(encrypt_allowed=False))
                    result = reader.decrypt_row(row)[context["field_id"]]
                    self.assertEqual(base64.b64decode(vector["payload_base64"]), encode(result.value, vector["type"]))
        finally:
            subprocess.run(["docker", "rm", "-f", name], capture_output=True, timeout=30)
