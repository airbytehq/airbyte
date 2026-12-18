# Shopify

<HideInUI>

This page contains the setup guide and reference information for the [Shopify](https://www.shopify.com/) source connector.

</HideInUI>

## Prerequisites

- An active [Shopify store](https://www.shopify.com).
- If you are syncing data from a store that you do not own, you will need to [request access to your client's store](https://help.shopify.com/en/partners/dashboard/managing-stores/request-access#request-access) (not required for account owners).
<!-- env:oss  -->
- For **Airbyte Open Source** users: A custom Shopify application with [`read_` scopes enabled](#custom-app-scopes).
<!-- /env:oss -->

## Setup guide

This connector supports **OAuth2.0** and **API Password** (for private applications) authentication methods.

:::warning
Shopify's API doesn't support retrieving only the most recently updated discount codes. Instead, the connector fetches all discount codes associated with each recently updated discount. This ensures you sync every updated discount code, at the cost of possibly re-syncing codes that haven't changed. As a result, credit consumption may be higher than expected for discounts with a large number of discount codes.
:::

### Set up Shopify

<!-- env:cloud -->

:::note
For existing **Airbyte Cloud** customers, if you are currently using the **API Password** authentication method, please switch to **OAuth2.0**, as the API Password will be deprecated shortly. This change will not affect **Airbyte Open Source** connections.
:::

<HideInUI>

### For Airbyte Cloud:

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. Click Sources and then click + New source.
3. On the Set up the source page, select Shopify from the Source type dropdown.
4. Enter a name for the Shopify connector.
</HideInUI>

#### Connect using OAuth2.0

1. Choose a **Source name**.
2. Click **Authenticate your Shopify account**.
3. Click **Install** to install the Airbyte application. Log in to your account, if you are not already logged in. Select the store you want to sync and review the consent form. Click **Install app** to finish the installation.
<FieldAnchor field="shop">
4. The **Shopify Store** field will be automatically filled after you authenticate your Shopify account based on the store you selected. Once populated, confirm the value is accurate.
</FieldAnchor>
<FieldAnchor field="start_date">
5. (Optional) You may set a **Replication Start Date** as the starting point for your data replication. Any data created before this date will not be synced. Defaults to January 1st, 2020.
</FieldAnchor>
6. Click **Set up source** and wait for the connection test to complete.
<!-- /env:cloud -->

<!-- env:oss -->

### For Airbyte Open Source:

1. Navigate to the Airbyte Open Source dashboard.
2. Click Sources and then click + New source.
3. On the Set up the source page, select Shopify from the Source type dropdown.
4. Enter a name for the Shopify connector.

#### Create a custom app

Authentication to the Shopify API requires a [custom application](https://help.shopify.com/en/manual/apps/app-types/custom-apps). Follow these instructions to create a custom app and find your Admin API Access Token.

1. Log in to your Shopify account.
2. In the dashboard, navigate to **Settings** > **App and sales channels** > **Develop apps** > **Create an app**.
3. Select a name for your new app.
4. Select **Configure Admin API scopes**.
5. Grant access to the [following list of scopes](#custom-app-scopes). Only select scopes prefixed with `read_`, not `write_` (e.g. `read_locations`,`read_price_rules`, etc ).
6. Click **Install app** to give this app access to your data.
7. Once installed, go to **API Credentials** to copy the **Admin API Access Token**. You are now ready to set up the source in Airbyte!

#### Connect using API Password

1. Enter a **Source name**.
2. Enter your **Shopify Store** name. You can find this in your URL when logged in to Shopify or within the Store details section of your Settings.
3. For **API Password**, enter your custom application's Admin API access token.
4. (Optional) You may set a **Replication Start Date** as the starting point for your data replication. Any data created before this date will not be synced. Please note that this defaults to January 1st, 2020.
5. Click **Set up source** and wait for the connection test to complete.

### Custom app scopes

Add the following scopes to your custom app to ensure Airbyte can sync all available data. For more information on access scopes, see the [Shopify docs](https://shopify.dev/docs/api/usage/access-scopes).

- `read_analytics`
- `read_assigned_fulfillment_orders`
- `read_content`
- `read_customers`
- `read_discounts`
- `read_draft_orders`
- `read_fulfillments`
- `read_gdpr_data_request`
- `read_gift_cards`
- `read_inventory`
- `read_legal_policies`
- `read_locations`
- `read_locales`
- `read_marketing_events`
- `read_markets`
- `read_merchant_managed_fulfillment_orders`
- `read_online_store_pages`
- `read_order_edits`
- `read_orders`
- `read_price_rules`
- `read_product_listings`
- `read_products`
- `read_publications`
- `read_reports`
- `read_resource_feedbacks`
- `read_script_tags`
- `read_shipping`
- `read_shopify_payments_accounts`
- `read_shopify_payments_bank_accounts`
- `read_shopify_payments_disputes`
- `read_shopify_payments_payouts`
- `read_themes`
- `read_third_party_fulfillment_orders`
- `read_translations`

<!-- /env:oss -->

<HideInUI>

## Supported sync modes

The Shopify source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

- Full Refresh
- Incremental

This source syncs data using the [Shopify REST API](https://shopify.dev/api/admin-rest), the [Shopify GraphQL API](https://shopify.dev/api/admin-graphql), and the [Shopify GraphQL BULK API](https://shopify.dev/docs/api/usage/bulk-operations/queries). Streams labeled "(GraphQL)" in the list below use the GraphQL or BULK API; unlabeled streams use the REST API.

## Supported Streams

- [Abandoned Checkouts](https://shopify.dev/api/admin-rest/latest/resources/abandoned-checkouts#top)
- [Articles](https://shopify.dev/api/admin-rest/latest/resources/article)
- [Balance Transactions](https://shopify.dev/docs/api/admin-rest/latest/resources/transactions)
- [Blogs](https://shopify.dev/api/admin-rest/latest/resources/blog)
- [Collects](https://shopify.dev/api/admin-rest/latest/resources/collect#top)
- [Collection Products (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/objects/Collection#field-Collection.fields.products) — All products associated with each collection, including smart collection matches
- [Collections (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/objects/Collection)
- [Countries (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/queries/deliveryProfiles) — Legacy shipping configuration. Returns a frozen snapshot for shops using [market-driven shipping](#countries-and-market-driven-shipping).
- [Custom Collections](https://shopify.dev/api/admin-rest/latest/resources/customcollection#top)
- [Customers](https://shopify.dev/api/admin-rest/latest/resources/customer#top)
- [Customer Journey Summary (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/objects/customerjourneysummary)
- [Customer Address (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/objects/Customer#field-customer-addresses)
- [Deleted Products (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/queries/events) — Product deletion events
- [Discount Codes (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/unions/DiscountCode)
- [Discount Codes Sync (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/unions/DiscountCode) — Synchronous variant of Discount Codes that returns all redeem codes for discounts with more than ~100 codes. See [Syncing discount codes](#syncing-discount-codes).
- [Disputes](https://shopify.dev/docs/api/admin-rest/latest/resources/dispute)
- [Draft Orders](https://shopify.dev/api/admin-rest/latest/resources/draftorder#top)
- [Fulfillments](https://shopify.dev/api/admin-rest/latest/resources/fulfillment)
- [Fulfillment Orders (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/objects/FulfillmentOrder) — By default, closed fulfillment orders are excluded. To include them, enable the **Include Closed Fulfillment Orders** option in the connector configuration.
- [Inventory Items (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/objects/InventoryItem)
- [Inventory Levels (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/objects/InventoryLevel)
- [Locations](https://shopify.dev/api/admin-rest/latest/resources/location)
- [Market Countries (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/queries/markets) — Shipping configuration of shops using [market-driven shipping](#countries-and-market-driven-shipping). Requires the `read_markets` scope.
- [Metafields (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/objects/Metafield) — Available as separate streams for: Articles, Blogs, Collections, Customers, Draft Orders, Locations, Orders, Pages, Product Images, Products, Product Variants, Shops, and Smart Collections
- [Order Agreements (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/objects/OrderAgreement)
- [Orders](https://shopify.dev/api/admin-rest/latest/resources/order#top) — Includes optional top-level `customer_*` fields. See [Customer fields in Orders](#customer-fields-in-orders).
- [Order Refunds](https://shopify.dev/api/admin-rest/latest/resources/refund#top)
- [Order Risks (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/objects/OrderRisk)
- [Pages](https://shopify.dev/api/admin-rest/latest/resources/page#top)
- [Price Rules](https://shopify.dev/docs/api/admin-rest/latest/resources/pricerule)
- [Products (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/queries/products)
- [Product Images (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/objects/Image)
- [Product Variants (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/queries/productVariant)
- [Shop](https://shopify.dev/api/admin-rest/latest/resources/shop)
- [Smart Collections](https://shopify.dev/api/admin-rest/latest/resources/smartcollection)
- [Tender Transactions](https://shopify.dev/api/admin-rest/latest/resources/tendertransaction)
- [Transactions](https://shopify.dev/api/admin-rest/latest/resources/transaction#top) — Used for the `transactions` stream when **Add `user_id` to Transactions (slower)** is on.
- [Transactions (GraphQL)](https://shopify.dev/docs/api/admin-graphql/latest/objects/OrderTransaction) — Used for the `transactions` stream by default. Doesn't populate `user_id`. See [Transactions created before their order](#transactions-created-before-their-order) and [Transaction status changes](#transaction-status-changes).

### Entity-Relationship Diagram (ERD)
<EntityRelationshipDiagram></EntityRelationshipDiagram>

## Customer fields in Orders

In addition to the nested `customer` object, the `Orders` stream has 26 top-level copies of customer attributes, such as `customer_id`, `customer_email`, and `customer_default_address`. Each one corresponds to an attribute of the nested `customer` object, prefixed with `customer_`. The `customer_locale` field comes directly from the Shopify order and isn't one of these copies.

These fields are always in the schema, so you can select or deselect them, but they only contain data if you turn on **Populate top-level customer fields in Orders** (`populate_top_level_orders_customer_fields`) in the source configuration. This setting is off by default.

- **Off or omitted:** All 26 fields are `null`.
- **On:** Each field contains the value of the matching attribute in `customer`. A field is `null` if the attribute is missing or the order has no customer. Shopify notes that an order [might not have a customer](https://shopify.dev/docs/api/admin-rest/latest/resources/order), for example when it was created through Shopify POS.

The connector never removes or changes the nested `customer` object. To sync only specific customer attributes, or to hash them, turn the setting on, deselect `customer`, select the `customer_*` fields you need, and configure hashing on those fields. If `customer` stays selected, its original values still reach your destination. For example, hashing or deselecting `customer_email` doesn't remove the unhashed value from `customer.email`.

If the setting is off and you select any of the 26 fields, the connector logs a warning once per sync attempt. The warning says the selected fields are redacted to `null` and that the nested `customer` object isn't redacted.

Changing the setting only affects orders the connector reads afterward:

- After you turn it on for an existing incremental connection, refresh the `Orders` stream to populate orders that were already synced.
- Turning it off doesn't clear values already written to your destination.

## Countries and market-driven shipping

Shopify is moving merchant shipping configuration from delivery profiles to [Markets](https://shopify.dev/docs/apps/build/orders-fulfillment/market-driven-shipping/upgrade-your-app). Once a shop is on market-driven shipping, the `deliveryProfiles` API that backs the `Countries` stream returns a frozen snapshot that no longer reflects changes made by the merchant.

The connector checks `shop.features.marketDrivenShipping` when the `Countries` or `Market Countries` stream starts syncing:

- Shops on legacy shipping: `Countries` syncs as before; `Market Countries` emits no records.
- Shops on market-driven shipping: `Countries` keeps emitting the snapshot of the shipping configuration as it was at migration time (and logs a warning), so previously synced data is not wiped; `Market Countries` emits one record per market region (a whole country, or a country subdivision such as a US state) with the market's current shipping options.

`Market Countries` differs from `Countries` in shape: a country that belongs to several markets appears once per market, whole-country regions carry no province list, and `shipping_enabled` / `shipping_options` are null when the market inherits its shipping configuration from a parent market. Markets of every type and status are included, so filter on `market_type = REGION` and `market_status = ACTIVE` for buyer-facing shipping countries.

Shopify's rollout starts on October 1, 2026 (merchants who opt in, plus shops that Shopify moves automatically once their installed apps are confirmed compatible) and is planned to cover all shops by July 1, 2027, so both stream behaviors coexist during that period. Nothing changes in your connection automatically and no global switch is required: keep `Countries` if you need the legacy snapshot, and enable `Market Countries` for shops that have migrated.

### Enabling Market Countries for a migrated shop

1. Make sure the connector has the `read_markets` scope. With **OAuth2.0**, re-authenticate the source on its Settings page. With **API password**, add `read_markets` to your custom app's Admin API scopes and save the source again. Without the scope, the stream is not in the catalog and the source logs a warning when the schema is discovered.
2. Refresh the source schema on the connection so `Market Countries` appears in the stream list.
3. Enable the `Market Countries` stream. You can leave `Countries` enabled; it continues to hold the last legacy snapshot.
4. Run a sync and check that `market_countries` contains one record per market region (`market_handle`, `code`, `subdivision_code`, `shipping_options`). On a shop that has not migrated yet, the stream stays empty until Shopify migrates the shop; no action is needed.

## Capturing deleted records

The connector captures deletions for records in the `Articles`, `Blogs`, `CustomCollections`, `Orders`, `Pages`, and `PriceRules` streams. When a record is deleted, the connector outputs a record with the `ID` of that record and the `deleted_at`, `deleted_message`, and `deleted_description` fields filled out. No other fields are filled out for the deleted records.

For deleted products, use the dedicated `Deleted Products` stream, which queries the Shopify GraphQL Events API for product deletion events. This stream returns records with `id` (the product ID), `deleted_at`, `deleted_message`, and `shop_url` fields.

`Deleted Products` syncs incrementally on `deleted_at`, which Shopify reports to the second. Starting in version 4.3.1, each incremental sync starts at the saved cursor's second, inclusive, so it can re-read deletion events from that second. Destinations that deduplicate on the primary key, `id`, collapse these repeats. With **Incremental | Append**, expect a few duplicate rows per sync.

Versions 4.2.3 through 4.3.0 call Shopify Admin API `2026-10`, which [changed how `>` timestamp filters work](https://shopify.dev/changelog/exclusive-timestamp-filters): a filter on a whole-second value now starts after the end of that second. On those versions, an incremental sync could skip product deletions recorded in the same second as the saved cursor. If you synced `Deleted Products` incrementally on one of those versions and suspect missing deletions, [refresh](/platform/operator-guides/refreshes) the stream.

Check the following Shopify documentation for more information about [retrieving deleted records](https://shopify.dev/docs/api/admin-rest/latest/resources/event).

## Syncing discount codes

The connector provides two streams for discount codes:

| Stream | Method | Best for |
|---|---|---|
| **Discount Codes** | Bulk Operations (async) | Stores where every discount has fewer than ~100 redeem codes. High throughput, low API cost. |
| **Discount Codes Sync** | Synchronous cursor-paginated GraphQL | Stores that have one or more discounts with **more than ~100 redeem codes**. Guarantees every code is returned. |

Shopify's Bulk Operations API silently truncates the nested `codes` connection at approximately 100 records per parent discount, even with `groupObjects: true`. If a discount has 500 codes, the bulk stream will only return ~100 of them without any error or warning.

**Discount Codes Sync** avoids this limitation by querying parent discounts with cursor pagination, then explicitly paging through each parent's child codes (up to 250 per page). The trade-off is higher per-record API cost and lower throughput compared to the bulk stream.

If a discount is deleted while **Discount Codes Sync** is paging through its codes, the connector logs a warning and skips that discount's remaining codes.

**Recommendation:** Enable the **Discount Codes Sync** stream if you have any discounts with more than ~100 redeem codes. You may run both streams simultaneously — they produce records with the same schema, so you can deduplicate downstream by `id`.

Both discount code streams re-sync every code of a discount whenever that discount is updated. See the [warning in the setup guide](#setup-guide).

**Discounts in Shopify Rollouts:** Connector versions before 4.2.3 use a Shopify API version that leaves out a discount while a serving [Rollout](https://shopify.dev/docs/apps/build/discounts/rollouts) activates or expires it for some or all buyers. Version 4.2.3 and later return these discounts, but incremental syncs don't backfill codes that were left out earlier, because their `updated_at` is older than the saved cursor. If your store has put discounts into Rollouts, [refresh and retain records](/platform/operator-guides/refreshes) for the discount code streams you sync incrementally after upgrading. While a Rollout is serving, a discount's `status` still reflects its own start and end dates, not what buyers get.

## Marketing Attribution data
Data related to [marketing attribution](https://www.shopify.com/au/blog/marketing-attribution) can be found across a few different streams. Sync these streams to understand marketing performance:
- `Customer Journey Summary` (firstVisit.source, firstVisit.sourcetype)
- `Orders` (referring_site, source_name)
- `Abandoned Checkouts` (referring_site, source_name)

## Features

| Feature                   | Supported?\(Yes/No\) |
| :------------------------ | :------------------- |
| Full Refresh Sync         | Yes                  |
| Incremental - Append Sync | Yes                  |
| Namespaces                | No                   |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

Airbyte's Shopify app accepts Admin API requests only from the IP addresses below. If you authenticate with **OAuth2.0**, the connector works only when it runs in Airbyte Cloud or Airbyte Agents. To run the connector anywhere else, such as Airbyte Open Source, authenticate with **API Password** and your own [custom app](#create-a-custom-app).

If you also use Airbyte Agents, add the [Airbyte Agents IP addresses](https://docs.airbyte.com/ai-agents/admin/ip-allowlist) to your allow list too. The table lists the addresses for both products.

| Product        | Cloud provider | Region       | IP addresses                                                                                                                    |
| :------------- | :------------- | :----------- | :------------------------------------------------------------------------------------------------------------------------------ |
| Airbyte Cloud  | GCP            | us-west3     | 34.106.109.131, 34.106.196.165, 34.106.60.246, 34.106.229.69, 34.106.127.139, 34.106.218.58, 34.106.115.240, 34.106.225.141 |
| Airbyte Cloud  | GCP            | us-central1  | 34.33.7.0/29                                                                                                                    |
| Airbyte Cloud  | AWS            | eu-west-3    | 13.37.4.46, 13.37.142.60, 35.181.124.238                                                                                        |
| Airbyte Agents | AWS            | us-west-2    | 44.226.44.242, 35.163.106.179, 44.227.212.246                                                                                   |

## Data type map

| Integration Type | Airbyte Type |
|:-----------------|:-------------|
| `string`         | `string`     |
| `number`         | `number`     |
| `array`          | `array`      |
| `object`         | `object`     |
| `boolean`        | `boolean`    |

## Limitations & Troubleshooting

</HideInUI>
<details>
<summary>

Expand to see details about Shopify connector limitations and troubleshooting

</summary>

### Connector limitations

#### Expiring OAuth access tokens

Shopify is replacing non-expiring offline access tokens with expiring ones. An expiring access token lasts one hour and comes with a refresh token. Starting in version 4.4.0, when a source's **OAuth2.0** credentials include a refresh token, the connector gets a new access token whenever the current one expires and saves the new refresh token that Shopify returns with it.

A source whose **OAuth2.0** credentials hold only a non-expiring access token keeps using that token, and upgrading the connector doesn't convert it. Starting April 1, 2027, Shopify rejects Admin API requests made with a non-expiring token from a public app, such as the Airbyte Cloud app, with a `403` error. In Airbyte Cloud, re-authenticate each **OAuth2.0** source after it's upgraded to version 4.4.0 or later and before April 1, 2027, so that it gets an expiring token. After that, don't pin the source to a version earlier than 4.4.0, because earlier versions can't refresh the token.

With expiring tokens, Shopify enforces these rules:

- **One current token per app and store.** Authenticating or re-authenticating a source retires the tokens of every other source that connects to the same store through the same app. In Airbyte Cloud, **OAuth2.0** sources normally share the Airbyte app. The other sources then fail with `Refresh token was rejected by the OAuth provider` or `Shopify authentication failed`, and re-authenticating one of them retires the tokens of the rest. Use one source per store and share it between connections.
- **A refresh token expires 90 days after it's issued.** Each sync that gets a new access token also gets a new refresh token. If a source's connections don't sync for 90 days, for example because they're paused, re-authenticate the source.
- **One refresh at a time.** Two syncs that refresh the same source's tokens at once can leave the source with a refresh token that Shopify has already replaced. Schedule connections that share a source so their syncs don't overlap.

On Airbyte Open Source, you can't use Airbyte's Shopify app (see [IP allow list](#ip-allow-list)). To use expiring tokens from your own Shopify app, select **OAuth2.0** and enter your app's **Client ID** and **Client Secret**, plus the **Access Token** and **Refresh Token** that Shopify's [authorization code grant](https://shopify.dev/docs/apps/build/authentication-authorization/access-tokens#authorization-code-grant) returns when you request it with `expiring=1`.

#### Rate limiting

Shopify has some [rate limit restrictions](https://shopify.dev/docs/api/usage/limits). Typically, there should not be issues with throttling or exceeding the rate limits but, in some edge cases, you may encounter the following warning message:

```text
"Caught retryable error '<some_error> or null' after <some_number> tries.
Waiting <some_number> seconds then retrying..."
```

This is expected when the connector hits a `429 - Rate Limit Exceeded` HTTP Error. The sync operation will continue successfully after a short backoff period.

For all Shopify GraphQL Bulk API requests, Shopify's [bulk operation limitations](https://shopify.dev/docs/api/usage/bulk-operations/queries#operation-restrictions) apply. Different request types can have different limitations.

Shopify's GraphQL Admin API reports throttling (`THROTTLED`, `MAX_COST_EXCEEDED`) and most internal errors (`INTERNAL_SERVER_ERROR`) as an HTTP `200` response that carries an error code, instead of a `429` or `500` status. For details, see Shopify's [status and error codes](https://shopify.dev/docs/api/admin-graphql/latest#status-and-error-codes). The `Countries`, `Deleted Products`, `Discount Codes Sync`, and `Market Countries` streams retry these responses a limited number of times. If the errors persist, the sync fails with a transient error and a later attempt can succeed. Any other GraphQL error fails the sync and includes Shopify's error message:

```text
Stream `<stream_name>`: Shopify GraphQL request failed: <error_message>
GraphQL query failed for stream `discount_codes_sync`: <error_message>
```

#### Missing records after bulk stream checkpointing

Version 3.3.3 fixes an issue where some incremental GraphQL Bulk streams could skip parent records after a bulk job checkpointed mid-output. The issue affected these streams:

- `metafield_customers`
- `metafield_products`
- `metafield_product_images`
- `product_images`
- `customer_address`

If you synced one of these streams on an earlier connector version and suspect missing historical records, clear the affected stream and run a sync to backfill data. Clearing a stream deletes the data Airbyte wrote for that stream in your destination. For more information, see [Clearing your data](/platform/operator-guides/clear).

#### Transactions created before their order

With offsite or redirect payment gateways, such as Klarna or Mollie, Shopify can create a transaction minutes before it creates the order. The `transactions` stream uses the transaction's `created_at` as its cursor, so connector versions before 4.2.6 skipped a transaction if the saved cursor had already moved past its `created_at` by the time its order appeared. Starting in version 4.2.6, the connector also emits a transaction that's older than the cursor if its order was created at or after the cursor.

This fix applies to the default GraphQL version of the `transactions` stream. It doesn't apply when **Add `user_id` to Transactions (slower)** is on, because the connector then reads transactions from the REST API.

The connector can emit such a transaction again on later syncs until the cursor moves past its order's creation time, so destinations that use **Incremental | Append** may get duplicate rows. Upgrading doesn't backfill transactions that earlier versions skipped. To recover them, [refresh](/platform/operator-guides/refreshes) the `transactions` stream.

#### Transaction status changes

Shopify transactions have no `updated_at` field, so the `transactions` stream uses `created_at` as its cursor. Starting in version 4.3.4, an incremental sync also emits every transaction of an order updated since the saved cursor, which is the newest transaction `created_at` already synced, minus the **Lookback Window** if one is set. This lets status changes, such as a refund going from `PENDING` to `SUCCESS`, reach the destination. Any edit to an order, such as a tag or fulfillment change, re-emits all of its transactions, and when no new transactions are created the cursor doesn't move, so the same transactions can be emitted on every sync. Use **Incremental | Append + Deduped** to keep one row per transaction. Upgrading doesn't update rows that earlier versions left stale, so refresh the `transactions` stream to correct them.

This applies to the default GraphQL `transactions` stream. Status changes are not yet captured incrementally by the REST `transactions` stream, which is used when **Add `user_id` to Transactions (slower)** is enabled, or by the `order_refunds` stream. Refresh those streams to correct stale rows.

#### Product category values

Starting in version 4.3.0, the `products` stream includes a `category` object with the product's category from Shopify's Standard Product Taxonomy, including its `id`, `name`, `full_name`, and `is_archived` status. See [TaxonomyCategory](https://shopify.dev/docs/api/admin-graphql/latest/objects/TaxonomyCategory). The field is `null` for products without a category.

Incremental syncs only re-read products whose `updated_at` has advanced, so after you upgrade, existing products keep a `null` category in your destination until they change. For the same reason, `category` values show the taxonomy as of each product's last sync. Shopify publishes a new taxonomy version up to once a quarter, and a release can rename or archive categories. To populate `category` for existing products, or to pick up taxonomy changes, [refresh](/platform/operator-guides/refreshes) the `products` stream.

#### BULK job checkpoint collisions

Incremental GraphQL Bulk streams checkpoint a bulk job once it has collected **BULK Job checkpoint (rows collected)** lines, then start the next job from the newest cursor value they saw. If a single cursor value holds more lines than that threshold, the next job cannot advance past it, and the sync fails with:

```text
The stream: `<stream_name>` checkpoint collision is detected. Try to increase the
`BULK Job checkpoint (rows collected)` to the bigger value. The stream will be
synced again during the next sync attempt.
```

This most often affects the metafield streams and `discount_codes`, where many child rows hang off one parent record, and it usually follows a bulk change in your store that stamped a large set of records with the same `updated_at` value.

**First, check whether it cleared itself.** Look at whether any sync has succeeded since the collision:

- **A later sync succeeded.** The next attempt got past the cluster on its own. No action needed, though the failed attempts still counted toward your usage.
- **No sync has succeeded since.** The stream is blocked and will not recover without a configuration change. Recent records are not reaching your destination, so treat it as urgent.

**To unblock a stream that is not recovering,** raise **BULK Job checkpoint (rows collected)** in your source configuration. The value must exceed the number of lines sharing that one cursor value, and the maximum is 1,000,000. Increase it in steps rather than jumping straight to the maximum: each bulk job then covers more data, so syncs take longer and use more temporary disk space while results are sorted.

Two things that do not help:

- **Lowering GraphQL BULK Date Range in Days.** A collision means the sync could not get past a single cursor value, and no date range can subdivide a single value.
- **Clearing the stream.** The cluster is in your source data, so a fresh sync reaches it again.

If the stream still collides at 1,000,000, or if raising the value does not change the behavior, [contact Airbyte Support](https://docs.airbyte.com/community/getting-support) — the affected cursor value is in the sync logs, on the line reading `Stream <stream_name>, continue from checkpoint:`.

#### Checkpointed BULK jobs that return no result

When a bulk job reaches the **BULK Job checkpoint (rows collected)** threshold, the connector cancels it, downloads the rows Shopify collected so far, and starts the next job from the last cursor value in those rows. Sometimes Shopify returns no result URL for the canceled job, or the result has no records within the current date range to resume from. In that case, the connector runs the same date range again and stops checkpointing that stream for the rest of the sync attempt. The sync logs a warning like this:

```text
Stream: `<stream_name>`, the BULK Job: `<job_id>` was canceled on checkpointing after `<row_count>` rows collected, but no result was returned by the API. The slice will be re-run and the checkpointing is disabled for the rest of this sync. Consider increasing the `BULK Job checkpoint (rows collected)` value to avoid this.
```

The sync continues and doesn't need any action. Checkpointing turns back on at the next sync attempt. If you see this warning often, raise **BULK Job checkpoint (rows collected)** so that fewer jobs are canceled to checkpoint.

Before version 4.2.4, this check only worked for the first date range of a sync. On later date ranges, the connector could resume from a cursor value left over from an earlier date range. It then either re-read earlier data, which produced duplicate records but no data loss, or failed the attempt with a [checkpoint collision](#bulk-job-checkpoint-collisions) error.

#### Failed and expired BULK jobs

GraphQL Bulk streams run each date range as a Shopify [bulk operation](https://shopify.dev/docs/api/usage/bulk-operations/queries). When an operation ends with a `FAILED` or `EXPIRED` [status](https://shopify.dev/docs/api/admin-graphql/latest/enums/BulkOperationStatus), the connector handles it as follows:

- **`FAILED` with error code `ACCESS_DENIED`**: The app is missing an access scope that the stream needs. The sync fails with a configuration error asking you to check your permissions for the stream. With **OAuth2.0**, re-authenticate the source. With **API Password**, add the missing `read_` scope to your custom app. See [Custom app scopes](#custom-app-scopes).
- **`FAILED` with another error code, such as `INTERNAL_SERVER_ERROR` or `TIMEOUT`**: For incremental streams that checkpoint, if Shopify returns a partial result that contains records within the current date range, the connector syncs those records and starts the next job from the last cursor value it read. Otherwise, the sync fails with a system error instead of skipping the rest of the date range. For example:

  ```text
  The BULK Job: `<job_id>` exited with FAILED and returned no partial result to resume from, errorCode: `<error_code>`, objectCount: `<count>`.
  ```

  Shopify describes these errors as [possibly intermittent](https://shopify.dev/docs/api/admin-graphql/latest/enums/BulkOperationErrorCode), so a later sync attempt may succeed without any configuration change.
- **`EXPIRED`**: The operation's result URL has expired, so the connector can't download the data. The sync fails with a system error. Shopify result URLs expire after seven days. Run the sync again to create a new bulk operation.

Before version 4.1.1, some failed BULK jobs that returned no usable partial result let the stream continue past that date range, which could leave gaps in the synced data. Before version 4.2.1, the same could happen when a job canceled to checkpoint returned no result. If you suspect missing records in a GraphQL Bulk stream synced on an earlier version, clear the affected stream and run a sync to backfill data. Clearing a stream deletes the data Airbyte wrote for that stream in your destination. For more information, see [Clearing your data](/platform/operator-guides/clear).

### Troubleshooting

- **"Shopify authentication failed: the access token is invalid or revoked"**: The connection test got a `401` response. With **OAuth2.0**, re-authenticate the source. With **API Password**, regenerate your custom app's Admin API access token and enter the new value.
- **"Shopify access is denied"**: The connection test got a `403` response. Grant the app the missing access scopes, then re-authenticate the source (**OAuth2.0**) or regenerate the Admin API access token (**API Password**). If Shopify names the missing scopes in its response, the error message lists them. For the full list of scopes the connector uses, see [Custom app scopes](#custom-app-scopes). The connection test only reads shop metadata, so it doesn't confirm that the app can read every stream.
- **"The Shopify Store name is invalid or missing"**: Enter the store handle, such as `mystore`, or its domain, such as `mystore.myshopify.com` or `https://mystore.myshopify.com`. The connector normalizes all of these to `mystore`. It rejects pasted URLs that include a path such as `/admin`, a port, credentials, a query string, a fragment, or a scheme other than `http` or `https`.
- If you encounter access errors while using **OAuth2.0** authentication, please make sure you've followed this [Shopify Article](https://help.shopify.com/en/partners/dashboard/managing-stores/request-access#request-access) to request the access to the client's store first. Once the access is granted, you should be able to proceed with **OAuth2.0** authentication.
- If you receive a "The BULK job couldn't be created at this time, since another job is running." error, please [check your operation's progress](https://shopify.dev/docs/api/usage/bulk-operations/queries#check-an-operations-progress) with the `Shopify GraphQL BULK` api.
- If you receive a "checkpoint collision is detected" error for a stream, see [BULK job checkpoint collisions](#bulk-job-checkpoint-collisions) above to tell a self-clearing failure from a blocked stream.
- If the sync logs say a BULK job "was canceled on checkpointing" and "the checkpointing is disabled for the rest of this sync", see [Checkpointed BULK jobs that return no result](#checkpointed-bulk-jobs-that-return-no-result).
- If a sync fails with a "The BULK Job: `<job_id>` exited with FAILED" or "exited with EXPIRED" error, see [Failed and expired BULK jobs](#failed-and-expired-bulk-jobs).
- If a sync fails with a "Shopify GraphQL request failed" or "GraphQL query failed for stream" error, see [Rate limiting](#rate-limiting) for how the connector handles GraphQL errors. The text after the colon is Shopify's own error message.
- If you need to cancel a `Shopify GraphQL BULK`job, please follow [these steps](https://shopify.dev/docs/api/usage/bulk-operations/queries#canceling-an-operation).  You will need the current in-progress job ID to cancel.
- Check out common troubleshooting issues for the Shopify source connector on our Airbyte Forum [here](https://github.com/airbytehq/airbyte/discussions).

</details>

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| :------ | :--- | :----------- | :------ |
| 4.4.1 | 2026-12-16 | [94505](https://github.com/airbytehq/airbyte/pull/94505) | Update the CDK to `7.51.3`, which replaces `orjson` with its patched fork `meteorjson` ([VU#691395](https://www.kb.cert.org/vuls/id/691395)). |
| 4.4.0 | 2026-12-09 | [78408](https://github.com/airbytehq/airbyte/pull/78408) | Add support for Shopify expiring offline access tokens with automatic refresh token rotation, required by Shopify starting January 1, 2027. |
| 4.3.6 | 2026-11-10 | [91709](https://github.com/airbytehq/airbyte/pull/91709) | Update dependencies |
| 4.3.5 | 2026-11-03 | [90900](https://github.com/airbytehq/airbyte/pull/90900) | Require Python 3.11 or newer, retaining support through Python 3.13 |
| 4.3.4 | 2026-11-03 | [89704](https://github.com/airbytehq/airbyte/pull/89704) | Emit `transactions` of orders updated since the saved state so transaction status changes, such as refunds going from `PENDING` to `SUCCESS`, are captured by incremental syncs; refresh `transactions` to correct stale rows |
| 4.3.3 | 2026-11-03 | [90723](https://github.com/airbytehq/airbyte/pull/90723) | Update dependencies |
| 4.3.2 | 2026-10-30 | [90254](https://github.com/airbytehq/airbyte/pull/90254) | Explain connection test authentication and access scope failures, and improve invalid store name guidance. |
| 4.3.1 | 2026-10-27 | [89760](https://github.com/airbytehq/airbyte/pull/89760) | Fix `deleted_products` incremental syncs skipping product deletions recorded in the same second as the saved cursor on Shopify API 2026-10 |
| 4.3.0 | 2026-10-20 | [88902](https://github.com/airbytehq/airbyte/pull/88902) | Add the Shopify product taxonomy `category` field to the `products` stream; refresh the `products` stream to populate it for existing products |
| 4.2.7 | 2026-10-20 | [78958](https://github.com/airbytehq/airbyte/pull/78958) | Update dependencies |
| 4.2.6 | 2026-10-19 | [87638](https://github.com/airbytehq/airbyte/pull/87638) | Emit `transactions` of newly created orders even when the transaction `created_at` predates the saved state (offsite/redirect payment methods); refresh `transactions` to recover previously skipped records |
| 4.2.5 | 2026-10-16 | [89009](https://github.com/airbytehq/airbyte/pull/89009) | Upgrade to Python 3.13 and pendulum 3 |
| 4.2.4 | 2026-10-14 | [88385](https://github.com/airbytehq/airbyte/pull/88385) | Re-run the slice instead of rewinding to a stale cursor from an earlier slice when a checkpointed BULK job has no records within the current slice |
| 4.2.3 | 2026-10-13 | [88469](https://github.com/airbytehq/airbyte/pull/88469) | Upgrade Shopify Admin API to 2026-10 so `discount_codes` and `discount_codes_sync` no longer leave out discounts affected by a serving Shopify Rollout; see [Syncing discount codes](#syncing-discount-codes) to backfill them. Retry GraphQL pages that Shopify fails with a throttling or `INTERNAL_SERVER_ERROR` code in `deleted_products`, `countries`, `market_countries` and `discount_codes_sync`, fail `deleted_products` on other GraphQL errors instead of completing silently, skip discounts deleted mid-sync in `discount_codes_sync`, and stop the `product_images` query from growing with every slice |
| 4.2.2 | 2026-10-12 | [88405](https://github.com/airbytehq/airbyte/pull/88405) | Fix `countries` returning no records when a second `Countries` stream is read in the same process: keep the dedup list per stream instance instead of on the class |
| 4.2.1 | 2026-10-08 | [87001](https://github.com/airbytehq/airbyte/pull/87001) | Re-run the slice with checkpointing disabled instead of silently skipping it when a checkpointed BULK job is canceled and returns no result URL |
| 4.2.0 | 2026-09-29 | [87007](https://github.com/airbytehq/airbyte/pull/87007) | Add selectable top-level `customer_*` fields to `orders`, populated by the optional `populate_top_level_orders_customer_fields` setting (default: false); fields remain null when disabled |
| 4.1.1 | 2026-09-28 | [86966](https://github.com/airbytehq/airbyte/pull/86966) | Fail the stream instead of silently skipping the slice when a failed BULK job returns no partial result or no records to resume from; retry failed BULK jobs as system errors (`ACCESS_DENIED` is a config error); show BULK error details to the user |
| 4.1.0 | 2026-09-24 | [86493](https://github.com/airbytehq/airbyte/pull/86493) | Add `market_countries` stream for shops on market-driven shipping (requires `read_markets`); `countries` logs a warning for such shops since `deliveryProfiles` returns a frozen snapshot; `countries` and `market_countries` retry throttled pages and fail on other Shopify GraphQL `errors` responses instead of completing a partial snapshot |
| 4.0.3 | 2026-09-17 | [86371](https://github.com/airbytehq/airbyte/pull/86371) | Fix `ValueError: year 0 is out of range` when the lookback window is applied to an empty stream state |
| 4.0.2 | 2026-09-16 | [83335](https://github.com/airbytehq/airbyte/pull/83335) | Upgrade Shopify API version to 2026-07 |
| 4.0.1 | 2026-09-14 | [81363](https://github.com/airbytehq/airbyte/pull/81363) | Classify Shopify authentication errors as config errors instead of system errors during bulk job creation |
| 4.0.0 | 2026-08-11 | [81339](https://github.com/airbytehq/airbyte/pull/81339) | Add missing `format: date-time` annotations to datetime fields in `orders` and `order_refunds`. `orders.processed_at` and `order_refunds.processed_at` change column type in typed destinations and require a schema refresh and resync. See the [migration guide](./shopify-migrations.md#upgrading-to-400). |
| 3.5.1 | 2026-06-24 | [80787](https://github.com/airbytehq/airbyte/pull/80787) | Validate and normalize the `shop` config value: accept a bare subdomain or full myshopify URL, and reject malformed input with a clear config error. The normalized handle is also written to the `shop_url` record field, so previously-malformed configs now emit a clean value. |
| 3.5.0 | 2026-06-11 | [79624](https://github.com/airbytehq/airbyte/pull/79624) | Add new synchronous cursor-paginated `discount_codes_sync` stream with support for >100 redeem codes per discount |
| 3.4.1 | 2026-06-10 | [78513](https://github.com/airbytehq/airbyte/pull/78513) | Enable `groupObjects: true` on the `discount_codes` bulk query to preserve grouped output for stores with many redeem codes per discount. |
| 3.4.0 | 2026-05-19 | [76192](https://github.com/airbytehq/airbyte/pull/76192) | Add `lookback_window_in_days` config option to re-fetch recent records during incremental syncs, preventing missing data from race conditions or late-arriving updates. |
| 3.3.3 | 2026-05-11 | [77005](https://github.com/airbytehq/airbyte/pull/77005) | Fix some incremental GraphQL Bulk streams silently skipping parent records when a bulk job checkpoints mid-output. Use the parent cursor tracked by the bulk record producer to advance the next slice, not the child record's cursor. |
| 3.3.2 | 2026-04-24 | [76969](https://github.com/airbytehq/airbyte/pull/76969) | Replace in-memory sort of bulk GraphQL records with a disk-backed external merge sort to fix OOM failures on large metafield syncs |
| 3.3.1 | 2026-04-22 | [76920](https://github.com/airbytehq/airbyte/pull/76920) | Fix `AttributeError` from null logger in `LimitReducingErrorHandler` when handling non-500 HTTP errors |
| 3.3.0 | 2026-04-15 | [76327](https://github.com/airbytehq/airbyte/pull/76327) | Upgrade airbyte-cdk dependency from v6 to v7 |
| 3.2.3 | 2026-03-26 | [75255](https://github.com/airbytehq/airbyte/pull/75255) | Upgrade Shopify API version from 2025-01 to 2025-10 |
| 3.2.2 | 2026-03-09 | [72849](https://github.com/airbytehq/airbyte/pull/72849) | Fix missing fulfillment orders by querying fulfillmentOrders endpoint directly; add configurable `fulfillment_orders_include_closed` option (default: false) |
| 3.2.1 | 2026-02-04 | [72810](https://github.com/airbytehq/airbyte/pull/72810) | feat(source-shopify): Add id and position fields to product_variants.options schema (AI-Triage PR) |
| 3.2.0 | 2026-01-28 | [72209](https://github.com/airbytehq/airbyte/pull/72209) | Add `CollectionProducts` stream for all product-collection associations |
| 3.1.2 | 2026-01-15 | [71188](https://github.com/airbytehq/airbyte/pull/71188) | Handle CDK exceptions in connection check |
| 3.1.1 | 2026-01-06 | [71035](https://github.com/airbytehq/airbyte/pull/71035) | Fix IndexError in countries stream when profile_location_groups is empty |
| 3.1.0 | 2026-01-05 | [71005](https://github.com/airbytehq/airbyte/pull/71005) | Add `deleted_products` stream using GraphQL Events API |
| 3.0.13 | 2025-10-21 | [68245](https://github.com/airbytehq/airbyte/pull/68245) | Update dependencies |
| 3.0.12 | 2025-10-14 | [67805](https://github.com/airbytehq/airbyte/pull/67805) | Update dependencies |
| 3.0.11 | 2025-10-07 | [67448](https://github.com/airbytehq/airbyte/pull/67448) | Update dependencies |
| 3.0.10 | 2025-09-30 | [66904](https://github.com/airbytehq/airbyte/pull/66904) | Update dependencies |
| 3.0.9 | 2025-09-16 | [66291](https://github.com/airbytehq/airbyte/pull/66291) | Promoting release candidate 3.0.9-rc.1 to a main version. |
| 3.0.9-rc.1 | 2025-09-09 | [65987](https://github.com/airbytehq/airbyte/pull/65987) | Use filter field value to adjust slice for streams with ID cursor field. |
| 3.0.8 | 2025-09-04 | [65552](https://github.com/airbytehq/airbyte/pull/65552) | Fix Incremental Syncs for Metafield child streams. |
| 3.0.7 | 2025-06-02 | [59015](https://github.com/airbytehq/airbyte/pull/59015) | 🐙 source-shopify: Update dependencies [2025-05-17] |
| 3.0.6 | 2025-05-28 | [60797](https://github.com/airbytehq/airbyte/pull/60797) | Fix 500s on `orders` & `order_refunds` streams by adding dynamic page limit. |
| 3.0.5 | 2025-04-23 | [58598](https://github.com/airbytehq/airbyte/pull/58598) | Fix AttributeError with Null `measurement_weight` fields for `product_variants` streams |
| 3.0.4 | 2025-04-19 | [58431](https://github.com/airbytehq/airbyte/pull/58431) | Update dependencies |
| 3.0.3 | 2025-04-12 | [57984](https://github.com/airbytehq/airbyte/pull/57984) | Update dependencies |
| 3.0.2 | 2025-04-05 | [57449](https://github.com/airbytehq/airbyte/pull/57449) | Update dependencies |
| 3.0.1 | 2025-03-29 | [56861](https://github.com/airbytehq/airbyte/pull/56861) | Update dependencies |
| 3.0.0 | 2025-03-27 | [55823](https://github.com/airbytehq/airbyte/pull/55823) | Update API version |
| 2.6.7 | 2025-03-22 | [56316](https://github.com/airbytehq/airbyte/pull/56316) | Update dependencies |
| 2.6.6 | 2025-03-08 | [55621](https://github.com/airbytehq/airbyte/pull/55621) | Update dependencies |
| 2.6.5 | 2025-03-01 | [55126](https://github.com/airbytehq/airbyte/pull/55126) | Update dependencies |
| 2.6.4 | 2025-02-22 | [54477](https://github.com/airbytehq/airbyte/pull/54477) | Update dependencies |
| 2.6.3 | 2025-02-15 | [51983](https://github.com/airbytehq/airbyte/pull/51983) | Update dependencies |
| 2.6.2 | 2025-01-14 | [50976](https://github.com/airbytehq/airbyte/pull/50976) | Retry requests that return HTTP 500 |
| 2.6.1 | 2025-02-16 | [51602](https://github.com/airbytehq/airbyte/pull/51602) | Updated the `UpgradeDeadline` for the deprecation notice about [this change](https://github.com/airbytehq/airbyte/pull/51037) |
| 2.6.0 | 2025-01-15 | [51037](https://github.com/airbytehq/airbyte/pull/51037) | Deprecated the `ProductsGraphQL` and `CustomerSavedSearch` stream from the stream catalog |
| 2.5.18 | 2025-01-11 | [51326](https://github.com/airbytehq/airbyte/pull/51326) | Update dependencies |
| 2.5.17 | 2025-01-06 | [50884](https://github.com/airbytehq/airbyte/pull/50884) | Add `moments` field `Customer Journey Summary` stream |
| 2.5.16 | 2025-01-04 | [50938](https://github.com/airbytehq/airbyte/pull/50938) | Update dependencies |
| 2.5.15 | 2024-12-28 | [50779](https://github.com/airbytehq/airbyte/pull/50779) | Update dependencies |
| 2.5.14 | 2024-12-21 | [49088](https://github.com/airbytehq/airbyte/pull/49088) | Update dependencies |
| 2.5.13 | 2024-12-11 | [49134](https://github.com/airbytehq/airbyte/pull/49134) | Added `checkpointed value` collision detection for BULK-supported streams |
| 2.5.12 | 2024-11-25 | [48661](https://github.com/airbytehq/airbyte/pull/48661) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 2.5.11 | 2024-11-07 | [48402](https://github.com/airbytehq/airbyte/pull/48402) | Add `image_src`, `image_url`, including `options` to `Product Variants` stream |
| 2.5.10 | 2024-11-05 | [48322](https://github.com/airbytehq/airbyte/pull/48322) | Update dependencies |
| 2.5.9 | 2024-10-29 | [47814](https://github.com/airbytehq/airbyte/pull/47814) | Update dependencies |
| 2.5.8 | 2024-10-28 | [47044](https://github.com/airbytehq/airbyte/pull/47044) | Update dependencies |
| 2.5.7 | 2024-10-14 | [46552](https://github.com/airbytehq/airbyte/pull/46552) | Add `parent state` tracking for BULK sub-streams |
| 2.5.6 | 2024-10-12 | [46844](https://github.com/airbytehq/airbyte/pull/46844) | Update dependencies |
| 2.5.5 | 2024-10-05 | [46578](https://github.com/airbytehq/airbyte/pull/46578) | Raise exception on missing stream |
| 2.5.4 | 2024-10-05 | [45759](https://github.com/airbytehq/airbyte/pull/45759) | Update dependencies |
| 2.5.3 | 2024-09-27 | [46095](https://github.com/airbytehq/airbyte/pull/46095) | Fixed duplicates for `Product Images`, `Metafield Product Images` and `Metafield Products` streams for Incremental syncs |
| 2.5.2 | 2024-09-17 | [45633](https://github.com/airbytehq/airbyte/pull/45633) | Adds `read_inventory` as a required scope for `product_variants` stream |
| 2.5.1 | 2024-09-14 | [45255](https://github.com/airbytehq/airbyte/pull/45255) | Update dependencies |
| 2.5.0 | 2024-09-06 | [45190](https://github.com/airbytehq/airbyte/pull/45190) | Migrate to CDK v5 |
| 2.4.24 | 2024-09-03 | [45116](https://github.com/airbytehq/airbyte/pull/45116) | Have message and description be nullable for custom_collections deleted events |
| 2.4.23 | 2024-08-31 | [44971](https://github.com/airbytehq/airbyte/pull/44971) | Update dependencies |
| 2.4.22 | 2024-08-24 | [44723](https://github.com/airbytehq/airbyte/pull/44723) | Update dependencies |
| 2.4.21 | 2024-08-17 | [44318](https://github.com/airbytehq/airbyte/pull/44318) | Update dependencies |
| 2.4.20 | 2024-08-12 | [43834](https://github.com/airbytehq/airbyte/pull/43834) | Update dependencies |
| 2.4.19 | 2024-08-10 | [43194](https://github.com/airbytehq/airbyte/pull/43194) | Update dependencies |
| 2.4.18 | 2024-08-06 | [43326](https://github.com/airbytehq/airbyte/pull/43326) | Added missing `type` type for `customer_journey_summary` field for `Customer Journey Summary` stream schema |
| 2.4.17 | 2024-08-02 | [42973](https://github.com/airbytehq/airbyte/pull/42973) | Fixed `FAILED` Job handling for `no-checkpointing` BULK Streams, fixed STATE collision for REST Streams with `Deleted Events` |
| 2.4.16 | 2024-07-21 | [42095](https://github.com/airbytehq/airbyte/pull/42095) | Added the `Checkpointing` for the `BULK` streams, fixed the `store` redirection |
| 2.4.15 | 2024-07-27 | [42806](https://github.com/airbytehq/airbyte/pull/42806) | Update dependencies |
| 2.4.14 | 2024-07-20 | [42150](https://github.com/airbytehq/airbyte/pull/42150) | Update dependencies |
| 2.4.13 | 2024-07-13 | [41809](https://github.com/airbytehq/airbyte/pull/41809) | Update dependencies |
| 2.4.12 | 2024-07-10 | [41103](https://github.com/airbytehq/airbyte/pull/41103) | Update dependencies |
| 2.4.11 | 2024-07-09 | [41068](https://github.com/airbytehq/airbyte/pull/41068) | Added `options` field to `Product Variants` stream |
| 2.4.10 | 2024-07-09 | [41042](https://github.com/airbytehq/airbyte/pull/41042) | Use latest `CDK`: 3.0.0 |
| 2.4.9 | 2024-07-06 | [40768](https://github.com/airbytehq/airbyte/pull/40768) | Update dependencies |
| 2.4.8 | 2024-07-03 | [40707](https://github.com/airbytehq/airbyte/pull/40707) | Fixed the bug when `product_images` stream emitted records with no `primary_key` |
| 2.4.7 | 2024-06-27 | [40593](https://github.com/airbytehq/airbyte/pull/40593) | Use latest `CDK` version possible |
| 2.4.6 | 2024-06-26 | [40526](https://github.com/airbytehq/airbyte/pull/40526) | Made `BULK Job termination threshold` limit adjustable from `input configuration`, increased the default value to `1 hour`. |
| 2.4.5 | 2024-06-25 | [40484](https://github.com/airbytehq/airbyte/pull/40484) | Update dependencies |
| 2.4.4 | 2024-06-19 | [39594](https://github.com/airbytehq/airbyte/pull/39594) | Extended the `Discount Codes`, `Fulfillment Orders`, `Inventory Items`, `Inventory Levels`, `Products`, `Product Variants` and `Transactions` stream schemas |
| 2.4.3 | 2024-06-06 | [38084](https://github.com/airbytehq/airbyte/pull/38084) | add resiliency on some transient errors using the HttpClient |
| 2.4.1 | 2024-06-20 | [39651](https://github.com/airbytehq/airbyte/pull/39651) | Update dependencies |
| 2.4.0 | 2024-06-17 | [39527](https://github.com/airbytehq/airbyte/pull/39527) | Added new stream `Order Agreements` |
| 2.3.0 | 2024-06-14 | [39487](https://github.com/airbytehq/airbyte/pull/39487) | Added new stream `Customer Journey Summary` |
| 2.2.3 | 2024-06-06 | [38084](https://github.com/airbytehq/airbyte/pull/38084) | add resiliency on some transient errors using the HttpClient |
| 2.2.2 | 2024-06-04 | [39019](https://github.com/airbytehq/airbyte/pull/39019) | [autopull] Upgrade base image to v1.2.1 |
| 2.2.1 | 2024-05-30 | [38769](https://github.com/airbytehq/airbyte/pull/38769) | Have products stream return all the tags comma separated |
| 2.2.0 | 2024-05-29 | [38746](https://github.com/airbytehq/airbyte/pull/38746) | Updated countries schema |
| 2.1.4 | 2024-05-24 | [38610](https://github.com/airbytehq/airbyte/pull/38610) | Updated the source `API Version` to `2024-04` |
| 2.1.3 | 2024-05-23 | [38464](https://github.com/airbytehq/airbyte/pull/38464) | Added missing fields to `Products` stream |
| 2.1.2 | 2024-05-23 | [38352](https://github.com/airbytehq/airbyte/pull/38352) | Migrated `Order Risks` stream to `GraphQL BULK` |
| 2.1.1 | 2024-05-20 | [38251](https://github.com/airbytehq/airbyte/pull/38251) | Replace AirbyteLogger with logging.Logger |
| 2.1.0 | 2024-05-02 | [37767](https://github.com/airbytehq/airbyte/pull/37767) | Migrated `Products`, `Product Images` and `Product Variants` to `GraphQL BULK` |
| 2.0.8 | 2024-05-02 | [37589](https://github.com/airbytehq/airbyte/pull/37589) | Added retry for known HTTP Errors for BULK streams |
| 2.0.7 | 2024-04-24 | [36660](https://github.com/airbytehq/airbyte/pull/36660) | Schema descriptions |
| 2.0.6 | 2024-04-22 | [37468](https://github.com/airbytehq/airbyte/pull/37468) | Fixed one time retry for `Internal Server Error` for BULK streams |
| 2.0.5 | 2024-04-03 | [36788](https://github.com/airbytehq/airbyte/pull/36788) | Added ability to dynamically adjust the size of the `slice` |
| 2.0.4 | 2024-03-22 | [36355](https://github.com/airbytehq/airbyte/pull/36355) | Update CDK version to ensure Per-Stream Error Messaging and Record Counts In State (features were already there so just upping the version) |
| 2.0.3 | 2024-03-15 | [36170](https://github.com/airbytehq/airbyte/pull/36170) | Fixed the `STATE` messages emittion frequency for the `nested` sub-streams |
| 2.0.2 | 2024-03-12 | [36000](https://github.com/airbytehq/airbyte/pull/36000) | Fix and issue where invalid shop name causes index out of bounds error |
| 2.0.1 | 2024-03-11 | [35952](https://github.com/airbytehq/airbyte/pull/35952) | Fixed the issue when `start date` is missing but the `stream` required it |
| 2.0.0 | 2024-02-12 | [32345](https://github.com/airbytehq/airbyte/pull/32345) | Fixed the issue with `state` causing the `substreams` to skip the records, made `metafield_*`: `collections, customers, draft_orders, locations, orders, product_images, product_variants, products`, and `fulfillment_orders, collections, discount_codes, inventory_levels, inventory_items, transactions_graphql, customer_address` streams to use `BULK Operations` instead of `REST` |
| 1.1.8 | 2024-02-12 | [35166](https://github.com/airbytehq/airbyte/pull/35166) | Manage dependencies with Poetry. |
| 1.1.7 | 2024-01-19 | [33804](https://github.com/airbytehq/airbyte/pull/33804) | Updated documentation with list of all supported streams |
| 1.1.6 | 2024-01-04 | [33414](https://github.com/airbytehq/airbyte/pull/33414) | Prepare for airbyte-lib |
| 1.1.5 | 2023-12-28 | [33827](https://github.com/airbytehq/airbyte/pull/33827) | Fix GraphQL query |
| 1.1.4 | 2023-10-19 | [31599](https://github.com/airbytehq/airbyte/pull/31599) | Base image migration: remove Dockerfile and use the python-connector-base image |
| 1.1.3 | 2023-10-17 | [31500](https://github.com/airbytehq/airbyte/pull/31500) | Fixed the issue caused by the `missing access token` while setup the new source and not yet authenticated |
| 1.1.2 | 2023-10-13 | [31381](https://github.com/airbytehq/airbyte/pull/31381) | Fixed the issue caused by the `state` presence while fetching the `deleted events` with pagination |
| 1.1.1 | 2023-09-18 | [30560](https://github.com/airbytehq/airbyte/pull/30560) | Performance testing - include socat binary in docker image |
| 1.1.0 | 2023-09-07 | [30246](https://github.com/airbytehq/airbyte/pull/30246) | Added ability to fetch `destroyed` records for `Articles, Blogs, CustomCollections, Orders, Pages, PriceRules, Products` |
| 1.0.0 | 2023-08-11 | [29361](https://github.com/airbytehq/airbyte/pull/29361) | Migrate to the `2023-07` Shopify API Version |
| 0.6.2 | 2023-08-09 | [29302](https://github.com/airbytehq/airbyte/pull/29302) | Handle the `Internal Server Error` when entity could be fetched |
| 0.6.1 | 2023-08-08 | [28291](https://github.com/airbytehq/airbyte/pull/28291) | Allow `shop` field to accept `*.myshopify.com` shop names, updated `OAuth Spec` |
| 0.6.0 | 2023-08-02 | [28770](https://github.com/airbytehq/airbyte/pull/28770) | Added `Disputes` stream |
| 0.5.1 | 2023-07-13 | [28700](https://github.com/airbytehq/airbyte/pull/28700) | Improved `error messages` with more user-friendly description, refactored code |
| 0.5.0 | 2023-06-13 | [27732](https://github.com/airbytehq/airbyte/pull/27732) | License Update: Elv2 |
| 0.4.0 | 2023-06-13 | [27083](https://github.com/airbytehq/airbyte/pull/27083) | Added `CustomerSavedSearch`, `CustomerAddress` and `Countries` streams |
| 0.3.4 | 2023-05-10 | [25961](https://github.com/airbytehq/airbyte/pull/25961) | Added validation for `shop` in input configuration (accepts non-url-like inputs) |
| 0.3.3 | 2023-04-12 | [25110](https://github.com/airbytehq/airbyte/pull/25110) | Fixed issue when `cursor_field` is `"None"`, added missing properties to stream schemas, fixed `access_scopes` validation error |
| 0.3.2 | 2023-02-27 | [23473](https://github.com/airbytehq/airbyte/pull/23473) | Fixed OOM / Memory leak issue for Airbyte Cloud |
| 0.3.1 | 2023-01-16 | [21461](https://github.com/airbytehq/airbyte/pull/21461) | Added `discount_applications` to `orders` stream |
| 0.3.0 | 2022-11-16 | [19492](https://github.com/airbytehq/airbyte/pull/19492) | Added support for graphql and add a graphql products stream |
| 0.2.0 | 2022-10-21 | [18298](https://github.com/airbytehq/airbyte/pull/18298) | Updated API version to the `2022-10`, make stream schemas backward cpmpatible |
| 0.1.39 | 2022-10-13 | [17962](https://github.com/airbytehq/airbyte/pull/17962) | Added metafield streams; support for nested list streams |
| 0.1.38 | 2022-10-10 | [17777](https://github.com/airbytehq/airbyte/pull/17777) | Fixed `404` for configured streams, fix missing `cursor` error for old records |
| 0.1.37 | 2022-04-30 | [12500](https://github.com/airbytehq/airbyte/pull/12500) | Improve input configuration copy |
| 0.1.36 | 2022-03-22 | [9850](https://github.com/airbytehq/airbyte/pull/9850) | Added `BalanceTransactions` stream |
| 0.1.35 | 2022-03-07 | [10915](https://github.com/airbytehq/airbyte/pull/10915) | Fixed a bug which caused `full-refresh` syncs of child REST entities configured for `incremental` |
| 0.1.34 | 2022-03-02 | [10794](https://github.com/airbytehq/airbyte/pull/10794) | Minor specification re-order, fixed links in documentation |
| 0.1.33 | 2022-02-17 | [10419](https://github.com/airbytehq/airbyte/pull/10419) | Fixed wrong field type for tax_exemptions for `Abandoned_checkouts` stream |
| 0.1.32 | 2022-02-18 | [10449](https://github.com/airbytehq/airbyte/pull/10449) | Added `tender_transactions` stream |
| 0.1.31 | 2022-02-08 | [10175](https://github.com/airbytehq/airbyte/pull/10175) | Fixed compatibility issues for legacy user config |
| 0.1.30 | 2022-01-24 | [9648](https://github.com/airbytehq/airbyte/pull/9648) | Added permission validation before sync |
| 0.1.29 | 2022-01-20 | [9248](https://github.com/airbytehq/airbyte/pull/9248) | Added `shop_url` to the record for all streams |
| 0.1.28 | 2022-01-19 | [9591](https://github.com/airbytehq/airbyte/pull/9591) | Implemented `OAuth2.0` authentication method for Airbyte Cloud |
| 0.1.27 | 2021-12-22 | [9049](https://github.com/airbytehq/airbyte/pull/9049) | Updated connector fields title/description |
| 0.1.26 | 2021-12-14 | [8597](https://github.com/airbytehq/airbyte/pull/8597) | Fixed `mismatched number of tables` for base-normalization, increased performance of `order_refunds` stream |
| 0.1.25 | 2021-12-02 | [8297](https://github.com/airbytehq/airbyte/pull/8297) | Added Shop stream |
| 0.1.24 | 2021-11-30 | [7783](https://github.com/airbytehq/airbyte/pull/7783) | Reviewed and corrected schemas for all streams |
| 0.1.23 | 2021-11-15 | [7973](https://github.com/airbytehq/airbyte/pull/7973) | Added `InventoryItems` |
| 0.1.22 | 2021-10-18 | [7107](https://github.com/airbytehq/airbyte/pull/7107) | Added FulfillmentOrders, Fulfillments streams |
| 0.1.21 | 2021-10-14 | [7382](https://github.com/airbytehq/airbyte/pull/7382) | Fixed `InventoryLevels` primary key |
| 0.1.20 | 2021-10-14 | [7063](https://github.com/airbytehq/airbyte/pull/7063) | Added `Location` and `InventoryLevels` as streams |
| 0.1.19 | 2021-10-11 | [6951](https://github.com/airbytehq/airbyte/pull/6951) | Added support of `OAuth 2.0` authorisation option |
| 0.1.18 | 2021-09-21 | [6056](https://github.com/airbytehq/airbyte/pull/6056) | Added `pre_tax_price` to the `orders/line_items` schema |
| 0.1.17 | 2021-09-17 | [5244](https://github.com/airbytehq/airbyte/pull/5244) | Created data type enforcer for converting prices into numbers |
| 0.1.16 | 2021-09-09 | [5945](https://github.com/airbytehq/airbyte/pull/5945) | Fixed the connector's performance for `Incremental refresh` |
| 0.1.15 | 2021-09-02 | [5853](https://github.com/airbytehq/airbyte/pull/5853) | Fixed `amount` type in `order_refund` schema |
| 0.1.14 | 2021-09-02 | [5801](https://github.com/airbytehq/airbyte/pull/5801) | Fixed `line_items/discount allocations` & `duties` parts of `orders` schema |
| 0.1.13 | 2021-08-17 | [5470](https://github.com/airbytehq/airbyte/pull/5470) | Fixed rate limits throttling |
| 0.1.12 | 2021-08-09 | [5276](https://github.com/airbytehq/airbyte/pull/5276) | Added status property to product schema |
| 0.1.11 | 2021-07-23 | [4943](https://github.com/airbytehq/airbyte/pull/4943) | Fixed products schema up to API 2021-07 |
| 0.1.10 | 2021-07-19 | [4830](https://github.com/airbytehq/airbyte/pull/4830) | Fixed for streams json schemas, upgrade to API version 2021-07 |
| 0.1.9 | 2021-07-04 | [4472](https://github.com/airbytehq/airbyte/pull/4472) | Incremental sync is now using updated_at instead of since_id by default |
| 0.1.8 | 2021-06-29 | [4121](https://github.com/airbytehq/airbyte/pull/4121) | Added draft orders stream |
| 0.1.7 | 2021-06-26 | [4290](https://github.com/airbytehq/airbyte/pull/4290) | Fixed the bug when limiting output records to 1 caused infinity loop |
| 0.1.6 | 2021-06-24 | [4009](https://github.com/airbytehq/airbyte/pull/4009) | Added pages, price rules and discount codes streams |
| 0.1.5 | 2021-06-10 | [3973](https://github.com/airbytehq/airbyte/pull/3973) | Added `AIRBYTE_ENTRYPOINT` for Kubernetes support |
| 0.1.4 | 2021-06-09 | [3926](https://github.com/airbytehq/airbyte/pull/3926) | New attributes to Orders schema |
| 0.1.3 | 2021-06-08 | [3787](https://github.com/airbytehq/airbyte/pull/3787) | Added Native Shopify Source Connector |

</details>
