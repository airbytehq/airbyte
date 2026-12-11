# Rocketlane
Rocketlane connector  enables seamless data integration by syncing project, task, and user data from Rocketlane into various data warehouses or analytics platforms. It ensures real-time access to operational insights, enhancing project visibility and performance tracking across tools.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key. API key to use. Generate it from the API section in Settings of your Rocketlane account. |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| tasks | taskId | DefaultPaginator | ✅ |  ❌  |
| users | userId | DefaultPaginator | ✅ |  ❌  |
| projects | projectId | DefaultPaginator | ✅ |  ❌  |
| fields | fieldId | DefaultPaginator | ✅ |  ❌  |
| time-offs | timeOffId | DefaultPaginator | ✅ |  ❌  |
| spaces | spaceId | DefaultPaginator | ✅ |  ❌  |
| phases | phaseId | DefaultPaginator | ✅ |  ❌  |
| time-entries | timeEntryId | DefaultPaginator | ✅ |  ❌  |
| space-documents | spaceDocumentId | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.1.0 | 2026-12-01 | [94110](https://github.com/airbytehq/airbyte/pull/94110) | Request and declare the fields the API returns only with `includeAllFields`, e.g. `projects.budgetedHours` and `projects.trackedHours` |
| 0.0.72 | 2026-11-17 | [93339](https://github.com/airbytehq/airbyte/pull/93339) | Update dependencies |
| 0.0.71 | 2026-11-10 | [91705](https://github.com/airbytehq/airbyte/pull/91705) | Update dependencies |
| 0.0.70 | 2026-11-03 | [90051](https://github.com/airbytehq/airbyte/pull/90051) | Update dependencies |
| 0.0.69 | 2026-10-20 | [89376](https://github.com/airbytehq/airbyte/pull/89376) | Update dependencies |
| 0.0.68 | 2026-10-13 | [88797](https://github.com/airbytehq/airbyte/pull/88797) | Update dependencies |
| 0.0.67 | 2026-10-06 | [88002](https://github.com/airbytehq/airbyte/pull/88002) | Update dependencies |
| 0.0.66 | 2026-09-29 | [87354](https://github.com/airbytehq/airbyte/pull/87354) | Update dependencies |
| 0.0.65 | 2026-09-22 | [86815](https://github.com/airbytehq/airbyte/pull/86815) | Update dependencies |
| 0.0.64 | 2026-09-15 | [86203](https://github.com/airbytehq/airbyte/pull/86203) | Update dependencies |
| 0.0.63 | 2026-09-08 | [85643](https://github.com/airbytehq/airbyte/pull/85643) | Update dependencies |
| 0.0.62 | 2026-08-18 | [84726](https://github.com/airbytehq/airbyte/pull/84726) | Update dependencies |
| 0.0.61 | 2026-08-11 | [84103](https://github.com/airbytehq/airbyte/pull/84103) | Update dependencies |
| 0.0.60 | 2026-08-04 | [83594](https://github.com/airbytehq/airbyte/pull/83594) | Update dependencies |
| 0.0.59 | 2026-07-28 | [83071](https://github.com/airbytehq/airbyte/pull/83071) | Update dependencies |
| 0.0.58 | 2026-07-21 | [82585](https://github.com/airbytehq/airbyte/pull/82585) | Update dependencies |
| 0.0.57 | 2026-07-14 | [81977](https://github.com/airbytehq/airbyte/pull/81977) | Update dependencies |
| 0.0.56 | 2026-06-30 | [81240](https://github.com/airbytehq/airbyte/pull/81240) | Update dependencies |
| 0.0.55 | 2026-06-23 | [80633](https://github.com/airbytehq/airbyte/pull/80633) | Update dependencies |
| 0.0.54 | 2026-06-16 | [80029](https://github.com/airbytehq/airbyte/pull/80029) | Update dependencies |
| 0.0.53 | 2026-06-09 | [79475](https://github.com/airbytehq/airbyte/pull/79475) | Update dependencies |
| 0.0.52 | 2026-06-02 | [78976](https://github.com/airbytehq/airbyte/pull/78976) | Update dependencies |
| 0.0.51 | 2026-04-28 | [77438](https://github.com/airbytehq/airbyte/pull/77438) | Update dependencies |
| 0.0.50 | 2026-04-21 | [76736](https://github.com/airbytehq/airbyte/pull/76736) | Update dependencies |
| 0.0.49 | 2026-03-31 | [75823](https://github.com/airbytehq/airbyte/pull/75823) | Update dependencies |
| 0.0.48 | 2026-03-24 | [75342](https://github.com/airbytehq/airbyte/pull/75342) | Update dependencies |
| 0.0.47 | 2026-03-10 | [74694](https://github.com/airbytehq/airbyte/pull/74694) | Update dependencies |
| 0.0.46 | 2026-02-24 | [73479](https://github.com/airbytehq/airbyte/pull/73479) | Update dependencies |
| 0.0.45 | 2026-02-10 | [73183](https://github.com/airbytehq/airbyte/pull/73183) | Update dependencies |
| 0.0.44 | 2026-02-03 | [72568](https://github.com/airbytehq/airbyte/pull/72568) | Update dependencies |
| 0.0.43 | 2026-01-20 | [72129](https://github.com/airbytehq/airbyte/pull/72129) | Update dependencies |
| 0.0.42 | 2026-01-14 | [71538](https://github.com/airbytehq/airbyte/pull/71538) | Update dependencies |
| 0.0.41 | 2025-12-18 | [70755](https://github.com/airbytehq/airbyte/pull/70755) | Update dependencies |
| 0.0.40 | 2025-11-25 | [69984](https://github.com/airbytehq/airbyte/pull/69984) | Update dependencies |
| 0.0.39 | 2025-11-18 | [69683](https://github.com/airbytehq/airbyte/pull/69683) | Update dependencies |
| 0.0.38 | 2025-10-29 | [68916](https://github.com/airbytehq/airbyte/pull/68916) | Update dependencies |
| 0.0.37 | 2025-10-21 | [68471](https://github.com/airbytehq/airbyte/pull/68471) | Update dependencies |
| 0.0.36 | 2025-10-14 | [67948](https://github.com/airbytehq/airbyte/pull/67948) | Update dependencies |
| 0.0.35 | 2025-10-07 | [67220](https://github.com/airbytehq/airbyte/pull/67220) | Update dependencies |
| 0.0.34 | 2025-09-30 | [66870](https://github.com/airbytehq/airbyte/pull/66870) | Update dependencies |
| 0.0.33 | 2025-09-24 | [66638](https://github.com/airbytehq/airbyte/pull/66638) | Update dependencies |
| 0.0.32 | 2025-09-09 | [66129](https://github.com/airbytehq/airbyte/pull/66129) | Update dependencies |
| 0.0.31 | 2025-08-24 | [65400](https://github.com/airbytehq/airbyte/pull/65400) | Update dependencies |
| 0.0.30 | 2025-08-10 | [64835](https://github.com/airbytehq/airbyte/pull/64835) | Update dependencies |
| 0.0.29 | 2025-08-02 | [64451](https://github.com/airbytehq/airbyte/pull/64451) | Update dependencies |
| 0.0.28 | 2025-07-26 | [63983](https://github.com/airbytehq/airbyte/pull/63983) | Update dependencies |
| 0.0.27 | 2025-07-19 | [63619](https://github.com/airbytehq/airbyte/pull/63619) | Update dependencies |
| 0.0.26 | 2025-07-12 | [63043](https://github.com/airbytehq/airbyte/pull/63043) | Update dependencies |
| 0.0.25 | 2025-06-28 | [62284](https://github.com/airbytehq/airbyte/pull/62284) | Update dependencies |
| 0.0.24 | 2025-06-21 | [61817](https://github.com/airbytehq/airbyte/pull/61817) | Update dependencies |
| 0.0.23 | 2025-06-14 | [61313](https://github.com/airbytehq/airbyte/pull/61313) | Update dependencies |
| 0.0.22 | 2025-05-24 | [60526](https://github.com/airbytehq/airbyte/pull/60526) | Update dependencies |
| 0.0.21 | 2025-05-11 | [60210](https://github.com/airbytehq/airbyte/pull/60210) | Update dependencies |
| 0.0.20 | 2025-05-04 | [59587](https://github.com/airbytehq/airbyte/pull/59587) | Update dependencies |
| 0.0.19 | 2025-04-27 | [59017](https://github.com/airbytehq/airbyte/pull/59017) | Update dependencies |
| 0.0.18 | 2025-04-19 | [58445](https://github.com/airbytehq/airbyte/pull/58445) | Update dependencies |
| 0.0.17 | 2025-04-12 | [58009](https://github.com/airbytehq/airbyte/pull/58009) | Update dependencies |
| 0.0.16 | 2025-04-05 | [57344](https://github.com/airbytehq/airbyte/pull/57344) | Update dependencies |
| 0.0.15 | 2025-03-29 | [56763](https://github.com/airbytehq/airbyte/pull/56763) | Update dependencies |
| 0.0.14 | 2025-03-22 | [56192](https://github.com/airbytehq/airbyte/pull/56192) | Update dependencies |
| 0.0.13 | 2025-03-08 | [55059](https://github.com/airbytehq/airbyte/pull/55059) | Update dependencies |
| 0.0.12 | 2025-02-23 | [54599](https://github.com/airbytehq/airbyte/pull/54599) | Update dependencies |
| 0.0.11 | 2025-02-15 | [53980](https://github.com/airbytehq/airbyte/pull/53980) | Update dependencies |
| 0.0.10 | 2025-02-08 | [53470](https://github.com/airbytehq/airbyte/pull/53470) | Update dependencies |
| 0.0.9 | 2025-02-01 | [52964](https://github.com/airbytehq/airbyte/pull/52964) | Update dependencies |
| 0.0.8 | 2025-01-25 | [52506](https://github.com/airbytehq/airbyte/pull/52506) | Update dependencies |
| 0.0.7 | 2025-01-18 | [51908](https://github.com/airbytehq/airbyte/pull/51908) | Update dependencies |
| 0.0.6 | 2025-01-11 | [51330](https://github.com/airbytehq/airbyte/pull/51330) | Update dependencies |
| 0.0.5 | 2024-12-28 | [50688](https://github.com/airbytehq/airbyte/pull/50688) | Update dependencies |
| 0.0.4 | 2024-12-21 | [50227](https://github.com/airbytehq/airbyte/pull/50227) | Update dependencies |
| 0.0.3 | 2024-12-14 | [49673](https://github.com/airbytehq/airbyte/pull/49673) | Update dependencies |
| 0.0.2 | 2024-12-12 | [49068](https://github.com/airbytehq/airbyte/pull/49068) | Update dependencies |
| 0.0.1 | 2024-11-08 | | Initial release by [@bishalbera](https://github.com/bishalbera) via Connector Builder |

</details>
