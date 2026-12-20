# Paystack

This page contains the setup guide and reference information for the Paystack source connector.

## Prerequisites

- Secret Key
- Start Day
- Lookback Window

## Setup guide

### Step 1: Set up Paystack connector

1. Log into your [Airbyte Cloud](https://cloud.airbyte.io/workspaces) or Airbyte Open Source account.
2. Click **Sources** and then click **+ New source**.
3. On the Set up the source page, select **Paystack** from the Source type dropdown.
4. Enter a name for your source.
5. For **Secret Key** enter your secret key. The Paystack API key usually starts with **'sk*live*'**. You can find yours secret key [here](https://dashboard.paystack.com/#/settings/developer).
6. For **Start Date** enter UTC date and time in the format **2017-01-25T00:00:00Z**. Any data before this date will not be replicated.
7. For **Lookback Window (in days)** enter the number of days. When set, the connector will always reload data from the past N days, where N is the value set here. This is useful if your data is updated after creation.

## Supported sync modes

The Paystack source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

- Full Refresh
- Incremental

## Supported Streams

- [Customers](https://paystack.com/docs/api/customer#list) \(Incremental\)
- [Disputes](https://paystack.com/docs/api/dispute) \(Incremental\)
- [Invoices](https://paystack.com/docs/api/payment-request) \(Incremental\)
- [Refunds](https://paystack.com/docs/api/refund) \(Incremental\)
- [Settlements](https://paystack.com/docs/api/settlement) \(Incremental\)
- [Subscriptions](https://paystack.com/docs/api/subscription) \(Incremental\)
- [Transactions](https://paystack.com/docs/api/transaction) \(Incremental\)
- [Transfers](https://paystack.com/docs/api/transfer) \(Incremental\)

### Note on Incremental Syncs

The Paystack API does not allow querying objects which were updated since the last sync. Therefore, this connector uses the `createdAt` field to query for new data in your Paystack account.

If your data is updated after creation, you can use the Loockback Window option when configuring the connector to always reload data from the past N days. This will allow you to pick up updates to the data.

## Data type map

The [Paystack API](https://paystack.com/docs/api) is compatible with the [JSONSchema](https://json-schema.org/understanding-json-schema/reference/index.html) types that Airbyte uses internally \(`string`, `date-time`, `object`, `array`, `boolean`, `integer`, and `number`\), so no type conversions happen as part of this source.

### Features

| Feature                   | Supported? |
| :------------------------ | :--------- |
| Full Refresh Sync         | Yes        |
| Incremental - Append Sync | Yes        |
| Incremental - Dedupe Sync | Yes        |
| SSL connection            | Yes        |

### Performance considerations

The Paystack connector should not run into Paystack API limitations under normal usage. Please [create an issue](https://github.com/airbytehq/airbyte/issues) if you see any rate limit issues that are not automatically retried successfully.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                        |
| :------ | :--------- | :------------------------------------------------------- | :------------------------------------------------------------- |
| 1.1.32 | 2026-08-28 | [85106](https://github.com/airbytehq/airbyte/pull/85106) | End incremental `to` at now instead of today-midnight; Paystack treats `to` as exclusive so same-day records were dropped |
| 1.1.31 | 2026-06-02 | [78886](https://github.com/airbytehq/airbyte/pull/78886) | Update dependencies |
| 1.1.30 | 2026-04-28 | [77379](https://github.com/airbytehq/airbyte/pull/77379) | Update dependencies |
| 1.1.29 | 2026-04-21 | [76699](https://github.com/airbytehq/airbyte/pull/76699) | Update dependencies |
| 1.1.28 | 2026-03-31 | [75842](https://github.com/airbytehq/airbyte/pull/75842) | Update dependencies |
| 1.1.27 | 2026-03-24 | [75399](https://github.com/airbytehq/airbyte/pull/75399) | Update dependencies |
| 1.1.26 | 2026-03-10 | [74504](https://github.com/airbytehq/airbyte/pull/74504) | Update dependencies |
| 1.1.25 | 2026-02-24 | [73876](https://github.com/airbytehq/airbyte/pull/73876) | Update dependencies |
| 1.1.24 | 2026-02-17 | [73576](https://github.com/airbytehq/airbyte/pull/73576) | Update dependencies |
| 1.1.23 | 2026-02-10 | [73167](https://github.com/airbytehq/airbyte/pull/73167) | Update dependencies |
| 1.1.22 | 2026-01-20 | [71666](https://github.com/airbytehq/airbyte/pull/71666) | Update dependencies |
| 1.1.21 | 2025-12-18 | [70493](https://github.com/airbytehq/airbyte/pull/70493) | Update dependencies |
| 1.1.20 | 2025-11-25 | [69938](https://github.com/airbytehq/airbyte/pull/69938) | Update dependencies |
| 1.1.19 | 2025-11-18 | [69661](https://github.com/airbytehq/airbyte/pull/69661) | Update dependencies |
| 1.1.18 | 2025-10-29 | [68990](https://github.com/airbytehq/airbyte/pull/68990) | Update dependencies |
| 1.1.17 | 2025-10-21 | [68325](https://github.com/airbytehq/airbyte/pull/68325) | Update dependencies |
| 1.1.16 | 2025-10-14 | [67735](https://github.com/airbytehq/airbyte/pull/67735) | Update dependencies |
| 1.1.15 | 2025-10-07 | [67352](https://github.com/airbytehq/airbyte/pull/67352) | Update dependencies |
| 1.1.14 | 2025-09-30 | [66387](https://github.com/airbytehq/airbyte/pull/66387) | Update dependencies |
| 1.1.13 | 2025-09-10 | [65780](https://github.com/airbytehq/airbyte/pull/65780) | Update dependencies |
| 1.1.12 | 2025-08-23 | [65186](https://github.com/airbytehq/airbyte/pull/65186) | Update dependencies |
| 1.1.11 | 2025-08-09 | [64765](https://github.com/airbytehq/airbyte/pull/64765) | Update dependencies |
| 1.1.10 | 2025-08-02 | [64175](https://github.com/airbytehq/airbyte/pull/64175) | Update dependencies |
| 1.1.9 | 2025-07-26 | [63885](https://github.com/airbytehq/airbyte/pull/63885) | Update dependencies |
| 1.1.8 | 2025-07-19 | [63443](https://github.com/airbytehq/airbyte/pull/63443) | Update dependencies |
| 1.1.7 | 2025-07-12 | [63266](https://github.com/airbytehq/airbyte/pull/63266) | Update dependencies |
| 1.1.6 | 2025-07-05 | [62554](https://github.com/airbytehq/airbyte/pull/62554) | Update dependencies |
| 1.1.5 | 2025-06-28 | [62402](https://github.com/airbytehq/airbyte/pull/62402) | Update dependencies |
| 1.1.4 | 2025-06-21 | [61931](https://github.com/airbytehq/airbyte/pull/61931) | Update dependencies |
| 1.1.3 | 2025-06-14 | [47786](https://github.com/airbytehq/airbyte/pull/47786) | Update dependencies |
| 1.1.2 | 2024-10-28 | [47518](https://github.com/airbytehq/airbyte/pull/47518) | Update dependencies |
| 1.1.1 | 2024-08-16 | [44196](https://github.com/airbytehq/airbyte/pull/44196) | Bump source-declarative-manifest version |
| 1.1.0 | 2024-08-15 | [44101](https://github.com/airbytehq/airbyte/pull/44101) | Refactor connector to manifest-only format |
| 1.0.11 | 2024-08-12 | [43809](https://github.com/airbytehq/airbyte/pull/43809) | Update dependencies |
| 1.0.10 | 2024-08-10 | [43464](https://github.com/airbytehq/airbyte/pull/43464) | Update dependencies |
| 1.0.9 | 2024-08-03 | [43106](https://github.com/airbytehq/airbyte/pull/43106) | Update dependencies |
| 1.0.8 | 2024-07-31 | [42901](https://github.com/airbytehq/airbyte/pull/42901) | New field added for `transfers` stream |
| 1.0.7 | 2024-07-27 | [42655](https://github.com/airbytehq/airbyte/pull/42655) | Update dependencies |
| 1.0.6 | 2024-07-20 | [42323](https://github.com/airbytehq/airbyte/pull/42323) | Update dependencies |
| 1.0.5 | 2024-07-13 | [41694](https://github.com/airbytehq/airbyte/pull/41694) | Update dependencies |
| 1.0.4 | 2024-07-10 | [41424](https://github.com/airbytehq/airbyte/pull/41424) | Update dependencies |
| 1.0.3 | 2024-07-09 | [41214](https://github.com/airbytehq/airbyte/pull/41214) | Update dependencies |
| 1.0.2 | 2024-07-06 | [40783](https://github.com/airbytehq/airbyte/pull/40783) | Update dependencies |
| 1.0.1 | 2024-06-26 | [40453](https://github.com/airbytehq/airbyte/pull/40453) | Update dependencies |
| 1.0.0 | 2024-06-25 | [39395](https://github.com/airbytehq/airbyte/pull/39395) | Migrate python cdk to low code |
| 0.1.5 | 2024-06-22 | [40081](https://github.com/airbytehq/airbyte/pull/40081) | Update dependencies |
| 0.1.4 | 2024-05-20 | [38430](https://github.com/airbytehq/airbyte/pull/38430) | [autopull] base image + poetry + up_to_date |
| 0.1.3 | 2023-03-21 | [24247](https://github.com/airbytehq/airbyte/pull/24247) | Specified date formatting in specification |
| 0.1.2 | 2023-03-15 | [24085](https://github.com/airbytehq/airbyte/pull/24085) | Set additionalProperties: true, add TypeTransformer to Refunds |
| 0.1.1 | 2021-12-07 | [8582](https://github.com/airbytehq/airbyte/pull/8582) | Update connector fields title/description |
| 0.1.0 | 2021-10-20 | [7214](https://github.com/airbytehq/airbyte/pull/7214) | Add Paystack source connector |

</details>
