import base64
import gzip
import json
from pathlib import Path
import unittest
from unittest.mock import patch

from tink import aead

from airbyte_secure_codec.codec import encode
from airbyte_secure_codec.compression import CompressionError, compress, decompress
from airbyte_secure_codec.crypto import FieldDecryptionError, TinkFieldReader
from airbyte_secure_codec.envelope import EncryptionContext, EnvelopeCodec, EnvelopeHeader
from fake_kms import FakeKek, new_session
from test_reader import REGISTRY


class CompressionTest(unittest.TestCase):
    def test_all_typed_golden_payloads_round_trip(self):
        path = Path(__file__).resolve().parents[3] / "airbyte-integrations/connectors/destination-secure-postgres/src/test/resources/encryption/golden-v1.json"
        for vector in json.loads(path.read_text()):
            with self.subTest(name=vector["name"]):
                raw = base64.b64decode(vector["protobuf_base64"])
                packed = compress(raw)
                self.assertEqual(raw, gzip.decompress(packed))
                self.assertEqual(raw, decompress(packed))

    def test_compressible_json_shrinks_but_small_value_can_grow(self):
        raw = encode({"description": "repeated-text " * 4096}, "json")
        self.assertLess(len(compress(raw)), len(raw) // 10)
        small = encode("x", "string")
        self.assertGreater(len(compress(small)), len(small))

    def test_decompression_output_limit_exact_boundary_and_bomb(self):
        self.assertEqual(b"x" * 32, decompress(compress(b"x" * 32), max_output_bytes=32))
        for packed in (compress(b"x" * 33), compress(b"x" * 1024 * 1024)):
            with self.assertRaises(CompressionError):
                decompress(packed, max_output_bytes=32)

    def test_truncation_crc_trailing_member_and_legacy_protobuf_rejected(self):
        raw = encode("PRIVATE-CANARY", "string")
        packed = compress(raw)
        damaged = packed[:-8] + bytes([packed[-8] ^ 1]) + packed[-7:]
        for value in (b"", raw, packed[:-1], damaged, packed + b"trailing", packed + packed):
            with self.subTest(length=len(value)), self.assertRaises(CompressionError) as error:
                decompress(value)
            self.assertNotIn("PRIVATE-CANARY", str(error.exception))

    def test_empty_and_oversize_input_and_invalid_limits(self):
        for value in (b"", b"x" * (16 * 1024 * 1024 + 1)):
            with self.assertRaises(CompressionError):
                compress(value)
        for limit in (0, -1, True, 16 * 1024 * 1024 + 1):
            with self.assertRaises(CompressionError):
                decompress(compress(b"x"), max_output_bytes=limit)

    def encrypted(self, payload):
        aead.register()
        context = EncryptionContext("dataset-v1", "users-v1", "email-v1", "00000000-0000-4000-8000-000000000001")
        frames = EnvelopeCodec(REGISTRY)
        primitive, self.keyset, digest = new_session(FakeKek(decrypt_allowed=False), "gcp-v1")
        header = EnvelopeHeader("gcp-v1", context.stream_id, context.field_id, keyset_sha256=digest)
        blob = frames.encode(header, primitive.encrypt(payload, frames.associated_data(header, context)), context)
        return blob, context

    def test_authenticated_old_payload_is_rejected_without_fallback(self):
        blob, context = self.encrypted(encode("PRIVATE-CANARY", "string"))
        reader = TinkFieldReader(REGISTRY, lambda _: FakeKek(encrypt_allowed=False))
        with self.assertRaises(CompressionError):
            reader.decrypt(blob, context, "string", self.keyset)

    def test_aead_authentication_precedes_any_decompression(self):
        blob, context = self.encrypted(compress(encode("PRIVATE-CANARY", "string")))
        reader = TinkFieldReader(REGISTRY, lambda _: FakeKek(encrypt_allowed=False))
        with patch("airbyte_secure_codec.crypto.decompress") as unpack:
            with self.assertRaises(FieldDecryptionError):
                reader.decrypt(blob[:-1] + bytes([blob[-1] ^ 1]), context, "string", self.keyset)
            unpack.assert_not_called()
