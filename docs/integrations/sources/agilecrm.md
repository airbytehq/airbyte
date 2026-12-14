# AgileCRM
The [Agile CRM](https://agilecrm.com/) Airbyte Connector allows you to sync and transfer data seamlessly from Agile CRM into your preferred data warehouse or analytics tool. With this connector, you can automate data extraction for various Agile CRM entities, such as contacts, companies, deals, and tasks, enabling easy integration and analysis of your CRM data in real-time. Ideal for businesses looking to streamline data workflows and enhance data accessibility.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `email` | `string` | Email Address. Your Agile CRM account email address. This is used as the username for authentication. |  |
| `domain` | `string` | Domain. The specific subdomain for your Agile CRM account |  |
| `api_key` | `string` | API Key. API key to use. Find it at Admin Settings -&gt; API &amp; Analytics -&gt; API Key in your Agile CRM account. |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| contacts | id | DefaultPaginator | ✅ |  ❌  |
| companies | id | DefaultPaginator | ✅ |  ❌  |
| deals | id | DefaultPaginator | ✅ |  ❌  |
| notes | id | No pagination | ✅ |  ❌  |
| tasks | id | No pagination | ✅ |  ❌  |
| milestone | id | No pagination | ✅ |  ❌  |
| campaigns | id | DefaultPaginator | ✅ |  ❌  |
| documents | id | No pagination | ✅ |  ❌  |
| ticket_filters | id | No pagination | ✅ |  ❌  |
| tickets |  | No pagination | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.62 | 2026-12-08 | [94276](https://github.com/airbytehq/airbyte/pull/94276) | Validate `domain` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.61 | 2026-11-17 | [93072](https://github.com/airbytehq/airbyte/pull/93072) | Update dependencies |
| 0.0.60 | 2026-11-10 | [91347](https://github.com/airbytehq/airbyte/pull/91347) | Update dependencies |
| 0.0.59 | 2026-11-03 | [90452](https://github.com/airbytehq/airbyte/pull/90452) | Update dependencies |
| 0.0.58 | 2026-10-27 | [89784](https://github.com/airbytehq/airbyte/pull/89784) | Update dependencies |
| 0.0.57 | 2026-10-20 | [89100](https://github.com/airbytehq/airbyte/pull/89100) | Update dependencies |
| 0.0.56 | 2026-10-13 | [88537](https://github.com/airbytehq/airbyte/pull/88537) | Update dependencies |
| 0.0.55 | 2026-10-06 | [87741](https://github.com/airbytehq/airbyte/pull/87741) | Update dependencies |
| 0.0.54 | 2026-09-29 | [87065](https://github.com/airbytehq/airbyte/pull/87065) | Update dependencies |
| 0.0.53 | 2026-09-22 | [86509](https://github.com/airbytehq/airbyte/pull/86509) | Update dependencies |
| 0.0.52 | 2026-09-15 | [85949](https://github.com/airbytehq/airbyte/pull/85949) | Update dependencies |
| 0.0.51 | 2026-09-08 | [85389](https://github.com/airbytehq/airbyte/pull/85389) | Update dependencies |
| 0.0.50 | 2026-08-18 | [84491](https://github.com/airbytehq/airbyte/pull/84491) | Update dependencies |
| 0.0.49 | 2026-08-11 | [83820](https://github.com/airbytehq/airbyte/pull/83820) | Update dependencies |
| 0.0.48 | 2026-08-04 | [83352](https://github.com/airbytehq/airbyte/pull/83352) | Update dependencies |
| 0.0.47 | 2026-07-28 | [82813](https://github.com/airbytehq/airbyte/pull/82813) | Update dependencies |
| 0.0.46 | 2026-07-21 | [82304](https://github.com/airbytehq/airbyte/pull/82304) | Update dependencies |
| 0.0.45 | 2026-07-14 | [81735](https://github.com/airbytehq/airbyte/pull/81735) | Update dependencies |
| 0.0.44 | 2026-06-30 | [80953](https://github.com/airbytehq/airbyte/pull/80953) | Update dependencies |
| 0.0.43 | 2026-06-23 | [80371](https://github.com/airbytehq/airbyte/pull/80371) | Update dependencies |
| 0.0.42 | 2026-06-16 | [79757](https://github.com/airbytehq/airbyte/pull/79757) | Update dependencies |
| 0.0.41 | 2026-06-09 | [79214](https://github.com/airbytehq/airbyte/pull/79214) | Update dependencies |
| 0.0.40 | 2026-06-02 | [78582](https://github.com/airbytehq/airbyte/pull/78582) | Update dependencies |
| 0.0.39 | 2026-04-28 | [77191](https://github.com/airbytehq/airbyte/pull/77191) | Update dependencies |
| 0.0.38 | 2026-04-21 | [76493](https://github.com/airbytehq/airbyte/pull/76493) | Update dependencies |
| 0.0.37 | 2026-03-17 | [74965](https://github.com/airbytehq/airbyte/pull/74965) | Update dependencies |
| 0.0.36 | 2026-03-10 | [74554](https://github.com/airbytehq/airbyte/pull/74554) | Update dependencies |
| 0.0.35 | 2026-02-17 | [73388](https://github.com/airbytehq/airbyte/pull/73388) | Update dependencies |
| 0.0.34 | 2026-02-10 | [73009](https://github.com/airbytehq/airbyte/pull/73009) | Update dependencies |
| 0.0.33 | 2026-02-03 | [72629](https://github.com/airbytehq/airbyte/pull/72629) | Update dependencies |
| 0.0.32 | 2026-01-20 | [71993](https://github.com/airbytehq/airbyte/pull/71993) | Update dependencies |
| 0.0.31 | 2026-01-14 | [71516](https://github.com/airbytehq/airbyte/pull/71516) | Update dependencies |
| 0.0.30 | 2025-12-19 | [70935](https://github.com/airbytehq/airbyte/pull/70935) | Update dependencies |
| 0.0.29 | 2025-12-02 | [70283](https://github.com/airbytehq/airbyte/pull/70283) | Update dependencies |
| 0.0.28 | 2025-10-29 | [66244](https://github.com/airbytehq/airbyte/pull/66244) | Update dependencies |
| 0.0.27 | 2025-08-16 | [65050](https://github.com/airbytehq/airbyte/pull/65050) | Update dependencies |
| 0.0.26 | 2025-07-26 | [63809](https://github.com/airbytehq/airbyte/pull/63809) | Update dependencies |
| 0.0.25 | 2025-07-05 | [62538](https://github.com/airbytehq/airbyte/pull/62538) | Update dependencies |
| 0.0.24 | 2025-06-21 | [61109](https://github.com/airbytehq/airbyte/pull/61109) | Update dependencies |
| 0.0.23 | 2025-05-24 | [60661](https://github.com/airbytehq/airbyte/pull/60661) | Update dependencies |
| 0.0.22 | 2025-05-10 | [59338](https://github.com/airbytehq/airbyte/pull/59338) | Update dependencies |
| 0.0.21 | 2025-04-26 | [58694](https://github.com/airbytehq/airbyte/pull/58694) | Update dependencies |
| 0.0.20 | 2025-04-19 | [58248](https://github.com/airbytehq/airbyte/pull/58248) | Update dependencies |
| 0.0.19 | 2025-04-12 | [57630](https://github.com/airbytehq/airbyte/pull/57630) | Update dependencies |
| 0.0.18 | 2025-04-05 | [57141](https://github.com/airbytehq/airbyte/pull/57141) | Update dependencies |
| 0.0.17 | 2025-03-29 | [56558](https://github.com/airbytehq/airbyte/pull/56558) | Update dependencies |
| 0.0.16 | 2025-03-22 | [56096](https://github.com/airbytehq/airbyte/pull/56096) | Update dependencies |
| 0.0.15 | 2025-03-08 | [55419](https://github.com/airbytehq/airbyte/pull/55419) | Update dependencies |
| 0.0.14 | 2025-03-01 | [54908](https://github.com/airbytehq/airbyte/pull/54908) | Update dependencies |
| 0.0.13 | 2025-02-22 | [54256](https://github.com/airbytehq/airbyte/pull/54256) | Update dependencies |
| 0.0.12 | 2025-02-15 | [53924](https://github.com/airbytehq/airbyte/pull/53924) | Update dependencies |
| 0.0.11 | 2025-02-08 | [53425](https://github.com/airbytehq/airbyte/pull/53425) | Update dependencies |
| 0.0.10 | 2025-02-01 | [52913](https://github.com/airbytehq/airbyte/pull/52913) | Update dependencies |
| 0.0.9 | 2025-01-25 | [52214](https://github.com/airbytehq/airbyte/pull/52214) | Update dependencies |
| 0.0.8 | 2025-01-18 | [51764](https://github.com/airbytehq/airbyte/pull/51764) | Update dependencies |
| 0.0.7 | 2025-01-11 | [51269](https://github.com/airbytehq/airbyte/pull/51269) | Update dependencies |
| 0.0.6 | 2024-12-28 | [50483](https://github.com/airbytehq/airbyte/pull/50483) | Update dependencies |
| 0.0.5 | 2024-12-21 | [50157](https://github.com/airbytehq/airbyte/pull/50157) | Update dependencies |
| 0.0.4 | 2024-12-14 | [49588](https://github.com/airbytehq/airbyte/pull/49588) | Update dependencies |
| 0.0.3 | 2024-12-12 | [49279](https://github.com/airbytehq/airbyte/pull/49279) | Update dependencies |
| 0.0.2 | 2024-12-11 | [49026](https://github.com/airbytehq/airbyte/pull/49026) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.1 | 2024-11-08 | | Initial release by [@parthiv11](https://github.com/parthiv11) via Connector Builder |

</details>
