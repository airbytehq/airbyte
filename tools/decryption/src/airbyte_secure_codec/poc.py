"""Verify the fixed synthetic Kotlin GCP PoC artifact. Does not print plaintext."""
import argparse
import base64
import json
import sys
from decimal import Decimal
from pathlib import Path

from google.api_core import exceptions
from .codec import encode
from .crypto import BoundedKmsClient, GcpRemoteKek, TinkFieldReader
from .envelope import EncryptionContext, EnvelopeCodec


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--registry", required=True)
    parser.add_argument("--input", required=True)
    parser.add_argument("--probe-reader", action="store_true")
    args = parser.parse_args()
    remote = None
    try:
        registry_path, input_path = Path(args.registry), Path(args.input)
        if registry_path.stat().st_size > 1024 * 1024 or input_path.stat().st_size > 1024 * 1024:
            raise ValueError("PoC file size exceeded")
        registry = json.loads(registry_path.read_text())
        codec = EnvelopeCodec(registry) # Validate before opening ADC/client.
        artifact = json.loads(input_path.read_text())
        if artifact.get("format_version") != 1 or artifact.get("synthetic_gcp_poc") is not True:
            raise ValueError("Expected synthetic PoC artifact")
        expected = {
            "email": ("string", "alice@example.test"), "phone": ("string", "0912345678"),
            "age": ("integer", 35), "amount": ("decimal", Decimal("1250.50")),
            "profile": ("json", '{"age":35,"code":"35","active":true,"nested":[{"n":12345678901234567890.1234567890}],"nil":null}'),
        }
        if len(artifact["vectors"]) != 5 or {v["name"] for v in artifact["vectors"]} != set(expected):
            raise ValueError("Expected five synthetic fields")
        remote = GcpRemoteKek()
        reader = TinkFieldReader(registry, remote)
        profiles = set()
        for vector in artifact["vectors"]:
            kind, value = expected[vector["name"]]
            context = EncryptionContext(**vector["context"])
            if (context.dataset_id, context.stream_id, context.field_id, context.concrete_path) != (
                    "gcp-poc-v1", "users-v1", "poc-" + vector["name"] + "-v1", None):
                raise ValueError("Unexpected PoC context")
            if vector["type"] != kind:
                raise ValueError("Unexpected logical type")
            envelope = base64.b64decode(vector["envelope_base64"], validate=True)
            parsed = codec.decode(envelope, context)
            profiles.add(parsed.header.profile_id)
            result = reader.decrypt(envelope, context, kind, base64.b64decode(vector["encrypted_keyset_base64"], validate=True))
            if encode(result.value, kind) != encode(value, kind):
                raise ValueError("PoC value mismatch")
        if args.probe_reader:
            bounded = BoundedKmsClient(remote._client)
            for profile_id in profiles:
                try:
                    bounded.encrypt({"name": registry["profiles"][profile_id]["kms_key_uri"].removeprefix("gcp-kms://"),
                                     "plaintext": bytes(range(32))})
                except exceptions.PermissionDenied:
                    continue
                raise ValueError("Reader unexpectedly has encrypt permission")
        print("GCP PoC verified 5 typed fields; no plaintext logged")
        if args.probe_reader:
            print("reader_decrypt=PASS reader_encrypt=PERMISSION_DENIED")
        return 0
    except Exception:
        print("GCP PoC verification failed; check registry, context, ADC, IAM and network", file=sys.stderr)
        return 1
    finally:
        if remote is not None:
            try:
                remote.close()
            except Exception:
                print("GCP PoC client cleanup failed", file=sys.stderr)


if __name__ == "__main__":
    raise SystemExit(main())
