# S3 Encrypted destination

Custom S3-compatible destination for **File Transfer + Append**. It encrypts each
staged file before multipart upload using Tink Streaming AEAD. The versioned
container carries an encrypted keyset and the context needed by an authorized
reader. See [design and file format](DESIGN.md).

Encryption applies to file contents. Companion record files and S3 object
metadata are not automatically encrypted. This connector does not encrypt
arbitrary record-only syncs. Refresh, overwrite, and dedup catalogs are rejected,
even though connector metadata enables Platform refresh message compatibility.

## Configuration

Configure the S3 bucket, prefix, region, endpoint and AWS authentication through
the connector specification. The catalog must set `include_files: true` and use
Append. Add this encryption fragment to the destination configuration:

```json
{
  "encryption": {
    "enabled": true,
    "config_version": 1,
    "dataset_id": "example-files-v1",
    "profile_id": "example-streaming-v1"
  }
}
```

Encryption cannot be disabled. Mount a **file profile registry**:

```json
{
  "version": 1,
  "profiles": {
    "example-streaming-v1": {
      "provider": "gcp-kms",
      "kms_key_uri": "gcp-kms://projects/example-project/locations/global/keyRings/example-ring/cryptoKeys/example-key",
      "streaming_algorithm": "AES128_GCM_HKDF_1MB",
      "file_format_version": 1
    }
  }
}
```

For OpenBao change `provider` to `openbao-transit` and the URI to
`openbao://example-transit/keys/example-key`. Each writer registry must use one
provider. This registry is incompatible with Secure Postgres field registries.

| Runtime setting | Purpose |
|---|---|
| `AIRBYTE_S3_ENCRYPTION_PROFILES_PATH` | Required file registry path |
| `AIRBYTE_S3_ENCRYPTION_STAGING_ROOT` | Dedicated allowed staging root for file preparation |
| Google Application Default Credentials | Keyset wrapping for GCP profiles |
| `AIRBYTE_OPENBAO_ADDR` | HTTPS authenticated Proxy address for OpenBao profiles |
| `AIRBYTE_OPENBAO_ALLOW_INSECURE_HTTP=true` | Development-only HTTP allowance for loopback or Kubernetes service hosts |

The source's staging directory must be accessible to the destination and fall
inside the allowed staging root. File encryption needs disk space for both the
original staged file and a ciphertext copy. The operator provides provider
credentials or the authenticated OpenBao Proxy; neither belongs in profiles.

`check` performs real keyset wrapping, uploads an encrypted probe object under
`_encryption_check/`, and deletes the completed probe. It therefore needs S3 upload
and delete permissions as well as KMS access; cleanup can fail independently.

## Optional application completion callback

For use with [Source Attachment](../source-attachment/README.md), enable
`upload_result_reporting` with `api_base_url`, a runtime-injected `auth_token`,
`request_timeout_seconds` (1–60, default 10), and `max_attempts` (1–5, default 3).
It is disabled by default. Both HTTP and HTTPS are accepted by the implementation;
use HTTPS when carrying credentials outside an explicitly controlled test network.

The source record must contain canonical UUIDs `attachment_row_id` and
`processing_token`, plus `bytes` and a lowercase SHA-256 `sha256` matching the
actual file. After multipart completion the destination sends:

```text
PUT <api_base_url>/internal/attachments/<attachment_row_id>/upload-result
Authorization: Bearer <runtime-secret>
Content-Type: application/json

{"processing_token":"<attempt-uuid>","s3_uri":"s3://<bucket>/<object-key>"}
```

Only HTTP **200** is accepted as success. HTTP 429, 5xx and I/O failures retry
within the configured attempt count; other statuses fail immediately. Redirects
are not followed. The application implements this endpoint and must guard updates
with the processing token and handle repeated acknowledgments safely.

An uploaded object may exist when its callback fails. Reconcile the object and
application state before retrying; no exactly-once or conditional-object-reuse
contract is implemented. See [completion and recovery](DESIGN.md#completion-and-recovery).

## Read encrypted files

Download the object without modifying its bytes, then use the
[Python streaming reader](../../../tools/decryption/README.md#encrypted-file-reader).
Supply an explicit profile allowlist and trusted dataset/file identities. With
callbacks enabled, `file_id` is the attachment row UUID; otherwise it is a generated
UUID also used as the object-key suffix. Keep profile IDs and KMS keys available
for previously written objects. Reverting the connector does not decrypt files.

## Build and verification

From repository root with Java 21:

```bash
./gradlew :airbyte-integrations:connectors:destination-s3-encrypted:test
./gradlew :airbyte-integrations:connectors:destination-s3-encrypted:assemble
```

Gradle supplies a test staging root for the unit suite. Tests cover empty/large
files, framing, context binding, staged-file validation, multipart completion and
fake-provider failures. Reader tests also consume checked-in Kotlin fixtures.
Real S3/provider permissions, Platform staging mounts and callback reconciliation
must be verified separately for the deployment. This repository does not ship
site-specific OpenBao/Kubernetes configuration.
