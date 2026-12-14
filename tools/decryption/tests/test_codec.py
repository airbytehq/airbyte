import base64
import json
import os
import unittest
from datetime import datetime, time
from decimal import Decimal
from pathlib import Path

from airbyte_secure_codec import CodecError, decode, encode, parse_json
from airbyte_secure_codec.encrypted_field_pb2 import EncryptedFieldValue

ROOT = Path(__file__).resolve().parents[3]
CONNECTOR = ROOT / "airbyte-integrations/connectors/destination-secure-postgres"
FIXTURES = CONNECTOR / "src/test/resources/encryption/golden-v1.json"


def fixture_value(vector):
    kind, value = vector["type"], vector["value"]
    if value is None:
        return None
    if kind == "integer":
        return int(value)
    if kind == "decimal":
        return Decimal(value)
    if kind == "binary":
        return base64.b64decode(value)
    return value


class TypedCodecTest(unittest.TestCase):
    def test_golden_vectors(self):
        for vector in json.loads(FIXTURES.read_text()):
            with self.subTest(vector=vector["name"]):
                value = fixture_value(vector)
                raw = base64.b64decode(vector["protobuf_base64"])
                self.assertEqual(raw, encode(value, vector["type"]))
                decoded = decode(raw, vector["type"])
                expected = parse_json(value) if vector["type"] == "json" and value is not None else value
                if vector["type"] in ("date", "time_local", "time_tz", "timestamp_local", "timestamp_tz"):
                    self.assertEqual(raw, encode(decoded.value, vector["type"]))
                else:
                    self.assertEqual(expected, decoded.value)

    def test_kotlin_generated_vectors(self):
        location = Path(os.environ.get("KOTLIN_CODEC_VECTORS", str(CONNECTOR / "build/codec/kotlin-vectors.json")))
        self.assertTrue(location.exists(), "Run Gradle TypedFieldCodecTest to generate Kotlin vectors first")
        source = {v["name"]: v for v in json.loads(FIXTURES.read_text())}
        outputs = json.loads(location.read_text())
        self.assertEqual(set(source), {v["name"] for v in outputs})
        for vector in outputs:
            expected = source[vector["name"]]
            raw = base64.b64decode(vector["protobuf_base64"])
            self.assertEqual(raw, base64.b64decode(expected["protobuf_base64"]))
            decoded = decode(raw, expected["type"])
            self.assertEqual(raw, encode(decoded.value, expected["type"]))

    def test_preserves_json_types_and_precision(self):
        source = '{"age":35,"code":"35","active":true,"nil":null,"nested":[{"n":12345678901234567890.1234567890}]}'
        result = decode(encode(source, "json")).value
        self.assertIs(type(result["age"]), int)
        self.assertIs(type(result["code"]), str)
        self.assertIs(type(result["active"]), bool)
        self.assertIsNone(result["nil"])
        self.assertEqual(Decimal("12345678901234567890.1234567890"), result["nested"][0]["n"])
        self.assertEqual(-10, result["nested"][0]["n"].as_tuple().exponent)

    def test_does_not_infer_or_coerce(self):
        for value, kind in [("35", "integer"), (35, "string"), (True, "integer"), (1.25, "decimal"),
                            ({"x": 1.25}, "json"), (b"abc", "string"), ("base64", "binary")]:
            with self.subTest(kind=kind), self.assertRaises(CodecError):
                encode(value, kind)
        self.assertEqual("2026-11-09", decode(encode("2026-11-09", "string")).value)

    def test_rejects_corrupt_or_future_payloads(self):
        values = [b"", b"\xff", EncryptedFieldValue(format_version=2, string_value="secret").SerializeToString(),
                  EncryptedFieldValue(format_version=1).SerializeToString(),
                  encode("secret", "string") + b"\x80\x01\x01",
                  EncryptedFieldValue(format_version=1, null_value=1).SerializeToString(),
                  EncryptedFieldValue(format_version=1, json_value=b"\xff").SerializeToString(),
                  EncryptedFieldValue(format_version=1, json_value=b'{"x":1,"x":2}').SerializeToString(),
                  EncryptedFieldValue(format_version=1, decimal_value="NaN").SerializeToString()]
        for raw in values:
            with self.subTest(raw=raw), self.assertRaises(CodecError) as caught:
                decode(raw)
            self.assertEqual("Invalid or unsupported typed payload", str(caught.exception))
        with self.assertRaises(CodecError):
            decode(encode(35, "integer"), "string")

    def test_temporal_contract(self):
        values = [("2026-11-09T12:30:00.123456789+07:00", "timestamp_tz"),
                  ("2026-11-09T12:30:00", "timestamp_tz"),
                  ("2026-11-09T12:30:00+07:00", "timestamp_local"),
                  ("12:30:00.123456789", "time_local"),
                  ("2026-02-30", "date"), ("12:30:00+20:00", "time_tz")]
        for value, kind in values:
            with self.subTest(value=value), self.assertRaises(CodecError):
                encode(value, kind)
        self.assertIsInstance(decode(encode("2026-11-09T12:30:00+07:00", "timestamp_tz")).value, datetime)
        self.assertIsInstance(decode(encode("12:30:00+07:00", "time_tz")).value, time)


if __name__ == "__main__":
    unittest.main()
