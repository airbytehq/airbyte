"""PUBLIC test-only KEK. Never import this module in a deployed reader/writer."""
import os
import tink
from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from tink import aead

TEST_KEK = bytes(range(32))


class FakeKek(aead.Aead):
    def __init__(self, encrypt_allowed=True, decrypt_allowed=True):
        self._primitive = AESGCM(TEST_KEK)
        self.encrypt_allowed = encrypt_allowed
        self.decrypt_allowed = decrypt_allowed
        self.encrypt_calls = 0
        self.decrypt_calls = 0

    def encrypt(self, plaintext, associated_data):
        self.encrypt_calls += 1
        if not self.encrypt_allowed:
            raise tink.TinkError("test-only permission denied")
        nonce = os.urandom(12)
        return nonce + self._primitive.encrypt(nonce, plaintext, associated_data)

    def decrypt(self, ciphertext, associated_data):
        self.decrypt_calls += 1
        if not self.decrypt_allowed:
            raise tink.TinkError("test-only permission denied")
        try:
            return self._primitive.decrypt(ciphertext[:12], ciphertext[12:], associated_data)
        except (InvalidTag, ValueError):
            raise tink.TinkError("test-only authentication failed") from None


def new_session(remote, profile_id):
    """TEST ONLY: serialize in RAM to exercise an encrypt-only fake KEK, like Java 1.24."""
    import hashlib
    from tink import _secret_key_access
    from tink.proto import tink_pb2
    from airbyte_secure_codec.crypto import keyset_aad
    aead.register()
    handle = tink.new_keyset_handle(aead.aead_key_templates.AES256_GCM)
    serialized = tink.proto_keyset_format.serialize(handle, _secret_key_access.TOKEN)
    encrypted = tink_pb2.EncryptedKeyset(
        encrypted_keyset=remote.encrypt(serialized, keyset_aad(profile_id))
    ).SerializeToString()
    return handle.primitive(aead.Aead), encrypted, hashlib.sha256(encrypted).digest()
