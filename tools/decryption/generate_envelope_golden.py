"""Regenerate reviewed P3 wire vectors; ciphertext is synthetic, not a KMS result."""
import copy
import json
from dataclasses import asdict, replace
from pathlib import Path

from airbyte_secure_codec.envelope import EncryptionContext, EnvelopeCodec, EnvelopeHeader

ROOT = Path(__file__).resolve().parents[2]
CONNECTOR = ROOT / "airbyte-integrations/connectors/destination-secure-postgres"
registry = json.loads((CONNECTOR / "examples/profiles-v1.json").read_text())
registry["profiles"]["gcp-pii-profile-v2"] = copy.deepcopy(registry["profiles"]["gcp-pii-profile-v1"])
registry["profiles"]["gcp-pii-profile-v2"]["kms_key_uri"] += "-v2"
codec = EnvelopeCodec(registry)
header = EnvelopeHeader("gcp-pii-profile-v1", "users-v1", "email-v1")
context = EncryptionContext("reports-poc-v1", "users-v1", "email-v1", "00000000-0000-4000-8000-000000000001")
cases = [
    ("email", header, context),
    ("second-string-column", replace(header, field_id="phone-v1"), replace(context, field_id="phone-v1")),
    ("second-row", header, replace(context, raw_id="00000000-0000-4000-8000-000000000002")),
    ("second-stream", replace(header, stream_id="contacts-v1"), replace(context, stream_id="contacts-v1")),
    ("unicode-escaped-path", header, replace(context, concrete_path="/hồ~1sơ/a~0b")),
    ("array-zero", header, replace(context, concrete_path="/contacts/0/email")),
    ("array-one", header, replace(context, concrete_path="/contacts/1/email")),
    ("empty-object-key", header, replace(context, concrete_path="/")),
    ("second-profile", replace(header, profile_id="gcp-pii-profile-v2"), context),
]
vectors = []
for name, selected_header, selected_context in cases:
    ciphertext = bytes.fromhex("0001027f80feff")
    vectors.append({
        "name": name, "header": {k:v for k,v in asdict(selected_header).items() if k != "keyset_sha256"}, "context": asdict(selected_context),
        "ciphertext_hex": ciphertext.hex(),
        "aad_hex": codec.associated_data(selected_header, selected_context).hex(),
        "envelope_hex": codec.encode(selected_header, ciphertext, selected_context).hex(),
        "json_node": codec.encode_json_node(selected_header, ciphertext, selected_context),
    })
target = CONNECTOR / "src/test/resources/encryption/envelope-v1.json"
target.write_text(json.dumps({"registry": registry, "vectors": vectors}, ensure_ascii=False, indent=2) + "\n")
print(f"Wrote {len(vectors)} synthetic envelope/AAD vectors")
