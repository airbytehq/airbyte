import MigrationGuide from '@site/static/_migration_guides_upgrade_guide.md';

# Amazon Seller Partner Migration Guide

## Upgrading to 8.0.0

**Most connections need no action to keep syncing.** Version 8.0.0 adds a field with the marketplace to most streams, and two optional settings, **Additional Marketplaces** and **Include Non-Amazon Orders**. The setting that was called **AWS Region** is now called **Marketplace**, and its saved value stays the same. This version has a migration notice because Airbyte can backfill new fields automatically, and for this connector that means reading a lot of history again. The notice goes to every source of this connector, because Airbyte can't limit it to the connections that have that setting on. So you get it also for a connection that syncs only `Orders`, of which nothing is read again. No stream has to be cleared for this upgrade.

On Airbyte Cloud, sources that are still on version 7 are upgraded automatically after the date in the upgrade notice, so prepare before that date. On a self-managed instance, a source gets the major version when you accept it.

Before the upgrade, open **Settings** on each connection that uses this source and look at **Detect and propagate schema changes** and **Backfill new or renamed columns**. Two cases need something from you:

- **Propagate field changes only** or **Propagate all field and stream changes**, with **Backfill new or renamed columns** switched on. What counts is the saved value of the setting, the one you see when you open the page. Switch **Backfill new or renamed columns** off and select **Save changes** before the upgrade. Otherwise, in the first sync that detects the new field, each incremental stream of the connection that gets the field is read again from the start of what it can read: your **Start Date**, at most 730 days back. That can take days. Airbyte doesn't switch this setting on by itself, so a connection has it only if someone enabled it. The next section has the details and a second way.
- **Stop future syncs.** Airbyte pauses the connection when it detects the new fields, as it does for any schema change. Open the **Schema** tab, select **Review changes**, look at the changes in the **Refreshed source schema** dialog, select **OK**, and then **Save changes**. If Airbyte asks whether to clear the streams, skip that. Then enable the connection again.

A connection set to **Approve all changes myself** keeps syncing the fields it had until you [apply the new ones](#how-the-new-fields-reach-a-connection).

### If Backfill new or renamed columns is switched on

The automatic backfill of the new fields depends on both of these connection settings:

- **Backfill new or renamed columns** is switched on.
- **Detect and propagate schema changes** is **Propagate field changes only** or **Propagate all field and stream changes**. With **Approve all changes myself** or **Stop future syncs**, Airbyte doesn't run a backfill.

**What happens if you do nothing.** In the first sync in which Airbyte detects the new field and adds it by itself, each stream of the connection that gets the field and is synced incrementally is read again from your **Start Date**, at most 730 days back. That's what [Backfill new or renamed columns](/platform/using-airbyte/schema-change-management#backfill-new-or-renamed-columns-connection-setting) does for any new field. A connection that syncs only `Orders` gets no new field, and nothing is read again. A connection that syncs `Orders` and `OrderItems` reads its orders again for `OrderItems`, while `Orders` continues from its cursor. For most connections of this connector it's a long sync, because almost every stream gets the field:

- The report streams request their reports again. The connector creates at most one report per minute for all report streams together.
- `OrderItems` reads every order again and requests its items. That's one `getOrderItems` request per order, and more for an order with several pages of items.

That sync can take days. The backfill doesn't clear the destination. In a destination that appends, the rows that are read again are added to the existing ones. After that sync the incremental streams continue from their cursors.

**How to avoid it.** Choose one of these:

1. Before the upgrade, switch **Backfill new or renamed columns** off and select **Save changes**. Switch it on again only when the new fields are in the schema of that connection.
2. Or leave the setting on and apply the new fields by hand before a sync detects them. Pause every connection of the source that has Backfill on, or make sure that none of them syncs, and note which ones you paused. Upgrade the source. Then, on each of these connections, open the **Schema** tab, select **Refresh source schema** in the **Select streams** table, look at the changes in the **Refreshed source schema** dialog, select **OK**, and then **Save changes**. If Airbyte asks whether to clear the streams, skip that. After that, enable again only the connections you paused for this upgrade. Airbyte runs a backfill only for a change that it detects and adds as part of a sync, not for one you apply by hand. Each connection is on its own: a connection of the same source that still has Backfill on and syncs before you have applied the fields to it is read again.

### When the upgrade happens

- **Airbyte Cloud.** Prepare every connection of the source before the date in the upgrade notice. Sources that are still on version 7 after that date are upgraded automatically. You can upgrade a source earlier yourself.
- **Self-managed.** A source stays on version 7 until you accept the major version. You opt in to the update in the settings, and then accept it for the connections of the source, one by one or all at once. Look at the settings and the schedule of each connection before you accept.

For version 8.0.0, skip the step that clears data in the [Connector upgrade guide](#connector-upgrade-guide) at the end of this page. Its instructions for a manual upgrade apply to self-managed instances. On Airbyte Cloud, the date in the notice applies.

### What's new

- **Marketplace of each record.** `OrderItems` gets `MarketplaceId` from its order. Both Fulfillment Inbound streams and the report streams get `marketplaceId`, the marketplace the request was made for. For the Fulfillment Inbound streams that isn't necessarily the marketplace of the shipment. `Orders`, `GET_SALES_AND_TRAFFIC_REPORT`, and `GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH` already had their marketplace field, and the Flat File V2 Settlement Report gets none. Rows loaded before the upgrade keep the field empty until they are loaded again. See [Marketplace of a record](/integrations/sources/amazon-seller-partner#marketplace-of-a-record).
- **Additional Marketplaces.** A new optional setting to sync several marketplaces of the same Selling Partner API endpoint from one source. See [Multiple marketplaces](/integrations/sources/amazon-seller-partner#multiple-marketplaces).
- **Non-Amazon orders.** For a Seller account with US selected in **Marketplace** or **Additional Marketplaces**, the new optional **Include Non-Amazon Orders** setting adds the `NonAmazonOrders` and `NonAmazonOrderItems` streams. See [Non-Amazon orders](/integrations/sources/amazon-seller-partner#non-amazon-orders).
- **Marketplace label.** The setting that was shown as **AWS Region** is now shown as **Marketplace**. Its value and your saved configuration don't change.

### How the new fields reach a connection

- With **Propagate field changes only** or **Propagate all field and stream changes**, Airbyte adds the new fields by itself, in the first sync in which it detects them. Airbyte looks for schema changes before a sync, but not before every sync: at most once in 15 minutes per source on Airbyte Cloud, and at most once in 24 hours on a self-managed instance. So the first sync after the upgrade doesn't always add them.
- With **Approve all changes myself**, open the **Schema** tab of the connection. If Airbyte has detected the change, select **Review changes**. Otherwise select **Refresh source schema** in the **Select streams** table. Look at the changes in the **Refreshed source schema** dialog, select **OK**, and then **Save changes**. If Airbyte asks whether to clear the streams, skip that.
- Until the new fields are applied, the connection syncs the fields it had.

### More about the Backfill setting

- **Streams without a new field.** These streams get no new field and continue from their state: `GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE_V2`, `GET_SALES_AND_TRAFFIC_REPORT`, and `GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH`, with `Orders`, `ListFinancialEvents`, and `ListFinancialEventGroups` for a Seller account, and `VendorOrders`, `VendorOrdersStatus`, and `VendorDirectFulfillmentShipping` for a Vendor account. A stream that isn't synced incrementally reads the same in every sync and isn't affected either.
- **Where a stream that is read again starts.** At your **Start Date**, or 730 days before the sync if the Start Date is empty or older than that. The daily report streams request whole days, and Amazon may keep less history than that.
- **Applying the fields by hand never reads again.** Airbyte runs the backfill when it detects the new fields in a sync and adds them by itself. If you apply them after **Refresh source schema**, nothing is read again, whether the setting is on or off.
- **When to switch the setting on again.** When the **Schema** tab of the connection shows the new fields. A sync on the new version isn't proof of that, because Airbyte doesn't look for schema changes before every sync.

### If you add marketplaces

Nothing in this section applies to a source that leaves **Additional Marketplaces** empty.

1. Add marketplaces only when every connection of the source has the new fields in its schema, not together with the upgrade. For example, if you add CA to a US source while a backfill reads streams again, `OrderItems` reads the orders of both marketplaces again from your **Start Date**, at most 730 days back, while `Orders` continues from its cursor and doesn't load the earlier orders of CA.
2. Add only marketplaces in which the account is registered and sells. See [Before you add a marketplace](/integrations/sources/amazon-seller-partner#before-you-add-a-marketplace).
3. When the source goes from one marketplace to several, refresh the schema of every connection that syncs `GET_MERCHANT_LISTINGS_ALL_DATA`, `GET_MERCHANT_LISTINGS_DATA`, `GET_MERCHANT_LISTINGS_INACTIVE_DATA`, `GET_MERCHANT_LISTINGS_DATA_BACK_COMPAT`, or `GET_XML_BROWSE_TREE_DATA` with a sync mode that deduplicates, right after you save the source and before its next sync. On the **Schema** tab, select **Refresh source schema**, look at the changed primary key, select **OK**, and then **Save changes**. `listing-id` and `browseNodeId` identify a row within one marketplace, so with several marketplaces the primary key of these five streams also includes `marketplaceId`. Until you refresh, the connection has the old key, and the connector refuses to sync it: the sync fails with a configuration error that names the stream and tells you to refresh the schema. No stream of that connection is synced until then, also the streams whose key doesn't change. That keeps the rows of one marketplace from overwriting the rows of another. The connector refuses only the old key of one field. It doesn't check a key that was set to something else through the API, so make sure that such a key contains `marketplaceId`. Refresh the schema as well when the source goes back to one marketplace. The connector doesn't refuse a sync in that direction. With several marketplaces, the four listings streams ask Amazon for English column headers and refuse a report that has rows but no `listing-id` column. They also warn about rows without a usable `listing-id`. With the default primary key, rows with the same value in that column share a key within their marketplace. See [Adding and removing marketplaces](/integrations/sources/amazon-seller-partner#adding-and-removing-marketplaces) for that and for the rows that are already in the destination.
4. An added marketplace doesn't start at your **Start Date** when the stream has a cursor. `Orders` and `OrderItems` each have one cursor for all marketplaces and continue from it. An incremental report stream starts an added marketplace at the cursor the stream has when you add the first marketplaces, and at the cursor the stream shares between its marketplaces when you add one later. That shared cursor moves only in a sync in which none of the stream's reports is cancelled or fails, so it can be older than the cursors of the other marketplaces. A marketplace that you remove and add again while other additional marketplaces stay continues from its own cursor. Without any cursor, the stream starts at your **Start Date**, at most 730 days back. From that starting point the stream applies its lookback and its daily alignment exactly as for the other marketplaces. So the days before the cursor that lie within the lookback are loaded, also at a fixed **End Date**. The history before that isn't loaded. Only for the monthly Sales and Traffic stream, Amazon can still include earlier dates in its monthly totals, because it expands the requested period to calendar months. Don't clear a stream to load earlier history: a clear deletes the rows of every marketplace, and the connector can read back only what Amazon still returns. To load the earlier data of an added marketplace, use a separate source for that marketplace, with a destination namespace or a stream prefix of its own. A separate source gets no allowance of its own from Amazon: the requests of all marketplaces share the limits of the selling partner and of the application, and a report that Amazon accepts once per day per seller, such as `GET_FBA_ESTIMATED_FBA_FEES_TXT_DATA`, stays at once per day. See [Adding and removing marketplaces](/integrations/sources/amazon-seller-partner#adding-and-removing-marketplaces).

### Downgrading

Do step 2 if **Include Non-Amazon Orders** is on or any connection still selects `NonAmazonOrders` or `NonAmazonOrderItems`. Otherwise, skip it.

If **Additional Marketplaces** has always been empty, step 2, when applicable, is the only preparation before step 7. Otherwise, follow the steps in order while still on version 8. Even before the first sync, a schema refresh can change the saved keys. If no connection ran a sync with additional marketplaces, skip steps 1, 5, and 6.

1. Keep the historical rows you need separately, before the primary key gets shorter. This concerns a source that has synced several marketplaces. When it goes back to one marketplace, the key of the four listings streams and of `GET_XML_BROWSE_TREE_DATA` is one field again, and the rows of two marketplaces that have the same `listing-id` or `browseNodeId` then share the key. A destination that deduplicates keeps one of them.
2. Deselect `NonAmazonOrders` and `NonAmazonOrderItems` on every connection that syncs them, also before you remove US from **Additional Marketplaces**: version 7 doesn't have these streams, and a source has them only while US is one of its marketplaces. Then switch **Include Non-Amazon Orders** off in the source, so that a schema refresh no longer lists the two streams.
3. Remove any remaining additional marketplaces from the source.
4. Refresh the schema of every connection that selects one of the five streams whose primary key changes. Check that the saved key has one field, even if you removed the additional marketplaces earlier.
5. Let every connection of the source run a successful sync that reads all its incremental report streams. The state of a stream is turned back into the format of version 7 when the stream is synced, and not before.
6. Check that the state is plain: in the state of the connection, a stream that is converted has one cursor and no entry per `marketplace_id`.
7. Downgrade.

If a stream saved state per marketplace, removing the additional marketplaces alone doesn't convert it. Until that stream syncs again, its state stays per marketplace, and version 7 reads that stream again from your **Start Date**, at most 730 days back. If you upgrade again while the marketplaces are still set, the report streams continue from the per-marketplace cursors they had before the downgrade and load again what the older version loaded after them.

Version 7 doesn't have the marketplace fields that version 8.0.0 adds. It keeps the ones it already had, in `Orders`, `GET_SALES_AND_TRAFFIC_REPORT`, and `GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH`. Airbyte treats the missing fields as a schema change: the columns stay in the destination, the rows that version 7 loads have them empty, and a connection set to **Stop future syncs** is paused.

## Upgrading to 7.0.0

Amazon [deprecated](https://developer-docs.amazon.com/sp-api/docs/sp-api-deprecations) the Flat File Settlement Report (`GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE`) on March 17, 2025 and [removes it on November 11, 2026](https://developer-docs.amazon.com/sp-api/changelog/update-removal-of-xml-settlement-report-and-flat-file-settlement-report-date-changed-to-november-11-2026). This version removes the `GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE` stream and adds its replacement, `GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE_V2` (Flat File V2 Settlement Report).

The V2 report has a different schema. Instead of separate price and fee column pairs, each charge, fee or credit is a row with three general-purpose columns:

- `amount-type`: the type of charge or fee.
- `amount-description`: the specific charge or fee within that type.
- `amount`: the value. Amazon formats it in the marketplace's local currency format, for example `95,00` for EU marketplaces instead of `95.00`. The connector emits it as a string.

These columns from the old stream are not in the V2 report: `shipment-fee-type`, `shipment-fee-amount`, `order-fee-type`, `order-fee-amount`, `price-type`, `price-amount`, `item-related-fee-type`, `item-related-fee-amount`, `misc-fee-amount`, `other-fee-amount`, `other-fee-reason-description`, `promotion-type`, `promotion-amount`, `direct-payment-type`, `direct-payment-amount` and `other-amount`. The V2 report adds `posted-date-time`.

The V2 report writes timestamps as `2026-09-14 22:51:31 UTC`. The connector converts them to ISO 8601 (`2026-09-14T22:51:31+00:00`), the same format the old stream used. In the V2 stream, `posted-date` contains only the date, for example `2026-09-14`; the time is in `posted-date-time`.

The V2 report is available to Seller Central sellers only, and it requires the **Finance and Accounting** role. The old report also accepted the Inventory and Order Tracking or Amazon Fulfillment roles. If your app doesn't have the Finance and Accounting role, Amazon rejects requests for the V2 report: add the role to your app in Seller Central, then re-authenticate the source in Airbyte.

If you set Report Options for `GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE`, the connector removes them automatically when it upgrades. They never had an effect, because Amazon generates settlement reports on its own schedule.

### Who is affected

Connections that sync the `GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE` stream. Other streams are not affected.

### Steps to upgrade

1. Select **Connections** in the main navbar, then select the affected connection.
2. Select the **Schema** tab, then select **Refresh source schema**. `GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE` no longer appears.
3. Make sure your app has the **Finance and Accounting** role. If you add the role, re-authenticate the source.
4. Enable the `GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE_V2` stream, then save the connection.
5. Update downstream SQL, dbt models and dashboards to read amounts from the `amount-type`, `amount-description` and `amount` columns, and parse `amount` according to the marketplace's number format.

The new stream writes to a new destination table, so you don't need to clear any stream. The existing `GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE` table is left as-is and stops receiving data. Keep it if you need settlement history: Amazon only lists settlement reports created in the last 90 days, so the first sync of the V2 stream starts at most 89 days back.

:::warning
Amazon generates both settlement reports for every settlement, with the same `settlement-id`. The settlements from the last 89 days will be in both tables after the first V2 sync. If you combine the two tables, deduplicate by `settlement-id`, for example by taking only settlements from the old table that aren't in the V2 table, or you will count those settlements twice.
:::

## Upgrading to 6.0.0

The primary key has been removed from the `GET_FLAT_FILE_ALL_ORDERS_DATA_BY_ORDER_DATE_GENERAL` and `GET_FLAT_FILE_ALL_ORDERS_DATA_BY_LAST_UPDATE_GENERAL` streams.

These Amazon flat-file reports contain one row per order item, so the previous primary key (`amazon-order-id`) is not unique: when these streams were synced with `Incremental | Append + Deduped`, the destination collapsed all line items of a multi-item order into a single row, silently dropping data. No column or combination of columns in these reports has been proven to be reliably unique per row, so the streams now have no primary key.

After upgrading, refresh the source schema for your connection. Then:

**If either stream used `Incremental | Append + Deduped`**, your destination table is missing line items and must be reloaded:

:::danger
Clearing a stream deletes its data in the destination. Amazon only supplies order reports for orders less than two years old, and the connector only requests data from your **Replication Start Date** onward, so rows older than that cannot be re-synced. Take a snapshot or backup of the two destination tables before clearing if you need that history.
:::

1. Change the sync mode of `GET_FLAT_FILE_ALL_ORDERS_DATA_BY_ORDER_DATE_GENERAL` and `GET_FLAT_FILE_ALL_ORDERS_DATA_BY_LAST_UPDATE_GENERAL` to `Incremental | Append` (or `Full Refresh | Overwrite`). `Incremental | Append + Deduped` is no longer offered for these streams.
2. Clear both streams and run a sync.

**If these streams used `Incremental | Append`, `Full Refresh | Append`, or `Full Refresh | Overwrite`**, no further action is required. Your existing rows are complete; do not clear the streams.

**Downstream impact.** After the reload, these tables contain one row per order *item*, not one row per order. Update SQL, dbt models, and dashboards that count rows as orders or that assume `amazon-order-id` is unique (for example, use `COUNT(DISTINCT "amazon-order-id")` for order counts, and group by `amazon-order-id` before summing item-level amounts). If you use a lookback window, deduplicate downstream on the full row or on `_airbyte_extracted_at`, since the destination no longer deduplicates for you.

## Upgrading to 5.0.0

Two deprecated FBA Subscribe and Save report types have been removed from the connector per Amazon SP-API deprecation:

- `GET_FBA_SNS_FORECAST_DATA` (Subscribe and Save Forecast Report)
- `GET_FBA_SNS_PERFORMANCE_DATA` (Subscribe and Save Performance Report)

These report types were deprecated by Amazon and will return empty responses starting July 25, 2025, and will be completely removed on December 11, 2025. See [Amazon's deprecation notice](https://developer-docs.amazon.com/sp-api/changelog/deprecation-of-two-fba-subscribe-and-save-report-types) for more details.

### Action Required

If you have these streams enabled in your connection:

1. **Refresh the source schema** to remove the deprecated streams from your catalog
2. **No data reset is required** - these streams are simply being removed from the available streams list

### Steps to Update

1. Select **Connections** in the main navbar.
   1. Select the connection(s) affected by the update.
2. Select the **Replication** tab.
   1. Select **Refresh source schema**.
   2. Select **OK**.

```note
The deprecated streams will no longer appear in your available streams list.
```

3. Select **Save changes** at the bottom of the page.

```note
No data reset is required for this upgrade as the streams are being removed, not modified.
```

4. Select **Save connection**.

For more information on managing your Airbyte connections, see the [Airbyte documentation](/platform/operator-guides/clear).

## Upgrading to 4.0.0

Stream `GET_FBA_STORAGE_FEE_CHARGES_DATA` now has updated schema, which matches Amazon Seller Partner [docs](https://developer-docs.amazon.com/sp-api/docs/fba-inventory-reports-attributes#get_fba_storage_fee_charges_data).

Users will need to refresh the source schema and reset this stream after upgrading.

### Refresh affected schemas and reset data

1. Select **Connections** in the main navbar.
   1. Select the connection(s) affected by the update.
2. Select the **Replication** tab.
   1. Select **Refresh source schema**.
   2. Select **OK**.

```note
Any detected schema changes will be listed for your review.
```

3. Select **Save changes** at the bottom of the page.
   1. Ensure the **Reset affected streams** option is checked.

```note
Depending on destination type you may not be prompted to reset your data.
```

4. Select **Save connection**.

```note
This will reset the data in your destination and initiate a fresh sync.
```

For more information on resetting your data in Airbyte, see [this page](/platform/operator-guides/clear).

## Upgrading to 3.0.0

Streams `GET_FLAT_FILE_ALL_ORDERS_DATA_BY_ORDER_DATE_GENERAL` and `GET_FLAT_FILE_ALL_ORDERS_DATA_BY_LAST_UPDATE_GENERAL` now have updated schemas.

The following streams now have date-time formatted fields:

| Stream                                        | Affected fields                                                               | Format change                                                        |
| --------------------------------------------- | ----------------------------------------------------------------------------- | -------------------------------------------------------------------- |
| `GET_AMAZON_FULFILLED_SHIPMENTS_DATA_GENERAL` | `estimated-arrival-date`                                                      | `string YYYY-MM-DDTHH:mm:ssZ` -> `date-time YYYY-MM-DDTHH:mm:ssZ`    |
| `GET_LEDGER_DETAIL_VIEW_DATA`                 | `Date and Time`                                                               | `string YYYY-MM-DDTHH:mm:ssZ` -> `date-time YYYY-MM-DDTHH:mm:ssZ`    |
| `GET_MERCHANTS_LISTINGS_FYP_REPORT`           | `Status Change Date`                                                          | `string MMM D[,] YYYY` -> `date-time YYYY-MM-DD`                     |
| `GET_STRANDED_INVENTORY_UI_DATA`              | `Date-to-take-auto-removal`                                                   | `string YYYY-MM-DDTHH:mm:ssZ` -> `date-time YYYY-MM-DDTHH:mm:ssZ`    |
| `GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE`     | `settlement-start-date`, `settlement-end-date`, `deposit-date`, `posted-date` | `string YYYY-MM-DDTHH:mm:ssZ` -> `date-time YYYY-MM-DDTHH:mm:ssZ`    |
| `GET_MERCHANT_LISTINGS_ALL_DATA`              | `open-date`                                                                   | `string YYYY-MM-DD HH:mm:ss ZZZ` -> `date-time YYYY-MM-DDTHH:mm:ssZ` |
| `GET_MERCHANT_LISTINGS_DATA`                  | `open-date`                                                                   | `string YYYY-MM-DD HH:mm:ss ZZZ` -> `date-time YYYY-MM-DDTHH:mm:ssZ` |
| `GET_MERCHANT_LISTINGS_INACTIVE_DATA`         | `open-date`                                                                   | `string YYYY-MM-DD HH:mm:ss ZZZ` -> `date-time YYYY-MM-DDTHH:mm:ssZ` |
| `GET_MERCHANT_LISTINGS_DATA_BACK_COMPAT`      | `open-date`                                                                   | `string YYYY-MM-DD HH:mm:ss ZZZ` -> `date-time YYYY-MM-DDTHH:mm:ssZ` |

Users will need to refresh the source schemas and reset these streams after upgrading.

### Refresh affected schemas and reset data

1. Select **Connections** in the main navbar.
   1. Select the connection(s) affected by the update.
2. Select the **Replication** tab.
   1. Select **Refresh source schema**.
   2. Select **OK**.

```note
Any detected schema changes will be listed for your review.
```

3. Select **Save changes** at the bottom of the page.
   1. Ensure the **Reset affected streams** option is checked.

```note
Depending on destination type you may not be prompted to reset your data.
```

4. Select **Save connection**.

```note
This will reset the data in your destination and initiate a fresh sync.
```

For more information on resetting your data in Airbyte, see [this page](/platform/operator-guides/clear).

## Upgrading to 2.0.0

This change removes Brand Analytics and permanently removes deprecated FBA reports (from Airbyte Cloud).
Customers who have those streams must refresh their schema OR disable the following streams:

- `GET_BRAND_ANALYTICS_MARKET_BASKET_REPORT`
- `GET_BRAND_ANALYTICS_SEARCH_TERMS_REPORT`
- `GET_BRAND_ANALYTICS_REPEAT_PURCHASE_REPORT`
- `GET_BRAND_ANALYTICS_ALTERNATE_PURCHASE_REPORT`
- `GET_BRAND_ANALYTICS_ITEM_COMPARISON_REPORT`
- `GET_SALES_AND_TRAFFIC_REPORT`
- `GET_VENDOR_SALES_REPORT`
- `GET_VENDOR_INVENTORY_REPORT`

Customers, who have the following streams, will have to disable them:

- `GET_FBA_FULFILLMENT_INVENTORY_ADJUSTMENTS_DATA`
- `GET_FBA_FULFILLMENT_CURRENT_INVENTORY_DATA`
- `GET_FBA_FULFILLMENT_INVENTORY_RECEIPTS_DATA`
- `GET_FBA_FULFILLMENT_INVENTORY_SUMMARY_DATA`
- `GET_FBA_FULFILLMENT_MONTHLY_INVENTORY_DATA`

## Connector upgrade guide

The step "Clear data from affected streams" in the guide below doesn't apply to version 8.0.0: no stream has to be cleared for that upgrade.

<MigrationGuide />
