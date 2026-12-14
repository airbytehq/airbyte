# Secure Postgres destination

Custom PostgreSQL destination with policy-driven encryption before database type
conversion. Whole columns are stored as BYTEA; selected JSON descendants are
stored as `enc:v2:` envelopes inside JSONB. The custom definition is disabled in
the public OSS/Cloud registries by its metadata.

See [design and storage contract](DESIGN.md) and the
[Python reader](../../../tools/decryption/README.md).
`baseline.json` records the initial upstream fork, rather than a promise that all
current dependencies still match that snapshot. Build dependencies are declared
in `build.gradle` and `gradle.lockfile`.

## Supported encrypted sync modes

| Storage | Append | Full-generation overwrite | Dedup |
|---|---|---|---|
| Typed tables | Yes | Yes | Yes, with existing top-level clear primary-key/cursor columns |
| Legacy raw JSONB tables | Yes | Yes | Rejected |

Hybrid refresh and encrypted CDC are rejected. Dedup requires a nonempty primary
key; a configured cursor must reference an existing top-level column. Primary
keys, cursors used for dedup, and their ancestors cannot be encrypted.
`disable_type_dedupe: true` selects legacy raw storage; it does not enable raw dedup.

## Configuration

Supply ordinary PostgreSQL connection settings and an `encryption` object.
Omitting encryption or setting `enabled: false` uses the baseline write pipeline;
disabled encryption cannot contain policies. The current encryption configuration
version is **2**. No approved manifest or deployment fingerprint is loaded.

Use the runtime-generated schema when provisioning the connector:

```bash
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:run --args=--spec --no-scan
```

Known snapshot discrepancy: `src/main/resources/spec.json` and the integration
fixtures `expected-spec-oss.json` / `expected-spec-cloud.json` still describe the
legacy required `approved_manifest` field. They need regeneration before the
spec snapshot integration tests can be treated as current. The runtime generates
its specification from the Kotlin models and does not require this field.

Example fragment for a catalog containing `app.users.email`:

```json
{
  "encryption": {
    "enabled": true,
    "config_version": 2,
    "dataset_id": "example-dataset-v1",
    "profile_id": "example-fields-v1",
    "strict_policy": true,
    "null_handling": "preserve_sql_null",
    "policies": [
      {
        "namespace": "app",
        "stream": "users",
        "stream_id": "users-v1",
        "fields": [
          {"path": "/email", "field_id": "email-v1", "storage": "bytea"}
        ]
      }
    ]
  }
}
```

Every catalog stream needs exactly one policy, matched against its original
namespace/name. An empty `fields` list explicitly selects no encrypted fields.
Unselected values remain clear. Policies have no `discard` action.

Paths are RFC 6901 JSON Pointers. A whole top-level column uses `bytea`; a nested
path uses `jsonb_node`. Array indexes and array-only `*` are supported, for example
`/contacts/*/email`. Overlapping policies, root encryption, operational fields,
and ambiguous whole-column types are rejected. Missing nullable values and nulls
are preserved; a missing nested path is not created. See
[examples](examples/encryption-config.json) and a
[nested policy](examples/issues-nested-encryption.json).

Mount a profile registry and set `AIRBYTE_ENCRYPTION_PROFILES_PATH` to its path:

```json
{
  "version": 1,
  "profiles": {
    "example-fields-v1": {
      "provider": "gcp-kms",
      "kms_key_uri": "gcp-kms://projects/example-project/locations/global/keyRings/example-ring/cryptoKeys/example-key",
      "dek_algorithm": "AES-256-GCM",
      "payload_version": 1
    }
  }
}
```

The registry schema is version **1**, independently of encryption configuration
v2. Each writer registry must contain exactly one provider. For OpenBao use
`provider: openbao-transit` and `kms_key_uri: openbao://example-transit/keys/example-key`;
retain the same field algorithm and payload version. Field and file registries
have different schemas and must be separate artifacts.

| Runtime setting | Purpose |
|---|---|
| `AIRBYTE_ENCRYPTION_PROFILES_PATH` | Required registry file when encryption is enabled |
| Google Application Default Credentials | GCP keyset wrapping; workload identity may provide these |
| `AIRBYTE_OPENBAO_ADDR` | HTTPS OpenBao Proxy address for OpenBao profiles |
| `AIRBYTE_OPENBAO_ALLOW_INSECURE_HTTP=true` | Development-only HTTP allowance for loopback or Kubernetes service hosts |

The connector sends no OpenBao token; the operator supplies an authenticated
Proxy and its access controls. Plain HTTP exposes keysets on that link.
`check` and encrypted writer preflight make real provider calls; preflight runs
before namespace/table setup. `spec` and policy compilation do not contact KMS.

## Reading, schema changes, and rollback

Readers need the ciphertext, `_airbyte_raw_id`, and the same row's
`_airbyte_encrypted_keyset`. The current envelope/AAD version is **2** and its typed
payload version is **1**, gzip-compressed before AEAD encryption. JSON/raw values
use `enc:v2:`; typed whole columns contain binary frames. Old v1 or pre-gzip
ciphertext is unsupported by the current reader.

The normal CDK table lifecycle creates/reconciles the rewritten storage schema
and uses temporary tables for overwrite/dedup. BYTEA-to-cleartext transitions in
either direction are blocked. Schema reconciliation does not audit historical
ciphertext or detect all policy changes inside an unchanged JSONB schema.

Existing plaintext is not automatically encrypted. Use a new target/resync or an
explicit migration plan when changing storage contracts. Preserve historical
profile IDs, key access, compatible readers, raw IDs, and encrypted keysets.
Changing the KMS key URI/provider of an existing profile ID can make old data
unreadable. Reverting code does not decrypt stored data.

## Build and verification

Run from repository root with Java 21:

```bash
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:test
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:assemble
```

PostgreSQL integration tests also require Docker/Testcontainers, including when
the connector process itself uses the non-Docker runner:

```bash
./gradlew :airbyte-integrations:connectors:destination-secure-postgres:integrationTestNonDocker
```

For codec interoperability and generation order, see the
[reader verification instructions](../../../tools/decryption/README.md#verification).
The Protobuf sources are in `src/main/proto/`; regenerate checked-in Python
bindings with `:airbyte-integrations:connectors:destination-secure-postgres:syncPythonProto`.

Tests use public fake KEKs where indicated. They cover encrypted parsing, schema
rewriting, row identity, JSON traversal, and provider error handling. A passing
local suite does not establish deployed IAM, recovery, throughput, or SLOs.
Optional `kmsPoc` and `kmsSmallBenchmark` Gradle tasks contact real GCP and require
an explicitly configured test workload; they are not part of normal verification.
