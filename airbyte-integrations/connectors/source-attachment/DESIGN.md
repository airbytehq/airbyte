# Source Attachment design

See [README](README.md) for configuration, authentication and test commands.
This source adapts an application queue to Python CDK `FileBasedSource`; CDK
owns protocol serialization, the file loop and stream state.

## Components and data flow

```mermaid
flowchart LR
    A[Application queues approved references] --> B[Queue preview and metadata prefetch]
    B --> C[Claim one attachment with fresh token]
    C --> D[Resolve and optionally decrypt metadata]
    D --> E[Validate version and download to private staging]
    E --> F[Record plus file reference through CDK]
    F --> G[Destination encrypts uploads and reports completion]
```

`SourceAttachment` delegates JSONL STDIO spec/check/discover/read to CDK.
`AttachmentStreamReader` adapts queue previews and uploads;
`AttachmentStream` inherits the file read loop. `AttachmentCursor` reports source
progress without using modified-time state to suppress application queue retries.
`check`/`discover` validate configuration, database/mappings and authentication
construction without claiming or downloading files; they do not establish live
download permission for every provider/file.

`PostgresQueue.begin` takes a session advisory lock for the source instance and
uses a database-time cutoff. Existing processing rows cause `RECOVERY_REQUIRED`.
Preview and claim use the same eligibility predicate: requested, due pending/failed
rows for the configured instance/provider, updated no later than the cutoff.
Rows are ordered by creation time and ID. Preview claims nothing.

Metadata is prefetched in groups of at most 100 references, grouped by mapping.
The reader claims each exact attachment ID immediately before processing it, using
`FOR UPDATE SKIP LOCKED` and an atomic update that generates a fresh UUID token.
A successful download leaves that claim processing until the destination's
application callback acknowledges upload. The fixed cutoff prevents a failed row
from being retried repeatedly inside the same read.

## Trusted metadata and provider contracts

Mappings choose SQL schema/table, raw-ID column, selected columns, attachment
path and an optional version-2 row-decryption mapping. The configuration registry takes
precedence over `AIRBYTE_ATTACHMENT_MAPPINGS_PATH`. Request `source_ref` values
contain only mapping ID, raw UUID, and optional item index. Arbitrary SQL/key/URL
selection is not delegated to the queue row.

`RecordResolver.prefetch` uses a UUID-cast query and caches metadata until its
queued files have been processed. Successful first resolution decrypts a shared
record once. Caches are released after successful and failed resolutions. Missing
or duplicate records are per-file metadata failures; SQL schema/mapping, database
availability and key-access failures retain their separate fatal classifications.
Encrypted metadata uses the source query's raw ID and encrypted keyset, the trusted
reader mapping and a mounted field profile registry. Failed decryption has no
plaintext fallback. See the [row reader](../../../tools/decryption/README.md#row-reader).

| Provider | Required identity/version metadata | `source_file_key` |
|---|---|---|
| Google Drive | `id`, `url`, `size`, `md5Checksum` | `google_drive:<id>:<md5Checksum>` |
| Jira | `id`, `content`, `size`; immutable attachment ID | `jira:<id>:immutable-v1` |
| Confluence | `id`, `version.number`, `_links.base`, `_links.download`, `extensions.fileSize` | `confluence:<id>:<version.number>` |
| Slack | `id`, `url_private_download`, `size`; `updated` or immutable hosted file | `slack:<id>:<updated>` or `slack:<id>:immutable-v1` |
| HTTP | `id`, `version`, `url`, `size`; optional `md5Checksum` | `http:<id>:<version>` |

Confluence requests pin the catalogued version. Slack without `updated` is allowed
only for hosted, non-editable, non-external files. Mutable snippets/external Slack
files without reliable version metadata are unsupported. Google-native documents
without the required size/checksum are unsupported; byte downloads use the Drive
media API after validating the catalogued ID/version/checksum.

## Download and emitted data

`HttpTransport` validates exact allowed hosts, rejects embedded URL credentials
and fragments, checks DNS results, and pins a checked IP while retaining HTTPS
host/certificate verification. Cross-origin redirects omit credentials; only the
first configured host receives the instance credential. Private addresses/HTTP
require the explicit private-network option.

`download_file` enforces size limits, download deadlines, available checksums and
staging space before/during writing. It returns actual bytes and SHA-256. Metadata
size is an estimate, not an HTTP body-length requirement. A present Content-Length
must match actual bytes; missing length alone is allowed. Truncated/ambiguous
framing fails. Files are flushed/fsynced before publishing a `.ready` path.

The emitted record has `attachment_row_id`, `processing_token`, `bytes`, `sha256`.
Its file reference includes the local staging path, actual size and relative path
`attachments/<row-uuid>/<attempt-uuid>.bin`. Original names and URLs are excluded.
The source performs no S3 upload or encryption of downloaded contents; staging
therefore contains plaintext protected by local permissions and deployment mounts.

## Failure handling

| Category | Persisted queue outcome | Read behavior |
|---|---|---|
| Invalid/missing metadata, unsupported version, corrupt protected metadata | `blocked` with matching token | Emit one file-error marker; CDK skips file and continues |
| File denial, unsafe URL, oversized/checksum-changed file | `blocked` with matching token | Skip file after reporting |
| Exhausted transient download failure | `failed`, retry due after 60 seconds | Skip file after reporting |
| Database, mapping, key access, credential refresh, staging space/I/O, unknown system failure | Existing claim remains processing where applicable | Fatal trace; stop read |
| Failure while persisting a file-local error | Existing claim requires reconciliation | Stop; do not emit a success-looking file-error marker |

Download retries cover timeouts, framing, connection failures and HTTP 408/429/5xx,
within the configured **total** attempt count. File denial and invalid metadata
are not retried as transient downloads. Google metadata requests have bounded
transient retries too. HTTP 403 alone is treated as denial of that file; it does
not prove that every source credential is invalid.

Queue failure updates require the matching processing token; stale attempts
cannot update newer claims. Uploaded rows are skipped. Only the application's
destination callback marks uploaded and supplies S3 URI/time. The application
must confirm the old attempt has stopped and reconcile remote/callback state
before requeueing processing rows; age alone does not release ownership.

## Diagnostics and guarantees

`diagnostics.py` emits valid Airbyte LOG messages with static public codes:

```text
DI_ATTACHMENT_ATTEMPT_STARTED {"schema_version":1}
DI_ATTACHMENT_FILE_ERROR {"schema_version":1,"attachment_id":"00000000-0000-4000-8000-000000000001","code":"DOWNLOAD_TIMEOUT","message":"File download timed out after retries.","status":"failed"}
DI_ATTACHMENT_ATTEMPT_SUMMARY {"schema_version":1,"file_error_count":1,"outcome":"completed"}
```

STARTED/SUMMARY use INFO and FILE_ERROR uses ERROR. The file-error marker is
emitted only after its queue update succeeds. CDK may also log the typed file
error. Counts describe emitted events, not final distinct uploads across retries.
Handled fatal outcomes emit `stopped` before the fatal trace; a killed process
may emit no final summary. Normal completion, source STATE, logs and file download
are all distinct from application upload acknowledgment. Platform retry and
cross-system recovery must be verified in the target deployment.
