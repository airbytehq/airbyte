# Katana
This is the Katana source connector that ingests data from the katana API.

Katana is a real-time cloud inventory platform to manage sales channels, products, and materials to always be ready to meet demands.  You can find more about it here https://katanamrp.com/

This source uses OAuth Bearer Token for authentication. In order to obtain your API token, you must first create an account on Katana and be on their Professional Plan. 

To generate a live API key: log in to your Katana account.  Go to Settings &gt; API. Select Add new API key. You can find more about the API here https://developer.katanamrp.com/reference/api-introduction

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key. API key to use. Find it at https://katanamrp.com/login/ |  |
| `start_date` | `string` | Start date.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| customers | id | DefaultPaginator | ✅ |  ✅  |
| shipping_fee |  | DefaultPaginator | ✅ |  ❌  |
| costs | id | DefaultPaginator | ✅ |  ✅  |
| customer_addresses | id | DefaultPaginator | ✅ |  ✅  |
| variants | id | DefaultPaginator | ✅ |  ✅  |
| tax_rates | id | DefaultPaginator | ✅ |  ✅  |
| suppliers | id | DefaultPaginator | ✅ |  ✅  |
| stocktakes | id | DefaultPaginator | ✅ |  ✅  |
| stock_adjustments | id | DefaultPaginator | ✅ |  ✅  |
| sales_orders | id | DefaultPaginator | ✅ |  ✅  |
| sales_order_fulfillments | id | DefaultPaginator | ✅ |  ❌  |
| sales_order_addresses | id | DefaultPaginator | ✅ |  ✅  |
| recipes | ingredient_variant_id.product_variant_id | DefaultPaginator | ✅ |  ✅  |
| purchase_orders | id | DefaultPaginator | ✅ |  ✅  |
| products | id | DefaultPaginator | ✅ |  ✅  |
| price_lists | id | DefaultPaginator | ✅ |  ❌  |
| inventory | variant_id | DefaultPaginator | ✅ |  ❌  |
| locations | id | DefaultPaginator | ✅ |  ✅  |
| manufacturing_orders | id | DefaultPaginator | ✅ |  ✅  |
| materials | id | DefaultPaginator | ✅ |  ✅  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.73 | 2026-12-20 | [94553](https://github.com/airbytehq/airbyte/pull/94553) | Fix shipping_fee schema |
| 0.0.72 | 2026-11-17 | [93221](https://github.com/airbytehq/airbyte/pull/93221) | Update dependencies |
| 0.0.71 | 2026-11-10 | [91577](https://github.com/airbytehq/airbyte/pull/91577) | Update dependencies |
| 0.0.70 | 2026-11-03 | [90601](https://github.com/airbytehq/airbyte/pull/90601) | Update dependencies |
| 0.0.69 | 2026-10-27 | [89941](https://github.com/airbytehq/airbyte/pull/89941) | Update dependencies |
| 0.0.68 | 2026-10-20 | [89264](https://github.com/airbytehq/airbyte/pull/89264) | Update dependencies |
| 0.0.67 | 2026-10-13 | [88678](https://github.com/airbytehq/airbyte/pull/88678) | Update dependencies |
| 0.0.66 | 2026-10-06 | [87903](https://github.com/airbytehq/airbyte/pull/87903) | Update dependencies |
| 0.0.65 | 2026-09-29 | [87196](https://github.com/airbytehq/airbyte/pull/87196) | Update dependencies |
| 0.0.64 | 2026-09-22 | [86658](https://github.com/airbytehq/airbyte/pull/86658) | Update dependencies |
| 0.0.63 | 2026-09-15 | [86099](https://github.com/airbytehq/airbyte/pull/86099) | Update dependencies |
| 0.0.62 | 2026-09-08 | [84634](https://github.com/airbytehq/airbyte/pull/84634) | Update dependencies |
| 0.0.61 | 2026-08-11 | [83496](https://github.com/airbytehq/airbyte/pull/83496) | Update dependencies |
| 0.0.60 | 2026-07-28 | [82952](https://github.com/airbytehq/airbyte/pull/82952) | Update dependencies |
| 0.0.59 | 2026-07-21 | [82466](https://github.com/airbytehq/airbyte/pull/82466) | Update dependencies |
| 0.0.58 | 2026-07-14 | [81885](https://github.com/airbytehq/airbyte/pull/81885) | Update dependencies |
| 0.0.57 | 2026-06-30 | [81105](https://github.com/airbytehq/airbyte/pull/81105) | Update dependencies |
| 0.0.56 | 2026-06-23 | [80506](https://github.com/airbytehq/airbyte/pull/80506) | Update dependencies |
| 0.0.55 | 2026-06-16 | [79920](https://github.com/airbytehq/airbyte/pull/79920) | Update dependencies |
| 0.0.54 | 2026-06-09 | [79348](https://github.com/airbytehq/airbyte/pull/79348) | Update dependencies |
| 0.0.53 | 2026-06-02 | [78790](https://github.com/airbytehq/airbyte/pull/78790) | Update dependencies |
| 0.0.52 | 2026-04-28 | [77349](https://github.com/airbytehq/airbyte/pull/77349) | Update dependencies |
| 0.0.51 | 2026-04-21 | [76655](https://github.com/airbytehq/airbyte/pull/76655) | Update dependencies |
| 0.0.50 | 2026-03-17 | [75002](https://github.com/airbytehq/airbyte/pull/75002) | Update dependencies |
| 0.0.49 | 2026-03-10 | [74444](https://github.com/airbytehq/airbyte/pull/74444) | Update dependencies |
| 0.0.48 | 2026-02-24 | [73943](https://github.com/airbytehq/airbyte/pull/73943) | Update dependencies |
| 0.0.47 | 2026-02-17 | [73559](https://github.com/airbytehq/airbyte/pull/73559) | Update dependencies |
| 0.0.46 | 2026-02-10 | [73036](https://github.com/airbytehq/airbyte/pull/73036) | Update dependencies |
| 0.0.45 | 2026-01-20 | [71984](https://github.com/airbytehq/airbyte/pull/71984) | Update dependencies |
| 0.0.44 | 2026-01-14 | [71404](https://github.com/airbytehq/airbyte/pull/71404) | Update dependencies |
| 0.0.43 | 2025-12-18 | [70782](https://github.com/airbytehq/airbyte/pull/70782) | Update dependencies |
| 0.0.42 | 2025-11-25 | [70009](https://github.com/airbytehq/airbyte/pull/70009) | Update dependencies |
| 0.0.41 | 2025-11-18 | [69506](https://github.com/airbytehq/airbyte/pull/69506) | Update dependencies |
| 0.0.40 | 2025-10-29 | [68788](https://github.com/airbytehq/airbyte/pull/68788) | Update dependencies |
| 0.0.39 | 2025-10-21 | [68485](https://github.com/airbytehq/airbyte/pull/68485) | Update dependencies |
| 0.0.38 | 2025-10-14 | [67937](https://github.com/airbytehq/airbyte/pull/67937) | Update dependencies |
| 0.0.37 | 2025-10-07 | [67357](https://github.com/airbytehq/airbyte/pull/67357) | Update dependencies |
| 0.0.36 | 2025-09-30 | [66795](https://github.com/airbytehq/airbyte/pull/66795) | Update dependencies |
| 0.0.35 | 2025-09-09 | [65902](https://github.com/airbytehq/airbyte/pull/65902) | Update dependencies |
| 0.0.34 | 2025-08-23 | [65322](https://github.com/airbytehq/airbyte/pull/65322) | Update dependencies |
| 0.0.33 | 2025-08-09 | [64623](https://github.com/airbytehq/airbyte/pull/64623) | Update dependencies |
| 0.0.32 | 2025-08-02 | [64224](https://github.com/airbytehq/airbyte/pull/64224) | Update dependencies |
| 0.0.31 | 2025-07-26 | [63837](https://github.com/airbytehq/airbyte/pull/63837) | Update dependencies |
| 0.0.30 | 2025-07-19 | [63470](https://github.com/airbytehq/airbyte/pull/63470) | Update dependencies |
| 0.0.29 | 2025-07-12 | [63119](https://github.com/airbytehq/airbyte/pull/63119) | Update dependencies |
| 0.0.28 | 2025-07-05 | [62664](https://github.com/airbytehq/airbyte/pull/62664) | Update dependencies |
| 0.0.27 | 2025-06-28 | [62158](https://github.com/airbytehq/airbyte/pull/62158) | Update dependencies |
| 0.0.26 | 2025-06-21 | [61795](https://github.com/airbytehq/airbyte/pull/61795) | Update dependencies |
| 0.0.25 | 2025-06-14 | [61083](https://github.com/airbytehq/airbyte/pull/61083) | Update dependencies |
| 0.0.24 | 2025-05-24 | [60631](https://github.com/airbytehq/airbyte/pull/60631) | Update dependencies |
| 0.0.23 | 2025-05-10 | [59780](https://github.com/airbytehq/airbyte/pull/59780) | Update dependencies |
| 0.0.22 | 2025-05-03 | [59298](https://github.com/airbytehq/airbyte/pull/59298) | Update dependencies |
| 0.0.21 | 2025-04-26 | [58191](https://github.com/airbytehq/airbyte/pull/58191) | Update dependencies |
| 0.0.20 | 2025-04-12 | [57749](https://github.com/airbytehq/airbyte/pull/57749) | Update dependencies |
| 0.0.19 | 2025-04-05 | [57105](https://github.com/airbytehq/airbyte/pull/57105) | Update dependencies |
| 0.0.18 | 2025-03-29 | [56680](https://github.com/airbytehq/airbyte/pull/56680) | Update dependencies |
| 0.0.17 | 2025-03-22 | [56004](https://github.com/airbytehq/airbyte/pull/56004) | Update dependencies |
| 0.0.16 | 2025-03-08 | [55431](https://github.com/airbytehq/airbyte/pull/55431) | Update dependencies |
| 0.0.15 | 2025-03-01 | [54824](https://github.com/airbytehq/airbyte/pull/54824) | Update dependencies |
| 0.0.14 | 2025-02-22 | [54291](https://github.com/airbytehq/airbyte/pull/54291) | Update dependencies |
| 0.0.13 | 2025-02-15 | [53863](https://github.com/airbytehq/airbyte/pull/53863) | Update dependencies |
| 0.0.12 | 2025-02-08 | [53267](https://github.com/airbytehq/airbyte/pull/53267) | Update dependencies |
| 0.0.11 | 2025-02-01 | [52717](https://github.com/airbytehq/airbyte/pull/52717) | Update dependencies |
| 0.0.10 | 2025-01-25 | [52282](https://github.com/airbytehq/airbyte/pull/52282) | Update dependencies |
| 0.0.9 | 2025-01-18 | [51838](https://github.com/airbytehq/airbyte/pull/51838) | Update dependencies |
| 0.0.8 | 2025-01-11 | [51199](https://github.com/airbytehq/airbyte/pull/51199) | Update dependencies |
| 0.0.7 | 2024-12-28 | [50612](https://github.com/airbytehq/airbyte/pull/50612) | Update dependencies |
| 0.0.6 | 2024-12-21 | [50119](https://github.com/airbytehq/airbyte/pull/50119) | Update dependencies |
| 0.0.5 | 2024-12-14 | [49603](https://github.com/airbytehq/airbyte/pull/49603) | Update dependencies |
| 0.0.4 | 2024-12-12 | [49246](https://github.com/airbytehq/airbyte/pull/49246) | Update dependencies |
| 0.0.3 | 2024-12-11 | [48991](https://github.com/airbytehq/airbyte/pull/48991) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.2 | 2024-10-28 | [47628](https://github.com/airbytehq/airbyte/pull/47628) | Update dependencies |
| 0.0.1 | 2024-10-12 | | Initial release by [@aazam-gh](https://github.com/aazam-gh) via Connector Builder |

</details>
