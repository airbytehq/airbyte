# Campayn
The Airbyte connector for [Campayn](https://campayn.com/) enables seamless data integration between the Campayn email marketing platform and your data warehouse or analytics system. This connector automates the extraction of subscriber lists, email campaigns, performance metrics, and engagement data from Campayn, allowing businesses to centralize marketing insights, optimize email strategies, and drive data-driven decisions efficiently.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `sub_domain` | `string` | Sub Domain.  |  |
| `api_key` | `string` | API Key. API key to use. Find it in your Campayn account settings. Keep it secure as it grants access to your Campayn data. |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| lists | id | No pagination | ✅ |  ❌  |
| forms | id | No pagination | ✅ |  ❌  |
| contacts | id | No pagination | ✅ |  ❌  |
| emails | id | No pagination | ✅ |  ❌  |
| reports | id | No pagination | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.68 | 2026-12-08 | [94289](https://github.com/airbytehq/airbyte/pull/94289) | Validate `sub_domain` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.67 | 2026-11-17 | [93133](https://github.com/airbytehq/airbyte/pull/93133) | Update dependencies |
| 0.0.66 | 2026-11-10 | [91475](https://github.com/airbytehq/airbyte/pull/91475) | Update dependencies |
| 0.0.65 | 2026-11-03 | [90505](https://github.com/airbytehq/airbyte/pull/90505) | Update dependencies |
| 0.0.64 | 2026-10-27 | [89840](https://github.com/airbytehq/airbyte/pull/89840) | Update dependencies |
| 0.0.63 | 2026-10-20 | [89147](https://github.com/airbytehq/airbyte/pull/89147) | Update dependencies |
| 0.0.62 | 2026-10-13 | [88556](https://github.com/airbytehq/airbyte/pull/88556) | Update dependencies |
| 0.0.61 | 2026-10-06 | [87803](https://github.com/airbytehq/airbyte/pull/87803) | Update dependencies |
| 0.0.60 | 2026-09-29 | [87117](https://github.com/airbytehq/airbyte/pull/87117) | Update dependencies |
| 0.0.59 | 2026-09-22 | [86578](https://github.com/airbytehq/airbyte/pull/86578) | Update dependencies |
| 0.0.58 | 2026-09-15 | [86002](https://github.com/airbytehq/airbyte/pull/86002) | Update dependencies |
| 0.0.57 | 2026-09-08 | [85426](https://github.com/airbytehq/airbyte/pull/85426) | Update dependencies |
| 0.0.56 | 2026-08-18 | [84509](https://github.com/airbytehq/airbyte/pull/84509) | Update dependencies |
| 0.0.55 | 2026-08-11 | [83860](https://github.com/airbytehq/airbyte/pull/83860) | Update dependencies |
| 0.0.54 | 2026-08-04 | [83413](https://github.com/airbytehq/airbyte/pull/83413) | Update dependencies |
| 0.0.53 | 2026-07-28 | [82346](https://github.com/airbytehq/airbyte/pull/82346) | Update dependencies |
| 0.0.52 | 2026-07-14 | [81754](https://github.com/airbytehq/airbyte/pull/81754) | Update dependencies |
| 0.0.51 | 2026-06-30 | [81010](https://github.com/airbytehq/airbyte/pull/81010) | Update dependencies |
| 0.0.50 | 2026-06-23 | [80402](https://github.com/airbytehq/airbyte/pull/80402) | Update dependencies |
| 0.0.49 | 2026-06-16 | [79806](https://github.com/airbytehq/airbyte/pull/79806) | Update dependencies |
| 0.0.48 | 2026-06-09 | [79267](https://github.com/airbytehq/airbyte/pull/79267) | Update dependencies |
| 0.0.47 | 2026-06-02 | [78634](https://github.com/airbytehq/airbyte/pull/78634) | Update dependencies |
| 0.0.46 | 2026-04-28 | [77206](https://github.com/airbytehq/airbyte/pull/77206) | Update dependencies |
| 0.0.45 | 2026-04-21 | [76532](https://github.com/airbytehq/airbyte/pull/76532) | Update dependencies |
| 0.0.44 | 2026-03-31 | [75669](https://github.com/airbytehq/airbyte/pull/75669) | Update dependencies |
| 0.0.43 | 2026-03-24 | [74942](https://github.com/airbytehq/airbyte/pull/74942) | Update dependencies |
| 0.0.42 | 2026-02-24 | [73788](https://github.com/airbytehq/airbyte/pull/73788) | Update dependencies |
| 0.0.41 | 2026-02-17 | [73434](https://github.com/airbytehq/airbyte/pull/73434) | Update dependencies |
| 0.0.40 | 2026-02-10 | [73148](https://github.com/airbytehq/airbyte/pull/73148) | Update dependencies |
| 0.0.39 | 2026-02-03 | [72088](https://github.com/airbytehq/airbyte/pull/72088) | Update dependencies |
| 0.0.38 | 2026-01-14 | [71468](https://github.com/airbytehq/airbyte/pull/71468) | Update dependencies |
| 0.0.37 | 2025-12-18 | [70641](https://github.com/airbytehq/airbyte/pull/70641) | Update dependencies |
| 0.0.36 | 2025-11-25 | [69959](https://github.com/airbytehq/airbyte/pull/69959) | Update dependencies |
| 0.0.35 | 2025-11-18 | [69491](https://github.com/airbytehq/airbyte/pull/69491) | Update dependencies |
| 0.0.34 | 2025-10-29 | [68713](https://github.com/airbytehq/airbyte/pull/68713) | Update dependencies |
| 0.0.33 | 2025-10-21 | [68216](https://github.com/airbytehq/airbyte/pull/68216) | Update dependencies |
| 0.0.32 | 2025-10-14 | [67853](https://github.com/airbytehq/airbyte/pull/67853) | Update dependencies |
| 0.0.31 | 2025-10-07 | [67208](https://github.com/airbytehq/airbyte/pull/67208) | Update dependencies |
| 0.0.30 | 2025-09-30 | [66323](https://github.com/airbytehq/airbyte/pull/66323) | Update dependencies |
| 0.0.29 | 2025-09-09 | [66034](https://github.com/airbytehq/airbyte/pull/66034) | Update dependencies |
| 0.0.28 | 2025-08-09 | [64650](https://github.com/airbytehq/airbyte/pull/64650) | Update dependencies |
| 0.0.27 | 2025-07-26 | [63792](https://github.com/airbytehq/airbyte/pull/63792) | Update dependencies |
| 0.0.26 | 2025-07-19 | [63474](https://github.com/airbytehq/airbyte/pull/63474) | Update dependencies |
| 0.0.25 | 2025-07-12 | [63081](https://github.com/airbytehq/airbyte/pull/63081) | Update dependencies |
| 0.0.24 | 2025-06-28 | [62140](https://github.com/airbytehq/airbyte/pull/62140) | Update dependencies |
| 0.0.23 | 2025-06-15 | [60645](https://github.com/airbytehq/airbyte/pull/60645) | Update dependencies |
| 0.0.22 | 2025-05-10 | [59899](https://github.com/airbytehq/airbyte/pull/59899) | Update dependencies |
| 0.0.21 | 2025-05-03 | [59367](https://github.com/airbytehq/airbyte/pull/59367) | Update dependencies |
| 0.0.20 | 2025-04-26 | [58735](https://github.com/airbytehq/airbyte/pull/58735) | Update dependencies |
| 0.0.19 | 2025-04-19 | [58242](https://github.com/airbytehq/airbyte/pull/58242) | Update dependencies |
| 0.0.18 | 2025-04-12 | [57634](https://github.com/airbytehq/airbyte/pull/57634) | Update dependencies |
| 0.0.17 | 2025-04-05 | [57185](https://github.com/airbytehq/airbyte/pull/57185) | Update dependencies |
| 0.0.16 | 2025-03-29 | [56596](https://github.com/airbytehq/airbyte/pull/56596) | Update dependencies |
| 0.0.15 | 2025-03-22 | [56084](https://github.com/airbytehq/airbyte/pull/56084) | Update dependencies |
| 0.0.14 | 2025-03-08 | [55377](https://github.com/airbytehq/airbyte/pull/55377) | Update dependencies |
| 0.0.13 | 2025-03-01 | [54866](https://github.com/airbytehq/airbyte/pull/54866) | Update dependencies |
| 0.0.12 | 2025-02-22 | [54267](https://github.com/airbytehq/airbyte/pull/54267) | Update dependencies |
| 0.0.11 | 2025-02-15 | [53898](https://github.com/airbytehq/airbyte/pull/53898) | Update dependencies |
| 0.0.10 | 2025-02-08 | [53423](https://github.com/airbytehq/airbyte/pull/53423) | Update dependencies |
| 0.0.9 | 2025-02-01 | [52193](https://github.com/airbytehq/airbyte/pull/52193) | Update dependencies |
| 0.0.8 | 2025-01-18 | [51726](https://github.com/airbytehq/airbyte/pull/51726) | Update dependencies |
| 0.0.7 | 2025-01-11 | [51274](https://github.com/airbytehq/airbyte/pull/51274) | Update dependencies |
| 0.0.6 | 2024-12-28 | [50461](https://github.com/airbytehq/airbyte/pull/50461) | Update dependencies |
| 0.0.5 | 2024-12-21 | [50208](https://github.com/airbytehq/airbyte/pull/50208) | Update dependencies |
| 0.0.4 | 2024-12-14 | [49585](https://github.com/airbytehq/airbyte/pull/49585) | Update dependencies |
| 0.0.3 | 2024-12-12 | [49306](https://github.com/airbytehq/airbyte/pull/49306) | Update dependencies |
| 0.0.2 | 2024-12-11 | [49036](https://github.com/airbytehq/airbyte/pull/49036) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.1 | 2024-10-31 | | Initial release by [@parthiv11](https://github.com/parthiv11) via Connector Builder |

</details>
