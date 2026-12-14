# Source Attachment

File Transfer source for application-managed attachment requests. It reads a
PostgreSQL queue, resolves approved metadata, downloads files to private staging,
and emits references for the destination. The destination owns encryption, upload,
and completion callbacks. See [design and lifecycle](DESIGN.md).

The single `attachments` stream supports Full Refresh + Append with
`include_files: true`. Source progress/state does not acknowledge destination
upload. Even a read that skips every file due to file-local errors can complete
normally; use queue/callback results to determine which files were uploaded.

## Build and run

From repository root, with Python 3.11–3.13 and uv:

```bash
uv sync --project airbyte-integrations/connectors/source-attachment
uv run --project airbyte-integrations/connectors/source-attachment source-attachment spec
docker build -f airbyte-integrations/connectors/source-attachment/Dockerfile -t local/source-attachment:0.1.0 .
```

The Docker build context must be the repository root because it packages
`tools/decryption` alongside this connector. Apply
[the queue schema](source_attachment/schema.sql) explicitly to an application-owned
database. Sync/check do not create or migrate it. Application cataloguing,
database grants, completion endpoints and recovery are deployment responsibilities.

## Configuration

The public schema is implemented in `source_attachment/spec.py`; runtime
validation is in `source_attachment/config.py`. This synthetic HTTP example
assumes the indicated queue and metadata table have been provisioned:

```json
{
  "database": {"dsn": "postgresql://localhost/example", "schema": "app", "table": "attachments"},
  "source_instance_id": "example-source-v1",
  "source_type": "http",
  "authentication": {"type": "none"},
  "allowed_hosts": ["attachments.example.com"],
  "mappings": {
    "version": 1,
    "mappings": {
      "example-metadata-v1": {
        "source_type": "http",
        "schema": "source_metadata",
        "table": "files",
        "raw_id_column": "_airbyte_raw_id",
        "columns": ["payload"],
        "attachment_path": "/payload/attachments",
        "reader_mapping": null
      }
    }
  }
}
```

Inject real database/download credentials through the deployment's secret
mechanism. Authentication types are `none`, `bearer`, `basic`, and
`google_service_account`. Google Drive requires `google_service_account` with
`service_account_info` as a JSON string; its only allowed host is
`www.googleapis.com`. Other providers cannot use this Google authentication type.

`allowed_hosts` is an exact allowlist. Only the first host receives credentials,
and cross-origin redirects omit them. HTTPS and public resolved IPs are required
unless `allow_private_network: true` is explicitly enabled. Each request validates
and pins the resolved address while retaining TLS verification.

| Option | Default | Allowed range |
|---|---|---|
| `max_files_per_sync` | 100 | 1–10,000 |
| `max_file_bytes` | 1 GiB | 1 byte–1 GiB |
| `timeout_seconds` | 30 | 1–120 |
| `retry_attempts` | 3 | 1–5 total attempts |

## Mappings, profiles, and staging

The trusted `mappings` configuration takes precedence over the fallback file at
`AIRBYTE_ATTACHMENT_MAPPINGS_PATH`. Request rows contain a `source_ref` with only
`mapping_id`, a canonical `raw_id`, and an optional nonnegative `item_index`.
Mappings choose database schema/table, selected columns and attachment path;
request rows cannot select arbitrary SQL identifiers or KMS keys.

Encrypted metadata mappings set `reader_mapping` to a version-2
[Python reader mapping](../../../tools/decryption/README.md#row-reader). Also mount
a field registry at `AIRBYTE_ATTACHMENT_PROFILES_PATH` and configure reader-side
GCP ADC/workload identity or `AIRBYTE_OPENBAO_ADDR` for OpenBao. Download credentials
and metadata-decryption access are separate identities. After a decryption error
there is no plaintext fallback.

Metadata lookups compare `raw_id::uuid`. Each approved table needs an expression
index on `((_airbyte_raw_id::uuid))`, adjusted to its mapped raw-ID column. Secure
Postgres creates this index for new tables. Avoid changing metadata rows while
pending requests depend on their raw identities.

`AIRBYTE_STAGING_DIRECTORY` is required for read. Source and destination must
share the staging volume. The outgoing record contains only `attachment_row_id`,
`processing_token`, `bytes`, and `sha256`; references use internal UUID paths.
URLs and original filenames are excluded from outgoing records.

Use [S3 Encrypted](../destination-s3-encrypted/README.md) with completion reporting
to commit application `s3_uri`/`uploaded` state. The source never marks a row uploaded.
A new read encountering processing rows fails with `RECOVERY_REQUIRED`; the
application must reconcile the previous attempt before requeueing it. There is
no age-based claim stealing or automatic reset.

## Verification

```bash
uv run --project airbyte-integrations/connectors/source-attachment python -m unittest discover \
  -s airbyte-integrations/connectors/source-attachment/unit_tests -v
```

Database integration tests require `ATTACHMENT_TEST_DSN` pointing to an explicitly
provisioned disposable local PostgreSQL database with UTF-8 encoding and schema
creation privileges. Without it, database integration tests are skipped. The suite
creates/drops test schemas and checks queue locking, stale tokens, indexing and CLI
continuation. Other tests use local HTTP servers and public fake crypto providers.

The packaged entrypoint is installed by `uv sync`; tests invoking `.venv/bin/source-attachment`
need that environment. Local tests do not establish live provider permissions or
Platform retry/recovery guarantees. See [failure handling](DESIGN.md#failure-handling)
for the distinction between skipped files and a failed source attempt.
