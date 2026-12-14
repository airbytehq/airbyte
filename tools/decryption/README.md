# Secure codec and decryption tools

`airbyte-secure-codec` is the Python reader for
[Secure Postgres](../../airbyte-integrations/connectors/destination-secure-postgres/README.md)
and [S3 Encrypted](../../airbyte-integrations/connectors/destination-s3-encrypted/README.md).
It supplies typed Protobuf codecs, authenticated row/file readers and local-file
CLIs. Source Attachment uses the row reader to resolve encrypted metadata.

Imports and reader construction do not discover credentials or open KMS clients.
`RemoteKek` opens the selected provider lazily when a validated value needs a
keyset unwrap. SQL queries, trusted mappings, exported ciphertext, S3 downloads,
identity selection and access control belong to the calling application.

## Current formats

| Layer | Contract |
|---|---|
| Postgres writer encryption configuration | Version 2 |
| Field profile registry | Version 1, `dek_algorithm: AES-256-GCM`, `payload_version: 1` |
| Stored field envelope / AAD | Version 2; binary `ABSEPG\r\n` frame or `enc:v2:` JSON string |
| Field plaintext before AEAD | gzip-compressed typed Protobuf, payload version 1 |
| Reader mapping | Version 1 for concrete typed paths; version 2 adds array wildcards and `type: auto` |
| File profile registry | Version 1, `streaming_algorithm: AES128_GCM_HKDF_1MB`, `file_format_version: 1` |
| Encrypted file container / AAD | Version 1, `ABS3FI\r\n` frame |

These version numbers are independent. A v1 reader mapping can read current v2
field envelopes; it is not a request to accept envelope v1. Old v1 envelopes and
pre-gzip field payloads are unsupported. Field and file registries use different
schemas; do not merge them into one registry.

The [Postgres design](../../airbyte-integrations/connectors/destination-secure-postgres/DESIGN.md)
and [file design](../../airbyte-integrations/connectors/destination-s3-encrypted/DESIGN.md)
define framing, context binding, storage and recovery expectations.

## Provider configuration

`airbyte_secure_codec.kms.RemoteKek` implements `remote(profile) -> Aead` for
`gcp-kms` and `openbao-transit`. Reader registries may mix providers under distinct
profile IDs; writer registries require a single provider. Keep each historical
profile ID bound to its original provider/key URI.

For GCP, configure Application Default Credentials in the reader workload, using
its own permitted identity. `GOOGLE_APPLICATION_CREDENTIALS` may point to a mounted
ADC configuration; credentials and private keys do not belong in mappings or
profile registries. `GcpRemoteKek` remains available for explicitly GCP-only callers.

### OpenBao Transit profiles

Use `provider: openbao-transit` with a URI such as
`openbao://example-transit/keys/example-key`, and set `AIRBYTE_OPENBAO_ADDR` to an
HTTPS authenticated Proxy address. The reader sends no token or AppRole login;
the operator supplies the Proxy identity, authorization and TLS.

Development HTTP requires `AIRBYTE_OPENBAO_ALLOW_INSECURE_HTTP=true` and is accepted
only for loopback or Kubernetes service hosts (`*.svc`, `*.svc.cluster.local`).
Plain HTTP exposes unwrapped keysets on that link. Remote KEK encryption is
unavailable through the Python OpenBao reader adapter; it calls Transit decrypt.

Close both reader and `RemoteKek` when finished. The reader keeps a bounded
in-memory cache of unwrapped primitives (64 keysets, five-minute TTL); `close()`
clears references but does not promise immediate cryptographic zeroization.

## Row reader

A controlled query must fetch the selected encrypted columns plus the **same
row's** `_airbyte_raw_id` and `_airbyte_encrypted_keyset`. Never reassign identity
or infer trusted dataset/field/path values solely from an envelope header.

A minimal mapping for a whole BYTEA column is:

```json
{
  "version": 2,
  "dataset_id": "example-dataset-v1",
  "stream_id": "users-v1",
  "raw_id_column": "_airbyte_raw_id",
  "fields": [
    {
      "field_id": "email-v1",
      "column": "email",
      "storage": "bytea",
      "encoding": "postgres_hex",
      "type": "string",
      "nullable": true,
      "profile_ids": ["example-fields-v1"]
    }
  ]
}
```

BYTEA fields support `encoding: native` for DB bytes/memoryviews, `postgres_hex`
for canonical lowercase `\x...`, or canonical standard `base64` for exported
field values. The separate encrypted-keyset column accepts native bytes or
PostgreSQL hex, independently of the field encoding. PostgreSQL `row_to_json`
exports BYTEA in the latter form.

For `storage: jsonb_node`, replace `encoding` with `path` and `aad_path`. `path`
is relative to the selected SQL column; `aad_path` starts at the original source
record. For example a JSONB column `contacts`, selected email descendants use
`path: /*/email` and `aad_path: /contacts/*/email`. Version 2 supports array-only
wildcards and `type: auto`; the wildcard counts in the two paths must match.
For raw JSONB, select `_airbyte_data`; its AAD source path has no `_airbyte_data`
prefix. See [example mappings](examples/).

```python
from airbyte_secure_codec.kms import RemoteKek
from airbyte_secure_codec.reader import RowDecryptor


def decrypt_selected_fields(registry, mapping, row):
    remote = RemoteKek()
    reader = None
    try:
        reader = RowDecryptor(registry, mapping, remote)
        return reader.decrypt_row(row)
    finally:
        if reader is not None:
            reader.close()
        remote.close()
```

`decrypt_row` returns a dictionary keyed by `field_id`, whose `DecodedCell` values
carry `type`, `present` and `value`. Exact-path missing values and nulls remain
distinct. Wildcard mappings return a JSON list of concrete paths/types/values.
`decrypt_document(row)` instead returns a copied row with the selected columns
and JSON nodes reconstructed, preserving unselected content. The reader does not
automatically scan every string for encryption markers.

Failures are typed: `ReaderMappingError`, `RowDecryptionError`,
`RowKeyAccessError` (with a safe provider code), and `RowOperationError`. Callers
must distinguish bad row data from provider/system failures rather than falling
back to plaintext.

### Row CLI

From repository root, using real paths to operator-provided artifacts:

```bash
uv run --frozen --project tools/decryption python -m airbyte_secure_codec \
  --registry /work/field-profiles.json \
  --mapping /work/reader-mapping.json \
  --input /work/encrypted-rows.jsonl \
  --output /work/decrypted-rows.jsonl
```

The input contains one selected row object per JSONL line. The CLI opens no SQL
connection and constructs no query. It produces a new plaintext JSONL file with
`_airbyte_raw_id` and a `fields` object, not a reconstructed SQL table/document.
Binary values become base64 and temporal values become ISO strings. Exact
integers/decimals are emitted as JSON numbers; downstream consumers must preserve
precision, for example with `json.loads(..., parse_float=Decimal)`.

Rows/output lines are limited to 64 MiB. Publication uses a private temporary file,
flush/fsync and a same-filesystem no-overwrite link. The destination must not
already exist. Failure before publication removes temporary output where possible;
crashes or cleanup failures require operator cleanup. Store plaintext outputs
with appropriate permissions and retention.

## Encrypted file reader

Download the encrypted S3 object first; the file reader does not fetch S3 itself.
Supply a file registry, a profile allowlist and **trusted** dataset/file IDs:

```bash
uv run --frozen --project tools/decryption python -m airbyte_secure_codec.s3_streaming \
  --profiles /work/file-profiles.json \
  --profile-id example-streaming-v1 \
  --dataset-id example-files-v1 \
  --file-id 00000000-0000-4000-8000-000000000001 \
  --input /work/encrypted-file.tink \
  --output /work/plain-file.bin
```

The programmatic API is `StreamingFileReader(registry, remote_factory,
allowed_profile_ids).decrypt_to_file(source_path, output_path,
expected_dataset_id=..., expected_file_id=..., s3_metadata=None)`. It validates
framing/context and optional S3 metadata, unwraps the keyset, consumes the entire
stream and checks original size before publishing a private file without
clobbering an existing path. Close the reader and remote factory when finished.
A parsed header or a matching SHA-256 is not authentication by itself.

## Payload types and compatibility

The canonical schemas are
[`encrypted_field.proto`](../../airbyte-integrations/connectors/destination-secure-postgres/src/main/proto/encrypted_field.proto)
and [`stored_encrypted_field.proto`](../../airbyte-integrations/connectors/destination-secure-postgres/src/main/proto/stored_encrypted_field.proto).
Generated Python bindings are checked in; regenerate them rather than editing
serialized descriptors. Protobuf field numbers must not be repurposed.

Payloads support strings, arbitrary-size integers, exact Decimal, booleans, dates,
local/offset timestamps and times, object/array JSON, binary and explicit null.
No type inference is performed from numeric/date-looking strings. Use `Decimal`
for exact decimals; JSON floats are rejected by precision-preserving helpers.
The payload limit is 16 MiB, integer limit 4,096 digits, and temporal precision
microseconds. Original JSON whitespace/key order and original temporal formatting
are not preserved contracts. Decrypt/authenticate before bounded decompression
and typed decoding; current field envelopes use gzip unconditionally.

## Verification

From repository root, generate JVM fixtures before the full Python unit suite:

```bash
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:syncPythonProto
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:test \
  :airbyte-integrations:connectors:destination-s3-encrypted:test
uv run --frozen --project tools/decryption python -m unittest discover -s tools/decryption/tests -v
```

Some Python tests intentionally fail if Kotlin-generated `build/codec` fixtures
are absent; they do not silently skip cross-language verification. Portable S3
and OpenBao fixtures under `tests/fixtures` also support focused tests without a
JVM build. Public test KEKs are confined to fixtures/test helpers, not runtime
provider options.

PostgreSQL roundtrip/backup tests need Kotlin integration artifacts, Docker and
an already cached `postgres:16-alpine` image for the isolated restore tests:

```bash
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:integrationTestNonDocker
uv run --frozen --project tools/decryption python -m unittest discover -s tools/decryption/tests_integration -v
```

The real-GCP restore test is opt-in through `GCP_GZIP_ARTIFACT` and
`GCP_GZIP_REGISTRY` and uses real reader ADC/KMS. Leave those unset for local
fake-provider verification. Local tests and simulated key lifecycle checks do
not establish production IAM, live rotation, Platform recovery or performance.
Retain historical profiles, ciphertext/keyset pairs and compatible readers in
backups; reverting code alone never decrypts stored data.
