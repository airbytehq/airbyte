> JSON tree experiment branch: writer configuration v2 does not load manifest.json.
> Reader mapping v2 supports array-only `*` and `type: auto` for dynamic JSON nodes.
> `decrypt_row` returns wildcard matches as JSON lists; `decrypt_document` rebuilds
> selected JSON columns in a copy of the row. See
> [tree experiment](../../.doc/Airbyte_Encryption_Json_Tree_Experiment.md).

> Keyset contract update: this writer now emits envelope/AAD v2 (`enc:v2:`),
> reuses a fresh local AEAD keyset per writer process/profile, and writes its
> KMS-encrypted binary keyset to `_airbyte_encrypted_keyset` (BYTEA) on each row.
> Reader queries must include that column. Envelope v1 is intentionally unsupported.
> See [keyset implementation](../../.doc/Airbyte_Encryption_Keyset_Implementation.md).

> Development contract update (2026-11-12): every encrypted field now contains
> **gzip(serialized typed Protobuf)**. The reader authenticates/decrypts before
> bounded gzip decompression (16 MiB) and typed decode. Old pre-gzip ciphertext is
> intentionally unsupported; rebuild writer/reader together and recreate test data.
> See [gzip implementation and verification](../../.doc/Airbyte_Encryption_Gzip_Results.md).

# Typed payload, envelope and Tink reader foundations

This package encodes/decodes the generic typed Protobuf payload shared with
`destination-secure-postgres`. It includes an explicit Tink reader API; importing
the package does not open KMS or discover credentials. Authenticate/decrypt first,
then call `decode(protobuf_bytes)`, or use `TinkFieldReader` for that sequence.

```python
from decimal import Decimal
from airbyte_secure_codec import encode, decode

payload = encode(Decimal("1250.50"), "decimal")
field = decode(payload, expected_type="decimal")
assert field.value == Decimal("1250.50")
```

Run from the repository root:

```sh
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:syncPythonProto
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:test
uv run --project tools/decryption python -m unittest discover -s tools/decryption/tests -v
```

The Python cross-language test requires the Kotlin-generated fixture output from
the previous command. It intentionally fails if evidence is missing; it does not
silently skip compatibility verification.

Use `parse_json()` for precision-preserving JSON decode. Python floats in JSON or
scalar decimals are rejected; use `Decimal`. Numeric/date-like strings remain
strings when `logical_type="string"`. Payload errors do not include plaintext.

The canonical `.proto`, data type table, supported limits and generation policy
are documented in the connector README. The generated `encrypted_field_pb2.py`
comes from `syncPythonProto`; Python/Kotlin do not maintain separate schemas.

`EnvelopeCodec`, `EnvelopeHeader` and `EncryptionContext` implement the shared
P3 framing/AAD contract. Parsing a frame is not authentication; reader context
must come from the controlled query/plan and the record's `_airbyte_raw_id`.
The byte contract is in `.doc/Airbyte_Encryption_Envelope_AAD_v1.md` at repo root.

P4 adds `airbyte_secure_codec.crypto.TinkFieldReader` and `GcpRemoteKek`. Validate
the registry first, then construct `GcpRemoteKek()` explicitly in the reader
workload, create `TinkFieldReader(registry, remote)`, and close `remote` in a
`finally` block. `decrypt(envelope_bytes, trusted_context, expected_type=None)`
returns `DecodedField` only after AEAD authentication. The official GCP adapter
uses ADC/WIF and bounded retries. Credentials are never accepted from cell headers.

30 actual Tink vectors test Python↔Kotlin with a **PUBLIC test KEK** from test
sources. `generate_crypto_fixtures.py` intentionally regenerates these random
ciphertexts. This is not a production provider or evidence of GCP IAM. Unit tests
require `build/codec/kotlin-tink-vectors.json` from the Kotlin test suite.

After the Gradle PostgreSQL integration suite, run:

```sh
uv run --frozen --project tools/decryption python -m unittest discover -s tools/decryption/tests_integration -v
```

This reads `build/codec/postgres-tink-vectors.json`, the bytes actually queried
from PostgreSQL after CSV/COPY, and checks all 30 decoded types/values. Missing
artifacts fail the tests. The GCP synthetic PoC runner is
`python -m airbyte_secure_codec.poc`; see `.doc/Airbyte_Encryption_GCP_PoC_Runbook.md`
for separated writer/reader identities and outstanding checks.

P7–P8 integration also reads `build/codec/secure-parse-postgres-vectors.json`:
10 actual PostgreSQL values produced from JSON and Protobuf input through the
secure parse stage, including NUL, exact decimals, big integers and JSON. This
requires running `SecureParseWriteTest` (or the full local Gradle integration
suite) first. It uses the PUBLIC test KEK and does not contact GCP.


P9 adds `reader.decrypt_json_node(value, context, expected_type=None, encrypted_keyset=keyset_bytes)` for one
configured JSONB node stored as `enc:v2:<base64 envelope>`. Supply the original
source JSON Pointer in `context.concrete_path`, alongside the trusted dataset,
stream/field IDs and the same row's `_airbyte_raw_id`. Do not derive these trusted
values solely from the cell. The method validates framing/context before KMS,
then authenticates and returns `DecodedField`. It does not scan or rewrite whole
JSON documents automatically. SQL NULL/missing/JSON null are handled by the caller.

The unit suite additionally reads `build/codec/kotlin-nested-vectors.json`, and
the integration suite reads `build/codec/nested-postgres-vectors.json`. Generate
them with Kotlin `JsonRecordEncryptorTest` and `SecureParseWriteTest`, respectively.
Tests fail if artifacts are absent; the PUBLIC test KEK is never a deployed key.


P9 raw append additionally exports `raw-whole-postgres-vectors.json` (10 values)
and `raw-nested-postgres-vectors.json` (4 values) from `SecureParseWriteTest`.
Whole fields in `_airbyte_data` use the same JSON envelope prefix as nested nodes.
Their AAD includes the source pointer (for example `/email`); supply it through
`EncryptionContext.concrete_path`. The pointer starts at the source record,
without an `_airbyte_data` prefix. Read `_airbyte_raw_id` from the metadata column
outside the raw JSON. Omitted top-level null/missing fields have no envelope.

## Generic configured reader (P10)

Use `airbyte_secure_codec.reader.RowDecryptor` with a **trusted reader mapping**
and the retained profile registry. These are reader-side artifacts. They do not
add required files to the destination write job or change its encryption config.
A backend may supply ordinary Python dictionaries from its own configuration
store; the library does not require physical JSON files or an HTTP API.

```python
from airbyte_secure_codec.crypto import GcpRemoteKek
from airbyte_secure_codec.reader import RowDecryptor

remote = GcpRemoteKek()  # Explicit ADC/WIF in the reader workload.
try:
    reader = RowDecryptor(registry_dict, reader_mapping_dict, remote)
    # Include the same row's _airbyte_raw_id and _airbyte_encrypted_keyset.
    cells = reader.decrypt_row(row_dict)
    attachment = cells["issue-attachment-v1"].value  # Native list/dict after decode.
finally:
    remote.close()
```

Mappings use `version: 1`, `dataset_id`, `stream_id`, `raw_id_column`, and `fields`.
Each field declares `field_id`, actual SQL `column`/alias, `storage`, logical
`type`, `nullable`, and allowed `profile_ids`. BYTEA fields additionally declare
`encoding: native | base64 | postgres_hex`; native accepts bytes/bytearray/
memoryview. JSONB nodes declare `path` (location within the selected SQL column)
and `aad_path` (original source pointer used by the writer). For raw mode,
`column` is `_airbyte_data`, but `aad_path` does not include `_airbyte_data`.
There are no wildcards. Overlapping selectors and duplicate IDs are rejected.

Examples in `examples/`:

- `users-bytea-reader.json`: matches the connector's typed users example and uses
  PostgreSQL `\x` hex strings for exported BYTEA values.
- `users-raw-reader.json`: matches the connector's raw users example.
- `issues-attachment-reader.json`: reads the whole encrypted attachment array
  from `fields`; the writer must use the same dataset/stream/field IDs and AAD
  path. This does not configure the writer to encrypt that field.

The library returns a dict keyed by field ID, with `DecodedCell(type, present,
value)`. Types are the declared logical types; `value` contains native str/int/
Decimal/bool/date/time/datetime/list/dict/bytes or None. `present=False` means an
optional JSON path was absent. A required field or a missing SQL column fails;
`nullable` must also account for optional/null parent containers. Null/absence
has no envelope and remains observable. Entire rows are validated for locations,
framing, context and profile permissions before the first provider call. A row
is returned only after all its encrypted fields succeed. No plaintext fallback.
The library does not authenticate callers or implement an HTTP decrypt service.

## Generic CLI and database exports

Run from repository root after installing the pinned `tools/decryption` project:

```bash
GOOGLE_APPLICATION_CREDENTIALS=/run/secrets/reader-adc.json \
uv run --frozen --project tools/decryption python -m airbyte_secure_codec \
  --registry /config/profiles.json \
  --mapping /config/reader-mapping.json \
  --input /work/encrypted-rows.jsonl \
  --output /work/decrypted-rows.jsonl
```

Use ADC/WIF as appropriate for the deployed reader; the credentials environment
variable above is only for a mounted ADC file. No private key belongs in the
mapping or registry. The CLI lazily opens the GCP client only when a validated
row needs decryption, and offers no test-key provider flag.

### OpenBao Transit profiles

A registry profile with `"provider": "openbao-transit"` and
`"kms_key_uri": "openbao://<mount>/keys/<key>"` is read through an OpenBao Proxy that holds
the AppRole login; the reader sends no token and has no OpenBao credential. The provider is
chosen per profile (`airbyte_secure_codec.kms.RemoteKek`), so one registry may mix `gcp-kms`
and `openbao-transit` profiles, and the Google client is opened only if a GCP profile is used.

```bash
AIRBYTE_OPENBAO_ADDR=https://openbao-proxy.example.internal \
uv run --frozen --project tools/decryption python -m airbyte_secure_codec ...
```

`AIRBYTE_OPENBAO_ADDR` must be `https://`. Plain `http://` also needs
`AIRBYTE_OPENBAO_ALLOW_INSECURE_HTTP=true` and is accepted only for loopback, `*.svc` and
`*.svc.cluster.local`, because keysets cross that link in clear text. The reader never encrypts.
Never reuse a `profile_id` for a different provider: ciphertext stores only the profile ID.
Keep deployed writers and readers on compatible versions. Provision the Proxy and
profile registry through your deployment configuration; see the
[writer configuration](../../airbyte-integrations/connectors/destination-secure-postgres/README.md#openbao-transit-provider-openbao-transit).

Input is JSONL: one exported row object per line, including `_airbyte_raw_id`,
`_airbyte_encrypted_keyset` and all selected SQL columns. A PostgreSQL `row_to_json(...)` export renders BYTEA as
`\x...`, matching `encoding: postgres_hex`; JSONB may be an object/array or JSON
text. Base64 must be canonical without whitespace. Use `encoding: native` only
for the Python DB-row API, not non-null JSONL input. The CLI does not connect to
the database or construct SQL; the backend owns the query and its permissions.

Output is a new plaintext JSONL file, mode 0600, with this structure:

```json
{"_airbyte_raw_id":"00000000-0000-4000-8000-000000000001","fields":{"issue-attachment-v1":{"type":"json","present":true,"value":[{"filename":"a.pdf","size":1024,"thumbnail":null}]}}}
```

CLI values encode bytes as base64 and date/time values as ISO strings; their
`type` identifies the intended type. Integers and Decimal values are emitted as
exact JSON numbers, including inside JSON payloads. Consumers must parse JSON
with integer/Decimal precision (e.g. `json.loads(..., parse_float=Decimal)`);
converting these numbers to float can lose precision. The Python row API already
returns native types.

The CLI streams rows, limits each input/output row to 64 MiB and artifacts to
1 MiB, and refuses existing output paths, including symlinks. Output is published
only after the entire input succeeds. It uses a same-directory temporary file,
fsync and a no-overwrite hard link; it requires a filesystem supporting hard
links. Handled failures remove temporary plaintext. A process/host crash can
leave a private temporary file; apply lifecycle cleanup to the output directory.
Stdout contains counts only; errors are fixed diagnostics without row data.

P10 tests cover all 30 Kotlin typed vectors, typed/nested/raw PostgreSQL vectors,
a fresh reader process, and a real disposable PostgreSQL pg_dump/pg_restore.
`tests_integration` now requires Docker and a locally cached `postgres:16-alpine`
image (the test uses `--pull=never`, no published ports, no user databases).
Key-version lifecycle tests use an explicit simulation, not the GCP KMS wire
format or proof of real IAM/rotation. See `.doc/Airbyte_Encryption_P10_Local_Results.md`
and `.doc/Airbyte_Encryption_Key_Lifecycle_Runbook.md` at repository root.

For the attachment example, select the row identity, encrypted keyset
and the JSONB column (adapt the actual schema/table and writer IDs):

```sql
SELECT row_to_json(selected)
FROM (
    SELECT _airbyte_raw_id, _airbyte_encrypted_keyset, fields
    FROM jira.issues
    ORDER BY _airbyte_raw_id
) AS selected;
```

Use a tuples-only, unaligned client export so each row is one JSON object without
headers. Such exports may also contain unencrypted fields inside JSONB; handle
them with the same access controls as the original data.

## Fixed small GCP benchmark

`python -m airbyte_secure_codec.small_benchmark` verifies the Kotlin
`kmsSmallBenchmark` artifact (10 synthetic rows, 2 string fields each) using real
reader ADC and emits metrics only. It is not a database or Airbyte sync benchmark.
See [measured results and commands](../../.doc/Airbyte_Encryption_P11_GCP_Small_Benchmark.md).

## Kubernetes WIF

The [isolated verification harness](wif/README.md) runs actual Kotlin/Python
clients with projected KSA tokens and no host ADC. Real GCP writer/reader and
negative probes passed; Airbyte Platform job wiring remains a separate step.
