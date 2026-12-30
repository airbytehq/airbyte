# Pipedrive

This page contains the setup guide and reference information for the Pipedrive source connector.

## Prerequisites

- A Pipedrive account.
- To authenticate with OAuth on Airbyte Cloud, nothing else. You authorize Airbyte's Pipedrive app during setup.
- To authenticate with an API token, or on self-managed Airbyte, a personal API token. API access must be enabled for your Pipedrive user.

## Setup guide

### Step 1: Set up Pipedrive

The connector authenticates with OAuth or with a personal API token. Either credential belongs to one Pipedrive user, so the connector can only read data that user is allowed to see.

**OAuth (default on Airbyte Cloud)**: No preparation is needed. During setup you authorize Airbyte's Pipedrive app in a browser window, and Pipedrive returns your company's own API host, which the connector uses for every request. Pipedrive asks you to accept all of the app's scopes at once. The `roles`, `permission_sets` and `permission_set_assignments` streams rely on the app's `admin` scope, which Pipedrive only honors when the user who authorizes the app is a company admin. See Pipedrive's [scopes and permission explanations](https://pipedrive.readme.io/docs/marketplace-scopes-and-permissions-explanations).

**API token**:

1. In the Pipedrive web app, click your account name (top right), then **Company settings** > **Personal preferences** > **API**.
2. Copy the API token shown on that page. See [How to find the API token](https://pipedrive.readme.io/docs/how-to-find-the-api-token) for screenshots.

Pipedrive allows one active API token per user. If you regenerate it, update the connector configuration. If you belong to more than one company, each company has its own token.

If the **API** tab isn't visible, your company admin hasn't enabled API access for your permission set. Ask them to follow [Enabling API for company users](https://pipedrive.readme.io/docs/enabling-api-for-company-users).

### Step 2: Set up the Pipedrive connector in Airbyte

1. In the Airbyte UI, go to **Sources** and click **+ New source**.
2. Select **Pipedrive** from the list.
3. Enter a name for the source.
4. Fill in the fields below, then click **Set up source**.

<FieldAnchor field="credentials">

**Authentication**: Choose **OAuth2.0** and click **Authenticate your Pipedrive account**, or choose **API Token** and paste the token you copied in Step 1. Airbyte sends the API token in the `x-api-token` header on every request; it never appears in URLs. On self-managed Airbyte, choose **API Token** unless you registered your own Pipedrive OAuth app (see Pipedrive's [OAuth authorization guide](https://pipedrive.readme.io/docs/marketplace-oauth-authorization)).

</FieldAnchor>

<FieldAnchor field="replication_start_date">

**Start Date** (optional): A UTC date and time in the format `YYYY-MM-DDTHH:MM:SSZ`, for example `2017-01-25T00:00:00Z`. A space instead of `T` also works. Defaults to `2010-01-01T00:00:00Z` when left empty. Incremental streams only replicate records updated on or after this date. Full refresh streams ignore it, except `deal_products` and `deal_installments`, which only read the deals that `deals` and `deals_archived` return. See [Incremental sync and Start Date](#incremental-sync-and-start-date).

</FieldAnchor>

<FieldAnchor field="num_workers">

**Number of concurrent workers** (optional): How many streams Airbyte syncs in parallel, from 2 to 10; a value of 1 runs with 2 workers. Defaults to 3. All requests share one client-side request budget sized to Pipedrive's lowest-plan burst limit, so higher values rarely make a sync faster.

</FieldAnchor>

When you click **Set up source**, Airbyte tests the connection by calling the [Currencies](https://developers.pipedrive.com/docs/api/v1/Currencies#getCurrencies) endpoint. Every credential can read it, so the test passes even on an account that has no deals yet.

## Supported sync modes

The Pipedrive source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes):

| Feature                       | Supported?                              |
| :---------------------------- | :-------------------------------------- |
| Full Refresh Sync             | Yes                                     |
| Incremental Sync              | Yes                                     |
| Replicate Incremental Deletes | Yes (`deals` and `deals_archived` only) |
| SSL connection                | Yes                                     |
| Namespaces                    | No                                      |

## Supported Streams

Most streams read Pipedrive API v1; `deals`, `deals_archived`, `persons`, `organizations`, `activities`, `products`, `pipelines`, `stages`, `deal_products`, `deal_installments`, `product_variations`, `projects` and `tasks` read API v2. Ten streams support incremental sync: `deals`, `deals_archived`, `persons`, `organizations`, `activities`, `products`, `notes` and `leads` filter on the server with `updated_since`, while `files` and `deal_flow` filter client-side. The other twenty-seven streams are full refresh only. Stream names below match the names shown in Airbyte.

| Stream                       | Sync modes                | Notes                                                                                                                                                                                                                                                                                                         |
| :--------------------------- | :------------------------ | :------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `activities`                 | Full Refresh, Incremental | API v2 `api/v2/activities` with `include_fields=attendees`, so `attendees` lists invited users and guests. Cursor: `update_time`.                                                                                                                                                                             |
| `activity_fields`            | Full Refresh              | [ActivityFields](https://developers.pipedrive.com/docs/api/v1/ActivityFields#getActivityFields)                                                                                                                                                                                                               |
| `activity_types`             | Full Refresh              | [ActivityTypes](https://developers.pipedrive.com/docs/api/v1/ActivityTypes#getActivityTypes)                                                                                                                                                                                                                  |
| `call_logs`                  | Full Refresh              | Call logs of the connected user ([CallLogs](https://developers.pipedrive.com/docs/api/v1/CallLogs#getUserCallLogs)). Empty unless a phone integration is connected in Pipedrive.                                                                                                                              |
| `currencies`                 | Full Refresh              | [Currencies](https://developers.pipedrive.com/docs/api/v1/Currencies#getCurrencies)                                                                                                                                                                                                                           |
| `deal_fields`                | Full Refresh              | [DealFields](https://developers.pipedrive.com/docs/api/v1/DealFields#getDealFields)                                                                                                                                                                                                                           |
| `deal_flow`                  | Full Refresh, Incremental | Field change history of each deal returned by `deals` and `deals_archived` ([Deals getDealUpdates](https://developers.pipedrive.com/docs/api/v1/Deals#getDealUpdates)), one request per deal, so it is slow on large accounts. Cursor: `log_time`, filtered client-side.                                      |
| `deal_installments`          | Full Refresh              | Payment installments of deals returned by `deals` and `deals_archived` ([DealInstallments](https://developers.pipedrive.com/docs/api/v1/DealInstallments#getInstallments)), 100 deals per request. Installments are only available on Pipedrive's Growth plan and higher; the stream is empty on other plans. |
| `deal_products`              | Full Refresh              | Products attached to the deals returned by `deals` and `deals_archived`, fetched for 100 deals per request from API v2 `GET /api/v2/deals/products`.                                                                                                                                                          |
| `deals`                      | Full Refresh, Incremental | Not-archived deals from API v2 `GET /api/v2/deals` with `status=open,won,lost,deleted` (deals deleted within the last 30 days are included with `is_deleted: true`) and `include_fields=source_lead_id`. Cursor: `update_time`.                                                                               |
| `deals_archived`             | Full Refresh, Incremental | Archived deals from API v2 `GET /api/v2/deals/archived`, same fields and status handling as `deals`. Cursor: `update_time`.                                                                                                                                                                                   |
| `files`                      | Full Refresh, Incremental | API v1 `GET /v1/files` sorted by `id`; the connector reads the full list and keeps records modified on or after the cursor minus one hour. Cursor: `update_time`.                                                                                                                                             |
| `filters`                    | Full Refresh              | API v1 `/filters`.                                                                                                                                                                                                                                                                                            |
| `goals`                      | Full Refresh              | Everyone's goals, read once per assignee type (person, team and company) from [Goals](https://developers.pipedrive.com/docs/api/v1/Goals#getGoals).                                                                                                                                                           |
| `lead_labels`                | Full Refresh              | [LeadLabels](https://developers.pipedrive.com/docs/api/v1/LeadLabels#getLeadLabels)                                                                                                                                                                                                                           |
| `lead_sources`               | Full Refresh              | [LeadSources](https://developers.pipedrive.com/docs/api/v1/LeadSources#getLeadSources)                                                                                                                                                                                                                        |
| `leads`                      | Full Refresh, Incremental | Leads that are not archived ([Leads](https://developers.pipedrive.com/docs/api/v1/Leads#getLeads)) with the inclusive `updated_since` filter, sorted by `id`; each sync re-reads the hour before the cursor. Cursor: `update_time`.                                                                           |
| `leads_archived`             | Full Refresh              | Archived leads ([Leads getArchivedLeads](https://developers.pipedrive.com/docs/api/v1/Leads#getArchivedLeads)), which `leads` leaves out. Same fields as `leads`.                                                                                                                                             |
| `legacy_teams`               | Full Refresh              | [LegacyTeams](https://developers.pipedrive.com/docs/api/v1/LegacyTeams#getTeams). Pipedrive has deprecated this endpoint; the stream is empty when the Teams feature is disabled for your company, and fails if Pipedrive retires the endpoint.                                                               |
| `mail`                       | Full Refresh              | Messages in each mail thread, fetched with one request per thread ([Mailbox getMailThreadMessages](https://developers.pipedrive.com/docs/api/v1/Mailbox#getMailThreadMessages)). See [Mail streams](#mail-streams).                                                                                           |
| `mailThreads`                | Full Refresh              | Mail threads from the `inbox`, `drafts`, `sent`, and `archive` folders ([Mailbox getMailThreads](https://developers.pipedrive.com/docs/api/v1/Mailbox#getMailThreads)). See [Mail streams](#mail-streams).                                                                                                    |
| `notes`                      | Full Refresh, Incremental | API v1 `GET /v1/notes` with the inclusive `updated_since` filter, sorted by `id`; each sync re-reads the hour before the cursor. Cursor: `update_time`.                                                                                                                                                       |
| `organization_fields`        | Full Refresh              | [OrganizationFields](https://developers.pipedrive.com/docs/api/v1/OrganizationFields#getOrganizationFields)                                                                                                                                                                                                   |
| `organizations`              | Full Refresh, Incremental | API v2 `api/v2/organizations`, cursor: `update_time`.                                                                                                                                                                                                                                                         |
| `permission_set_assignments` | Full Refresh              | Users assigned to each permission set ([PermissionSets](https://developers.pipedrive.com/docs/api/v1/PermissionSets#getPermissionSetAssignments)). Requires an admin user; the stream is empty otherwise.                                                                                                     |
| `permission_sets`            | Full Refresh              | [PermissionSets](https://developers.pipedrive.com/docs/api/v1/PermissionSets#getPermissionSets)                                                                                                                                                                                                               |
| `person_fields`              | Full Refresh              | [PersonFields](https://developers.pipedrive.com/docs/api/v1/PersonFields#getPersonFields)                                                                                                                                                                                                                     |
| `persons`                    | Full Refresh, Incremental | API v2 `api/v2/persons`, cursor: `update_time`.                                                                                                                                                                                                                                                               |
| `pipelines`                  | Full Refresh              | API v2 `api/v2/pipelines`.                                                                                                                                                                                                                                                                                    |
| `product_fields`             | Full Refresh              | [ProductFields](https://developers.pipedrive.com/docs/api/v1/ProductFields#getProductFields)                                                                                                                                                                                                                  |
| `product_variations`         | Full Refresh              | Variations of every product ([Products getProductVariations](https://developers.pipedrive.com/docs/api/v1/Products#getProductVariations)), one request per product. The Start Date does not apply.                                                                                                            |
| `products`                   | Full Refresh, Incremental | API v2 `api/v2/products`, cursor: `update_time`.                                                                                                                                                                                                                                                              |
| `projects`                   | Full Refresh              | Active and archived projects ([Projects](https://developers.pipedrive.com/docs/api/v1/Projects#getProjects)), including deleted projects with `status: deleted`. Requires the Projects add-on; the stream is empty otherwise.                                                                                 |
| `roles`                      | Full Refresh              | [Roles](https://developers.pipedrive.com/docs/api/v1/Roles#getRoles)                                                                                                                                                                                                                                          |
| `stages`                     | Full Refresh              | API v2 `api/v2/stages`.                                                                                                                                                                                                                                                                                       |
| `tasks`                      | Full Refresh              | Project tasks ([Tasks](https://developers.pipedrive.com/docs/api/v1/Tasks#getTasks)). Requires the Projects add-on; the stream is empty otherwise. Pipedrive marks the Tasks API as beta.                                                                                                                     |
| `users`                      | Full Refresh              | API v1 `/users`.                                                                                                                                                                                                                                                                                              |

### Incremental sync and Start Date

`deals`, `deals_archived`, `persons`, `organizations`, `activities`, `products`, `notes` and `leads` send the Start Date, or the last saved cursor, to Pipedrive as the `updated_since` parameter. The filter is inclusive, so every incremental run re-emits the record whose `update_time` equals the saved cursor; destinations deduplicate it on the primary key. `files` reads the full list sorted by `id` and keeps the records modified on or after the cursor. `files`, `notes` and `leads` also re-read the hour before the saved cursor, so a record edited while a sync was reading the list is not missed. `deal_flow` reads the change history of each deal that `deals` and `deals_archived` return and keeps the changes whose `log_time` is on or after the cursor; it doesn't re-read the previous hour. `pipelines`, `stages`, `filters` and `users` are full refresh: the v2 pipelines and stages endpoints have no `updated_since` parameter, and the v1 filters and users endpoints return short unpaginated lists. Full refresh streams ignore the Start Date and return all records, except `deal_products` and `deal_installments`, which only cover the deals that `deals` and `deals_archived` return for the Start Date. `product_variations` reads the variations of every product on every sync.

`deals` and `deals_archived` request `status=open,won,lost,deleted`, so deals deleted within the last 30 days are returned with `is_deleted: true`. `projects` requests every project status, so deleted projects are returned with `status: deleted`. No other stream requests deleted records; the `is_deleted` field on other API v2 records and on `users` is passed through as Pipedrive returns it. Archived deals are delivered by `deals_archived` and carry `is_archived: true`.

### Custom fields

Pipedrive lets you add custom fields to deals, persons, organizations, products, and activities. The API returns each custom field as a 40-character hash key rather than a readable name. API v2 streams expose these values under the `custom_fields` object; `leads` and `leads_archived` come from API v1 and return them as top-level hash keys. To map a hash key to its label and type, sync the matching `*_fields` stream (`deal_fields`, `person_fields`, `organization_fields`, `product_fields`, or `activity_fields`) and join on the `key` column.

Monetary custom fields are objects with `value` and `currency` keys instead of the separate `<hash>` and `<hash>_currency` fields that API v1 returned.

### Mail streams

`mailThreads` lists threads from the mailbox of the Pipedrive user the source connects as. It queries each of the `inbox`, `drafts`, `sent`, and `archive` folders separately, so a thread that appears in more than one folder may be returned more than once. `mail` then requests the messages of every thread returned by `mailThreads`, one request per thread. Both streams are full refresh only, and you only see mail for the connected Pipedrive user, not for the whole company. If that user has not connected a mailbox to Pipedrive (Mail sync), both streams return no records.

## Performance considerations

Pipedrive enforces per-company, token-based [rate limits](https://pipedrive.readme.io/docs/core-api-concepts-rate-limiting) that depend on your plan and the number of seats. The connector throttles itself to 20 requests per rolling 2 seconds across all streams, the burst limit of Pipedrive's lowest plan, so bursts rarely trigger a 429 no matter how many workers you configure. When Pipedrive answers with HTTP 429, the connector waits for the window reported in the `x-ratelimit-reset` header, falls back to exponential backoff when the header is missing, and retries up to ten times before failing the sync. If the header asks for a wait of 300 seconds or more, the connector stops the sync with a retryable error instead of waiting. Two limits apply: a rolling 2-second burst window per API token (20 to 120 requests depending on your plan) that recovers after a short wait, and a daily token budget for the whole company (30,000 tokens times the plan multiplier and the number of seats, shared by every API token and app in the company) that, once exhausted, rejects every request until midnight in Pipedrive's server timezone. Waiting does not help in the second case. If your account is close to its limits, run fewer streams per connection or schedule syncs less often.

The following streams make requests per parent record, so they can be slow on large accounts and spend more of the daily token budget:

- `deal_products` makes one request per 100 deals returned by `deals` and `deals_archived` (10 tokens each).
- `product_variations` makes one request per product on every sync, whatever the Start Date (10 tokens each).
- `mail` makes one request per mail thread (20 tokens each).
- `deal_flow` makes one request per deal returned by `deals` and `deals_archived` (40 tokens each).
- `deal_installments` makes one request per 100 deals returned by `deals` and `deals_archived` (10 tokens each).

Consider leaving these streams disabled unless you need them.

## Limitations & Troubleshooting

<details>
<summary>Expand to see details about Pipedrive connector limitations and troubleshooting.</summary>

### Connector limitations

How the connector treats Pipedrive HTTP errors:

| HTTP status        | Behavior                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| :----------------- | :-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 401, 402, 403      | The sync fails with a configuration error that includes Pipedrive's error text. For `deal_flow`, `mail` and `product_variations`, a 403 on a single parent record is skipped and the sync continues; `deal_products` asks for 100 deals at once, so a 403 skips that batch. If the token can't read any deal products, deal changes, mail messages or product variations at all, those streams finish empty rather than failing. `projects`, `tasks` and `deal_installments` treat a 402 or 403 on the whole endpoint, and `legacy_teams` and `permission_set_assignments` a 403, as a feature that isn't available on the account or to the token's user, and return no records instead of failing. Cloudflare's HTML 403, sent after repeated rate-limit violations, always fails the sync. |
| 404, 410           | For `deal_flow`, `mail` and `product_variations`, a parent deal, mail thread or product deleted after the parent stream was read is skipped (an HTML 404 page fails instead); `deal_products` asks for 100 deals at once and Pipedrive leaves out deals it no longer has. `projects` and `tasks` return no records on a JSON 404, and `permission_set_assignments` skips a permission set without assignments (404). On other streams these fail the sync.                                                                                                                                                                                                                                                                                                                                    |
| 415                | Pipedrive reports that a feature isn't enabled for your company. `legacy_teams`, `projects`, `tasks` and `deal_installments` return no records; other streams fail with a configuration error that asks you to enable the feature or deselect the stream.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| 429                | Rate limited; retried as described under [Performance considerations](#performance-considerations).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| 500, 502, 503, 504 | Temporary Pipedrive errors; retried with backoff.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| 501                | The sync fails with a system error: the connector sent a request Pipedrive does not implement. Report it to Airbyte.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |

- Deletions are replicated for `deals` and `deals_archived`, for 30 days after the deletion (`is_deleted: true`), and for `projects` (`status: deleted`). Records deleted in other streams stay in your destination until you clear and resync the stream.
- With OAuth, requests go to the company host Pipedrive returned during authorization (`https://<company>.pipedrive.com/api/...`); with an API token they go to `https://api.pipedrive.com`.
- With OAuth, Pipedrive issues access tokens that expire after 60 minutes, and the connector refreshes them automatically. The refresh token itself expires if it isn't used for 60 days, so a source that doesn't sync for 60 days must be re-authenticated. See Pipedrive's [OAuth authorization guide](https://pipedrive.readme.io/docs/marketplace-oauth-authorization).
- With OAuth, a 403 "Scope and URL mismatch" means Airbyte's Pipedrive app lacks the scope a stream needs. It fails the sync with a configuration error on every stream, including those that otherwise skip a 403.

### Troubleshooting

- **Missing streams or empty streams**: Records are limited to what the connected Pipedrive user can see. Connect as a user with broader visibility, or as an admin. `mail` and `mailThreads` are empty unless that user has a mailbox connected in Pipedrive. `projects`, `tasks`, `deal_installments`, `legacy_teams` and `permission_set_assignments` finish with no records, and an info-level log line naming the stream, when your plan or the connected user can't access that feature.
- **Records missing from incremental streams**: Incremental streams only replicate records modified on or after the Start Date, or after the last saved cursor on later syncs. Records that haven't been modified since the Start Date are excluded; move the Start Date earlier or clear the stream to backfill them.
- **Custom fields appear as hash keys**: This is expected. See [Custom fields](#custom-fields).
- **Syncs fail with HTTP 429**: The retries were exhausted, which usually means the daily token budget is spent. The budget is shared by every integration in your Pipedrive company, so another integration can spend it too. Reduce the number of enabled streams, increase the interval between syncs, or upgrade the plan.
- **Setup or syncs fail with HTTP 401, 402, 403 or 415**: The message carries Pipedrive's own error text. 415 means a feature the stream reads isn't enabled for your company: enable it in Pipedrive or deselect the stream. With an API token, 401 means the token was not copied in full, has been regenerated, or API access is disabled for the user (see Step 1); with OAuth the connector first refreshes the access token once and retries, so a 401 that remains means the authorization expired or was revoked: re-authenticate the source. 402 means the company account is not active. 403 means the connected user lacks permission for that data, Cloudflare blocked the requests after repeated rate-limit violations, or, with OAuth and the text "Scope and URL mismatch", Airbyte's app lacks a scope: deselect the stream and contact Airbyte support (with your own OAuth app, grant the scope in the Pipedrive Developer Hub and re-authenticate).
- **Syncs fail because Pipedrive answered with an HTML page instead of JSON**: Cloudflare blocks the requests with an HTML page after repeated rate-limit violations: reduce the sync frequency and retry later. If it keeps happening, Pipedrive may no longer serve an endpoint the stream reads; report it to Airbyte with the stream name. This message comes from `deal_flow`, `mail`, `product_variations`, `deal_products`, `deal_installments`, `projects`, `tasks`, `legacy_teams` and `permission_set_assignments`.

</details>

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

| Version | Date | Pull Request | Subject |
| :------ | :--------- | :------------------------------------------------------- | :---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 5.1.0 | 2026-12-07 | [94079](https://github.com/airbytehq/airbyte/pull/94079) | Request `attendees` on `activities` and `source_lead_id` on `deals` and `deals_archived` with `include_fields`; API v2 omits both unless asked, so the columns were empty since 3.0.0 |
| 5.0.4 | 2026-11-17 | [93308](https://github.com/airbytehq/airbyte/pull/93308) | Update dependencies |
| 5.0.3 | 2026-11-10 | [91677](https://github.com/airbytehq/airbyte/pull/91677) | Update dependencies |
| 5.0.2 | 2026-11-03 | [90685](https://github.com/airbytehq/airbyte/pull/90685) | Update dependencies |
| 5.0.1 | 2026-11-02 | [90176](https://github.com/airbytehq/airbyte/pull/90176) | Mark the connector as certified |
| 5.0.0 | 2026-11-01 | [90177](https://github.com/airbytehq/airbyte/pull/90177) | Type the remaining date and time fields on nine streams and correct declared shapes on goals, leads, mailThreads and deal_fields; declare fields Pipedrive returns without documenting them |
| 4.2.1 | 2026-10-28 | [90148](https://github.com/airbytehq/airbyte/pull/90148) | Read `call_logs`, `product_variations` and `leads_archived` in the standard tests, fail `legacy_teams` when Pipedrive retires its endpoint instead of returning no records, and allow `null` on eight `mailThreads` fields the API reference marks nullable |
| 4.2.0 | 2026-10-28 | [85773](https://github.com/airbytehq/airbyte/pull/85773) | Add OAuth2.0 as the default authentication; existing API token configs move into `credentials` automatically |
| 4.1.3 | 2026-10-27 | [90008](https://github.com/airbytehq/airbyte/pull/90008) | Update dependencies |
| 4.1.2 | 2026-10-24 | [89714](https://github.com/airbytehq/airbyte/pull/89714) | Rebuild error handling for child and plan-gated streams as one handler per stream; an unexpected HTML page on those streams, such as an endpoint Pipedrive no longer serves, now fails the sync instead of reading as empty or being retried |
| 4.1.1 | 2026-10-20 | [89349](https://github.com/airbytehq/airbyte/pull/89349) | Update dependencies |
| 4.1.0 | 2026-10-14 | [88479](https://github.com/airbytehq/airbyte/pull/88479) | Add the `product_variations` and `leads_archived` streams, read everyone's goals and deleted projects, declare missing Pipedrive fields, send the API token in a header and fix error handling and paging gaps |
| 4.0.1 | 2026-10-13 | [88753](https://github.com/airbytehq/airbyte/pull/88753) | Update dependencies |
| 4.0.0 | 2026-10-06 | [87669](https://github.com/airbytehq/airbyte/pull/87669) | Correct declared field types to match the Pipedrive API reference (lead ids on notes and files are strings) and declare the missing vendor fields on mail, mailThreads, notes and permission_sets |
| 3.0.5 | 2026-10-06 | [87979](https://github.com/airbytehq/airbyte/pull/87979) | Update dependencies |
| 3.0.4 | 2026-09-29 | [87265](https://github.com/airbytehq/airbyte/pull/87265) | Update dependencies |
| 3.0.3 | 2026-09-22 | [86762](https://github.com/airbytehq/airbyte/pull/86762) | Update dependencies |
| 3.0.2 | 2026-09-15 | [86184](https://github.com/airbytehq/airbyte/pull/86184) | Update dependencies |
| 3.0.1 | 2026-09-14 | [85919](https://github.com/airbytehq/airbyte/pull/85919) | Test-only release: cover the streams the sandbox cannot populate with mock-server tests and make the 429 retry test deterministic |
| 3.0.0 | 2026-09-14 | [85812](https://github.com/airbytehq/airbyte/pull/85812) | Read `deals`, `persons`, `organizations`, `activities`, `products`, `pipelines`, `stages` and `deal_products` from Pipedrive API v2, add the `deals_archived` stream, read `notes`, `files`, `filters`, `users` and `leads` from their list endpoints instead of Recents, add primary keys to twelve streams, type the date fields and expose deleted deals |
| 2.6.0 | 2026-09-10 | [85775](https://github.com/airbytehq/airbyte/pull/85775) | Add the `call_logs`, `lead_sources`, `legacy_teams`, `projects`, `tasks`, `deal_installments`, `deal_flow` and `permission_set_assignments` streams |
| 2.5.0 | 2026-09-10 | [85772](https://github.com/airbytehq/airbyte/pull/85772) | Throttle requests to Pipedrive's burst limit with one shared API budget and add the `num_workers` option for parallel streams |
| 2.4.7 | 2026-09-10 | [85774](https://github.com/airbytehq/airbyte/pull/85774) | Make Start Date optional with a default, rewrite the spec tooltips and migrate pre-2.0.0 configurations automatically |
| 2.4.6 | 2026-09-09 | [85770](https://github.com/airbytehq/airbyte/pull/85770) | Classify Pipedrive HTTP errors, wait on `x-ratelimit-reset` for 429s and skip inaccessible parent records in `deal_products` and `mail` |
| 2.4.5 | 2026-09-09 | [85767](https://github.com/airbytehq/airbyte/pull/85767) | Restructure the documentation and add contributor guides |
| 2.4.4 | 2026-09-09 | [85763](https://github.com/airbytehq/airbyte/pull/85763) | Set the heartbeat timeout, add a CODEOWNERS entry and tidy the changelog |
| 2.4.3 | 2026-09-09 | [85764](https://github.com/airbytehq/airbyte/pull/85764) | Use the `currencies` stream for the connection check and add suggested streams |
| 2.4.2 | 2026-09-09 | [85766](https://github.com/airbytehq/airbyte/pull/85766) | Make pagination null-safe for responses without `additional_data`, fixing the `mail` stream |
| 2.4.1 | 2026-09-09 | [85762](https://github.com/airbytehq/airbyte/pull/85762) | Fix `components.py` import failure on Python 3.11+ (use `default_factory` for decoder) and move to SDM 7.28.3 |
| 2.4.0 | 2025-02-28 | [54716](https://github.com/airbytehq/airbyte/pull/54716) | Refactor: Optimize Parameters, remove redundant code and Improve Manifest Readability |
| 2.3.8 | 2025-02-22 | [47292](https://github.com/airbytehq/airbyte/pull/47292) | Migrate to manifest only format |
| 2.3.7 | 2025-02-08 | [53488](https://github.com/airbytehq/airbyte/pull/53488) | Update dependencies |
| 2.3.6 | 2025-02-01 | [52986](https://github.com/airbytehq/airbyte/pull/52986) | Update dependencies |
| 2.3.5 | 2025-01-25 | [52477](https://github.com/airbytehq/airbyte/pull/52477) | Update dependencies |
| 2.3.4 | 2025-01-18 | [51922](https://github.com/airbytehq/airbyte/pull/51922) | Update dependencies |
| 2.3.3 | 2025-01-11 | [51305](https://github.com/airbytehq/airbyte/pull/51305) | Update dependencies |
| 2.3.2 | 2025-01-04 | [50929](https://github.com/airbytehq/airbyte/pull/50929) | Update dependencies |
| 2.3.1 | 2024-12-28 | [50288](https://github.com/airbytehq/airbyte/pull/50288) | Update dependencies |
| 2.3.0 | 2024-12-17 | [48615](https://github.com/airbytehq/airbyte/pull/48615) | Update airbyte-cdk to use concurrency |
| 2.2.28 | 2024-12-14 | [49692](https://github.com/airbytehq/airbyte/pull/49692) | Update dependencies |
| 2.2.27 | 2024-12-12 | [49041](https://github.com/airbytehq/airbyte/pull/49041) | Make the Docker image rootless (requires Airbyte platform 0.64 or later) |
| 2.2.26 | 2024-11-04 | [48293](https://github.com/airbytehq/airbyte/pull/48293) | Update dependencies |
| 2.2.25 | 2024-10-29 | [47743](https://github.com/airbytehq/airbyte/pull/47743) | Update dependencies |
| 2.2.24 | 2024-10-28 | [47103](https://github.com/airbytehq/airbyte/pull/47103) | Update dependencies |
| 2.2.23 | 2024-10-12 | [46822](https://github.com/airbytehq/airbyte/pull/46822) | Update dependencies |
| 2.2.22 | 2024-10-05 | [46487](https://github.com/airbytehq/airbyte/pull/46487) | Update dependencies |
| 2.2.21 | 2024-09-28 | [46132](https://github.com/airbytehq/airbyte/pull/46132) | Update dependencies |
| 2.2.20 | 2024-09-21 | [45748](https://github.com/airbytehq/airbyte/pull/45748) | Update dependencies |
| 2.2.19 | 2024-09-14 | [45556](https://github.com/airbytehq/airbyte/pull/45556) | Update dependencies |
| 2.2.18 | 2024-09-07 | [45303](https://github.com/airbytehq/airbyte/pull/45303) | Update dependencies |
| 2.2.17 | 2024-08-31 | [44981](https://github.com/airbytehq/airbyte/pull/44981) | Update dependencies |
| 2.2.16 | 2024-08-24 | [44644](https://github.com/airbytehq/airbyte/pull/44644) | Update dependencies |
| 2.2.15 | 2024-08-17 | [44316](https://github.com/airbytehq/airbyte/pull/44316) | Update dependencies |
| 2.2.14 | 2024-08-12 | [43888](https://github.com/airbytehq/airbyte/pull/43888) | Update dependencies |
| 2.2.13 | 2024-08-10 | [43679](https://github.com/airbytehq/airbyte/pull/43679) | Update dependencies |
| 2.2.12 | 2024-08-03 | [43056](https://github.com/airbytehq/airbyte/pull/43056) | Update dependencies |
| 2.2.11 | 2024-07-27 | [42287](https://github.com/airbytehq/airbyte/pull/42287) | Update dependencies |
| 2.2.10 | 2024-07-13 | [41729](https://github.com/airbytehq/airbyte/pull/41729) | Update dependencies |
| 2.2.9 | 2024-07-10 | [41465](https://github.com/airbytehq/airbyte/pull/41465) | Update dependencies |
| 2.2.8 | 2024-07-09 | [41082](https://github.com/airbytehq/airbyte/pull/41082) | Update dependencies |
| 2.2.7 | 2024-07-06 | [40778](https://github.com/airbytehq/airbyte/pull/40778) | Update dependencies |
| 2.2.6 | 2024-06-25 | [40501](https://github.com/airbytehq/airbyte/pull/40501) | Update dependencies |
| 2.2.5 | 2024-06-22 | [40171](https://github.com/airbytehq/airbyte/pull/40171) | Update dependencies |
| 2.2.4 | 2024-06-04 | [39095](https://github.com/airbytehq/airbyte/pull/39095) | [autopull] Upgrade base image to v1.2.1 |
| 2.2.3 | 2024-05-20 | [38405](https://github.com/airbytehq/airbyte/pull/38405) | [autopull] base image + poetry + up_to_date |
| 2.2.2 | 2024-01-11 | [34153](https://github.com/airbytehq/airbyte/pull/34153) | prepare for airbyte-lib |
| 2.2.1 | 2023-11-06 | [31147](https://github.com/airbytehq/airbyte/pull/31147) | Bugfix: handle records with a null data field |
| 2.2.0 | 2023-10-25 | [31707](https://github.com/airbytehq/airbyte/pull/31707) | Add new stream mail |
| 2.1.0 | 2023-10-10 | [31184](https://github.com/airbytehq/airbyte/pull/31184) | Add new stream goals |
| 2.0.1 | 2023-10-13 | [31151](https://github.com/airbytehq/airbyte/pull/31151) | Add additionalProperties in schemas to read custom fields |
| 2.0.0 | 2023-08-09 | [29293](https://github.com/airbytehq/airbyte/pull/29293) | Migrated to Low-Code CDK |
| 1.0.0 | 2023-06-29 | [27832](https://github.com/airbytehq/airbyte/pull/27832) | Remove `followers_count` field from `Products` stream |
| 0.1.19 | 2023-07-05 | [27967](https://github.com/airbytehq/airbyte/pull/27967) | Update `OrganizationFields` and `ProductFields` with `display_field` field |
| 0.1.18 | 2023-06-02 | [26892](https://github.com/airbytehq/airbyte/pull/26892) | Update `DialFields` schema with `pipeline_ids` property |
| 0.1.17 | 2023-03-21 | [24282](https://github.com/airbytehq/airbyte/pull/24282) | Bugfix handle missed `cursor_field` |
| 0.1.16 | 2023-03-08 | [23789](https://github.com/airbytehq/airbyte/pull/23789) | Add 11 new streams |
| 0.1.15 | 2023-03-02 | [23705](https://github.com/airbytehq/airbyte/pull/23705) | Disable OAuth |
| 0.1.14 | 2023-03-01 | [23539](https://github.com/airbytehq/airbyte/pull/23539) | Fix schema for "activities", "check" works if empty "deals" |
| 0.1.13 | 2022-09-16 | [16799](https://github.com/airbytehq/airbyte/pull/16799) | Migrate to per-stream state |
| 0.1.12 | 2022-05-23 | [13082](https://github.com/airbytehq/airbyte/pull/13082) | Remove date-time format from schemas |
| 0.1.11 | 2022-05-16 | [12867](https://github.com/airbytehq/airbyte/pull/12867) | Add unit tests |
| 0.1.10 | 2022-04-26 | [11870](https://github.com/airbytehq/airbyte/pull/11870) | Add 3 streams: DealFields, OrganizationFields and PersonFields |
| 0.1.9 | 2021-12-07 | [8582](https://github.com/airbytehq/airbyte/pull/8582) | Update connector fields title/description |
| 0.1.8 | 2021-11-16 | [7875](https://github.com/airbytehq/airbyte/pull/7875) | Extend schema for "persons" stream |
| 0.1.7 | 2021-11-15 | [7968](https://github.com/airbytehq/airbyte/pull/7968) | Update oAuth flow config |
| 0.1.6 | 2021-10-05 | [6821](https://github.com/airbytehq/airbyte/pull/6821) | Add OAuth support |
| 0.1.5 | 2021-09-27 | [6441](https://github.com/airbytehq/airbyte/pull/6441) | Fix normalization error |
| 0.1.4 | 2021-08-26 | [5943](https://github.com/airbytehq/airbyte/pull/5943) | Add organizations stream |
| 0.1.3 | 2021-08-26 | [5642](https://github.com/airbytehq/airbyte/pull/5642) | Remove date-time from deals stream |
| 0.1.2 | 2021-07-23 | [4912](https://github.com/airbytehq/airbyte/pull/4912) | Update money type to support floating point |
| 0.1.1 | 2021-07-19 | [4686](https://github.com/airbytehq/airbyte/pull/4686) | Update spec.json |
| 0.1.0 | 2021-07-19 | [4686](https://github.com/airbytehq/airbyte/pull/4686) | 🎉 New source: Pipedrive connector |
