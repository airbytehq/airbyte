# Orb

## Overview

The Orb source supports both Full Refresh and Incremental syncs. For incremental syncs, this source
will only read and output new records. See [Note on Incremental Syncs](#note-on-incremental-syncs) for the field that each stream uses.

### Output schema

This Source is capable of syncing the following core resources, each of which has a separate Stream. Note that all of the streams are incremental:

- [Subscriptions](https://docs.withorb.com/reference/list-subscriptions)
- [Plans](https://docs.withorb.com/reference/list-plans)
- [Customers](https://docs.withorb.com/reference/list-customers)
- [Credits Ledger Entries](https://docs.withorb.com/reference/fetch-customer-credits-ledger)
- [Subscription Usage](https://docs.withorb.com/reference/fetch-subscription-usage)
- [Invoices](https://docs.withorb.com/api-reference/invoice/list-invoices): issued, paid, synced and void invoices. Draft invoices are not included.

As a caveat, the Credits Ledger Entries must read all Customers for an incremental sync, but will only incrementally return new ledger entries for each customers.

Similarily, the Subscription Usage stream must read all Subscriptions for an incremental sync (and all Plans if using the optional `subscription_usage_grouping_key`), but will only incrementally return new usage entries for each subscription.

### Note on Incremental Syncs

The Orb API does not allow querying objects based on an `updated_at` time. Therefore, this connector uses the `created_at` field (or the `timeframe_start` field in the Subscription Usage stream, and the `invoice_date` field in the Invoices stream) to query for new data since the last sync.

In order to capture data that has been updated after creation, please run a periodic Full Refresh. For example, an incremental sync does not read an invoice again if it becomes void after the sync, unless its `invoice_date` is in the lookback window.

### Features

| Feature                   | Supported? |
| :------------------------ | :--------- |
| Full Refresh Sync         | Yes        |
| Incremental - Append Sync | Yes        |
| Incremental - Dedupe Sync | Yes        |
| SSL connection            | Yes        |

### Performance considerations

To stay below the [Orb rate limits](https://docs.withorb.com/api-reference/rate-limits), the connector sends at most 9 requests per second to the credits ledger endpoint and at most 9 requests per second to the subscription usage endpoint. It retries a request that Orb rejects with a rate limit error up to 10 times, and waits for the time that Orb gives in the `Retry-After` header.

The Credits Ledger Entries stream sends at least one request for each customer on every sync, so its duration grows with the number of customers. At 9 requests per second, 10,000 customers take about 20 minutes.

Please [create an issue](https://github.com/airbytehq/airbyte/issues) if you see any rate limit issues that are not automatically retried successfully.

:::warning
The `credit_ledger_entries` stream will now include `events` data. This upgrade uses the `created_at` timestamps from the `credits` to establish a 30-day timeframe, with the earliest `created_at` as the starting point. This restriction is set by the Orb API.
:::

:::info
If you are using the `start_date` and `end_date` parameter with the `credit_ledger_entries` stream it will sync all customers created during the that time window. It isn't possible to query data directly to `credit_ledger_entries`. The connector need to retrieve data from customers first to ingest the credit data.
:::

## Getting started

### Requirements

- Orb Account
- Orb API Key

### Setup guide

Please reach out to the Orb team at [team@withorb.com](mailto:team@withorb.com) to request
an Orb Account and API Key.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                                                                                                                               |
|---------|------------| -------------------------------------------------------- |-----------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 2.1.26 | 2026-12-23 | [94622](https://github.com/airbytehq/airbyte/pull/94622) | Fix the `invoices` stream: read void invoices again. They were missing since version 2.0.0. Refresh the `invoices` stream to get void invoices from before the last sync |
| 2.1.25 | 2026-12-22 | [94605](https://github.com/airbytehq/airbyte/pull/94605) | Read `credits_ledger_entries` faster with a third worker, and limit ledger and subscription usage requests to 9 per second each, and retry them up to 10 times |
| 2.1.24 | 2026-12-16 | [91425](https://github.com/airbytehq/airbyte/pull/91425) | Upgrade to source-declarative-manifest 7.51.2 and fix the `subscription_usage` stream: read usage for all subscriptions, emit one record per day with usage, request usage in 30-day windows, and apply `end_date` |
| 2.1.23 | 2026-10-27 | [78910](https://github.com/airbytehq/airbyte/pull/78910) | Update dependencies |
| 2.1.22 | 2025-05-24 | [60516](https://github.com/airbytehq/airbyte/pull/60516) | Update dependencies |
| 2.1.21 | 2025-05-10 | [60083](https://github.com/airbytehq/airbyte/pull/60083) | Update dependencies |
| 2.1.20 | 2025-05-04 | [59524](https://github.com/airbytehq/airbyte/pull/59524) | Update dependencies |
| 2.1.19 | 2025-04-27 | [59063](https://github.com/airbytehq/airbyte/pull/59063) | Update dependencies |
| 2.1.18 | 2025-04-19 | [58508](https://github.com/airbytehq/airbyte/pull/58508) | Update dependencies |
| 2.1.17 | 2025-04-12 | [57888](https://github.com/airbytehq/airbyte/pull/57888) | Update dependencies |
| 2.1.16 | 2025-04-05 | [57304](https://github.com/airbytehq/airbyte/pull/57304) | Update dependencies |
| 2.1.15 | 2025-03-29 | [56758](https://github.com/airbytehq/airbyte/pull/56758) | Update dependencies |
| 2.1.14 | 2025-03-22 | [56230](https://github.com/airbytehq/airbyte/pull/56230) | Update dependencies |
| 2.1.13 | 2025-03-08 | [55552](https://github.com/airbytehq/airbyte/pull/55552) | Update dependencies |
| 2.1.12 | 2025-03-01 | [55033](https://github.com/airbytehq/airbyte/pull/55033) | Update dependencies |
| 2.1.11 | 2025-02-23 | [54564](https://github.com/airbytehq/airbyte/pull/54564) | Update dependencies |
| 2.1.10 | 2025-02-15 | [54019](https://github.com/airbytehq/airbyte/pull/54019) | Update dependencies |
| 2.1.9 | 2025-02-08 | [53476](https://github.com/airbytehq/airbyte/pull/53476) | Update dependencies |
| 2.1.8 | 2025-02-01 | [53005](https://github.com/airbytehq/airbyte/pull/53005) | Update dependencies |
| 2.1.7 | 2025-01-25 | [52516](https://github.com/airbytehq/airbyte/pull/52516) | Update dependencies |
| 2.1.6 | 2025-01-18 | [51886](https://github.com/airbytehq/airbyte/pull/51886) | Update dependencies |
| 2.1.5 | 2025-01-11 | [51350](https://github.com/airbytehq/airbyte/pull/51350) | Update dependencies |
| 2.1.4 | 2024-12-28 | [50741](https://github.com/airbytehq/airbyte/pull/50741) | Update dependencies |
| 2.1.3 | 2024-12-21 | [50228](https://github.com/airbytehq/airbyte/pull/50228) | Update dependencies |
| 2.1.2 | 2024-12-14 | [49693](https://github.com/airbytehq/airbyte/pull/49693) | Update dependencies |
| 2.1.1 | 2024-12-12 | [48296](https://github.com/airbytehq/airbyte/pull/48296) | Update dependencies |
| 2.1.0 | 2024-10-23 | [47288](https://github.com/airbytehq/airbyte/pull/47288) | Migrate to manifest only format |
| 2.0.14 | 2024-10-29 | [46770](https://github.com/airbytehq/airbyte/pull/46770) | Update dependencies |
| 2.0.13 | 2024-10-05 | [46395](https://github.com/airbytehq/airbyte/pull/46395) | Update dependencies |
| 2.0.12 | 2024-09-28 | [45785](https://github.com/airbytehq/airbyte/pull/45785) | Update dependencies |
| 2.0.11 | 2024-09-14 | [45472](https://github.com/airbytehq/airbyte/pull/45472) | Update dependencies |
| 2.0.10 | 2024-09-07 | [45212](https://github.com/airbytehq/airbyte/pull/45212) | Update dependencies |
| 2.0.9 | 2024-08-24 | [44626](https://github.com/airbytehq/airbyte/pull/44626) | Update dependencies |
| 2.0.8 | 2024-08-10 | [43601](https://github.com/airbytehq/airbyte/pull/43601) | Update dependencies |
| 2.0.7 | 2024-08-03 | [43163](https://github.com/airbytehq/airbyte/pull/43163) | Update dependencies |
| 2.0.6 | 2024-07-20 | [42198](https://github.com/airbytehq/airbyte/pull/42198) | Update dependencies |
| 2.0.5 | 2024-07-13 | [41720](https://github.com/airbytehq/airbyte/pull/41720) | Update dependencies |
| 2.0.4 | 2024-07-10 | [41386](https://github.com/airbytehq/airbyte/pull/41386) | Update dependencies |
| 2.0.3 | 2024-07-09 | [41090](https://github.com/airbytehq/airbyte/pull/41090) | Update dependencies |
| 2.0.2 | 2024-07-06 | [40826](https://github.com/airbytehq/airbyte/pull/40826) | Update dependencies |
| 2.0.1 | 2024-06-29 | [40541](https://github.com/airbytehq/airbyte/pull/40541) | Update dependencies |
| 2.0.0 | 2024-06-24 | [40227](https://github.com/airbytehq/airbyte/pull/40227) | Migrate connector to Low Code. Update data type of credit_block_per_unit_cost_basis field in credits_ledger_entries stream to match return type from the upstream API |
| 1.2.4 | 2024-06-22 | [40004](https://github.com/airbytehq/airbyte/pull/40004) | Update dependencies |
| 1.2.3 | 2024-06-04 | [39015](https://github.com/airbytehq/airbyte/pull/39015) | [autopull] Upgrade base image to v1.2.1 |
| 1.2.2 | 2024-04-19 | [37211](https://github.com/airbytehq/airbyte/pull/37211) | Updating to 0.80.0 CDK |
| 1.2.1 | 2024-04-12 | [37211](https://github.com/airbytehq/airbyte/pull/37211) | schema descriptions |
| 1.2.0   | 2024-03-19 | [x](https://github.com/airbytehq/airbyte/pull/x)         | Expose `end_date`parameter                                                                                                                                            |
| 1.1.2   | 2024-03-13 | [x](https://github.com/airbytehq/airbyte/pull/x)         | Fix window to 30 days for events query timesframe start and query                                                                                                     |
| 1.1.1   | 2024-02-07 | [35005](https://github.com/airbytehq/airbyte/pull/35005) | Pass timeframe_start, timeframe_end to events query                                                                                                                   |
| 1.1.0   | 2023-03-03 | [24567](https://github.com/airbytehq/airbyte/pull/24567) | Add Invoices incremental stream merged from [#24737](https://github.com/airbytehq/airbyte/pull/24737)                                                                 |
| 1.0.0   | 2023-02-02 | [21951](https://github.com/airbytehq/airbyte/pull/21951) | Add SubscriptionUsage stream, and made `start_date` a required field                                                                                                  |
| 0.1.4   | 2022-10-07 | [17761](https://github.com/airbytehq/airbyte/pull/17761) | Fix bug with enriching ledger entries with multiple credit blocks                                                                                                     |
| 0.1.3   | 2022-08-26 | [16017](https://github.com/airbytehq/airbyte/pull/16017) | Add credit block id to ledger entries                                                                                                                                 |
| 0.1.2   | 2022-04-20 | [11528](https://github.com/airbytehq/airbyte/pull/11528) | Add cost basis to ledger entries, update expiration date, sync only committed entries                                                                                 |
| 0.1.1   | 2022-03-03 | [10839](https://github.com/airbytehq/airbyte/pull/10839) | Support ledger entries with numeric properties + schema fixes                                                                                                         |
| 0.1.0   | 2022-02-01 |                                                          | New Source: Orb                                                                                                                                                       |
| :---    | :---       | :---                                                     | :---                                                                                                                                                                  |

</details>
