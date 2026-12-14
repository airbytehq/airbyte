import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from airbyte_secure_codec.crypto import FieldDecryptionError, TinkFieldReader
from airbyte_secure_codec.envelope import EncryptionContext
from airbyte_secure_codec.kms import RemoteKek
from airbyte_secure_codec.s3_streaming import FileDecryptionError, StreamingFileReader
from test_kms import FakeTransit

FIXTURES = Path(__file__).resolve().parent / "fixtures" / "openbao"
FIELDS = FIXTURES / "kotlin-openbao-vectors.json"
FILE_META = FIXTURES / "kotlin-openbao-1024.json"
FILE = FIXTURES / "kotlin-openbao-1024.tink"


class KotlinOpenBaoVectorsTest(unittest.TestCase):
    """Output of the Kotlin writers, produced with a fake Transit (AES-GCM, public test key)."""

    def start(self, key_hex):
        transit = FakeTransit(bytes.fromhex(key_hex))
        self.addCleanup(transit.stop)
        remote = RemoteKek(openbao_address=transit.base, allow_insecure_http=True)
        self.addCleanup(remote.close)
        return transit, remote

    def test_python_reader_opens_the_kotlin_fields(self):
        vector = json.loads(FIELDS.read_text())
        transit, remote = self.start(vector["kek_key_hex"])
        profile = vector["profile_id"]
        registry = {"version": 1, "profiles": {profile: {"provider": "openbao-transit", "kms_key_uri": vector["kms_key_uri"],
                                                        "dek_algorithm": "AES-256-GCM", "payload_version": 1}}}
        reader = TinkFieldReader(registry, remote)
        keyset = bytes.fromhex(vector["keyset_hex"])
        for item in vector["vectors"]:
            with self.subTest(field=item["field_id"]):
                context = EncryptionContext(vector["dataset_id"], vector["stream_id"], item["field_id"], vector["raw_id"],
                                            item["concrete_path"])
                decoded = reader.decrypt(bytes.fromhex(item["envelope_hex"]), context, encrypted_keyset=keyset)
                self.assertEqual(item["expected"], decoded.value)
        # One unwrap serves every field of the row keyset.
        self.assertEqual(1, len(transit.seen))
        self.assertEqual("/v1/transit_test/decrypt/test-key", transit.seen[0]["path"])
        self.assertNotIn("x-vault-token", transit.seen[0]["headers"])
        wrong = EncryptionContext(vector["dataset_id"], vector["stream_id"], "email-v1",
                                  "00000000-0000-4000-8000-000000000000")
        with self.assertRaises(FieldDecryptionError):
            reader.decrypt(bytes.fromhex(vector["vectors"][0]["envelope_hex"]), wrong, encrypted_keyset=keyset)

    def test_python_reader_opens_the_kotlin_file(self):
        meta = json.loads(FILE_META.read_text())
        _, remote = self.start(meta["kek_key_hex"])
        profile = meta["profile_id"]
        registry = {"version": 1, "profiles": {profile: {"provider": "openbao-transit", "kms_key_uri": meta["kms_key_uri"],
                                                        "streaming_algorithm": "AES128_GCM_HKDF_1MB", "file_format_version": 1}}}
        reader = StreamingFileReader(registry, remote, [profile])
        self.addCleanup(reader.close)
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "plain.bin"
            size = reader.decrypt_to_file(FILE, out, expected_dataset_id=meta["dataset_id"], expected_file_id=meta["file_id"])
            self.assertEqual(meta["plaintext_size"], size)
            self.assertEqual(meta["plaintext_sha256"], hashlib.sha256(out.read_bytes()).hexdigest())
            with self.assertRaises(FileDecryptionError):
                reader.decrypt_to_file(FILE, Path(tmp) / "other.bin", expected_dataset_id=meta["dataset_id"],
                                       expected_file_id="00000000-0000-4000-8000-000000000000")


if __name__ == "__main__":
    unittest.main()
