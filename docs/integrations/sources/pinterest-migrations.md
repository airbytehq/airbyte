# Pinterest Migration Guide

import MigrationGuide from '@site/static/_migration_guides_upgrade_guide.md';

## Upgrading to 3.0.0

:::danger Risk of permanent data loss
Back up any historical campaign spend-cap values you need before resuming affected syncs. Pinterest no longer returns these values, so clearing a stream or overwriting its destination table can permanently erase them.
:::

[Pinterest API v5.31.0](https://github.com/pinterest/api-description/releases/tag/v5.31.0) removed `CAMPAIGN_DAILY_SPEND_CAP` and `CAMPAIGN_LIFETIME_SPEND_CAP` on November 19, 2026. Both fields remain nullable in the Airbyte schema, but they are no longer populated in newly synced records.

The affected built-in streams are:

- Analytics: `ad_account_analytics`, `campaign_analytics`, `ad_group_analytics`, and `ad_analytics`.
- Analytics reports: `advertiser_report`, `ad_group_report`, `campaign_analytics_report`, `pin_promotion_report`, `product_group_report`, and `product_item_report`.
- Targeting and keyword reports: `campaign_targeting_report`, `advertiser_targeting_report`, `ad_group_targeting_report`, `pin_promotion_targeting_report`, `product_group_targeting_report`, and `keyword_report`.

Custom report streams are affected if they selected either field. Airbyte removes the retired selections from saved reports and keeps any other selected columns. The upgrade notice applies to all Pinterest connections, including those that sync only custom reports.

If you haven't upgraded by December 22, 2026, Airbyte Cloud automatically upgrades your Pinterest connection to 3.0.0.

### Upgrade steps

1. Back up the affected destination tables if you need old spend-cap values. **Full Refresh | Overwrite** rebuilds the table without those values. **Full Refresh | Append** and **Incremental | Append** retain existing rows and add rows without the values. The connector does not define primary keys for these streams. If you configured keys for **Incremental | Append + Deduped**, re-synced rows can replace historical rows with matching keys.
2. Update SQL views, dbt models, dashboards, and exports that use either spend-cap field in the affected streams. Treat missing values as unavailable, not as zero. Use your backed-up data for historical analysis.
3. [Update the connector version](#update-the-connector-version). Syncing a custom report that selected only the retired fields fails with a configuration error. Edit the source and select at least one supported column before syncing that report again.
4. Skip the shared guide's **Clear data from affected streams** step for this upgrade. Do not refresh the schema, clear, or reset the affected streams. Clearing erases historical values that a resync cannot restore.

## Upgrading to 2.0.0

We're continuously striving to enhance the quality and reliability of our connectors at Airbyte.
As part of our commitment to delivering exceptional service, we are transitioning source Pinterest from the Python Connector Development Kit (CDK) to our innovative low-code framework.
This is part of a strategic move to streamline many processes across connectors, bolstering maintainability and freeing us to focus more of our efforts on improving the performance and features of our evolving platform and growing catalog.
However, due to differences between the Python and low-code CDKs, this migration constitutes a breaking change.

We’ve evolved and standardized how state is managed for incremental streams that are nested within a parent stream.
This change impacts how individual states are tracked and stored for each partition, using a more structured approach to ensure the most granular and flexible state management.
This change will affect the following streams:

- `ad_account_analytics`
- `ad_analytics`
- `ad_group_analytics`
- `ad_groups`
- `ads`
- `campaign_analytics`
- `campaigns`

To gracefully handle these changes for your existing connections, we highly recommend resetting your data before resuming your data syncs with the new version.

## Upgrading to 1.0.0

This release updates date-time fields with airbyte_type: timestamp_without_timezone for streams BoardPins, BoardSectionPins, Boards, Catalogs, CatalogFeeds. Additionally, the stream names AdvertizerReport and AdvertizerTargetingReport have been renamed to AdvertiserReport and AdvertiserTargetingReport, respectively.

To ensure uninterrupted syncs, users should:

- Refresh the source schema
- Reset affected streams

## Connector upgrade guide

<MigrationGuide />
