# Inflowinventory
As the name suggests , Inflowinventory is an inventory management software.
Using this connector we can extract data from various streams such as customers , productts and sales orders.
Docs : https://cloudapi.inflowinventory.com/docs/index.html#section/Overview

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key.  |  |
| `companyid` | `string` | CompanyID.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| adjustment reasons | adjustmentReasonId | DefaultPaginator | ✅ |  ❌  |
| categories | categoryId | DefaultPaginator | ✅ |  ❌  |
| currencies | currencyId | DefaultPaginator | ✅ |  ❌  |
| customers | customFieldsId | DefaultPaginator | ✅ |  ❌  |
| locations | locationId | DefaultPaginator | ✅ |  ❌  |
| operation types | operationTypeId | DefaultPaginator | ✅ |  ❌  |
| payment terms | paymentTermsId | DefaultPaginator | ✅ |  ❌  |
| pricing schemes | pricingSchemeId | DefaultPaginator | ✅ |  ❌  |
| products | productId | DefaultPaginator | ✅ |  ❌  |
| product cost adjustments | productCostAdjustmentId | DefaultPaginator | ✅ |  ❌  |
| purchase orders | purchaseOrderId | DefaultPaginator | ✅ |  ❌  |
| sales orders | salesOrderId | DefaultPaginator | ✅ |  ❌  |
| stock adjustments | stockAdjustmentId | DefaultPaginator | ✅ |  ❌  |
| stock counts | stockCountId | DefaultPaginator | ✅ |  ❌  |
| stock transfers | stockTransferId | DefaultPaginator | ✅ |  ❌  |
| tax codes | taxCodeId | DefaultPaginator | ✅ |  ❌  |
| taxing schemes | taxingSchemeId | DefaultPaginator | ✅ |  ❌  |
| team members | teamMemberId | DefaultPaginator | ✅ |  ❌  |
| vendors | vendorId | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.72 | 2026-12-08 | [94286](https://github.com/airbytehq/airbyte/pull/94286) | Validate `companyid` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.71 | 2026-11-17 | [93225](https://github.com/airbytehq/airbyte/pull/93225) | Update dependencies |
| 0.0.70 | 2026-11-10 | [91553](https://github.com/airbytehq/airbyte/pull/91553) | Update dependencies |
| 0.0.69 | 2026-11-03 | [90611](https://github.com/airbytehq/airbyte/pull/90611) | Update dependencies |
| 0.0.68 | 2026-10-27 | [89960](https://github.com/airbytehq/airbyte/pull/89960) | Update dependencies |
| 0.0.67 | 2026-10-20 | [89249](https://github.com/airbytehq/airbyte/pull/89249) | Update dependencies |
| 0.0.66 | 2026-10-13 | [88674](https://github.com/airbytehq/airbyte/pull/88674) | Update dependencies |
| 0.0.65 | 2026-10-07 | [88259](https://github.com/airbytehq/airbyte/pull/88259) | Fix authentication: send the API key as `Authorization: Bearer <key>` as required by the inFlow API; add `skip`/`count` pagination so all records are returned |
| 0.0.64 | 2026-10-06 | [87896](https://github.com/airbytehq/airbyte/pull/87896) | Update dependencies |
| 0.0.63 | 2026-09-29 | [87229](https://github.com/airbytehq/airbyte/pull/87229) | Update dependencies |
| 0.0.62 | 2026-09-22 | [86687](https://github.com/airbytehq/airbyte/pull/86687) | Update dependencies |
| 0.0.61 | 2026-09-15 | [86090](https://github.com/airbytehq/airbyte/pull/86090) | Update dependencies |
| 0.0.60 | 2026-09-08 | [85522](https://github.com/airbytehq/airbyte/pull/85522) | Update dependencies |
| 0.0.59 | 2026-08-18 | [84622](https://github.com/airbytehq/airbyte/pull/84622) | Update dependencies |
| 0.0.58 | 2026-08-11 | [83977](https://github.com/airbytehq/airbyte/pull/83977) | Update dependencies |
| 0.0.57 | 2026-08-04 | [83504](https://github.com/airbytehq/airbyte/pull/83504) | Update dependencies |
| 0.0.56 | 2026-07-28 | [82979](https://github.com/airbytehq/airbyte/pull/82979) | Update dependencies |
| 0.0.55 | 2026-07-21 | [82461](https://github.com/airbytehq/airbyte/pull/82461) | Update dependencies |
| 0.0.54 | 2026-07-14 | [81854](https://github.com/airbytehq/airbyte/pull/81854) | Update dependencies |
| 0.0.53 | 2026-06-30 | [81103](https://github.com/airbytehq/airbyte/pull/81103) | Update dependencies |
| 0.0.52 | 2026-06-23 | [80525](https://github.com/airbytehq/airbyte/pull/80525) | Update dependencies |
| 0.0.51 | 2026-06-16 | [79922](https://github.com/airbytehq/airbyte/pull/79922) | Update dependencies |
| 0.0.50 | 2026-06-09 | [79370](https://github.com/airbytehq/airbyte/pull/79370) | Update dependencies |
| 0.0.49 | 2026-06-02 | [78759](https://github.com/airbytehq/airbyte/pull/78759) | Update dependencies |
| 0.0.48 | 2026-04-28 | [77322](https://github.com/airbytehq/airbyte/pull/77322) | Update dependencies |
| 0.0.47 | 2026-04-21 | [76648](https://github.com/airbytehq/airbyte/pull/76648) | Update dependencies |
| 0.0.46 | 2026-03-17 | [74524](https://github.com/airbytehq/airbyte/pull/74524) | Update dependencies |
| 0.0.45 | 2026-03-03 | [73519](https://github.com/airbytehq/airbyte/pull/73519) | Update dependencies |
| 0.0.44 | 2026-02-10 | [73046](https://github.com/airbytehq/airbyte/pull/73046) | Update dependencies |
| 0.0.43 | 2026-01-20 | [71948](https://github.com/airbytehq/airbyte/pull/71948) | Update dependencies |
| 0.0.42 | 2026-01-14 | [71387](https://github.com/airbytehq/airbyte/pull/71387) | Update dependencies |
| 0.0.41 | 2025-12-18 | [70513](https://github.com/airbytehq/airbyte/pull/70513) | Update dependencies |
| 0.0.40 | 2025-11-25 | [70179](https://github.com/airbytehq/airbyte/pull/70179) | Update dependencies |
| 0.0.39 | 2025-11-18 | [69568](https://github.com/airbytehq/airbyte/pull/69568) | Update dependencies |
| 0.0.38 | 2025-10-29 | [68800](https://github.com/airbytehq/airbyte/pull/68800) | Update dependencies |
| 0.0.37 | 2025-10-21 | [68534](https://github.com/airbytehq/airbyte/pull/68534) | Update dependencies |
| 0.0.36 | 2025-10-14 | [67930](https://github.com/airbytehq/airbyte/pull/67930) | Update dependencies |
| 0.0.35 | 2025-10-07 | [67356](https://github.com/airbytehq/airbyte/pull/67356) | Update dependencies |
| 0.0.34 | 2025-09-30 | [66785](https://github.com/airbytehq/airbyte/pull/66785) | Update dependencies |
| 0.0.33 | 2025-09-09 | [66048](https://github.com/airbytehq/airbyte/pull/66048) | Update dependencies |
| 0.0.32 | 2025-08-23 | [65342](https://github.com/airbytehq/airbyte/pull/65342) | Update dependencies |
| 0.0.31 | 2025-08-09 | [64597](https://github.com/airbytehq/airbyte/pull/64597) | Update dependencies |
| 0.0.30 | 2025-08-02 | [64181](https://github.com/airbytehq/airbyte/pull/64181) | Update dependencies |
| 0.0.29 | 2025-07-26 | [63818](https://github.com/airbytehq/airbyte/pull/63818) | Update dependencies |
| 0.0.28 | 2025-07-19 | [63506](https://github.com/airbytehq/airbyte/pull/63506) | Update dependencies |
| 0.0.27 | 2025-07-12 | [63117](https://github.com/airbytehq/airbyte/pull/63117) | Update dependencies |
| 0.0.26 | 2025-07-05 | [62656](https://github.com/airbytehq/airbyte/pull/62656) | Update dependencies |
| 0.0.25 | 2025-06-21 | [61845](https://github.com/airbytehq/airbyte/pull/61845) | Update dependencies |
| 0.0.24 | 2025-06-14 | [61133](https://github.com/airbytehq/airbyte/pull/61133) | Update dependencies |
| 0.0.23 | 2025-05-24 | [60698](https://github.com/airbytehq/airbyte/pull/60698) | Update dependencies |
| 0.0.22 | 2025-05-10 | [59790](https://github.com/airbytehq/airbyte/pull/59790) | Update dependencies |
| 0.0.21 | 2025-05-03 | [59234](https://github.com/airbytehq/airbyte/pull/59234) | Update dependencies |
| 0.0.20 | 2025-04-26 | [58778](https://github.com/airbytehq/airbyte/pull/58778) | Update dependencies |
| 0.0.19 | 2025-04-19 | [58165](https://github.com/airbytehq/airbyte/pull/58165) | Update dependencies |
| 0.0.18 | 2025-04-12 | [57691](https://github.com/airbytehq/airbyte/pull/57691) | Update dependencies |
| 0.0.17 | 2025-04-05 | [57088](https://github.com/airbytehq/airbyte/pull/57088) | Update dependencies |
| 0.0.16 | 2025-03-29 | [56707](https://github.com/airbytehq/airbyte/pull/56707) | Update dependencies |
| 0.0.15 | 2025-03-22 | [56073](https://github.com/airbytehq/airbyte/pull/56073) | Update dependencies |
| 0.0.14 | 2025-03-08 | [55437](https://github.com/airbytehq/airbyte/pull/55437) | Update dependencies |
| 0.0.13 | 2025-03-01 | [54750](https://github.com/airbytehq/airbyte/pull/54750) | Update dependencies |
| 0.0.12 | 2025-02-22 | [54311](https://github.com/airbytehq/airbyte/pull/54311) | Update dependencies |
| 0.0.11 | 2025-02-15 | [53796](https://github.com/airbytehq/airbyte/pull/53796) | Update dependencies |
| 0.0.10 | 2025-02-08 | [53296](https://github.com/airbytehq/airbyte/pull/53296) | Update dependencies |
| 0.0.9 | 2025-02-01 | [52746](https://github.com/airbytehq/airbyte/pull/52746) | Update dependencies |
| 0.0.8 | 2025-01-25 | [52288](https://github.com/airbytehq/airbyte/pull/52288) | Update dependencies |
| 0.0.7 | 2025-01-18 | [51823](https://github.com/airbytehq/airbyte/pull/51823) | Update dependencies |
| 0.0.6 | 2025-01-11 | [51200](https://github.com/airbytehq/airbyte/pull/51200) | Update dependencies |
| 0.0.5 | 2024-12-28 | [50660](https://github.com/airbytehq/airbyte/pull/50660) | Update dependencies |
| 0.0.4 | 2024-12-21 | [50082](https://github.com/airbytehq/airbyte/pull/50082) | Update dependencies |
| 0.0.3 | 2024-12-14 | [49633](https://github.com/airbytehq/airbyte/pull/49633) | Update dependencies |
| 0.0.2 | 2024-12-12 | [48961](https://github.com/airbytehq/airbyte/pull/48961) | Update dependencies |
| 0.0.1 | 2024-10-29 | | Initial release by [@ombhardwajj](https://github.com/ombhardwajj) via Connector Builder |

</details>
