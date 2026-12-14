# Secure Postgres design

This document describes the current implementation. For configuration and build
commands see [README](README.md). Protocol sources and executable tests take
precedence when changing the format.

## Write pipeline

```mermaid
flowchart LR
    A[Catalog and v2 policies] --> B[Compile plans and rewrite storage schema]
    B --> C[Validate mode and KMS preflight]
    C --> D[CDK table setup]
    E[Source record] --> F[Extract and validate original values]
    F --> G[Typed Protobuf then gzip then Tink AEAD]
    F --> H[Convert masked clear fields]
    G --> I[Merge protected values and encrypted keyset]
    H --> I
    I --> J[Provenance guard and CSV COPY]
    D --> J
```

`SecurePostgresCatalogFactory` resolves original stream/field identities before
storage naming and installs immutable plans in `EncryptionPlanStore`.
`EncryptionPolicyResolver` requires one policy for every catalog stream and
validates path overlap, source types, mapped names, and dedup keys. Compilation
loads the profile registry but does not open a provider.

`PostgresWriter.setup` validates storage modes and performs a KMS wrapping
preflight before namespace/table setup. `SecurePostgresParseStage`, registered as
`parse`, extracts
original JSON/Protobuf values before database coercion. Protected parents are
masked from the baseline converter, then encrypted values and
`_airbyte_encrypted_keyset` are merged into the DTO. `EncryptionRecordGuard`
checks issued DTOs before aggregate writes; encryption failures cannot silently
become plaintext or SQL NULL. COPY completion controls flushed-state accounting.

## Policy and JSON semantics

The v2 configuration defines encryption selections, not an approval manifest.
Unselected fields and JSON descendants remain clear. There is no configured
discard action. Strict validation checks top-level catalog membership and
nullability; dynamic descendants are resolved when traversing selected JSON paths.

Whole-column `bytea` needs an unambiguous catalog type. Nested `jsonb_node` can
resolve dynamic types at runtime. `*` visits array elements only; it never matches
arbitrary object keys. Concrete indexes are preserved, and overlapping selections
are rejected. Missing branches are left missing and nulls stay null. Clear JSONB
still must satisfy PostgreSQL JSONB limits, including its restrictions on NUL
characters and numeric range.

Traversal is bounded to depth 32, 100,000 matches and 1,000,000 visits. Protected
record output is bounded to 64 MiB. These are failure limits, not throughput targets.

## Storage and sync modes

| Selection | Typed target | Legacy raw target |
|---|---|---|
| Whole column | BYTEA frame | `enc:v2:` string at its source field in `_airbyte_data` |
| Nested value | `enc:v2:` string inside JSONB | Same string inside `_airbyte_data` |
| Wrapped writer keyset | `_airbyte_encrypted_keyset` BYTEA | Separate `_airbyte_encrypted_keyset` BYTEA column |
| Identity | `_airbyte_raw_id` metadata | `_airbyte_raw_id` outside `_airbyte_data` |

The CDK append/overwrite/dedup loaders carry ciphertext, raw identity and keyset
as the same row. Full-generation overwrite is supported; hybrid refresh is
rejected. Typed dedup requires nonempty top-level primary keys and an optional
top-level cursor, all clear and present in the catalog. Raw dedup and encrypted
CDC fields are rejected by `EncryptionRuntime.validateSupported`.

Schema rewriting changes selected whole columns to BYTEA and retains JSONB
parents for nested encryption. Type evolution blocks BYTEA-to-cleartext and the
reverse. An unchanged SQL type does not prove that existing JSONB data follows
the current encryption policy; there is no historical ciphertext audit or
cross-run deployment fingerprint gate.

## Cryptographic format and key lifecycle

| Layer | Current contract |
|---|---|
| Encryption configuration | Version 2 |
| Profile registry | Version 1; one provider per writer registry |
| Typed payload | `encrypted_field.proto`, format version 1 |
| Field encryption | gzip of typed payload, then Tink AES-256-GCM |
| Stored envelope and AAD | Version 2, defined by `StoredEncryptedFieldCodec` |
| Binary frame | `ABSEPG\r\n`, 4-byte big-endian Protobuf-body length, body |
| JSON encoding | `enc:v2:` plus canonical standard base64 of the complete frame |

A fresh local Tink keyset is lazily created once per writer process/profile and
reused across that writer's fields/rows. KMS wraps its serialized keyset; the
wrapped bytes are stored on each row. Clear key material remains in process
memory. This avoids a KMS call per cell; a new writer process obtains a new keyset.

AAD binds the domain, envelope/AAD versions, profile, payload version, encrypted
keyset SHA-256, trusted dataset/stream/field IDs, canonical raw UUID, and a concrete
source JSON Pointer for nested/raw values. Array wildcards become concrete
indexes in that context. A raw path starts at the source record, without an
`_airbyte_data` prefix. Context and profile allowlists must come from a controlled
reader mapping and query, rather than only from cell headers.

The payload codec preserves exact integers/decimals and typed temporal values;
it does not infer types from string contents. Payloads are limited to 16 MiB,
scalar integers to 4,096 decimal digits, and temporal precision to microseconds.
Dates/times use years 0001–9999. Ciphertext is limited to 17 MiB and the complete
frame to 17 MiB + 1,024 bytes. Parsing framing or checking a digest is not AEAD
authentication. Readers authenticate before bounded gzip decompression/decoding.
Envelope/AAD v1 and pre-gzip ciphertext are not current reader formats.

## Providers, failures, and recovery

GCP uses ADC/workload identity to wrap keysets. OpenBao uses an operator-provided
Proxy; the connector holds no AppRole credential and sends no OpenBao token.
The writer encrypts/wraps; the separate reader workload needs unwrap access.
Writer registries are immutable snapshots with a single provider. Keep old
profile IDs mapped to their original key/provider for as long as data needs them.

The process can see selected plaintext before encryption and clear fields remain
clear. Temporary COPY files are private and removed on normal flush/failure;
process crashes can leave files requiring job cleanup. Protected text must not be
logged. Sanitized errors do not replace operator access controls or TLS.

Rollback requires retaining keys, profiles, reader versions, raw IDs and keysets.
Backups must preserve those columns together. Neither SQL ALTER nor a code
rollback performs decryption or plaintext migration. Existing-table policy
changes need an explicit migration/resync plan.

## Code and verification map

- `config/SecurePostgresCatalogFactory.kt`: compile and rewrite catalog.
- `encryption/EncryptionPolicyResolver.kt`, `JsonTreePolicy.kt`: selections and limits.
- `dataflow/SecurePostgresParseStage.kt`: encryption before conversion.
- `encryption/TinkFieldEncryptor.kt`, `StoredEncryptedFieldCodec.kt`: keyset/AAD contracts.
- `write/PostgresWriter.kt`: mode selection and preflight.
- `schema/EncryptionSchemaRewriter.kt`: storage and type-transition guards.
- `src/test/kotlin` and `src/test-integration/kotlin`: fake-provider, schema, COPY,
  dedup/overwrite and identity checks. Kotlin packages live under
  `src/main/kotlin/io/airbyte/integrations/destination/postgres/` for the main code above.

Cross-language readers and generation order are documented in
[tools/decryption](../../../tools/decryption/README.md#verification). Unit fixtures
use public test KEKs. Test success alone does not establish real-provider IAM,
Platform recovery, or production performance.
