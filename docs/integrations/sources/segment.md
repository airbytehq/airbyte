# Segment
Connector that pulls from Segment&#39;s Public API.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `region` | `string` | Region. The region for the API, e.g., &#39;api&#39; for US or &#39;eu1&#39; for EU | api |
| `api_token` | `string` | API Token. API token to use. Generate it in Segment&#39;s Workspace settings. |  |
| `start_date` | `string` | Start date.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| warehouses | id | DefaultPaginator | ✅ |  ❌  |
| sources | id | DefaultPaginator | ✅ |  ❌  |
| destinations | id | DefaultPaginator | ✅ |  ❌  |
| reverse_etl_models | id | DefaultPaginator | ✅ |  ❌  |
| catalog_destinations | id | DefaultPaginator | ✅ |  ❌  |
| catalog_sources | id | DefaultPaginator | ✅ |  ❌  |
| catalog_warehouses | id | DefaultPaginator | ✅ |  ❌  |
| users | id | DefaultPaginator | ✅ |  ❌  |
| labels | key.value | DefaultPaginator | ✅ |  ❌  |
| audit_events | id | DefaultPaginator | ✅ |  ❌  |
| transformations | id | DefaultPaginator | ✅ |  ❌  |
| spaces | id | DefaultPaginator | ✅ |  ❌  |
| usage_api_calls_daily | timestamp | DefaultPaginator | ✅ |  ✅  |
| usage_mtu_daily | timestamp | DefaultPaginator | ✅ |  ✅  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.71 | 2026-12-08 | [94285](https://github.com/airbytehq/airbyte/pull/94285) | Validate `region` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.70 | 2026-11-17 | [93375](https://github.com/airbytehq/airbyte/pull/93375) | Update dependencies |
| 0.0.69 | 2026-11-10 | [91695](https://github.com/airbytehq/airbyte/pull/91695) | Update dependencies |
| 0.0.68 | 2026-11-03 | [90727](https://github.com/airbytehq/airbyte/pull/90727) | Update dependencies |
| 0.0.67 | 2026-10-20 | [89379](https://github.com/airbytehq/airbyte/pull/89379) | Update dependencies |
| 0.0.66 | 2026-10-13 | [88803](https://github.com/airbytehq/airbyte/pull/88803) | Update dependencies |
| 0.0.65 | 2026-10-06 | [88005](https://github.com/airbytehq/airbyte/pull/88005) | Update dependencies |
| 0.0.64 | 2026-09-29 | [87346](https://github.com/airbytehq/airbyte/pull/87346) | Update dependencies |
| 0.0.63 | 2026-09-22 | [86811](https://github.com/airbytehq/airbyte/pull/86811) | Update dependencies |
| 0.0.62 | 2026-09-15 | [86220](https://github.com/airbytehq/airbyte/pull/86220) | Update dependencies |
| 0.0.61 | 2026-09-08 | [85635](https://github.com/airbytehq/airbyte/pull/85635) | Update dependencies |
| 0.0.60 | 2026-08-18 | [84728](https://github.com/airbytehq/airbyte/pull/84728) | Update dependencies |
| 0.0.59 | 2026-08-11 | [84097](https://github.com/airbytehq/airbyte/pull/84097) | Update dependencies |
| 0.0.58 | 2026-08-04 | [83598](https://github.com/airbytehq/airbyte/pull/83598) | Update dependencies |
| 0.0.57 | 2026-07-28 | [83112](https://github.com/airbytehq/airbyte/pull/83112) | Update dependencies |
| 0.0.56 | 2026-07-21 | [82608](https://github.com/airbytehq/airbyte/pull/82608) | Update dependencies |
| 0.0.55 | 2026-07-14 | [82000](https://github.com/airbytehq/airbyte/pull/82000) | Update dependencies |
| 0.0.54 | 2026-06-30 | [81251](https://github.com/airbytehq/airbyte/pull/81251) | Update dependencies |
| 0.0.53 | 2026-06-23 | [80644](https://github.com/airbytehq/airbyte/pull/80644) | Update dependencies |
| 0.0.52 | 2026-06-16 | [80020](https://github.com/airbytehq/airbyte/pull/80020) | Update dependencies |
| 0.0.51 | 2026-06-09 | [79493](https://github.com/airbytehq/airbyte/pull/79493) | Update dependencies |
| 0.0.50 | 2026-06-02 | [78942](https://github.com/airbytehq/airbyte/pull/78942) | Update dependencies |
| 0.0.49 | 2026-04-28 | [77401](https://github.com/airbytehq/airbyte/pull/77401) | Update dependencies |
| 0.0.48 | 2026-04-21 | [76738](https://github.com/airbytehq/airbyte/pull/76738) | Update dependencies |
| 0.0.47 | 2026-03-31 | [75791](https://github.com/airbytehq/airbyte/pull/75791) | Update dependencies |
| 0.0.46 | 2026-03-17 | [74599](https://github.com/airbytehq/airbyte/pull/74599) | Update dependencies |
| 0.0.45 | 2026-02-24 | [73759](https://github.com/airbytehq/airbyte/pull/73759) | Update dependencies |
| 0.0.44 | 2026-02-17 | [73464](https://github.com/airbytehq/airbyte/pull/73464) | Update dependencies |
| 0.0.43 | 2026-02-10 | [73180](https://github.com/airbytehq/airbyte/pull/73180) | Update dependencies |
| 0.0.42 | 2026-02-03 | [72571](https://github.com/airbytehq/airbyte/pull/72571) | Update dependencies |
| 0.0.41 | 2026-01-20 | [72138](https://github.com/airbytehq/airbyte/pull/72138) | Update dependencies |
| 0.0.40 | 2026-01-14 | [71534](https://github.com/airbytehq/airbyte/pull/71534) | Update dependencies |
| 0.0.39 | 2025-12-18 | [70762](https://github.com/airbytehq/airbyte/pull/70762) | Update dependencies |
| 0.0.38 | 2025-11-25 | [69967](https://github.com/airbytehq/airbyte/pull/69967) | Update dependencies |
| 0.0.37 | 2025-11-18 | [69647](https://github.com/airbytehq/airbyte/pull/69647) | Update dependencies |
| 0.0.36 | 2025-10-29 | [68853](https://github.com/airbytehq/airbyte/pull/68853) | Update dependencies |
| 0.0.35 | 2025-10-21 | [68407](https://github.com/airbytehq/airbyte/pull/68407) | Update dependencies |
| 0.0.34 | 2025-10-14 | [67909](https://github.com/airbytehq/airbyte/pull/67909) | Update dependencies |
| 0.0.33 | 2025-10-07 | [67232](https://github.com/airbytehq/airbyte/pull/67232) | Update dependencies |
| 0.0.32 | 2025-09-30 | [66860](https://github.com/airbytehq/airbyte/pull/66860) | Update dependencies |
| 0.0.31 | 2025-09-24 | [66628](https://github.com/airbytehq/airbyte/pull/66628) | Update dependencies |
| 0.0.30 | 2025-09-09 | [65725](https://github.com/airbytehq/airbyte/pull/65725) | Update dependencies |
| 0.0.29 | 2025-08-24 | [65483](https://github.com/airbytehq/airbyte/pull/65483) | Update dependencies |
| 0.0.28 | 2025-08-10 | [64826](https://github.com/airbytehq/airbyte/pull/64826) | Update dependencies |
| 0.0.27 | 2025-08-03 | [64479](https://github.com/airbytehq/airbyte/pull/64479) | Update dependencies |
| 0.0.26 | 2025-07-26 | [64011](https://github.com/airbytehq/airbyte/pull/64011) | Update dependencies |
| 0.0.25 | 2025-07-12 | [63044](https://github.com/airbytehq/airbyte/pull/63044) | Update dependencies |
| 0.0.24 | 2025-06-28 | [60520](https://github.com/airbytehq/airbyte/pull/60520) | Update dependencies |
| 0.0.23 | 2025-05-10 | [60128](https://github.com/airbytehq/airbyte/pull/60128) | Update dependencies |
| 0.0.22 | 2025-05-04 | [59609](https://github.com/airbytehq/airbyte/pull/59609) | Update dependencies |
| 0.0.21 | 2025-04-27 | [59004](https://github.com/airbytehq/airbyte/pull/59004) | Update dependencies |
| 0.0.20 | 2025-04-19 | [58406](https://github.com/airbytehq/airbyte/pull/58406) | Update dependencies |
| 0.0.19 | 2025-04-12 | [57969](https://github.com/airbytehq/airbyte/pull/57969) | Update dependencies |
| 0.0.18 | 2025-04-05 | [57480](https://github.com/airbytehq/airbyte/pull/57480) | Update dependencies |
| 0.0.17 | 2025-03-29 | [56756](https://github.com/airbytehq/airbyte/pull/56756) | Update dependencies |
| 0.0.16 | 2025-03-22 | [56226](https://github.com/airbytehq/airbyte/pull/56226) | Update dependencies |
| 0.0.15 | 2025-03-08 | [55533](https://github.com/airbytehq/airbyte/pull/55533) | Update dependencies |
| 0.0.14 | 2025-03-01 | [54610](https://github.com/airbytehq/airbyte/pull/54610) | Update dependencies |
| 0.0.13 | 2025-02-15 | [54023](https://github.com/airbytehq/airbyte/pull/54023) | Update dependencies |
| 0.0.12 | 2025-02-08 | [53483](https://github.com/airbytehq/airbyte/pull/53483) | Update dependencies |
| 0.0.11 | 2025-02-01 | [53030](https://github.com/airbytehq/airbyte/pull/53030) | Update dependencies |
| 0.0.10 | 2025-01-25 | [52526](https://github.com/airbytehq/airbyte/pull/52526) | Update dependencies |
| 0.0.9 | 2025-01-18 | [51885](https://github.com/airbytehq/airbyte/pull/51885) | Update dependencies |
| 0.0.8 | 2025-01-11 | [51303](https://github.com/airbytehq/airbyte/pull/51303) | Update dependencies |
| 0.0.7 | 2024-12-28 | [50697](https://github.com/airbytehq/airbyte/pull/50697) | Update dependencies |
| 0.0.6 | 2024-12-21 | [50278](https://github.com/airbytehq/airbyte/pull/50278) | Update dependencies |
| 0.0.5 | 2024-12-14 | [49722](https://github.com/airbytehq/airbyte/pull/49722) | Update dependencies |
| 0.0.4 | 2024-12-12 | [49350](https://github.com/airbytehq/airbyte/pull/49350) | Update dependencies |
| 0.0.3 | 2024-12-11 | [49062](https://github.com/airbytehq/airbyte/pull/49062) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.2 | 2024-10-29 | [47546](https://github.com/airbytehq/airbyte/pull/47546) | Update dependencies |
| 0.0.1 | 2024-10-04 | | Initial release by [@zckymc](https://github.com/zckymc) via Connector Builder |

</details>
