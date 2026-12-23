# Piwik
This page contains the setup guide and reference information for the [Piwik](https://piwik.pro/) source connector.

## Documentation reference:
Visit `https://developers.piwik.pro/en/latest/platform/getting_started.html` for API documentation

## Authentication setup
`Source-piwik` uses OAuth2.0 - Client credentials authentication,
Visit `https://developers.piwik.pro/en/latest/platform/getting_started.html#generate-api-credentials` for getting credentials for OAuth2.0

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `client_id` | `string` | Client ID.  |  |
| `client_secret` | `string` | Client secret.  |  |
| `organization_id` | `string` | Organization ID. The organization id appearing at URL of your piwik website |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| users | id | DefaultPaginator | ✅ |  ❌  |
| users-me | id | DefaultPaginator | ✅ |  ❌  |
| user-groups | id | DefaultPaginator | ✅ |  ❌  |
| tracker_settings | id | DefaultPaginator | ✅ |  ❌  |
| modules | id | DefaultPaginator | ✅ |  ❌  |
| meta-sites | id | DefaultPaginator | ✅ |  ❌  |
| meta-sites_apps | id | DefaultPaginator | ✅ |  ❌  |
| meta-sites_apps-with-meta-sites | id | DefaultPaginator | ✅ |  ❌  |
| container-settings_settings |  | DefaultPaginator | ✅ |  ❌  |
| apps | id | DefaultPaginator | ✅ |  ❌  |
| audit-log_entries | id | DefaultPaginator | ✅ |  ❌  |
| apps_details | id | DefaultPaginator | ✅ |  ❌  |
| access-control_actions | id | DefaultPaginator | ✅ |  ❌  |
| access-control_meta-site_permission_user | uid | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| ------------------ | ------------ | --- | ---------------- |
| 0.0.81 | 2026-12-08 | [94299](https://github.com/airbytehq/airbyte/pull/94299) | Validate `organization_id` before building request URLs and update to `source-declarative-manifest` `7.50.5` |
| 0.0.80 | 2026-11-17 | [93292](https://github.com/airbytehq/airbyte/pull/93292) | Update dependencies |
| 0.0.79 | 2026-11-10 | [91637](https://github.com/airbytehq/airbyte/pull/91637) | Update dependencies |
| 0.0.78 | 2026-11-03 | [90692](https://github.com/airbytehq/airbyte/pull/90692) | Update dependencies |
| 0.0.77 | 2026-11-01 | [90399](https://github.com/airbytehq/airbyte/pull/90399) | Simplify rate-limit error handler configuration; no behavior change |
| 0.0.76 | 2026-10-27 | [90024](https://github.com/airbytehq/airbyte/pull/90024) | Update dependencies |
| 0.0.75 | 2026-10-20 | [89358](https://github.com/airbytehq/airbyte/pull/89358) | Update dependencies |
| 0.0.74 | 2026-10-13 | [88756](https://github.com/airbytehq/airbyte/pull/88756) | Update dependencies |
| 0.0.73 | 2026-10-07 | [88213](https://github.com/airbytehq/airbyte/pull/88213) | Fix pagination: use documented `offset`/`limit` paging for list streams instead of a no-op `links.next` cursor, so streams return more than the first 10 records |
| 0.0.72 | 2026-10-06 | [87960](https://github.com/airbytehq/airbyte/pull/87960) | Update dependencies |
| 0.0.71 | 2026-09-29 | [87308](https://github.com/airbytehq/airbyte/pull/87308) | Update dependencies |
| 0.0.70 | 2026-09-22 | [86743](https://github.com/airbytehq/airbyte/pull/86743) | Update dependencies |
| 0.0.69 | 2026-09-15 | [86156](https://github.com/airbytehq/airbyte/pull/86156) | Update dependencies |
| 0.0.68 | 2026-09-08 | [85619](https://github.com/airbytehq/airbyte/pull/85619) | Update dependencies |
| 0.0.67 | 2026-08-18 | [84689](https://github.com/airbytehq/airbyte/pull/84689) | Update dependencies |
| 0.0.66 | 2026-08-11 | [84044](https://github.com/airbytehq/airbyte/pull/84044) | Update dependencies |
| 0.0.65 | 2026-08-04 | [83567](https://github.com/airbytehq/airbyte/pull/83567) | Update dependencies |
| 0.0.64 | 2026-07-28 | [83063](https://github.com/airbytehq/airbyte/pull/83063) | Update dependencies |
| 0.0.63 | 2026-07-21 | [82517](https://github.com/airbytehq/airbyte/pull/82517) | Update dependencies |
| 0.0.62 | 2026-07-14 | [81971](https://github.com/airbytehq/airbyte/pull/81971) | Update dependencies |
| 0.0.61 | 2026-06-30 | [81177](https://github.com/airbytehq/airbyte/pull/81177) | Update dependencies |
| 0.0.60 | 2026-06-23 | [80606](https://github.com/airbytehq/airbyte/pull/80606) | Update dependencies |
| 0.0.59 | 2026-06-16 | [80002](https://github.com/airbytehq/airbyte/pull/80002) | Update dependencies |
| 0.0.58 | 2026-06-09 | [79447](https://github.com/airbytehq/airbyte/pull/79447) | Update dependencies |
| 0.0.57 | 2026-06-02 | [78842](https://github.com/airbytehq/airbyte/pull/78842) | Update dependencies |
| 0.0.56 | 2026-04-28 | [77378](https://github.com/airbytehq/airbyte/pull/77378) | Update dependencies |
| 0.0.55 | 2026-04-21 | [76692](https://github.com/airbytehq/airbyte/pull/76692) | Update dependencies |
| 0.0.54 | 2026-03-24 | [75401](https://github.com/airbytehq/airbyte/pull/75401) | Update dependencies |
| 0.0.53 | 2026-03-10 | [74487](https://github.com/airbytehq/airbyte/pull/74487) | Update dependencies |
| 0.0.52 | 2026-03-03 | [73881](https://github.com/airbytehq/airbyte/pull/73881) | Update dependencies |
| 0.0.51 | 2026-02-17 | [73594](https://github.com/airbytehq/airbyte/pull/73594) | Update dependencies |
| 0.0.50 | 2026-02-10 | [73161](https://github.com/airbytehq/airbyte/pull/73161) | Update dependencies |
| 0.0.49 | 2026-02-03 | [72642](https://github.com/airbytehq/airbyte/pull/72642) | Update dependencies |
| 0.0.48 | 2026-01-20 | [72177](https://github.com/airbytehq/airbyte/pull/72177) | Update dependencies |
| 0.0.47 | 2026-01-14 | [71563](https://github.com/airbytehq/airbyte/pull/71563) | Update dependencies |
| 0.0.46 | 2025-12-18 | [70467](https://github.com/airbytehq/airbyte/pull/70467) | Update dependencies |
| 0.0.45 | 2025-11-25 | [69979](https://github.com/airbytehq/airbyte/pull/69979) | Update dependencies |
| 0.0.44 | 2025-11-18 | [69611](https://github.com/airbytehq/airbyte/pull/69611) | Update dependencies |
| 0.0.43 | 2025-10-29 | [68926](https://github.com/airbytehq/airbyte/pull/68926) | Update dependencies |
| 0.0.42 | 2025-10-21 | [68260](https://github.com/airbytehq/airbyte/pull/68260) | Update dependencies |
| 0.0.41 | 2025-10-14 | [67836](https://github.com/airbytehq/airbyte/pull/67836) | Update dependencies |
| 0.0.40 | 2025-10-07 | [67498](https://github.com/airbytehq/airbyte/pull/67498) | Update dependencies |
| 0.0.39 | 2025-10-01 | [66961](https://github.com/airbytehq/airbyte/pull/66961) | Update dependencies |
| 0.0.38 | 2025-09-23 | [66423](https://github.com/airbytehq/airbyte/pull/66423) | Update dependencies |
| 0.0.37 | 2025-09-10 | [65846](https://github.com/airbytehq/airbyte/pull/65846) | Update dependencies |
| 0.0.36 | 2025-08-23 | [65213](https://github.com/airbytehq/airbyte/pull/65213) | Update dependencies |
| 0.0.35 | 2025-08-09 | [64760](https://github.com/airbytehq/airbyte/pull/64760) | Update dependencies |
| 0.0.34 | 2025-08-02 | [64211](https://github.com/airbytehq/airbyte/pull/64211) | Update dependencies |
| 0.0.33 | 2025-07-26 | [63930](https://github.com/airbytehq/airbyte/pull/63930) | Update dependencies |
| 0.0.32 | 2025-07-19 | [63432](https://github.com/airbytehq/airbyte/pull/63432) | Update dependencies |
| 0.0.31 | 2025-07-12 | [63237](https://github.com/airbytehq/airbyte/pull/63237) | Update dependencies |
| 0.0.30 | 2025-07-05 | [62636](https://github.com/airbytehq/airbyte/pull/62636) | Update dependencies |
| 0.0.29 | 2025-06-28 | [62409](https://github.com/airbytehq/airbyte/pull/62409) | Update dependencies |
| 0.0.28 | 2025-06-21 | [61880](https://github.com/airbytehq/airbyte/pull/61880) | Update dependencies |
| 0.0.27 | 2025-06-14 | [60533](https://github.com/airbytehq/airbyte/pull/60533) | Update dependencies |
| 0.0.26 | 2025-05-10 | [60188](https://github.com/airbytehq/airbyte/pull/60188) | Update dependencies |
| 0.0.25 | 2025-05-04 | [59525](https://github.com/airbytehq/airbyte/pull/59525) | Update dependencies |
| 0.0.24 | 2025-04-27 | [59112](https://github.com/airbytehq/airbyte/pull/59112) | Update dependencies |
| 0.0.23 | 2025-04-19 | [58490](https://github.com/airbytehq/airbyte/pull/58490) | Update dependencies |
| 0.0.22 | 2025-04-12 | [57909](https://github.com/airbytehq/airbyte/pull/57909) | Update dependencies |
| 0.0.21 | 2025-04-05 | [57315](https://github.com/airbytehq/airbyte/pull/57315) | Update dependencies |
| 0.0.20 | 2025-03-29 | [56764](https://github.com/airbytehq/airbyte/pull/56764) | Update dependencies |
| 0.0.19 | 2025-03-22 | [56164](https://github.com/airbytehq/airbyte/pull/56164) | Update dependencies |
| 0.0.18 | 2025-03-08 | [55526](https://github.com/airbytehq/airbyte/pull/55526) | Update dependencies |
| 0.0.17 | 2025-03-01 | [55044](https://github.com/airbytehq/airbyte/pull/55044) | Update dependencies |
| 0.0.16 | 2025-02-23 | [54553](https://github.com/airbytehq/airbyte/pull/54553) | Update dependencies |
| 0.0.15 | 2025-02-15 | [53958](https://github.com/airbytehq/airbyte/pull/53958) | Update dependencies |
| 0.0.14 | 2025-02-08 | [53509](https://github.com/airbytehq/airbyte/pull/53509) | Update dependencies |
| 0.0.13 | 2025-02-01 | [53013](https://github.com/airbytehq/airbyte/pull/53013) | Update dependencies |
| 0.0.12 | 2025-01-25 | [52515](https://github.com/airbytehq/airbyte/pull/52515) | Update dependencies |
| 0.0.11 | 2025-01-18 | [51926](https://github.com/airbytehq/airbyte/pull/51926) | Update dependencies |
| 0.0.10 | 2025-01-11 | [51365](https://github.com/airbytehq/airbyte/pull/51365) | Update dependencies |
| 0.0.9 | 2024-12-28 | [50744](https://github.com/airbytehq/airbyte/pull/50744) | Update dependencies |
| 0.0.8 | 2024-12-21 | [50253](https://github.com/airbytehq/airbyte/pull/50253) | Update dependencies |
| 0.0.7 | 2024-12-14 | [49728](https://github.com/airbytehq/airbyte/pull/49728) | Update dependencies |
| 0.0.6 | 2024-12-12 | [49356](https://github.com/airbytehq/airbyte/pull/49356) | Update dependencies |
| 0.0.5 | 2024-12-11 | [49103](https://github.com/airbytehq/airbyte/pull/49103) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.4 | 2024-11-04 | [48305](https://github.com/airbytehq/airbyte/pull/48305) | Update dependencies |
| 0.0.3 | 2024-10-29 | [47931](https://github.com/airbytehq/airbyte/pull/47931) | Update dependencies |
| 0.0.2 | 2024-10-28 | [47569](https://github.com/airbytehq/airbyte/pull/47569) | Update dependencies |
| 0.0.1 | 2024-09-14 | [45586](https://github.com/airbytehq/airbyte/pull/45586) | Initial release by [@btkcodedev](https://github.com/btkcodedev) via Connector Builder |

</details>
