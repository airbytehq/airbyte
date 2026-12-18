# Glassfrog

## Sync overview

The Glassfrog source supports only Full Refresh syncs. This source can sync data for the [Glassfrog API](https://documenter.getpostman.com/view/1014385/glassfrog-api-v3/2SJViY).

This Source Connector is based on the [Airbyte CDK](https://docs.airbyte.com/connector-development/cdk-python).

### Output schema

This Source is capable of syncing the following Streams:

- [Assignments](https://documenter.getpostman.com/view/1014385/glassfrog-api-v3/2SJViY#db2934bd-8c07-1951-b273-51fbc2dc6422)
- [Checklist items](https://documenter.getpostman.com/view/1014385/glassfrog-api-v3/2SJViY#a81716d4-b492-79ff-1348-9048fd9dc527)
- [Circles](https://documenter.getpostman.com/view/1014385/glassfrog-api-v3/2SJViY#ed696857-c3d8-fba1-a174-fbe63de07798)
- [Custom fields](https://documenter.getpostman.com/view/1014385/glassfrog-api-v3/2SJViY#901f8ec2-a986-0291-2fa2-281c16622107)
- [Metrics](https://documenter.getpostman.com/view/1014385/glassfrog-api-v3/2SJViY#00d4f5fb-d6e5-5521-a77d-bdce50a9fb84)
- [People](https://documenter.getpostman.com/view/1014385/glassfrog-api-v3/2SJViY#78b74b9f-72b7-63fc-a18c-18518932944b)
- [Projects](https://documenter.getpostman.com/view/1014385/glassfrog-api-v3/2SJViY#110bde88-a319-ae9c-077a-9752fd2f0843)
- [Roles](https://documenter.getpostman.com/view/1014385/glassfrog-api-v3/2SJViY#d1f31f7a-1d42-8c86-be1d-a36e640bf993)

### Data type mapping

| Integration Type | Airbyte Type | Notes |
| :--------------- | :----------- | :---- |
| `string`         | `string`     |       |
| `number`         | `number`     |       |
| `array`          | `array`      |       |
| `object`         | `object`     |       |

### Features

| Feature                   | Supported?\(Yes/No\) | Notes |
| :------------------------ | :------------------- | :---- |
| Full Refresh Sync         | Yes                  |       |
| Incremental - Append Sync | No                   |       |
| Namespaces                | No                   |       |

## Getting started

1. Sign in at `app.glassfrog.com`.
2. Go to `Profile & Settings`.
3. In the API tab, enter the label for your new API key (e.g. `Airbyte`) and click on the button `Create new API Key`.
4. Use the created secret key to configure your source!

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                                         |
| :------ | :--------- | :------------------------------------------------------- | :------------------------------------------------------------------------------ |
| 0.3.71 | 2026-11-17 | [93201](https://github.com/airbytehq/airbyte/pull/93201) | Update dependencies |
| 0.3.70 | 2026-11-10 | [91510](https://github.com/airbytehq/airbyte/pull/91510) | Update dependencies |
| 0.3.69 | 2026-11-03 | [90578](https://github.com/airbytehq/airbyte/pull/90578) | Update dependencies |
| 0.3.68 | 2026-10-27 | [89915](https://github.com/airbytehq/airbyte/pull/89915) | Update dependencies |
| 0.3.67 | 2026-10-20 | [89225](https://github.com/airbytehq/airbyte/pull/89225) | Update dependencies |
| 0.3.66 | 2026-10-13 | [88619](https://github.com/airbytehq/airbyte/pull/88619) | Update dependencies |
| 0.3.65 | 2026-10-06 | [87848](https://github.com/airbytehq/airbyte/pull/87848) | Update dependencies |
| 0.3.64 | 2026-09-29 | [87184](https://github.com/airbytehq/airbyte/pull/87184) | Update dependencies |
| 0.3.63 | 2026-09-22 | [86640](https://github.com/airbytehq/airbyte/pull/86640) | Update dependencies |
| 0.3.62 | 2026-09-15 | [86019](https://github.com/airbytehq/airbyte/pull/86019) | Update dependencies |
| 0.3.61 | 2026-09-08 | [85472](https://github.com/airbytehq/airbyte/pull/85472) | Update dependencies |
| 0.3.60 | 2026-08-18 | [84573](https://github.com/airbytehq/airbyte/pull/84573) | Update dependencies |
| 0.3.59 | 2026-08-11 | [83945](https://github.com/airbytehq/airbyte/pull/83945) | Update dependencies |
| 0.3.58 | 2026-08-04 | [83452](https://github.com/airbytehq/airbyte/pull/83452) | Update dependencies |
| 0.3.57 | 2026-07-28 | [82932](https://github.com/airbytehq/airbyte/pull/82932) | Update dependencies |
| 0.3.56 | 2026-07-21 | [82432](https://github.com/airbytehq/airbyte/pull/82432) | Update dependencies |
| 0.3.55 | 2026-07-14 | [81812](https://github.com/airbytehq/airbyte/pull/81812) | Update dependencies |
| 0.3.54 | 2026-06-30 | [81052](https://github.com/airbytehq/airbyte/pull/81052) | Update dependencies |
| 0.3.53 | 2026-06-23 | [80475](https://github.com/airbytehq/airbyte/pull/80475) | Update dependencies |
| 0.3.52 | 2026-06-16 | [79870](https://github.com/airbytehq/airbyte/pull/79870) | Update dependencies |
| 0.3.51 | 2026-06-09 | [79297](https://github.com/airbytehq/airbyte/pull/79297) | Update dependencies |
| 0.3.50 | 2026-06-02 | [78727](https://github.com/airbytehq/airbyte/pull/78727) | Update dependencies |
| 0.3.49 | 2026-04-28 | [77239](https://github.com/airbytehq/airbyte/pull/77239) | Update dependencies |
| 0.3.48 | 2026-04-21 | [75691](https://github.com/airbytehq/airbyte/pull/75691) | Update dependencies |
| 0.3.47 | 2026-03-17 | [74566](https://github.com/airbytehq/airbyte/pull/74566) | Update dependencies |
| 0.3.46 | 2026-02-24 | [73753](https://github.com/airbytehq/airbyte/pull/73753) | Update dependencies |
| 0.3.45 | 2026-02-03 | [72598](https://github.com/airbytehq/airbyte/pull/72598) | Update dependencies |
| 0.3.44 | 2026-01-20 | [71976](https://github.com/airbytehq/airbyte/pull/71976) | Update dependencies |
| 0.3.43 | 2026-01-14 | [71409](https://github.com/airbytehq/airbyte/pull/71409) | Update dependencies |
| 0.3.42 | 2025-12-18 | [70673](https://github.com/airbytehq/airbyte/pull/70673) | Update dependencies |
| 0.3.41 | 2025-11-25 | [69896](https://github.com/airbytehq/airbyte/pull/69896) | Update dependencies |
| 0.3.40 | 2025-11-18 | [69385](https://github.com/airbytehq/airbyte/pull/69385) | Update dependencies |
| 0.3.39 | 2025-10-29 | [69043](https://github.com/airbytehq/airbyte/pull/69043) | Update dependencies |
| 0.3.38 | 2025-10-21 | [68317](https://github.com/airbytehq/airbyte/pull/68317) | Update dependencies |
| 0.3.37 | 2025-10-14 | [68016](https://github.com/airbytehq/airbyte/pull/68016) | Update dependencies |
| 0.3.36 | 2025-10-07 | [67264](https://github.com/airbytehq/airbyte/pull/67264) | Update dependencies |
| 0.3.35 | 2025-09-30 | [66295](https://github.com/airbytehq/airbyte/pull/66295) | Update dependencies |
| 0.3.34 | 2025-09-09 | [65898](https://github.com/airbytehq/airbyte/pull/65898) | Update dependencies |
| 0.3.33 | 2025-08-23 | [65344](https://github.com/airbytehq/airbyte/pull/65344) | Update dependencies |
| 0.3.32 | 2025-08-09 | [64596](https://github.com/airbytehq/airbyte/pull/64596) | Update dependencies |
| 0.3.31 | 2025-08-02 | [64304](https://github.com/airbytehq/airbyte/pull/64304) | Update dependencies |
| 0.3.30 | 2025-07-26 | [63907](https://github.com/airbytehq/airbyte/pull/63907) | Update dependencies |
| 0.3.29 | 2025-07-19 | [63501](https://github.com/airbytehq/airbyte/pull/63501) | Update dependencies |
| 0.3.28 | 2025-07-12 | [63106](https://github.com/airbytehq/airbyte/pull/63106) | Update dependencies |
| 0.3.27 | 2025-07-05 | [62590](https://github.com/airbytehq/airbyte/pull/62590) | Update dependencies |
| 0.3.26 | 2025-06-28 | [62182](https://github.com/airbytehq/airbyte/pull/62182) | Update dependencies |
| 0.3.25 | 2025-06-21 | [61797](https://github.com/airbytehq/airbyte/pull/61797) | Update dependencies |
| 0.3.24 | 2025-06-14 | [61115](https://github.com/airbytehq/airbyte/pull/61115) | Update dependencies |
| 0.3.23 | 2025-05-24 | [59802](https://github.com/airbytehq/airbyte/pull/59802) | Update dependencies |
| 0.3.22 | 2025-05-03 | [59237](https://github.com/airbytehq/airbyte/pull/59237) | Update dependencies |
| 0.3.21 | 2025-04-26 | [58882](https://github.com/airbytehq/airbyte/pull/58882) | Update dependencies |
| 0.3.20 | 2025-04-19 | [58178](https://github.com/airbytehq/airbyte/pull/58178) | Update dependencies |
| 0.3.19 | 2025-04-12 | [57741](https://github.com/airbytehq/airbyte/pull/57741) | Update dependencies |
| 0.3.18 | 2025-04-05 | [57200](https://github.com/airbytehq/airbyte/pull/57200) | Update dependencies |
| 0.3.17 | 2025-03-29 | [56509](https://github.com/airbytehq/airbyte/pull/56509) | Update dependencies |
| 0.3.16 | 2025-03-22 | [55920](https://github.com/airbytehq/airbyte/pull/55920) | Update dependencies |
| 0.3.15 | 2025-03-08 | [55271](https://github.com/airbytehq/airbyte/pull/55271) | Update dependencies |
| 0.3.14 | 2025-03-01 | [54952](https://github.com/airbytehq/airbyte/pull/54952) | Update dependencies |
| 0.3.13 | 2025-02-22 | [54397](https://github.com/airbytehq/airbyte/pull/54397) | Update dependencies |
| 0.3.12 | 2025-02-15 | [53714](https://github.com/airbytehq/airbyte/pull/53714) | Update dependencies |
| 0.3.11 | 2025-02-08 | [53328](https://github.com/airbytehq/airbyte/pull/53328) | Update dependencies |
| 0.3.10 | 2025-02-01 | [52828](https://github.com/airbytehq/airbyte/pull/52828) | Update dependencies |
| 0.3.9 | 2025-01-25 | [52369](https://github.com/airbytehq/airbyte/pull/52369) | Update dependencies |
| 0.3.8 | 2025-01-18 | [51658](https://github.com/airbytehq/airbyte/pull/51658) | Update dependencies |
| 0.3.7 | 2025-01-11 | [51101](https://github.com/airbytehq/airbyte/pull/51101) | Update dependencies |
| 0.3.6 | 2024-12-28 | [50543](https://github.com/airbytehq/airbyte/pull/50543) | Update dependencies |
| 0.3.5 | 2024-12-21 | [50052](https://github.com/airbytehq/airbyte/pull/50052) | Update dependencies |
| 0.3.4 | 2024-12-14 | [49471](https://github.com/airbytehq/airbyte/pull/49471) | Update dependencies |
| 0.3.3 | 2024-12-12 | [47782](https://github.com/airbytehq/airbyte/pull/47782) | Update dependencies |
| 0.3.2 | 2024-10-28 | [47519](https://github.com/airbytehq/airbyte/pull/47519) | Update dependencies |
| 0.3.1 | 2024-08-16 | [44196](https://github.com/airbytehq/airbyte/pull/44196) | Bump source-declarative-manifest version |
| 0.3.0 | 2024-08-15 | [44146](https://github.com/airbytehq/airbyte/pull/44146) | Refactor connector to manifest-only format |
| 0.2.15 | 2024-08-10 | [43676](https://github.com/airbytehq/airbyte/pull/43676) | Update dependencies |
| 0.2.14 | 2024-08-03 | [43261](https://github.com/airbytehq/airbyte/pull/43261) | Update dependencies |
| 0.2.13 | 2024-07-27 | [42636](https://github.com/airbytehq/airbyte/pull/42636) | Update dependencies |
| 0.2.12 | 2024-07-20 | [41866](https://github.com/airbytehq/airbyte/pull/41866) | Update dependencies |
| 0.2.11 | 2024-07-10 | [41400](https://github.com/airbytehq/airbyte/pull/41400) | Update dependencies |
| 0.2.10 | 2024-07-09 | [41169](https://github.com/airbytehq/airbyte/pull/41169) | Update dependencies |
| 0.2.9 | 2024-07-06 | [40925](https://github.com/airbytehq/airbyte/pull/40925) | Update dependencies |
| 0.2.8 | 2024-06-25 | [40279](https://github.com/airbytehq/airbyte/pull/40279) | Update dependencies |
| 0.2.7 | 2024-06-22 | [40135](https://github.com/airbytehq/airbyte/pull/40135) | Update dependencies |
| 0.2.6 | 2024-06-04 | [39056](https://github.com/airbytehq/airbyte/pull/39056) | [autopull] Upgrade base image to v1.2.1 |
| 0.2.5 | 2024-05-20 | [38323](https://github.com/airbytehq/airbyte/pull/38323) | Make compatibility with builder |
| 0.2.4 | 2024-04-19 | [37167](https://github.com/airbytehq/airbyte/pull/37167) | Updating to 0.80.0 CDK |
| 0.2.3 | 2024-04-18 | [37167](https://github.com/airbytehq/airbyte/pull/37167) | Manage dependencies with Poetry. |
| 0.2.2 | 2024-04-15 | [37167](https://github.com/airbytehq/airbyte/pull/37167) | Base image migration: remove Dockerfile and use the python-connector-base image |
| 0.2.1 | 2024-04-12 | [37167](https://github.com/airbytehq/airbyte/pull/37167) | schema descriptions |
| 0.2.0 | 2023-08-10 | [29306](https://github.com/airbytehq/airbyte/pull/29306) | Migrated to LowCode CDK |
| 0.1.1 | 2023-08-15 | [13868](https://github.com/airbytehq/airbyte/pull/13868) | Fix schema and tests |
| 0.1.0 | 2022-06-16 | [13868](https://github.com/airbytehq/airbyte/pull/13868) | Add Native Glassfrog Source Connector |

</details>
