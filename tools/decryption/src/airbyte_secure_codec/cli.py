"""Stream exported rows through a configured reader; publish a private result file atomically."""
import argparse
import base64
import os
import sys
import tempfile
from datetime import date, datetime, time
from pathlib import Path

from .codec import _json_text
from .kms import RemoteKek
from .reader import MAX_ROW_BYTES, RowDecryptor, strict_document


def _output_value(value):
    if isinstance(value, bytes):
        return base64.b64encode(value).decode("ascii")
    if isinstance(value, (date, datetime, time)):
        return value.isoformat()
    if isinstance(value, list):
        return [_output_value(item) for item in value]
    if isinstance(value, dict):
        return {key: _output_value(item) for key, item in value.items()}
    return value


def _artifact(path):
    with Path(path).open("rb") as handle:
        return strict_document(handle.read(1024 * 1024 + 1), 1024 * 1024)


def run(argv=None, *, remote_factory=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--registry", required=True)
    parser.add_argument("--mapping", required=True)
    parser.add_argument("--input", required=True, help="JSONL export; BYTEA encoded as declared in mapping")
    parser.add_argument("--output", required=True, help="New plaintext JSONL file; must not already exist")
    args = parser.parse_args(argv)
    temporary, remote, published = None, None, False

    def provider(profile):
        nonlocal remote
        if remote_factory is not None:
            return remote_factory(profile)
        if remote is None:
            remote = RemoteKek()
        return remote(profile)

    try:
        reader = RowDecryptor(_artifact(args.registry), _artifact(args.mapping), provider)
        output = Path(args.output)
        if os.path.lexists(output):
            raise ValueError()
        descriptor, temporary = tempfile.mkstemp(prefix=".airbyte-decrypt-", dir=output.parent)
        count = 0
        with os.fdopen(descriptor, "wb") as destination, Path(args.input).open("rb") as source:
            while True:
                line = source.readline(MAX_ROW_BYTES + 1)
                if not line:
                    break
                if len(line) > MAX_ROW_BYTES:
                    raise ValueError()
                if not line.strip():
                    continue
                row = strict_document(line)
                cells = reader.decrypt_row(row)
                result = {"_airbyte_raw_id": row[reader.mapping.raw_id_column], "fields": {
                    field_id: {"type": cell.type, "present": cell.present, "value": _output_value(cell.value)}
                    for field_id, cell in cells.items()
                }}
                data = (_json_text(result) + "\n").encode("utf-8")
                if len(data) > MAX_ROW_BYTES:
                    raise ValueError()
                destination.write(data)
                count += 1
            destination.flush()
            os.fsync(destination.fileno())
        # Same directory/filesystem, no overwrite even if another process creates the target.
        os.link(temporary, output)
        published = True
        os.unlink(temporary)
        temporary = None
        print(f"Decrypted {count} rows; result file created; no plaintext logged")
        return 0
    except Exception:
        message = ("Result published, but final cleanup failed" if published else
                   "Decryption failed; no result published by this run; verify inputs, mapping and key access")
        print(message, file=sys.stderr)
        return 1
    finally:
        if temporary is not None:
            try:
                os.unlink(temporary)
            except OSError:
                print("Temporary result cleanup failed", file=sys.stderr)
        if remote is not None:
            try:
                remote.close()
            except Exception:
                print("KMS client cleanup failed", file=sys.stderr)


def main():
    return run()
