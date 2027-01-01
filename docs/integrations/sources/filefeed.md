# FileFeed

[FileFeed](https://filefeed.io) is hosted SFTP with file feeds. Each of your clients gets an SFTP login or an email inbox, called a connection. A pipeline maps the CSV and Excel files of a connection onto a schema. Each processed file is a pipeline run. This connector syncs the processed rows of those runs, the record of every file that arrived, and the setup around them: connections, pipelines, schemas, and webhooks.

## Prerequisites

- A FileFeed account.
- Your **API key**. Find it in the FileFeed dashboard under **My Account** > **Security Settings** > **Reveal API Key**. The key gives access to one workspace.

## Setup guide

1. In Airbyte, create a new source and select **FileFeed**.
2. Enter your **API key**.
3. Optional: enter a **Start date**. Pipeline runs, their rows, file arrivals, and webhook deliveries older than this date are not read.
4. Select **Set up source**. The connection check lists your connections, so it fails if the key is wrong.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API key. Your FileFeed API key, sent as the `x-api-key` header. | |
| `start_date` | `string` | Start date. UTC date and time, for example `2026-01-01T00:00:00Z`. Older runs, rows, arrivals, and deliveries are not read. Leave empty to read everything. | |

## Streams

All endpoints are under `https://api.sftpsync.io`. Every request is a `GET`.

| Stream Name | Endpoint | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|----------|-------------|------------|--------------------|----------------------|
| `connections` | `/connections` | id | No pagination | ✅ | ❌ |
| `pipelines` | `/pipelines` | id | No pagination | ✅ | ❌ |
| `schemas` | `/schemas` | id | No pagination | ✅ | ❌ |
| `webhooks` | `/webhooks` | id | No pagination | ✅ | ❌ |
| `pipeline_runs` | `/pipeline-runs` | id | Page number (100) | ✅ | ✅ |
| `pipeline_run_rows` | `/files/pipeline-runs/{id}` | None | Offset (10000) | ✅ | ✅ |
| `file_arrivals` | `/storage-events` | id | Cursor (200) | ✅ | ✅ |
| `webhook_deliveries` | `/webhooks/deliveries` | id | Page number (100) | ✅ | ✅ |

Records are synced as the API returns them. Field names are in camel case, as in the API.

### Stream notes

- `pipeline_run_rows` is the processed data. Each record is one processed row, with the run it was read for. The fields are in the table below.
- `pipeline_run_rows` asks for the rows of the runs that have a pipeline and the status `completed`, `delivered`, or `acknowledged`. A run that failed has no rows. A run whose pipeline was deleted can no longer be read.
- `pipeline_runs` in the API names the connection `clientId`. It is the `id` of a record in `connections`.
- `file_arrivals` records a file when it arrives in the storage of a connection. It does not record sign-ins, downloads, or deletions. The stream is empty when the activity log is not enabled for your workspace.
- `webhook_deliveries` has one record per attempt to call a webhook. Its `statusCode` is 0 when the receiver gave no answer.
- `connections` holds the SSH public keys of a hosted SFTP login in `awsPublicKey`. Public keys are not secrets.

### Row fields

| Field | Description |
|-------|-------------|
| `pipelineRunId` | The run the row was read for. |
| `pipelineId` | The pipeline that processed the file. |
| `connectionId` | The connection the file came from. |
| `filename` | The name of the file of the run. |
| `pipelineRunProcessedAt` | When the run finished. This is the cursor. |
| `row` | The row as an object. Its fields are the fields of the pipeline's schema. |

The fields of a row differ from pipeline to pipeline, so the row is kept whole in `row`. Unpack it in your destination, per `pipelineId`.

### Incremental sync

- `pipeline_runs` uses `updatedAt` as its cursor. The API has no time filter on this list, so every sync reads the whole list and emits the runs whose `updatedAt` is newer than the cursor. A run that moves from `processing` to `completed`, or to `acknowledged`, is emitted again with its new status. A run that changes after the sync started is left for the next sync. This holds for a full refresh too, so such a run is missing until the next one. When a pipeline is deleted, the `updatedAt` of its runs does not move, so that change shows only after a full refresh.
- `pipeline_run_rows` asks for the rows of each finished run once. A run that finished less than a minute before the sync started, or during it, is left for the next sync.
- `file_arrivals` uses `detectedAt` as its cursor and asks the API for arrivals from that time on.
- `webhook_deliveries` uses `timestamp` as its cursor. The API returns the newest delivery first, so a sync stops at the first delivery it has read before.
- `pipeline_runs`, `file_arrivals`, and `webhook_deliveries` read one minute back from the cursor. A record from that minute can be emitted twice. Use a sync mode with deduplication if that matters to you.
- `pipeline_runs` and `webhook_deliveries` are read page by page, newest first. When a record is added while a sync reads the pages, one record can be emitted twice. When a record is deleted during that time, one record can be skipped, in these two streams and in `pipeline_run_rows`. A full refresh reads it.

### Error handling

- 401 and 403 fail the sync as a configuration error.
- 429 and 5xx are retried up to 5 times. The connector waits as long as the `Retry-After` header of the response says, and backs off exponentially when there is none.
- Any other error on a list fails the sync, so a failed request never looks like an empty workspace.
- In `pipeline_run_rows`, a run with no processed file is skipped and the sync goes on. Any other error on the rows of a run fails the sync, after the retries when the error can pass, so the next sync asks for that run again.

### Secrets

The routes this connector reads do not return the password or the private key of a connection, or the signing secret of a webhook. The connector also leaves out the custom headers of a webhook, because they can hold credentials. The URL of a webhook is synced as it is in `webhooks`, `pipelines`, and `webhook_deliveries`, and such a URL can hold a token.

## Limitations

- `pipeline_run_rows` has no primary key, because a row has no identifier. Use **Incremental | Append** or **Full Refresh | Overwrite**. Deduplication is not available for this stream. After a failed sync, the next sync reads again the runs whose rows were already emitted, so in append mode those rows are in the destination twice.
- FileFeed keeps the processed rows by pipeline and by the name of the file, so when two files of a pipeline have the same name, each of their runs returns the rows of the newer file. Give each file its own name, for example with a date in it, or expect the rows of the newest file.
- When the rows of one run cannot be read for a reason that stays, for example a processed file that is too large for the API, `pipeline_run_rows` fails on every sync. The sync then takes longer, because each failing run is retried for about five minutes. In an incremental sync you can go on without that run: set the **Start date** to a time after it finished. Older data that was not synced yet is then left out, in all four incremental streams. With a full refresh, everything older than the start date is left out.
- While a pipeline is being renamed, its files move. A run that is read in that moment can be skipped, or can miss its last rows. A full refresh after the rename reads it.
- `connections`, `pipelines`, `schemas`, and `webhooks` are snapshots of the current state. A deleted record stays in your destination unless you sync with **Full Refresh | Overwrite**.
- `file_arrivals` goes back as far as FileFeed keeps the activity log.
- A full refresh of `pipeline_run_rows` makes at least one request per run.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.1.0 | 2027-01-01 | [PULL_REQUEST_NUMBER](https://github.com/airbytehq/airbyte/pull/PULL_REQUEST_NUMBER) | New Source: FileFeed |

</details>
