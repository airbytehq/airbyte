# Picqer

This page contains the setup guide and reference information for the [Picqer](https://picqer.com/) source connector.

## Prerequisites

Picqer user basic http for its authentication, follow the [API documentation](https://picqer.com/en/api/) and visit settings page to get your api key.
Configure the API key as your username and leave password field as blank

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `username` | `string` | Username.  |  |
| `password` | `string` | Password.  |  |
| `organization_name` | `string` | Organization Name. The organization name which is used to login to picqer |  |
| `start_date` | `string` | Start date.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| customers | idcustomer | DefaultPaginator | ✅ |  ❌  |
| products | idproduct | DefaultPaginator | ✅ |  ✅  |
| products_stock |  | DefaultPaginator | ✅ |  ❌  |
| orders | idorder | DefaultPaginator | ✅ |  ✅  |
| backorders | idbackorder | DefaultPaginator | ✅ |  ✅  |
| returns | idreturn | DefaultPaginator | ✅ |  ✅  |
| purchaseorders | idpurchaseorder | DefaultPaginator | ✅ |  ✅  |
| locations | idlocation | DefaultPaginator | ✅ |  ❌  |
| warehouses | idwarehouse | DefaultPaginator | ✅ |  ❌  |
| users | iduser | DefaultPaginator | ✅ |  ✅  |
| suppliers | idsupplier | DefaultPaginator | ✅ |  ❌  |
| tags | idtag | DefaultPaginator | ✅ |  ❌  |
| templates | idtemplate | DefaultPaginator | ✅ |  ❌  |
| vatgroups | idvatgroup | DefaultPaginator | ✅ |  ❌  |
| stats |  | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| ------------------ | ------------ | --- | ---------------- |
| 0.0.77 | 2026-12-08 | [94291](https://github.com/airbytehq/airbyte/pull/94291) | Validate `organization_name` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.76 | 2026-11-17 | [93291](https://github.com/airbytehq/airbyte/pull/93291) | Update dependencies |
| 0.0.75 | 2026-11-10 | [91663](https://github.com/airbytehq/airbyte/pull/91663) | Update dependencies |
| 0.0.74 | 2026-11-03 | [90697](https://github.com/airbytehq/airbyte/pull/90697) | Update dependencies |
| 0.0.73 | 2026-10-27 | [90021](https://github.com/airbytehq/airbyte/pull/90021) | Update dependencies |
| 0.0.72 | 2026-10-20 | [89323](https://github.com/airbytehq/airbyte/pull/89323) | Update dependencies |
| 0.0.71 | 2026-10-13 | [88728](https://github.com/airbytehq/airbyte/pull/88728) | Update dependencies |
| 0.0.70 | 2026-10-06 | [87993](https://github.com/airbytehq/airbyte/pull/87993) | Update dependencies |
| 0.0.69 | 2026-09-29 | [87310](https://github.com/airbytehq/airbyte/pull/87310) | Update dependencies |
| 0.0.68 | 2026-09-22 | [86753](https://github.com/airbytehq/airbyte/pull/86753) | Update dependencies |
| 0.0.67 | 2026-09-15 | [86173](https://github.com/airbytehq/airbyte/pull/86173) | Update dependencies |
| 0.0.66 | 2026-09-08 | [85610](https://github.com/airbytehq/airbyte/pull/85610) | Update dependencies |
| 0.0.65 | 2026-08-18 | [84717](https://github.com/airbytehq/airbyte/pull/84717) | Update dependencies |
| 0.0.64 | 2026-08-11 | [84050](https://github.com/airbytehq/airbyte/pull/84050) | Update dependencies |
| 0.0.63 | 2026-08-04 | [83573](https://github.com/airbytehq/airbyte/pull/83573) | Update dependencies |
| 0.0.62 | 2026-07-28 | [83025](https://github.com/airbytehq/airbyte/pull/83025) | Update dependencies |
| 0.0.61 | 2026-07-21 | [82538](https://github.com/airbytehq/airbyte/pull/82538) | Update dependencies |
| 0.0.60 | 2026-07-14 | [81965](https://github.com/airbytehq/airbyte/pull/81965) | Update dependencies |
| 0.0.59 | 2026-06-30 | [81173](https://github.com/airbytehq/airbyte/pull/81173) | Update dependencies |
| 0.0.58 | 2026-06-23 | [80594](https://github.com/airbytehq/airbyte/pull/80594) | Update dependencies |
| 0.0.57 | 2026-06-16 | [80001](https://github.com/airbytehq/airbyte/pull/80001) | Update dependencies |
| 0.0.56 | 2026-06-09 | [79436](https://github.com/airbytehq/airbyte/pull/79436) | Update dependencies |
| 0.0.55 | 2026-06-02 | [78892](https://github.com/airbytehq/airbyte/pull/78892) | Update dependencies |
| 0.0.54 | 2026-04-28 | [77383](https://github.com/airbytehq/airbyte/pull/77383) | Update dependencies |
| 0.0.53 | 2026-04-21 | [76703](https://github.com/airbytehq/airbyte/pull/76703) | Update dependencies |
| 0.0.52 | 2026-03-31 | [75846](https://github.com/airbytehq/airbyte/pull/75846) | Update dependencies |
| 0.0.51 | 2026-03-17 | [74458](https://github.com/airbytehq/airbyte/pull/74458) | Update dependencies |
| 0.0.50 | 2026-03-03 | [73199](https://github.com/airbytehq/airbyte/pull/73199) | Update dependencies |
| 0.0.49 | 2026-02-03 | [72648](https://github.com/airbytehq/airbyte/pull/72648) | Update dependencies |
| 0.0.48 | 2026-01-20 | [72188](https://github.com/airbytehq/airbyte/pull/72188) | Update dependencies |
| 0.0.47 | 2026-01-14 | [71555](https://github.com/airbytehq/airbyte/pull/71555) | Update dependencies |
| 0.0.46 | 2025-12-18 | [70478](https://github.com/airbytehq/airbyte/pull/70478) | Update dependencies |
| 0.0.45 | 2025-11-25 | [69992](https://github.com/airbytehq/airbyte/pull/69992) | Update dependencies |
| 0.0.44 | 2025-11-18 | [69665](https://github.com/airbytehq/airbyte/pull/69665) | Update dependencies |
| 0.0.43 | 2025-10-29 | [68974](https://github.com/airbytehq/airbyte/pull/68974) | Update dependencies |
| 0.0.42 | 2025-10-21 | [68249](https://github.com/airbytehq/airbyte/pull/68249) | Update dependencies |
| 0.0.41 | 2025-10-14 | [67815](https://github.com/airbytehq/airbyte/pull/67815) | Update dependencies |
| 0.0.40 | 2025-10-07 | [67491](https://github.com/airbytehq/airbyte/pull/67491) | Update dependencies |
| 0.0.39 | 2025-10-01 | [66966](https://github.com/airbytehq/airbyte/pull/66966) | Update dependencies |
| 0.0.38 | 2025-09-23 | [66416](https://github.com/airbytehq/airbyte/pull/66416) | Update dependencies |
| 0.0.37 | 2025-09-09 | [65761](https://github.com/airbytehq/airbyte/pull/65761) | Update dependencies |
| 0.0.36 | 2025-08-23 | [65167](https://github.com/airbytehq/airbyte/pull/65167) | Update dependencies |
| 0.0.35 | 2025-08-09 | [64674](https://github.com/airbytehq/airbyte/pull/64674) | Update dependencies |
| 0.0.34 | 2025-08-02 | [64183](https://github.com/airbytehq/airbyte/pull/64183) | Update dependencies |
| 0.0.33 | 2025-07-26 | [63840](https://github.com/airbytehq/airbyte/pull/63840) | Update dependencies |
| 0.0.32 | 2025-07-19 | [63429](https://github.com/airbytehq/airbyte/pull/63429) | Update dependencies |
| 0.0.31 | 2025-07-12 | [63163](https://github.com/airbytehq/airbyte/pull/63163) | Update dependencies |
| 0.0.30 | 2025-07-05 | [62564](https://github.com/airbytehq/airbyte/pull/62564) | Update dependencies |
| 0.0.29 | 2025-06-28 | [62340](https://github.com/airbytehq/airbyte/pull/62340) | Update dependencies |
| 0.0.28 | 2025-06-21 | [61927](https://github.com/airbytehq/airbyte/pull/61927) | Update dependencies |
| 0.0.27 | 2025-06-14 | [61058](https://github.com/airbytehq/airbyte/pull/61058) | Update dependencies |
| 0.0.26 | 2025-05-24 | [60512](https://github.com/airbytehq/airbyte/pull/60512) | Update dependencies |
| 0.0.25 | 2025-05-10 | [60152](https://github.com/airbytehq/airbyte/pull/60152) | Update dependencies |
| 0.0.24 | 2025-05-04 | [59506](https://github.com/airbytehq/airbyte/pull/59506) | Update dependencies |
| 0.0.23 | 2025-04-27 | [59101](https://github.com/airbytehq/airbyte/pull/59101) | Update dependencies |
| 0.0.22 | 2025-04-19 | [58461](https://github.com/airbytehq/airbyte/pull/58461) | Update dependencies |
| 0.0.21 | 2025-04-12 | [57886](https://github.com/airbytehq/airbyte/pull/57886) | Update dependencies |
| 0.0.20 | 2025-04-05 | [57346](https://github.com/airbytehq/airbyte/pull/57346) | Update dependencies |
| 0.0.19 | 2025-03-29 | [56747](https://github.com/airbytehq/airbyte/pull/56747) | Update dependencies |
| 0.0.18 | 2025-03-22 | [56200](https://github.com/airbytehq/airbyte/pull/56200) | Update dependencies |
| 0.0.17 | 2025-03-08 | [55520](https://github.com/airbytehq/airbyte/pull/55520) | Update dependencies |
| 0.0.16 | 2025-03-01 | [55047](https://github.com/airbytehq/airbyte/pull/55047) | Update dependencies |
| 0.0.15 | 2025-02-23 | [54617](https://github.com/airbytehq/airbyte/pull/54617) | Update dependencies |
| 0.0.14 | 2025-02-15 | [54000](https://github.com/airbytehq/airbyte/pull/54000) | Update dependencies |
| 0.0.13 | 2025-02-08 | [52955](https://github.com/airbytehq/airbyte/pull/52955) | Update dependencies |
| 0.0.12 | 2025-01-25 | [52534](https://github.com/airbytehq/airbyte/pull/52534) | Update dependencies |
| 0.0.11 | 2025-01-18 | [51880](https://github.com/airbytehq/airbyte/pull/51880) | Update dependencies |
| 0.0.10 | 2025-01-11 | [51302](https://github.com/airbytehq/airbyte/pull/51302) | Update dependencies |
| 0.0.9 | 2024-12-28 | [50714](https://github.com/airbytehq/airbyte/pull/50714) | Update dependencies |
| 0.0.8 | 2024-12-21 | [50233](https://github.com/airbytehq/airbyte/pull/50233) | Update dependencies |
| 0.0.7 | 2024-12-14 | [49711](https://github.com/airbytehq/airbyte/pull/49711) | Update dependencies |
| 0.0.6 | 2024-12-12 | [49359](https://github.com/airbytehq/airbyte/pull/49359) | Update dependencies |
| 0.0.5 | 2024-12-11 | [49059](https://github.com/airbytehq/airbyte/pull/49059) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.4 | 2024-11-04 | [48249](https://github.com/airbytehq/airbyte/pull/48249) | Update dependencies |
| 0.0.3 | 2024-10-29 | [47876](https://github.com/airbytehq/airbyte/pull/47876) | Update dependencies |
| 0.0.2 | 2024-10-22 | [47235](https://github.com/airbytehq/airbyte/pull/47235) | Update dependencies |
| 0.0.1 | 2024-09-05 | [45159](https://github.com/airbytehq/airbyte/pull/45159) | Initial release by [@btkcodedev](https://github.com/btkcodedev) via Connector Builder |

</details>
