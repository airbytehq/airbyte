# NoCRM
[NoCRM](https://nocrm.io) connector enables seamless data integration between NoCRM.io, a lead management tool, and other platforms or data warehouses. It allows for the automated extraction and synchronization of lead data, activities, and contact details from NoCRM.io into analytics  systems, supporting data-driven decisions and streamlined workflows. 

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key. API key to use. Generate it from the admin section of your noCRM.io account. |  |
| `subdomain` | `string` | Subdomain. The subdomain specific to your noCRM.io account, e.g., &#39;yourcompany&#39; in &#39;yourcompany.nocrm.io&#39;. |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| steps | id | No pagination | ✅ |  ❌  |
| pipelines | id | No pagination | ✅ |  ❌  |
| clients_folders | id | No pagination | ✅ |  ❌  |
| categories | id | No pagination | ✅ |  ❌  |
| predefined_tags | id | No pagination | ✅ |  ❌  |
| fields | id | No pagination | ✅ |  ❌  |
| leads | id | DefaultPaginator | ✅ |  ❌  |
| follow_ups | id | No pagination | ✅ |  ❌  |
| users | id | No pagination | ✅ |  ❌  |
| teams | id | No pagination | ✅ |  ❌  |
| webhooks | id | No pagination | ✅ |  ❌  |
| webhook_events | id | No pagination | ✅ |  ❌  |
| activities | id | No pagination | ✅ |  ❌  |
| prospecting_lists | id | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.73 | 2026-12-08 | [94292](https://github.com/airbytehq/airbyte/pull/94292) | Validate `subdomain` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.72 | 2026-11-17 | [93268](https://github.com/airbytehq/airbyte/pull/93268) | Update dependencies |
| 0.0.71 | 2026-11-10 | [91606](https://github.com/airbytehq/airbyte/pull/91606) | Update dependencies |
| 0.0.70 | 2026-11-03 | [90637](https://github.com/airbytehq/airbyte/pull/90637) | Update dependencies |
| 0.0.69 | 2026-10-27 | [89991](https://github.com/airbytehq/airbyte/pull/89991) | Update dependencies |
| 0.0.68 | 2026-10-20 | [89300](https://github.com/airbytehq/airbyte/pull/89300) | Update dependencies |
| 0.0.67 | 2026-10-13 | [88696](https://github.com/airbytehq/airbyte/pull/88696) | Update dependencies |
| 0.0.66 | 2026-10-06 | [87943](https://github.com/airbytehq/airbyte/pull/87943) | Update dependencies |
| 0.0.65 | 2026-09-29 | [87264](https://github.com/airbytehq/airbyte/pull/87264) | Update dependencies |
| 0.0.64 | 2026-09-22 | [86731](https://github.com/airbytehq/airbyte/pull/86731) | Update dependencies |
| 0.0.63 | 2026-09-15 | [86146](https://github.com/airbytehq/airbyte/pull/86146) | Update dependencies |
| 0.0.62 | 2026-09-08 | [85569](https://github.com/airbytehq/airbyte/pull/85569) | Update dependencies |
| 0.0.61 | 2026-08-18 | [84651](https://github.com/airbytehq/airbyte/pull/84651) | Update dependencies |
| 0.0.60 | 2026-08-11 | [84016](https://github.com/airbytehq/airbyte/pull/84016) | Update dependencies |
| 0.0.59 | 2026-08-04 | [83546](https://github.com/airbytehq/airbyte/pull/83546) | Update dependencies |
| 0.0.58 | 2026-07-28 | [83016](https://github.com/airbytehq/airbyte/pull/83016) | Update dependencies |
| 0.0.57 | 2026-07-21 | [82513](https://github.com/airbytehq/airbyte/pull/82513) | Update dependencies |
| 0.0.56 | 2026-07-14 | [81916](https://github.com/airbytehq/airbyte/pull/81916) | Update dependencies |
| 0.0.55 | 2026-06-30 | [81159](https://github.com/airbytehq/airbyte/pull/81159) | Update dependencies |
| 0.0.54 | 2026-06-23 | [80551](https://github.com/airbytehq/airbyte/pull/80551) | Update dependencies |
| 0.0.53 | 2026-06-16 | [79945](https://github.com/airbytehq/airbyte/pull/79945) | Update dependencies |
| 0.0.52 | 2026-06-09 | [79422](https://github.com/airbytehq/airbyte/pull/79422) | Update dependencies |
| 0.0.51 | 2026-06-02 | [78803](https://github.com/airbytehq/airbyte/pull/78803) | Update dependencies |
| 0.0.50 | 2026-04-28 | [77345](https://github.com/airbytehq/airbyte/pull/77345) | Update dependencies |
| 0.0.49 | 2026-04-21 | [76684](https://github.com/airbytehq/airbyte/pull/76684) | Update dependencies |
| 0.0.48 | 2026-03-31 | [75749](https://github.com/airbytehq/airbyte/pull/75749) | Update dependencies |
| 0.0.47 | 2026-03-17 | [74623](https://github.com/airbytehq/airbyte/pull/74623) | Update dependencies |
| 0.0.46 | 2026-03-03 | [73578](https://github.com/airbytehq/airbyte/pull/73578) | Update dependencies |
| 0.0.45 | 2026-02-10 | [73059](https://github.com/airbytehq/airbyte/pull/73059) | Update dependencies |
| 0.0.44 | 2026-01-20 | [71928](https://github.com/airbytehq/airbyte/pull/71928) | Update dependencies |
| 0.0.43 | 2026-01-14 | [71635](https://github.com/airbytehq/airbyte/pull/71635) | Update dependencies |
| 0.0.42 | 2025-12-18 | [70547](https://github.com/airbytehq/airbyte/pull/70547) | Update dependencies |
| 0.0.41 | 2025-11-25 | [69857](https://github.com/airbytehq/airbyte/pull/69857) | Update dependencies |
| 0.0.40 | 2025-11-18 | [69409](https://github.com/airbytehq/airbyte/pull/69409) | Update dependencies |
| 0.0.39 | 2025-10-29 | [68712](https://github.com/airbytehq/airbyte/pull/68712) | Update dependencies |
| 0.0.38 | 2025-10-21 | [68362](https://github.com/airbytehq/airbyte/pull/68362) | Update dependencies |
| 0.0.37 | 2025-10-14 | [67744](https://github.com/airbytehq/airbyte/pull/67744) | Update dependencies |
| 0.0.36 | 2025-10-07 | [67427](https://github.com/airbytehq/airbyte/pull/67427) | Update dependencies |
| 0.0.35 | 2025-09-30 | [66921](https://github.com/airbytehq/airbyte/pull/66921) | Update dependencies |
| 0.0.34 | 2025-09-24 | [66613](https://github.com/airbytehq/airbyte/pull/66613) | Update dependencies |
| 0.0.33 | 2025-09-09 | [65857](https://github.com/airbytehq/airbyte/pull/65857) | Update dependencies |
| 0.0.32 | 2025-08-23 | [65205](https://github.com/airbytehq/airbyte/pull/65205) | Update dependencies |
| 0.0.31 | 2025-08-09 | [64766](https://github.com/airbytehq/airbyte/pull/64766) | Update dependencies |
| 0.0.30 | 2025-08-02 | [64203](https://github.com/airbytehq/airbyte/pull/64203) | Update dependencies |
| 0.0.29 | 2025-07-26 | [63919](https://github.com/airbytehq/airbyte/pull/63919) | Update dependencies |
| 0.0.28 | 2025-07-19 | [63430](https://github.com/airbytehq/airbyte/pull/63430) | Update dependencies |
| 0.0.27 | 2025-07-12 | [63253](https://github.com/airbytehq/airbyte/pull/63253) | Update dependencies |
| 0.0.26 | 2025-07-05 | [62633](https://github.com/airbytehq/airbyte/pull/62633) | Update dependencies |
| 0.0.25 | 2025-06-28 | [62376](https://github.com/airbytehq/airbyte/pull/62376) | Update dependencies |
| 0.0.24 | 2025-06-21 | [61929](https://github.com/airbytehq/airbyte/pull/61929) | Update dependencies |
| 0.0.23 | 2025-06-14 | [61025](https://github.com/airbytehq/airbyte/pull/61025) | Update dependencies |
| 0.0.22 | 2025-05-24 | [60153](https://github.com/airbytehq/airbyte/pull/60153) | Update dependencies |
| 0.0.21 | 2025-05-03 | [59095](https://github.com/airbytehq/airbyte/pull/59095) | Update dependencies |
| 0.0.20 | 2025-04-19 | [58475](https://github.com/airbytehq/airbyte/pull/58475) | Update dependencies |
| 0.0.19 | 2025-04-12 | [57879](https://github.com/airbytehq/airbyte/pull/57879) | Update dependencies |
| 0.0.18 | 2025-04-05 | [57289](https://github.com/airbytehq/airbyte/pull/57289) | Update dependencies |
| 0.0.17 | 2025-03-29 | [56730](https://github.com/airbytehq/airbyte/pull/56730) | Update dependencies |
| 0.0.16 | 2025-03-22 | [56223](https://github.com/airbytehq/airbyte/pull/56223) | Update dependencies |
| 0.0.15 | 2025-03-08 | [55514](https://github.com/airbytehq/airbyte/pull/55514) | Update dependencies |
| 0.0.14 | 2025-03-01 | [54767](https://github.com/airbytehq/airbyte/pull/54767) | Update dependencies |
| 0.0.13 | 2025-02-22 | [54343](https://github.com/airbytehq/airbyte/pull/54343) | Update dependencies |
| 0.0.12 | 2025-02-15 | [53864](https://github.com/airbytehq/airbyte/pull/53864) | Update dependencies |
| 0.0.11 | 2025-02-08 | [53245](https://github.com/airbytehq/airbyte/pull/53245) | Update dependencies |
| 0.0.10 | 2025-02-01 | [52736](https://github.com/airbytehq/airbyte/pull/52736) | Update dependencies |
| 0.0.9 | 2025-01-25 | [52266](https://github.com/airbytehq/airbyte/pull/52266) | Update dependencies |
| 0.0.8 | 2025-01-18 | [51812](https://github.com/airbytehq/airbyte/pull/51812) | Update dependencies |
| 0.0.7 | 2025-01-11 | [51187](https://github.com/airbytehq/airbyte/pull/51187) | Update dependencies |
| 0.0.6 | 2024-12-28 | [50667](https://github.com/airbytehq/airbyte/pull/50667) | Update dependencies |
| 0.0.5 | 2024-12-21 | [50090](https://github.com/airbytehq/airbyte/pull/50090) | Update dependencies |
| 0.0.4 | 2024-12-14 | [49635](https://github.com/airbytehq/airbyte/pull/49635) | Update dependencies |
| 0.0.3 | 2024-12-12 | [49252](https://github.com/airbytehq/airbyte/pull/49252) | Update dependencies |
| 0.0.2 | 2024-12-11 | [48944](https://github.com/airbytehq/airbyte/pull/48944) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.1 | 2024-11-08 | | Initial release by [@parthiv11](https://github.com/parthiv11) via Connector Builder |

</details>
