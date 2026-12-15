# Lightspeed Retail
Lightspeed Retail is a one-stop commerce platform empowering merchants around the world to simplify, scale and provide exceptional customer experiences. This source connector ingests data from the lightspeed retail API https://www.lightspeedhq.com/

In order to use this source, you must first create an account.
Note down the store url name as this will be needed for your subdomain name in the source. 
After logging in, you can create your personal token by navigating to Setup -&gt; Personal Token. You can learn more about the API here https://x-series-api.lightspeedhq.com/reference/listcustomers



 

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key. API key or access token |  |
| `subdomain` | `string` | Subdomain. The subdomain for the retailer, e.g., &#39;example&#39; in &#39;example.retail.lightspeed.app&#39;. |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| users | id | CursorPagination | ✅ |  ❌  |
| customers | id | CursorPagination | ✅ |  ❌  |
| audit | id | CursorPagination | ✅ |  ❌  |
| brands | id | CursorPagination | ✅ |  ❌  |
| attributes | id | CursorPagination | ✅ |  ❌  |
| tax | id | CursorPagination | ✅ |  ❌  |
| tags | id | CursorPagination | ✅ |  ❌  |
| suppliers | id | CursorPagination | ✅ |  ❌  |
| serial_numbers | id | CursorPagination | ✅ |  ❌  |
| sales | id | CursorPagination | ✅ |  ❌  |
| registers | id | CursorPagination | ✅ |  ❌  |
| quotes | id | CursorPagination | ✅ |  ❌  |
| services | id | CursorPagination | ✅ |  ❌  |
| promotions | id | CursorPagination | ✅ |  ❌  |
| products | id | CursorPagination | ✅ |  ❌  |
| product_categories | id | CursorPagination | ✅ |  ❌  |
| price_books | id | CursorPagination | ✅ |  ❌  |
| payment_types | id | CursorPagination | ✅ |  ❌  |
| outlets | id | CursorPagination | ✅ |  ❌  |
| inventory | id | CursorPagination | ✅ |  ❌  |
| fulfillments | id | CursorPagination | ✅ |  ❌  |
| customer_groups | id | CursorPagination | ✅ |  ❌  |
| consignments | id | CursorPagination | ✅ |  ❌  |
| consignment_products | product_id | CursorPagination | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.74 | 2026-12-08 | [94283](https://github.com/airbytehq/airbyte/pull/94283) | Validate `subdomain` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.73 | 2026-11-17 | [91605](https://github.com/airbytehq/airbyte/pull/91605) | Update dependencies |
| 0.0.72 | 2026-11-03 | [90652](https://github.com/airbytehq/airbyte/pull/90652) | Update dependencies |
| 0.0.71 | 2026-10-27 | [89964](https://github.com/airbytehq/airbyte/pull/89964) | Update dependencies |
| 0.0.70 | 2026-10-20 | [89291](https://github.com/airbytehq/airbyte/pull/89291) | Update dependencies |
| 0.0.69 | 2026-10-13 | [88686](https://github.com/airbytehq/airbyte/pull/88686) | Update dependencies |
| 0.0.68 | 2026-10-06 | [87938](https://github.com/airbytehq/airbyte/pull/87938) | Update dependencies |
| 0.0.67 | 2026-09-29 | [87271](https://github.com/airbytehq/airbyte/pull/87271) | Update dependencies |
| 0.0.66 | 2026-09-22 | [86703](https://github.com/airbytehq/airbyte/pull/86703) | Update dependencies |
| 0.0.65 | 2026-09-15 | [86121](https://github.com/airbytehq/airbyte/pull/86121) | Update dependencies |
| 0.0.64 | 2026-09-08 | [84668](https://github.com/airbytehq/airbyte/pull/84668) | Update dependencies |
| 0.0.63 | 2026-08-11 | [84009](https://github.com/airbytehq/airbyte/pull/84009) | Update dependencies |
| 0.0.62 | 2026-08-04 | [83529](https://github.com/airbytehq/airbyte/pull/83529) | Update dependencies |
| 0.0.61 | 2026-07-28 | [82989](https://github.com/airbytehq/airbyte/pull/82989) | Update dependencies |
| 0.0.60 | 2026-07-21 | [82495](https://github.com/airbytehq/airbyte/pull/82495) | Update dependencies |
| 0.0.59 | 2026-07-14 | [81894](https://github.com/airbytehq/airbyte/pull/81894) | Update dependencies |
| 0.0.58 | 2026-06-30 | [81128](https://github.com/airbytehq/airbyte/pull/81128) | Update dependencies |
| 0.0.57 | 2026-06-23 | [80547](https://github.com/airbytehq/airbyte/pull/80547) | Update dependencies |
| 0.0.56 | 2026-06-16 | [79955](https://github.com/airbytehq/airbyte/pull/79955) | Update dependencies |
| 0.0.55 | 2026-06-09 | [79408](https://github.com/airbytehq/airbyte/pull/79408) | Update dependencies |
| 0.0.54 | 2026-06-02 | [78825](https://github.com/airbytehq/airbyte/pull/78825) | Update dependencies |
| 0.0.53 | 2026-04-28 | [77314](https://github.com/airbytehq/airbyte/pull/77314) | Update dependencies |
| 0.0.52 | 2026-04-21 | [76659](https://github.com/airbytehq/airbyte/pull/76659) | Update dependencies |
| 0.0.51 | 2026-03-31 | [75728](https://github.com/airbytehq/airbyte/pull/75728) | Update dependencies |
| 0.0.50 | 2026-03-24 | [75033](https://github.com/airbytehq/airbyte/pull/75033) | Update dependencies |
| 0.0.49 | 2026-02-24 | [73954](https://github.com/airbytehq/airbyte/pull/73954) | Update dependencies |
| 0.0.48 | 2026-02-17 | [73541](https://github.com/airbytehq/airbyte/pull/73541) | Update dependencies |
| 0.0.47 | 2026-02-10 | [73050](https://github.com/airbytehq/airbyte/pull/73050) | Update dependencies |
| 0.0.46 | 2026-02-03 | [72735](https://github.com/airbytehq/airbyte/pull/72735) | Update dependencies |
| 0.0.45 | 2026-01-20 | [72011](https://github.com/airbytehq/airbyte/pull/72011) | Update dependencies |
| 0.0.44 | 2026-01-14 | [71444](https://github.com/airbytehq/airbyte/pull/71444) | Update dependencies |
| 0.0.43 | 2025-12-18 | [70753](https://github.com/airbytehq/airbyte/pull/70753) | Update dependencies |
| 0.0.42 | 2025-11-25 | [70040](https://github.com/airbytehq/airbyte/pull/70040) | Update dependencies |
| 0.0.41 | 2025-11-18 | [69482](https://github.com/airbytehq/airbyte/pull/69482) | Update dependencies |
| 0.0.40 | 2025-10-29 | [68940](https://github.com/airbytehq/airbyte/pull/68940) | Update dependencies |
| 0.0.39 | 2025-10-21 | [68293](https://github.com/airbytehq/airbyte/pull/68293) | Update dependencies |
| 0.0.38 | 2025-10-14 | [68045](https://github.com/airbytehq/airbyte/pull/68045) | Update dependencies |
| 0.0.37 | 2025-10-07 | [67520](https://github.com/airbytehq/airbyte/pull/67520) | Update dependencies |
| 0.0.36 | 2025-09-30 | [66815](https://github.com/airbytehq/airbyte/pull/66815) | Update dependencies |
| 0.0.35 | 2025-09-24 | [66650](https://github.com/airbytehq/airbyte/pull/66650) | Update dependencies |
| 0.0.34 | 2025-09-09 | [66084](https://github.com/airbytehq/airbyte/pull/66084) | Update dependencies |
| 0.0.33 | 2025-08-23 | [65315](https://github.com/airbytehq/airbyte/pull/65315) | Update dependencies |
| 0.0.32 | 2025-08-09 | [64608](https://github.com/airbytehq/airbyte/pull/64608) | Update dependencies |
| 0.0.31 | 2025-08-02 | [64229](https://github.com/airbytehq/airbyte/pull/64229) | Update dependencies |
| 0.0.30 | 2025-07-19 | [63496](https://github.com/airbytehq/airbyte/pull/63496) | Update dependencies |
| 0.0.29 | 2025-07-12 | [63135](https://github.com/airbytehq/airbyte/pull/63135) | Update dependencies |
| 0.0.28 | 2025-07-05 | [62596](https://github.com/airbytehq/airbyte/pull/62596) | Update dependencies |
| 0.0.27 | 2025-06-28 | [62197](https://github.com/airbytehq/airbyte/pull/62197) | Update dependencies |
| 0.0.26 | 2025-06-21 | [61805](https://github.com/airbytehq/airbyte/pull/61805) | Update dependencies |
| 0.0.25 | 2025-06-14 | [61128](https://github.com/airbytehq/airbyte/pull/61128) | Update dependencies |
| 0.0.24 | 2025-05-24 | [60730](https://github.com/airbytehq/airbyte/pull/60730) | Update dependencies |
| 0.0.23 | 2025-05-10 | [59858](https://github.com/airbytehq/airbyte/pull/59858) | Update dependencies |
| 0.0.22 | 2025-05-03 | [59287](https://github.com/airbytehq/airbyte/pull/59287) | Update dependencies |
| 0.0.21 | 2025-04-26 | [58755](https://github.com/airbytehq/airbyte/pull/58755) | Update dependencies |
| 0.0.20 | 2025-04-19 | [58173](https://github.com/airbytehq/airbyte/pull/58173) | Update dependencies |
| 0.0.19 | 2025-04-12 | [57689](https://github.com/airbytehq/airbyte/pull/57689) | Update dependencies |
| 0.0.18 | 2025-04-05 | [57081](https://github.com/airbytehq/airbyte/pull/57081) | Update dependencies |
| 0.0.17 | 2025-03-29 | [56687](https://github.com/airbytehq/airbyte/pull/56687) | Update dependencies |
| 0.0.16 | 2025-03-22 | [56011](https://github.com/airbytehq/airbyte/pull/56011) | Update dependencies |
| 0.0.15 | 2025-03-08 | [55497](https://github.com/airbytehq/airbyte/pull/55497) | Update dependencies |
| 0.0.14 | 2025-03-01 | [54800](https://github.com/airbytehq/airbyte/pull/54800) | Update dependencies |
| 0.0.13 | 2025-02-22 | [54361](https://github.com/airbytehq/airbyte/pull/54361) | Update dependencies |
| 0.0.12 | 2025-02-15 | [53837](https://github.com/airbytehq/airbyte/pull/53837) | Update dependencies |
| 0.0.11 | 2025-02-08 | [53304](https://github.com/airbytehq/airbyte/pull/53304) | Update dependencies |
| 0.0.10 | 2025-02-01 | [52763](https://github.com/airbytehq/airbyte/pull/52763) | Update dependencies |
| 0.0.9 | 2025-01-25 | [52226](https://github.com/airbytehq/airbyte/pull/52226) | Update dependencies |
| 0.0.8 | 2025-01-18 | [51831](https://github.com/airbytehq/airbyte/pull/51831) | Update dependencies |
| 0.0.7 | 2025-01-11 | [51213](https://github.com/airbytehq/airbyte/pull/51213) | Update dependencies |
| 0.0.6 | 2024-12-28 | [50619](https://github.com/airbytehq/airbyte/pull/50619) | Update dependencies |
| 0.0.5 | 2024-12-21 | [50129](https://github.com/airbytehq/airbyte/pull/50129) | Update dependencies |
| 0.0.4 | 2024-12-14 | [49651](https://github.com/airbytehq/airbyte/pull/49651) | Update dependencies |
| 0.0.3 | 2024-12-12 | [49226](https://github.com/airbytehq/airbyte/pull/49226) | Update dependencies |
| 0.0.2 | 2024-12-11 | [48954](https://github.com/airbytehq/airbyte/pull/48954) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.1 | 2024-10-23 | | Initial release by [@aazam-gh](https://github.com/aazam-gh) via Connector Builder |

</details>
