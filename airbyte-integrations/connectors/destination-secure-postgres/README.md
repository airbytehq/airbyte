> Dedup update: `tree-v3-dedup` supports Incremental → Append + Deduped and
> Full Refresh → Overwrite + Deduped for typed tables. Primary keys and cursor
> must reference existing top-level clear columns. Raw dedup, CDC and hybrid
> refresh are rejected. The upstream SQL carries ciphertext, raw ID and keyset
> together; ciphertext/keyset formats and encryption config_version remain unchanged.
> See [dedup validation](../../../.doc/Airbyte_Encryption_Dedup_Validation.md).

> Overwrite update: `tree-v2-overwrite` supports Append and full-generation
> Full Refresh → Overwrite using the upstream temporary-table lifecycle.
> Dedup, CDC and hybrid refresh remain unsupported. Encryption configuration,
> ciphertext format and keyset format remain version 2-compatible.
> See [Overwrite validation and deployment](../../../.doc/Airbyte_Encryption_Json_Tree_Trial_Results.md).

> This branch implements policy-driven JSON tree encryption, configuration version 2.
> No approved_manifest option or manifest mount is used. Array wildcard paths and
> dynamic descendants are supported; the sections below describe the earlier
> manifest baseline and are historical, not setup instructions for this branch.
> See [current tree contract](../../../.doc/Airbyte_Encryption_Json_Tree_Experiment.md).

> Keyset contract update: this writer now emits envelope/AAD v2 (`enc:v2:`),
> reuses a fresh local AEAD keyset per writer process/profile, and writes its
> KMS-encrypted binary keyset to `_airbyte_encrypted_keyset` (BYTEA) on each row.
> Reader queries must include that column. Envelope v1 is intentionally unsupported.
> See [keyset implementation](../../../.doc/Airbyte_Encryption_Keyset_Implementation.md).

> Development contract update (2026-11-12): typed Protobuf is always gzip-compressed
> before Tink encryption. Update Python reader at the same time. Pre-gzip ciphertext,
> old deployment fingerprints, images and reader packages must not be reused without
> rebuilding/regenerating the corresponding development artifacts. Existing test data
> was not deleted automatically. See [gzip results](../../../.doc/Airbyte_Encryption_Gzip_Results.md).

# Secure Postgres — encrypted append with BYTEA and JSONB fields

This fork pins upstream `destination-postgres` 3.0.24 at commit
`ecd1b71e1ffc07377b2213c15916311686d0138b` and Bulk CDK 1.1.9.
`baseline.json` records the upstream file hashes, existing user-owned Gradle
wrapper changes, toolchain and base image. Kotlin package names are intentionally
unchanged; the Gradle project, definition UUID and image repository are separate.
The connector is not enabled in the public OSS/Cloud registries.

**Encrypted whole-column append is wired and locally tested.** It requires
profile and approved-schema artifacts plus GCP ADC/WIF at runtime.
Table creation and reuse follow the upstream Postgres/CDK lifecycle: create an
absent target, or reconcile the existing target against the rewritten encrypted
storage schema before appending. Sync does not require `deployment.json` or
`AIRBYTE_ENCRYPTION_DEPLOYMENT_PATH`. BYTEA↔cleartext ALTER transitions remain
blocked. Nested encryption/discard is locally verified for declared object schemas
and concrete array indexes. Raw encrypted append is also locally verified. Refresh/overwrite, dedup and CDC
remain gated pending validation. GCP IAM/ADC was verified in the standalone
Drive CSV PoC; deployed Airbyte Platform jobs remain unverified. Local automated
tests use a PUBLIC fake KEK only in test sources.

## Build and verify

From repository root, Java 21 and Docker must be available:

```sh
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:test
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:integrationTestNonDocker
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:assemble
```

The non-Docker *process runner* still uses Docker Testcontainers for PostgreSQL.
`integrationTestJava` uses the Docker connector runner and builds the connector
image. Keep build output/test reports as the evidence for the execution mode used.

## Configuration and separate immutable artifacts

Use `examples/encryption-config.json` as the value of the top-level connector
`encryption` property. It contains references and policies, never credentials.
`examples/profiles-v1.json` and `examples/users-schema-v1.json` are separate
non-secret artifacts intended for mounted configuration in later milestones.
The example project/key URI is a placeholder, not an existing GCP resource.

The P1 library API is:

```kotlin
val loader = EncryptionArtifactsLoader()
val registry = loader.profiles(profilesPath)
val manifest = loader.manifest(manifestPath)
val plans = EncryptionPolicyResolver(settings, registry, manifest).compile(streams)
```

The P6 sync catalog factory now compiles plans and rewrites final storage schema.
Enabled configurations load separate mounted artifacts via
`AIRBYTE_ENCRYPTION_PROFILES_PATH` and `AIRBYTE_ENCRYPTION_MANIFEST_PATH`. The check
catalog remains an upstream synthetic catalog. No KMS initialization or credential
lookup happens in `spec`, config parsing, codecs or policy compilation.
Config/artifact versions are 1. Unknown top-level encryption options, artifact
properties and unsupported providers/algorithms are rejected. Profiles must be
retained with immutable IDs when keys/providers change.

Paths are RFC 6901 JSON Pointers, e.g. `/email`, `/fields/description`, `/a~1b`.
Dotted paths, wildcards, document-root encryption and overlapping encrypt paths
are rejected. Null and empty namespaces are distinct. Every source stream needs
an explicit policy (an empty field list explicitly approves no encrypted fields).
Policy matching uses the input descriptor; a compiled plan also carries the
mapped descriptor and final column names.

The approved manifest enumerates typed paths and actions. A whole encrypted JSON
object may cover descendants; cleartext descendants need explicit approval.
Type changes, missing paths, incomplete/colliding mappings and PK/cursor or
operational-field encryption/discard are rejected. A manifest can tighten CDK
nullability; runtime enforces it before conversion. Original JSON Schema is
included in deployment fingerprints because CDK flattens nullability/constraints.
Unknown record keys/types and unapproved clear JSON descendants fail. Whole
encrypted JSON permits new descendants within the encrypted payload. Top-level
`discard` removes values before conversion and stores SQL NULL in a nullable
physical column. Nested encryption/discard and partial arrays await P9;
ambiguous union/unknown schemas remain unsupported.

## Payload v1 contract

Canonical source: `src/main/proto/encrypted_field.proto`. A message represents
one column/path value; multiple columns of the same type reuse the same oneof
branch in different messages. Field numbers 1–11 match the guide. Numbers 12–15
add arbitrary-size integers and unambiguous local/offset temporal branches.
Never repurpose field numbers. `format_version=1` and a supported oneof branch
are required. Unsupported versions/unknown fields/corrupt payloads fail.

| Logical type | Protobuf representation | Kotlin decode | Python decode |
|---|---|---|---|
| string | string_value | String | str |
| integer | int_value / long_value / big_integer_value | BigInteger | int |
| decimal | decimal_value (exact decimal string) | BigDecimal | Decimal |
| boolean | boolean_value | Boolean | bool |
| date | date_value | LocalDate | date |
| timestamp with offset | timestamp_value | OffsetDateTime | aware datetime |
| timestamp without offset | local_timestamp_value | LocalDateTime | naive datetime |
| time without offset | time_value | LocalTime | naive time |
| time with offset | offset_time_value | OffsetTime | aware time |
| JSON object/array | json_value (UTF-8) | JsonNode | dict/list, exact int/Decimal |
| binary | binary_value | ByteArray | bytes |
| explicit null | null_value | null | None |

Top-level null messages intentionally carry no original logical type; a consumer
requiring that declaration must supply the approved dataset contract. Missing
fields are not converted to null by this codec. The secure transformer preserves
nullable absence; SQL null policy is `preserve_sql_null` in v1.

The payload limit is 16 MiB. Scalar integers are limited to 4096 decimal digits.
Dates/times support years 0001–9999, at most microsecond precision and timezone
offsets in whole minutes. Higher precision fails instead of silently truncating;
nanosecond support would require a versioned temporal consumer representation.
Exact source whitespace, JSON key order and original date/string formatting are
not a promise of this codec. JSON decoding uses exact numeric handling and rejects
duplicate keys, invalid UTF-8, scalar JSON roots and trailing data. In Kotlin,
construct JSON nodes with `codec.parseJson(bytes)`; nodes already parsed through
DoubleNode are rejected because their original precision cannot be recovered.

No type inference from numeric/date-looking strings is performed. Binary input
must be explicit bytes, not an arbitrary base64-looking string. Decoded SQL
constraints (e.g. NUMERIC precision or VARCHAR length) and per-column DTOs need
the dataset schema; generic oneof does not declare `users.email` as a string.

## Cross-language generation and evidence

```sh
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:syncPythonProto
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:test
uv run --project tools/decryption python -m unittest discover -s tools/decryption/tests -v
```

protoc is pinned to 4.30.0, Java protobuf runtime to 4.33.6, and Python runtime to
6.33.6 (`tools/decryption/uv.lock`). Generated Python code is checked in for the
reader package; regenerate it from the connector schema, never edit descriptors
by hand. Java classes are generated by Gradle.

The 30 reviewed fixtures in `src/test/resources/encryption/golden-v1.json` are
produced by Python. Kotlin independently encodes each typed input, asserts exact
wire bytes, decodes the Python vectors and emits `build/codec/kotlin-vectors.json`.
Python then decodes/re-encodes those Kotlin vectors. This verifies both directions
without KMS. P4 also verifies real Tink envelope encryption in both directions
with a PUBLIC fake KEK held only in test sources. It does not claim GCP provider
or IAM interoperability yet.

Regenerate fixtures intentionally with:

```sh
uv run --project tools/decryption python tools/decryption/generate_golden.py
```

## Stored envelope and AAD v1 (P3)

`stored_encrypted_field.proto` defines the outer metadata and opaque Tink bytes.
`StoredEncryptedFieldCodec` implements framing and AAD in Kotlin; Python exposes
`EnvelopeCodec`, `EnvelopeHeader` and `EncryptionContext`. Profile registries are
allowlisted and snapshotted at construction. Parsing never initializes KMS.

The binary frame starts with `ABSEPG\r\n`, an unsigned big-endian body length,
then the versioned Protobuf body. JSON-node helpers use canonical standard base64
with `enc:v1:`. Ciphertext is limited to 17 MiB and the full frame to 17 MiB + 1024
bytes. Unknown/duplicate/noncanonical fields, unsupported versions, missing
profiles, malformed framing and invalid context fail with a fixed error.

AAD uses its own length-prefixed UTF-8 / unsigned big-endian encoding, not
Protobuf bytes. It binds the domain, normalized header, trusted dataset/stream/
field, canonical lowercase `_airbyte_raw_id` UUID, and optional concrete JSON
Pointer. Reader context must come from the controlled query/plan and record;
cell metadata alone is not a trustworthy context source. Business-PK identity
is not supported in v1. Parsing a frame is **not** authentication: only successful
AEAD decrypt authenticates the header and payload.

Nine shared synthetic fixtures verify exact framing/AAD bytes in both directions.
Kotlin emits `build/codec/kotlin-envelope-vectors.json`; Python tests require it.
Local JVM AES-GCM tests verify tamper/context substitution rejection. A PostgreSQL
integration test verifies the existing buffer/COPY, dedup and table-copy paths
keep raw identity paired with opaque ciphertext. Test-only BYTEA/AEAD setup does
not activate encrypted writes or prove GCP/Tink interoperability.

The full byte contract is in `.doc/Airbyte_Encryption_Envelope_AAD_v1.md` at the
repository root. Regenerate envelope fixtures intentionally with:

```sh
uv run --frozen --project tools/decryption python tools/decryption/generate_envelope_golden.py
```

The codecs return fixed error messages without payload text or parser causes.
Applications still must avoid logging the input, decoded values or credentials.

## Tink, GCP provider and PostgreSQL PoCs (P4–P6 local)

`TinkFieldEncryptor` exposes encrypt only; `EnvelopeProvider.open(registry)`
validates the registry, then opens the one KMS provider it names. For `gcp-kms` it
opens the official GCP gRPC client with ADC/WIF. Close the provider
when the job ends. RPC retries are transient-only with at most 3 attempts/10s
total and 3s per RPC. ADC discovery/credential refresh need separate workload
verification; no GCP calls were made during local verification.

### OpenBao Transit provider (`openbao-transit`)

A registry uses exactly one provider (`gcp-kms` or `openbao-transit`); mixed
registries are rejected, and each provider accepts only its own key URI:
`openbao://<mount>/keys/<key>` (letters, digits, `_`, `-`). The connector holds **no
OpenBao credential**: it calls an OpenBao Proxy that authenticates with AppRole and
injects its token. Set from deployment configuration (not profile or user data):

| Variable | Meaning |
|---|---|
| `AIRBYTE_OPENBAO_ADDR` | Proxy address. Must be `https://`. |
| `AIRBYTE_OPENBAO_ALLOW_INSECURE_HTTP=true` | **Dev only.** Allows `http://` and only for loopback, `*.svc` and `*.svc.cluster.local`. The wrapped keyset (DEK) crosses this link in clear text. |

Never reuse a `profile_id` for a different provider: ciphertext stores only the
profile ID, so remapping an ID that already has data makes that data unreadable
with no warning. Use new IDs (for example `pii-bao-v1`). Provision the Proxy and
mount the profile registry through your deployment configuration. The Python
readers support `openbao-transit` profiles natively through `RemoteKek`; see the
[reader configuration](../../../tools/decryption/README.md#openbao-transit-profiles)
for reading output written through the Proxy.

Java Tink 1.24.0 / GCP extension 1.12.0 are pinned, with runtime transitive versions
in `gradle.lockfile`. Python `tink[gcpkms]==1.16.1` and transitive dependencies are
locked in `tools/decryption/uv.lock`. The `kmsPoc` task and Python
`airbyte_secure_codec.poc` runner use fixed synthetic records and are ready for
future real-GCP checks. See `.doc/Airbyte_Encryption_GCP_PoC_Runbook.md`.

`EncryptedBytea.toCsvValue()` returns `StringValue("\\x" + hex(envelope))` for
CSV/COPY transport. The buffer creates private `0600` files, closes/deletes them
after flush success/failure/cancellation, and offers `close()` for an abandoned
batch. A process crash can leave a private CSV; job lifecycle cleanup still needs
P11 verification. A prefix or BYTEA SQL type alone is not proof of encryption.

The storage integration test writes 30 real Tink envelopes to PostgreSQL and
exports read-back bytes to `build/codec/postgres-tink-vectors.json`. Run Python's
DB round-trip check after the Gradle integration suite:

```sh
uv run --frozen --project tools/decryption python -m unittest discover -s tools/decryption/tests_integration -v
```

The schema rewriter preserves public input schema/accessor order and rewrites only
approved final columns to BYTEA. Nested-only plans retain JSONB. Table lifecycle
uses the upstream CDK; SQL types and prefixes do not establish historical
ciphertext provenance.

## Upstream table lifecycle and secure parse

The writer validates encryption settings, compiled plans and supported append
mode, then performs the KMS preflight before upstream namespace/table setup.
`DatabaseInitialStatusGatherer` discovers existing tables; the CDK append loader
creates missing tables with `replace=false` or calls `ensureSchemaMatches` for
existing tables. Both use `finalSchema` after encryption rewriting (BYTEA/JSONB),
not the original source schema. Repeated syncs and retries reuse these tables
without an operator changing a deployment state. BYTEA↔cleartext type changes are
rejected in both schema evolution paths before ALTER.

Profiles and manifests remain required for enabled encryption. Secure parse,
strict record validation and provenance guards remain enforced. Refresh/overwrite,
dedup and CDC are still unsupported with encryption enabled.

There is no cross-run deployment fingerprint check or automatic audit of historical
ciphertext. Policy/profile/codec changes that preserve the physical SQL schema
are not detected by schema reconciliation. JSONB/raw storage also does not encode
an encryption-mode distinction in its SQL type. Keep the intended encryption
configuration and compatible reader for dedicated encrypted tables.

Developer CLI helpers (`GcpKmsPoc`, `GcpKmsSmallBenchmark`, deployment draft and
contract gate) live in `src/test/kotlin` and are excluded from the production JAR
and connector image. Their Gradle tasks use `testClasses`/`test.runtimeClasspath`.
The retained `encryptionDeploymentDraft` task and `EncryptionDeploymentGate` are
optional offline contract diagnostics for historical workflows. They are not
injected into the writer and their `must_be_absent`/`verified_contract` declarations
do not control sync. A diagnostic artifact must be generated with the same image
and the exact destination catalog/schema/naming if it is used for comparison;
the tool neither opens JDBC/KMS nor overwrites existing output.

The fork's named parse stage reads protected source values before PG conversion,
encrypts them, delegates masked clear fields/metadata to CDK, and issues protected
DTOs to an aggregate provenance guard. Failed wraps cannot become SQL NULL or
plaintext. COPY failure cannot advance the CDK flushed-state histogram. Output
has a 64 MiB protected hex limit per record; source-byte stats retain their prior
meaning. Initial batch limits are 100 records, 25 MB source estimate and one
buffered aggregate; production benchmarking is pending.

JSON and Protobuf source-value parity is tested through real PostgreSQL COPY and
typed decrypt. Python additionally checks 10 read-back values in
`build/codec/secure-parse-postgres-vectors.json`. These component/pipeline tests do
not prove a deployed GCP job's socket framing, credentials, recovery or SLO.
Local baseline acceptance tests use the upstream lifecycle for disposable plaintext
targets. Encrypted tests still require profiles, manifests and an encryptor;
no deployment declaration or test-only gate replacement is required.

Detailed steps, evidence and current limits are in
`.doc/Airbyte_Encryption_P6_P8_Local_Results.md` at the repository root.

See the repository's `.doc/Airbyte_Encryption_Implementation_Plan.md` for the
remaining milestones and `.doc/Airbyte_Encryption_P0_P2_Results.md` for execution
results and limitations of that milestone. P3 results are recorded separately in
`.doc/Airbyte_Encryption_P3_Results.md`.
Further local results and remaining gates are in `.doc/Airbyte_Encryption_P4_P6_Local_Results.md`.

## Nested JSONB fields (P9, local verification)

Use `examples/issues-nested-encryption.json` as the destination's `encryption`
block and mount `examples/issues-nested-schema-v1.json` as the approved manifest.
They describe source namespace `app`, stream `issues`, and a JSON object column
`fields` with `description`, `status`, and `internal_note`. The discovered source
schema must declare those properties and their types; partial encryption of a
schemaless JSON object is rejected. Supply the profile registry and the matching
approved manifest in the destination container.

`/fields/description` uses `storage: jsonb_node`. Its non-null value is encrypted
before conversion and replaced with `enc:v1:<base64 of stored envelope>`. The
PostgreSQL column remains JSONB. `status` remains unchanged and `internal_note`
is discarded. Protected JSON parents are masked from baseline conversion; the
validated JSON result is inserted without coercing ciphertext to the original
leaf type. Cleartext JSON that cannot be preserved by JSONB (NUL or numbers
outside PostgreSQL numeric range) fails rather than silently changing values.

Array paths require concrete nonnegative indexes, such as
`/fields/contacts/0/email`. Every possible emitted index and clear leaf must be
explicitly approved. New indexes fail strict validation; there are no wildcards.
Use whole-array/subtree encryption when the array length is variable. AAD includes
the concrete source pointer and `_airbyte_raw_id`. Moving a ciphertext to another
index or row fails authentication. Discarding an array element writes JSON null
without shifting subsequent indexes. SQL NULL, missing optional fields, and JSON
null remain unencrypted; nullness is visible.

Python reads one configured node using
`TinkFieldReader.decrypt_json_node(value, trusted_context, expected_type)` with
`EncryptionContext.concrete_path` set to the source pointer. Do not infer trusted
context or decide which fields to decrypt by scanning cell prefixes.

Raw tables append is supported as described below. See
`.doc/Airbyte_Encryption_P9_Local_Results.md` and
`.doc/Airbyte_Encryption_P9_Raw_Local_Results.md` at repository root for evidence
and the remaining P10–P11 work.


## Encrypted raw tables append (P9)

`examples/raw-destination-config.json` enables `disable_type_dedupe` with a
separate `raw_data_schema`. Supply the shared profile registry, the matching
approved manifest and compatible reader mapping for this exact raw config.
Connection settings and IDs are examples only.
The source schema must match `users-schema-v1.json`; do not use the example
unchanged for arbitrary databases. No credentials or key material are embedded.

Raw mode stores business data inside `_airbyte_data` JSONB. Protected whole fields
use `enc:v1:<base64 envelope>`, not BYTEA hex. The v1 policy still uses
`storage: bytea` for a whole source field, as in typed mode; raw mode changes its
physical representation to an envelope string inside `_airbyte_data`. Nested
policies retain `storage: jsonb_node`. Partial JSON parents are serialized as
objects/arrays, not double-encoded JSON text. Raw field names stay unchanged.

All raw encrypted nodes, including whole source fields, bind their original
source pointer in AAD (e.g. `/email`), and use the metadata `_airbyte_raw_id` from
the same PostgreSQL row. Python `decrypt_json_node` accepts these strings with a
trusted context. Raw metadata remains outside `_airbyte_data`. Existing raw
formatter behavior omits top-level NullValue; null values inside an encrypted
JSON payload remain intact after decrypt. There is no encrypt-null mode.

Encrypted raw writes require Append with no refresh. Dedupe/overwrite/CDC are
rejected before writes; the plaintext baseline's dedup-to-append fallback is not
an encrypted feature. Raw and typed storage use different encoding/AAD. JSONB
schema checks alone cannot establish the encryption state of historical raw data.
This does not migrate historical records.

## Append replay and rollout

P11 local integration tests cover COPY failure before writing and a lost completion
signal after a real PostgreSQL COPY, with typed/raw storage and JSON/Protobuf input.
A failed attempt does not advance CDK flushed-state counts. Replaying a committed
but unacknowledged append can produce duplicates with fresh raw IDs/ciphertexts;
Append does not guarantee exactly-once delivery. OS process termination and actual
Airbyte Platform checkpoint/restart still require separate verification.

See [P11 local results](../../../.doc/Airbyte_Encryption_P11_Local_Results.md) and
[deployment/rollback runbook](../../../.doc/Airbyte_Encryption_Deploy_Rollback_Runbook.md).

Kubernetes WIF has now been verified with standalone Kotlin writer and Python
reader pods, exact KSA-to-GSA bindings, IAM denial checks and explicit credential
refresh. Actual Airbyte Platform job wiring and automatic refresh after expiry
remain unverified. See [WIF results](../../../.doc/Airbyte_Encryption_GCP_WIF_Results.md)
and the [verification harness](../../../tools/decryption/wif/README.md).

## Optional developer diagnostics

Normal sync requires no PoC, benchmark or deployment-draft classes. To run these
helpers from the repository, use `kmsPoc`, `kmsSmallBenchmark` or
`encryptionDeploymentDraft` with `--args='...'`. Each task compiles test support;
none is started by an Airbyte job.

For a separate verification image, run `encryptionDiagnosticsJar`, then copy the
`build/libs/*-encryption-diagnostics.jar` alongside `installDist` runtime jars.
This optional JAR is not included in `distTar` or the production image. Existing
released images and historical verification reports are unchanged.
