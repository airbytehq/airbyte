"""Generate LOCAL Tink ciphertext vectors with a PUBLIC test KEK; no GCP calls."""
import base64
import json
import sys
from dataclasses import asdict
from pathlib import Path

import tink
import hashlib
from tink import aead
from airbyte_secure_codec.crypto import keyset_aad
from airbyte_secure_codec.compression import compress
from airbyte_secure_codec.envelope import EnvelopeCodec, EnvelopeHeader, EncryptionContext

sys.path.insert(0, str(Path(__file__).resolve().parent / "tests"))
from fake_kms import FakeKek  # noqa: E402; deliberately outside the deployed package

root = Path(__file__).resolve().parents[2] / "airbyte-integrations/connectors/destination-secure-postgres"
registry = json.loads((root / "src/test/resources/encryption/envelope-v1.json").read_text())["registry"]
inputs = json.loads((root / "src/test/resources/encryption/golden-v1.json").read_text())
aead.register()
handle = tink.new_keyset_handle(aead.aead_key_templates.AES256_GCM)
encrypted_keyset = tink.proto_keyset_format.serialize_encrypted(handle, FakeKek(), keyset_aad("gcp-pii-profile-v1"))
primitive = handle.primitive(aead.Aead)
codec = EnvelopeCodec(registry)
vectors = []
for i, source in enumerate(inputs):
    header = EnvelopeHeader("gcp-pii-profile-v1", "users-v1", "field-" + source["name"], keyset_sha256=hashlib.sha256(encrypted_keyset).digest())
    context = EncryptionContext("reports-poc-v1", "users-v1", header.field_id, f"00000000-0000-4000-8000-{i+1:012x}")
    payload = base64.b64decode(source["protobuf_base64"])
    ciphertext = primitive.encrypt(compress(payload), codec.associated_data(header, context))
    vectors.append({"name": source["name"], "type": source["type"], "context": asdict(context),
                    "encrypted_keyset_base64": base64.b64encode(encrypted_keyset).decode(),
                    "envelope_base64": base64.b64encode(codec.encode(header, ciphertext, context)).decode()})
target = root / "src/test/resources/encryption/tink-local-v1.json"
target.write_text(json.dumps({"test_only": True, "registry": registry, "vectors": vectors}, indent=2) + "\n")
print(f"Wrote {len(vectors)} LOCAL Tink interoperability vectors with a PUBLIC test-only KEK")
