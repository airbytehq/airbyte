import base64
import json
import os
import unittest
from dataclasses import replace
from pathlib import Path

import tink
from google.api_core import exceptions
from airbyte_secure_codec import encode
from airbyte_secure_codec.crypto import BoundedKmsClient, FieldDecryptionError, TinkFieldReader
from airbyte_secure_codec.envelope import EncryptionContext, EnvelopeCodec, EnvelopeError
from fake_kms import FakeKek

CONNECTOR = Path(__file__).resolve().parents[3] / "airbyte-integrations/connectors/destination-secure-postgres"


class TinkCryptoTest(unittest.TestCase):
    def setUp(self):
        self.fixture = json.loads((CONNECTOR / "src/test/resources/encryption/tink-local-v1.json").read_text())
        self.sources = {v["name"]: v for v in json.loads((CONNECTOR / "src/test/resources/encryption/golden-v1.json").read_text())}
        self.kek = FakeKek(encrypt_allowed=False)
        self.reader = TinkFieldReader(self.fixture["registry"], lambda _: self.kek)

    def verify(self, vectors):
        self.assertEqual(set(self.sources), {v["name"] for v in vectors})
        for vector in vectors:
            with self.subTest(name=vector["name"]):
                context = EncryptionContext(**vector["context"])
                value = self.reader.decrypt(base64.b64decode(vector["envelope_base64"]), context, vector["type"], encrypted_keyset=base64.b64decode(vector["encrypted_keyset_base64"]))
                self.assertEqual(base64.b64decode(self.sources[vector["name"]]["protobuf_base64"]), encode(value.value, vector["type"]))
        self.assertEqual(0, self.kek.encrypt_calls)

    def test_python_tink_vectors(self):
        self.verify(self.fixture["vectors"])

    def test_real_kotlin_tink_vectors(self):
        path = Path(os.environ.get("KOTLIN_TINK_VECTORS", str(CONNECTOR / "build/codec/kotlin-tink-vectors.json")))
        self.assertTrue(path.exists(), "Run Gradle TinkFieldEncryptorTest first")
        self.verify(json.loads(path.read_text()))

    def test_real_kotlin_nested_json_nodes_and_path_substitution(self):
        path = CONNECTOR / "build/codec/kotlin-nested-vectors.json"
        self.assertTrue(path.exists(), "Run Gradle JsonRecordEncryptorTest first")
        fixture = json.loads(path.read_text())
        reader = TinkFieldReader(fixture["registry"], lambda _: FakeKek(encrypt_allowed=False))
        self.assertEqual(3, len(fixture["vectors"]))
        for vector in fixture["vectors"]:
            context = EncryptionContext(**vector["context"])
            result = reader.decrypt_json_node(vector["node"], context, vector["type"], encrypted_keyset=base64.b64decode(vector["encrypted_keyset_base64"]))
            self.assertEqual(base64.b64decode(vector["payload_base64"]), encode(result.value, vector["type"]))
            with self.assertRaises(FieldDecryptionError):
                reader.decrypt_json_node(vector["node"], replace(context, concrete_path="/fields/contacts/9/email"), encrypted_keyset=base64.b64decode(vector["encrypted_keyset_base64"]))
            with self.assertRaises(EnvelopeError):
                reader.decrypt_json_node(vector["node"], replace(context, concrete_path=None))
            with self.assertRaises(EnvelopeError):
                reader.decrypt_json_node("enc:v1:not-base64", context)

    def test_tamper_and_row_dataset_field_profile_substitution_fail(self):
        vector = self.fixture["vectors"][0]
        raw = base64.b64decode(vector["envelope_base64"])
        context = EncryptionContext(**vector["context"])
        for changed in [replace(context, dataset_id="other"), replace(context, raw_id="00000000-0000-4000-8000-000000000099"),
                        replace(context, concrete_path="/items/1/email")]:
            with self.assertRaises(FieldDecryptionError):
                self.reader.decrypt(raw, changed, encrypted_keyset=base64.b64decode(vector["encrypted_keyset_base64"]))
        with self.assertRaises(FieldDecryptionError):
            self.reader.decrypt(raw[:-1] + bytes([raw[-1] ^ 1]), context, encrypted_keyset=base64.b64decode(vector["encrypted_keyset_base64"]))
        codec = EnvelopeCodec(self.fixture["registry"])
        parsed = codec.decode(raw, context)
        for header, changed in [(replace(parsed.header, profile_id="gcp-pii-profile-v2"), context),
                                (replace(parsed.header, field_id="phone-v1"), replace(context, field_id="phone-v1")),
                                (replace(parsed.header, stream_id="other-v1"), replace(context, stream_id="other-v1"))]:
            with self.assertRaises(FieldDecryptionError):
                self.reader.decrypt(codec.encode(header, parsed.tink_ciphertext, changed), changed, encrypted_keyset=base64.b64decode(vector["encrypted_keyset_base64"]))
        before = self.kek.decrypt_calls
        with self.assertRaises(EnvelopeError):
            self.reader.decrypt(raw, replace(context, field_id="wrong"))
        self.assertEqual(before, self.kek.decrypt_calls)

    def test_kms_failure_is_redacted_and_has_no_plaintext_fallback(self):
        vector = self.fixture["vectors"][0]
        kek = FakeKek(False, False)
        denied = TinkFieldReader(self.fixture["registry"], lambda _: kek)
        self.addCleanup(denied.close)
        with self.assertRaises(FieldDecryptionError) as error:
            denied.decrypt(
                base64.b64decode(vector["envelope_base64"]),
                EncryptionContext(**vector["context"]),
                encrypted_keyset=base64.b64decode(vector["encrypted_keyset_base64"]),
            )
        self.assertEqual(1, kek.decrypt_calls)
        self.assertEqual("Field decryption failed (CRYPTO_FAILURE)", str(error.exception))
        self.assertIsNone(error.exception.__cause__)

    def test_bounded_retry_transient_only(self):
        class Client:
            calls = 0
            fail = exceptions.ServiceUnavailable
            options = []
            def decrypt(self, **kwargs):
                self.calls += 1
                self.options.append(kwargs)
                if self.calls < 3 or self.fail is exceptions.PermissionDenied:
                    raise self.fail("PRIVATE-CANARY")
                return "ok"
        now = [0.0]
        def sleep(seconds): now[0] += seconds
        client = Client()
        bounded = BoundedKmsClient(client, clock=lambda: now[0], sleep=sleep)
        self.assertEqual("ok", bounded.decrypt({"synthetic": True}))
        self.assertEqual(3, client.calls)
        self.assertTrue(all(o["retry"] is None and o["timeout"] <= 3 for o in client.options))
        client.calls, client.fail = 0, exceptions.PermissionDenied
        with self.assertRaises(exceptions.PermissionDenied): bounded.decrypt({})
        self.assertEqual(1, client.calls)
        now[0] = 0
        def unavailable(**kwargs):
            now[0] += 11
            raise exceptions.ServiceUnavailable("private")
        client.decrypt = unavailable
        with self.assertRaises(exceptions.DeadlineExceeded): bounded.decrypt({})
