# SafetyCulture

This is the guide for the Safetyculture source connector which ingests data from the Safetyculture API.

## Prerequisites

This source uses the Authorization Bearer Token for handling requests. In order to obtain the credientials, you must first create a Safetyculture account.
The API usage is only available for paid plans https://www.safetyculture.com/

Once you have created your account, you can log in to your account.
You can create an API token under Account Settings -> Integrations -> Manage MY API Tokens
You can find more about their API here https://developer.safetyculture.com/reference/introduction

## Set up the Adjust source connector

1. Click **Sources** and then click **+ New source**.
2. On the Set up the source page, select **Safetyculture** from the Source type dropdown.
3. Enter a name for your new source.
4. For **API Token**, enter your API token obtained in the previous step.
5. Click **Set up source**.

## Supported sync modes

The source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

- Full Refresh

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| feed_users | id | DefaultPaginator | ✅ |  ❌  |
| groups | id | No pagination | ✅ |  ❌  |
| connections | id | No pagination | ✅ |  ❌  |
| heads_up | id | DefaultPaginator | ✅ |  ❌  |
| assets | id | DefaultPaginator | ✅ |  ❌  |
| folders | id | DefaultPaginator | ✅ |  ❌  |
| global_response_sets | responseset_id | No pagination | ✅ |  ❌  |
| schedule_items | id | DefaultPaginator | ✅ |  ❌  |
| actions | unique_id | DefaultPaginator | ✅ |  ❌  |
| templates | template_id | No pagination | ✅ |  ❌  |
| feed_templates | id | DefaultPaginator | ✅ |  ❌  |
| issues | unique_id | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.78 | 2026-11-17 | [93359](https://github.com/airbytehq/airbyte/pull/93359) | Update dependencies |
| 0.0.77 | 2026-11-10 | [91710](https://github.com/airbytehq/airbyte/pull/91710) | Update dependencies |
| 0.0.76 | 2026-11-03 | [90716](https://github.com/airbytehq/airbyte/pull/90716) | Update dependencies |
| 0.0.75 | 2026-10-20 | [89374](https://github.com/airbytehq/airbyte/pull/89374) | Update dependencies |
| 0.0.74 | 2026-10-13 | [88791](https://github.com/airbytehq/airbyte/pull/88791) | Update dependencies |
| 0.0.73 | 2026-10-06 | [88006](https://github.com/airbytehq/airbyte/pull/88006) | Update dependencies |
| 0.0.72 | 2026-09-29 | [87317](https://github.com/airbytehq/airbyte/pull/87317) | Update dependencies |
| 0.0.71 | 2026-09-22 | [86806](https://github.com/airbytehq/airbyte/pull/86806) | Update dependencies |
| 0.0.70 | 2026-09-15 | [86202](https://github.com/airbytehq/airbyte/pull/86202) | Update dependencies |
| 0.0.69 | 2026-09-08 | [85652](https://github.com/airbytehq/airbyte/pull/85652) | Update dependencies |
| 0.0.68 | 2026-08-18 | [84730](https://github.com/airbytehq/airbyte/pull/84730) | Update dependencies |
| 0.0.67 | 2026-08-11 | [84095](https://github.com/airbytehq/airbyte/pull/84095) | Update dependencies |
| 0.0.66 | 2026-08-04 | [83597](https://github.com/airbytehq/airbyte/pull/83597) | Update dependencies |
| 0.0.65 | 2026-07-28 | [83096](https://github.com/airbytehq/airbyte/pull/83096) | Update dependencies |
| 0.0.64 | 2026-07-21 | [82581](https://github.com/airbytehq/airbyte/pull/82581) | Update dependencies |
| 0.0.63 | 2026-07-14 | [81996](https://github.com/airbytehq/airbyte/pull/81996) | Update dependencies |
| 0.0.62 | 2026-06-30 | [81212](https://github.com/airbytehq/airbyte/pull/81212) | Update dependencies |
| 0.0.61 | 2026-06-23 | [80642](https://github.com/airbytehq/airbyte/pull/80642) | Update dependencies |
| 0.0.60 | 2026-06-16 | [80007](https://github.com/airbytehq/airbyte/pull/80007) | Update dependencies |
| 0.0.59 | 2026-06-09 | [79517](https://github.com/airbytehq/airbyte/pull/79517) | Update dependencies |
| 0.0.58 | 2026-06-02 | [78973](https://github.com/airbytehq/airbyte/pull/78973) | Update dependencies |
| 0.0.57 | 2026-04-28 | [77429](https://github.com/airbytehq/airbyte/pull/77429) | Update dependencies |
| 0.0.56 | 2026-04-21 | [76751](https://github.com/airbytehq/airbyte/pull/76751) | Update dependencies |
| 0.0.55 | 2026-03-31 | [75825](https://github.com/airbytehq/airbyte/pull/75825) | Update dependencies |
| 0.0.54 | 2026-03-24 | [75340](https://github.com/airbytehq/airbyte/pull/75340) | Update dependencies |
| 0.0.53 | 2026-03-10 | [74677](https://github.com/airbytehq/airbyte/pull/74677) | Update dependencies |
| 0.0.52 | 2026-02-24 | [73770](https://github.com/airbytehq/airbyte/pull/73770) | Update dependencies |
| 0.0.51 | 2026-02-17 | [73461](https://github.com/airbytehq/airbyte/pull/73461) | Update dependencies |
| 0.0.50 | 2026-02-10 | [72592](https://github.com/airbytehq/airbyte/pull/72592) | Update dependencies |
| 0.0.49 | 2026-01-20 | [72149](https://github.com/airbytehq/airbyte/pull/72149) | Update dependencies |
| 0.0.48 | 2026-01-14 | [71537](https://github.com/airbytehq/airbyte/pull/71537) | Update dependencies |
| 0.0.47 | 2025-12-18 | [70777](https://github.com/airbytehq/airbyte/pull/70777) | Update dependencies |
| 0.0.46 | 2025-11-25 | [70004](https://github.com/airbytehq/airbyte/pull/70004) | Update dependencies |
| 0.0.45 | 2025-11-18 | [69701](https://github.com/airbytehq/airbyte/pull/69701) | Update dependencies |
| 0.0.44 | 2025-10-29 | [68854](https://github.com/airbytehq/airbyte/pull/68854) | Update dependencies |
| 0.0.43 | 2025-10-21 | [68405](https://github.com/airbytehq/airbyte/pull/68405) | Update dependencies |
| 0.0.42 | 2025-10-14 | [67946](https://github.com/airbytehq/airbyte/pull/67946) | Update dependencies |
| 0.0.41 | 2025-10-07 | [67231](https://github.com/airbytehq/airbyte/pull/67231) | Update dependencies |
| 0.0.40 | 2025-09-30 | [66865](https://github.com/airbytehq/airbyte/pull/66865) | Update dependencies |
| 0.0.39 | 2025-09-24 | [66630](https://github.com/airbytehq/airbyte/pull/66630) | Update dependencies |
| 0.0.38 | 2025-09-09 | [66117](https://github.com/airbytehq/airbyte/pull/66117) | Update dependencies |
| 0.0.37 | 2025-08-24 | [65438](https://github.com/airbytehq/airbyte/pull/65438) | Update dependencies |
| 0.0.36 | 2025-08-10 | [64832](https://github.com/airbytehq/airbyte/pull/64832) | Update dependencies |
| 0.0.35 | 2025-08-03 | [64466](https://github.com/airbytehq/airbyte/pull/64466) | Update dependencies |
| 0.0.34 | 2025-07-26 | [63957](https://github.com/airbytehq/airbyte/pull/63957) | Update dependencies |
| 0.0.33 | 2025-07-19 | [63630](https://github.com/airbytehq/airbyte/pull/63630) | Update dependencies |
| 0.0.32 | 2025-07-12 | [63038](https://github.com/airbytehq/airbyte/pull/63038) | Update dependencies |
| 0.0.31 | 2025-07-05 | [62746](https://github.com/airbytehq/airbyte/pull/62746) | Update dependencies |
| 0.0.30 | 2025-06-28 | [62240](https://github.com/airbytehq/airbyte/pull/62240) | Update dependencies |
| 0.0.29 | 2025-06-21 | [61306](https://github.com/airbytehq/airbyte/pull/61306) | Update dependencies |
| 0.0.28 | 2025-05-25 | [60518](https://github.com/airbytehq/airbyte/pull/60518) | Update dependencies |
| 0.0.27 | 2025-05-10 | [60058](https://github.com/airbytehq/airbyte/pull/60058) | Update dependencies |
| 0.0.26 | 2025-05-04 | [59623](https://github.com/airbytehq/airbyte/pull/59623) | Update dependencies |
| 0.0.25 | 2025-04-27 | [58967](https://github.com/airbytehq/airbyte/pull/58967) | Update dependencies |
| 0.0.24 | 2025-04-19 | [58391](https://github.com/airbytehq/airbyte/pull/58391) | Update dependencies |
| 0.0.23 | 2025-04-12 | [57996](https://github.com/airbytehq/airbyte/pull/57996) | Update dependencies |
| 0.0.22 | 2025-04-05 | [57428](https://github.com/airbytehq/airbyte/pull/57428) | Update dependencies |
| 0.0.21 | 2025-03-29 | [56731](https://github.com/airbytehq/airbyte/pull/56731) | Update dependencies |
| 0.0.20 | 2025-03-22 | [56169](https://github.com/airbytehq/airbyte/pull/56169) | Update dependencies |
| 0.0.19 | 2025-03-08 | [55554](https://github.com/airbytehq/airbyte/pull/55554) | Update dependencies |
| 0.0.18 | 2025-03-01 | [55007](https://github.com/airbytehq/airbyte/pull/55007) | Update dependencies |
| 0.0.17 | 2025-02-23 | [54593](https://github.com/airbytehq/airbyte/pull/54593) | Update dependencies |
| 0.0.16 | 2025-02-15 | [54007](https://github.com/airbytehq/airbyte/pull/54007) | Update dependencies |
| 0.0.15 | 2025-02-08 | [53511](https://github.com/airbytehq/airbyte/pull/53511) | Update dependencies |
| 0.0.14 | 2025-02-01 | [52988](https://github.com/airbytehq/airbyte/pull/52988) | Update dependencies |
| 0.0.13 | 2025-01-25 | [52492](https://github.com/airbytehq/airbyte/pull/52492) | Update dependencies |
| 0.0.12 | 2025-01-18 | [51875](https://github.com/airbytehq/airbyte/pull/51875) | Update dependencies |
| 0.0.11 | 2025-01-11 | [51362](https://github.com/airbytehq/airbyte/pull/51362) | Update dependencies |
| 0.0.10 | 2024-12-28 | [50674](https://github.com/airbytehq/airbyte/pull/50674) | Update dependencies |
| 0.0.9 | 2024-12-21 | [50297](https://github.com/airbytehq/airbyte/pull/50297) | Update dependencies |
| 0.0.8 | 2024-12-14 | [49669](https://github.com/airbytehq/airbyte/pull/49669) | Update dependencies |
| 0.0.7 | 2024-12-12 | [49358](https://github.com/airbytehq/airbyte/pull/49358) | Update dependencies |
| 0.0.6 | 2024-12-11 | [49086](https://github.com/airbytehq/airbyte/pull/49086) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.5 | 2024-11-05 | [48362](https://github.com/airbytehq/airbyte/pull/48362) | Revert to source-declarative-manifest v5.17.0 |
| 0.0.4 | 2024-11-05 | [48325](https://github.com/airbytehq/airbyte/pull/48325) | Update dependencies |
| 0.0.3 | 2024-10-29 | [47839](https://github.com/airbytehq/airbyte/pull/47839) | Update dependencies |
| 0.0.2 | 2024-10-28 | [47586](https://github.com/airbytehq/airbyte/pull/47586) | Update dependencies |
| 0.0.1 | 2024-10-04 | | Initial release by [@aazam-gh](https://github.com/aazam-gh) via Connector Builder |

</details>
