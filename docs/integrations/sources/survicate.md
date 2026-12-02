# Survicate
This page contains the setup guide and reference information for the [Survicate](https://survicate.com/) source connector.

## Prerequisites
To set up the Survicate source connector with Airbyte, you'll need to create your API keys from theie settings page. Please refer `https://developers.survicate.com/data-export/setup/` for getting your api_key.

## Documentation reference:
Visit `https://developers.survicate.com/data-export/setup/` for API documentation

## Authentication setup
Refer `https://developers.survicate.com/data-export/setup/#authentication` for more details.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key.  |  |
| `start_date` | `string` | Start date.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| surveys | id | DefaultPaginator | ✅ |  ✅  |
| surveys_questions | id | DefaultPaginator | ✅ |  ❌  |
| surveys_responses | uuid | DefaultPaginator | ✅ |  ✅  |
| respondents_attributes |  | DefaultPaginator | ✅ |  ❌  |
| respondents_responses |  | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| ------------------ | ------------ | -- | ---------------- |
| 0.0.74 | 2026-12-02 | [XXXXX](https://github.com/airbytehq/airbyte/pull/XXXXX) | Follow `pagination_data` so syncs read past the first page; add `survey_id` to `surveys_questions` and `surveys_responses` |
| 0.0.73 | 2026-11-10 | [91732](https://github.com/airbytehq/airbyte/pull/91732) | Update dependencies |
| 0.0.72 | 2026-11-03 | [90943](https://github.com/airbytehq/airbyte/pull/90943) | Simplify error handling; no behavior change |
| 0.0.71 | 2026-11-03 | [90770](https://github.com/airbytehq/airbyte/pull/90770) | Update dependencies |
| 0.0.70 | 2026-10-20 | [89450](https://github.com/airbytehq/airbyte/pull/89450) | Update dependencies |
| 0.0.69 | 2026-10-13 | [88848](https://github.com/airbytehq/airbyte/pull/88848) | Update dependencies |
| 0.0.68 | 2026-10-06 | [88074](https://github.com/airbytehq/airbyte/pull/88074) | Update dependencies |
| 0.0.67 | 2026-09-29 | [87361](https://github.com/airbytehq/airbyte/pull/87361) | Update dependencies |
| 0.0.66 | 2026-09-22 | [86819](https://github.com/airbytehq/airbyte/pull/86819) | Update dependencies |
| 0.0.65 | 2026-09-15 | [86238](https://github.com/airbytehq/airbyte/pull/86238) | Update dependencies |
| 0.0.64 | 2026-09-08 | [85682](https://github.com/airbytehq/airbyte/pull/85682) | Update dependencies |
| 0.0.63 | 2026-08-18 | [84799](https://github.com/airbytehq/airbyte/pull/84799) | Update dependencies |
| 0.0.62 | 2026-08-11 | [84141](https://github.com/airbytehq/airbyte/pull/84141) | Update dependencies |
| 0.0.61 | 2026-08-04 | [83627](https://github.com/airbytehq/airbyte/pull/83627) | Update dependencies |
| 0.0.60 | 2026-07-28 | [83136](https://github.com/airbytehq/airbyte/pull/83136) | Update dependencies |
| 0.0.59 | 2026-07-21 | [82614](https://github.com/airbytehq/airbyte/pull/82614) | Update dependencies |
| 0.0.58 | 2026-07-14 | [82055](https://github.com/airbytehq/airbyte/pull/82055) | Update dependencies |
| 0.0.57 | 2026-06-30 | [81286](https://github.com/airbytehq/airbyte/pull/81286) | Update dependencies |
| 0.0.56 | 2026-06-23 | [80685](https://github.com/airbytehq/airbyte/pull/80685) | Update dependencies |
| 0.0.55 | 2026-06-16 | [80087](https://github.com/airbytehq/airbyte/pull/80087) | Update dependencies |
| 0.0.54 | 2026-06-09 | [79547](https://github.com/airbytehq/airbyte/pull/79547) | Update dependencies |
| 0.0.53 | 2026-06-02 | [79020](https://github.com/airbytehq/airbyte/pull/79020) | Update dependencies |
| 0.0.52 | 2026-04-28 | [77446](https://github.com/airbytehq/airbyte/pull/77446) | Update dependencies |
| 0.0.51 | 2026-04-21 | [75885](https://github.com/airbytehq/airbyte/pull/75885) | Update dependencies |
| 0.0.50 | 2026-03-24 | [75393](https://github.com/airbytehq/airbyte/pull/75393) | Update dependencies |
| 0.0.49 | 2026-03-10 | [74574](https://github.com/airbytehq/airbyte/pull/74574) | Update dependencies |
| 0.0.48 | 2026-02-24 | [73955](https://github.com/airbytehq/airbyte/pull/73955) | Update dependencies |
| 0.0.47 | 2026-02-17 | [73467](https://github.com/airbytehq/airbyte/pull/73467) | Update dependencies |
| 0.0.46 | 2026-02-10 | [72774](https://github.com/airbytehq/airbyte/pull/72774) | Update dependencies |
| 0.0.45 | 2026-01-20 | [72154](https://github.com/airbytehq/airbyte/pull/72154) | Update dependencies |
| 0.0.44 | 2026-01-14 | [71601](https://github.com/airbytehq/airbyte/pull/71601) | Update dependencies |
| 0.0.43 | 2025-12-18 | [70620](https://github.com/airbytehq/airbyte/pull/70620) | Update dependencies |
| 0.0.42 | 2025-11-25 | [70058](https://github.com/airbytehq/airbyte/pull/70058) | Update dependencies |
| 0.0.41 | 2025-11-18 | [69558](https://github.com/airbytehq/airbyte/pull/69558) | Update dependencies |
| 0.0.40 | 2025-10-29 | [68987](https://github.com/airbytehq/airbyte/pull/68987) | Update dependencies |
| 0.0.39 | 2025-10-21 | [68496](https://github.com/airbytehq/airbyte/pull/68496) | Update dependencies |
| 0.0.38 | 2025-10-14 | [67873](https://github.com/airbytehq/airbyte/pull/67873) | Update dependencies |
| 0.0.37 | 2025-10-07 | [67464](https://github.com/airbytehq/airbyte/pull/67464) | Update dependencies |
| 0.0.36 | 2025-09-30 | [66882](https://github.com/airbytehq/airbyte/pull/66882) | Update dependencies |
| 0.0.35 | 2025-09-23 | [66368](https://github.com/airbytehq/airbyte/pull/66368) | Update dependencies |
| 0.0.34 | 2025-09-09 | [65693](https://github.com/airbytehq/airbyte/pull/65693) | Update dependencies |
| 0.0.33 | 2025-08-24 | [65453](https://github.com/airbytehq/airbyte/pull/65453) | Update dependencies |
| 0.0.32 | 2025-08-16 | [65015](https://github.com/airbytehq/airbyte/pull/65015) | Update dependencies |
| 0.0.31 | 2025-08-02 | [64459](https://github.com/airbytehq/airbyte/pull/64459) | Update dependencies |
| 0.0.30 | 2025-07-19 | [63621](https://github.com/airbytehq/airbyte/pull/63621) | Update dependencies |
| 0.0.29 | 2025-07-12 | [63090](https://github.com/airbytehq/airbyte/pull/63090) | Update dependencies |
| 0.0.28 | 2025-07-05 | [62681](https://github.com/airbytehq/airbyte/pull/62681) | Update dependencies |
| 0.0.27 | 2025-06-28 | [61459](https://github.com/airbytehq/airbyte/pull/61459) | Update dependencies |
| 0.0.26 | 2025-05-24 | [60508](https://github.com/airbytehq/airbyte/pull/60508) | Update dependencies |
| 0.0.25 | 2025-05-10 | [60178](https://github.com/airbytehq/airbyte/pull/60178) | Update dependencies |
| 0.0.24 | 2025-05-04 | [59577](https://github.com/airbytehq/airbyte/pull/59577) | Update dependencies |
| 0.0.23 | 2025-04-24 | [58084](https://github.com/airbytehq/airbyte/pull/58084) | Fix `respondents_attributes` stream |
| 0.0.22 | 2025-04-27 | [58981](https://github.com/airbytehq/airbyte/pull/58981) | Update dependencies |
| 0.0.21 | 2025-04-19 | [58424](https://github.com/airbytehq/airbyte/pull/58424) | Update dependencies |
| 0.0.20 | 2025-04-12 | [57949](https://github.com/airbytehq/airbyte/pull/57949) | Update dependencies |
| 0.0.19 | 2025-04-05 | [57436](https://github.com/airbytehq/airbyte/pull/57436) | Update dependencies |
| 0.0.18 | 2025-03-29 | [56865](https://github.com/airbytehq/airbyte/pull/56865) | Update dependencies |
| 0.0.17 | 2025-03-22 | [56307](https://github.com/airbytehq/airbyte/pull/56307) | Update dependencies |
| 0.0.16 | 2025-03-08 | [55581](https://github.com/airbytehq/airbyte/pull/55581) | Update dependencies |
| 0.0.15 | 2025-03-01 | [54545](https://github.com/airbytehq/airbyte/pull/54545) | Update dependencies |
| 0.0.14 | 2025-02-15 | [54052](https://github.com/airbytehq/airbyte/pull/54052) | Update dependencies |
| 0.0.13 | 2025-02-08 | [53565](https://github.com/airbytehq/airbyte/pull/53565) | Update dependencies |
| 0.0.12 | 2025-02-01 | [53101](https://github.com/airbytehq/airbyte/pull/53101) | Update dependencies |
| 0.0.11 | 2025-01-25 | [52397](https://github.com/airbytehq/airbyte/pull/52397) | Update dependencies |
| 0.0.10 | 2025-01-18 | [51954](https://github.com/airbytehq/airbyte/pull/51954) | Update dependencies |
| 0.0.9 | 2025-01-11 | [51457](https://github.com/airbytehq/airbyte/pull/51457) | Update dependencies |
| 0.0.8 | 2024-12-28 | [50801](https://github.com/airbytehq/airbyte/pull/50801) | Update dependencies |
| 0.0.7 | 2024-12-21 | [50313](https://github.com/airbytehq/airbyte/pull/50313) | Update dependencies |
| 0.0.6 | 2024-12-14 | [49747](https://github.com/airbytehq/airbyte/pull/49747) | Update dependencies |
| 0.0.5 | 2024-12-12 | [49420](https://github.com/airbytehq/airbyte/pull/49420) | Update dependencies |
| 0.0.4 | 2024-11-04 | [48278](https://github.com/airbytehq/airbyte/pull/48278) | Update dependencies |
| 0.0.3 | 2024-10-29 | [47884](https://github.com/airbytehq/airbyte/pull/47884) | Update dependencies |
| 0.0.2 | 2024-10-28 | [47494](https://github.com/airbytehq/airbyte/pull/47494) | Update dependencies |
| 0.0.1 | 2024-09-05 | [45163](https://github.com/airbytehq/airbyte/pull/45163) | Initial release by [@btkcodedev](https://github.com/btkcodedev) via Connector Builder |

</details>
