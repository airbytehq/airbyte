"""Row keyset contract: one wrap/session, bounded unwrap cache, no legacy fallback."""
import base64
import concurrent.futures
import copy
import hashlib
import unittest

from airbyte_secure_codec import encode
from airbyte_secure_codec.compression import compress
from airbyte_secure_codec.crypto import KEYSET_COLUMN, TinkFieldReader, FieldDecryptionError
from airbyte_secure_codec.envelope import EnvelopeCodec, EnvelopeHeader, EncryptionContext, EnvelopeError
from airbyte_secure_codec.reader import RowDecryptor, RowDecryptionError
from fake_kms import FakeKek, new_session
from test_reader import REGISTRY, RAW_ID, MAPPING


class KeysetSessionTest(unittest.TestCase):
    def setUp(self):
        self.wrap = FakeKek(decrypt_allowed=False)
        self.primitive, self.keyset, self.digest = new_session(self.wrap, "gcp-v1")
        self.frames = EnvelopeCodec(REGISTRY)
        self.context = EncryptionContext("dataset-v1", "issues-v1", "email-v1", RAW_ID)
        self.header = EnvelopeHeader("gcp-v1", "issues-v1", "email-v1", keyset_sha256=self.digest)

    def blob(self, value):
        return self.frames.encode(self.header, self.primitive.encrypt(
            compress(encode(value, "string")), self.frames.associated_data(self.header, self.context)), self.context)

    def test_concurrent_reader_reuses_unwrap_and_restart_reloads_from_saved_bytes(self):
        envelopes = [self.blob(str(i)) for i in range(100)]
        remote = FakeKek(encrypt_allowed=False)
        reader = TinkFieldReader(REGISTRY, lambda _: remote)
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            values = list(pool.map(lambda b: reader.decrypt(b, self.context, "string", self.keyset).value, envelopes))
        self.assertEqual([str(i) for i in range(100)], values)
        self.assertEqual((1, 0), (self.wrap.encrypt_calls, self.wrap.decrypt_calls))
        self.assertEqual(1, remote.decrypt_calls)
        reader.close()
        self.assertEqual("0", reader.decrypt(envelopes[0], self.context, "string", self.keyset).value)
        self.assertEqual(2, remote.decrypt_calls)

    def test_metadata_substitution_missing_and_oversize_rejected_before_kms(self):
        blob = self.blob("secret")
        mapping = dict(MAPPING, fields=[MAPPING["fields"][0]])
        remote = FakeKek(encrypt_allowed=False)
        reader = RowDecryptor(REGISTRY, mapping, lambda _: remote)
        _, other, _ = new_session(FakeKek(decrypt_allowed=False), "gcp-v1")
        for value in (None, b"", other, b"x" * (64 * 1024 + 1)):
            with self.assertRaises(RowDecryptionError):
                reader.decrypt_row({"_airbyte_raw_id": RAW_ID, "email": blob, KEYSET_COLUMN: value})
        self.assertEqual(0, remote.decrypt_calls)

    def test_hash_cannot_be_rewritten_to_accept_a_different_keyset(self):
        other_primitive, other, digest = new_session(FakeKek(decrypt_allowed=False), "gcp-v1")
        parsed = self.frames.decode(self.blob("secret"), self.context)
        from dataclasses import replace
        forged = self.frames.encode(replace(parsed.header, keyset_sha256=digest), parsed.tink_ciphertext, self.context)
        with self.assertRaises(FieldDecryptionError):
            TinkFieldReader(REGISTRY, lambda _: FakeKek(encrypt_allowed=False)).decrypt(forged, self.context, "string", other)

    def test_cache_is_bounded_and_expiration_does_not_refresh_on_access(self):
        reader = TinkFieldReader(REGISTRY, lambda _: FakeKek(encrypt_allowed=False))
        reader._cache_capacity = 1
        self.assertEqual("first", reader.decrypt(self.blob("first"), self.context, "string", self.keyset).value)
        primitive, second, digest = new_session(FakeKek(decrypt_allowed=False), "gcp-v1")
        from dataclasses import replace
        header = replace(self.header, keyset_sha256=digest)
        value = self.frames.encode(header, primitive.encrypt(compress(encode("second", "string")), self.frames.associated_data(header, self.context)), self.context)
        self.assertEqual("second", reader.decrypt(value, self.context, "string", second).value)
        self.assertEqual(1, len(reader._aeads))
        self.assertNotIn(("gcp-v1", self.keyset), reader._aeads)
        remote = FakeKek(encrypt_allowed=False)
        expiring = TinkFieldReader(REGISTRY, lambda _: remote)
        from unittest.mock import patch
        with patch("airbyte_secure_codec.crypto.time.monotonic", return_value=100.0):
            expiring.decrypt(self.blob("first"), self.context, "string", self.keyset)
        with patch("airbyte_secure_codec.crypto.time.monotonic", return_value=399.0):
            expiring.decrypt(self.blob("first"), self.context, "string", self.keyset)
        self.assertEqual(1, remote.decrypt_calls)
        with patch("airbyte_secure_codec.crypto.time.monotonic", return_value=401.0):
            expiring.decrypt(self.blob("first"), self.context, "string", self.keyset)
        self.assertEqual(2, remote.decrypt_calls)

    def test_legacy_envelope_rejected(self):
        from airbyte_secure_codec.stored_encrypted_field_pb2 import StoredEncryptedField
        import struct
        body = StoredEncryptedField(envelope_version=1, payload_version=1, aad_version=1,
            profile_id="gcp-v1", stream_id="issues-v1", field_id="email-v1", tink_ciphertext=b"legacy").SerializeToString()
        with self.assertRaises(EnvelopeError):
            self.frames.decode(b"ABSEPG\r\n" + struct.pack(">I", len(body)) + body, self.context)
