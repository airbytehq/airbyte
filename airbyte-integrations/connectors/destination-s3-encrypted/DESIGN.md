# S3 Encrypted design

For setup see [README](README.md). This implementation extends the legacy
object-storage File Transfer pipeline with optional connector-owned preparation
and completion hooks. CDK hooks contain no provider or application API logic.

## Pipeline

```mermaid
flowchart LR
    A[Staged file and parent record] --> B[Validate root identity size and optional checksum]
    B --> C[Encrypt into private ciphertext staging]
    C --> D[Chunk ciphertext and upload multipart]
    D --> E[Complete multipart upload]
    E --> F[Optional application callback]
    F --> G[Forward enriched parent record]
```

`normalizeAppendCatalog` requires Append, `include_files: true`, and no refresh
minimum generation. Missing generation/sync IDs from older Platforms are
normalized. A successful destination check does not validate every input catalog;
normal sync validation still enforces these restrictions.

`EncryptedFileTransferProcessor.prepare` accepts only a regular non-symlink
staged file within `AIRBYTE_S3_ENCRYPTION_STAGING_ROOT`, checks its declared size,
and rejects absolute/traversing object keys. It checks free staging space using
source size plus overhead, then encrypts before upload. Ciphertext files are in a
private directory and use private permissions. Encryption consumes bounded
buffers; the complete ciphertext file is staged on disk before multipart chunking.

With reporting enabled, the parent must include attachment/attempt UUIDs and an
actual size/SHA-256. The processor verifies that digest and chooses the attachment
row UUID as `file_id`. Without reporting it generates a UUID and uses it as both
`file_id` and suffix token. The object key is the original routed key followed by
`.<processing-token-or-generated-uuid>.tink`; it is not a conditional-create or
content-addressed key.

`ObjectKey` carries the prepared transfer, and `uploadMetadata` verifies its
in-process ownership and size before metadata is attached. The CDK rejects
conflicting metadata and limits combined key/value metadata to 2,048 UTF-8 bytes.
These checks do not make metadata confidential.

## File format and keys

The object is a custom container, rather than a bare Tink stream:

```text
8 bytes: ABS3FI\r\n
4 bytes: big-endian JSON header length
N bytes: UTF-8 header
remaining bytes: Tink Streaming AEAD ciphertext
```

Header fields are `format_version`, `aad_version`, `profile_id`,
`streaming_algorithm`, `keyset_format`, `encrypted_keyset`, `keyset_sha256`,
`dataset_id`, `file_id`, and `original_size`. Versions are 1; the only supported
algorithm is `AES128_GCM_HKDF_1MB`, and keyset format is
`tink-encrypted-keyset-proto-v1`. The header is limited to 96 KiB and the wrapped
keyset to 64 KiB. Base64 is canonical and the keyset digest must match.

`StreamingProvider` caches one session per profile in the writer process. A
session generates one Tink keyset, wraps it with GCP KMS or OpenBao Transit, and
reuses it across that session's files. Each container includes its encrypted
serialization, so a reader can recover files after the writer process exits.

Keyset AAD binds the S3 keyset domain, version and profile. File AAD binds a
separate domain, version, magic bytes, exact header SHA-256, dataset and file ID.
Readers must supply trusted expected identities and a profile allowlist. Header
parsing and digest comparison do not authenticate it; reading the complete stream
and validating its plaintext length are necessary before publishing output.

S3 metadata includes format, profile, dataset, file ID, keyset digest and original
size. Reporting also adds attachment ID and source checksum. Metadata, header
routing values, object names and companion record files are clear. For Source
Attachment, record metadata omits original URLs/names; other sources can emit
additional clear record metadata of their own.

## Completion and recovery

The multipart completion mutex marks an upload successful only after the remote
complete operation returns. A failed completion can be retried; abort is available
for uploads not successfully completed. Shutdown attempts to abort/cancel pending
uploads, but crashes may still leave orphan multipart uploads. Configure storage
lifecycle cleanup in the deployment.

On success `ForwardFileRecordTask` calls the connector completion hook **before**
forwarding the parent record. The hook verifies the enriched object key and
bucket, then optionally reports the S3 URI to the application. Only after the
callback succeeds is the transfer marked complete. Normal local cleanup requires
both ciphertext reading and completion; it removes source and ciphertext files.
Failure/shutdown cleanup is best effort and does not prove remote/application
rollback.

A callback failure can leave a completed object with no application acknowledgment.
A callback can also commit before a later job/record failure. There is no transaction
across S3, the application and Airbyte state. Repeated callbacks must be safe for
the same processing token; a stale token must not overwrite a newer attempt.
The application must reconcile processing rows against remote objects/callback
results before requeueing. Automatic verified object reuse and exactly-once
publication are not implemented.

## Deployment boundaries and verification

GCP uses writer ADC/workload identity; OpenBao calls an authenticated Proxy with
no connector-held token. Supply profile files and staging mounts through deployment
configuration. Field registries from Secure Postgres cannot substitute for the
file profile schema. Preserve key/provider mappings for historical profile IDs.
TLS and Proxy authorization are deployment responsibilities.

`check` encrypts/uploads/deletes a probe; this is a real provider/storage operation,
not a local configuration-only test. Unit tests use local fake providers.
`EncryptedFileTransferTest`, `EncryptedS3CatalogTest`, `MultipartCompletionTest`,
`StreamingEncryptionTest`, and `OpenBaoTransitAeadTest` cover preparation, catalogs,
completion and cryptographic framing. The
[Python reader tests](../../../tools/decryption/README.md#verification) independently
open Kotlin fixtures and reject mismatched context, tampering and truncation.
Live storage permissions and recovery still require deployment-specific validation.
