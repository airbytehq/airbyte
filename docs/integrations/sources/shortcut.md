# Shortcut
This page contains the setup guide and reference information for the [Shortcut](https://app.shortcut.com/) source connector.

## Prerequisites
To set up the shortcut source connector with Airbyte, you'll need to create your API tokens from theie settings page. Please visit `https://app.shortcut.com/janfab/settings/account/api-tokens` for getting your api_key.

## Documentation reference:
Visit `https://developer.shortcut.com/api/rest/v3#Introduction` for API documentation

## Authentication setup
Refer `https://developer.shortcut.com/api/rest/v3#Authentication` for more details.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key_2` | `string` | API Key.  |  |
| `start_date` | `string` | Start date.  |  |
| `query` | `string` | Query. Query for searching as defined in `https://help.shortcut.com/hc/en-us/articles/360000046646-Searching-in-Shortcut-Using-Search-Operators` | title:Our first Epic |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| search_epics | id | DefaultPaginator | ✅ |  ✅  |
| categories | id | No pagination | ✅ |  ✅  |
| categories_milestones | id | No pagination | ✅ |  ✅  |
| categories_objectives | id | No pagination | ✅ |  ✅  |
| custom-fields | id | No pagination | ✅ |  ✅  |
| epic-workflow | id | No pagination | ✅ |  ✅  |
| epics | id | No pagination | ✅ |  ✅  |
| epics_comments | id | No pagination | ✅ |  ✅  |
| epics_stories | id | No pagination | ✅ |  ✅  |
| files | id | No pagination | ✅ |  ✅  |
| groups | id | No pagination | ✅ |  ❌  |
| groups_stories | id | No pagination | ✅ |  ✅  |
| iterations | id | No pagination | ✅ |  ✅  |
| iterations_stories | id | No pagination | ✅ |  ✅  |
| labels | id | No pagination | ✅ |  ✅  |
| member | id | No pagination | ✅ |  ❌  |
| members | id | No pagination | ✅ |  ✅  |
| milestones | id | No pagination | ✅ |  ✅  |
| milestones_epics | id | No pagination | ✅ |  ✅  |
| objectives | id | No pagination | ✅ |  ✅  |
| objectives_epics | id | No pagination | ✅ |  ✅  |
| workflows | id | No pagination | ✅ |  ✅  |
| stories_comments | id | No pagination | ✅ |  ✅  |
| story_history | id | No pagination | ✅ |  ✅  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| ------------------ | ------------ | --- | ---------------- |
| 0.0.70 | 2026-12-05 | [94194](https://github.com/airbytehq/airbyte/pull/94194) | Fix sync failures in Groups and Groups Stories caused by an unsupported API parameter. |
| 0.0.69 | 2026-11-17 | [93370](https://github.com/airbytehq/airbyte/pull/93370) | Update dependencies |
| 0.0.68 | 2026-11-10 | [91716](https://github.com/airbytehq/airbyte/pull/91716) | Update dependencies |
| 0.0.67 | 2026-11-04 | [90364](https://github.com/airbytehq/airbyte/pull/90364) | Simplify rate-limit error handling configuration with no change in retry behavior |
| 0.0.66 | 2026-11-03 | [90735](https://github.com/airbytehq/airbyte/pull/90735) | Update dependencies |
| 0.0.65 | 2026-10-20 | [89409](https://github.com/airbytehq/airbyte/pull/89409) | Update dependencies |
| 0.0.64 | 2026-10-13 | [88787](https://github.com/airbytehq/airbyte/pull/88787) | Update dependencies |
| 0.0.63 | 2026-10-06 | [88038](https://github.com/airbytehq/airbyte/pull/88038) | Update dependencies |
| 0.0.62 | 2026-09-29 | [87327](https://github.com/airbytehq/airbyte/pull/87327) | Update dependencies |
| 0.0.61 | 2026-09-22 | [86795](https://github.com/airbytehq/airbyte/pull/86795) | Update dependencies |
| 0.0.60 | 2026-09-15 | [86211](https://github.com/airbytehq/airbyte/pull/86211) | Update dependencies |
| 0.0.59 | 2026-09-08 | [85655](https://github.com/airbytehq/airbyte/pull/85655) | Update dependencies |
| 0.0.58 | 2026-08-18 | [84732](https://github.com/airbytehq/airbyte/pull/84732) | Update dependencies |
| 0.0.57 | 2026-08-11 | [84115](https://github.com/airbytehq/airbyte/pull/84115) | Update dependencies |
| 0.0.56 | 2026-08-04 | [83619](https://github.com/airbytehq/airbyte/pull/83619) | Update dependencies |
| 0.0.55 | 2026-07-28 | [83080](https://github.com/airbytehq/airbyte/pull/83080) | Update dependencies |
| 0.0.54 | 2026-07-21 | [82578](https://github.com/airbytehq/airbyte/pull/82578) | Update dependencies |
| 0.0.53 | 2026-07-14 | [82002](https://github.com/airbytehq/airbyte/pull/82002) | Update dependencies |
| 0.0.52 | 2026-06-30 | [81227](https://github.com/airbytehq/airbyte/pull/81227) | Update dependencies |
| 0.0.51 | 2026-06-23 | [80637](https://github.com/airbytehq/airbyte/pull/80637) | Update dependencies |
| 0.0.50 | 2026-06-16 | [80050](https://github.com/airbytehq/airbyte/pull/80050) | Update dependencies |
| 0.0.49 | 2026-06-09 | [79487](https://github.com/airbytehq/airbyte/pull/79487) | Update dependencies |
| 0.0.48 | 2026-06-02 | [78936](https://github.com/airbytehq/airbyte/pull/78936) | Update dependencies |
| 0.0.47 | 2026-04-28 | [77420](https://github.com/airbytehq/airbyte/pull/77420) | Update dependencies |
| 0.0.46 | 2026-04-21 | [76762](https://github.com/airbytehq/airbyte/pull/76762) | Update dependencies |
| 0.0.45 | 2026-03-24 | [74600](https://github.com/airbytehq/airbyte/pull/74600) | Update dependencies |
| 0.0.44 | 2026-03-03 | [74231](https://github.com/airbytehq/airbyte/pull/74231) | Update dependencies |
| 0.0.43 | 2026-02-17 | [72725](https://github.com/airbytehq/airbyte/pull/72725) | Update dependencies |
| 0.0.42 | 2026-01-20 | [71658](https://github.com/airbytehq/airbyte/pull/71658) | Update dependencies |
| 0.0.41 | 2025-12-18 | [70703](https://github.com/airbytehq/airbyte/pull/70703) | Update dependencies |
| 0.0.40 | 2025-11-25 | [70108](https://github.com/airbytehq/airbyte/pull/70108) | Update dependencies |
| 0.0.39 | 2025-11-18 | [69486](https://github.com/airbytehq/airbyte/pull/69486) | Update dependencies |
| 0.0.38 | 2025-10-29 | [68807](https://github.com/airbytehq/airbyte/pull/68807) | Update dependencies |
| 0.0.37 | 2025-10-21 | [68232](https://github.com/airbytehq/airbyte/pull/68232) | Update dependencies |
| 0.0.36 | 2025-10-14 | [67743](https://github.com/airbytehq/airbyte/pull/67743) | Update dependencies |
| 0.0.35 | 2025-10-07 | [67439](https://github.com/airbytehq/airbyte/pull/67439) | Update dependencies |
| 0.0.34 | 2025-09-30 | [66907](https://github.com/airbytehq/airbyte/pull/66907) | Update dependencies |
| 0.0.33 | 2025-09-24 | [66258](https://github.com/airbytehq/airbyte/pull/66258) | Update dependencies |
| 0.0.32 | 2025-09-09 | [65699](https://github.com/airbytehq/airbyte/pull/65699) | Update dependencies |
| 0.0.31 | 2025-08-24 | [65392](https://github.com/airbytehq/airbyte/pull/65392) | Update dependencies |
| 0.0.30 | 2025-08-16 | [64992](https://github.com/airbytehq/airbyte/pull/64992) | Update dependencies |
| 0.0.29 | 2025-08-03 | [64471](https://github.com/airbytehq/airbyte/pull/64471) | Update dependencies |
| 0.0.28 | 2025-06-28 | [62293](https://github.com/airbytehq/airbyte/pull/62293) | Update dependencies |
| 0.0.27 | 2025-06-21 | [61821](https://github.com/airbytehq/airbyte/pull/61821) | Update dependencies |
| 0.0.26 | 2025-06-14 | [61307](https://github.com/airbytehq/airbyte/pull/61307) | Update dependencies |
| 0.0.25 | 2025-05-25 | [60582](https://github.com/airbytehq/airbyte/pull/60582) | Update dependencies |
| 0.0.24 | 2025-05-10 | [60060](https://github.com/airbytehq/airbyte/pull/60060) | Update dependencies |
| 0.0.23 | 2025-05-04 | [59632](https://github.com/airbytehq/airbyte/pull/59632) | Update dependencies |
| 0.0.22 | 2025-04-27 | [58994](https://github.com/airbytehq/airbyte/pull/58994) | Update dependencies |
| 0.0.21 | 2025-04-19 | [58444](https://github.com/airbytehq/airbyte/pull/58444) | Update dependencies |
| 0.0.20 | 2025-04-12 | [58008](https://github.com/airbytehq/airbyte/pull/58008) | Update dependencies |
| 0.0.19 | 2025-04-05 | [57413](https://github.com/airbytehq/airbyte/pull/57413) | Update dependencies |
| 0.0.18 | 2025-03-29 | [56896](https://github.com/airbytehq/airbyte/pull/56896) | Update dependencies |
| 0.0.17 | 2025-03-22 | [56248](https://github.com/airbytehq/airbyte/pull/56248) | Update dependencies |
| 0.0.16 | 2025-03-08 | [55632](https://github.com/airbytehq/airbyte/pull/55632) | Update dependencies |
| 0.0.15 | 2025-03-01 | [55079](https://github.com/airbytehq/airbyte/pull/55079) | Update dependencies |
| 0.0.14 | 2025-02-22 | [54524](https://github.com/airbytehq/airbyte/pull/54524) | Update dependencies |
| 0.0.13 | 2025-02-15 | [54072](https://github.com/airbytehq/airbyte/pull/54072) | Update dependencies |
| 0.0.12 | 2025-02-08 | [53585](https://github.com/airbytehq/airbyte/pull/53585) | Update dependencies |
| 0.0.11 | 2025-02-01 | [53110](https://github.com/airbytehq/airbyte/pull/53110) | Update dependencies |
| 0.0.10 | 2025-01-25 | [52393](https://github.com/airbytehq/airbyte/pull/52393) | Update dependencies |
| 0.0.9 | 2025-01-18 | [51998](https://github.com/airbytehq/airbyte/pull/51998) | Update dependencies |
| 0.0.8 | 2025-01-11 | [51451](https://github.com/airbytehq/airbyte/pull/51451) | Update dependencies |
| 0.0.7 | 2024-12-28 | [50759](https://github.com/airbytehq/airbyte/pull/50759) | Update dependencies |
| 0.0.6 | 2024-12-21 | [50353](https://github.com/airbytehq/airbyte/pull/50353) | Update dependencies |
| 0.0.5 | 2024-12-14 | [49788](https://github.com/airbytehq/airbyte/pull/49788) | Update dependencies |
| 0.0.4 | 2024-12-12 | [49440](https://github.com/airbytehq/airbyte/pull/49440) | Update dependencies |
| 0.0.3 | 2024-12-11 | [49120](https://github.com/airbytehq/airbyte/pull/49120) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.2 | 2024-11-04 | [47658](https://github.com/airbytehq/airbyte/pull/47658) | Update dependencies |
| 0.0.1 | 2024-09-05 | [45176](https://github.com/airbytehq/airbyte/pull/45176) | Initial release by [@btkcodedev](https://github.com/btkcodedev) via Connector Builder |

</details>
