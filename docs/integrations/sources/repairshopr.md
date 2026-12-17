# Repairshopr
Repairshopr is a CRM and an integrated marketing platform.
With this connector we can extract data from various streams such as customers , invoices and payments.
[API Documentation](https://api-docs.repairshopr.com/)

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key.  |  |
| `subdomain` | `string` | Sub Domain.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| appointment types | id | No pagination | ✅ |  ❌  |
| appointments | id | DefaultPaginator | ✅ |  ❌  |
| customer assets | id | DefaultPaginator | ✅ |  ❌  |
| contacts | id | DefaultPaginator | ✅ |  ❌  |
| contracts | id | DefaultPaginator | ✅ |  ❌  |
| customers | id | DefaultPaginator | ✅ |  ❌  |
| estimates | id | DefaultPaginator | ✅ |  ❌  |
| invoices | id | DefaultPaginator | ✅ |  ❌  |
| items | id | DefaultPaginator | ✅ |  ❌  |
| line items | id | DefaultPaginator | ✅ |  ❌  |
| leads | id | DefaultPaginator | ✅ |  ❌  |
| payments | id | DefaultPaginator | ✅ |  ❌  |
| products | id | DefaultPaginator | ✅ |  ❌  |
| tickets | id | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.69 | 2026-12-08 | [94280](https://github.com/airbytehq/airbyte/pull/94280) | Validate `subdomain` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.68 | 2026-11-17 | [93360](https://github.com/airbytehq/airbyte/pull/93360) | Update dependencies |
| 0.0.67 | 2026-11-10 | [91684](https://github.com/airbytehq/airbyte/pull/91684) | Update dependencies |
| 0.0.66 | 2026-11-03 | [90708](https://github.com/airbytehq/airbyte/pull/90708) | Update dependencies |
| 0.0.65 | 2026-10-20 | [89367](https://github.com/airbytehq/airbyte/pull/89367) | Update dependencies |
| 0.0.64 | 2026-10-13 | [88792](https://github.com/airbytehq/airbyte/pull/88792) | Update dependencies |
| 0.0.63 | 2026-10-06 | [88009](https://github.com/airbytehq/airbyte/pull/88009) | Update dependencies |
| 0.0.62 | 2026-09-29 | [87335](https://github.com/airbytehq/airbyte/pull/87335) | Update dependencies |
| 0.0.61 | 2026-09-22 | [86775](https://github.com/airbytehq/airbyte/pull/86775) | Update dependencies |
| 0.0.60 | 2026-09-15 | [86195](https://github.com/airbytehq/airbyte/pull/86195) | Update dependencies |
| 0.0.59 | 2026-09-08 | [85650](https://github.com/airbytehq/airbyte/pull/85650) | Update dependencies |
| 0.0.58 | 2026-08-18 | [84724](https://github.com/airbytehq/airbyte/pull/84724) | Update dependencies |
| 0.0.57 | 2026-08-11 | [84102](https://github.com/airbytehq/airbyte/pull/84102) | Update dependencies |
| 0.0.56 | 2026-08-04 | [83593](https://github.com/airbytehq/airbyte/pull/83593) | Update dependencies |
| 0.0.55 | 2026-07-28 | [83068](https://github.com/airbytehq/airbyte/pull/83068) | Update dependencies |
| 0.0.54 | 2026-07-21 | [82563](https://github.com/airbytehq/airbyte/pull/82563) | Update dependencies |
| 0.0.53 | 2026-07-14 | [81979](https://github.com/airbytehq/airbyte/pull/81979) | Update dependencies |
| 0.0.52 | 2026-06-30 | [81229](https://github.com/airbytehq/airbyte/pull/81229) | Update dependencies |
| 0.0.51 | 2026-06-23 | [80661](https://github.com/airbytehq/airbyte/pull/80661) | Update dependencies |
| 0.0.50 | 2026-06-16 | [80038](https://github.com/airbytehq/airbyte/pull/80038) | Update dependencies |
| 0.0.49 | 2026-06-09 | [79476](https://github.com/airbytehq/airbyte/pull/79476) | Update dependencies |
| 0.0.48 | 2026-06-02 | [78959](https://github.com/airbytehq/airbyte/pull/78959) | Update dependencies |
| 0.0.47 | 2026-04-28 | [77457](https://github.com/airbytehq/airbyte/pull/77457) | Update dependencies |
| 0.0.46 | 2026-04-21 | [76752](https://github.com/airbytehq/airbyte/pull/76752) | Update dependencies |
| 0.0.45 | 2026-03-31 | [75824](https://github.com/airbytehq/airbyte/pull/75824) | Update dependencies |
| 0.0.44 | 2026-03-24 | [75334](https://github.com/airbytehq/airbyte/pull/75334) | Update dependencies |
| 0.0.43 | 2026-03-10 | [74678](https://github.com/airbytehq/airbyte/pull/74678) | Update dependencies |
| 0.0.42 | 2026-02-24 | [73744](https://github.com/airbytehq/airbyte/pull/73744) | Update dependencies |
| 0.0.41 | 2026-02-17 | [73527](https://github.com/airbytehq/airbyte/pull/73527) | Update dependencies |
| 0.0.40 | 2026-02-10 | [73226](https://github.com/airbytehq/airbyte/pull/73226) | Update dependencies |
| 0.0.39 | 2026-01-20 | [71497](https://github.com/airbytehq/airbyte/pull/71497) | Update dependencies |
| 0.0.38 | 2025-12-18 | [70593](https://github.com/airbytehq/airbyte/pull/70593) | Update dependencies |
| 0.0.37 | 2025-11-25 | [69998](https://github.com/airbytehq/airbyte/pull/69998) | Update dependencies |
| 0.0.36 | 2025-11-18 | [69584](https://github.com/airbytehq/airbyte/pull/69584) | Update dependencies |
| 0.0.35 | 2025-10-29 | [68871](https://github.com/airbytehq/airbyte/pull/68871) | Update dependencies |
| 0.0.34 | 2025-10-21 | [68368](https://github.com/airbytehq/airbyte/pull/68368) | Update dependencies |
| 0.0.33 | 2025-10-14 | [67922](https://github.com/airbytehq/airbyte/pull/67922) | Update dependencies |
| 0.0.32 | 2025-10-07 | [67538](https://github.com/airbytehq/airbyte/pull/67538) | Update dependencies |
| 0.0.31 | 2025-09-30 | [66441](https://github.com/airbytehq/airbyte/pull/66441) | Update dependencies |
| 0.0.30 | 2025-09-09 | [65656](https://github.com/airbytehq/airbyte/pull/65656) | Update dependencies |
| 0.0.29 | 2025-08-24 | [65452](https://github.com/airbytehq/airbyte/pull/65452) | Update dependencies |
| 0.0.28 | 2025-08-10 | [64804](https://github.com/airbytehq/airbyte/pull/64804) | Update dependencies |
| 0.0.27 | 2025-08-02 | [64418](https://github.com/airbytehq/airbyte/pull/64418) | Update dependencies |
| 0.0.26 | 2025-07-19 | [63610](https://github.com/airbytehq/airbyte/pull/63610) | Update dependencies |
| 0.0.25 | 2025-07-12 | [63039](https://github.com/airbytehq/airbyte/pull/63039) | Update dependencies |
| 0.0.24 | 2025-07-05 | [62726](https://github.com/airbytehq/airbyte/pull/62726) | Update dependencies |
| 0.0.23 | 2025-06-28 | [62267](https://github.com/airbytehq/airbyte/pull/62267) | Update dependencies |
| 0.0.22 | 2025-06-14 | [61620](https://github.com/airbytehq/airbyte/pull/61620) | Update dependencies |
| 0.0.21 | 2025-05-25 | [60507](https://github.com/airbytehq/airbyte/pull/60507) | Update dependencies |
| 0.0.20 | 2025-05-10 | [60146](https://github.com/airbytehq/airbyte/pull/60146) | Update dependencies |
| 0.0.19 | 2025-05-04 | [58397](https://github.com/airbytehq/airbyte/pull/58397) | Update dependencies |
| 0.0.18 | 2025-04-12 | [57928](https://github.com/airbytehq/airbyte/pull/57928) | Update dependencies |
| 0.0.17 | 2025-04-05 | [57295](https://github.com/airbytehq/airbyte/pull/57295) | Update dependencies |
| 0.0.16 | 2025-03-29 | [56754](https://github.com/airbytehq/airbyte/pull/56754) | Update dependencies |
| 0.0.15 | 2025-03-22 | [56222](https://github.com/airbytehq/airbyte/pull/56222) | Update dependencies |
| 0.0.14 | 2025-03-08 | [55053](https://github.com/airbytehq/airbyte/pull/55053) | Update dependencies |
| 0.0.13 | 2025-02-23 | [54618](https://github.com/airbytehq/airbyte/pull/54618) | Update dependencies |
| 0.0.12 | 2025-02-15 | [53967](https://github.com/airbytehq/airbyte/pull/53967) | Update dependencies |
| 0.0.11 | 2025-02-08 | [53491](https://github.com/airbytehq/airbyte/pull/53491) | Update dependencies |
| 0.0.10 | 2025-02-01 | [53022](https://github.com/airbytehq/airbyte/pull/53022) | Update dependencies |
| 0.0.9 | 2025-01-25 | [52531](https://github.com/airbytehq/airbyte/pull/52531) | Update dependencies |
| 0.0.8 | 2025-01-18 | [51909](https://github.com/airbytehq/airbyte/pull/51909) | Update dependencies |
| 0.0.7 | 2025-01-11 | [51367](https://github.com/airbytehq/airbyte/pull/51367) | Update dependencies |
| 0.0.6 | 2024-12-28 | [50682](https://github.com/airbytehq/airbyte/pull/50682) | Update dependencies |
| 0.0.5 | 2024-12-21 | [50255](https://github.com/airbytehq/airbyte/pull/50255) | Update dependencies |
| 0.0.4 | 2024-12-14 | [49690](https://github.com/airbytehq/airbyte/pull/49690) | Update dependencies |
| 0.0.3 | 2024-12-12 | [49366](https://github.com/airbytehq/airbyte/pull/49366) | Update dependencies |
| 0.0.2 | 2024-12-11 | [49092](https://github.com/airbytehq/airbyte/pull/49092) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.1 | 2024-11-08 | | Initial release by [@ombhardwajj](https://github.com/ombhardwajj) via Connector Builder |

</details>
