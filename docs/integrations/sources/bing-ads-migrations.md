# Bing Ads Migration Guide

import MigrationGuide from '@site/static/_migration_guides_upgrade_guide.md';

## Upgrading to 4.0.0

Version 4.0.0 removes two advertiser-editable settings from the primary keys of some report streams. In 3.0.0 these settings were added to the keys along with every other requested column. Microsoft reports the current value of these settings, not the value on the day of the data. When you edited one, the next sync re-pulled the days in the lookback window with the new value, which made a new key. Append + Deduped then kept both the old row and the new row, so impressions, clicks and spend were counted twice on those days. This only affected connections with a **Lookback window** above 0.

The columns removed from the primary keys are:

| Report                                   | Columns removed from the primary key   |
| ---------------------------------------- | -------------------------------------- |
| `campaign_performance_report`            | `CustomParameters`                     |
| `ad_group_performance_report`            | `CustomParameters`                     |
| `ad_group_impression_performance_report` | `CustomParameters`                     |
| `keyword_performance_report`             | `CustomParameters`, `BidStrategyType`  |

Each change applies to the `_hourly`, `_daily`, `_weekly` and `_monthly` streams of that report. The columns are still synced; they are no longer part of the primary key. Other report streams and other primary key columns are not affected.

If you sync any of these streams with **Incremental | Append + Deduped**:

1. Back up the affected tables if you need rows older than your **Reports Replication Start Date**, or older than Microsoft still returns. Microsoft keeps hourly report data for about 6 months and daily, weekly and monthly data for about 36 months.
2. Upgrade the connector, then refresh the source schema and confirm the new primary keys.
3. Run **Refresh and Remove Records** on the affected streams. This removes the duplicate rows already in your destination and re-syncs the streams under the new primary keys. Refresh and Retain Records does not remove existing duplicates.

The re-sync starts from your **Reports Replication Start Date**. If that field is blank, it starts on January 1 of the previous calendar year, so set a start date first if you need older data. For hourly streams and long date ranges, the re-sync can take a long time.

Connections that use **Full Refresh | Overwrite** need no action. **Append** sync modes are not deduplicated, so this change does not remove duplicates there.

### Connector upgrade guide

<MigrationGuide />

## Upgrading to 3.0.0

Version 3.0.0 expands the primary keys of all report streams so that they include every attribute (dimension) column the connector requests from Microsoft's reporting API. Without this fix, when the previous (narrower) primary keys were used for incremental append+dedup, destinations silently collapsed rows that differed only on a requested-but-not-in-PK attribute, causing significant data loss.

The affected streams are all aggregations (`_hourly`, `_daily`, `_weekly`, `_monthly`) of `age_gender_audience_report`, `campaign_performance_report`, `ad_group_performance_report`, `keyword_performance_report`, `ad_group_impression_performance_report`, `audience_performance_report`, `goals_and_funnels_report`, `user_location_performance_report`, `account_performance_report`, `ad_performance_report`, `search_query_performance_report`, `product_search_query_performance_report`, plus `budget_summary_report`.

### Connector upgrade guide

<MigrationGuide />

## Upgrading to 2.0.0

This version update affects all hourly reports (end in report_hourly) and the following streams:

- Accounts
- Campaigns
- Search Query Performance Report
- AppInstallAds
- AppInstallAdLabels
- Labels
- Campaign Labels
- Keyword Labels
- Ad Group Labels
- Keywords
- Budget Summary Report

All `date` and `date-time` fields will be converted to standard `RFC3339`. Stream state format will be updated as well.

For the changes to take effect, please refresh the source schema and reset affected streams after you have applied the upgrade.

| Stream field                | Current Airbyte Type | New Airbyte Type  |
| --------------------------- | -------------------- | ----------------- |
| LinkedAgencies              | string               | object            |
| BiddingScheme.MaxCpc.Amount | string               | number            |
| CostPerConversion           | integer              | number            |
| Modified Time               | string               | timestamp with tz |
| Date                        | string               | date              |
| TimePeriod                  | string               | timestamp with tz |

Detailed date-time field change examples:

| Affected streams                                                                                                    | Field_name      | Old type                  | New type (`RFC3339`)            |
| ------------------------------------------------------------------------------------------------------------------- | --------------- | ------------------------- | ------------------------------- |
| `AppInstallAds`, `AppInstallAdLabels`, `Labels`, `Campaign Labels`, `Keyword Labels`, `Ad Group Labels`, `Keywords` | `Modified Time` | `04/27/2023 18:00:14.970` | `2023-04-27T16:00:14.970+00:00` |
| `Budget Summary Report`                                                                                             | `Date`          | `6/10/2021`               | `2021-06-10`                    |
| `* Report Hourly`                                                                                                   | `TimePeriod`    | `2023-11-04\|11`          | `2023-11-04T11:00:00+00:00`     |

## Upgrading to 1.0.0

This version update only affects the geographic performance reports streams.

Version 1.0.0 prevents the data loss by removing the primary keys from the `GeographicPerformanceReportMonthly`, `GeographicPerformanceReportWeekly`, `GeographicPerformanceReportDaily`, `GeographicPerformanceReportHourly` streams.
Due to multiple records with the same primary key, users could experience data loss in the incremental append+dedup mode because of deduplication.

For the changes to take effect, please reset your data and refresh the stream schemas after you have applied the upgrade.
