"""Versioned S3 file reader. No ADC/network at import or construction time.

Only the body is a Tink stream; the bounded header carries the encrypted keyset.
The caller supplies trusted dataset/file identities and an explicit profile allowlist.
"""
from __future__ import annotations
import argparse
import base64
import copy
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import struct
import tempfile
import threading
import time
from collections import OrderedDict
import tink
from tink import streaming_aead, proto_keyset_format

from . import kms

MAGIC = b"ABS3FI\r\n"
ALGORITHM = "AES128_GCM_HKDF_1MB"
MAX_HEADER = 96 * 1024
MAX_KEYSET = 64 * 1024
ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,127}\Z", re.ASCII)
UUID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\Z", re.ASCII)
_FIELDS = frozenset(("format_version", "aad_version", "profile_id", "streaming_algorithm", "keyset_format", "encrypted_keyset", "keyset_sha256", "dataset_id", "file_id", "original_size"))

class FileDecryptionError(ValueError):
    def __init__(self):
        super().__init__("S3 file decryption failed; verify format, trusted context and key access")

def _require(value):
    if not value:
        raise FileDecryptionError()

def _length(value: bytes):
    return struct.pack(">I", len(value)) + value

def keyset_aad(profile_id):
    return _length(b"io.airbyte.destination-s3-encrypted/keyset") + struct.pack(">I", 1) + _length(profile_id.encode("utf-8"))

def file_aad(header_bytes, dataset_id, file_id):
    return (_length(b"io.airbyte.destination-s3-encrypted/file") + struct.pack(">I", 1) + _length(MAGIC)
            + _length(hashlib.sha256(header_bytes).digest()) + _length(dataset_id.encode("utf-8")) + _length(file_id.encode("utf-8")))

def _json(raw):
    def pairs(items):
        obj = {}
        for key, value in items:
            _require(key not in obj)
            obj[key] = value
        return obj
    def invalid(_):
        raise FileDecryptionError()
    return json.loads(raw.decode("utf-8", errors="strict"), object_pairs_hook=pairs, parse_constant=invalid)

def _read_exact(source, size):
    result = bytearray()
    while len(result) < size:
        part = source.read(size-len(result))
        _require(part)
        result.extend(part)
    return bytes(result)

def read_header(source):
    """Parsing does not authenticate the header; call decrypt_to_file to verify."""
    try:
        _require(_read_exact(source, 8) == MAGIC)
        size, = struct.unpack(">I", _read_exact(source, 4))
        _require(0 < size <= MAX_HEADER)
        raw = _read_exact(source, size)
        header = _json(raw)
        _require(type(header) is dict and set(header) == _FIELDS)
        _require(type(header["format_version"]) is int and header["format_version"] == 1)
        _require(type(header["aad_version"]) is int and header["aad_version"] == 1)
        _require(type(header["original_size"]) is int and 0 <= header["original_size"] < 2**63)
        _require(all(type(header[k]) is str for k in _FIELDS - {"format_version", "aad_version", "original_size"}))
        _require(header["streaming_algorithm"] == ALGORITHM and header["keyset_format"] == "tink-encrypted-keyset-proto-v1")
        _require(ID.fullmatch(header["profile_id"]) and ID.fullmatch(header["dataset_id"]) and UUID.fullmatch(header["file_id"]))
        encoded = header["encrypted_keyset"]
        _require(len(encoded) <= ((MAX_KEYSET+2)//3)*4)
        wrapped = base64.b64decode(encoded, validate=True)
        _require(0 < len(wrapped) <= MAX_KEYSET and base64.b64encode(wrapped).decode("ascii") == encoded)
        _require(hmac.compare_digest(hashlib.sha256(wrapped).hexdigest(), header["keyset_sha256"]))
        return header, raw, wrapped
    except Exception:
        raise FileDecryptionError() from None

def _validate_handle(handle):
    # Inspect only in RAM: a permitted KMS key must still contain the approved parameters.
    from tink import _secret_key_access
    from tink.proto import tink_pb2, aes_gcm_hkdf_streaming_pb2
    template = streaming_aead.streaming_aead_key_templates.AES128_GCM_HKDF_1MB
    key_format = aes_gcm_hkdf_streaming_pb2.AesGcmHkdfStreamingKeyFormat.FromString(template.value)
    serialized = proto_keyset_format.serialize(handle, _secret_key_access.TOKEN)
    keyset = tink_pb2.Keyset.FromString(serialized)
    _require(len(keyset.key) == 1)
    item = keyset.key[0]
    _require(item.key_id == keyset.primary_key_id and item.status == tink_pb2.ENABLED and item.output_prefix_type == template.output_prefix_type)
    _require(item.key_data.type_url == template.type_url and item.key_data.key_material_type == tink_pb2.KeyData.SYMMETRIC)
    key = aes_gcm_hkdf_streaming_pb2.AesGcmHkdfStreamingKey.FromString(item.key_data.value)
    _require(key.version == 0 and key.params == key_format.params and len(key.key_value) == key_format.key_size)

class StreamingFileReader:
    def __init__(self, registry, remote_factory, allowed_profile_ids):
        try:
            self._registry = copy.deepcopy(registry)
            _require(set(registry) == {"version", "profiles"} and type(registry["version"]) is int and registry["version"] == 1)
            _require(type(registry["profiles"]) is dict and bool(registry["profiles"]))
            for name, profile in registry["profiles"].items():
                _require(type(name) is str and ID.fullmatch(name))
                _require(set(profile) == {"provider", "kms_key_uri", "streaming_algorithm", "file_format_version"})
                _require(kms.is_supported_provider(profile["provider"]) and profile["streaming_algorithm"] == ALGORITHM and type(profile["file_format_version"]) is int and profile["file_format_version"] == 1)
                _require(kms.is_valid_key_uri(profile["provider"], profile["kms_key_uri"]))
            self._allowed = frozenset(allowed_profile_ids)
            _require(bool(self._allowed) and self._allowed <= registry["profiles"].keys())
        except Exception:
            raise FileDecryptionError() from None
        self._remote_factory = remote_factory
        self._cache = OrderedDict()
        self._lock = threading.Lock()
        streaming_aead.register()

    def _primitive(self, profile, wrapped):
        key = (profile, wrapped)
        with self._lock:
            now = time.monotonic()
            for old, (expiry, _) in list(self._cache.items()):
                if expiry <= now:
                    del self._cache[old]
            if key not in self._cache:
                remote = self._remote_factory(copy.deepcopy(self._registry["profiles"][profile]))
                handle = proto_keyset_format.parse_encrypted(wrapped, remote, keyset_aad(profile))
                _validate_handle(handle)
                self._cache[key] = (now+300, handle.primitive(streaming_aead.StreamingAead))
            self._cache.move_to_end(key)
            while len(self._cache) > 64:
                self._cache.popitem(last=False)
            return self._cache[key][1]

    def decrypt_to_file(self, source_path, output_path, *, expected_dataset_id, expected_file_id, s3_metadata=None):
        temporary = None
        try:
            _require(type(expected_dataset_id) is str and ID.fullmatch(expected_dataset_id))
            _require(type(expected_file_id) is str and UUID.fullmatch(expected_file_id))
            output_path = Path(output_path)
            _require(not output_path.exists() and not output_path.is_symlink())
            with open(source_path, "rb") as source:
                header, raw, wrapped = read_header(source)
                _require(header["dataset_id"] == expected_dataset_id and header["file_id"] == expected_file_id and header["profile_id"] in self._allowed)
                _require(os.fstat(source.fileno()).st_size > source.tell())
                if s3_metadata is not None:
                    _require(isinstance(s3_metadata, dict) and all(type(k) is str and type(v) is str for k,v in s3_metadata.items()))
                    metadata = {k.lower(): v for k,v in s3_metadata.items()}
                    _require(len(metadata) == len(s3_metadata))
                    expected = {"airbyte-encryption-format": "tink-streaming-file-v1", "airbyte-profile-id": header["profile_id"], "airbyte-dataset-id": header["dataset_id"], "airbyte-file-id": header["file_id"], "airbyte-keyset-sha256": header["keyset_sha256"], "airbyte-original-size": str(header["original_size"])}
                    _require(all(metadata.get(k) == v for k,v in expected.items()))
                primitive = self._primitive(header["profile_id"], wrapped)
                fd, temporary = tempfile.mkstemp(prefix=".s3-decrypt-", suffix=".partial", dir=output_path.parent)
                count = 0
                with os.fdopen(fd, "wb") as target:
                    with primitive.new_decrypting_stream(source, file_aad(raw, expected_dataset_id, expected_file_id)) as plain:
                        while True:
                            data = plain.read(64*1024)
                            if not data:
                                break
                            count += len(data)
                            _require(count <= header["original_size"])
                            target.write(data)
                    _require(count == header["original_size"])
                    target.flush()
                    os.fsync(target.fileno())
                # Atomic no-clobber publication, on the same filesystem as the output.
                os.link(temporary, output_path)
                os.unlink(temporary)
                temporary = None
                return count
        except Exception:
            raise FileDecryptionError() from None
        finally:
            if temporary is not None:
                try:
                    os.unlink(temporary)
                except FileNotFoundError:
                    pass

    def close(self):
        with self._lock:
            self._cache.clear()

def main():
    parser = argparse.ArgumentParser(description="Decrypt an encrypted Airbyte S3 file")
    for name in ("profiles", "profile-id", "dataset-id", "file-id", "input", "output"):
        parser.add_argument("--"+name, required=True)
    args = parser.parse_args()
    remote = kms.RemoteKek()
    factory = remote
    reader = None
    try:
        with open(args.profiles, "rb") as profiles:
            raw = profiles.read(1024*1024+1)
            _require(len(raw) <= 1024*1024)
            registry = _json(raw)
        reader = StreamingFileReader(registry, factory, [args.profile_id])
        size = reader.decrypt_to_file(args.input, args.output, expected_dataset_id=args.dataset_id, expected_file_id=args.file_id)
        print(json.dumps({"decrypted_bytes": size}))
    except Exception:
        parser.exit(1, "S3 file decryption failed\n")
    finally:
        if reader is not None:
            reader.close()
        remote.close()

if __name__ == "__main__":
    main()
