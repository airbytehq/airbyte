# Illumina Basespace
Connector for the Basespace v1 API. This can be used to extract data on projects, runs, samples and app sessions.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `access_token` | `string` | Access Token. BaseSpace access token. Instructions for obtaining your access token can be found in the BaseSpace Developer Documentation. |  |
| `domain` | `string` | Domain. Domain name of the BaseSpace instance your access token was issued for, without the `api.` prefix (e.g. `basespace.illumina.com` for the US instance, `euw2.sh.basespace.illumina.com` for EU West 2). Requests are sent to `https://api.<domain>/v1pre3`. |  |
| `user` | `string` | User. Providing a user ID restricts the returned data to what that user can access. If you use the default (&#39;current&#39;), all data accessible to the user associated with the API key will be shown. | current |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| projects | Id | DefaultPaginator | ✅ |  ❌  |
| runs | Id | DefaultPaginator | ✅ |  ❌  |
| samples | Id | DefaultPaginator | ✅ |  ❌  |
| sample_files | Id | DefaultPaginator | ✅ |  ❌  |
| run_files | Id | DefaultPaginator | ✅ |  ❌  |
| appsessions | Id | DefaultPaginator | ✅ |  ❌  |
| appresults | Id | DefaultPaginator | ✅ |  ❌  |
| appresults_files | Id | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
|---------|------|--------------|---------|
| 0.0.77 | 2026-12-08 | [94305](https://github.com/airbytehq/airbyte/pull/94305) | Validate `domain` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.76 | 2026-11-17 | [93223](https://github.com/airbytehq/airbyte/pull/93223) | Update dependencies |
| 0.0.75 | 2026-11-10 | [91569](https://github.com/airbytehq/airbyte/pull/91569) | Update dependencies |
| 0.0.74 | 2026-11-03 | [90623](https://github.com/airbytehq/airbyte/pull/90623) | Update dependencies |
| 0.0.73 | 2026-10-27 | [89944](https://github.com/airbytehq/airbyte/pull/89944) | Update dependencies |
| 0.0.72 | 2026-10-20 | [89261](https://github.com/airbytehq/airbyte/pull/89261) | Update dependencies |
| 0.0.71 | 2026-10-13 | [88661](https://github.com/airbytehq/airbyte/pull/88661) | Update dependencies |
| 0.0.70 | 2026-10-07 | [88307](https://github.com/airbytehq/airbyte/pull/88307) | Use the configured `domain` (region) and `user` in requests instead of hard-coding the EU West 2 host; paginate `appresults_files`; cap file-stream page size at the API maximum (1000) |
| 0.0.69 | 2026-10-06 | [87890](https://github.com/airbytehq/airbyte/pull/87890) | Update dependencies |
| 0.0.68 | 2026-09-29 | [87226](https://github.com/airbytehq/airbyte/pull/87226) | Update dependencies |
| 0.0.67 | 2026-09-22 | [86660](https://github.com/airbytehq/airbyte/pull/86660) | Update dependencies |
| 0.0.66 | 2026-09-15 | [86098](https://github.com/airbytehq/airbyte/pull/86098) | Update dependencies |
| 0.0.65 | 2026-09-08 | [85508](https://github.com/airbytehq/airbyte/pull/85508) | Update dependencies |
| 0.0.64 | 2026-08-18 | [84640](https://github.com/airbytehq/airbyte/pull/84640) | Update dependencies |
| 0.0.63 | 2026-08-11 | [83982](https://github.com/airbytehq/airbyte/pull/83982) | Update dependencies |
| 0.0.62 | 2026-08-04 | [83486](https://github.com/airbytehq/airbyte/pull/83486) | Update dependencies |
| 0.0.61 | 2026-07-28 | [82947](https://github.com/airbytehq/airbyte/pull/82947) | Update dependencies |
| 0.0.60 | 2026-07-21 | [82446](https://github.com/airbytehq/airbyte/pull/82446) | Update dependencies |
| 0.0.59 | 2026-07-14 | [81859](https://github.com/airbytehq/airbyte/pull/81859) | Update dependencies |
| 0.0.58 | 2026-06-30 | [81122](https://github.com/airbytehq/airbyte/pull/81122) | Update dependencies |
| 0.0.57 | 2026-06-23 | [80524](https://github.com/airbytehq/airbyte/pull/80524) | Update dependencies |
| 0.0.56 | 2026-06-16 | [79897](https://github.com/airbytehq/airbyte/pull/79897) | Update dependencies |
| 0.0.55 | 2026-06-09 | [79378](https://github.com/airbytehq/airbyte/pull/79378) | Update dependencies |
| 0.0.54 | 2026-06-02 | [78750](https://github.com/airbytehq/airbyte/pull/78750) | Update dependencies |
| 0.0.53 | 2026-04-28 | [77321](https://github.com/airbytehq/airbyte/pull/77321) | Update dependencies |
| 0.0.52 | 2026-04-21 | [76651](https://github.com/airbytehq/airbyte/pull/76651) | Update dependencies |
| 0.0.51 | 2026-03-31 | [75655](https://github.com/airbytehq/airbyte/pull/75655) | Update dependencies |
| 0.0.50 | 2026-03-17 | [75083](https://github.com/airbytehq/airbyte/pull/75083) | Update dependencies |
| 0.0.49 | 2026-02-24 | [73895](https://github.com/airbytehq/airbyte/pull/73895) | Update dependencies |
| 0.0.48 | 2026-02-17 | [73489](https://github.com/airbytehq/airbyte/pull/73489) | Update dependencies |
| 0.0.47 | 2026-02-10 | [73043](https://github.com/airbytehq/airbyte/pull/73043) | Update dependencies |
| 0.0.46 | 2026-01-20 | [71983](https://github.com/airbytehq/airbyte/pull/71983) | Update dependencies |
| 0.0.45 | 2026-01-14 | [71402](https://github.com/airbytehq/airbyte/pull/71402) | Update dependencies |
| 0.0.44 | 2025-12-18 | [70498](https://github.com/airbytehq/airbyte/pull/70498) | Update dependencies |
| 0.0.43 | 2025-11-25 | [70154](https://github.com/airbytehq/airbyte/pull/70154) | Update dependencies |
| 0.0.42 | 2025-11-18 | [69543](https://github.com/airbytehq/airbyte/pull/69543) | Update dependencies |
| 0.0.41 | 2025-10-29 | [68803](https://github.com/airbytehq/airbyte/pull/68803) | Update dependencies |
| 0.0.40 | 2025-10-21 | [68509](https://github.com/airbytehq/airbyte/pull/68509) | Update dependencies |
| 0.0.39 | 2025-10-14 | [67894](https://github.com/airbytehq/airbyte/pull/67894) | Update dependencies |
| 0.0.38 | 2025-10-07 | [67403](https://github.com/airbytehq/airbyte/pull/67403) | Update dependencies |
| 0.0.37 | 2025-09-30 | [66401](https://github.com/airbytehq/airbyte/pull/66401) | Update dependencies |
| 0.0.36 | 2025-09-09 | [66106](https://github.com/airbytehq/airbyte/pull/66106) | Update dependencies |
| 0.0.35 | 2025-08-23 | [65356](https://github.com/airbytehq/airbyte/pull/65356) | Update dependencies |
| 0.0.34 | 2025-08-09 | [64639](https://github.com/airbytehq/airbyte/pull/64639) | Update dependencies |
| 0.0.33 | 2025-08-02 | [64227](https://github.com/airbytehq/airbyte/pull/64227) | Update dependencies |
| 0.0.32 | 2025-07-26 | [63838](https://github.com/airbytehq/airbyte/pull/63838) | Update dependencies |
| 0.0.31 | 2025-07-19 | [63498](https://github.com/airbytehq/airbyte/pull/63498) | Update dependencies |
| 0.0.30 | 2025-07-12 | [63144](https://github.com/airbytehq/airbyte/pull/63144) | Update dependencies |
| 0.0.29 | 2025-07-05 | [62643](https://github.com/airbytehq/airbyte/pull/62643) | Update dependencies |
| 0.0.28 | 2025-06-28 | [62160](https://github.com/airbytehq/airbyte/pull/62160) | Update dependencies |
| 0.0.27 | 2025-06-21 | [61852](https://github.com/airbytehq/airbyte/pull/61852) | Update dependencies |
| 0.0.26 | 2025-06-14 | [61124](https://github.com/airbytehq/airbyte/pull/61124) | Update dependencies |
| 0.0.25 | 2025-05-24 | [60629](https://github.com/airbytehq/airbyte/pull/60629) | Update dependencies |
| 0.0.24 | 2025-05-10 | [59849](https://github.com/airbytehq/airbyte/pull/59849) | Update dependencies |
| 0.0.23 | 2025-05-03 | [59266](https://github.com/airbytehq/airbyte/pull/59266) | Update dependencies |
| 0.0.22 | 2025-04-26 | [58814](https://github.com/airbytehq/airbyte/pull/58814) | Update dependencies |
| 0.0.21 | 2025-04-19 | [58185](https://github.com/airbytehq/airbyte/pull/58185) | Update dependencies |
| 0.0.20 | 2025-04-12 | [57713](https://github.com/airbytehq/airbyte/pull/57713) | Update dependencies |
| 0.0.19 | 2025-04-05 | [57074](https://github.com/airbytehq/airbyte/pull/57074) | Update dependencies |
| 0.0.18 | 2025-03-29 | [56662](https://github.com/airbytehq/airbyte/pull/56662) | Update dependencies |
| 0.0.17 | 2025-03-22 | [56057](https://github.com/airbytehq/airbyte/pull/56057) | Update dependencies |
| 0.0.16 | 2025-03-08 | [55448](https://github.com/airbytehq/airbyte/pull/55448) | Update dependencies |
| 0.0.15 | 2025-03-01 | [54758](https://github.com/airbytehq/airbyte/pull/54758) | Update dependencies |
| 0.0.14 | 2025-02-22 | [54298](https://github.com/airbytehq/airbyte/pull/54298) | Update dependencies |
| 0.0.13 | 2025-02-15 | [53797](https://github.com/airbytehq/airbyte/pull/53797) | Update dependencies |
| 0.0.12 | 2025-02-08 | [53301](https://github.com/airbytehq/airbyte/pull/53301) | Update dependencies |
| 0.0.11 | 2025-02-01 | [52777](https://github.com/airbytehq/airbyte/pull/52777) | Update dependencies |
| 0.0.10 | 2025-01-25 | [52251](https://github.com/airbytehq/airbyte/pull/52251) | Update dependencies |
| 0.0.9 | 2025-01-18 | [51797](https://github.com/airbytehq/airbyte/pull/51797) | Update dependencies |
| 0.0.8 | 2025-01-11 | [51207](https://github.com/airbytehq/airbyte/pull/51207) | Update dependencies |
| 0.0.7 | 2024-12-28 | [50142](https://github.com/airbytehq/airbyte/pull/50142) | Update dependencies |
| 0.0.6 | 2024-12-14 | [49623](https://github.com/airbytehq/airbyte/pull/49623) | Update dependencies |
| 0.0.5 | 2024-12-12 | [49263](https://github.com/airbytehq/airbyte/pull/49263) | Update dependencies |
| 0.0.4 | 2024-11-04 | [48276](https://github.com/airbytehq/airbyte/pull/48276) | Update dependencies |
| 0.0.3 | 2024-10-29 | [47907](https://github.com/airbytehq/airbyte/pull/47907) | Update dependencies |
| 0.0.2 | 2024-10-28 | [47609](https://github.com/airbytehq/airbyte/pull/47609) | Update dependencies |
| 0.0.1 | 2024-09-23 | | Initial release by [@FilipeJesus](https://github.com/FilipeJesus) via Connector Builder |

</details>
