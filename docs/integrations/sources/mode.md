# Mode
This Airbyte connector for Mode allows you to seamlessly sync data between Mode and various destinations, enabling streamlined data analysis and reporting. With this connector, users can extract reports, data models, and other analytics from Mode into their preferred data warehouses or databases, facilitating easier data integration, business intelligence, and advanced analytics workflows. It supports incremental and full data syncs, providing flexibility in data synchronization for Mode users.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_token` | `string` | API Token. API token to use as the username for Basic Authentication. |  |
| `api_secret` | `string` | API Secret. API secret to use as the password for Basic Authentication. |  |
| `workspace` | `string` | workspace.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| groups | token | No pagination | ✅ |  ❌  |
| memberships | member_username | No pagination | ✅ |  ❌  |
| spaces | id | No pagination | ✅ |  ❌  |
| space_memberships | token | No pagination | ✅ |  ❌  |
| groups_memberships | token | No pagination | ✅ |  ❌  |
| data_sources | id | No pagination | ✅ |  ❌  |
| reports | id | No pagination | ✅ |  ❌  |
| report_runs | token | DefaultPaginator | ✅ |  ❌  |
| queries | id | No pagination | ✅ |  ❌  |
| query_runs | id | No pagination | ✅ |  ❌  |
| charts |  | No pagination | ✅ |  ❌  |
| report_filters | id | No pagination | ✅ |  ❌  |
| definitions | id | No pagination | ✅ |  ❌  |
| datasets | token | No pagination | ✅ |  ❌  |
| datasets_runs | token | DefaultPaginator | ✅ |  ❌  |
| field_descriptions |  | DefaultPaginator | ✅ |  ❌  |
| report_schedules | token | No pagination | ✅ |  ❌  |
| reports_subscriptions |  | No pagination | ✅ |  ❌  |
| datasets_schedules | token | No pagination | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.74 | 2026-12-08 | [94297](https://github.com/airbytehq/airbyte/pull/94297) | Validate `workspace` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.73 | 2026-11-17 | [93276](https://github.com/airbytehq/airbyte/pull/93276) | Update dependencies |
| 0.0.72 | 2026-11-10 | [91609](https://github.com/airbytehq/airbyte/pull/91609) | Update dependencies |
| 0.0.71 | 2026-11-03 | [90651](https://github.com/airbytehq/airbyte/pull/90651) | Update dependencies |
| 0.0.70 | 2026-10-27 | [89968](https://github.com/airbytehq/airbyte/pull/89968) | Update dependencies |
| 0.0.69 | 2026-10-20 | [89303](https://github.com/airbytehq/airbyte/pull/89303) | Update dependencies |
| 0.0.68 | 2026-10-13 | [88704](https://github.com/airbytehq/airbyte/pull/88704) | Update dependencies |
| 0.0.67 | 2026-10-06 | [87932](https://github.com/airbytehq/airbyte/pull/87932) | Update dependencies |
| 0.0.66 | 2026-09-29 | [87237](https://github.com/airbytehq/airbyte/pull/87237) | Update dependencies |
| 0.0.65 | 2026-09-22 | [86717](https://github.com/airbytehq/airbyte/pull/86717) | Update dependencies |
| 0.0.64 | 2026-09-15 | [86138](https://github.com/airbytehq/airbyte/pull/86138) | Update dependencies |
| 0.0.63 | 2026-09-08 | [85585](https://github.com/airbytehq/airbyte/pull/85585) | Update dependencies |
| 0.0.62 | 2026-08-18 | [84679](https://github.com/airbytehq/airbyte/pull/84679) | Update dependencies |
| 0.0.61 | 2026-08-11 | [84018](https://github.com/airbytehq/airbyte/pull/84018) | Update dependencies |
| 0.0.60 | 2026-08-04 | [83500](https://github.com/airbytehq/airbyte/pull/83500) | Update dependencies |
| 0.0.59 | 2026-07-28 | [83010](https://github.com/airbytehq/airbyte/pull/83010) | Update dependencies |
| 0.0.58 | 2026-07-21 | [82482](https://github.com/airbytehq/airbyte/pull/82482) | Update dependencies |
| 0.0.57 | 2026-07-14 | [81893](https://github.com/airbytehq/airbyte/pull/81893) | Update dependencies |
| 0.0.56 | 2026-06-30 | [81152](https://github.com/airbytehq/airbyte/pull/81152) | Update dependencies |
| 0.0.55 | 2026-06-23 | [80526](https://github.com/airbytehq/airbyte/pull/80526) | Update dependencies |
| 0.0.54 | 2026-06-16 | [79932](https://github.com/airbytehq/airbyte/pull/79932) | Update dependencies |
| 0.0.53 | 2026-06-09 | [79410](https://github.com/airbytehq/airbyte/pull/79410) | Update dependencies |
| 0.0.52 | 2026-06-02 | [78827](https://github.com/airbytehq/airbyte/pull/78827) | Update dependencies |
| 0.0.51 | 2026-04-28 | [77347](https://github.com/airbytehq/airbyte/pull/77347) | Update dependencies |
| 0.0.50 | 2026-04-21 | [76664](https://github.com/airbytehq/airbyte/pull/76664) | Update dependencies |
| 0.0.49 | 2026-03-31 | [75755](https://github.com/airbytehq/airbyte/pull/75755) | Update dependencies |
| 0.0.48 | 2026-03-17 | [75065](https://github.com/airbytehq/airbyte/pull/75065) | Update dependencies |
| 0.0.47 | 2026-03-03 | [74181](https://github.com/airbytehq/airbyte/pull/74181) | Update dependencies |
| 0.0.46 | 2026-02-17 | [73556](https://github.com/airbytehq/airbyte/pull/73556) | Update dependencies |
| 0.0.45 | 2026-02-10 | [73027](https://github.com/airbytehq/airbyte/pull/73027) | Update dependencies |
| 0.0.44 | 2026-02-03 | [72572](https://github.com/airbytehq/airbyte/pull/72572) | Update dependencies |
| 0.0.43 | 2026-01-20 | [72001](https://github.com/airbytehq/airbyte/pull/72001) | Update dependencies |
| 0.0.42 | 2026-01-14 | [71542](https://github.com/airbytehq/airbyte/pull/71542) | Update dependencies |
| 0.0.41 | 2025-12-18 | [70599](https://github.com/airbytehq/airbyte/pull/70599) | Update dependencies |
| 0.0.40 | 2025-11-25 | [69859](https://github.com/airbytehq/airbyte/pull/69859) | Update dependencies |
| 0.0.39 | 2025-11-18 | [69587](https://github.com/airbytehq/airbyte/pull/69587) | Update dependencies |
| 0.0.38 | 2025-10-29 | [69059](https://github.com/airbytehq/airbyte/pull/69059) | Update dependencies |
| 0.0.37 | 2025-10-21 | [68441](https://github.com/airbytehq/airbyte/pull/68441) | Update dependencies |
| 0.0.36 | 2025-10-14 | [67824](https://github.com/airbytehq/airbyte/pull/67824) | Update dependencies |
| 0.0.35 | 2025-10-07 | [67379](https://github.com/airbytehq/airbyte/pull/67379) | Update dependencies |
| 0.0.34 | 2025-09-30 | [66341](https://github.com/airbytehq/airbyte/pull/66341) | Update dependencies |
| 0.0.33 | 2025-09-09 | [65786](https://github.com/airbytehq/airbyte/pull/65786) | Update dependencies |
| 0.0.32 | 2025-08-23 | [65166](https://github.com/airbytehq/airbyte/pull/65166) | Update dependencies |
| 0.0.31 | 2025-08-09 | [64677](https://github.com/airbytehq/airbyte/pull/64677) | Update dependencies |
| 0.0.30 | 2025-08-02 | [64250](https://github.com/airbytehq/airbyte/pull/64250) | Update dependencies |
| 0.0.29 | 2025-07-26 | [63866](https://github.com/airbytehq/airbyte/pull/63866) | Update dependencies |
| 0.0.28 | 2025-07-19 | [63405](https://github.com/airbytehq/airbyte/pull/63405) | Update dependencies |
| 0.0.27 | 2025-07-12 | [63183](https://github.com/airbytehq/airbyte/pull/63183) | Update dependencies |
| 0.0.26 | 2025-07-05 | [62612](https://github.com/airbytehq/airbyte/pull/62612) | Update dependencies |
| 0.0.25 | 2025-06-28 | [62347](https://github.com/airbytehq/airbyte/pull/62347) | Update dependencies |
| 0.0.24 | 2025-06-21 | [61891](https://github.com/airbytehq/airbyte/pull/61891) | Update dependencies |
| 0.0.23 | 2025-06-14 | [60486](https://github.com/airbytehq/airbyte/pull/60486) | Update dependencies |
| 0.0.22 | 2025-05-10 | [59458](https://github.com/airbytehq/airbyte/pull/59458) | Update dependencies |
| 0.0.21 | 2025-04-27 | [59107](https://github.com/airbytehq/airbyte/pull/59107) | Update dependencies |
| 0.0.20 | 2025-04-19 | [58478](https://github.com/airbytehq/airbyte/pull/58478) | Update dependencies |
| 0.0.19 | 2025-04-12 | [57858](https://github.com/airbytehq/airbyte/pull/57858) | Update dependencies |
| 0.0.18 | 2025-04-05 | [57075](https://github.com/airbytehq/airbyte/pull/57075) | Update dependencies |
| 0.0.17 | 2025-03-29 | [56681](https://github.com/airbytehq/airbyte/pull/56681) | Update dependencies |
| 0.0.16 | 2025-03-22 | [56056](https://github.com/airbytehq/airbyte/pull/56056) | Update dependencies |
| 0.0.15 | 2025-03-08 | [55460](https://github.com/airbytehq/airbyte/pull/55460) | Update dependencies |
| 0.0.14 | 2025-03-01 | [54744](https://github.com/airbytehq/airbyte/pull/54744) | Update dependencies |
| 0.0.13 | 2025-02-22 | [54332](https://github.com/airbytehq/airbyte/pull/54332) | Update dependencies |
| 0.0.12 | 2025-02-15 | [53834](https://github.com/airbytehq/airbyte/pull/53834) | Update dependencies |
| 0.0.11 | 2025-02-08 | [53272](https://github.com/airbytehq/airbyte/pull/53272) | Update dependencies |
| 0.0.10 | 2025-02-01 | [52765](https://github.com/airbytehq/airbyte/pull/52765) | Update dependencies |
| 0.0.9 | 2025-01-25 | [52276](https://github.com/airbytehq/airbyte/pull/52276) | Update dependencies |
| 0.0.8 | 2025-01-18 | [51839](https://github.com/airbytehq/airbyte/pull/51839) | Update dependencies |
| 0.0.7 | 2025-01-11 | [51162](https://github.com/airbytehq/airbyte/pull/51162) | Update dependencies |
| 0.0.6 | 2024-12-28 | [50652](https://github.com/airbytehq/airbyte/pull/50652) | Update dependencies |
| 0.0.5 | 2024-12-21 | [50131](https://github.com/airbytehq/airbyte/pull/50131) | Update dependencies |
| 0.0.4 | 2024-12-14 | [49620](https://github.com/airbytehq/airbyte/pull/49620) | Update dependencies |
| 0.0.3 | 2024-12-12 | [48997](https://github.com/airbytehq/airbyte/pull/48997) | Update dependencies |
| 0.0.2 | 2024-11-04 | [47868](https://github.com/airbytehq/airbyte/pull/47868) | Update dependencies |
| 0.0.1 | 2024-10-12 | | Initial release by [@parthiv11](https://github.com/parthiv11) via Connector Builder |

</details>
