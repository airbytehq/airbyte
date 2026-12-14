"""Row-keyset Tink reader. KMS providers are injected or explicitly opened, never import-time."""
import copy
import hashlib
import hmac
import threading
import time
from collections import OrderedDict

KEYSET_COLUMN = "_airbyte_encrypted_keyset"
MAX_KEYSET_BYTES = 64 * 1024

def keyset_aad(profile_id):
    return ("io.airbyte.destination-secure-postgres/keyset/v1:" + profile_id).encode("utf-8")

import tink
from tink import aead

from .codec import decode
from .compression import decompress
from .envelope import EncryptionContext, EnvelopeCodec, EnvelopeError
from .kms import classify_key_access_error


class FieldDecryptionError(ValueError):
    def __init__(self, code="CRYPTO_FAILURE"):
        self.code = code
        super().__init__(f"Field decryption failed ({code})")


class KeyAccessError(FieldDecryptionError):
    """A key-provider operation failed; its status is safe, its raw cause is discarded."""


class FieldOperationError(FieldDecryptionError):
    """An unexpected reader operation failed; callers must not assume bad row data."""


class BoundedKmsClient:
    """Explicit 10s operation budget, 3 attempts, <=3s RPCs; no nested SDK retry."""
    def __init__(self, client, clock=time.monotonic, sleep=time.sleep):
        self.client = client
        self.clock = clock
        self.sleep = sleep

    def _call(self, operation, request):
        from google.api_core import exceptions
        transient = (exceptions.ServiceUnavailable, exceptions.ResourceExhausted, exceptions.DeadlineExceeded)
        deadline = self.clock() + 10.0
        for attempt in range(3):
            remaining = deadline - self.clock()
            if remaining <= 0:
                raise exceptions.DeadlineExceeded("KMS operation deadline exceeded")
            try:
                return operation(request=request, retry=None, timeout=min(3.0, remaining))
            except transient:
                if attempt == 2:
                    raise
                remaining = deadline - self.clock()
                if remaining <= 0:
                    raise exceptions.DeadlineExceeded("KMS operation deadline exceeded") from None
                self.sleep(min(0.2 * (2 ** attempt), remaining))

    def encrypt(self, request):
        return self._call(self.client.encrypt, request)

    def decrypt(self, request):
        return self._call(self.client.decrypt, request)


class GcpRemoteKek:
    """Owns the official client; ADC/WIF is resolved only on explicit construction."""
    def __init__(self):
        from google.cloud import kms_v1
        from tink.integration import gcpkms
        self._client = kms_v1.KeyManagementServiceClient()
        self._kms = gcpkms.new_client(kms_v1_client=BoundedKmsClient(self._client))

    def __call__(self, profile):
        return self._kms.get_aead(profile["kms_key_uri"])

    def close(self):
        self._client.transport.close()


class TinkFieldReader:
    def __init__(self, registry, remote_factory):
        self._codec = EnvelopeCodec(registry)
        self._profiles = copy.deepcopy(registry["profiles"])
        self._remote_factory = remote_factory
        self._aeads = OrderedDict()
        self._cache_capacity = 64
        self._cache_ttl = 300.0
        self._lock = threading.Lock()
        aead.register()

    def _aead(self, profile_id, encrypted_keyset, digest):
        if type(encrypted_keyset) is not bytes or not 0 < len(encrypted_keyset) <= MAX_KEYSET_BYTES:
            raise FieldDecryptionError()
        if not hmac.compare_digest(hashlib.sha256(encrypted_keyset).digest(), digest):
            raise FieldDecryptionError()
        cache_key = (profile_id, encrypted_keyset)
        with self._lock:
            now = time.monotonic()
            for key, (expires, _) in list(self._aeads.items()):
                if expires <= now:
                    del self._aeads[key]
            if cache_key in self._aeads:
                self._aeads.move_to_end(cache_key)
                return self._aeads[cache_key][1]
            try:
                remote = self._remote_factory(copy.deepcopy(self._profiles[profile_id]))
                handle = tink.proto_keyset_format.parse_encrypted(encrypted_keyset, remote, keyset_aad(profile_id))
            except Exception as error:
                raise KeyAccessError(classify_key_access_error(error)) from None
            primitive = handle.primitive(aead.Aead)
            self._aeads[cache_key] = (now + self._cache_ttl, primitive)
            while len(self._aeads) > self._cache_capacity:
                self._aeads.popitem(last=False)
            return primitive

    def close(self):
        with self._lock:
            self._aeads.clear()

    def decrypt(self, envelope, context, expected_type=None, encrypted_keyset=None):
        parsed = self._codec.decode(envelope, context) # Validate allowlist/context before provider calls.
        return self._decrypt_parsed(parsed, context, expected_type, encrypted_keyset)

    def decrypt_json_node(self, value, context, expected_type=None, encrypted_keyset=None):
        """Decrypt one configured JSON node; the caller supplies its trusted concrete pointer."""
        if not isinstance(context, EncryptionContext) or context.concrete_path is None:
            raise EnvelopeError()
        parsed = self._codec.decode_json_node(value, context)
        return self._decrypt_parsed(parsed, context, expected_type, encrypted_keyset)

    def _decrypt_parsed(self, parsed, context, expected_type, encrypted_keyset):
        aad = self._codec.associated_data(parsed.header, context)
        primitive = self._aead(parsed.header.profile_id, encrypted_keyset, parsed.header.keyset_sha256)
        try:
            payload = primitive.decrypt(parsed.tink_ciphertext, aad)
        except (tink.TinkError, ValueError):
            raise FieldDecryptionError() from None
        except Exception:
            raise FieldOperationError() from None
        # Typed decode is reached only after successful AEAD authentication.
        return decode(decompress(payload), expected_type)
