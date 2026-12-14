import base64
import contextlib
import io
import json
import os
import stat
import subprocess
import sys
import tempfile
import unittest
from decimal import Decimal
from pathlib import Path
from unittest.mock import patch

from airbyte_secure_codec.cli import run
from airbyte_secure_codec.reader import strict_document
from fake_kms import FakeKek
from test_reader import MAPPING, RAW_ID, REGISTRY, encrypted, json_node, keyset_for, _SESSIONS


class ReaderCliTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.registry = self.root / "profiles.json"
        self.mapping = self.root / "mapping.json"
        self.source = self.root / "rows.jsonl"
        self.output = self.root / "plain.jsonl"
        self.registry.write_text(json.dumps(REGISTRY))
        mapping = dict(MAPPING, fields=[dict(MAPPING["fields"][0], encoding="base64", type="decimal")])
        self.mapping.write_text(json.dumps(mapping))
        self.row = {"_airbyte_raw_id": RAW_ID, "email": base64.b64encode(encrypted(Decimal("12345678901234567890.1234567890"), "decimal")).decode()}
        self.row["_airbyte_encrypted_keyset"] = "\\x" + keyset_for(base64.b64decode(self.row["email"])).hex()
        self.source.write_text(json.dumps(self.row) + "\n")
        self.args = ["--registry", str(self.registry), "--mapping", str(self.mapping), "--input", str(self.source), "--output", str(self.output)]
        self.kek = FakeKek(encrypt_allowed=False)

    def execute(self):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = run(self.args, remote_factory=lambda _: self.kek)
        return code, out.getvalue(), err.getvalue()

    def test_private_atomic_output_and_precision_no_plaintext_in_logs(self):
        code, out, err = self.execute()
        self.assertEqual(0, code)
        self.assertEqual("", err)
        self.assertNotIn("12345678901234567890", out)
        self.assertEqual(0o600, stat.S_IMODE(self.output.stat().st_mode))
        result = strict_document(self.output.read_bytes())
        self.assertEqual(Decimal("12345678901234567890.1234567890"), result["fields"]["email-v1"]["value"])
        self.assertTrue(result["fields"]["email-v1"]["present"])
        self.assertEqual("decimal", result["fields"]["email-v1"]["type"])
        self.assertFalse(list(self.root.glob(".airbyte-decrypt-*")))

    def test_later_row_failure_does_not_publish_partial_plaintext(self):
        with self.source.open("a") as handle:
            handle.write('{"_airbyte_raw_id":"PRIVATE-CANARY","email":"PRIVATE-CANARY"}\n')
        code, out, err = self.execute()
        self.assertEqual(1, code)
        self.assertNotIn("PRIVATE-CANARY", out + err)
        self.assertNotIn("Traceback", err)
        self.assertFalse(self.output.exists())
        self.assertFalse(list(self.root.glob(".airbyte-decrypt-*")))
        self.assertEqual(1, self.kek.decrypt_calls)

    def test_existing_output_and_symlinks_are_not_overwritten(self):
        self.output.write_text("PRESERVE")
        self.assertEqual(1, self.execute()[0])
        self.assertEqual("PRESERVE", self.output.read_text())
        self.assertEqual(0, self.kek.decrypt_calls)
        self.output.unlink()
        self.output.symlink_to(self.root / "not-created")
        self.assertEqual(1, self.execute()[0])
        self.assertTrue(self.output.is_symlink())
        self.assertFalse(list(self.root.glob(".airbyte-decrypt-*")))

    def test_publish_race_preserves_other_process_file(self):
        def competing(*args):
            self.output.write_text("OTHER-PROCESS")
            raise FileExistsError()
        with patch("airbyte_secure_codec.cli.os.link", side_effect=competing):
            self.assertEqual(1, self.execute()[0])
        self.assertEqual("OTHER-PROCESS", self.output.read_text())
        self.assertFalse(list(self.root.glob(".airbyte-decrypt-*")))

    def test_bad_mapping_duplicate_input_and_permission_failure_are_redacted(self):
        original = self.mapping.read_text()
        self.mapping.write_text('{"version":1,"version":1,"secret":"PRIVATE-CANARY"}')
        self.assertEqual(1, self.execute()[0])
        self.assertEqual(0, self.kek.decrypt_calls)
        self.mapping.write_text(original)
        self.source.write_text('{"_airbyte_raw_id":"PRIVATE-CANARY","_airbyte_raw_id":"OTHER"}')
        code, out, err = self.execute()
        self.assertEqual(1, code)
        self.assertNotIn("CANARY", out + err)
        self.assertEqual(0, self.kek.decrypt_calls)
        self.source.write_text(json.dumps(self.row))
        self.kek = FakeKek(False, False)
        self.assertEqual(1, self.execute()[0])
        self.assertFalse(self.output.exists())
        self.assertFalse(list(self.root.glob(".airbyte-decrypt-*")))

    def test_restart_in_a_fresh_python_process_uses_saved_artifacts(self):
        # The fake is injected by the test harness; the production CLI has no fake-provider flag.
        code = "import sys; from fake_kms import FakeKek; from airbyte_secure_codec.cli import run; raise SystemExit(run(sys.argv[1:], remote_factory=lambda _: FakeKek(encrypt_allowed=False)))"
        env = dict(os.environ)
        env["PYTHONPATH"] = str(Path(__file__).parent) + os.pathsep + env.get("PYTHONPATH", "")
        result = subprocess.run([sys.executable, "-c", code, *self.args], env=env, capture_output=True, text=True, timeout=20)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("12345678901234567890", result.stdout + result.stderr)
        value = strict_document(self.output.read_bytes())["fields"]["email-v1"]["value"]
        self.assertEqual(Decimal("12345678901234567890.1234567890"), value)

    def test_binary_and_temporal_output_are_explicitly_typed(self):
        cases = [("binary", b"\x00\xff", "AP8="), ("date", "2026-11-12", "2026-11-12")]
        for kind, source, expected in cases:
            mapping = dict(MAPPING, fields=[dict(MAPPING["fields"][0], encoding="base64", type=kind)])
            self.mapping.write_text(json.dumps(mapping))
            self.source.write_text(json.dumps({"_airbyte_raw_id": RAW_ID, "email": base64.b64encode(encrypted(source, kind)).decode(), "_airbyte_encrypted_keyset": "\\x" + _SESSIONS["gcp-v1"][1].hex()}))
            self.assertEqual(0, self.execute()[0])
            value = strict_document(self.output.read_bytes())["fields"]["email-v1"]
            self.assertEqual(kind, value["type"])
            self.assertEqual(expected, value["value"])
            self.output.unlink()

    def test_wildcard_binary_temporal_and_decimal_values_are_json_serializable(self):
        cases = [
            ("binary", b"\x00\xff", "AP8="),
            ("date", "2026-01-02", "2026-01-02"),
            ("time_local", "12:34:56", "12:34:56"),
            ("time_tz", "12:34:56+07:00", "12:34:56+07:00"),
            ("timestamp_local", "2026-01-02T12:34:56", "2026-01-02T12:34:56"),
            ("timestamp_tz", "2026-01-02T12:34:56+07:00", "2026-01-02T12:34:56+07:00"),
            ("decimal", Decimal("12345678901234567890.123456789"), Decimal("12345678901234567890.123456789")),
        ]
        mapping = dict(MAPPING, version=2, fields=[{
            "field_id": "typed-v1", "column": "fields", "storage": "jsonb_node",
            "path": "/items/*/value", "aad_path": "/fields/items/*/value", "type": "auto",
            "nullable": False, "profile_ids": ["gcp-v1"],
        }])
        self.mapping.write_text(json.dumps(mapping))
        items = []
        for index, (kind, source, _) in enumerate(cases):
            blob = encrypted(source, kind, "typed-v1", f"/fields/items/{index}/value")
            items.append({"value": json_node(blob)})
        self.source.write_text(json.dumps({
            "_airbyte_raw_id": RAW_ID, "fields": {"items": items},
            "_airbyte_encrypted_keyset": "\\x" + keyset_for(blob).hex(),
        }))
        code, out, err = self.execute()
        self.assertEqual(0, code, err)
        values = strict_document(self.output.read_bytes())["fields"]["typed-v1"]["value"]
        for index, ((kind, _, expected), actual) in enumerate(zip(cases, values)):
            self.assertEqual(f"/items/{index}/value", actual["path"])
            self.assertEqual(kind, actual["type"])
            self.assertEqual(expected, actual["value"])
        self.assertEqual(len(cases), len(values))
        self.assertNotIn("12345678901234567890", out + err)
