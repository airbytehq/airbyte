# Spotify Ads

Spotify Ads Connector
Extract campaign performance data from Spotify&#39;s advertising platform
This connector syncs advertising data from Spotify&#39;s Partner API, enabling you to analyze campaign performance metrics and optimize your Spotify advertising strategy. Perfect for marketers, agencies, and businesses running audio and video advertising campaigns on Spotify.
Available Data

Ad Accounts: Basic account information and settings
Campaigns: Campaign details, names, and status
Campaign Performance: Daily metrics including:

Standard metrics: impressions, clicks, spend, CTR, reach, frequency
Audio-specific: streams, listeners, new listeners, paid listens
Video metrics: video views, expands, completion rates
Advanced: conversion rates, intent rates, frequency metrics



Requirements

Spotify Developer application with Partner API access
OAuth 2.0 credentials (Client ID, Client Secret, Refresh Token)
One or more valid Spotify Ad Account IDs

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `client_id` | `string` | Client ID. The Client ID of your Spotify Developer application. |  |
| `client_secret` | `string` | Client Secret. The Client Secret of your Spotify Developer application. |  |
| `refresh_token` | `string` | Refresh Token. The Refresh Token obtained from the initial OAuth 2.0 authorization flow. |  |
| `ad_account_id` | `string` | Ad Account ID. The ID of a single Spotify Ad Account to sync data from. To sync several accounts, use Ad Account IDs instead. Set at least one of the two; if both are set, every listed account is synced. |  |
| `ad_account_ids` | `array` | Ad Account IDs. The IDs of the Spotify Ad Accounts to sync data from. Every account must be accessible with the credentials above. |  |
| `start_date` | `string` | Start Date. The date to start syncing data from, in YYYY-MM-DD format. |  |
| `fields` | `array` | Report Fields. List of fields to include in the campaign performance report. Choose from available metrics. | [IMPRESSIONS, CLICKS, SPEND, CTR, REACH, FREQUENCY, COMPLETION_RATE] |

### Syncing several ad accounts

List the accounts in `ad_account_ids`. If you also set `ad_account_id`, it's added to the list, and an account listed twice is synced once. Records in `campaigns` and `campaign_performance` have an `ad_account_id` field that says which account they came from.

- The connection check reads only the first account. If the credentials can't access another listed account, the sync fails with a `403` error that names that account.
- If you add an account to an existing connection, its `campaign_performance` history starts from the most recent day the connection has already synced, not from the start date. To load the new account's earlier data, [refresh](https://docs.airbyte.com/platform/operator-guides/refreshes) the `campaign_performance` stream.

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| ad_accounts | id | No pagination | ✅ |  ❌  |
| campaigns | id | DefaultPaginator | ✅ |  ❌  |
| campaign_performance | day.campaign_id | DefaultPaginator | ✅ |  ✅  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.1.1 | 2026-12-15 | [94473](https://github.com/airbytehq/airbyte/pull/94473) | Update the Airbyte CDK to 7.51.2 |
| 0.1.0 | 2026-12-15 | [90128](https://github.com/airbytehq/airbyte/pull/90128) | Support syncing multiple ad accounts in one connection |
| 0.0.51 | 2026-12-15 | [94343](https://github.com/airbytehq/airbyte/pull/94343) | Declare record schemas for all streams, including the primary key and cursor fields, so typed destinations can create columns and deduplicate |
| 0.0.50 | 2026-12-09 | [94348](https://github.com/airbytehq/airbyte/pull/94348) | Stop emitting `0` for `campaign_performance` metrics that the report row doesn't return.  |
| 0.0.49 | 2026-11-10 | [91740](https://github.com/airbytehq/airbyte/pull/91740) | Update dependencies |
| 0.0.48 | 2026-11-03 | [90767](https://github.com/airbytehq/airbyte/pull/90767) | Update dependencies |
| 0.0.47 | 2026-10-20 | [89436](https://github.com/airbytehq/airbyte/pull/89436) | Update dependencies |
| 0.0.46 | 2026-10-13 | [88823](https://github.com/airbytehq/airbyte/pull/88823) | Update dependencies |
| 0.0.45 | 2026-10-06 | [88081](https://github.com/airbytehq/airbyte/pull/88081) | Update dependencies |
| 0.0.44 | 2026-09-29 | [87382](https://github.com/airbytehq/airbyte/pull/87382) | Update dependencies |
| 0.0.43 | 2026-09-22 | [86849](https://github.com/airbytehq/airbyte/pull/86849) | Update dependencies |
| 0.0.42 | 2026-09-15 | [86246](https://github.com/airbytehq/airbyte/pull/86246) | Update dependencies |
| 0.0.41 | 2026-09-08 | [85696](https://github.com/airbytehq/airbyte/pull/85696) | Update dependencies |
| 0.0.40 | 2026-08-18 | [84782](https://github.com/airbytehq/airbyte/pull/84782) | Update dependencies |
| 0.0.39 | 2026-08-11 | [84135](https://github.com/airbytehq/airbyte/pull/84135) | Update dependencies |
| 0.0.38 | 2026-08-04 | [83639](https://github.com/airbytehq/airbyte/pull/83639) | Update dependencies |
| 0.0.37 | 2026-07-28 | [83128](https://github.com/airbytehq/airbyte/pull/83128) | Update dependencies |
| 0.0.36 | 2026-07-21 | [82593](https://github.com/airbytehq/airbyte/pull/82593) | Update dependencies |
| 0.0.35 | 2026-07-14 | [81987](https://github.com/airbytehq/airbyte/pull/81987) | Update dependencies |
| 0.0.34 | 2026-06-30 | [81254](https://github.com/airbytehq/airbyte/pull/81254) | Update dependencies |
| 0.0.33 | 2026-06-23 | [80619](https://github.com/airbytehq/airbyte/pull/80619) | Update dependencies |
| 0.0.32 | 2026-06-16 | [80008](https://github.com/airbytehq/airbyte/pull/80008) | Update dependencies |
| 0.0.31 | 2026-06-09 | [79472](https://github.com/airbytehq/airbyte/pull/79472) | Update dependencies |
| 0.0.30 | 2026-06-02 | [78962](https://github.com/airbytehq/airbyte/pull/78962) | Update dependencies |
| 0.0.29 | 2026-04-28 | [77452](https://github.com/airbytehq/airbyte/pull/77452) | Update dependencies |
| 0.0.28 | 2026-04-21 | [76754](https://github.com/airbytehq/airbyte/pull/76754) | Update dependencies |
| 0.0.27 | 2026-03-31 | [75886](https://github.com/airbytehq/airbyte/pull/75886) | Update dependencies |
| 0.0.26 | 2026-03-17 | [75087](https://github.com/airbytehq/airbyte/pull/75087) | Update dependencies |
| 0.0.25 | 2026-03-10 | [74571](https://github.com/airbytehq/airbyte/pull/74571) | Update dependencies |
| 0.0.24 | 2026-02-24 | [73983](https://github.com/airbytehq/airbyte/pull/73983) | Update dependencies |
| 0.0.23 | 2026-02-17 | [73468](https://github.com/airbytehq/airbyte/pull/73468) | Update dependencies |
| 0.0.22 | 2026-02-10 | [73093](https://github.com/airbytehq/airbyte/pull/73093) | Update dependencies |
| 0.0.21 | 2026-02-03 | [72745](https://github.com/airbytehq/airbyte/pull/72745) | Update dependencies |
| 0.0.20 | 2026-01-20 | [72143](https://github.com/airbytehq/airbyte/pull/72143) | Update dependencies |
| 0.0.19 | 2026-01-14 | [71599](https://github.com/airbytehq/airbyte/pull/71599) | Update dependencies |
| 0.0.18 | 2025-12-18 | [70633](https://github.com/airbytehq/airbyte/pull/70633) | Update dependencies |
| 0.0.17 | 2025-11-25 | [70045](https://github.com/airbytehq/airbyte/pull/70045) | Update dependencies |
| 0.0.16 | 2025-11-18 | [69583](https://github.com/airbytehq/airbyte/pull/69583) | Update dependencies |
| 0.0.15 | 2025-10-29 | [68810](https://github.com/airbytehq/airbyte/pull/68810) | Update dependencies |
| 0.0.14 | 2025-10-21 | [68493](https://github.com/airbytehq/airbyte/pull/68493) | Update dependencies |
| 0.0.13 | 2025-10-14 | [67737](https://github.com/airbytehq/airbyte/pull/67737) | Update dependencies |
| 0.0.12 | 2025-10-07 | [67450](https://github.com/airbytehq/airbyte/pull/67450) | Update dependencies |
| 0.0.11 | 2025-09-30 | [66896](https://github.com/airbytehq/airbyte/pull/66896) | Update dependencies |
| 0.0.10 | 2025-09-23 | [66270](https://github.com/airbytehq/airbyte/pull/66270) | Update dependencies |
| 0.0.9 | 2025-09-09 | [66128](https://github.com/airbytehq/airbyte/pull/66128) | Update dependencies |
| 0.0.8 | 2025-08-24 | [65466](https://github.com/airbytehq/airbyte/pull/65466) | Update dependencies |
| 0.0.7 | 2025-08-10 | [64817](https://github.com/airbytehq/airbyte/pull/64817) | Update dependencies |
| 0.0.6 | 2025-08-03 | [64468](https://github.com/airbytehq/airbyte/pull/64468) | Update dependencies |
| 0.0.5 | 2025-07-12 | [63080](https://github.com/airbytehq/airbyte/pull/63080) | Update dependencies |
| 0.0.4 | 2025-07-05 | [62741](https://github.com/airbytehq/airbyte/pull/62741) | Update dependencies |
| 0.0.3 | 2025-06-28 | [62277](https://github.com/airbytehq/airbyte/pull/62277) | Update dependencies |
| 0.0.2 | 2025-06-21 | [61807](https://github.com/airbytehq/airbyte/pull/61807) | Update dependencies |
| 0.0.1 | 2025-06-16 | | Initial release by [@Magistah](https://github.com/Magistah) via Connector Builder |

</details>
