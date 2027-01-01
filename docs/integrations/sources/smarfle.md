# Smarfle

The Smarfle source syncs customers, jobs, invoices and services from [Smarfle](https://www.smarfle.com), field service software for home service businesses such as pest control, cleaning, lawn care, HVAC and plumbing. Each stream syncs incrementally on the record's last change.

## Prerequisites

- A Smarfle account on any plan or in its trial. API access is included, and reading data is free.
- A Smarfle API key. Only the owner of the account can create one.

## Setup guide

### Set up Smarfle

1. In Smarfle, go to **Company Settings** > **Integrations** > **API keys**.
2. Click **Create API key** and choose **Read only**. The connector never writes to Smarfle.
3. Copy the key. Smarfle shows it once.

<HideInUI>

### Set up the Smarfle connector in Airbyte

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account or open your self-managed Airbyte instance.
2. Click **Sources** and then click **+ New source**.
3. On the Set up the source page, select **Smarfle** from the Source type dropdown.
4. Enter a name for the Smarfle connector.
5. Enter the **API Key**.
6. Optionally, set **Start Date**.
7. Click **Set up source**.

</HideInUI>

## Connector settings

| Input | Type | Description | Default |
| --- | --- | --- | --- |
| `api_key` | `string` | API key of your Smarfle account, sent as a Bearer token. A read-only key is enough. | |
| `start_date` | `string` | Only records changed on or after this date are synced on the first sync. UTC, with a `Z` suffix. | `2020-01-01T00:00:00Z` |

## Supported sync modes

The Smarfle source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

- [Full Refresh - Overwrite](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-overwrite/)
- [Full Refresh - Append](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-append)
- [Incremental - Append](https://docs.airbyte.com/understanding-airbyte/connections/incremental-append)
- [Incremental - Append + Deduped](https://docs.airbyte.com/understanding-airbyte/connections/incremental-append-deduped)

## Supported streams

| Stream | Endpoint | Primary key | Cursor | Joins to |
| --- | --- | --- | --- | --- |
| customers | `GET /customers` | `id` | `updated_at` | |
| jobs | `GET /jobs` | `id` | `updated_at` | `customers` on `customer_id`, `services` on `service_id` |
| invoices | `GET /invoices` | `id` | `updated_at` | `customers` on `customer_id`, `jobs` on `job_id` |
| services | `GET /services` | `id` | `updated_at` | |

The fields of every stream are described in the [Smarfle API documentation](https://www.smarfle.com/docs/api).

### Notes

- Each incremental sync reads the last hour before the saved cursor again, so a record that changed while the previous sync was running is not missed. Use **Incremental - Append + Deduped** to keep one row per record.
- Records deleted in Smarfle are not reported. Use **Full Refresh - Overwrite** if you need deletions to show in the destination.
- `invoices` has the totals of each invoice, not its line items.
- Amounts are in US dollars. `scheduled_date` and `scheduled_time` are in the time zone of the business, all other times are in UTC.

## Limitations and troubleshooting

### Rate limits

Smarfle allows 120 calls a minute per API key. The connector reads 100 records per call, and waits and retries when it reaches the limit.

### Errors

- **Smarfle rejected the API key**: the key is wrong or was revoked. Create a new one.
- **This Smarfle account cannot use the API**: the trial or plan of the account has ended, or the account is not active.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| --- | --- | --- | --- |
| 0.1.0 | 2027-01-01 | [PRNUMBER](https://github.com/airbytehq/airbyte/pull/PRNUMBER) | New Source: Smarfle |

</details>
