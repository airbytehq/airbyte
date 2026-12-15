# Mailchimp

This page guides you through setting up the [Mailchimp](https://mailchimp.com/) source connector.

## Prerequisites

<!-- env:cloud -->

#### For Airbyte Cloud

- Access to a valid Mailchimp account. If you are not an Owner/Admin of the account, you must be [granted Admin access](https://mailchimp.com/help/manage-user-levels-in-your-account/#Grant_account_access) by the account's Owner/Admin.

<!-- /env:cloud -->

<!-- env:oss -->

#### For Airbyte Open Source

- A valid Mailchimp **API Key** (recommended) or OAuth credentials: **Client ID**, **Client Secret** and **Access Token**

<!-- /env:oss -->

## Setup guide

<!-- env:oss -->

### Airbyte Open Source: Generate a Mailchimp API key

1. Go to the [API keys section](https://admin.mailchimp.com/account/api/) of your Mailchimp account. You can also reach it by clicking your profile icon, then **Account & billing** > **Extras** > **API keys**.
2. Click **Create New Key**, and give the key a name to help you identify it. You won't be able to see or copy the key once you finish generating it, so be sure to copy the key and store it in a secure location.

For more information on Mailchimp API Keys, please refer to the [official Mailchimp docs](https://mailchimp.com/help/about-api-keys/#api+key+security). If you want to use OAuth authentication with Airbyte Open Source, please follow the steps laid out [here](https://mailchimp.com/developer/marketing/guides/access-user-data-oauth-2/) to obtain your OAuth **Client ID**, **Client Secret** and **Access Token**.

<!-- /env:oss -->

## Set up the Mailchimp source connector

1. Log into your [Airbyte Cloud](https://cloud.airbyte.com/workspaces) or Airbyte Open Source account.
2. Click **Sources** and then click **+ New source**.
3. Find and select **Mailchimp** from the list of available sources.
4. Enter a name for your source.
5. You can use OAuth or an API key to authenticate your Mailchimp account. We recommend using OAuth for Airbyte Cloud and an API key for Airbyte Open Source.

<!-- env:cloud -->

- To authenticate using OAuth for Airbyte Cloud, click **Authenticate your Mailchimp account** and follow the instructions to sign in with Mailchimp and authorize your account.

<!-- /env:cloud -->

<!-- env:oss -->

- To authenticate using an API key for Airbyte Open Source, select **API key** from the Authentication dropdown and enter the [API key](https://mailchimp.com/developer/marketing/guides/quick-start/#generate-your-api-key) for your Mailchimp account.
- To authenticate using OAuth credentials, select **Oauth2.0** from the dropdown and enter the **Client ID**, **Client Secret** and **Access Token** you obtained.

<!-- /env:oss -->

6. (Optional) You may optionally provide an **Incremental Sync Start Date** using the provided datepicker, or by programmatically entering a UTC date-time in the format `YYYY-MM-DDThh:mm:ss.sssZ`. If set, only data generated on or after the configured date-time will be synced. Leaving this field blank will sync all data returned from the API.
7. Click **Set up source** and wait for the tests to complete.

<HideInUI>

## Supported streams

The Mailchimp source connector supports the following streams and [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

| Stream | Full Refresh | Incremental | Cursor field | Read once per |
| :--- | :--- | :--- | :--- | :--- |
| [`automations`](https://mailchimp.com/developer/marketing/api/automation/list-automations/) | ✓ | ✓ | `create_time` | account |
| [`campaigns`](https://mailchimp.com/developer/marketing/api/campaigns/get-campaign-info/) | ✓ | ✓ | `create_time` | account |
| [`email_activity`](https://mailchimp.com/developer/marketing/api/email-activity-reports/list-email-activity/) | ✓ | ✓ | `timestamp` | campaign |
| [`interest_categories`](https://mailchimp.com/developer/marketing/api/interest-categories/list-interest-categories/) | ✓ | | | audience |
| [`interests`](https://mailchimp.com/developer/marketing/api/interests/list-interests-in-category/) | ✓ | | | interest category |
| [`list_members`](https://mailchimp.com/developer/marketing/api/list-members/list-members-info/) | ✓ | ✓ | `last_changed` | audience |
| [`lists`](https://mailchimp.com/developer/marketing/api/lists/get-list-info/) | ✓ | ✓ | `date_created` | account |
| [`reports`](https://mailchimp.com/developer/marketing/api/reports/list-campaign-reports/) | ✓ | ✓ | `send_time` | account |
| [`segment_members`](https://mailchimp.com/developer/marketing/api/list-segment-members/list-members-in-segment/) | ✓ | ✓ | `last_changed` | segment |
| [`segments`](https://mailchimp.com/developer/marketing/api/list-segments/list-segments/) | ✓ | ✓ | `updated_at` | audience |
| [`tags`](https://mailchimp.com/developer/marketing/api/lists-tags-search/search-for-tags-on-a-list-by-name/) | ✓ | | | audience |
| [`unsubscribes`](https://mailchimp.com/developer/marketing/api/unsub-reports/list-unsubscribed-members/) | ✓ | ✓ | `timestamp` | campaign |

Mailchimp calls audiences "lists" in its API, so the `lists` stream contains your audiences.

Streams read once per campaign, audience, segment, or interest category make one API request for each parent record, plus more requests for pagination. On accounts with many campaigns or audiences, these streams dominate sync duration and are the most likely to hit Mailchimp's connection limit. The `interests` stream is nested two levels deep: the connector reads audiences, then interest categories, then interests.

### Primary keys

Most streams use `id` as their primary key. These streams use composite keys instead:

| Stream | Primary key |
| :--- | :--- |
| `email_activity` | `timestamp`, `email_id`, `action` |
| `list_members` | `id`, `list_id` |
| `segment_members` | `id`, `segment_id` |
| `unsubscribes` | `campaign_id`, `email_id`, `timestamp` |

### Incremental syncs

Most incremental streams send the cursor value to Mailchimp as a request parameter, so each sync only retrieves records created or modified since the last sync.

The `segment_members` and `unsubscribes` endpoints don't accept a date filter, so the connector requests every record for each segment or campaign on every sync and then discards records older than the cursor. Setting an **Incremental Sync Start Date** limits what these two streams emit, but it doesn't reduce the number of requests they make.

The `email_activity` and `unsubscribes` streams read campaign reports, so they only return data for campaigns Mailchimp has already sent.

## Data type mapping

| Integration Type     | Airbyte Type              | Notes                                                                               |
|:---------------------|:--------------------------|:------------------------------------------------------------------------------------|
| `array`              | `array`                   | the type of elements in the array is determined based on the mappings in this table |
| `string`             | `string`                  |                                                                                     |
| `float`, `number`    | `number`                  |                                                                                     |
| `integer`            | `integer`                 |                                                                                     |
| `object`             | `object`                  | properties within objects are mapped based on the mappings in this table            |
| `string` (timestamp) | `timestamp_with_timezone` | Mailchimp timestamps are formatted as `YYYY-MM-DDTHH:MM:SS+00:00`                   |

## Limitations & Troubleshooting

<details>
<summary>

Expand to see details about Mailchimp connector limitations and troubleshooting

</summary>

### Connector limitations

The [Mailchimp Marketing API](https://mailchimp.com/developer/marketing/docs/fundamentals/#api-limits) enforces a limit of 10 simultaneous connections per account. Exceeding this limit returns an HTTP 429 error. This limit applies across all API consumers sharing the same account, including Airbyte syncs, other integrations, and the Mailchimp web application. The API also has a 120-second timeout on individual requests.

The connector includes a **Number of concurrent threads** configuration parameter (default: 2, min: 2, max: 10) that controls the number of concurrent threads used during syncing. You can increase this value to speed up syncs, but keep the total number of simultaneous connections across all consumers within Mailchimp's 10-connection limit.

The connector also throttles itself to 10 requests per second, and treats HTTP 429 and 403 responses as signals that it has hit the limit, so it backs off instead of failing the sync outright.

### Authentication and data centers

Mailchimp scopes every account to a data center, which appears as a prefix in the API host name, such as `us14.api.mailchimp.com`. Your API key ends with the same data center suffix (for example, `-us14`), and the connector reads it from the key, so you don't configure the data center yourself. When you authenticate with OAuth, the connector retrieves the data center from Mailchimp after you authorize.

If your organization restricts outbound traffic, allow both `*.api.mailchimp.com` and `login.mailchimp.com`.

### Connection checks

The connector verifies your credentials by reading the `campaigns` endpoint. An account with no campaigns still passes the check, because the endpoint returns an empty result rather than an error.

</details>

## Tutorials

Now that you have set up the Mailchimp source connector, check out the following Mailchimp tutorial:

- [Sync Mailchimp data to Snowflake](https://airbyte.com/how-to-sync/mailchimp-to-snowflake-data-cloud)

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                                   |
|--------|------------|----------------------------------------------------------|---------------------------------------------------------------------------|
| 2.1.47 | 2026-12-08 | [94300](https://github.com/airbytehq/airbyte/pull/94300) | Validate `data_center` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 2.1.46 | 2026-11-17 | [93263](https://github.com/airbytehq/airbyte/pull/93263) | Update dependencies |
| 2.1.45 | 2026-11-10 | [91611](https://github.com/airbytehq/airbyte/pull/91611) | Update dependencies |
| 2.1.44 | 2026-11-03 | [90647](https://github.com/airbytehq/airbyte/pull/90647) | Update dependencies |
| 2.1.43 | 2026-10-27 | [89974](https://github.com/airbytehq/airbyte/pull/89974) | Update dependencies |
| 2.1.42 | 2026-10-20 | [89293](https://github.com/airbytehq/airbyte/pull/89293) | Update dependencies |
| 2.1.41 | 2026-10-13 | [88715](https://github.com/airbytehq/airbyte/pull/88715) | Update dependencies |
| 2.1.40 | 2026-10-06 | [87927](https://github.com/airbytehq/airbyte/pull/87927) | Update dependencies |
| 2.1.39 | 2026-09-29 | [87251](https://github.com/airbytehq/airbyte/pull/87251) | Update dependencies |
| 2.1.38 | 2026-09-22 | [86698](https://github.com/airbytehq/airbyte/pull/86698) | Update dependencies |
| 2.1.37 | 2026-09-15 | [86114](https://github.com/airbytehq/airbyte/pull/86114) | Update dependencies |
| 2.1.36 | 2026-09-08 | [85559](https://github.com/airbytehq/airbyte/pull/85559) | Update dependencies |
| 2.1.35 | 2026-08-18 | [84660](https://github.com/airbytehq/airbyte/pull/84660) | Update dependencies |
| 2.1.34 | 2026-08-11 | [84003](https://github.com/airbytehq/airbyte/pull/84003) | Update dependencies |
| 2.1.33 | 2026-07-28 | [82984](https://github.com/airbytehq/airbyte/pull/82984) | Update dependencies |
| 2.1.32 | 2026-07-21 | [82491](https://github.com/airbytehq/airbyte/pull/82491) | Update dependencies |
| 2.1.31 | 2026-07-14 | [81912](https://github.com/airbytehq/airbyte/pull/81912) | Update dependencies |
| 2.1.30 | 2026-06-30 | [81135](https://github.com/airbytehq/airbyte/pull/81135) | Update dependencies |
| 2.1.29 | 2026-06-23 | [80520](https://github.com/airbytehq/airbyte/pull/80520) | Update dependencies |
| 2.1.28 | 2026-06-16 | [79931](https://github.com/airbytehq/airbyte/pull/79931) | Update dependencies |
| 2.1.27 | 2026-06-09 | [79396](https://github.com/airbytehq/airbyte/pull/79396) | Update dependencies |
| 2.1.26 | 2026-06-02 | [78809](https://github.com/airbytehq/airbyte/pull/78809) | Update dependencies |
| 2.1.25 | 2026-04-28 | [77289](https://github.com/airbytehq/airbyte/pull/77289) | Update dependencies |
| 2.1.24 | 2026-04-21 | [76663](https://github.com/airbytehq/airbyte/pull/76663) | Update dependencies |
| 2.1.23 | 2026-04-17 | [76453](https://github.com/airbytehq/airbyte/pull/76453) | Promoted release candidate to GA |
| 2.1.23-rc.4 | 2026-04-13 | [76268](https://github.com/airbytehq/airbyte/pull/76268) | Add HTTPAPIBudget for rate limit enforcement (Phase 2 of concurrency tuning) |
| 2.1.23-rc.3 | 2026-04-10 | [76232](https://github.com/airbytehq/airbyte/pull/76232) | Increase default_concurrency to 6 (iteration 3, final concurrency tuning) |
| 2.1.23-rc.2 | 2026-04-08 | [70860](https://github.com/airbytehq/airbyte/pull/70860) | Increase default_concurrency to 5 (iteration 2 of concurrency tuning) |
| 2.1.23-rc.1 | 2026-04-08 | [70860](https://github.com/airbytehq/airbyte/pull/70860) | Add concurrency_level and num_workers configuration for concurrency tuning |
| 2.1.22 | 2026-04-01 | [75576](https://github.com/airbytehq/airbyte/pull/75576) | Add `oauth_connector_input_specification` for declarative OAuth |
| 2.1.21 | 2026-03-31 | [75803](https://github.com/airbytehq/airbyte/pull/75803) | Update dependencies |
| 2.1.20 | 2026-03-24 | [74579](https://github.com/airbytehq/airbyte/pull/74579) | Update dependencies |
| 2.1.19 | 2026-03-03 | [74155](https://github.com/airbytehq/airbyte/pull/74155) | Update dependencies |
| 2.1.18 | 2026-02-17 | [73380](https://github.com/airbytehq/airbyte/pull/73380) | Update dependencies |
| 2.1.17 | 2026-02-10 | [73055](https://github.com/airbytehq/airbyte/pull/73055) | Update dependencies |
| 2.1.16 | 2026-01-20 | [72019](https://github.com/airbytehq/airbyte/pull/72019) | Update dependencies |
| 2.1.15 | 2026-01-14 | [71446](https://github.com/airbytehq/airbyte/pull/71446) | Update dependencies |
| 2.1.14 | 2025-12-18 | [70791](https://github.com/airbytehq/airbyte/pull/70791) | Update dependencies |
| 2.1.13 | 2025-11-25 | [70012](https://github.com/airbytehq/airbyte/pull/70012) | Update dependencies |
| 2.1.12 | 2025-11-18 | [69453](https://github.com/airbytehq/airbyte/pull/69453) | Update dependencies |
| 2.1.11 | 2025-10-29 | [68941](https://github.com/airbytehq/airbyte/pull/68941) | Update dependencies |
| 2.1.10 | 2025-10-21 | [68319](https://github.com/airbytehq/airbyte/pull/68319) | Update dependencies |
| 2.1.9 | 2025-10-14 | [68062](https://github.com/airbytehq/airbyte/pull/68062) | Update dependencies |
| 2.1.8 | 2025-10-07 | [67516](https://github.com/airbytehq/airbyte/pull/67516) | Update dependencies |
| 2.1.7 | 2025-09-30 | [66812](https://github.com/airbytehq/airbyte/pull/66812) | Update dependencies |
| 2.1.6 | 2025-09-24 | [66653](https://github.com/airbytehq/airbyte/pull/66653) | Update dependencies |
| 2.1.5 | 2025-09-09 | [66042](https://github.com/airbytehq/airbyte/pull/66042) | Update dependencies |
| 2.1.4 | 2025-08-26 | [65557](https://github.com/airbytehq/airbyte/pull/65557) | Update dependencies |
| 2.1.3 | 2025-08-23 | [65361](https://github.com/airbytehq/airbyte/pull/65361) | Update dependencies |
| 2.1.2 | 2025-08-09 | [64625](https://github.com/airbytehq/airbyte/pull/64625) | Update dependencies |
| 2.1.1 | 2025-08-02 | [61114](https://github.com/airbytehq/airbyte/pull/61114) | Update dependencies |
| 2.1.0 | 2025-07-21 | [63702](https://github.com/airbytehq/airbyte/pull/63702) | Promoting release candidate 2.1.0-rc.1 to a main version. |
| 2.1.0-rc.1 | 2025-07-15 | [62868](https://github.com/airbytehq/airbyte/pull/62868) | Migrate to manifest-only format |
| 2.0.37 | 2025-05-24 | [60659](https://github.com/airbytehq/airbyte/pull/60659) | Update dependencies |
| 2.0.36 | 2025-05-10 | [59273](https://github.com/airbytehq/airbyte/pull/59273) | Update dependencies |
| 2.0.35 | 2025-04-26 | [58815](https://github.com/airbytehq/airbyte/pull/58815) | Update dependencies |
| 2.0.34 | 2025-04-12 | [57719](https://github.com/airbytehq/airbyte/pull/57719) | Update dependencies |
| 2.0.33 | 2025-04-05 | [57043](https://github.com/airbytehq/airbyte/pull/57043) | Update dependencies |
| 2.0.32 | 2025-03-29 | [56034](https://github.com/airbytehq/airbyte/pull/56034) | Update dependencies |
| 2.0.31 | 2025-03-08 | [55471](https://github.com/airbytehq/airbyte/pull/55471) | Update dependencies |
| 2.0.30 | 2025-03-01 | [54795](https://github.com/airbytehq/airbyte/pull/54795) | Update dependencies |
| 2.0.29 | 2025-02-22 | [54366](https://github.com/airbytehq/airbyte/pull/54366) | Update dependencies |
| 2.0.28 | 2025-02-15 | [53836](https://github.com/airbytehq/airbyte/pull/53836) | Update dependencies |
| 2.0.27 | 2025-02-01 | [52730](https://github.com/airbytehq/airbyte/pull/52730) | Update dependencies |
| 2.0.26 | 2025-01-25 | [52236](https://github.com/airbytehq/airbyte/pull/52236) | Update dependencies |
| 2.0.25 | 2025-01-11 | [51215](https://github.com/airbytehq/airbyte/pull/51215) | Update dependencies |
| 2.0.24 | 2025-01-04 | [50894](https://github.com/airbytehq/airbyte/pull/50894) | Update dependencies |
| 2.0.23 | 2024-12-28 | [50633](https://github.com/airbytehq/airbyte/pull/50633) | Update dependencies |
| 2.0.22 | 2024-12-21 | [50139](https://github.com/airbytehq/airbyte/pull/50139) | Update dependencies |
| 2.0.21 | 2024-12-14 | [49148](https://github.com/airbytehq/airbyte/pull/49148) | Update dependencies |
| 2.0.20 | 2024-11-22 | [45282](https://github.com/airbytehq/airbyte/pull/45282) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 2.0.19 | 2024-08-31 | [45031](https://github.com/airbytehq/airbyte/pull/45031) | Update dependencies |
| 2.0.18 | 2024-08-24 | [44708](https://github.com/airbytehq/airbyte/pull/44708) | Update dependencies |
| 2.0.17 | 2024-08-17 | [44323](https://github.com/airbytehq/airbyte/pull/44323) | Update dependencies |
| 2.0.16 | 2024-08-12 | [43752](https://github.com/airbytehq/airbyte/pull/43752) | Update dependencies |
| 2.0.15 | 2024-08-10 | [43554](https://github.com/airbytehq/airbyte/pull/43554) | Update dependencies |
| 2.0.14 | 2024-08-03 | [43228](https://github.com/airbytehq/airbyte/pull/43228) | Update dependencies |
| 2.0.13 | 2024-07-27 | [42683](https://github.com/airbytehq/airbyte/pull/42683) | Update dependencies |
| 2.0.12 | 2024-07-20 | [42381](https://github.com/airbytehq/airbyte/pull/42381) | Update dependencies |
| 2.0.11 | 2024-07-13 | [41683](https://github.com/airbytehq/airbyte/pull/41683) | Update dependencies |
| 2.0.10 | 2024-07-10 | [41399](https://github.com/airbytehq/airbyte/pull/41399) | Update dependencies |
| 2.0.9 | 2024-07-09 | [41152](https://github.com/airbytehq/airbyte/pull/41152) | Update dependencies |
| 2.0.8 | 2024-07-06 | [40897](https://github.com/airbytehq/airbyte/pull/40897) | Update dependencies |
| 2.0.7 | 2024-06-25 | [40320](https://github.com/airbytehq/airbyte/pull/40320) | Update dependencies |
| 2.0.6 | 2024-06-21 | [39937](https://github.com/airbytehq/airbyte/pull/39937) | Update dependencies |
| 2.0.5 | 2024-06-18 | [38868](https://github.com/airbytehq/airbyte/pull/38868) | Refactor:  use `client_side_incremental` feature |
| 2.0.4 | 2024-06-06 | [39202](https://github.com/airbytehq/airbyte/pull/39202) | [autopull] Upgrade base image to v1.2.2 |
| 2.0.3 | 2024-05-02 | [36649](https://github.com/airbytehq/airbyte/pull/36649) | Schema descriptions |
| 2.0.2 | 2024-04-25 | [37572](https://github.com/airbytehq/airbyte/pull/37572) | Fixed `start_date` format issue for the `email_activity` stream |
| 2.0.1 | 2024-04-19 | [37434](https://github.com/airbytehq/airbyte/pull/37434) | Fixed cursor format for the `email_activity` stream |
| 2.0.0 | 2024-04-01 | [35281](https://github.com/airbytehq/airbyte/pull/35281) | Migrate to Low-Code |
| 1.2.0 | 2024-03-28 | [36600](https://github.com/airbytehq/airbyte/pull/36600) | Migrate to latest Airbyte-CDK. |
| 1.1.2 | 2024-02-09 | [35092](https://github.com/airbytehq/airbyte/pull/35092) | Manage dependencies with Poetry. |
| 1.1.1 | 2024-01-11 | [34157](https://github.com/airbytehq/airbyte/pull/34157) | Prepare for airbyte-lib |
| 1.1.0 | 2023-12-20 | [32852](https://github.com/airbytehq/airbyte/pull/32852) | Add optional start_date for incremental streams |
| 1.0.0 | 2023-12-19 | [32836](https://github.com/airbytehq/airbyte/pull/32836) | Add airbyte-type to `datetime` columns and remove `._links` column |
| 0.10.0 | 2023-11-23 | [32782](https://github.com/airbytehq/airbyte/pull/32782) | Add SegmentMembers stream |
| 0.9.0 | 2023-11-17 | [32218](https://github.com/airbytehq/airbyte/pull/32218) | Add Interests, InterestCategories, Tags streams |
| 0.8.3 | 2023-11-15 | [32543](https://github.com/airbytehq/airbyte/pull/32543) | Handle empty datetime fields in Reports stream |
| 0.8.2 | 2023-11-13 | [32466](https://github.com/airbytehq/airbyte/pull/32466) | Improve error handling during connection check |
| 0.8.1 | 2023-11-06 | [32226](https://github.com/airbytehq/airbyte/pull/32226) | Unmute expected records test after data anonymisation |
| 0.8.0 | 2023-11-01 | [32032](https://github.com/airbytehq/airbyte/pull/32032) | Add ListMembers stream |
| 0.7.0 | 2023-10-27 | [31940](https://github.com/airbytehq/airbyte/pull/31940) | Implement availability strategy |
| 0.6.0 | 2023-10-27 | [31922](https://github.com/airbytehq/airbyte/pull/31922) | Add Segments stream |
| 0.5.0 | 2023-10-20 | [31675](https://github.com/airbytehq/airbyte/pull/31675) | Add Unsubscribes stream |
| 0.4.1 | 2023-05-02 | [25717](https://github.com/airbytehq/airbyte/pull/25717) | Handle unknown error in EmailActivity |
| 0.4.0 | 2023-04-11 | [23290](https://github.com/airbytehq/airbyte/pull/23290) | Add Automations stream |
| 0.3.5 | 2023-02-28 | [23464](https://github.com/airbytehq/airbyte/pull/23464) | Add Reports stream |
| 0.3.4 | 2023-02-06 | [22405](https://github.com/airbytehq/airbyte/pull/22405) | Revert extra logging |
| 0.3.3 | 2023-02-01 | [22228](https://github.com/airbytehq/airbyte/pull/22228) | Add extra logging |
| 0.3.2 | 2023-01-27 | [22014](https://github.com/airbytehq/airbyte/pull/22014) | Set `AvailabilityStrategy` for streams explicitly to `None` |
| 0.3.1 | 2022-12-20 | [20720](https://github.com/airbytehq/airbyte/pull/20720) | Use stream slices as a source for request params instead of a stream state |
| 0.3.0 | 2022-11-07 | [19023](https://github.com/airbytehq/airbyte/pull/19023) | Set primary key for Email Activity stream. |
| 0.2.15 | 2022-09-28 | [17326](https://github.com/airbytehq/airbyte/pull/17326) | Migrate to per-stream states. |
| 0.2.14 | 2022-04-12 | [11352](https://github.com/airbytehq/airbyte/pull/11352) | Update documentation |
| 0.2.13 | 2022-04-11 | [11632](https://github.com/airbytehq/airbyte/pull/11632) | Add unit tests |
| 0.2.12 | 2022-03-17 | [10975](https://github.com/airbytehq/airbyte/pull/10975) | Fix campaign's stream normalization |
| 0.2.11 | 2021-12-24 | [7159](https://github.com/airbytehq/airbyte/pull/7159) | Add oauth2.0 support |
| 0.2.10 | 2021-12-21 | [9000](https://github.com/airbytehq/airbyte/pull/9000) | Update connector fields title/description |
| 0.2.9 | 2021-12-13 | [7975](https://github.com/airbytehq/airbyte/pull/7975) | Updated JSON schemas |
| 0.2.8 | 2021-08-17 | [5481](https://github.com/airbytehq/airbyte/pull/5481) | Remove date-time type from some fields |
| 0.2.7 | 2021-08-03 | [5137](https://github.com/airbytehq/airbyte/pull/5137) | Source Mailchimp: fix primary key for email activities |
| 0.2.6 | 2021-07-28 | [5024](https://github.com/airbytehq/airbyte/pull/5024) | Source Mailchimp: handle records with no no "activity" field in response |
| 0.2.5 | 2021-07-08 | [4621](https://github.com/airbytehq/airbyte/pull/4621) | Mailchimp fix url-base |
| 0.2.4 | 2021-06-09 | [4285](https://github.com/airbytehq/airbyte/pull/4285) | Use datacenter URL parameter from apikey |
| 0.2.3 | 2021-06-08 | [3973](https://github.com/airbytehq/airbyte/pull/3973) | Add AIRBYTE_ENTRYPOINT for Kubernetes support |
| 0.2.2 | 2021-06-08 | [3415](https://github.com/airbytehq/airbyte/pull/3415) | Get Members activities |
| 0.2.1 | 2021-04-03 | [2726](https://github.com/airbytehq/airbyte/pull/2726) | Fix base connector versioning |
| 0.2.0 | 2021-03-09 | [2238](https://github.com/airbytehq/airbyte/pull/2238) | Protocol allows future/unknown properties |
| 0.1.4 | 2020-11-30 | [1046](https://github.com/airbytehq/airbyte/pull/1046) | Add connectors using an index YAML file |

</details>

</HideInUI>
