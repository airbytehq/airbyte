"""Opt-in real KMS: Kotlin gzip artifact -> PostgreSQL -> pg_dump/restore -> fresh Python reader."""
import base64
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest
import uuid

from test_reader_restore import docker


@unittest.skipUnless(os.environ.get("GCP_GZIP_ARTIFACT") and os.environ.get("GCP_GZIP_REGISTRY"),
                     "Explicit GCP_GZIP_ARTIFACT and GCP_GZIP_REGISTRY required; uses real reader ADC/KMS")
class GcpGzipRestoreTest(unittest.TestCase):
    def test_real_kms_ciphertext_survives_database_backup_and_reader_restart(self):
        artifact = json.loads(Path(os.environ["GCP_GZIP_ARTIFACT"]).read_text())
        registry = Path(os.environ["GCP_GZIP_REGISTRY"]).resolve()
        self.assertIs(artifact.get("synthetic_gcp_poc"), True)
        self.assertEqual(5, len(artifact["vectors"]))
        name = "secure-gcp-gzip-" + uuid.uuid4().hex

        def literal(text):
            return "'" + text.replace("'", "''") + "'"

        try:
            docker("run", "--rm", "--pull=never", "-d", "--network", "none", "--name", name,
                   "-e", "POSTGRES_HOST_AUTH_METHOD=trust", "postgres:16-alpine")
            deadline = time.monotonic() + 30
            while True:
                ready = subprocess.run(["docker", "exec", name, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"], capture_output=True, timeout=10)
                if ready.returncode == 0:
                    break
                if time.monotonic() >= deadline:
                    self.fail("Disposable PostgreSQL did not become ready")
                time.sleep(.25)
            docker("exec", name, "createdb", "-U", "postgres", "original")
            docker("exec", name, "createdb", "-U", "postgres", "restored")
            sql = "CREATE TABLE encrypted_values (name text, logical_type text, context jsonb, ciphertext bytea, _airbyte_encrypted_keyset bytea);\n"
            for vector in artifact["vectors"]:
                envelope = base64.b64decode(vector["envelope_base64"], validate=True)
                self.assertGreater(len(envelope), 0)
                sql += ("INSERT INTO encrypted_values VALUES (" + literal(vector["name"]) + ","
                        + literal(vector["type"]) + "," + literal(json.dumps(vector["context"]))
                        + "::jsonb, decode(" + literal(envelope.hex()) + ",'hex'), decode(" + literal(vector["encrypted_keyset_base64"]) + ",'base64'));\n")
            docker("exec", "-i", name, "psql", "-U", "postgres", "-d", "original", "-X", "-v", "ON_ERROR_STOP=1", input=sql.encode())
            dump = docker("exec", name, "pg_dump", "-U", "postgres", "-Fc", "original")
            self.assertTrue(dump.startswith(b"PGDMP"))
            self.assertNotIn(b"alice@example.test", dump)
            docker("exec", "-i", name, "pg_restore", "-U", "postgres", "--exit-on-error", "--no-owner", "-d", "restored", input=dump)
            query = ("SELECT json_build_object('name',name,'type',logical_type,'context',context,"
                     "'encrypted_keyset_base64',replace(encode(_airbyte_encrypted_keyset,'base64'),chr(10),''),'envelope_hex',encode(ciphertext,'hex')) FROM encrypted_values ORDER BY name")
            rows = docker("exec", name, "psql", "-U", "postgres", "-d", "restored", "-X", "-At", "-c", query)
            restored = []
            originals = {v["name"]: v for v in artifact["vectors"]}
            for line in rows.splitlines():
                row = json.loads(line)
                envelope = bytes.fromhex(row.pop("envelope_hex"))
                self.assertEqual(base64.b64decode(originals[row["name"]]["envelope_base64"]), envelope)
                self.assertEqual(originals[row["name"]]["context"], row["context"])
                row["envelope_base64"] = base64.b64encode(envelope).decode()
                restored.append(row)
            self.assertEqual(5, len(restored))
            with tempfile.TemporaryDirectory() as folder:
                path = Path(folder) / "restored.json"
                path.write_text(json.dumps(dict(artifact, vectors=restored)))
                os.chmod(path, 0o600)
                # Uses reader ADC from the environment. No writer credentials or fake KEK.
                result = subprocess.run([sys.executable, "-m", "airbyte_secure_codec.poc",
                                         "--registry", str(registry), "--input", str(path), "--probe-reader"],
                                        capture_output=True, text=True, timeout=120)
                self.assertEqual(0, result.returncode, "Fresh GCP reader failed; no plaintext diagnostic emitted")
                self.assertIn("verified 5 typed fields", result.stdout)
                self.assertIn("reader_decrypt=PASS reader_encrypt=PERMISSION_DENIED", result.stdout)
        finally:
            subprocess.run(["docker", "rm", "-f", name], capture_output=True, timeout=30)
