"""Keyset framing and AAD v2. Parsed headers are untrusted until AEAD decrypt succeeds."""

import base64
import binascii
import re
import struct
from dataclasses import dataclass
from types import MappingProxyType

from google.protobuf.message import DecodeError

from . import kms
from .stored_encrypted_field_pb2 import StoredEncryptedField

MAGIC = b"ABSEPG\r\n"
JSON_PREFIX = "enc:v2:"
MAX_CIPHERTEXT_BYTES = 17 * 1024 * 1024
MAX_ENVELOPE_BYTES = MAX_CIPHERTEXT_BYTES + 1024
_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,127}", re.ASCII)
_RAW_ID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", re.ASCII)


class EnvelopeError(ValueError):
    def __init__(self):
        super().__init__("Invalid or unsupported encrypted envelope or context")


def _checked(operation):
    def wrapped(*args, **kwargs):
        try:
            return operation(*args, **kwargs)
        except (ValueError, TypeError, AttributeError, KeyError, OverflowError, DecodeError, binascii.Error):
            raise EnvelopeError() from None
    return wrapped


def _require(condition):
    if not condition:
        raise EnvelopeError()


def _identifier(value):
    return isinstance(value, str) and _ID.fullmatch(value) is not None


def _u32(value):
    return struct.pack(">I", value)


def _blob(value):
    return _u32(len(value)) + value


def _text(value):
    return _blob(value.encode("utf-8", errors="strict"))


@dataclass(frozen=True)
class EnvelopeHeader:
    profile_id: str
    stream_id: str
    field_id: str
    envelope_version: int = 2
    payload_version: int = 1
    aad_version: int = 2
    keyset_sha256: bytes = bytes(32)


@dataclass(frozen=True)
class EncryptionContext:
    dataset_id: str
    stream_id: str
    field_id: str
    raw_id: str
    concrete_path: str | None = None


@dataclass(frozen=True)
class ParsedEncryptedField:
    header: EnvelopeHeader
    tink_ciphertext: bytes


class EnvelopeCodec:
    @_checked
    def __init__(self, registry):
        _require(set(registry) == {"version", "profiles"})
        _require(type(registry["version"]) is int and registry["version"] == 1)
        profiles = registry["profiles"]
        _require(isinstance(profiles, dict) and bool(profiles))
        versions = {}
        for name, profile in profiles.items():
            _require(_identifier(name))
            _require(set(profile) == {"provider", "kms_key_uri", "dek_algorithm", "payload_version"})
            _require(kms.is_supported_provider(profile["provider"]) and profile["dek_algorithm"] == "AES-256-GCM")
            _require(kms.is_valid_key_uri(profile["provider"], profile["kms_key_uri"]))
            _require(type(profile["payload_version"]) is int and profile["payload_version"] == 1)
            versions[name] = profile["payload_version"]
        self._profiles = MappingProxyType(versions)

    def _validate(self, header, context):
        _require(isinstance(header, EnvelopeHeader) and isinstance(context, EncryptionContext))
        _require(all(type(v) is int for v in (header.envelope_version, header.payload_version, header.aad_version)))
        _require(header.envelope_version == 2 and header.payload_version == 1 and header.aad_version == 2)
        _require(type(header.keyset_sha256) is bytes and len(header.keyset_sha256) == 32)
        _require(all(_identifier(v) for v in (header.profile_id, header.stream_id, header.field_id, context.dataset_id)))
        _require(self._profiles.get(header.profile_id) == header.payload_version)
        _require(header.stream_id == context.stream_id and header.field_id == context.field_id)
        _require(isinstance(context.raw_id, str) and _RAW_ID.fullmatch(context.raw_id) is not None)
        path = context.concrete_path
        if path is not None:
            _require(isinstance(path, str) and path.startswith("/") and len(path.encode("utf-8")) <= 2048)
            tokens = path[1:].split("/")
            _require(len(tokens) <= 32)
            for token in tokens:
                _require(re.search(r"~(?![01])", token) is None)
                token = token.replace("~1", "/").replace("~0", "~")
                _require(token != "*" and "\x00" not in token)

    @_checked
    def associated_data(self, header, context):
        self._validate(header, context)
        return b"".join([
            _text("io.airbyte.destination-secure-postgres/field"),
            _u32(header.aad_version), _blob(MAGIC), _u32(header.envelope_version),
            _text(header.profile_id), _u32(header.payload_version),
            _blob(header.keyset_sha256),
            _text(context.dataset_id), _text(header.stream_id), _text(header.field_id),
            _text("airbyte_raw_id"), _text(context.raw_id),
            _u32(0 if context.concrete_path is None else 1),
            b"" if context.concrete_path is None else _text(context.concrete_path),
        ])

    @_checked
    def encode(self, header, ciphertext, context):
        self._validate(header, context)
        _require(type(ciphertext) is bytes and 0 < len(ciphertext) <= MAX_CIPHERTEXT_BYTES)
        body = StoredEncryptedField(
            envelope_version=header.envelope_version, profile_id=header.profile_id,
            payload_version=header.payload_version, aad_version=header.aad_version,
            stream_id=header.stream_id, field_id=header.field_id,
            tink_ciphertext=ciphertext, keyset_sha256=header.keyset_sha256,
        ).SerializeToString(deterministic=True)
        _require(len(body) + 12 <= MAX_ENVELOPE_BYTES)
        return MAGIC + _u32(len(body)) + body

    @_checked
    def decode(self, envelope, context):
        _require(type(envelope) is bytes and 12 < len(envelope) <= MAX_ENVELOPE_BYTES)
        _require(envelope[:8] == MAGIC and struct.unpack(">I", envelope[8:12])[0] == len(envelope) - 12)
        body = envelope[12:]
        message = StoredEncryptedField.FromString(body)
        clean = StoredEncryptedField()
        clean.CopyFrom(message)
        clean.DiscardUnknownFields()
        _require(clean.SerializeToString(deterministic=True) == body)
        header = EnvelopeHeader(message.profile_id, message.stream_id, message.field_id,
                                message.envelope_version, message.payload_version, message.aad_version, message.keyset_sha256)
        self._validate(header, context)
        _require(0 < len(message.tink_ciphertext) <= MAX_CIPHERTEXT_BYTES)
        return ParsedEncryptedField(header, message.tink_ciphertext)

    @_checked
    def encode_json_node(self, header, ciphertext, context):
        return JSON_PREFIX + base64.b64encode(self.encode(header, ciphertext, context)).decode("ascii")

    @_checked
    def decode_json_node(self, value, context):
        _require(isinstance(value, str) and value.startswith(JSON_PREFIX))
        _require(len(value) <= len(JSON_PREFIX) + ((MAX_ENVELOPE_BYTES + 2) // 3) * 4)
        encoded = value[len(JSON_PREFIX):]
        raw = base64.b64decode(encoded, validate=True)
        _require(base64.b64encode(raw).decode("ascii") == encoded)
        return self.decode(raw, context)
