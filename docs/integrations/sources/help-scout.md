# Help Scout
Connector for Help Scout Inbox API 2.0: https://developer.helpscout.com/mailbox-api/
Auth Overview: https://developer.helpscout.com/mailbox-api/overview/authentication/

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `client_id` | `string` | Application ID.  |  |
| `client_secret` | `string` | Application Secret.  |  |
| `start_date` | `string` | Start date.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| conversations | id | DefaultPaginator | ✅ |  ✅  |
| conversation_threads | id | DefaultPaginator | ✅ |  ✅  |
| customers | id | DefaultPaginator | ✅ |  ✅  |
| inboxes | id | DefaultPaginator | ✅ |  ❌  |
| inbox_custom_fields | id | DefaultPaginator | ✅ |  ❌  |
| inbox_folders | id | DefaultPaginator | ✅ |  ❌  |
| users | id | DefaultPaginator | ✅ |  ❌  |
| workflows | id | DefaultPaginator | ✅ |  ❌  |
| tags | id | DefaultPaginator | ✅ |  ❌  |
| teams | id | DefaultPaginator | ✅ |  ❌  |
| team_members | id | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request                                         | Subject        |
|------------------|-------------------|------------------------------------------------------|----------------|
| 0.0.63 | 2026-12-11 | [94413](https://github.com/airbytehq/airbyte/pull/94413) | Migrated the customers stream to the Help Scout List Customers v3 endpoint ahead of the v2 removal |
| 0.0.62 | 2026-11-17 | [93239](https://github.com/airbytehq/airbyte/pull/93239) | Update dependencies |
| 0.0.61 | 2026-11-10 | [91552](https://github.com/airbytehq/airbyte/pull/91552) | Update dependencies |
| 0.0.60 | 2026-11-03 | [90615](https://github.com/airbytehq/airbyte/pull/90615) | Update dependencies |
| 0.0.59 | 2026-10-27 | [89926](https://github.com/airbytehq/airbyte/pull/89926) | Update dependencies |
| 0.0.58 | 2026-10-20 | [89283](https://github.com/airbytehq/airbyte/pull/89283) | Update dependencies |
| 0.0.57 | 2026-10-13 | [88647](https://github.com/airbytehq/airbyte/pull/88647) | Update dependencies |
| 0.0.56 | 2026-10-06 | [87909](https://github.com/airbytehq/airbyte/pull/87909) | Update dependencies |
| 0.0.55 | 2026-09-29 | [87231](https://github.com/airbytehq/airbyte/pull/87231) | Update dependencies |
| 0.0.54 | 2026-09-22 | [86669](https://github.com/airbytehq/airbyte/pull/86669) | Update dependencies |
| 0.0.53 | 2026-09-15 | [86077](https://github.com/airbytehq/airbyte/pull/86077) | Update dependencies |
| 0.0.52 | 2026-09-08 | [85515](https://github.com/airbytehq/airbyte/pull/85515) | Update dependencies |
| 0.0.51 | 2026-08-18 | [84642](https://github.com/airbytehq/airbyte/pull/84642) | Update dependencies |
| 0.0.50 | 2026-08-11 | [83981](https://github.com/airbytehq/airbyte/pull/83981) | Update dependencies |
| 0.0.49 | 2026-08-04 | [83505](https://github.com/airbytehq/airbyte/pull/83505) | Update dependencies |
| 0.0.48 | 2026-07-28 | [82462](https://github.com/airbytehq/airbyte/pull/82462) | Update dependencies |
| 0.0.47 | 2026-07-14 | [81867](https://github.com/airbytehq/airbyte/pull/81867) | Update dependencies |
| 0.0.46 | 2026-06-30 | [80494](https://github.com/airbytehq/airbyte/pull/80494) | Update dependencies |
| 0.0.45 | 2026-06-16 | [79901](https://github.com/airbytehq/airbyte/pull/79901) | Update dependencies |
| 0.0.44 | 2026-06-09 | [79350](https://github.com/airbytehq/airbyte/pull/79350) | Update dependencies |
| 0.0.43 | 2026-06-02 | [78767](https://github.com/airbytehq/airbyte/pull/78767) | Update dependencies |
| 0.0.42 | 2026-04-28 | [77284](https://github.com/airbytehq/airbyte/pull/77284) | Update dependencies |
| 0.0.41 | 2026-04-21 | [76635](https://github.com/airbytehq/airbyte/pull/76635) | Update dependencies |
| 0.0.40 | 2026-03-31 | [75736](https://github.com/airbytehq/airbyte/pull/75736) | Update dependencies |
| 0.0.39 | 2026-03-24 | [74927](https://github.com/airbytehq/airbyte/pull/74927) | Update dependencies |
| 0.0.38 | 2026-03-10 | [74681](https://github.com/airbytehq/airbyte/pull/74681) | Update dependencies |
| 0.0.37 | 2026-02-24 | [73934](https://github.com/airbytehq/airbyte/pull/73934) | Update dependencies |
| 0.0.36 | 2026-01-20 | [71899](https://github.com/airbytehq/airbyte/pull/71899) | Update dependencies |
| 0.0.35 | 2026-01-14 | [71694](https://github.com/airbytehq/airbyte/pull/71694) | Update dependencies |
| 0.0.34 | 2025-12-18 | [70489](https://github.com/airbytehq/airbyte/pull/70489) | Update dependencies |
| 0.0.33 | 2025-11-25 | [70020](https://github.com/airbytehq/airbyte/pull/70020) | Update dependencies |
| 0.0.32 | 2025-11-18 | [69407](https://github.com/airbytehq/airbyte/pull/69407) | Update dependencies |
| 0.0.31 | 2025-10-29 | [68833](https://github.com/airbytehq/airbyte/pull/68833) | Update dependencies |
| 0.0.30 | 2025-10-21 | [68275](https://github.com/airbytehq/airbyte/pull/68275) | Update dependencies |
| 0.0.29 | 2025-10-14 | [67864](https://github.com/airbytehq/airbyte/pull/67864) | Update dependencies |
| 0.0.28 | 2025-10-07 | [67411](https://github.com/airbytehq/airbyte/pull/67411) | Update dependencies |
| 0.0.27 | 2025-09-30 | [66405](https://github.com/airbytehq/airbyte/pull/66405) | Update dependencies |
| 0.0.26 | 2025-09-09 | [66051](https://github.com/airbytehq/airbyte/pull/66051) | Update dependencies |
| 0.0.25 | 2025-08-23 | [65325](https://github.com/airbytehq/airbyte/pull/65325) | Update dependencies |
| 0.0.24 | 2025-08-09 | [64638](https://github.com/airbytehq/airbyte/pull/64638) | Update dependencies |
| 0.0.23 | 2025-08-02 | [64208](https://github.com/airbytehq/airbyte/pull/64208) | Update dependencies |
| 0.0.22 | 2025-07-19 | [63507](https://github.com/airbytehq/airbyte/pull/63507) | Update dependencies |
| 0.0.21 | 2025-07-12 | [63130](https://github.com/airbytehq/airbyte/pull/63130) | Update dependencies |
| 0.0.20 | 2025-07-05 | [62629](https://github.com/airbytehq/airbyte/pull/62629) | Update dependencies |
| 0.0.19 | 2025-06-28 | [62176](https://github.com/airbytehq/airbyte/pull/62176) | Update dependencies |
| 0.0.18 | 2025-06-21 | [61785](https://github.com/airbytehq/airbyte/pull/61785) | Update dependencies |
| 0.0.17 | 2025-06-14 | [61112](https://github.com/airbytehq/airbyte/pull/61112) | Update dependencies |
| 0.0.16 | 2025-05-24 | [60715](https://github.com/airbytehq/airbyte/pull/60715) | Update dependencies |
| 0.0.15 | 2025-05-10 | [59823](https://github.com/airbytehq/airbyte/pull/59823) | Update dependencies |
| 0.0.14 | 2025-05-03 | [59228](https://github.com/airbytehq/airbyte/pull/59228) | Update dependencies |
| 0.0.13 | 2025-04-26 | [58797](https://github.com/airbytehq/airbyte/pull/58797) | Update dependencies |
| 0.0.12 | 2025-04-19 | [58214](https://github.com/airbytehq/airbyte/pull/58214) | Update dependencies |
| 0.0.11 | 2025-04-12 | [57681](https://github.com/airbytehq/airbyte/pull/57681) | Update dependencies |
| 0.0.10 | 2025-04-05 | [57031](https://github.com/airbytehq/airbyte/pull/57031) | Update dependencies |
| 0.0.9 | 2025-03-29 | [56669](https://github.com/airbytehq/airbyte/pull/56669) | Update dependencies |
| 0.0.8 | 2025-03-22 | [56000](https://github.com/airbytehq/airbyte/pull/56000) | Update dependencies |
| 0.0.7 | 2025-03-08 | [55474](https://github.com/airbytehq/airbyte/pull/55474) | Update dependencies |
| 0.0.6 | 2025-03-01 | [54798](https://github.com/airbytehq/airbyte/pull/54798) | Update dependencies |
| 0.0.5 | 2025-02-22 | [54330](https://github.com/airbytehq/airbyte/pull/54330) | Update dependencies |
| 0.0.4 | 2025-02-15 | [53833](https://github.com/airbytehq/airbyte/pull/53833) | Update dependencies |
| 0.0.3 | 2025-02-08 | [53281](https://github.com/airbytehq/airbyte/pull/53281) | Update dependencies |
| 0.0.2 | 2025-02-01 | [52784](https://github.com/airbytehq/airbyte/pull/52784) | Update dependencies |
| 0.0.1 | 2025-01-28 | [52614](https://github.com/airbytehq/airbyte/pull/52614) | Initial release by [@pabloescoder](https://github.com/pabloescoder) via Connector Builder |

</details>
