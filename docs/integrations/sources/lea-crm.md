# Lea CRM

<HideInUI>

This page contains the setup guide and reference information for the [Lea CRM](https://www.leacrm.com/) source connector.

</HideInUI>

[Lea CRM](https://www.leacrm.com/) is a European CRM for small and mid-sized businesses. This connector reads contacts, organizations, deals, activities, users, pipelines and custom field definitions from the [Lea CRM public API](https://app.leacrm.com/docs/api), a REST API that returns JSON and is described by an [OpenAPI 3.1 document](https://app.leacrm.com/api/v1/openapi.json).

## Prerequisites

- A Lea CRM account with API access. The API is included in the Pro and Business plans. A Lea CRM sandbox, which any account can create under **Settings → Integrations**, also has API access.
- A Lea CRM API token. Tokens are created by an owner or an admin of the account. The `read` scope is enough for this connector.
- Optionally, a start date. In incremental syncs, only records created on or after this date are read.

## Setup guide

### Create a Lea CRM API token

1. In Lea CRM, open **Settings** and go to **Integrations**.
2. In the **API tokens** section, click **New token**.
3. Enter a name, such as `Airbyte`, and select the `read` scope.
4. Click **Create token** and copy the token. It starts with `crm_` and is shown only once.

To read a sandbox instead of your live data, create the token in the sandbox. Both use the same API address.

### Set up the Lea CRM connector in Airbyte

#### For Airbyte Cloud:

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. Click Sources and then click + New source.
3. On the Set up the source page, select Lea CRM from the Source type dropdown.
4. Enter a name for the Lea CRM connector.
5. Enter your **API token**.
6. Optionally, enter a **Start date**.
7. Click **Set up source**.

#### For Airbyte Open Source:

1. Navigate to the Airbyte Open Source dashboard.
2. Click Sources and then click + New source.
3. On the Set up the source page, select Lea CRM from the Source type dropdown.
4. Enter a name for the Lea CRM connector.
5. Enter your **API token**.
6. Optionally, enter a **Start date**.
7. Click **Set up source**.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_token` | `string` | API token. Lea CRM API token, which starts with `crm_`. Create it in Lea CRM under Settings > Integrations > API tokens. The `read` scope is enough. |  |
| `start_date` | `string` | Start date. UTC date and time in the format YYYY-MM-DDTHH:mm:ssZ. In incremental syncs, only contacts, organizations, deals and activities created on or after this date are read. If not set, all records are read. |  |

## Supported sync modes

The Lea CRM source connector supports the following [sync modes](https://docs.airbyte.com/cloud/core-concepts#connection-sync-modes):

| Feature | Supported? |
| :--- | :--- |
| Full Refresh Sync | Yes |
| Incremental Sync | Yes, for the streams marked below |
| Namespaces | No |

## Supported Streams

| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| contacts | id | Cursor | ✅ | ✅ |
| organizations | id | Cursor | ✅ | ✅ |
| deals | id | Cursor | ✅ | ✅ |
| activities | id | Cursor | ✅ | ✅ |
| users | id | No pagination | ✅ | ❌ |
| pipelines | id | No pagination | ✅ | ❌ |
| custom_fields | entityType, key | No pagination | ✅ | ❌ |

- `deals` returns deals of every status (open, won and lost), each with its stage, contact and organization.
- `pipelines` returns each pipeline with its stages.
- `custom_fields` returns the definitions of the custom fields. The values filled on contacts, organizations and deals come in the `customFields` object of each record, keyed by the field key.

### Incremental syncs

The Lea CRM API lists records newest first and cannot filter them by date. Incremental syncs use this order: the connector reads pages from the newest record and stops when it reaches records it has already read, using the `createdAt` field as the cursor.

This means an incremental sync picks up **newly created** records. It does not detect changes made to a record after it was first synced, and it does not detect deleted records. To pick up changes, run a Full Refresh sync. Records at the exact cursor value can be sent again on the next sync, so use the primary key to deduplicate in your destination.

## Performance considerations

- Lea CRM allows 120 requests per minute per token, and a daily quota per token that depends on the plan (2,000 calls on Pro, 5,000 on Business, according to the [API documentation](https://app.leacrm.com/docs/api)). The connector reads 100 records per request and keeps below 100 requests per minute.
- When Lea CRM answers `429 Too Many Requests`, the connector waits for the time given in the `Retry-After` header and retries. If the wait is longer than 2 minutes, which is the case when the daily quota is used up, the sync stops with an error instead of waiting. Run it again after the quota resets.

## Limitations & Troubleshooting

- Notes, bookings, email templates, webhook subscriptions and Lea Desk tickets are not available yet. The Lea CRM API lists notes only for one deal or one contact at a time, which does not fit a stream that reads a whole account.
- A `401` error means the token is wrong or has been revoked. A `403` error means the account has no API access (check the plan), the token lacks the `read` scope, or the account is suspended.
- Data in a Lea CRM sandbox is demo data, and nothing real is sent from it.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request | Subject        |
|---------|------------|--------------|----------------|
| 0.0.1   | 2026-11-30 | [94085](https://github.com/airbytehq/airbyte/pull/94085) | Initial release |

</details>
