# Source Attachment

Application-managed attachment queue → approved Postgres record/mapping → file download → Airbyte File Transfer. The destination owns encryption, S3 upload and upload-result reporting. This source never marks a row `uploaded` and never copies URLs or original filenames into outgoing records.

The implementation uses Python CDK `FileBasedSource`, its file read loop, and `AirbyteEntrypoint`/`launch` for JSONL STDIO (`spec`, `check`, `discover`, `read`). Its single stream is `attachments`, full_refresh/append with `include_files=true`. PostgreSQL remains the authority for pending requests; the CDK cursor adapter reports source progress without marking files uploaded or filtering queue retries by modified-time history.

## CDK integration

`SourceAttachment` delegates file iteration and protocol handling to CDK `7.45.0` with its `file-based` extra. `AttachmentStreamReader` previews eligible attachment IDs, prefetches metadata in groups of at most 100, and claims each exact ID immediately before processing it. `AttachmentStream` only adapts the fixed schema and the empty-queue slice; it inherits CDK's file read loop. Check/discover validate configuration, database access and mappings without claiming or downloading a file.

The four record fields (`attachment_row_id`, `processing_token`, `bytes`, `sha256`), UUID-based relative path and upload callback contract stay unchanged. Generic CDK file metadata fields are excluded from the record. The runtime staging root is explicitly validated; neither cursor advancement nor source completion is an upload acknowledgment.

File-local failures now continue through CDK's inherited file loop. Missing or corrupt file metadata raises `AttachmentMetadataError` (directly based on CDK's `BaseFileBasedSourceError`) and saves `blocked` with the matching processing token. An exhausted transient download raises `AttachmentDownloadError` and saves `failed`. The adapter emits one public file-error marker after persistence succeeds, then re-raises the typed file error for CDK to log and skip. Database, mapping, KMS, staging and unknown failures raise `AttachmentFatalError` and stop the source; an existing claim remains `processing` for terminal DI reconciliation. Failed error persistence stops the source without a file-error marker. Safe provider status codes survive the shared codec layers, allowing configuration, transient and unknown system failures to remain distinct without exposing provider response bodies. Metadata caches are released after both successful and failed resolutions.

Downloads now return the actual byte count and SHA-256. Metadata size is an estimate for preflight checks, not the required HTTP body length. A present `Content-Length` must match the completed body; chunked framing errors and truncated bodies still fail. Missing length alone is not truncation. `max_file_bytes`, the download deadline, source version checks and an available MD5 remain enforced. Ambiguous or unsupported HTTP framing is rejected. Staging space is checked before download and while writing; a file becomes `.ready` only after validation, flush and fsync.

`AttachmentDownloadError` distinguishes file failures from fatal source failures. Download timeouts, framing errors, HTTP 408/429/5xx and connection failures retry within the existing `retry_attempts` total attempts (default 3). File denial, invalid URLs, checksum changes and oversized files remain blocked without retry. Credential refresh failures, invalid staging roots, insufficient disk space and staging I/O failures stop the source without marking the claim blocked. `STAGING_IO_FAILED` is a safe system error code for local file operations; `INSUFFICIENT_STAGING_SPACE` remains a transient fatal error. HTTP 403 alone is treated as a file denial, not evidence that all source credentials are invalid.

The Google Drive metadata HTTP lookup uses the same configured total request attempts for transient errors. Missing/invalid metadata and exhausted request failures are file-local; credential refresh and unexpected failures remain fatal. The database resolver and KMS failures retain their source-wide classification.

Normal source completion can include skipped files, even when every eligible file failed locally. This produces no TRACE ERROR for those files; it does not acknowledge destination upload, callback or Airbyte commit. Fatal failures still use CDK's TRACE ERROR/INCOMPLETE behavior and aggregate stream-failure wrapper. Platform retry behavior still requires live validation.

Migration validation through step 4: 114 connector tests passed with a newly initialized local-socket-only PostgreSQL cluster, with no skipped tests. Coverage includes actual CDK entrypoint spec/check/discover/read, fatal CLI exit, empty/all-error reads, prefetch across 101 files, queue/token guards, metadata error classification and cache cleanup. Local HTTP checks cover actual bytes, framing, retries, limits, checksums, disk failures and cancellation. A real CLI read over PostgreSQL and loopback HTTP emitted 9 records from 10 files, persisted file 9 as failed after two configured HTTP 503 requests, read file 10 and exited 0 with one file-error marker. Successful source records remained processing because no destination/callback ran in that check. Tests also verify a stopped summary precedes handled fatal TRACE ERROR/INCOMPLETE, no marker is emitted after failed persistence, and diagnostics reset per read. The 52 shared-codec tests passed at step 2; the codec was unchanged at steps 3–4. No new image was built/deployed and no live Airbyte job was run for this migration.

## File-error log contract

`diagnostics.py` sends events through the CDK logger as valid Airbyte `LOG` messages. These examples show only `log.message`:

```text
DI_ATTACHMENT_ATTEMPT_STARTED {"schema_version":1}
DI_ATTACHMENT_FILE_ERROR {"schema_version":1,"attachment_id":"c4e35bf9-e649-4128-ab83-c2ae684e5116","code":"DOWNLOAD_TIMEOUT","message":"File download timed out after retries.","status":"failed"}
DI_ATTACHMENT_ATTEMPT_SUMMARY {"schema_version":1,"file_error_count":1,"outcome":"completed"}
```

STARTED/SUMMARY use INFO; FILE_ERROR uses ERROR without a raw stacktrace. Error events contain only validated internal attachment UUID, a known code, a static public message and the saved status. They contain no processing token, URL, original filename, SQL or decrypted metadata. CDK may additionally emit its ordinary file error logs; these are not additional structured file-error events.

Summary `file_error_count` counts emitted error events, not unique files or final failed files across retries. `outcome` is `completed` after normal read/resource cleanup or `stopped` on a handled interruption/fatal failure. Handled adapter failures emit stopped before CDK failure traces; no completed summary follows. A killed process may emit no summary; a known logging failure suppresses the summary. Missing or inconsistent markers must be treated as incomplete diagnostics. The connector does not supply job/attempt/run IDs; DI must bind logs using the authenticated job API envelope. DI log collection and statistics/UI wiring are later implementation steps.

## Build and run

From repository root:

```bash
uv sync --project airbyte-integrations/connectors/source-attachment
uv run --project airbyte-integrations/connectors/source-attachment source-attachment spec
docker build -f airbyte-integrations/connectors/source-attachment/Dockerfile -t local/source-attachment:0.1.0 .
```

Apply `source_attachment/schema.sql` explicitly to an app-managed database, with appropriate app/source roles. Check/read do not create tables. Schema grants, backend cataloguing and the upload-result API are owned by the app.

Configuration schema is implemented in `run.specification()`. Supply `database.dsn`, `source_instance_id`, `source_type` and provider authentication through Airbyte UI/API. `allowed_hosts` is an exact allowlist; only its first host receives credentials. Redirects across origins strip credentials. HTTPS and public destination addresses are required unless `allow_private_network=true` is explicitly set for a private integration. DNS is checked and pinned for each request while preserving TLS verification.

Approved mappings come from the source configuration field `mappings` (`{"version": 1, "mappings": {...}}`, not a secret; the application that provisions the source writes it, like the destination encryption policy). When the field is absent the connector falls back to a mounted file at `AIRBYTE_ATTACHMENT_MAPPINGS_PATH` (older deployments; to be removed). Encrypted mappings also require `AIRBYTE_ATTACHMENT_PROFILES_PATH` (profile registry mounted by the operator) and reader credentials: ADC/WIF via `GOOGLE_APPLICATION_CREDENTIALS` for Google KMS, or `AIRBYTE_OPENBAO_ADDR` for OpenBao. This identity is separate from file-download authentication and from the destination writer. URLs/keys/table names are never selected by a request row.

Mapping artifact structure:

```json
{
  "version": 1,
  "mappings": {
    "drive-metadata-v1": {
      "source_type": "google_drive",
      "schema": "source_metadata",
      "table": "drive_files",
      "raw_id_column": "_airbyte_raw_id",
      "columns": ["payload"],
      "attachment_path": "/payload/attachments",
      "reader_mapping": null
    }
  }
}
```

A request row's `source_ref` contains only `mapping_id`, canonical `raw_id` and optional nonnegative `item_index`. A protected mapping embeds the existing Secure Postgres **v2** reader mapping in `reader_mapping`; resolver fetches raw ID, protected columns and encrypted keyset together. The existing RowDecryptor handles BYTEA, full arrays and wildcard nodes before selecting an attachment. No plaintext fallback is attempted after a decryption error.

Metadata is read ahead per group, not per file: the source previews eligible files (`PostgresQueue.preview`, read-only, same predicate and order as `claim`), groups at most 100 references by `mapping_id` and reads each mapping's records in one query (`RecordResolver.prefetch`, `raw_id::uuid = ANY(...)`). A record shared by several files is read and decrypted once on successful first use, and released after its last queued file, including failed resolutions. Each file is still claimed on its own turn, so a failed preview or prefetch claims nothing. A record missing from or duplicated in the prefetch is classified as that file's metadata error (`SOURCE_RECORD_MISSING`); the adapter still stops the current attempt until step 4 enables continuation. A file the prefetch did not cover is read with a single query. The comparison is on the `uuid` cast, so each metadata table needs the expression index `((_airbyte_raw_id::uuid))`; `destination-secure-postgres` creates it for new tables.

Provider metadata / `source_file_key` contracts:

| Provider | Item shape | Key |
|---|---|---|
| google_drive | `id`, original `url`, `size`, `md5Checksum` | `google_drive:<id>:<md5Checksum>` |
| jira | `id`, `content`, `size` (immutable attachment ID) | `jira:<id>:immutable-v1` |
| confluence | `id`, `version.number`, `_links.base`, `_links.download`, `extensions.fileSize` | `confluence:<id>:<version.number>` |
| slack | `id`, `url_private_download`, `size`; `updated` or non-editable, non-external hosted file | `slack:<id>:<updated>` or `slack:<id>:immutable-v1` |
| http | `id`, `version`, `url`, `size`, optional `md5Checksum` | `http:<id>:<version>` |

Confluence downloads pin the catalogued `version.number` in the download URL, so a newer version does not silently replace a pending version. Slack files without `updated` are accepted only for `mode=hosted`, `editable=false`, `is_external=false`. Mutable snippets/external files without a trustworthy version fail explicitly; creation time is never used as a version.

Keys use source identifiers only where policy permits clear lookup IDs. An HMAC identity policy needs an explicit identity strategy extension; do not hash ciphertext or bypass key checks. Jira/Confluence/Slack adapters have unit coverage of these contracts; live Platform trials now cover Google Drive, Jira, Confluence and non-editable hosted Slack files. Mutable Slack snippets without a version remain unsupported. Google-native documents without byte size/MD5 are explicitly unsupported in this first adapter. Google view URLs are validated against the file ID, then downloaded using the Drive media API. Current Drive metadata size/version must match the pinned snapshot, and final content must match its checksum; actual bytes are reported independently of metadata size.

## Lifecycle

The queue uses a session advisory lock per source instance, a fixed database-time cutoff and atomic `FOR UPDATE SKIP LOCKED` claims. Only requested, due pending/failed rows in this instance/provider are claimed. Uploaded rows are skipped. A claimed file gets a fresh processing token; failures update only the matching token. Downloading finishes in a private staging directory before `.ready` and `file_reference` are published.

`AIRBYTE_STAGING_DIRECTORY` is required for read. Source and destination must share the Platform staging volume. Outgoing records contain only `attachment_row_id`, `processing_token`, `bytes` and `sha256`; relative paths contain internal UUIDs. Enable the encrypted destination's upload-result reporting against the app to commit `s3_uri` and `uploaded`. Source STATE means progress through the source queue, not that S3/app have committed.

If processing rows exist at a new read, `RECOVERY_REQUIRED` fails explicitly. The app must confirm the old attempt has stopped, reconcile S3/callback results and either preserve the completed result or requeue the unused request. Age alone does not release a claim; there is no automatic reset or lease theft. Serialize metadata sync/cataloguing/file sync while raw record references are needed.

## Verification

```bash
# Optional ATTACHMENT_TEST_DSN must point to a disposable LOCAL database.
uv run --project airbyte-integrations/connectors/source-attachment python -m unittest discover \
  -s airbyte-integrations/connectors/source-attachment/unit_tests -v
```

26 checks passed with local Postgres, including claim isolation, concurrent jobs, stale tokens, snapshot cutoffs, recovery, redirect credential boundaries, truncation/size/checksum failures and real local Tink v2 BYTEA/array/wildcard decryption. No cloud KMS Encrypt calls are needed by these tests.
