# Buzzsprout
This page contains the setup guide and reference information for the [Buzzsprout](https://www.buzzsprout.com/) source connector.

## Documentation reference:
Visit `https://github.com/buzzsprout/buzzsprout-api/tree/master/sections` for API documentation

## Authentication setup
`Source-buzzsprout` uses API keys and podcast id for its authentication,
Visit `https://www.buzzsprout.com/my/profile/api` for getting api key and podcast id
Visit `https://github.com/buzzsprout/buzzsprout-api/tree/master?tab=readme-ov-file#authentication` for knowing more about authentication.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key.  |  |
| `podcast_id` | `string` | Podcast ID. Podcast ID found in `my/profile/api` |  |
| `start_date` | `string` | Start date.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| episodes | id | No pagination | ✅ |  ✅  |
| podcasts | id | No pagination | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| ------------------ | ------------ | --- | ---------------- |
| 0.0.70 | 2026-12-08 | [94303](https://github.com/airbytehq/airbyte/pull/94303) | Validate `podcast_id` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.69 | 2026-11-17 | [93097](https://github.com/airbytehq/airbyte/pull/93097) | Update dependencies |
| 0.0.68 | 2026-11-10 | [91371](https://github.com/airbytehq/airbyte/pull/91371) | Update dependencies |
| 0.0.67 | 2026-11-03 | [90337](https://github.com/airbytehq/airbyte/pull/90337) | Simplify rate-limit error handling configuration with no change in retry behavior |
| 0.0.66 | 2026-11-03 | [90477](https://github.com/airbytehq/airbyte/pull/90477) | Update dependencies |
| 0.0.65 | 2026-10-27 | [89787](https://github.com/airbytehq/airbyte/pull/89787) | Update dependencies |
| 0.0.64 | 2026-10-20 | [89130](https://github.com/airbytehq/airbyte/pull/89130) | Update dependencies |
| 0.0.63 | 2026-10-13 | [88543](https://github.com/airbytehq/airbyte/pull/88543) | Update dependencies |
| 0.0.62 | 2026-10-06 | [87760](https://github.com/airbytehq/airbyte/pull/87760) | Update dependencies |
| 0.0.61 | 2026-09-29 | [87076](https://github.com/airbytehq/airbyte/pull/87076) | Update dependencies |
| 0.0.60 | 2026-09-22 | [86522](https://github.com/airbytehq/airbyte/pull/86522) | Update dependencies |
| 0.0.59 | 2026-09-15 | [85973](https://github.com/airbytehq/airbyte/pull/85973) | Update dependencies |
| 0.0.58 | 2026-09-08 | [84496](https://github.com/airbytehq/airbyte/pull/84496) | Update dependencies |
| 0.0.57 | 2026-08-11 | [83851](https://github.com/airbytehq/airbyte/pull/83851) | Update dependencies |
| 0.0.56 | 2026-08-04 | [83376](https://github.com/airbytehq/airbyte/pull/83376) | Update dependencies |
| 0.0.55 | 2026-07-28 | [82837](https://github.com/airbytehq/airbyte/pull/82837) | Update dependencies |
| 0.0.54 | 2026-07-21 | [82329](https://github.com/airbytehq/airbyte/pull/82329) | Update dependencies |
| 0.0.53 | 2026-07-14 | [81726](https://github.com/airbytehq/airbyte/pull/81726) | Update dependencies |
| 0.0.52 | 2026-06-30 | [80975](https://github.com/airbytehq/airbyte/pull/80975) | Update dependencies |
| 0.0.51 | 2026-06-23 | [80385](https://github.com/airbytehq/airbyte/pull/80385) | Update dependencies |
| 0.0.50 | 2026-06-16 | [79784](https://github.com/airbytehq/airbyte/pull/79784) | Update dependencies |
| 0.0.49 | 2026-06-09 | [79231](https://github.com/airbytehq/airbyte/pull/79231) | Update dependencies |
| 0.0.48 | 2026-06-02 | [78562](https://github.com/airbytehq/airbyte/pull/78562) | Update dependencies |
| 0.0.47 | 2026-04-28 | [77193](https://github.com/airbytehq/airbyte/pull/77193) | Update dependencies |
| 0.0.46 | 2026-04-21 | [76535](https://github.com/airbytehq/airbyte/pull/76535) | Update dependencies |
| 0.0.45 | 2026-03-31 | [75686](https://github.com/airbytehq/airbyte/pull/75686) | Update dependencies |
| 0.0.44 | 2026-03-24 | [75320](https://github.com/airbytehq/airbyte/pull/75320) | Update dependencies |
| 0.0.43 | 2026-03-10 | [74633](https://github.com/airbytehq/airbyte/pull/74633) | Update dependencies |
| 0.0.42 | 2026-03-03 | [74216](https://github.com/airbytehq/airbyte/pull/74216) | Update dependencies |
| 0.0.41 | 2026-02-03 | [72079](https://github.com/airbytehq/airbyte/pull/72079) | Update dependencies |
| 0.0.40 | 2026-01-14 | [71458](https://github.com/airbytehq/airbyte/pull/71458) | Update dependencies |
| 0.0.39 | 2025-12-18 | [70659](https://github.com/airbytehq/airbyte/pull/70659) | Update dependencies |
| 0.0.38 | 2025-11-25 | [69953](https://github.com/airbytehq/airbyte/pull/69953) | Update dependencies |
| 0.0.37 | 2025-11-18 | [69465](https://github.com/airbytehq/airbyte/pull/69465) | Update dependencies |
| 0.0.36 | 2025-10-29 | [68706](https://github.com/airbytehq/airbyte/pull/68706) | Update dependencies |
| 0.0.35 | 2025-10-21 | [68242](https://github.com/airbytehq/airbyte/pull/68242) | Update dependencies |
| 0.0.34 | 2025-10-14 | [67817](https://github.com/airbytehq/airbyte/pull/67817) | Update dependencies |
| 0.0.33 | 2025-10-07 | [67203](https://github.com/airbytehq/airbyte/pull/67203) | Update dependencies |
| 0.0.32 | 2025-09-30 | [66318](https://github.com/airbytehq/airbyte/pull/66318) | Update dependencies |
| 0.0.31 | 2025-09-09 | [65642](https://github.com/airbytehq/airbyte/pull/65642) | Update dependencies |
| 0.0.30 | 2025-07-26 | [63789](https://github.com/airbytehq/airbyte/pull/63789) | Update dependencies |
| 0.0.29 | 2025-07-12 | [63082](https://github.com/airbytehq/airbyte/pull/63082) | Update dependencies |
| 0.0.28 | 2025-07-05 | [62541](https://github.com/airbytehq/airbyte/pull/62541) | Update dependencies |
| 0.0.27 | 2025-06-15 | [61451](https://github.com/airbytehq/airbyte/pull/61451) | Update dependencies |
| 0.0.26 | 2025-05-24 | [60628](https://github.com/airbytehq/airbyte/pull/60628) | Update dependencies |
| 0.0.25 | 2025-05-10 | [59900](https://github.com/airbytehq/airbyte/pull/59900) | Update dependencies |
| 0.0.24 | 2025-05-03 | [58689](https://github.com/airbytehq/airbyte/pull/58689) | Update dependencies |
| 0.0.23 | 2025-04-19 | [58270](https://github.com/airbytehq/airbyte/pull/58270) | Update dependencies |
| 0.0.22 | 2025-04-12 | [57647](https://github.com/airbytehq/airbyte/pull/57647) | Update dependencies |
| 0.0.21 | 2025-04-05 | [57189](https://github.com/airbytehq/airbyte/pull/57189) | Update dependencies |
| 0.0.20 | 2025-03-29 | [56628](https://github.com/airbytehq/airbyte/pull/56628) | Update dependencies |
| 0.0.19 | 2025-03-22 | [56116](https://github.com/airbytehq/airbyte/pull/56116) | Update dependencies |
| 0.0.18 | 2025-03-08 | [55395](https://github.com/airbytehq/airbyte/pull/55395) | Update dependencies |
| 0.0.17 | 2025-03-01 | [54893](https://github.com/airbytehq/airbyte/pull/54893) | Update dependencies |
| 0.0.16 | 2025-02-22 | [54283](https://github.com/airbytehq/airbyte/pull/54283) | Update dependencies |
| 0.0.15 | 2025-02-15 | [53935](https://github.com/airbytehq/airbyte/pull/53935) | Update dependencies |
| 0.0.14 | 2025-02-08 | [53390](https://github.com/airbytehq/airbyte/pull/53390) | Update dependencies |
| 0.0.13 | 2025-02-01 | [52931](https://github.com/airbytehq/airbyte/pull/52931) | Update dependencies |
| 0.0.12 | 2025-01-25 | [52212](https://github.com/airbytehq/airbyte/pull/52212) | Update dependencies |
| 0.0.11 | 2025-01-18 | [51766](https://github.com/airbytehq/airbyte/pull/51766) | Update dependencies |
| 0.0.10 | 2025-01-11 | [51284](https://github.com/airbytehq/airbyte/pull/51284) | Update dependencies |
| 0.0.9 | 2024-12-28 | [50479](https://github.com/airbytehq/airbyte/pull/50479) | Update dependencies |
| 0.0.8 | 2024-12-21 | [50153](https://github.com/airbytehq/airbyte/pull/50153) | Update dependencies |
| 0.0.7 | 2024-12-14 | [49564](https://github.com/airbytehq/airbyte/pull/49564) | Update dependencies |
| 0.0.6 | 2024-12-12 | [49278](https://github.com/airbytehq/airbyte/pull/49278) | Update dependencies |
| 0.0.5 | 2024-12-11 | [49029](https://github.com/airbytehq/airbyte/pull/49029) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.4 | 2024-11-04 | [48228](https://github.com/airbytehq/airbyte/pull/48228) | Update dependencies |
| 0.0.3 | 2024-10-29 | [47747](https://github.com/airbytehq/airbyte/pull/47747) | Update dependencies |
| 0.0.2 | 2024-10-28 | [47645](https://github.com/airbytehq/airbyte/pull/47645) | Update dependencies |
| 0.0.1 | 2024-09-16 | [45608](https://github.com/airbytehq/airbyte/pull/45608) | Initial release by [@btkcodedev](https://github.com/btkcodedev) via Connector Builder |

</details>
