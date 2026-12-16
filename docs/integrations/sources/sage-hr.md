# Sage HR
The Sage HR Airbyte Connector enables seamless data integration, allowing you to extract employee and HR data from Sage HR into your preferred data warehouse or analytics tool. Simplify data syncing for effortless employee management and streamline HR workflows.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key.  |  |
| `subdomain` | `string` | Subdomain. The subdomain of your Sage HR account, i.e. the `<subdomain>` part of `https://<subdomain>.sage.hr`. Enter only the subdomain (for example `mycompany`), not the full URL. |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| employees | id | DefaultPaginator | ✅ |  ❌  |
| leave-management-policies | id | No pagination | ✅ |  ❌  |
| documents | id | DefaultPaginator | ✅ |  ❌  |
| positions | id | DefaultPaginator | ✅ |  ❌  |
| teams | id | DefaultPaginator | ✅ |  ❌  |
| terminated-employees | id | DefaultPaginator | ✅ |  ❌  |
| termination-reasons | id | DefaultPaginator | ✅ |  ❌  |
| individual-allowances | id | DefaultPaginator | ✅ |  ❌  |
| document-categories | id | No pagination | ✅ |  ❌  |
| offboarding-categories | id | DefaultPaginator | ✅ |  ❌  |
| onboarding-categories | id | DefaultPaginator | ✅ |  ❌  |
| leave-requests | id | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.77 | 2026-12-08 | [94294](https://github.com/airbytehq/airbyte/pull/94294) | Validate `subdomain` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.76 | 2026-11-17 | [93344](https://github.com/airbytehq/airbyte/pull/93344) | Update dependencies |
| 0.0.75 | 2026-11-10 | [91701](https://github.com/airbytehq/airbyte/pull/91701) | Update dependencies |
| 0.0.74 | 2026-11-03 | [90737](https://github.com/airbytehq/airbyte/pull/90737) | Update dependencies |
| 0.0.73 | 2026-10-20 | [89373](https://github.com/airbytehq/airbyte/pull/89373) | Update dependencies |
| 0.0.72 | 2026-10-13 | [88779](https://github.com/airbytehq/airbyte/pull/88779) | Update dependencies |
| 0.0.71 | 2026-10-07 | [88244](https://github.com/airbytehq/airbyte/pull/88244) | Document the `subdomain` field and tolerate full `https://<subdomain>.sage.hr` values so connection checks no longer fail with `<subdomain>.sage.hr.sage.hr` |
| 0.0.70 | 2026-10-06 | [88016](https://github.com/airbytehq/airbyte/pull/88016) | Update dependencies |
| 0.0.69 | 2026-09-29 | [87333](https://github.com/airbytehq/airbyte/pull/87333) | Update dependencies |
| 0.0.68 | 2026-09-22 | [86782](https://github.com/airbytehq/airbyte/pull/86782) | Update dependencies |
| 0.0.67 | 2026-09-15 | [86204](https://github.com/airbytehq/airbyte/pull/86204) | Update dependencies |
| 0.0.66 | 2026-09-08 | [85667](https://github.com/airbytehq/airbyte/pull/85667) | Update dependencies |
| 0.0.65 | 2026-08-18 | [84744](https://github.com/airbytehq/airbyte/pull/84744) | Update dependencies |
| 0.0.64 | 2026-08-11 | [84111](https://github.com/airbytehq/airbyte/pull/84111) | Update dependencies |
| 0.0.63 | 2026-08-04 | [83625](https://github.com/airbytehq/airbyte/pull/83625) | Update dependencies |
| 0.0.62 | 2026-07-28 | [83099](https://github.com/airbytehq/airbyte/pull/83099) | Update dependencies |
| 0.0.61 | 2026-07-21 | [82591](https://github.com/airbytehq/airbyte/pull/82591) | Update dependencies |
| 0.0.60 | 2026-07-14 | [81983](https://github.com/airbytehq/airbyte/pull/81983) | Update dependencies |
| 0.0.59 | 2026-06-30 | [81221](https://github.com/airbytehq/airbyte/pull/81221) | Update dependencies |
| 0.0.58 | 2026-06-23 | [80657](https://github.com/airbytehq/airbyte/pull/80657) | Update dependencies |
| 0.0.57 | 2026-06-16 | [80014](https://github.com/airbytehq/airbyte/pull/80014) | Update dependencies |
| 0.0.56 | 2026-06-09 | [79491](https://github.com/airbytehq/airbyte/pull/79491) | Update dependencies |
| 0.0.55 | 2026-06-02 | [78937](https://github.com/airbytehq/airbyte/pull/78937) | Update dependencies |
| 0.0.54 | 2026-04-28 | [77417](https://github.com/airbytehq/airbyte/pull/77417) | Update dependencies |
| 0.0.53 | 2026-04-21 | [76733](https://github.com/airbytehq/airbyte/pull/76733) | Update dependencies |
| 0.0.52 | 2026-03-31 | [74967](https://github.com/airbytehq/airbyte/pull/74967) | Update dependencies |
| 0.0.51 | 2026-03-10 | [74676](https://github.com/airbytehq/airbyte/pull/74676) | Update dependencies |
| 0.0.50 | 2026-02-24 | [73484](https://github.com/airbytehq/airbyte/pull/73484) | Update dependencies |
| 0.0.49 | 2026-02-10 | [73182](https://github.com/airbytehq/airbyte/pull/73182) | Update dependencies |
| 0.0.48 | 2026-02-03 | [72573](https://github.com/airbytehq/airbyte/pull/72573) | Update dependencies |
| 0.0.47 | 2026-01-20 | [72098](https://github.com/airbytehq/airbyte/pull/72098) | Update dependencies |
| 0.0.46 | 2026-01-14 | [71535](https://github.com/airbytehq/airbyte/pull/71535) | Update dependencies |
| 0.0.45 | 2025-12-18 | [70758](https://github.com/airbytehq/airbyte/pull/70758) | Update dependencies |
| 0.0.44 | 2025-11-25 | [69986](https://github.com/airbytehq/airbyte/pull/69986) | Update dependencies |
| 0.0.43 | 2025-11-18 | [69681](https://github.com/airbytehq/airbyte/pull/69681) | Update dependencies |
| 0.0.42 | 2025-10-29 | [68884](https://github.com/airbytehq/airbyte/pull/68884) | Update dependencies |
| 0.0.41 | 2025-10-21 | [68469](https://github.com/airbytehq/airbyte/pull/68469) | Update dependencies |
| 0.0.40 | 2025-10-14 | [67925](https://github.com/airbytehq/airbyte/pull/67925) | Update dependencies |
| 0.0.39 | 2025-10-07 | [67217](https://github.com/airbytehq/airbyte/pull/67217) | Update dependencies |
| 0.0.38 | 2025-09-30 | [66867](https://github.com/airbytehq/airbyte/pull/66867) | Update dependencies |
| 0.0.37 | 2025-09-24 | [66633](https://github.com/airbytehq/airbyte/pull/66633) | Update dependencies |
| 0.0.36 | 2025-09-09 | [66116](https://github.com/airbytehq/airbyte/pull/66116) | Update dependencies |
| 0.0.35 | 2025-08-24 | [65502](https://github.com/airbytehq/airbyte/pull/65502) | Update dependencies |
| 0.0.34 | 2025-08-16 | [65035](https://github.com/airbytehq/airbyte/pull/65035) | Update dependencies |
| 0.0.33 | 2025-08-03 | [64469](https://github.com/airbytehq/airbyte/pull/64469) | Update dependencies |
| 0.0.32 | 2025-07-26 | [63982](https://github.com/airbytehq/airbyte/pull/63982) | Update dependencies |
| 0.0.31 | 2025-07-12 | [63041](https://github.com/airbytehq/airbyte/pull/63041) | Update dependencies |
| 0.0.30 | 2025-07-05 | [62724](https://github.com/airbytehq/airbyte/pull/62724) | Update dependencies |
| 0.0.29 | 2025-06-28 | [62280](https://github.com/airbytehq/airbyte/pull/62280) | Update dependencies |
| 0.0.28 | 2025-06-21 | [61301](https://github.com/airbytehq/airbyte/pull/61301) | Update dependencies |
| 0.0.27 | 2025-05-25 | [60488](https://github.com/airbytehq/airbyte/pull/60488) | Update dependencies |
| 0.0.26 | 2025-05-10 | [60135](https://github.com/airbytehq/airbyte/pull/60135) | Update dependencies |
| 0.0.25 | 2025-05-04 | [59576](https://github.com/airbytehq/airbyte/pull/59576) | Update dependencies |
| 0.0.24 | 2025-04-27 | [58999](https://github.com/airbytehq/airbyte/pull/58999) | Update dependencies |
| 0.0.23 | 2025-04-19 | [58400](https://github.com/airbytehq/airbyte/pull/58400) | Update dependencies |
| 0.0.22 | 2025-04-12 | [57979](https://github.com/airbytehq/airbyte/pull/57979) | Update dependencies |
| 0.0.21 | 2025-04-05 | [57438](https://github.com/airbytehq/airbyte/pull/57438) | Update dependencies |
| 0.0.20 | 2025-03-29 | [56735](https://github.com/airbytehq/airbyte/pull/56735) | Update dependencies |
| 0.0.19 | 2025-03-22 | [56181](https://github.com/airbytehq/airbyte/pull/56181) | Update dependencies |
| 0.0.18 | 2025-03-08 | [55534](https://github.com/airbytehq/airbyte/pull/55534) | Update dependencies |
| 0.0.17 | 2025-03-01 | [55027](https://github.com/airbytehq/airbyte/pull/55027) | Update dependencies |
| 0.0.16 | 2025-02-23 | [54551](https://github.com/airbytehq/airbyte/pull/54551) | Update dependencies |
| 0.0.15 | 2025-02-15 | [53970](https://github.com/airbytehq/airbyte/pull/53970) | Update dependencies |
| 0.0.14 | 2025-02-08 | [53496](https://github.com/airbytehq/airbyte/pull/53496) | Update dependencies |
| 0.0.13 | 2025-02-01 | [52966](https://github.com/airbytehq/airbyte/pull/52966) | Update dependencies |
| 0.0.12 | 2025-01-25 | [52505](https://github.com/airbytehq/airbyte/pull/52505) | Update dependencies |
| 0.0.11 | 2025-01-18 | [51899](https://github.com/airbytehq/airbyte/pull/51899) | Update dependencies |
| 0.0.10 | 2025-01-11 | [51323](https://github.com/airbytehq/airbyte/pull/51323) | Update dependencies |
| 0.0.9 | 2024-12-28 | [50687](https://github.com/airbytehq/airbyte/pull/50687) | Update dependencies |
| 0.0.8 | 2024-12-21 | [50300](https://github.com/airbytehq/airbyte/pull/50300) | Update dependencies |
| 0.0.7 | 2024-12-14 | [49687](https://github.com/airbytehq/airbyte/pull/49687) | Update dependencies |
| 0.0.6 | 2024-12-12 | [49353](https://github.com/airbytehq/airbyte/pull/49353) | Update dependencies |
| 0.0.5 | 2024-12-11 | [49089](https://github.com/airbytehq/airbyte/pull/49089) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.4 | 2024-11-05 | [48353](https://github.com/airbytehq/airbyte/pull/48353) | Revert to source-declarative-manifest v5.17.0 |
| 0.0.3 | 2024-11-05 | [48328](https://github.com/airbytehq/airbyte/pull/48328) | Update dependencies |
| 0.0.2 | 2024-10-28 | [47581](https://github.com/airbytehq/airbyte/pull/47581) | Update dependencies |
| 0.0.1 | 2024-10-08 | | Initial release by [@parthiv11](https://github.com/parthiv11) via Connector Builder |

</details>
