import MigrationGuide from '@site/static/_migration_guides_upgrade_guide.md';

# Linnworks Migration Guide

## Upgrading to 1.0.0

The primary key of the `stock_items` stream changed from `StockItemIntId` to `StockItemId`.

The Linnworks `Stock/GetStockItemsFull` endpoint returns `StockItemIntId` as `0` for every stock item, so destinations that deduplicate on the primary key (for example, the **Full Refresh | Overwrite + Deduped** sync mode) collapsed all stock items into a single row. `stock_items` supports full refresh only. After upgrading, refresh the source schema so the connection picks up the new primary key, then reset the `stock_items` stream. `StockItemId` is the stock item's unique GUID, which other Linnworks endpoints also use to reference stock items.

### Affected streams

- `stock_items`

### Refresh affected schemas and reset data

1. Select **Connections** in the main nav bar.
   1. Select the connection(s) affected by the update.
1. Select the **Schema** tab.
   1. Select **Refresh source schema**.
   1. Select **OK**.

:::note
Any detected schema changes will be listed for your review.
:::

1. Select **Save changes** at the top right of the page.
   1. Ensure the **Reset affected streams** option is checked.

:::note
Depending on destination type you may not be prompted to reset your data.
:::

1. Select **Save connection**.

:::note
This will reset the data in your destination and initiate a fresh sync.
:::

For more information on resetting your data in Airbyte, see [this page](/platform/operator-guides/clear).
