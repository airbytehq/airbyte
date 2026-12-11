# WooCommerce

This page contains the setup guide and reference information for the WooCommerce source connector.

## Prerequisites

To set up the WooCommerce source connector, you need:

- WooCommerce 3.5 or later
- WordPress 4.4 or later
- Pretty permalinks enabled in **Settings > Permalinks** so that custom endpoints are supported. For example, `/%year%/%monthnum%/%day%/%postname%/`. Default permalinks don't work.
- A store reachable over HTTPS. The connector authenticates with HTTP Basic authentication over `https://<your-shop>/wp-json/wc/v3`, so a valid TLS certificate is required.

You also need a WooCommerce REST API key with read permissions. The setup process generates a **Consumer key** and **Consumer secret** that you use to authenticate.

## Setup guide

### Step 1: Generate WooCommerce REST API keys

1. In your WordPress admin panel, go to **WooCommerce > Settings > Advanced > REST API**.
2. Click **Add key**.
3. Enter a description, select the WordPress user the key belongs to, and set the permissions to **Read**.
4. Click **Generate API key**.
5. Copy the **Consumer key** and **Consumer secret**. The consumer secret is only displayed once.

Requests made with the key inherit the selected user's WordPress roles and capabilities, so choose a user who can read everything you want to sync. If the WordPress user is deleted later, the key stops working and you must generate a new one.

Airbyte tests the connection by reading the `System status tools` endpoint (`/system_status/tools`). If the key's user can't access WooCommerce system status, the connection test fails even when the streams you want to sync are readable.

For more details, see the [WooCommerce REST API authentication documentation](https://woocommerce.github.io/woocommerce-rest-api-docs/#authentication).

### Step 2: Set up the WooCommerce connector in Airbyte

<!-- env:cloud -->

### For Airbyte Cloud:

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. In the left navigation bar, click **Sources**. In the top-right corner, click **+ New source**.
3. Select **WooCommerce** from the Source type dropdown and enter a name for the connector.
4. Enter the consumer key from Step 1 into the **Customer Key** field, and the consumer secret into the **Customer Secret** field.
5. Enter the **Shop Name**. For `https://EXAMPLE.com`, the shop name is `EXAMPLE.com`.
6. Choose the **Start Date** to begin syncing data from.
7. (Optional) Adjust the **Number of Concurrent Threads** to control sync parallelism. The default is 5. Higher values can speed up syncs but may cause rate limiting depending on your hosting provider. Valid range: 2-12.

<!-- /env:cloud -->
<!-- env:oss -->

### For Airbyte Open Source:

1. Navigate to the Airbyte Open Source dashboard.
2. Click **Sources**, then click **+ New source**.
3. Select **WooCommerce** from the Source type dropdown and enter a name for the connector.
4. Enter the consumer key from Step 1 into the **Customer Key** field, and the consumer secret into the **Customer Secret** field.
5. Enter the **Shop Name**. For `https://EXAMPLE.com`, the shop name is `EXAMPLE.com`.
6. Choose the **Start Date** to begin syncing data from.
7. (Optional) Adjust the **Number of Concurrent Threads** to control sync parallelism. The default is 5. Higher values can speed up syncs but may cause rate limiting depending on your hosting provider. Valid range: 2-12.
<!-- /env:oss -->

## Supported sync modes

The WooCommerce source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

- [Full Refresh - Overwrite](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-overwrite/)
- [Full Refresh - Append](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-append)
- [Incremental - Append](https://docs.airbyte.com/understanding-airbyte/connections/incremental-append)
- [Incremental - Append + Deduped](https://docs.airbyte.com/understanding-airbyte/connections/incremental-append-deduped)

## Supported streams

| Stream | Cursor field | Notes |
| ------ | ------------ | ----- |
| [Coupons](https://woocommerce.github.io/woocommerce-rest-api-docs/#coupons) | `date_modified_gmt` | |
| [Customers](https://woocommerce.github.io/woocommerce-rest-api-docs/#customers) | `date_modified_gmt` | The connector doesn't send modification-date filters for this stream. It reads customers and filters records locally using the cursor. |
| [Orders](https://woocommerce.github.io/woocommerce-rest-api-docs/#orders) | `date_modified_gmt` | |
| [Order notes](https://woocommerce.github.io/woocommerce-rest-api-docs/#order-notes) | | Child of **Orders**. Airbyte requests notes for each order. |
| [Payment gateways](https://woocommerce.github.io/woocommerce-rest-api-docs/#payment-gateways) | | |
| [Product attributes](https://woocommerce.github.io/woocommerce-rest-api-docs/#product-attributes) | | |
| [Product attribute terms](https://woocommerce.github.io/woocommerce-rest-api-docs/#product-attribute-terms) | | Child of **Product attributes**. Airbyte requests terms for each attribute. |
| [Product categories](https://woocommerce.github.io/woocommerce-rest-api-docs/#product-categories) | | |
| [Product reviews](https://woocommerce.github.io/woocommerce-rest-api-docs/#product-reviews) | `date_created_gmt` | Incremental syncs track creation rather than modification. Editing a review doesn't advance this cursor. |
| [Product shipping classes](https://woocommerce.github.io/woocommerce-rest-api-docs/#product-shipping-classes) | | |
| [Product tags](https://woocommerce.github.io/woocommerce-rest-api-docs/#product-tags) | | |
| [Product variations](https://woocommerce.github.io/woocommerce-rest-api-docs/#product-variations) | | Child of **Products**. Airbyte requests variations for each product. |
| [Products](https://woocommerce.github.io/woocommerce-rest-api-docs/#products) | `date_modified_gmt` | |
| [Refunds](https://woocommerce.github.io/woocommerce-rest-api-docs/#refunds) | | Child of **Orders**. Airbyte requests refunds for each order. |
| [Shipping methods](https://woocommerce.github.io/woocommerce-rest-api-docs/#shipping-methods) | | |
| [Shipping zone locations](https://woocommerce.github.io/woocommerce-rest-api-docs/#shipping-zone-locations) | | Child of **Shipping zones**. Airbyte requests locations for each zone. |
| [Shipping zone methods](https://woocommerce.github.io/woocommerce-rest-api-docs/#shipping-zone-methods) | | Child of **Shipping zones**. Airbyte requests methods for each zone. |
| [Shipping zones](https://woocommerce.github.io/woocommerce-rest-api-docs/#shipping-zones) | | |
| [System status tools](https://woocommerce.github.io/woocommerce-rest-api-docs/#system-status-tools) | | Airbyte uses this stream for the connection test. |
| [Tax classes](https://woocommerce.github.io/woocommerce-rest-api-docs/#tax-classes) | | |
| [Tax rates](https://woocommerce.github.io/woocommerce-rest-api-docs/#tax-rates) | | |

Streams with a cursor field support incremental syncs. All other streams are full refresh only. The **Start Date** you configure applies to incremental streams; full refresh streams always return everything the API exposes.

Child streams read their parent records automatically, whether or not you selected the parent in your connection. They make requests for each parent record and paginate the results, so account for these additional requests when planning syncs.

## Limitations & Troubleshooting

<details>
<summary>
Expand to see details about WooCommerce connector limitations and troubleshooting.
</summary>

### Connector limitations

#### Rate limiting

The WooCommerce REST API does not enforce built-in rate limits. Actual rate limits depend on your hosting provider. Shared hosting environments typically allow 2-5 requests per second. The connector applies a default rate budget of 5 requests per second and handles HTTP 429 responses automatically.

If your hosting environment supports higher throughput, you can increase the **Number of Concurrent Threads** setting (up to 12) in the connector configuration to speed up syncs. If you experience rate limiting errors, reduce this value.

### Troubleshooting

#### Missing product attribute terms

WooCommerce can list a product attribute whose underlying WordPress taxonomy is no longer registered. Requesting terms for such an attribute returns the `woocommerce_rest_taxonomy_invalid` error. Starting with version 0.5.49, the connector skips these attributes and continues the sync, so the `Product attribute terms` stream contains no rows for them. The attribute itself still syncs in the `Product attributes` stream.

If you expect terms for one of those attributes, check it in **Products > Attributes** in your WordPress admin panel. WooCommerce can only return terms for attributes whose taxonomy is still registered in WordPress.

</details>

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                                |
|:--------| :--------- |:---------------------------------------------------------|:-----------------------------------------------------------------------|
| 0.5.59 | 2026-11-10 | [91775](https://github.com/airbytehq/airbyte/pull/91775) | Update dependencies |
| 0.5.58 | 2026-11-03 | [90815](https://github.com/airbytehq/airbyte/pull/90815) | Update dependencies |
| 0.5.57 | 2026-10-27 | [90086](https://github.com/airbytehq/airbyte/pull/90086) | Update dependencies |
| 0.5.56 | 2026-10-20 | [89490](https://github.com/airbytehq/airbyte/pull/89490) | Update dependencies |
| 0.5.55 | 2026-10-13 | [88866](https://github.com/airbytehq/airbyte/pull/88866) | Update dependencies |
| 0.5.54 | 2026-10-06 | [88091](https://github.com/airbytehq/airbyte/pull/88091) | Update dependencies |
| 0.5.53 | 2026-09-29 | [87432](https://github.com/airbytehq/airbyte/pull/87432) | Update dependencies |
| 0.5.52 | 2026-09-22 | [86871](https://github.com/airbytehq/airbyte/pull/86871) | Update dependencies |
| 0.5.51 | 2026-09-15 | [86294](https://github.com/airbytehq/airbyte/pull/86294) | Update dependencies |
| 0.5.50 | 2026-09-08 | [85730](https://github.com/airbytehq/airbyte/pull/85730) | Update dependencies |
| 0.5.49 | 2026-08-26 | [85030](https://github.com/airbytehq/airbyte/pull/85030) | Skip product attributes whose WooCommerce taxonomy no longer exists instead of failing the sync |
| 0.5.48 | 2026-08-18 | [84829](https://github.com/airbytehq/airbyte/pull/84829) | Update dependencies |
| 0.5.47 | 2026-08-11 | [84188](https://github.com/airbytehq/airbyte/pull/84188) | Update dependencies |
| 0.5.46 | 2026-08-04 | [83676](https://github.com/airbytehq/airbyte/pull/83676) | Update dependencies |
| 0.5.45 | 2026-07-28 | [83185](https://github.com/airbytehq/airbyte/pull/83185) | Update dependencies |
| 0.5.44 | 2026-07-21 | [82669](https://github.com/airbytehq/airbyte/pull/82669) | Update dependencies |
| 0.5.43 | 2026-07-14 | [82068](https://github.com/airbytehq/airbyte/pull/82068) | Update dependencies |
| 0.5.42 | 2026-06-30 | [81312](https://github.com/airbytehq/airbyte/pull/81312) | Update dependencies |
| 0.5.41 | 2026-06-23 | [80712](https://github.com/airbytehq/airbyte/pull/80712) | Update dependencies |
| 0.5.40 | 2026-06-16 | [80112](https://github.com/airbytehq/airbyte/pull/80112) | Update dependencies |
| 0.5.39 | 2026-06-09 | [79578](https://github.com/airbytehq/airbyte/pull/79578) | Update dependencies |
| 0.5.38 | 2026-06-02 | [79058](https://github.com/airbytehq/airbyte/pull/79058) | Update dependencies |
| 0.5.37 | 2026-04-28 | [77469](https://github.com/airbytehq/airbyte/pull/77469) | Update dependencies |
| 0.5.36 | 2026-04-21 | [76804](https://github.com/airbytehq/airbyte/pull/76804) | Update dependencies |
| 0.5.35 | 2026-04-14 | [76330](https://github.com/airbytehq/airbyte/pull/76330) | Promoted release candidate to GA |
| 0.5.35-rc.2 | 2026-04-12 | [76253](https://github.com/airbytehq/airbyte/pull/76253) | Increase default concurrency from 4 to 5 for tuning iteration 2 |
| 0.5.35-rc.1 | 2026-04-10 | [76205](https://github.com/airbytehq/airbyte/pull/76205) | Add concurrency_level and num_workers for concurrent stream syncing |
| 0.5.34 | 2026-03-31 | [75853](https://github.com/airbytehq/airbyte/pull/75853) | Update dependencies |
| 0.5.33 | 2026-03-24 | [75380](https://github.com/airbytehq/airbyte/pull/75380) | Update dependencies |
| 0.5.32 | 2026-03-10 | [74674](https://github.com/airbytehq/airbyte/pull/74674) | Update dependencies |
| 0.5.31 | 2026-02-24 | [73889](https://github.com/airbytehq/airbyte/pull/73889) | Update dependencies |
| 0.5.30 | 2026-02-10 | [72988](https://github.com/airbytehq/airbyte/pull/72988) | Update dependencies |
| 0.5.29 | 2026-02-06 | [72658](https://github.com/airbytehq/airbyte/pull/72658) | Update dependencies |
| 0.5.28 | 2026-01-20 | [72054](https://github.com/airbytehq/airbyte/pull/72054) | Update dependencies |
| 0.5.27 | 2026-01-14 | [71438](https://github.com/airbytehq/airbyte/pull/71438) | Update dependencies |
| 0.5.26 | 2025-12-19 | [70708](https://github.com/airbytehq/airbyte/pull/70708) | Update dependencies |
| 0.5.25 | 2025-11-25 | [70138](https://github.com/airbytehq/airbyte/pull/70138) | Update dependencies |
| 0.5.24 | 2025-11-18 | [69676](https://github.com/airbytehq/airbyte/pull/69676) | Update dependencies |
| 0.5.23 | 2025-11-13 | [69282](https://github.com/airbytehq/airbyte/pull/69282) | Add client side incremental sync support for customers stream |
| 0.5.22 | 2025-10-29 | [68975](https://github.com/airbytehq/airbyte/pull/68975) | Update dependencies |
| 0.5.21 | 2025-10-22 | [68591](https://github.com/airbytehq/airbyte/pull/68591) | Add `suggestedStreams` |
| 0.5.20 | 2025-10-21 | [68393](https://github.com/airbytehq/airbyte/pull/68393) | Update dependencies |
| 0.5.19 | 2025-10-14 | [67941](https://github.com/airbytehq/airbyte/pull/67941) | Update dependencies |
| 0.5.18 | 2025-10-07 | [67328](https://github.com/airbytehq/airbyte/pull/67328) | Update dependencies |
| 0.5.17 | 2025-10-01 | [66455](https://github.com/airbytehq/airbyte/pull/66455) | Update dependencies |
| 0.5.16 | 2025-09-09 | [65708](https://github.com/airbytehq/airbyte/pull/65708) | Update dependencies |
| 0.5.15 | 2025-08-24 | [65450](https://github.com/airbytehq/airbyte/pull/65450) | Update dependencies |
| 0.5.14 | 2025-08-10 | [64822](https://github.com/airbytehq/airbyte/pull/64822) | Update dependencies |
| 0.5.13 | 2025-08-02 | [64347](https://github.com/airbytehq/airbyte/pull/64347) | Update dependencies |
| 0.5.12 | 2025-07-27 | [64087](https://github.com/airbytehq/airbyte/pull/64087) | Update dependencies |
| 0.5.11 | 2025-07-19 | [63629](https://github.com/airbytehq/airbyte/pull/63629) | Update dependencies |
| 0.5.10 | 2025-07-12 | [63207](https://github.com/airbytehq/airbyte/pull/63207) | Update dependencies |
| 0.5.9 | 2025-07-05 | [62689](https://github.com/airbytehq/airbyte/pull/62689) | Update dependencies |
| 0.5.8 | 2025-06-28 | [62259](https://github.com/airbytehq/airbyte/pull/62259) | Update dependencies |
| 0.5.7 | 2025-06-21 | [61763](https://github.com/airbytehq/airbyte/pull/61763) | Update dependencies |
| 0.5.6 | 2025-06-15 | [61474](https://github.com/airbytehq/airbyte/pull/61474) | Update dependencies |
| 0.5.5 | 2025-06-04 | [51438](https://github.com/airbytehq/airbyte/pull/51438) | Update dependencies |
| 0.5.4 | 2024-12-28 | [50800](https://github.com/airbytehq/airbyte/pull/50800) | Update dependencies |
| 0.5.3 | 2024-12-21 | [50335](https://github.com/airbytehq/airbyte/pull/50335) | Update dependencies |
| 0.5.2 | 2024-12-14 | [49382](https://github.com/airbytehq/airbyte/pull/49382) | Update dependencies |
| 0.5.1 | 2024-12-11 | [47510](https://github.com/airbytehq/airbyte/pull/47510) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.5.0 | 2024-10-16 | [46956](https://github.com/airbytehq/airbyte/pull/46956) | Promoting release candidate 0.5.0-rc.1 to a main version. |
| 0.5.0-rc.1 | 2024-10-08 | [46575](https://github.com/airbytehq/airbyte/pull/46575) | Migrate to Manifest-only |
| 0.4.12 | 2024-10-12 | [46806](https://github.com/airbytehq/airbyte/pull/46806) | Update dependencies |
| 0.4.11 | 2024-10-05 | [46423](https://github.com/airbytehq/airbyte/pull/46423) | Update dependencies |
| 0.4.10 | 2024-09-28 | [46193](https://github.com/airbytehq/airbyte/pull/46193) | Update dependencies |
| 0.4.9 | 2024-09-21 | [45776](https://github.com/airbytehq/airbyte/pull/45776) | Update dependencies |
| 0.4.8 | 2024-09-14 | [45534](https://github.com/airbytehq/airbyte/pull/45534) | Update dependencies |
| 0.4.7 | 2024-09-07 | [45230](https://github.com/airbytehq/airbyte/pull/45230) | Update dependencies |
| 0.4.6 | 2024-08-31 | [44957](https://github.com/airbytehq/airbyte/pull/44957) | Update dependencies |
| 0.4.5 | 2024-08-24 | [44627](https://github.com/airbytehq/airbyte/pull/44627) | Update dependencies |
| 0.4.4 | 2024-08-19 | [44388](https://github.com/airbytehq/airbyte/pull/44388) | Update the CDK version to support RFR for Low-Code substreams |
| 0.4.3 | 2024-08-17 | [44228](https://github.com/airbytehq/airbyte/pull/44228) | Update dependencies |
| 0.4.2 | 2024-08-12 | [43786](https://github.com/airbytehq/airbyte/pull/43786) | Update dependencies |
| 0.4.1 | 2024-08-10 | [43487](https://github.com/airbytehq/airbyte/pull/43487) | Update dependencies |
| 0.4.0 | 2024-08-06 | [43323](https://github.com/airbytehq/airbyte/pull/43323) | Update CDK to v4, Python 3.10 |
| 0.3.1 | 2024-08-03 | [43054](https://github.com/airbytehq/airbyte/pull/43054) | Update dependencies |
| 0.3.0 | 2024-07-26 | [42551](https://github.com/airbytehq/airbyte/pull/42551) | Make builder compatible |
| 0.2.13 | 2024-07-27 | [42637](https://github.com/airbytehq/airbyte/pull/42637) | Update dependencies |
| 0.2.12 | 2024-07-20 | [42157](https://github.com/airbytehq/airbyte/pull/42157) | Update dependencies |
| 0.2.11 | 2024-07-13 | [41731](https://github.com/airbytehq/airbyte/pull/41731) | Update dependencies |
| 0.2.10 | 2024-07-10 | [41581](https://github.com/airbytehq/airbyte/pull/41581) | Update dependencies |
| 0.2.9 | 2024-07-09 | [41161](https://github.com/airbytehq/airbyte/pull/41161) | Update dependencies |
| 0.2.8 | 2024-07-06 | [40814](https://github.com/airbytehq/airbyte/pull/40814) | Update dependencies |
| 0.2.7 | 2024-06-25 | [40375](https://github.com/airbytehq/airbyte/pull/40375) | Update dependencies |
| 0.2.6 | 2024-06-22 | [40094](https://github.com/airbytehq/airbyte/pull/40094) | Update dependencies |
| 0.2.5 | 2024-06-06 | [39270](https://github.com/airbytehq/airbyte/pull/39270) | [autopull] Upgrade base image to v1.2.2 |
| 0.2.4 | 2024-05-21 | [38544](https://github.com/airbytehq/airbyte/pull/38544) | [autopull] base image + poetry + up_to_date |
| 0.2.3 | 2023-06-02 | [26955](https://github.com/airbytehq/airbyte/pull/26955) | Added `block_context` and `author` properties to the `Products` stream |
| 0.2.2 | 2023-03-03 | [23599](https://github.com/airbytehq/airbyte/pull/23599) | Fix pagination and removed lookback window |
| 0.2.1 | 2023-02-10 | [22821](https://github.com/airbytehq/airbyte/pull/22821) | Specified date formatting in specification |
| 0.2.0 | 2022-11-30 | [19903](https://github.com/airbytehq/airbyte/pull/19903) | Migrate to low-code; Certification to Beta |
| 0.1.1 | 2021-11-08 | [7499](https://github.com/airbytehq/airbyte/pull/7499) | Remove base-python dependencies |
| 0.1.0 | 2021-09-09 | [5955](https://github.com/airbytehq/airbyte/pull/5955) | Initial Release. Source WooCommerce |

</details>
