import base64
import hashlib
import io
import json
from pathlib import Path
import struct
import tempfile
import unittest
import tink
from tink import aead, streaming_aead, proto_keyset_format
from airbyte_secure_codec.s3_streaming import *

PROFILE = "test-s3-v1"
DATASET = "test-files"
FILE_ID = "12345678-1234-1234-1234-123456789abc"
REGISTRY = {"version": 1, "profiles": {PROFILE: {"provider": "gcp-kms", "kms_key_uri": "gcp-kms://projects/test/locations/global/keyRings/test/cryptoKeys/test", "streaming_algorithm": ALGORITHM, "file_format_version": 1}}}

class S3StreamingTest(unittest.TestCase):
    def setUp(self):
        aead.register(); streaming_aead.register()
        self.kek = tink.new_keyset_handle(aead.aead_key_templates.AES256_GCM).primitive(aead.Aead)
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.calls = 0
        def factory(profile):
            self.calls += 1
            return self.kek
        self.reader = StreamingFileReader(REGISTRY, factory, [PROFILE])
    def tearDown(self):
        self.reader.close(); self.temp.cleanup()
    def fixture(self, payload, handle=None):
        handle = handle or tink.new_keyset_handle(streaming_aead.streaming_aead_key_templates.AES128_GCM_HKDF_1MB)
        wrapped = proto_keyset_format.serialize_encrypted(handle, self.kek, keyset_aad(PROFILE))
        header = {"format_version": 1, "aad_version": 1, "profile_id": PROFILE, "streaming_algorithm": ALGORITHM, "keyset_format": "tink-encrypted-keyset-proto-v1", "encrypted_keyset": base64.b64encode(wrapped).decode(), "keyset_sha256": hashlib.sha256(wrapped).hexdigest(), "dataset_id": DATASET, "file_id": FILE_ID, "original_size": len(payload)}
        raw = json.dumps(header, separators=(",", ":")).encode()
        source = self.root / "source.tink"
        with source.open("wb") as output:
            output.write(MAGIC+struct.pack(">I", len(raw))+raw)
            with handle.primitive(streaming_aead.StreamingAead).new_encrypting_stream(output, file_aad(raw, DATASET, FILE_ID)) as writer:
                writer.write(payload)
        return source
    def decrypt(self, source, output=None, dataset=DATASET, file_id=FILE_ID):
        output = output or self.root / "output"
        self.reader.decrypt_to_file(source, output, expected_dataset_id=dataset, expected_file_id=file_id)
        return output
    def test_roundtrip_empty_small_large(self):
        for size in [0, 1, 1024, 3*1024*1024+17]:
            with self.subTest(size=size):
                payload = (bytes(range(251))*((size+250)//251))[:size]
                self.assertEqual(self.decrypt(self.fixture(payload), self.root/str(size)).read_bytes(), payload)
    def test_wrong_context_is_rejected_before_kms(self):
        source = self.fixture(b"payload")
        for dataset, file_id in [("wrong", FILE_ID), (DATASET, "12345678-1234-1234-1234-123456789abd")]:
            with self.assertRaises(FileDecryptionError):
                self.decrypt(source, dataset=dataset, file_id=file_id)
        self.assertEqual(self.calls, 0)
    def test_tamper_and_truncate_do_not_publish_output(self):
        original = self.fixture(bytes(range(251))*10000).read_bytes()
        for data in [original[:-1], original[:-5000], original[:-1]+bytes([original[-1]^1])]:
            source = self.root/"bad.tink"; source.write_bytes(data)
            with self.assertRaises(FileDecryptionError): self.decrypt(source)
            self.assertFalse((self.root/"output").exists())
            self.assertFalse(list(self.root.glob("*.partial")))
    def test_wrong_streaming_algorithm_rejected(self):
        source = self.fixture(b"hello", tink.new_keyset_handle(streaming_aead.streaming_aead_key_templates.AES256_GCM_HKDF_1MB))
        with self.assertRaises(FileDecryptionError): self.decrypt(source)
    def test_no_output_clobber(self):
        source = self.fixture(b"hello"); output=self.root/"output"; output.write_bytes(b"preserve")
        with self.assertRaises(FileDecryptionError): self.decrypt(source)
        self.assertEqual(output.read_bytes(), b"preserve")
    def test_header_bounds_duplicates_unknown_and_bad_digest(self):
        original = self.fixture(b"payload").read_bytes()
        size, = struct.unpack(">I", original[8:12]); raw=original[12:12+size]; header=json.loads(raw)
        variants = [b'{"format_version":1,"format_version":1}', b'{}', json.dumps(dict(header, extra=1)).encode(), json.dumps(dict(header, keyset_sha256="0"*64)).encode()]
        for raw in variants:
            with self.assertRaises(FileDecryptionError): read_header(io.BytesIO(MAGIC+struct.pack(">I",len(raw))+raw))
        with self.assertRaises(FileDecryptionError): read_header(io.BytesIO(MAGIC+struct.pack(">I",MAX_HEADER+1)))
    def test_metadata_mismatch_and_missing_body_rejected_before_kms(self):
        source = self.fixture(b"data")
        with self.assertRaises(FileDecryptionError):
            self.reader.decrypt_to_file(source, self.root/"output", expected_dataset_id=DATASET, expected_file_id=FILE_ID, s3_metadata={"airbyte-file-id": "wrong"})
        data=source.read_bytes(); length,=struct.unpack(">I",data[8:12]); source.write_bytes(data[:12+length])
        with self.assertRaises(FileDecryptionError): self.decrypt(source)
        self.assertEqual(self.calls,0)
    def test_kotlin_fixtures(self):
        fixtures=Path(__file__).resolve().parents[3]/"airbyte-integrations/connectors/destination-s3-encrypted/build/cross-language"
        sizes=[0,1024,3*1024*1024+17] if fixtures.exists() else [0,1024]
        if not fixtures.exists(): fixtures=Path(__file__).parent/"fixtures/s3_streaming"
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
        class FixtureKek(aead.Aead):
            def decrypt(self, ciphertext, associated_data):
                return AESGCM(bytes(range(32))).decrypt(ciphertext[:12], ciphertext[12:], associated_data)
            def encrypt(self, plaintext, associated_data):
                raise AssertionError("Reader cannot encrypt")
        reader=StreamingFileReader(REGISTRY,lambda _: FixtureKek(),[PROFILE])
        try:
            for size in sizes:
                output=self.root/f"kotlin-{size}"
                reader.decrypt_to_file(fixtures/f"kotlin-{size}.tink",output,expected_dataset_id=DATASET,expected_file_id=FILE_ID)
                expected=(bytes(range(251))*((size+250)//251))[:size]
                self.assertEqual(hashlib.sha256(output.read_bytes()).digest(),hashlib.sha256(expected).digest())
            self.assertEqual((fixtures/"keyset-aad.bin").read_bytes(),keyset_aad(PROFILE))
        finally: reader.close()

if __name__ == "__main__": unittest.main()
