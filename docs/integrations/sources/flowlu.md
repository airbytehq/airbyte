# Flowlu
Flowlu connector enables seamless data integration between Flowlu, a project management and CRM platform, and various destinations supported by Airbyte. With this connector, users can automate the flow of project, finance, and CRM data into their preferred analytics or storage solutions for enhanced data analysis and reporting. This integration streamlines data syncing, reducing manual data transfer efforts and enhancing productivity.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key. The API key to use for authentication |  |
| `company` | `string` | Sub Domain information for the Company.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| tasks | id | DefaultPaginator | ✅ |  ❌  |
| custom_fields | id | DefaultPaginator | ✅ |  ❌  |
| agile_workflows | id | DefaultPaginator | ✅ |  ❌  |
| st_projects_users |  | DefaultPaginator | ✅ |  ❌  |
| projects | id | DefaultPaginator | ✅ |  ❌  |
| account | id | DefaultPaginator | ✅ |  ❌  |
| agile_epics | id | DefaultPaginator | ✅ |  ❌  |
| loss_reason | id | DefaultPaginator | ✅ |  ❌  |
| pipeline |  | DefaultPaginator | ✅ |  ❌  |
| lead | id | DefaultPaginator | ✅ |  ❌  |
| emails | id | DefaultPaginator | ✅ |  ❌  |
| invoice | id | DefaultPaginator | ✅ |  ❌  |
| customer_payment | id | DefaultPaginator | ✅ |  ❌  |
| bank_account | id | DefaultPaginator | ✅ |  ❌  |
| agile_stages | id | DefaultPaginator | ✅ |  ❌  |
| agile_sprints | id | DefaultPaginator | ✅ |  ❌  |
| agile_issues | id | DefaultPaginator | ✅ |  ❌  |
| task_lists | id | DefaultPaginator | ✅ |  ❌  |
| lists | id | DefaultPaginator | ✅ |  ❌  |
| calendar | id | DefaultPaginator | ✅ |  ❌  |
| agile_issue_relation_types | id | DefaultPaginator | ✅ |  ❌  |
| agile_issue_relation_names | id | DefaultPaginator | ✅ |  ❌  |
| agile_issue_type | id | DefaultPaginator | ✅ |  ❌  |
| agile_categories | id | DefaultPaginator | ✅ |  ❌  |
| custom_fields_field_sets | id | DefaultPaginator | ✅ |  ❌  |
| product_list | id | DefaultPaginator | ✅ |  ❌  |
| product_categories | id | DefaultPaginator | ✅ |  ❌  |
| product_price_list | id | DefaultPaginator | ✅ |  ❌  |
| product_manufacturer | id | DefaultPaginator | ✅ |  ❌  |
| timesheet | id | DefaultPaginator | ✅ |  ❌  |
| estimates | id | DefaultPaginator | ✅ |  ❌  |
| transactions | id | DefaultPaginator | ✅ |  ❌  |
| invoice_items | id | DefaultPaginator | ✅ |  ❌  |
| invoice_contacts | id | DefaultPaginator | ✅ |  ❌  |
| project_observers | id | DefaultPaginator | ✅ |  ❌  |
| task_workflows | id | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.74 | 2026-12-08 | [94287](https://github.com/airbytehq/airbyte/pull/94287) | Validate `company` before building request URLs and update to `source-declarative-manifest` `7.50.5` |
| 0.0.73 | 2026-11-17 | [93164](https://github.com/airbytehq/airbyte/pull/93164) | Update dependencies |
| 0.0.72 | 2026-11-10 | [91515](https://github.com/airbytehq/airbyte/pull/91515) | Update dependencies |
| 0.0.71 | 2026-11-03 | [90543](https://github.com/airbytehq/airbyte/pull/90543) | Update dependencies |
| 0.0.70 | 2026-10-27 | [89865](https://github.com/airbytehq/airbyte/pull/89865) | Update dependencies |
| 0.0.69 | 2026-10-20 | [89220](https://github.com/airbytehq/airbyte/pull/89220) | Update dependencies |
| 0.0.68 | 2026-10-13 | [88593](https://github.com/airbytehq/airbyte/pull/88593) | Update dependencies |
| 0.0.67 | 2026-10-07 | [88184](https://github.com/airbytehq/airbyte/pull/88184) | Fail with a clear config error when Flowlu returns an error body with HTTP 200 (wrong company subdomain / invalid API key) instead of silently returning no records |
| 0.0.66 | 2026-10-06 | [87846](https://github.com/airbytehq/airbyte/pull/87846) | Update dependencies |
| 0.0.65 | 2026-09-29 | [87149](https://github.com/airbytehq/airbyte/pull/87149) | Update dependencies |
| 0.0.64 | 2026-09-22 | [86628](https://github.com/airbytehq/airbyte/pull/86628) | Update dependencies |
| 0.0.63 | 2026-09-15 | [86053](https://github.com/airbytehq/airbyte/pull/86053) | Update dependencies |
| 0.0.62 | 2026-09-08 | [85465](https://github.com/airbytehq/airbyte/pull/85465) | Update dependencies |
| 0.0.61 | 2026-08-18 | [84567](https://github.com/airbytehq/airbyte/pull/84567) | Update dependencies |
| 0.0.60 | 2026-08-11 | [83915](https://github.com/airbytehq/airbyte/pull/83915) | Update dependencies |
| 0.0.59 | 2026-08-04 | [83468](https://github.com/airbytehq/airbyte/pull/83468) | Update dependencies |
| 0.0.58 | 2026-07-28 | [82916](https://github.com/airbytehq/airbyte/pull/82916) | Update dependencies |
| 0.0.57 | 2026-07-21 | [82418](https://github.com/airbytehq/airbyte/pull/82418) | Update dependencies |
| 0.0.56 | 2026-07-14 | [81803](https://github.com/airbytehq/airbyte/pull/81803) | Update dependencies |
| 0.0.55 | 2026-06-30 | [81053](https://github.com/airbytehq/airbyte/pull/81053) | Update dependencies |
| 0.0.54 | 2026-06-23 | [80451](https://github.com/airbytehq/airbyte/pull/80451) | Update dependencies |
| 0.0.53 | 2026-06-16 | [79863](https://github.com/airbytehq/airbyte/pull/79863) | Update dependencies |
| 0.0.52 | 2026-06-09 | [79303](https://github.com/airbytehq/airbyte/pull/79303) | Update dependencies |
| 0.0.51 | 2026-06-02 | [78706](https://github.com/airbytehq/airbyte/pull/78706) | Update dependencies |
| 0.0.50 | 2026-04-28 | [77236](https://github.com/airbytehq/airbyte/pull/77236) | Update dependencies |
| 0.0.49 | 2026-04-21 | [76588](https://github.com/airbytehq/airbyte/pull/76588) | Update dependencies |
| 0.0.48 | 2026-03-31 | [75713](https://github.com/airbytehq/airbyte/pull/75713) | Update dependencies |
| 0.0.47 | 2026-03-24 | [75314](https://github.com/airbytehq/airbyte/pull/75314) | Update dependencies |
| 0.0.46 | 2026-03-03 | [73776](https://github.com/airbytehq/airbyte/pull/73776) | Update dependencies |
| 0.0.45 | 2026-02-17 | [73376](https://github.com/airbytehq/airbyte/pull/73376) | Update dependencies |
| 0.0.44 | 2026-02-10 | [73135](https://github.com/airbytehq/airbyte/pull/73135) | Update dependencies |
| 0.0.43 | 2026-01-20 | [71663](https://github.com/airbytehq/airbyte/pull/71663) | Update dependencies |
| 0.0.42 | 2025-12-18 | [70548](https://github.com/airbytehq/airbyte/pull/70548) | Update dependencies |
| 0.0.41 | 2025-11-25 | [69960](https://github.com/airbytehq/airbyte/pull/69960) | Update dependencies |
| 0.0.40 | 2025-11-18 | [69443](https://github.com/airbytehq/airbyte/pull/69443) | Update dependencies |
| 0.0.39 | 2025-10-29 | [68826](https://github.com/airbytehq/airbyte/pull/68826) | Update dependencies |
| 0.0.38 | 2025-10-21 | [68461](https://github.com/airbytehq/airbyte/pull/68461) | Update dependencies |
| 0.0.37 | 2025-10-14 | [68036](https://github.com/airbytehq/airbyte/pull/68036) | Update dependencies |
| 0.0.36 | 2025-10-07 | [67303](https://github.com/airbytehq/airbyte/pull/67303) | Update dependencies |
| 0.0.35 | 2025-09-30 | [66780](https://github.com/airbytehq/airbyte/pull/66780) | Update dependencies |
| 0.0.34 | 2025-09-24 | [66428](https://github.com/airbytehq/airbyte/pull/66428) | Update dependencies |
| 0.0.33 | 2025-09-09 | [65862](https://github.com/airbytehq/airbyte/pull/65862) | Update dependencies |
| 0.0.32 | 2025-08-23 | [65268](https://github.com/airbytehq/airbyte/pull/65268) | Update dependencies |
| 0.0.31 | 2025-08-09 | [64675](https://github.com/airbytehq/airbyte/pull/64675) | Update dependencies |
| 0.0.30 | 2025-08-02 | [64384](https://github.com/airbytehq/airbyte/pull/64384) | Update dependencies |
| 0.0.29 | 2025-07-26 | [64026](https://github.com/airbytehq/airbyte/pull/64026) | Update dependencies |
| 0.0.28 | 2025-07-19 | [63568](https://github.com/airbytehq/airbyte/pull/63568) | Update dependencies |
| 0.0.27 | 2025-07-12 | [62989](https://github.com/airbytehq/airbyte/pull/62989) | Update dependencies |
| 0.0.26 | 2025-07-05 | [62810](https://github.com/airbytehq/airbyte/pull/62810) | Update dependencies |
| 0.0.25 | 2025-06-28 | [62303](https://github.com/airbytehq/airbyte/pull/62303) | Update dependencies |
| 0.0.24 | 2025-06-22 | [61998](https://github.com/airbytehq/airbyte/pull/61998) | Update dependencies |
| 0.0.23 | 2025-06-14 | [61177](https://github.com/airbytehq/airbyte/pull/61177) | Update dependencies |
| 0.0.22 | 2025-05-24 | [60428](https://github.com/airbytehq/airbyte/pull/60428) | Update dependencies |
| 0.0.21 | 2025-05-10 | [59946](https://github.com/airbytehq/airbyte/pull/59946) | Update dependencies |
| 0.0.20 | 2025-05-03 | [59451](https://github.com/airbytehq/airbyte/pull/59451) | Update dependencies |
| 0.0.19 | 2025-04-26 | [58912](https://github.com/airbytehq/airbyte/pull/58912) | Update dependencies |
| 0.0.18 | 2025-04-19 | [58338](https://github.com/airbytehq/airbyte/pull/58338) | Update dependencies |
| 0.0.17 | 2025-04-12 | [57779](https://github.com/airbytehq/airbyte/pull/57779) | Update dependencies |
| 0.0.16 | 2025-04-05 | [57252](https://github.com/airbytehq/airbyte/pull/57252) | Update dependencies |
| 0.0.15 | 2025-03-29 | [56493](https://github.com/airbytehq/airbyte/pull/56493) | Update dependencies |
| 0.0.14 | 2025-03-22 | [55962](https://github.com/airbytehq/airbyte/pull/55962) | Update dependencies |
| 0.0.13 | 2025-03-08 | [55276](https://github.com/airbytehq/airbyte/pull/55276) | Update dependencies |
| 0.0.12 | 2025-03-01 | [54941](https://github.com/airbytehq/airbyte/pull/54941) | Update dependencies |
| 0.0.11 | 2025-02-22 | [54406](https://github.com/airbytehq/airbyte/pull/54406) | Update dependencies |
| 0.0.10 | 2025-02-15 | [53353](https://github.com/airbytehq/airbyte/pull/53353) | Update dependencies |
| 0.0.9 | 2025-02-01 | [52811](https://github.com/airbytehq/airbyte/pull/52811) | Update dependencies |
| 0.0.8 | 2025-01-25 | [52361](https://github.com/airbytehq/airbyte/pull/52361) | Update dependencies |
| 0.0.7 | 2025-01-18 | [51623](https://github.com/airbytehq/airbyte/pull/51623) | Update dependencies |
| 0.0.6 | 2025-01-11 | [51066](https://github.com/airbytehq/airbyte/pull/51066) | Update dependencies |
| 0.0.5 | 2024-12-28 | [50538](https://github.com/airbytehq/airbyte/pull/50538) | Update dependencies |
| 0.0.4 | 2024-12-21 | [50034](https://github.com/airbytehq/airbyte/pull/50034) | Update dependencies |
| 0.0.3 | 2024-12-14 | [49518](https://github.com/airbytehq/airbyte/pull/49518) | Update dependencies |
| 0.0.2 | 2024-12-12 | [48921](https://github.com/airbytehq/airbyte/pull/48921) | Update dependencies |
| 0.0.1 | 2024-11-11 | | Initial release by [@bishalbera](https://github.com/bishalbera) via Connector Builder |

</details>
