"""Regenerate reviewed codec-v1 fixtures. Does not contain KMS keys or real PII."""
import base64
import json
from decimal import Decimal
from pathlib import Path

from airbyte_secure_codec import encode

vectors = [
    ("string-email", "string", "alice@example.test"),
    ("string-phone", "string", "0912345678"),
    ("string-number", "string", "35"),
    ("empty-string", "string", ""),
    ("unicode-nul", "string", "Hà Nội 🌏\u0000끝"),
    ("int", "integer", "35"), ("zero", "integer", "0"), ("negative", "integer", "-35"),
    ("int-min", "integer", str(-(2**31))), ("int-max", "integer", str(2**31 - 1)),
    ("long", "integer", str(2**31)), ("long-min", "integer", str(-(2**63))),
    ("long-max", "integer", str(2**63 - 1)), ("big-integer", "integer", str(2**100)),
    ("false", "boolean", False), ("true", "boolean", True), ("null", "string", None),
    ("decimal", "decimal", "12345678901234567890.1234567890"),
    ("decimal-scale", "decimal", "1250.50"), ("decimal-exponent", "decimal", "1E+30"),
    ("date", "date", "2026-11-09"),
    ("timestamp-offset", "timestamp_tz", "2026-11-09T12:30:00.123456+07:00"),
    ("timestamp-utc", "timestamp_tz", "2026-11-09T05:30:00.000000+00:00"),
    ("timestamp-local", "timestamp_local", "2026-11-09T12:30:00.123456"),
    ("time-local", "time_local", "12:30:00.123456"),
    ("time-offset", "time_tz", "12:30:00.123456+07:00"),
    ("json-object", "json", '{"age":35,"code":"35","active":true,"nil":null,"nested":[{"n":12345678901234567890.1234567890}],"nul":"\\u0000"}'),
    ("json-array", "json", '[1,"1",false,null,{"city":"Hà Nội"}]'),
    ("binary", "binary", base64.b64encode(bytes(range(256))).decode()),
    ("empty-binary", "binary", ""),
]
output = []
for name, kind, value in vectors:
    typed = int(value) if kind == "integer" else Decimal(value) if kind == "decimal" else base64.b64decode(value) if kind == "binary" else value
    output.append({"name": name, "type": kind, "value": value,
                   "protobuf_base64": base64.b64encode(encode(typed, kind)).decode()})
path = Path(__file__).resolve().parents[2] / "airbyte-integrations/connectors/destination-secure-postgres/src/test/resources/encryption/golden-v1.json"
path.parent.mkdir(parents=True, exist_ok=True)
path.write_text(json.dumps(output, ensure_ascii=False, indent=2) + "\n")
print(f"Wrote {len(output)} codec vectors: {path}")
