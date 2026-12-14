"""Local KMS version-routing simulation only; not the Google KMS ciphertext format."""
import base64
import copy
import json
import unittest

import tink
from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from tink import aead
import os

from airbyte_secure_codec.reader import ReaderMappingError, RowDecryptionError, RowDecryptor
from test_reader import MAPPING, RAW_ID, REGISTRY, encrypted, keyset_for


class VersionedKey:
    def __init__(self, salt=0):
        self.primary = 1
        self.versions = {1: AESGCM(bytes((n + salt) % 256 for n in range(32)))}
        self.enabled = {1}
        self.encrypt_calls = self.decrypt_calls = 0

    def rotate(self):
        self.primary += 1
        self.versions[self.primary] = AESGCM(bytes((n + self.primary) % 256 for n in range(32)))
        self.enabled.add(self.primary)


class VersionedRemote(aead.Aead):
    def __init__(self, key, writer=False):
        self.key, self.writer = key, writer

    def encrypt(self, plaintext, associated_data):
        if not self.writer:
            raise tink.TinkError("permission denied")
        version = self.key.primary
        self.key.encrypt_calls += 1
        nonce = os.urandom(12)
        return version.to_bytes(4, "big") + nonce + self.key.versions[version].encrypt(nonce, plaintext, associated_data)

    def decrypt(self, ciphertext, associated_data):
        if self.writer:
            raise tink.TinkError("permission denied")
        self.key.decrypt_calls += 1
        version = int.from_bytes(ciphertext[:4], "big")
        if version not in self.key.enabled or version not in self.key.versions:
            raise tink.TinkError("key version unavailable")
        try:
            return self.key.versions[version].decrypt(ciphertext[4:16], ciphertext[16:], associated_data)
        except (ValueError, InvalidTag):
            raise tink.TinkError("authentication failed") from None


class KeyLifecycleTest(unittest.TestCase):
    def setUp(self):
        self.key = VersionedKey()
        self.mapping = dict(MAPPING, fields=[dict(MAPPING["fields"][0], encoding="base64")])

    def write(self, text, registry=REGISTRY, profile_id="gcp-v1", key=None):
        blob = encrypted(text, registry=registry, profile_id=profile_id, remote=VersionedRemote(key or self.key, writer=True))
        return {"_airbyte_raw_id": RAW_ID, "email": base64.b64encode(blob).decode(), "_airbyte_encrypted_keyset": "\\x" + keyset_for(blob).hex()}

    def test_same_crypto_key_rotation_old_and_new_values_survive_reader_restart(self):
        old = self.write("old-value")
        self.key.rotate()
        new = self.write("new-value")
        snapshot = json.dumps({"rows": [old, new], "registry": REGISTRY, "mapping": self.mapping})
        restored = json.loads(snapshot)
        for _ in range(2):
            reader = RowDecryptor(restored["registry"], restored["mapping"], lambda _: VersionedRemote(self.key))
            self.assertEqual(["old-value", "new-value"], [reader.decrypt_row(row)["email-v1"].value for row in restored["rows"]])
        self.assertEqual(2, self.key.encrypt_calls)
        with self.assertRaises(tink.TinkError):
            VersionedRemote(self.key, writer=True).decrypt(b"bad", b"")
        with self.assertRaises(tink.TinkError):
            VersionedRemote(self.key).encrypt(b"bad", b"")

    def test_unavailable_old_version_fails_until_restored_and_new_data_remains_readable(self):
        old = self.write("old-value")
        self.key.rotate()
        new = self.write("new-value")
        reader = RowDecryptor(REGISTRY, self.mapping, lambda _: VersionedRemote(self.key))
        self.key.enabled.remove(1)
        with self.assertRaises(RowDecryptionError):
            reader.decrypt_row(old)
        self.assertEqual("new-value", reader.decrypt_row(new)["email-v1"].value)
        self.key.enabled.add(1)
        self.assertEqual("old-value", reader.decrypt_row(old)["email-v1"].value)
        reader.close() # Explicit eviction: cached local keys survive KMS policy changes until eviction.
        del self.key.versions[1]
        with self.assertRaises(RowDecryptionError):
            reader.decrypt_row(old)

    def test_new_crypto_key_uses_new_profile_and_keeps_historical_registry(self):
        registry = copy.deepcopy(REGISTRY)
        registry["profiles"]["gcp-v2"] = dict(registry["profiles"]["gcp-v1"], kms_key_uri=registry["profiles"]["gcp-v1"]["kms_key_uri"] + "-new")
        new_key = VersionedKey(salt=90)
        old, new = self.write("old-value"), self.write("new-value", registry, "gcp-v2", new_key)
        mapping = copy.deepcopy(self.mapping)
        mapping["fields"][0]["profile_ids"].append("gcp-v2")
        keys = {registry["profiles"]["gcp-v1"]["kms_key_uri"]: self.key, registry["profiles"]["gcp-v2"]["kms_key_uri"]: new_key}
        factory = lambda profile: VersionedRemote(keys[profile["kms_key_uri"]])
        reader = RowDecryptor(registry, mapping, factory)
        self.assertEqual("old-value", reader.decrypt_row(old)["email-v1"].value)
        self.assertEqual("new-value", reader.decrypt_row(new)["email-v1"].value)
        bad = copy.deepcopy(registry)
        bad["profiles"]["gcp-v1"]["kms_key_uri"] = registry["profiles"]["gcp-v2"]["kms_key_uri"]
        with self.assertRaises(RowDecryptionError):
            RowDecryptor(bad, mapping, factory).decrypt_row(old)
        del bad["profiles"]["gcp-v1"]
        with self.assertRaises(ReaderMappingError):
            RowDecryptor(bad, mapping, factory)
