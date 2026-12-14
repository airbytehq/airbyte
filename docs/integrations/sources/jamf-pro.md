# Jamf Pro
Mobile device management

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `subdomain` | `string` | Subdomain. The unique subdomain for your Jamf Pro instance. |  |
| `username` | `string` | Username.  |  |
| `password` | `string` | Password.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| computers | id | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.57 | 2026-12-08 | [94279](https://github.com/airbytehq/airbyte/pull/94279) | Validate `subdomain` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.56 | 2026-11-17 | [93210](https://github.com/airbytehq/airbyte/pull/93210) | Update dependencies |
| 0.0.55 | 2026-11-10 | [91593](https://github.com/airbytehq/airbyte/pull/91593) | Update dependencies |
| 0.0.54 | 2026-11-03 | [90585](https://github.com/airbytehq/airbyte/pull/90585) | Update dependencies |
| 0.0.53 | 2026-10-27 | [89947](https://github.com/airbytehq/airbyte/pull/89947) | Update dependencies |
| 0.0.52 | 2026-10-20 | [89275](https://github.com/airbytehq/airbyte/pull/89275) | Update dependencies |
| 0.0.51 | 2026-10-13 | [88670](https://github.com/airbytehq/airbyte/pull/88670) | Update dependencies |
| 0.0.50 | 2026-10-06 | [87900](https://github.com/airbytehq/airbyte/pull/87900) | Update dependencies |
| 0.0.49 | 2026-09-29 | [87209](https://github.com/airbytehq/airbyte/pull/87209) | Update dependencies |
| 0.0.48 | 2026-09-22 | [86672](https://github.com/airbytehq/airbyte/pull/86672) | Update dependencies |
| 0.0.47 | 2026-09-15 | [86113](https://github.com/airbytehq/airbyte/pull/86113) | Update dependencies |
| 0.0.46 | 2026-09-08 | [85513](https://github.com/airbytehq/airbyte/pull/85513) | Update dependencies |
| 0.0.45 | 2026-08-18 | [84618](https://github.com/airbytehq/airbyte/pull/84618) | Update dependencies |
| 0.0.44 | 2026-08-11 | [83971](https://github.com/airbytehq/airbyte/pull/83971) | Update dependencies |
| 0.0.43 | 2026-08-04 | [83489](https://github.com/airbytehq/airbyte/pull/83489) | Update dependencies |
| 0.0.42 | 2026-07-28 | [82961](https://github.com/airbytehq/airbyte/pull/82961) | Update dependencies |
| 0.0.41 | 2026-07-21 | [82456](https://github.com/airbytehq/airbyte/pull/82456) | Update dependencies |
| 0.0.40 | 2026-07-14 | [81876](https://github.com/airbytehq/airbyte/pull/81876) | Update dependencies |
| 0.0.39 | 2026-06-30 | [81099](https://github.com/airbytehq/airbyte/pull/81099) | Update dependencies |
| 0.0.38 | 2026-06-23 | [80496](https://github.com/airbytehq/airbyte/pull/80496) | Update dependencies |
| 0.0.37 | 2026-06-16 | [79889](https://github.com/airbytehq/airbyte/pull/79889) | Update dependencies |
| 0.0.36 | 2026-06-09 | [79373](https://github.com/airbytehq/airbyte/pull/79373) | Update dependencies |
| 0.0.35 | 2026-06-02 | [78756](https://github.com/airbytehq/airbyte/pull/78756) | Update dependencies |
| 0.0.34 | 2026-04-28 | [77316](https://github.com/airbytehq/airbyte/pull/77316) | Update dependencies |
| 0.0.33 | 2026-04-21 | [76636](https://github.com/airbytehq/airbyte/pull/76636) | Update dependencies |
| 0.0.32 | 2026-03-31 | [75682](https://github.com/airbytehq/airbyte/pull/75682) | Update dependencies |
| 0.0.31 | 2026-03-17 | [75078](https://github.com/airbytehq/airbyte/pull/75078) | Update dependencies |
| 0.0.30 | 2026-03-10 | [74506](https://github.com/airbytehq/airbyte/pull/74506) | Update dependencies |
| 0.0.29 | 2026-03-03 | [74175](https://github.com/airbytehq/airbyte/pull/74175) | Update dependencies |
| 0.0.28 | 2026-02-10 | [73053](https://github.com/airbytehq/airbyte/pull/73053) | Update dependencies |
| 0.0.27 | 2026-01-20 | [71980](https://github.com/airbytehq/airbyte/pull/71980) | Update dependencies |
| 0.0.26 | 2026-01-14 | [71425](https://github.com/airbytehq/airbyte/pull/71425) | Update dependencies |
| 0.0.25 | 2025-12-18 | [70470](https://github.com/airbytehq/airbyte/pull/70470) | Update dependencies |
| 0.0.24 | 2025-11-25 | [70155](https://github.com/airbytehq/airbyte/pull/70155) | Update dependencies |
| 0.0.23 | 2025-11-18 | [69507](https://github.com/airbytehq/airbyte/pull/69507) | Update dependencies |
| 0.0.22 | 2025-10-29 | [68765](https://github.com/airbytehq/airbyte/pull/68765) | Update dependencies |
| 0.0.21 | 2025-10-21 | [68529](https://github.com/airbytehq/airbyte/pull/68529) | Update dependencies |
| 0.0.20 | 2025-10-14 | [67958](https://github.com/airbytehq/airbyte/pull/67958) | Update dependencies |
| 0.0.19 | 2025-10-07 | [67371](https://github.com/airbytehq/airbyte/pull/67371) | Update dependencies |
| 0.0.18 | 2025-09-30 | [66793](https://github.com/airbytehq/airbyte/pull/66793) | Update dependencies |
| 0.0.17 | 2025-09-09 | [66104](https://github.com/airbytehq/airbyte/pull/66104) | Update dependencies |
| 0.0.16 | 2025-08-23 | [65314](https://github.com/airbytehq/airbyte/pull/65314) | Update dependencies |
| 0.0.15 | 2025-08-09 | [64598](https://github.com/airbytehq/airbyte/pull/64598) | Update dependencies |
| 0.0.14 | 2025-08-02 | [64256](https://github.com/airbytehq/airbyte/pull/64256) | Update dependencies |
| 0.0.13 | 2025-07-26 | [63858](https://github.com/airbytehq/airbyte/pull/63858) | Update dependencies |
| 0.0.12 | 2025-07-19 | [63514](https://github.com/airbytehq/airbyte/pull/63514) | Update dependencies |
| 0.0.11 | 2025-07-12 | [63097](https://github.com/airbytehq/airbyte/pull/63097) | Update dependencies |
| 0.0.10 | 2025-07-05 | [62597](https://github.com/airbytehq/airbyte/pull/62597) | Update dependencies |
| 0.0.9 | 2025-06-21 | [61846](https://github.com/airbytehq/airbyte/pull/61846) | Update dependencies |
| 0.0.8 | 2025-06-14 | [61137](https://github.com/airbytehq/airbyte/pull/61137) | Update dependencies |
| 0.0.7 | 2025-05-17 | [60682](https://github.com/airbytehq/airbyte/pull/60682) | Update dependencies |
| 0.0.6 | 2025-05-10 | [59833](https://github.com/airbytehq/airbyte/pull/59833) | Update dependencies |
| 0.0.5 | 2025-05-03 | [59291](https://github.com/airbytehq/airbyte/pull/59291) | Update dependencies |
| 0.0.4 | 2025-04-26 | [58786](https://github.com/airbytehq/airbyte/pull/58786) | Update dependencies |
| 0.0.3 | 2025-04-19 | [58160](https://github.com/airbytehq/airbyte/pull/58160) | Update dependencies |
| 0.0.2 | 2025-04-12 | [57680](https://github.com/airbytehq/airbyte/pull/57680) | Update dependencies |
| 0.0.1 | 2025-04-08 | | Initial release by [@rrecin](https://github.com/rrecin) via Connector Builder |

</details>
