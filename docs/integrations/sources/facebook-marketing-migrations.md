import MigrationGuide from '@site/static/_migration_guides_upgrade_guide.md';

# Facebook Marketing Migration Guide

## Upgrading to 7.0.0

The `source_campaign_id` field in the `campaigns` stream changes type from `number` to `string`.

### What changed

`source_campaign_id` is the ID of the campaign a campaign was copied from, or `"0"` if it was not copied. Facebook returns it as a numeric string, like every other ID. Earlier versions declared it as a number, so the connector converted it to a 64-bit floating-point number before emitting it. Those numbers are exact only up to about 9 quadrillion (2<sup>53</sup>), and campaign IDs are larger than that, so the last digits were rounded. For example, `120237853491710165` was emitted as `120237853491710160`.

From 7.0.0, the field is emitted as a string, exactly as Facebook returns it, and its type matches the `id` field. This means you can join `source_campaign_id` back to `id`.

| Field | Before 7.0.0 | From 7.0.0 |
| :---- | :----------- | :--------- |
| `source_campaign_id` | `number` (rounded, for example `120237853491710160`) | `string` (exact, for example `"120237853491710165"`) |
| `source_campaign_id` for a campaign that was not copied | `0` | `"0"` |

### Who is affected?

Any connection that syncs the `campaigns` stream. Connections that don't sync `campaigns` need no action.

Rows synced before this version can't be corrected in place, because the original digits were lost before the data reached your destination. A row is only corrected when the connector reads that campaign again.

:::danger Risk of permanent data loss
Don't clear the `campaigns` stream unless you have a copy of its data. Clearing a stream, or refreshing it with **Refresh and remove records**, deletes its existing destination data. The next sync only brings back campaigns that Facebook still returns, and some of your history may not come back:

- If **Campaign Statuses** is empty, Facebook leaves out archived and deleted campaigns. For details, see [Missing records in Campaigns, Ad Sets, or Ads streams](/integrations/sources/facebook-marketing#missing-records-status-filtering).
- If **Start Date** is set, the connector only reads campaigns updated after that date.

Before you clear or refresh-and-remove `campaigns`, snapshot its destination table.
:::

### Steps to upgrade

1. Upgrade the Facebook Marketing source connector to version 7.0.0.
2. For each connection that syncs `campaigns`, open the **Schema** tab, select **Refresh source schema**, and review the change to `source_campaign_id`. When you save the connection, make sure **Clear affected streams** is unchecked unless you've followed the warning above.
3. Optionally, correct `source_campaign_id` in rows synced before the upgrade. What to do depends on the sync mode of the `campaigns` stream:
   - **Full Refresh | Overwrite:** no action is needed to correct the values. Every sync replaces the table, so the first sync after the upgrade writes exact values. Like every sync in this mode, it also removes campaigns that Facebook no longer returns, such as archived campaigns when **Campaign Statuses** is empty, or campaigns last updated before **Start Date**. This isn't new in 7.0.0, but if you need those rows, snapshot the `campaigns` table before the first sync after the upgrade.
   - **Incremental | Append + Deduped:** run [**Refresh stream**](/platform/operator-guides/refreshes) on `campaigns` and choose **Refresh and retain records**. This keeps your existing rows, re-reads campaigns, and the deduplicated table keeps the newest copy of each one. Campaigns that the re-read doesn't return, such as archived campaigns or ones last updated before Start Date, keep their existing row with the rounded value.
   - **Incremental | Append:** existing rows are never rewritten, so rows written before the upgrade keep their rounded values. Rows written from 7.0.0 onward are exact. You can run **Refresh stream** with **Refresh and retain records** to write a new, exact copy of every campaign Facebook returns, but each refreshed campaign then appears more than once, so query only the latest `_airbyte_generation_id` or deduplicate by `id` downstream.
   - **Full Refresh | Append:** no action is needed, and refreshes aren't available in this mode. Every sync already appends a new copy of every campaign Facebook returns, so the first sync after the upgrade adds an exact copy of each one. Rows written before the upgrade keep their rounded values, so query only the latest `_airbyte_generation_id` (it increases on every sync in this mode) or deduplicate by `id` downstream. Don't clear the stream to remove the old rows unless you've followed the warning above.
4. Update anything downstream that uses `source_campaign_id` (see the next section).

### Update downstream queries and dashboards

Check SQL queries, dbt models, and dashboards that use `campaigns.source_campaign_id`:

- **Joins:** a join from `source_campaign_id` to `campaigns.id` (or to campaign IDs in other tables, such as `ad_sets.campaign_id` or `ads_insights.campaign_id`) now matches, because both sides are exact strings. Remove any casts you added to make those joins work, and expect joins that silently matched nothing before to start returning rows.
- **Type-dependent logic:** comparisons with numeric literals (for example, `source_campaign_id = 0` or `source_campaign_id > 0`), numeric casts, and arithmetic need to change to treat the value as a string (for example, `source_campaign_id = '0'`).
- **Dashboards:** charts or filters that format `source_campaign_id` as a number, or sum or average it, need to treat it as a text dimension.
- **Mixed history:** in tables that keep older rows, values written before the upgrade are still rounded. Don't rely on those rows for exact IDs unless you corrected them in step 3.

## Upgrading to 6.0.0

Meta deprecated the `dma` (Nielsen DMA) breakdown effective June 22, 2026, replacing it with `comscore_market` (Comscore Markets). This is an out-of-cycle change that applies to all API versions immediately.

### What changed

Meta transitioned from Nielsen DMA to Comscore Markets for geographic ad-performance data. The following built-in streams have been replaced:

| Removed Stream (v5.x) | Replacement Stream (v6.0.0) | Breakdown |
| :--------------------- | :-------------------------- | :-------- |
| `ads_insights_dma` | `ads_insights_comscore_market` | `comscore_market` |
| `ads_insights_demographics_dma_region` | `ads_insights_demographics_comscore_market_region` | `comscore_market` |

The `dma` breakdown has also been removed from the Custom Insights configuration options.

### Who is affected?

Any user syncing the `ads_insights_dma` or `ads_insights_demographics_dma_region` streams, or any Custom Insights stream configured with the `dma` breakdown.

### Custom Insights streams

If you have any **Custom Insights** streams that use `breakdowns=dma`, you must update them to use `comscore_market` before syncing:

1. Go to **Sources** → select your Facebook Marketing source.
2. In the **Custom Insights** section, find streams that include `dma` in their breakdowns.
3. Replace `dma` with `comscore_market` in the breakdown list.
4. Save and retest the source.

:::note
After upgrading to v6.0.0, syncs for Custom Insights streams that still reference `dma` will fail with a configuration error because `dma` is no longer a valid breakdown option. Update your configuration to use `comscore_market` instead.
:::

### Steps to upgrade built-in streams

1. Select **Connections** in the main navbar.
   1. Select the connection(s) affected by the update.
2. Select the **Schema** tab.
   1. Select **Refresh source schema**.
   2. Select **OK**.
   :::note
   Any detected schema changes will be listed for your review. The old DMA streams will be removed and the new Comscore Market streams will be available.
   :::
3. Enable the new `ads_insights_comscore_market` and/or `ads_insights_demographics_comscore_market_region` streams to replace the removed DMA streams.
4. Select **Save changes** at the bottom of the page.
   1. Ensure the **Clear affected streams** option is checked.
5. Select **Save connection**.
   :::note
   This will reset the data in your destination and initiate a fresh sync.
   :::

For more information on resetting your data in Airbyte, see [this page](/platform/operator-guides/clear).

## Upgrading to 5.0.0

This version includes three breaking schema changes:

### 1. Level-based primary keys for Custom Insights

Custom Insights streams now use level-based primary keys. Previously, all Custom Insights streams used `ad_id` as part of their primary key regardless of the configured `level` setting. This caused issues when using `level=adset`, `level=campaign`, or `level=account` because the `ad_id` field would be null, making deduplication impossible.

With this update, the primary key now correctly reflects the configured level:

| Level | Primary Key Fields |
| :---- | :----------------- |
| `ad` (default) | `date_start`, `account_id`, `ad_id`, plus any breakdowns |
| `adset` | `date_start`, `account_id`, `adset_id`, plus any breakdowns |
| `campaign` | `date_start`, `account_id`, `campaign_id`, plus any breakdowns |
| `account` | `date_start`, `account_id`, plus any breakdowns |

### 2. Removed deprecated attribution window columns

The `7d_view` and `28d_view` columns have been removed from all Ads Insights streams. Meta deprecated these attribution windows on January 12, 2026, and they have been returning null values since that date. Only `1d_view` remains as a supported view-through attribution window. The click-through windows (`1d_click`, `7d_click`, `28d_click`) are unaffected.

### 3. Removed `wish_bid` field

The `wish_bid` field has been removed from Ads Insights streams. This field was already excluded from API requests because it caused data inaccuracies (incorrect `spend` values) and has been returning null.

### Who is affected?

All users syncing any Ads Insights stream (built-in or custom) are affected by the schema column removals (changes 2 and 3). Users that sync Custom Insights streams with `level=adset`, `level=campaign`, or `level=account` are additionally affected by the primary key change (change 1). Users syncing only default `level=ad` Custom Insights or only built-in Ads Insights streams only need to refresh their schema for the column removals.

### Steps to upgrade

1. Select **Connections** in the main navbar.
   1. Select the connection(s) affected by the update.
2. Select the **Schema** tab.
   1. Select **Refresh source schema**.
   2. Select **OK**.
   :::note
   Any detected schema changes will be listed for your review.
   :::
3. Select **Save changes** at the bottom of the page.
   1. Ensure the **Clear affected streams** option is checked.
4. Select **Save connection**.
   :::note
   This will reset the data in your destination and initiate a fresh sync.
   :::

For more information on resetting your data in Airbyte, see [this page](/platform/operator-guides/clear).

## Upgrading to 4.0.0

The connector has been updated to use [v23.0 of Meta's Marketing API](https://developers.facebook.com/docs/marketing-api/marketing-api-changelog/version23.0) as v21.0 will be deprecated on September 9, 2025.

Three fields from the `AdCreatives` stream have been deprecated:
- `instagram_actor_id` -> `instagram_user_id`
- `effective_instagram_story_id` -> `effective_instagram_media_id`
- `instagram_story_id` -> `source_instagram_media_id`

See the [v22.0 changelog](https://developers.facebook.com/docs/marketing-api/marketing-api-changelog/version22.0) for more information

### Steps to refresh the AdCreatives stream schema:

1. Select **Connections** in the main navbar.
   1. Select the connection(s) affected by the update.
2. Select the **Schema** tab. 
    1. Select **Refresh source schema**. 
    2. Select **OK** 
    3. Select **Save changes** at the bottom of the page.
   :::note
   Any detected schema changes will be listed for your review.
   :::

## Upgrading to 3.1.0

The `AdsInsights` Reports now don't have the possibility to fetch the next root level properties (fields):
- cost_per_conversion_lead
- conversion_lead_rate

### Refresh affected AdsInsights Report:

1. Select **Connections** in the main navbar.
   1. Select the connection(s) affected by the update.
2. Select the **Schema** tab. 
    1. Select **Refresh source schema**. 
    2. Select **OK** 
    3. Select **Save changes** at the bottom of the page.
   :::note
   Any detected schema changes will be listed for your review.
   :::

### Custom streams

Custom streams will not be able to rely on `cost_per_conversion_lead` and `conversion_lead_rate` as `fields` anymore. Those streams will need to updated considering the fact that the information is not available in Facebook Marketing.

## Upgrading to 3.0.0

Custom Insights Reports now have updated schema for following breakdowns:

- body_asset
- call_to_action_asset
- description_asset
- image_asset
- link_url_asset
- title_asset
- video_asset

| Field                  | Old Type | New Type | Example                                                                                                                           |
| :--------------------- | :------- | :------- | :-------------------------------------------------------------------------------------------------------------------------------- |
| `body_asset`           | string   | object   | `{"text": "Body Text", "id": "12653412653"}`                                                                                      |
| `call_to_action_asset` | string   | object   | `{"name": "Action Name", "id": "12653412653"}`                                                                                    |
| `description_asset`    | string   | object   | `{"text": "Description", "id": "12653412653"}`                                                                                    |
| `image_asset`          | string   | object   | `{"hash": "hash_value", "url": "http://url","id": "12653412653" }`                                                                |
| `link_url_asset`       | string   | object   | `{"website_url": "http://url","id": "12653412653" }`                                                                              |
| `title_asset`          | string   | object   | `{"text": "Text", "id": "12653412653" }`                                                                                          |
| `video_asset`          | string   | object   | `{"video_id": "2412334234", "url": "http://url", "thumbnail_url: "http://url", "video_name": "Video Name", "id": "12653412653" }` |

### Refresh affected Custom Insights Report above and clear data if it uses breakdowns

1. Select **Connections** in the main navbar.
   1. Select the connection(s) affected by the update.
2. Select the **Schema** tab. 
    1. Select **Refresh source schema**. 
    2. Select **OK** 
    3. Select **Save changes** at the bottom of the page.
   :::note
   Any detected schema changes will be listed for your review.
   :::

3. Navigate to a connection's **Settings** tab and click **Clear data** to clear all streams. This action will clear data for all streams in the connection. To clear data for a single stream navigate to the **Status** tab,  click the **three grey dots** next to the affected stream, and select **Clear data**. Do this for all affected streams in the connection.

For more information on clearing your data in Airbyte, see [this page](/platform/operator-guides/clear).

## Upgrading to 2.0.0

Streams Ads-Insights-\* streams now have updated schemas.

:::danger
Please note that data older than 37 months will become unavailable due to Facebook limitations.
It is recommended to create a backup at the destination before proceeding with migration.
:::

### Update Custom Insights Reports (this step can be skipped if you did not define any)

1. Select **Sources** in the main navbar.
   1. Select the Facebook Marketing Connector.
2. Select the **Retest saved source**.
3. Remove unsupported fields from the list in Custom Insights section.
4. Select **Test and Save**.

### Refresh affected schemas and reset data

1. Select **Connections** in the main navbar.
   1. Select the connection(s) affected by the update.
2. Select the **Replication** tab.
   1. Select **Refresh source schema**.
   2. Select **OK**.

:::note
Any detected schema changes will be listed for your review.
:::

3. Select **Save changes** at the bottom of the page. 1. Ensure the **Reset affected streams** option is checked.
   :::note
   Depending on destination type you may not be prompted to reset your data.
   :::
4. Select **Save connection**.
   :::note
   This will reset the data in your destination and initiate a fresh sync.
   :::

For more information on resetting your data in Airbyte, see [this page](/platform/operator-guides/clear).

## Connector upgrade guide

<MigrationGuide />
