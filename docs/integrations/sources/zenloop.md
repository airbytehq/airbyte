# Zenloop

This page contains the setup guide and reference information for the [Zenloop](https://www.zenloop.com/) source connector. The connector syncs surveys, survey groups, survey properties, and survey answers from the [Zenloop API](https://docs.zenloop.com/reference/introduction).

## Prerequisites

- A Zenloop account.
- A Zenloop API token. To get your token, go to the [API settings page](https://app.zenloop.com/settings/api) in Zenloop and copy the token. The token is bound to the permissions of the user who generated it, so generate it as a user who can access the surveys you want to sync. For more information, see [Authentication](https://docs.zenloop.com/reference/authentication) in the Zenloop API documentation.

## Setup guide

1. In Airbyte, go to **Sources** and click **+ New source**.
2. Select **Zenloop**.
3. Enter a name for the connector.
4. For **API Token**, enter your Zenloop API token.
5. (Optional) For **Date from**, enter the date from which you want to replicate answers, in `YYYY-MM-DD` or `YYYY-MM-DDTHH:mm:ssZ` format. The connector uses only the date portion of this value, so syncs start at midnight UTC on that date. If you leave this field empty, the `answers` and `answers_survey_group` streams start from the current UTC date and don't replicate historical answers.
6. (Optional) For **Survey ID**, enter the public hash ID of a single survey to limit the `answers` and `properties` streams to that survey. You can find survey IDs in the `public_hash_id` field of the `surveys` stream. Leave this field empty to sync all surveys.
7. (Optional) For **Survey Group ID**, enter the public hash ID of a single survey group to limit the `answers_survey_group` stream to that group. You can find survey group IDs in the `public_hash_id` field of the `survey_groups` stream. Leave this field empty to sync all survey groups.
8. Click **Set up source**.

## Supported sync modes

The Zenloop source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

| Feature           | Supported? |
| :---------------- | :--------- |
| Full Refresh Sync | Yes        |
| Incremental Sync  | Yes        |
| Namespaces        | No         |

## Supported streams

| Stream | API endpoint | Sync modes | Description |
| :----- | :----------- | :--------- | :---------- |
| `surveys` | [Get List of Surveys](https://docs.zenloop.com/reference/get-list-of-surveys) | Full Refresh | All surveys in your account. |
| `survey_groups` | [Get List of Survey Groups](https://docs.zenloop.com/reference/get-list-of-survey-groups) | Full Refresh | All survey groups and the surveys they contain. |
| `properties` | [Get List of Properties](https://docs.zenloop.com/reference/get-list-of-properties) | Full Refresh | Properties for each survey, or only for the survey set in **Survey ID**. |
| `answers` | [Get Answers](https://docs.zenloop.com/reference/get-answers) | Full Refresh, Incremental | Answers for each survey, or only for the survey set in **Survey ID**. |
| `answers_survey_group` | [Get Answers for Survey Group](https://docs.zenloop.com/reference/get-answers-for-survey-group) | Full Refresh, Incremental | Answers for each survey group, or only for the survey group set in **Survey Group ID**. |

The `properties`, `answers`, and `answers_survey_group` streams depend on a parent stream. When you leave **Survey ID** or **Survey Group ID** empty, the connector first reads all surveys or survey groups, then requests data for each one.

### Incremental sync

The `answers` and `answers_survey_group` streams support incremental sync using the `inserted_at` field as the cursor. The connector tracks state separately for each survey or survey group, and requests answers in one-month windows from **Date from**, or the last synced cursor value, through the current UTC date.

## Performance considerations

The Zenloop API returns a `429 Too Many Requests` error when you exceed its rate limit. Zenloop doesn't publish the specific limits. The connector automatically retries rate-limited requests. If you see rate limit errors that aren't retried successfully, [create an issue](https://github.com/airbytehq/airbyte/issues).

## Data type map

| Integration Type | Airbyte Type |
| :--------------- | :----------- |
| `string`         | `string`     |
| `integer`        | `integer`    |
| `number`         | `number`     |
| `array`          | `array`      |
| `object`         | `object`     |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                                         |
| :------ | :--------- | :------------------------------------------------------- | :------------------------------------------------------------------------------ |
| 0.1.51 | 2026-12-16 | [94507](https://github.com/airbytehq/airbyte/pull/94507) | Update the CDK to `7.51.3`, which replaces `orjson` with its patched fork `meteorjson` ([VU#691395](https://www.kb.cert.org/vuls/id/691395)). |
| 0.1.50 | 2026-12-15 | [94452](https://github.com/airbytehq/airbyte/pull/94452) | Upgrade to `airbyte-cdk` `7.51.0`. `answers` and `answers_survey_group` read a survey or survey group that is not in the saved state from the point where the last sync stopped; refresh the stream to get its older answers. Top-level null fields are omitted from records. `surveys` and `survey_groups` no longer resume a full refresh. |
| 0.1.49 | 2026-11-10 | [91597](https://github.com/airbytehq/airbyte/pull/91597) | Promoted release candidate to GA |
| 0.1.49-rc.1 | 2026-11-03 | [90879](https://github.com/airbytehq/airbyte/pull/90879) | Enable Python 3.11 support with base image 4.0.2 and CDK 1.3.0 while preserving incremental state compatibility. |
| 0.1.48 | 2026-11-03 | [90795](https://github.com/airbytehq/airbyte/pull/90795) | Update dependencies |
| 0.1.47 | 2026-10-27 | [90101](https://github.com/airbytehq/airbyte/pull/90101) | Update dependencies |
| 0.1.46 | 2026-10-20 | [89457](https://github.com/airbytehq/airbyte/pull/89457) | Update dependencies |
| 0.1.45 | 2026-10-13 | [79068](https://github.com/airbytehq/airbyte/pull/79068) | Update dependencies |
| 0.1.44 | 2026-10-07 | [88264](https://github.com/airbytehq/airbyte/pull/88264) | Fix `answers`/`answers_survey_group` crash when `date_from` is empty or in `YYYY-MM-DDTHH:mm:ssZ` format |
| 0.1.43 | 2025-02-01 | [53113](https://github.com/airbytehq/airbyte/pull/53113) | Update dependencies |
| 0.1.42 | 2025-01-25 | [52551](https://github.com/airbytehq/airbyte/pull/52551) | Update dependencies |
| 0.1.41 | 2025-01-18 | [51929](https://github.com/airbytehq/airbyte/pull/51929) | Update dependencies |
| 0.1.40 | 2025-01-11 | [51465](https://github.com/airbytehq/airbyte/pull/51465) | Update dependencies |
| 0.1.39 | 2024-12-28 | [50827](https://github.com/airbytehq/airbyte/pull/50827) | Update dependencies |
| 0.1.38 | 2024-12-21 | [50383](https://github.com/airbytehq/airbyte/pull/50383) | Update dependencies |
| 0.1.37 | 2024-12-14 | [49801](https://github.com/airbytehq/airbyte/pull/49801) | Update dependencies |
| 0.1.36 | 2024-12-12 | [49443](https://github.com/airbytehq/airbyte/pull/49443) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.1.35 | 2024-11-04 | [47107](https://github.com/airbytehq/airbyte/pull/47107) | Update dependencies |
| 0.1.34 | 2024-10-12 | [46780](https://github.com/airbytehq/airbyte/pull/46780) | Update dependencies |
| 0.1.33 | 2024-10-05 | [46431](https://github.com/airbytehq/airbyte/pull/46431) | Update dependencies |
| 0.1.32 | 2024-09-28 | [46141](https://github.com/airbytehq/airbyte/pull/46141) | Update dependencies |
| 0.1.31 | 2024-09-21 | [45823](https://github.com/airbytehq/airbyte/pull/45823) | Update dependencies |
| 0.1.30 | 2024-09-14 | [45485](https://github.com/airbytehq/airbyte/pull/45485) | Update dependencies |
| 0.1.29 | 2024-09-07 | [45249](https://github.com/airbytehq/airbyte/pull/45249) | Update dependencies |
| 0.1.28 | 2024-08-31 | [45044](https://github.com/airbytehq/airbyte/pull/45044) | Update dependencies |
| 0.1.27 | 2024-08-24 | [44680](https://github.com/airbytehq/airbyte/pull/44680) | Update dependencies |
| 0.1.26 | 2024-08-17 | [44334](https://github.com/airbytehq/airbyte/pull/44334) | Update dependencies |
| 0.1.25 | 2024-08-10 | [43647](https://github.com/airbytehq/airbyte/pull/43647) | Update dependencies |
| 0.1.24 | 2024-08-03 | [43243](https://github.com/airbytehq/airbyte/pull/43243) | Update dependencies |
| 0.1.23 | 2024-07-27 | [42667](https://github.com/airbytehq/airbyte/pull/42667) | Update dependencies |
| 0.1.22 | 2024-07-20 | [42215](https://github.com/airbytehq/airbyte/pull/42215) | Update dependencies |
| 0.1.21 | 2024-07-13 | [41922](https://github.com/airbytehq/airbyte/pull/41922) | Update dependencies |
| 0.1.20 | 2024-07-10 | [41514](https://github.com/airbytehq/airbyte/pull/41514) | Update dependencies |
| 0.1.19 | 2024-07-09 | [41144](https://github.com/airbytehq/airbyte/pull/41144) | Update dependencies |
| 0.1.18 | 2024-07-06 | [40919](https://github.com/airbytehq/airbyte/pull/40919) | Update dependencies |
| 0.1.17 | 2024-06-25 | [40421](https://github.com/airbytehq/airbyte/pull/40421) | Update dependencies |
| 0.1.16 | 2024-06-22 | [40180](https://github.com/airbytehq/airbyte/pull/40180) | Update dependencies |
| 0.1.15 | 2024-06-04 | [38961](https://github.com/airbytehq/airbyte/pull/38961) | [autopull] Upgrade base image to v1.2.1 |
| 0.1.14 | 2024-04-19 | [37304](https://github.com/airbytehq/airbyte/pull/37304) | Updating to 0.80.0 CDK |
| 0.1.13 | 2024-04-18 | [37304](https://github.com/airbytehq/airbyte/pull/37304) | Manage dependencies with Poetry. |
| 0.1.12 | 2024-04-15 | [37304](https://github.com/airbytehq/airbyte/pull/37304) | Base image migration: remove Dockerfile and use the python-connector-base image |
| 0.1.11 | 2024-04-12 | [37304](https://github.com/airbytehq/airbyte/pull/37304) | schema descriptions |
| 0.1.10 | 2023-06-29 | [27838](https://github.com/airbytehq/airbyte/pull/27838) | Update CDK version to avoid bug introduced during data feed release |
| 0.1.9 | 2023-06-28 | [27761](https://github.com/airbytehq/airbyte/pull/27761) | Update following state breaking changes |
| 0.1.8 | 2023-06-22 | [27243](https://github.com/airbytehq/airbyte/pull/27243) | Improving error message on state discrepancy |
| 0.1.7 | 2023-06-22 | [27243](https://github.com/airbytehq/airbyte/pull/27243) | State per partition (breaking change - require reset) |
| 0.1.6 | 2023-03-06 | [23231](https://github.com/airbytehq/airbyte/pull/23231) | Publish using low-code CDK Beta version |
| 0.1.5 | 2023-02-08 | [0](https://github.com/airbytehq/airbyte/pull/0) | Fix unhashable type in ZenloopSubstreamSlicer component |
| 0.1.4 | 2022-11-18 | [19624](https://github.com/airbytehq/airbyte/pull/19624) | Migrate to low code |
| 0.1.3 | 2022-09-28 | [17304](https://github.com/airbytehq/airbyte/pull/17304) | Migrate to per-stream states |
| 0.1.2 | 2022-08-22 | [15843](https://github.com/airbytehq/airbyte/pull/15843) | Adds Properties stream |
| 0.1.1 | 2021-10-26 | [8299](https://github.com/airbytehq/airbyte/pull/8299) | Fix missing seed files |
| 0.1.0 | 2021-10-26 | [7380](https://github.com/airbytehq/airbyte/pull/7380) | Initial Release |

</details>
