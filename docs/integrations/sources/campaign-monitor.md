# Campaign Monitor

This is the setup for the Campaign Monitor source which ingests data from the campaign monitor api.
The different types of `campaign` endpoints are available in this source.

## Prerequisites

A username and password associated with your Campaign Monitor account is required for authentication.
You can get your API key from the Account Settings page when logged into your Campaign Monitor account. 
Enter the API key in the username field and enter any value in the password field https://www.campaignmonitor.com/api/v3-3/getting-started/ 

You can specify a `start_date` for replicating data from the beginning of that date.

## Set up the Adjust source connector

1. Click **Sources** and then click **+ New source**.
2. On the Set up the source page, select **Campaign Monitor** from the Source type dropdown.
3. Enter a name for your new source.
4. For **username**, enter your API key obtained in the previous step.
5. For **password**, enter your any dummy value.
6. For **start_date**, enter a date in YYYY-MM-DD format (UTC timezone is assumed). Data starting from this date will be replicated.
8. Click **Set up source**.

## Supported sync modes

The source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

- Full Refresh
- Incremental

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `username` | `string` | Username.  |  |
| `password` | `string` | Password.  |  |
| `start_date` | `string` | start_date. Date from when the sync should start |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| clients | ClientID | No pagination | ✅ |  ❌  |
| admins | EmailAddress | No pagination | ✅ |  ❌  |
| client_details | ClientID | No pagination | ✅ |  ❌  |
| segments | SegmentID | No pagination | ✅ |  ❌  |
| templates | TemplateID | No pagination | ✅ |  ❌  |
| people | EmailAddress | No pagination | ✅ |  ❌  |
| tags | Name | No pagination | ✅ |  ❌  |
| subscriber_lists | ListID | No pagination | ✅ |  ❌  |
| suppression_lists | EmailAddress | DefaultPaginator | ✅ |  ❌  |
| sent_campaigns | CampaignID | DefaultPaginator | ✅ |  ✅  |
| draft_campaigns | CampaignID | No pagination | ✅ |  ❌  |
| scheduled_campaigns | CampaignID  | No pagination | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.66 | 2026-11-17 | [93107](https://github.com/airbytehq/airbyte/pull/93107) | Update dependencies |
| 0.0.65 | 2026-11-10 | [91400](https://github.com/airbytehq/airbyte/pull/91400) | Update dependencies |
| 0.0.64 | 2026-11-03 | [90494](https://github.com/airbytehq/airbyte/pull/90494) | Update dependencies |
| 0.0.63 | 2026-10-27 | [89856](https://github.com/airbytehq/airbyte/pull/89856) | Update dependencies |
| 0.0.62 | 2026-10-20 | [89179](https://github.com/airbytehq/airbyte/pull/89179) | Update dependencies |
| 0.0.61 | 2026-10-13 | [88552](https://github.com/airbytehq/airbyte/pull/88552) | Update dependencies |
| 0.0.60 | 2026-10-06 | [87795](https://github.com/airbytehq/airbyte/pull/87795) | Update dependencies |
| 0.0.59 | 2026-09-29 | [87120](https://github.com/airbytehq/airbyte/pull/87120) | Update dependencies |
| 0.0.58 | 2026-09-22 | [86520](https://github.com/airbytehq/airbyte/pull/86520) | Update dependencies |
| 0.0.57 | 2026-09-15 | [85982](https://github.com/airbytehq/airbyte/pull/85982) | Update dependencies |
| 0.0.56 | 2026-09-08 | [85427](https://github.com/airbytehq/airbyte/pull/85427) | Update dependencies |
| 0.0.55 | 2026-08-18 | [84545](https://github.com/airbytehq/airbyte/pull/84545) | Update dependencies |
| 0.0.54 | 2026-08-11 | [83871](https://github.com/airbytehq/airbyte/pull/83871) | Update dependencies |
| 0.0.53 | 2026-08-04 | [83426](https://github.com/airbytehq/airbyte/pull/83426) | Update dependencies |
| 0.0.52 | 2026-07-28 | [82856](https://github.com/airbytehq/airbyte/pull/82856) | Update dependencies |
| 0.0.51 | 2026-07-21 | [82347](https://github.com/airbytehq/airbyte/pull/82347) | Update dependencies |
| 0.0.50 | 2026-07-14 | [81764](https://github.com/airbytehq/airbyte/pull/81764) | Update dependencies |
| 0.0.49 | 2026-06-30 | [81029](https://github.com/airbytehq/airbyte/pull/81029) | Update dependencies |
| 0.0.48 | 2026-06-23 | [80424](https://github.com/airbytehq/airbyte/pull/80424) | Update dependencies |
| 0.0.47 | 2026-06-16 | [79793](https://github.com/airbytehq/airbyte/pull/79793) | Update dependencies |
| 0.0.46 | 2026-06-09 | [79252](https://github.com/airbytehq/airbyte/pull/79252) | Update dependencies |
| 0.0.45 | 2026-06-02 | [78640](https://github.com/airbytehq/airbyte/pull/78640) | Update dependencies |
| 0.0.44 | 2026-04-28 | [77173](https://github.com/airbytehq/airbyte/pull/77173) | Update dependencies |
| 0.0.43 | 2026-04-21 | [76528](https://github.com/airbytehq/airbyte/pull/76528) | Update dependencies |
| 0.0.42 | 2026-03-31 | [75683](https://github.com/airbytehq/airbyte/pull/75683) | Update dependencies |
| 0.0.41 | 2026-03-17 | [74939](https://github.com/airbytehq/airbyte/pull/74939) | Update dependencies |
| 0.0.40 | 2026-03-10 | [74631](https://github.com/airbytehq/airbyte/pull/74631) | Update dependencies |
| 0.0.39 | 2026-03-03 | [74200](https://github.com/airbytehq/airbyte/pull/74200) | Update dependencies |
| 0.0.38 | 2026-02-03 | [72613](https://github.com/airbytehq/airbyte/pull/72613) | Update dependencies |
| 0.0.37 | 2026-01-20 | [71487](https://github.com/airbytehq/airbyte/pull/71487) | Update dependencies |
| 0.0.36 | 2025-12-18 | [70656](https://github.com/airbytehq/airbyte/pull/70656) | Update dependencies |
| 0.0.35 | 2025-11-25 | [69962](https://github.com/airbytehq/airbyte/pull/69962) | Update dependencies |
| 0.0.34 | 2025-11-18 | [69490](https://github.com/airbytehq/airbyte/pull/69490) | Update dependencies |
| 0.0.33 | 2025-10-29 | [68732](https://github.com/airbytehq/airbyte/pull/68732) | Update dependencies |
| 0.0.32 | 2025-10-21 | [68250](https://github.com/airbytehq/airbyte/pull/68250) | Update dependencies |
| 0.0.31 | 2025-10-14 | [67819](https://github.com/airbytehq/airbyte/pull/67819) | Update dependencies |
| 0.0.30 | 2025-10-07 | [67212](https://github.com/airbytehq/airbyte/pull/67212) | Update dependencies |
| 0.0.29 | 2025-09-30 | [65638](https://github.com/airbytehq/airbyte/pull/65638) | Update dependencies |
| 0.0.28 | 2025-08-02 | [64437](https://github.com/airbytehq/airbyte/pull/64437) | Update dependencies |
| 0.0.27 | 2025-07-26 | [63793](https://github.com/airbytehq/airbyte/pull/63793) | Update dependencies |
| 0.0.26 | 2025-07-12 | [63074](https://github.com/airbytehq/airbyte/pull/63074) | Update dependencies |
| 0.0.25 | 2025-07-05 | [62536](https://github.com/airbytehq/airbyte/pull/62536) | Update dependencies |
| 0.0.24 | 2025-06-28 | [60603](https://github.com/airbytehq/airbyte/pull/60603) | Update dependencies |
| 0.0.23 | 2025-05-10 | [59354](https://github.com/airbytehq/airbyte/pull/59354) | Update dependencies |
| 0.0.22 | 2025-04-26 | [58698](https://github.com/airbytehq/airbyte/pull/58698) | Update dependencies |
| 0.0.21 | 2025-04-19 | [58291](https://github.com/airbytehq/airbyte/pull/58291) | Update dependencies |
| 0.0.20 | 2025-04-12 | [57635](https://github.com/airbytehq/airbyte/pull/57635) | Update dependencies |
| 0.0.19 | 2025-04-05 | [57152](https://github.com/airbytehq/airbyte/pull/57152) | Update dependencies |
| 0.0.18 | 2025-03-29 | [56625](https://github.com/airbytehq/airbyte/pull/56625) | Update dependencies |
| 0.0.17 | 2025-03-22 | [56108](https://github.com/airbytehq/airbyte/pull/56108) | Update dependencies |
| 0.0.16 | 2025-03-08 | [55355](https://github.com/airbytehq/airbyte/pull/55355) | Update dependencies |
| 0.0.15 | 2025-03-01 | [54882](https://github.com/airbytehq/airbyte/pull/54882) | Update dependencies |
| 0.0.14 | 2025-02-22 | [54259](https://github.com/airbytehq/airbyte/pull/54259) | Update dependencies |
| 0.0.13 | 2025-02-15 | [53878](https://github.com/airbytehq/airbyte/pull/53878) | Update dependencies |
| 0.0.12 | 2025-02-08 | [53414](https://github.com/airbytehq/airbyte/pull/53414) | Update dependencies |
| 0.0.11 | 2025-02-01 | [52948](https://github.com/airbytehq/airbyte/pull/52948) | Update dependencies |
| 0.0.10 | 2025-01-25 | [52164](https://github.com/airbytehq/airbyte/pull/52164) | Update dependencies |
| 0.0.9 | 2025-01-18 | [51737](https://github.com/airbytehq/airbyte/pull/51737) | Update dependencies |
| 0.0.8 | 2025-01-11 | [51264](https://github.com/airbytehq/airbyte/pull/51264) | Update dependencies |
| 0.0.7 | 2024-12-28 | [50476](https://github.com/airbytehq/airbyte/pull/50476) | Update dependencies |
| 0.0.6 | 2024-12-21 | [50185](https://github.com/airbytehq/airbyte/pull/50185) | Update dependencies |
| 0.0.5 | 2024-12-14 | [49581](https://github.com/airbytehq/airbyte/pull/49581) | Update dependencies |
| 0.0.4 | 2024-12-12 | [49002](https://github.com/airbytehq/airbyte/pull/49002) | Update dependencies |
| 0.0.3 | 2024-11-04 | [48232](https://github.com/airbytehq/airbyte/pull/48232) | Update dependencies |
| 0.0.2 | 2024-10-28 | [47643](https://github.com/airbytehq/airbyte/pull/47643) | Update dependencies |
| 0.0.1 | 2024-10-05 | | Initial release by [@aazam-gh](https://github.com/aazam-gh) via Connector Builder |

</details>
