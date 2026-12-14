import base64
import copy
import hmac
import json
import os
import struct
import unittest
from dataclasses import replace
from pathlib import Path

from airbyte_secure_codec.envelope import (
    EncryptionContext, EnvelopeCodec, EnvelopeError, EnvelopeHeader,
    MAGIC, MAX_CIPHERTEXT_BYTES, MAX_ENVELOPE_BYTES,
)
from airbyte_secure_codec.stored_encrypted_field_pb2 import StoredEncryptedField

CONNECTOR = Path(__file__).resolve().parents[3] / "airbyte-integrations/connectors/destination-secure-postgres"


class EnvelopeTest(unittest.TestCase):
    def setUp(self):
        self.fixtures = json.loads((CONNECTOR / "src/test/resources/encryption/envelope-v1.json").read_text())
        self.codec = EnvelopeCodec(self.fixtures["registry"])
        self.header = EnvelopeHeader(**self.fixtures["vectors"][0]["header"])
        self.context = EncryptionContext(**self.fixtures["vectors"][0]["context"])
        self.ciphertext = bytes.fromhex(self.fixtures["vectors"][0]["ciphertext_hex"])

    def test_reviewed_vectors(self):
        for vector in self.fixtures["vectors"]:
            with self.subTest(vector=vector["name"]):
                header, context = EnvelopeHeader(**vector["header"]), EncryptionContext(**vector["context"])
                encrypted = bytes.fromhex(vector["ciphertext_hex"])
                raw = self.codec.encode(header, encrypted, context)
                self.assertEqual(vector["envelope_hex"], raw.hex())
                self.assertEqual(vector["aad_hex"], self.codec.associated_data(header, context).hex())
                self.assertEqual(vector["json_node"], self.codec.encode_json_node(header, encrypted, context))
                result = self.codec.decode(raw, context)
                self.assertEqual(header, result.header)
                self.assertEqual(encrypted, result.tink_ciphertext)
                self.assertEqual(result, self.codec.decode_json_node(vector["json_node"], context))

    def test_independent_kotlin_vectors(self):
        location = Path(os.environ.get("KOTLIN_ENVELOPE_VECTORS", str(CONNECTOR / "build/codec/kotlin-envelope-vectors.json")))
        self.assertTrue(location.exists(), "Run Gradle StoredEncryptedFieldCodecTest first")
        vectors = {v["name"]: v for v in json.loads(location.read_text())}
        self.assertEqual({v["name"] for v in self.fixtures["vectors"]}, set(vectors))
        for source in self.fixtures["vectors"]:
            vector = vectors[source["name"]]
            header, context = EnvelopeHeader(**source["header"]), EncryptionContext(**source["context"])
            parsed = self.codec.decode(bytes.fromhex(vector["envelope_hex"]), context)
            self.assertEqual(source["envelope_hex"], vector["envelope_hex"])
            self.assertEqual(source["aad_hex"], vector["aad_hex"])
            self.assertEqual(bytes.fromhex(vector["aad_hex"]), self.codec.associated_data(parsed.header, context))
            self.assertEqual(header, parsed.header)

    def test_authenticated_context_substitutions(self):
        # Test-only MAC verifies AAD binding. Production uses Tink AEAD in P4, not this MAC.
        key = bytes(range(32))
        def tag(header, context):
            return hmac.digest(key, self.codec.associated_data(header, context) + self.ciphertext, "sha256")
        expected = tag(self.header, self.context)
        substitutions = [
            (self.header, replace(self.context, dataset_id="other-dataset")),
            (self.header, replace(self.context, raw_id="00000000-0000-4000-8000-000000000002")),
            (self.header, replace(self.context, concrete_path="/contacts/0/email")),
            (replace(self.header, profile_id="gcp-pii-profile-v2"), self.context),
            (replace(self.header, field_id="phone-v1"), replace(self.context, field_id="phone-v1")),
            (replace(self.header, stream_id="contacts-v1"), replace(self.context, stream_id="contacts-v1")),
        ]
        for header, context in substitutions:
            self.assertFalse(hmac.compare_digest(expected, tag(header, context)))
        self.assertNotEqual(tag(self.header, replace(self.context, concrete_path="/contacts/0/email")),
                            tag(self.header, replace(self.context, concrete_path="/contacts/1/email")))
        self.assertNotEqual(expected, tag(self.header, replace(self.context, concrete_path="/")))
        stored = self.codec.encode(self.header, self.ciphertext, self.context)
        for context in [replace(self.context, field_id="phone-v1"), replace(self.context, stream_id="contacts-v1")]:
            with self.assertRaises(EnvelopeError):
                self.codec.decode(stored, context)

    def test_reject_malformed_oversized_and_unsupported_envelopes(self):
        valid = self.codec.encode(self.header, self.ciphertext, self.context)
        def frame(body):
            return MAGIC + struct.pack(">I", len(body)) + body
        values = [b"", valid[:12], valid[:-1], valid + b"\0", b"!" + valid[1:],
                  valid[:8] + b"\xff" * 4 + valid[12:], b"\0" * (MAX_ENVELOPE_BYTES + 1),
                  frame(valid[12:] + b"\x40\x01"), frame(valid[12:] + b"\x08\x01"),
                  frame(b"\x08\x81\x00" + valid[14:])]
        for field, value in [("envelope_version", 0), ("envelope_version", 3), ("payload_version", 0), ("payload_version", 2),
                             ("aad_version", 0), ("aad_version", 3), ("profile_id", ""), ("profile_id", "PRIVATE-CANARY"),
                             ("stream_id", ""), ("field_id", ""), ("tink_ciphertext", b"")]:
            message = StoredEncryptedField.FromString(valid[12:])
            setattr(message, field, value)
            values.append(frame(message.SerializeToString()))
        for raw in values:
            with self.subTest(size=len(raw)), self.assertRaises(EnvelopeError) as caught:
                self.codec.decode(raw, self.context)
            self.assertEqual("Invalid or unsupported encrypted envelope or context", str(caught.exception))
            self.assertIsNone(caught.exception.__cause__)
        for raw in [b"", b"\0" * (MAX_CIPHERTEXT_BYTES + 1)]:
            with self.assertRaises(EnvelopeError):
                self.codec.encode(self.header, raw, self.context)

    def test_context_validation_and_allowlist_snapshot(self):
        for context in [replace(self.context, dataset_id=""), replace(self.context, raw_id="PRIVATE-CANARY"),
                        replace(self.context, raw_id="AAAAAAAA-0000-4000-8000-000000000001"),
                        *[replace(self.context, concrete_path=p) for p in ["", "/a~2", "/a/*", "/\ud800", "/" + "é" * 1024, "/a" * 33]]]:
            with self.assertRaises(EnvelopeError):
                self.codec.associated_data(self.header, context)
        for header in [replace(self.header, profile_id="unlisted"), replace(self.header, aad_version=True),
                       replace(self.header, envelope_version=3), replace(self.header, payload_version=2)]:
            with self.assertRaises(EnvelopeError):
                self.codec.associated_data(header, self.context)
        registry = copy.deepcopy(self.fixtures["registry"])
        codec = EnvelopeCodec(registry)
        registry["profiles"].clear()
        self.assertEqual(self.codec.associated_data(self.header, self.context), codec.associated_data(self.header, self.context))
        with self.assertRaises(EnvelopeError):
            EnvelopeCodec({"version": 1, "profiles": {}})

    def test_json_node_requires_canonical_base64(self):
        node = self.codec.encode_json_node(self.header, self.ciphertext, self.context)
        invalid = [node.replace("enc:v2:", "enc:v1:"), node + "=", node + "\n", "enc:v2:!", "enc:v2:", node[:-1],
                   "enc:v2:" + "A" * (((MAX_ENVELOPE_BYTES + 2) // 3) * 4 + 1)]
        for value in invalid:
            with self.assertRaises(EnvelopeError):
                self.codec.decode_json_node(value, self.context)


if __name__ == "__main__":
    unittest.main()
