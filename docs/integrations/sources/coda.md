# Coda

This page contains the setup guide and reference information for the Coda source connector.

## Prerequisites

You can find or create authentication tokens within [Coda](https://coda.io/account#apiSettings).

## Setup guide

## Step 1: Set up the Coda connector in Airbyte

### For Airbyte Cloud:

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. In the left navigation bar, click **Sources**. In the top-right corner, click **+new source**.
3. On the Set up the source page, enter the name for the Coda connector and select **Coda** from the Source type dropdown.
4. Enter your `auth_token` - Coda Authentication Token with the necessary permissions \(described below\).
5. Enter your `doc_id` - Document id for a specific document created on Coda. You can check it under [Advanced Settings](https://coda.io/account)
   by exporting data and copying the id in doc_manifest.json from the downloaded zip.
6. Click **Set up source**.

### For Airbyte OSS:

1. Navigate to the Airbyte Open Source dashboard.
2. Set the name for your source.
3. Enter your `auth_token` - Coda Authentication Token with the necessary permissions \(described below\).
4. Enter your `doc_id` - Document id for a specific document created on Coda. You can check it under [Advanced Settings](https://coda.io/account)
   by exporting data and copying the id in doc_manifest.json from the downloaded zip.
5. Click **Set up source**.

## Supported sync modes

The Coda source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

| Feature           | Supported? |
| :---------------- | :--------- |
| Full Refresh Sync | Yes        |
| Incremental Sync  | No         |
| SSL connection    | No         |
| Namespaces        | No         |

## Supported Streams

- [Docs](https://coda.io/developers/apis/v1#tag/Docs/operation/listDocs)
- [Permissions](https://coda.io/developers/apis/v1#tag/Permissions/operation/getPermissions)
- [Categories](https://coda.io/developers/apis/v1#tag/Publishing/operation/listCategories)
- [Pages](https://coda.io/developers/apis/v1#tag/Pages/operation/listPages)
- [Tables](https://coda.io/developers/apis/v1#tag/Tables/operation/listTables)
- [Formulas](https://coda.io/developers/apis/v1#tag/Formulas/operation/listFormulas)
- [Controls](https://coda.io/developers/apis/v1#tag/Controls/operation/listControls)
- [Rows](https://coda.io/developers/apis/v1#tag/Rows/operation/listRows)
- [Content](https://coda.io/developers/apis/v1#tag/Pages/operation/listPageContent) - Page content elements

## Data type map

| Integration Type | Airbyte Type |
| :--------------- | :----------- |
| `string`         | `string`     |
| `integer`        | `number`     |
| `array`          | `array`      |
| `object`         | `object`     |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                                                                     |
| :------ | :--------- | :------------------------------------------------------- |:------------------------------------------------------------------------------------------------------------|
| 1.4.14 | 2026-11-17 | [93135](https://github.com/airbytehq/airbyte/pull/93135) | Update dependencies |
| 1.4.13 | 2026-11-10 | [91418](https://github.com/airbytehq/airbyte/pull/91418) | Update dependencies |
| 1.4.12 | 2026-11-03 | [90503](https://github.com/airbytehq/airbyte/pull/90503) | Update dependencies |
| 1.4.11 | 2026-10-27 | [89822](https://github.com/airbytehq/airbyte/pull/89822) | Update dependencies |
| 1.4.10 | 2026-10-20 | [89151](https://github.com/airbytehq/airbyte/pull/89151) | Update dependencies |
| 1.4.9 | 2026-10-13 | [88570](https://github.com/airbytehq/airbyte/pull/88570) | Update dependencies |
| 1.4.8 | 2026-10-06 | [87787](https://github.com/airbytehq/airbyte/pull/87787) | Update dependencies |
| 1.4.7 | 2026-09-29 | [87107](https://github.com/airbytehq/airbyte/pull/87107) | Update dependencies |
| 1.4.6 | 2026-09-22 | [86587](https://github.com/airbytehq/airbyte/pull/86587) | Update dependencies |
| 1.4.5 | 2026-09-15 | [85987](https://github.com/airbytehq/airbyte/pull/85987) | Update dependencies |
| 1.4.4 | 2026-09-08 | [85413](https://github.com/airbytehq/airbyte/pull/85413) | Update dependencies |
| 1.4.3 | 2026-08-18 | [84534](https://github.com/airbytehq/airbyte/pull/84534) | Update dependencies |
| 1.4.2 | 2026-08-11 | [83891](https://github.com/airbytehq/airbyte/pull/83891) | Update dependencies |
| 1.4.1 | 2026-08-04 | [83415](https://github.com/airbytehq/airbyte/pull/83415) | Update dependencies |
| 1.4.0 | 2026-07-28 | [83219](https://github.com/airbytehq/airbyte/pull/83219) | Add `content` stream |
| 1.3.58 | 2026-07-28 | [82857](https://github.com/airbytehq/airbyte/pull/82857) | Update dependencies |
| 1.3.57 | 2026-07-21 | [82350](https://github.com/airbytehq/airbyte/pull/82350) | Update dependencies |
| 1.3.56 | 2026-07-14 | [81753](https://github.com/airbytehq/airbyte/pull/81753) | Update dependencies |
| 1.3.55 | 2026-06-30 | [81026](https://github.com/airbytehq/airbyte/pull/81026) | Update dependencies |
| 1.3.54 | 2026-06-23 | [80392](https://github.com/airbytehq/airbyte/pull/80392) | Update dependencies |
| 1.3.53 | 2026-06-16 | [79775](https://github.com/airbytehq/airbyte/pull/79775) | Update dependencies |
| 1.3.52 | 2026-06-09 | [79256](https://github.com/airbytehq/airbyte/pull/79256) | Update dependencies |
| 1.3.51 | 2026-06-02 | [78636](https://github.com/airbytehq/airbyte/pull/78636) | Update dependencies |
| 1.3.50 | 2026-04-28 | [77217](https://github.com/airbytehq/airbyte/pull/77217) | Update dependencies |
| 1.3.49 | 2026-04-21 | [76552](https://github.com/airbytehq/airbyte/pull/76552) | Update dependencies |
| 1.3.48 | 2026-03-17 | [75068](https://github.com/airbytehq/airbyte/pull/75068) | Update dependencies |
| 1.3.47 | 2026-02-24 | [73803](https://github.com/airbytehq/airbyte/pull/73803) | Update dependencies |
| 1.3.46 | 2026-02-17 | [73451](https://github.com/airbytehq/airbyte/pull/73451) | Update dependencies |
| 1.3.45 | 2026-02-10 | [72992](https://github.com/airbytehq/airbyte/pull/72992) | Update dependencies |
| 1.3.44 | 2026-01-20 | [72146](https://github.com/airbytehq/airbyte/pull/72146) | Update dependencies |
| 1.3.43 | 2026-01-14 | [71726](https://github.com/airbytehq/airbyte/pull/71726) | Update dependencies |
| 1.3.42 | 2025-12-18 | [70663](https://github.com/airbytehq/airbyte/pull/70663) | Update dependencies |
| 1.3.41 | 2025-11-25 | [69930](https://github.com/airbytehq/airbyte/pull/69930) | Update dependencies |
| 1.3.40 | 2025-11-18 | [69615](https://github.com/airbytehq/airbyte/pull/69615) | Update dependencies |
| 1.3.39 | 2025-10-29 | [68868](https://github.com/airbytehq/airbyte/pull/68868) | Update dependencies |
| 1.3.38 | 2025-10-21 | [68526](https://github.com/airbytehq/airbyte/pull/68526) | Update dependencies |
| 1.3.37 | 2025-10-14 | [68084](https://github.com/airbytehq/airbyte/pull/68084) | Update dependencies |
| 1.3.36 | 2025-10-07 | [67193](https://github.com/airbytehq/airbyte/pull/67193) | Update dependencies |
| 1.3.35 | 2025-09-30 | [65791](https://github.com/airbytehq/airbyte/pull/65791) | Update dependencies |
| 1.3.34 | 2025-08-23 | [65300](https://github.com/airbytehq/airbyte/pull/65300) | Update dependencies |
| 1.3.33 | 2025-08-09 | [64727](https://github.com/airbytehq/airbyte/pull/64727) | Update dependencies |
| 1.3.32 | 2025-08-02 | [64405](https://github.com/airbytehq/airbyte/pull/64405) | Update dependencies |
| 1.3.31 | 2025-07-26 | [64012](https://github.com/airbytehq/airbyte/pull/64012) | Update dependencies |
| 1.3.30 | 2025-07-19 | [63591](https://github.com/airbytehq/airbyte/pull/63591) | Update dependencies |
| 1.3.29 | 2025-07-12 | [62964](https://github.com/airbytehq/airbyte/pull/62964) | Update dependencies |
| 1.3.28 | 2025-07-05 | [62775](https://github.com/airbytehq/airbyte/pull/62775) | Update dependencies |
| 1.3.27 | 2025-06-28 | [62385](https://github.com/airbytehq/airbyte/pull/62385) | Update dependencies |
| 1.3.26 | 2025-06-22 | [62001](https://github.com/airbytehq/airbyte/pull/62001) | Update dependencies |
| 1.3.25 | 2025-06-14 | [61273](https://github.com/airbytehq/airbyte/pull/61273) | Update dependencies |
| 1.3.24 | 2025-05-24 | [59953](https://github.com/airbytehq/airbyte/pull/59953) | Update dependencies |
| 1.3.23 | 2025-05-03 | [59393](https://github.com/airbytehq/airbyte/pull/59393) | Update dependencies |
| 1.3.22 | 2025-04-26 | [58883](https://github.com/airbytehq/airbyte/pull/58883) | Update dependencies |
| 1.3.21 | 2025-04-19 | [58334](https://github.com/airbytehq/airbyte/pull/58334) | Update dependencies |
| 1.3.20 | 2025-04-12 | [57821](https://github.com/airbytehq/airbyte/pull/57821) | Update dependencies |
| 1.3.19 | 2025-04-05 | [57203](https://github.com/airbytehq/airbyte/pull/57203) | Update dependencies |
| 1.3.18 | 2025-03-29 | [56475](https://github.com/airbytehq/airbyte/pull/56475) | Update dependencies |
| 1.3.17 | 2025-03-22 | [55935](https://github.com/airbytehq/airbyte/pull/55935) | Update dependencies |
| 1.3.16 | 2025-03-08 | [55275](https://github.com/airbytehq/airbyte/pull/55275) | Update dependencies |
| 1.3.15 | 2025-03-01 | [54966](https://github.com/airbytehq/airbyte/pull/54966) | Update dependencies |
| 1.3.14 | 2025-02-22 | [53735](https://github.com/airbytehq/airbyte/pull/53735) | Update dependencies |
| 1.3.13 | 2025-02-08 | [53346](https://github.com/airbytehq/airbyte/pull/53346) | Update dependencies |
| 1.3.12 | 2025-02-01 | [52841](https://github.com/airbytehq/airbyte/pull/52841) | Update dependencies |
| 1.3.11 | 2025-01-25 | [52307](https://github.com/airbytehq/airbyte/pull/52307) | Update dependencies |
| 1.3.10 | 2025-01-18 | [51692](https://github.com/airbytehq/airbyte/pull/51692) | Update dependencies |
| 1.3.9 | 2025-01-11 | [51073](https://github.com/airbytehq/airbyte/pull/51073) | Update dependencies |
| 1.3.8 | 2024-12-28 | [50550](https://github.com/airbytehq/airbyte/pull/50550) | Update dependencies |
| 1.3.7 | 2024-12-21 | [50045](https://github.com/airbytehq/airbyte/pull/50045) | Update dependencies |
| 1.3.6 | 2024-12-14 | [49485](https://github.com/airbytehq/airbyte/pull/49485) | Update dependencies |
| 1.3.5 | 2024-12-12 | [49193](https://github.com/airbytehq/airbyte/pull/49193) | Update dependencies |
| 1.3.4 | 2024-12-11 | [48304](https://github.com/airbytehq/airbyte/pull/48304) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 1.3.3 | 2024-10-29 | [47731](https://github.com/airbytehq/airbyte/pull/47731) | Update dependencies |
| 1.3.2 | 2024-10-28 | [47517](https://github.com/airbytehq/airbyte/pull/47517) | Update dependencies |
| 1.3.1 | 2024-08-16 | [44196](https://github.com/airbytehq/airbyte/pull/44196) | Bump source-declarative-manifest version |
| 1.3.0 | 2024-08-15 | [44165](https://github.com/airbytehq/airbyte/pull/44165) | Refactor connector to manifest-only format |
| 1.2.13 | 2024-08-12 | [43890](https://github.com/airbytehq/airbyte/pull/43890) | Update dependencies |
| 1.2.12 | 2024-08-10 | [43516](https://github.com/airbytehq/airbyte/pull/43516) | Update dependencies |
| 1.2.11 | 2024-08-03 | [43100](https://github.com/airbytehq/airbyte/pull/43100) | Update dependencies |
| 1.2.10 | 2024-07-27 | [42741](https://github.com/airbytehq/airbyte/pull/42741) | Update dependencies |
| 1.2.9 | 2024-07-20 | [42351](https://github.com/airbytehq/airbyte/pull/42351) | Update dependencies |
| 1.2.8 | 2024-07-13 | [41892](https://github.com/airbytehq/airbyte/pull/41892) | Update dependencies |
| 1.2.7 | 2024-07-10 | [41329](https://github.com/airbytehq/airbyte/pull/41329) | Update dependencies |
| 1.2.6 | 2024-07-06 | [40810](https://github.com/airbytehq/airbyte/pull/40810) | Update dependencies |
| 1.2.5 | 2024-06-25 | [40413](https://github.com/airbytehq/airbyte/pull/40413) | Update dependencies |
| 1.2.4 | 2024-06-22 | [40091](https://github.com/airbytehq/airbyte/pull/40091) | Update dependencies |
| 1.2.3 | 2024-06-06 | [39241](https://github.com/airbytehq/airbyte/pull/39241) | [autopull] Upgrade base image to v1.2.2 |
| 1.2.2 | 2024-05-28 | [38578](https://github.com/airbytehq/airbyte/pull/38578) | Make connector Builder compatible |
| 1.2.1 | 2024-04-02 | [36775](https://github.com/airbytehq/airbyte/pull/36775) | Migrate to base image, manage dependencies with Poetry, and stop using last_records interpolation variable. |
| 1.2.0 | 2023-08-13 | [29288](https://github.com/airbytehq/airbyte/pull/29288) | Migrate python cdk to low-code |
| 1.1.0 | 2023-07-10 | [27797](https://github.com/airbytehq/airbyte/pull/27797) | Add `rows` stream |
| 1.0.0 | 2023-07-10 | [28093](https://github.com/airbytehq/airbyte/pull/28093) | Update `docs` and `pages` schemas |
| 0.1.0 | 2022-11-17 | [18675](https://github.com/airbytehq/airbyte/pull/18675) | 🎉 New source: Coda [python cdk] |

</details>
