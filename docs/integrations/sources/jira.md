# Jira

<HideInUI>

This page contains the setup guide and reference information for the [Jira](https://developer.atlassian.com/cloud/jira/platform/) source connector.

</HideInUI>

## Prerequisites

- A Jira Cloud site hostname, for example `airbyteio.atlassian.net`
- One of the following authentication methods:
  - OAuth 2.0 access to Jira
  - An Atlassian account email and an Atlassian API token without scopes
  - An Atlassian Service Account API token
- Jira permissions for the data you want to sync. To sync all workflow records, the authenticating user needs the **Administer Jira** global permission. Project-scoped workflows require at least one of the **Administer projects** and **View (read-only) workflow** project permissions.

## Setup guide

### Step 1: Set up Jira

Choose how you want Airbyte to authenticate to Jira.

- To use OAuth 2.0, authorize Airbyte to access your Jira site. If you configure a custom OAuth app, see Atlassian's [OAuth 2.0 (3LO) documentation](https://developer.atlassian.com/cloud/oauth/getting-started/implementing-oauth-3lo/). The connector requests the scopes it needs, including `offline_access`, `read:workflow:jira`, and `manage:jira-configuration`.
- To use an API token, create an Atlassian API token without scopes by following Atlassian's [API token instructions](https://support.atlassian.com/atlassian-account/docs/manage-api-tokens-for-your-atlassian-account/). API token authentication uses HTTP Basic authentication with your Atlassian account email and Jira site hostname.
- To use a Service Account token, create an Atlassian Service Account API token with scopes by following Atlassian's [Service Account API token instructions](https://support.atlassian.com/user-management/docs/manage-api-tokens-for-service-accounts/).

### Step 2: Set up the Jira connector in Airbyte

<!-- env:cloud -->

#### For Airbyte Cloud:

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. Click Sources and then click + New source.
3. On the Set up the source page, select Jira from the Source type dropdown.
4. Enter a name for the Jira connector.
5. Choose an authentication method. To use OAuth 2.0, authenticate your Jira account. To use API token authentication, enter the **Email** for your Atlassian account and the **API Token** you created. To use Service Account authentication, enter the **Service Account Token**.
6. Enter the **Domain** for your Jira site, for example `airbyteio.atlassian.net`. Don't include `https://` or a path.
7. Enter the list of **Projects (Optional)** to replicate data for, or leave it empty to replicate data for all projects the authenticated user can access.
8. Enter the **Start Date (Optional)** from which you'd like to replicate Jira data in the format `YYYY-MM-DDTHH:MM:SSZ`. The connector uses this value only for these streams: Board Issues, Issue Changelogs, Issue Comments, Issue Worklogs, Issues, and Sprint Issues. Other streams always sync all available records.
9. In **Issues expand (Optional)**, select the extra data that the `issues` stream requests for each issue. The default selects all three options. To make the `issues` stream faster, remove the options that you don't need. For details, see [Issues stream expands](#issues-stream-expands).

<!-- /env:cloud -->

<!-- env:oss -->
#### For Airbyte Open Source:

1. Navigate to the Airbyte Open Source dashboard.
2. Click Sources and then click + New source.
3. On the Set up the source page, select Jira from the Source type dropdown.
4. Enter a name for the Jira connector.
5. Choose an authentication method. To use API token authentication, enter the **Email** for your Atlassian account and the **API Token** you created. To use OAuth 2.0, enter the client ID, client secret, and refresh token from your Atlassian OAuth app. To use Service Account authentication, enter the **Service Account Token**.
6. Enter the **Domain** for your Jira site, for example `airbyteio.atlassian.net`. Don't include `https://` or a path.
7. Enter the list of **Projects (Optional)** to replicate data for, or leave it empty to replicate data for all projects the authenticated user can access.
8. Enter the **Start Date (Optional)** from which you'd like to replicate Jira data in the format `YYYY-MM-DDTHH:MM:SSZ`. The connector uses this value only for these streams: Board Issues, Issue Changelogs, Issue Comments, Issue Worklogs, Issues, and Sprint Issues. Other streams always sync all available records.
9. In **Issues expand (Optional)**, select the extra data that the `issues` stream requests for each issue. The default selects all three options. To make the `issues` stream faster, remove the options that you don't need. For details, see [Issues stream expands](#issues-stream-expands).

<!-- /env:oss -->

### Use Atlassian Service Account API tokens

Atlassian Service Account API tokens must use Atlassian's Platform API Gateway. To use one in Airbyte, set **Authentication** to **Service Account** and enter the **Domain** for your Jira site. The connector resolves the Cloud ID from the domain, routes Jira requests through `https://api.atlassian.com/ex/jira/{cloudId}/`, and authenticates with a Bearer token.

To create a Service Account API token:

1. Go to [admin.atlassian.com](https://admin.atlassian.com/).
2. Go to **Directory** > **Service accounts**.
3. Create a service account, or choose an existing service account.
4. Under **Credentials**, click **Create credential**.
5. Select **API token**.
6. Set a token name and expiration date. The maximum expiration is 365 days.
7. Add the required scopes. You can paste the full comma-separated scope list into scope search to filter the list.
8. Select the scopes, click **Next**, and create the token.

Service Account API tokens use the same Jira OAuth scopes as OAuth 2.0 credentials. Select these scopes when creating the token:

```text
read:jira-work
read:jql:jira
read:group:jira
read:project-role:jira
read:issue-details:jira
read:status:jira
read:jira-user
read:user:jira
read:avatar:jira
read:webhook:jira
read:project-category:jira
read:screenable-field:jira
read:screen-field:jira
offline_access
read:board-scope:jira-software
read:project:jira
read:sprint:jira-software
read:application-role:jira
read:notification-scheme:jira
read:issue-security-scheme:jira
read:issue-security-level:jira
read:issue-type-scheme:jira
read:issue-type-screen-scheme:jira
read:permission-scheme:jira
read:screen:jira
read:screen-scheme:jira
read:screen-tab:jira
read:workflow:jira
read:workflow-scheme:jira
read:project.email:jira
read:custom-field-contextual-configuration:jira
manage:jira-configuration
```

You can paste this comma-separated scope list into Atlassian's scope search:

```text
read:jira-work,read:jql:jira,read:group:jira,read:project-role:jira,read:issue-details:jira,read:status:jira,read:jira-user,read:user:jira,read:avatar:jira,read:webhook:jira,read:project-category:jira,read:screenable-field:jira,read:screen-field:jira,offline_access,read:board-scope:jira-software,read:project:jira,read:sprint:jira-software,read:application-role:jira,read:notification-scheme:jira,read:issue-security-scheme:jira,read:issue-security-level:jira,read:issue-type-scheme:jira,read:issue-type-screen-scheme:jira,read:permission-scheme:jira,read:screen:jira,read:screen-scheme:jira,read:screen-tab:jira,read:workflow:jira,read:workflow-scheme:jira,read:project.email:jira,read:custom-field-contextual-configuration:jira,manage:jira-configuration
```

The service account must also have Jira app access and the project permissions required for the streams you sync. To sync all workflow records, the service account needs the **Administer Jira** global permission.

## Supported sync modes

The Jira source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

- [Full Refresh - Overwrite](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-overwrite/)
- [Full Refresh - Append](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-append)
- [Incremental - Append](https://docs.airbyte.com/understanding-airbyte/connections/incremental-append)
- [Incremental - Append + Deduped](https://docs.airbyte.com/understanding-airbyte/connections/incremental-append-deduped)

## Supported Streams

This connector outputs the following full refresh streams:

- [Application roles](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-application-roles/#api-rest-api-3-applicationrole-get)
- [Avatars](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-avatars/#api-rest-api-3-avatar-type-system-get)
- [Boards](https://developer.atlassian.com/cloud/jira/software/rest/api-group-other-operations/#api-agile-1-0-board-get)
- [Dashboards](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-dashboards/#api-rest-api-3-dashboard-get)
- [Filters](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-filters/#api-rest-api-3-filter-search-get)
- [Filter sharing](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-filter-sharing/#api-rest-api-3-filter-id-permission-get)
- [Groups](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-groups/#api-rest-api-3-groups-picker-get)
- [Issue fields](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-fields/#api-rest-api-3-field-get)
- [Issue custom field contexts](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-custom-field-contexts/#api-rest-api-3-field-fieldid-context-get)
- [Issue custom field options](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-custom-field-options/#api-rest-api-3-field-fieldid-context-contextid-option-get)
- [Issue link types](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-link-types/#api-rest-api-3-issuelinktype-get)
- [Issue navigator settings](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-navigator-settings/#api-rest-api-3-settings-columns-get)
- [Issue notification schemes](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-notification-schemes/#api-rest-api-3-notificationscheme-get)
- [Issue priorities](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-priorities/#api-rest-api-3-priority-get)
- [Issue properties](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-properties/#api-rest-api-3-issue-issueidorkey-properties-propertykey-get)
- [Issue remote links](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-remote-links/#api-rest-api-3-issue-issueidorkey-remotelink-get)
- [Issue resolutions](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-resolutions/#api-rest-api-3-resolution-search-get)
- [Issue security schemes](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-security-schemes/#api-rest-api-3-issuesecurityschemes-get)
- [Issue transitions](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issues/#api-rest-api-3-issue-issueidorkey-transitions-get)
- [Issue type schemes](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-type-schemes/#api-rest-api-3-issuetypescheme-get)
- [Issue type screen schemes](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-type-screen-schemes/#api-rest-api-3-issuetypescreenscheme-get)
- [Issue types](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-types/#api-group-issue-types)
- [Issue votes](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-votes/#api-group-issue-votes)
- [Issue watchers](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-watchers/#api-rest-api-3-issue-issueidorkey-watchers-get)
- [Jira settings](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-jira-settings/#api-rest-api-3-application-properties-get)
- [Labels](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-labels/#api-rest-api-3-label-get)
- [Permissions](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-permissions/#api-rest-api-3-mypermissions-get)
- [Permission schemes](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-permission-schemes/#api-rest-api-3-permissionscheme-get)
- [Projects](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-projects/#api-rest-api-3-project-search-get)
- [Project avatars](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-project-avatars/#api-rest-api-3-project-projectidorkey-avatars-get)
- [Project categories](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-project-categories/#api-rest-api-3-projectcategory-get)
- [Project components](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-project-components/#api-rest-api-3-project-projectidorkey-component-get)
- [Project email](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-project-email/#api-rest-api-3-project-projectid-email-get)
- [Project permission schemes](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-project-permission-schemes/#api-group-project-permission-schemes)
- [Project roles](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-project-roles#api-rest-api-3-role-get)
- [Project types](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-project-types/#api-rest-api-3-project-type-get)
- [Project versions](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-project-versions/#api-rest-api-3-project-projectidorkey-version-get)
- [Screens](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-screens/#api-rest-api-3-screens-get)
- [Screen tabs](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-screen-tabs/#api-rest-api-3-screens-screenid-tabs-get)
- [Screen tab fields](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-screen-tab-fields/#api-rest-api-3-screens-screenid-tabs-tabid-fields-get)
- [Screen schemes](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-screen-schemes/#api-rest-api-3-screenscheme-get)
- [Sprints](https://developer.atlassian.com/cloud/jira/software/rest/api-group-board/#api-rest-agile-1-0-board-boardid-sprint-get)
- [Time tracking](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-time-tracking/#api-rest-api-3-configuration-timetracking-list-get)
- [Users](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-user-search/#api-rest-api-3-user-search-get)
- [UsersGroupsDetailed](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-users/#api-rest-api-3-user-get)
- [Workflows](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-workflows/#api-rest-api-3-workflows-search-get)
- [Workflow schemes](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-workflow-schemes/#api-rest-api-3-workflowscheme-get)
- [Workflow statuses](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-workflow-statuses/#api-rest-api-3-status-get)
- [Workflow status categories](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-workflow-status-categories/#api-rest-api-3-statuscategory-get)

This connector outputs the following incremental streams:

- [Board issues](https://developer.atlassian.com/cloud/jira/software/rest/api-group-board/#api-rest-software-1-0-board-boardid-issue-get)
- [Issue changelogs](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issues/#api-rest-api-3-changelog-bulkfetch-post)
- [Issue comments](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-comments/#api-rest-api-3-issue-issueidorkey-comment-get)
- [Issue worklogs](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-worklogs/#api-rest-api-3-worklog-list-post)
- [Issues](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-search/#api-rest-api-3-search-get)
- [Sprint issues](https://developer.atlassian.com/cloud/jira/software/rest/api-group-sprint/#api-rest-software-1-0-sprint-sprintid-issue-get)

If there are more endpoints you'd like Airbyte to support, please [create an issue.](https://github.com/airbytehq/airbyte/issues/new/choose)

### Workflows stream

The `workflows` stream uses Jira's [`GET /rest/api/3/workflows/search`](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-workflows/#api-rest-api-3-workflows-search-get) endpoint. Jira's deprecated `GET /rest/api/3/workflow/search` endpoint is scheduled for removal on June 1, 2026, so version `5.0.0` of this connector moved the stream to the replacement endpoint.

If you sync the `workflows` stream and upgrade from a version earlier than `5.0.0`, refresh the source schema and clear the `workflows` stream before syncing again. For details, see the [Jira migration guide](/integrations/sources/jira-migrations#upgrading-to-500).

### Issues stream expands

The `issues` stream sends the Jira `expand` parameter to get more data for each issue. Use **Issues expand** (`issues_expand`) to select the options:

| Option | Field in `issues` records | Data |
| :--- | :--- | :--- |
| `renderedFields` | `renderedFields` | The issue fields in HTML format. |
| `transitions` | `transitions` | The transitions that are available from the current status of the issue. The `issue_transitions` stream syncs the same data. |
| `changelog` | `changelog` | Only the most recent changelog entries of the issue (40 entries in a test on a Jira Cloud site). Use the `issue_changelogs` stream for the full history. |

The default selects all three options, which is the same as the connector versions before `6.2.0`. Each option makes the `issues` stream slower, and `transitions` has the largest effect. In a test on a Jira Cloud site, the `issues` stream with all three options took about four times longer than with no options, and `transitions` caused about 80% of the difference.

On a source that has no saved value for this field, **Issues expand** shows no selected option until you save a value. The connector requests all three options in that case. When you change the field for the first time, select each option that you want to keep. To request no options, select an option, clear it, and save the source.

When you remove an option, the `issues` records do not contain the related field. The other fields and streams do not change, with one exception: the `expand` text field of each record does not contain the word `transitions` when `transitions` is not selected. If you remove an option from an existing connection, the destination keeps the old values of the field for the issues that the connector does not sync again.

### Streams on I/O Usage

In the list above, a subset of streams makes one HTTP request per issue. These streams can significantly slow down a sync when you have many issues. If you use one or more of these streams and experience slowness, filter the issue list using the **Projects** configuration field, or remove these streams from the sync.

* Issue comments
* Issue properties
* Issue remote links
* Issue transitions
* Issue votes
* Issue watchers

The Issue worklogs stream reads up to 1,000 worklogs per request, so it isn't in this list. It reads the worklogs that changed since the last sync for the whole site. If you set the **Projects** field, the stream sends one more request per 1,000 worklogs to keep only the worklogs of issues in those projects. Jira doesn't return a worklog that changed in the minute before the request, so the stream reads that worklog in the next sync.

The Issue changelogs stream reads the changelogs of up to 1,000 issues per request, so it isn't in this list. Its `created` and `updated` values are in UTC. In `items`, a key without a value (`from`, `fromString`, `to`, `toString`) is absent, and the items of one entry can be in a different sequence than in the Jira UI. If an issue changes during the sync, the stream can read its changelog again and emit its entries two times. A sync mode with deduplication removes these repeats; other sync modes keep them.

### Entity-Relationship Diagram (ERD)
<EntityRelationshipDiagram></EntityRelationshipDiagram>

## Troubleshooting

### A stream syncs no records or fewer records than you expect

Jira returns only the records the authenticating user or service account can see, so a missing stream is usually a permissions problem rather than a connector problem. Check that the account has Jira app access, the project permissions for the projects you sync, and, for the full `workflows` stream, the **Administer Jira** global permission.

The connector also skips any request that Jira answers with HTTP 400 instead of failing the sync. Jira returns 400 for requests it considers invalid, such as a stream that queries a Jira feature your site doesn't have enabled, so a stream can finish successfully with no records. Check the sync logs for 400 responses if a stream returns less data than you expect. `board_issues`, `issue_changelogs`, and `issue_worklogs` are the exceptions. `board_issues` fails the sync on HTTP 400, except for boards that Jira reports as having no columns with a mapped status, which it skips. `issue_changelogs` fails the sync on HTTP 400, because one request covers up to 1,000 issues. `issue_worklogs` fails the sync on HTTP 400, because one skipped request would drop up to 1,000 worklogs. If you set the **Projects** field, the stream also fails when Jira reports an error for the project of an issue. Run the sync again in that case. If it fails again, clear the **Projects** field to sync the worklogs of all projects. The stream also fails when 1,000 or more worklogs have the same update time, because the Jira API has no way to read past them.

### Recently updated issues are late or missing in `issues`, `board_issues`, or `sprint_issues`

The `issues`, `board_issues`, and `sprint_issues` streams read from Jira's issue search, which is [eventually consistent](https://developer.atlassian.com/cloud/jira/platform/search-and-reconcile/): most changes become searchable within seconds, but bulk edits can take minutes. With **Lookback window** (`lookback_window_minutes`) set to `0`, a change that isn't searchable yet when the connector queries a board, a sprint, or the issue search arrives one sync later. If a later change from the same board, sprint, or search was already synced, the earlier change is skipped until the issue is updated again. Set **Lookback window** to a few minutes, for example `5`, so each incremental sync re-reads recent changes. Records in that window are emitted again.

### `issue_worklogs` fails with HTTP 500 on a very large site

Jira can time out when it lists the updated worklogs of a very large site and the authenticating user can see only a small part of them ([JRACLOUD-82342](https://jira.atlassian.com/browse/JRACLOUD-82342)). The sync then fails and doesn't skip worklogs. Set a later **Start Date**, or use an account that can see more of the worklogs.

### The sync is slow

See [Streams on I/O usage](#streams-on-io-usage). Those streams make one request per issue, so their runtime scales with your issue count.

The `issues` stream also gets slower with each option in **Issues expand**. If you don't need the `transitions`, `renderedFields`, or `changelog` fields of the `issues` records, remove those options. For details, see [Issues stream expands](#issues-stream-expands).

For other problems, search the [Airbyte forum](https://github.com/airbytehq/airbyte/discussions) or [create an issue](https://github.com/airbytehq/airbyte/issues/new/choose).

## Rate Limiting & Performance

Jira Cloud applies [three independent rate limits](https://developer.atlassian.com/cloud/jira/platform/rate-limiting/): an hourly points-based quota, per-second burst limits on each endpoint, and per-issue write limits. When you exceed any of them, Jira returns HTTP 429. The connector retries throttled and other transient responses up to 10 times before it fails the sync.

Most syncs stay within the quotas. If you see repeated 429 responses, lower `num_workers` to reduce the number of concurrent requests, limit the sync to specific projects with the **Projects** field, or drop the per-issue streams listed in [Streams on I/O usage](#streams-on-io-usage). [Create an issue](https://github.com/airbytehq/airbyte/issues/new/choose) if rate limit errors aren't retried successfully.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Reference

The connector uses these configuration fields for programmatic setup with PyAirbyte, Terraform, or the Airbyte API:

| Field | Required | Description |
| :--- | :---: | :--- |
| `credentials.auth_type` | Yes | Authentication method. Valid values are `API Token`, `OAuth2.0`, and `Service Account`. |
| `credentials.email` | Required for API token authentication | Atlassian account email used with the API token. |
| `credentials.api_token` | Required for API token authentication | Atlassian API token. Use an API token without scopes. |
| `credentials.client_id` | Required for OAuth 2.0 authentication | Client ID of your Atlassian OAuth app. |
| `credentials.client_secret` | Required for OAuth 2.0 authentication | Client secret of your Atlassian OAuth app. |
| `credentials.refresh_token` | Required for OAuth 2.0 authentication | Refresh token returned by the Atlassian OAuth flow. |
| `credentials.service_account_token` | Required for Service Account authentication | Atlassian Service Account API token with the required Jira scopes. |
| `domain` | Yes | Jira site hostname, for example `airbyteio.atlassian.net`. Don't include `https://` or a path. |
| `projects` | No | List of Jira project keys to replicate. Leave empty to replicate all projects the authenticated user can access. |
| `start_date` | No | UTC date and time in the format `YYYY-MM-DDTHH:MM:SSZ`. Applies to the Board Issues, Issue Changelogs, Issue Comments, Issue Worklogs, Issues, and Sprint Issues streams. If you leave it empty, those streams start 730 days (two years) before the first sync. |
| `lookback_window_minutes` | No | Number of minutes to re-read on each incremental sync. Defaults to `0`. |
| `num_workers` | No | Number of concurrent threads to use for the sync. Valid values are `1` through `40`. Defaults to `5`. |
| `issues_expand` | No | List of extra data that the `issues` stream requests. Valid values are `renderedFields`, `transitions`, and `changelog`. If you omit the field, the connector requests all three. An empty list requests none. |

## Changelog

<details>
  <summary>Expand to review</summary>

| Version    | Date       | Pull Request                                               | Subject                                                                                                                                                                |
|:-----------|:-----------|:-----------------------------------------------------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 6.2.0 | 2026-12-23 | [94346](https://github.com/airbytehq/airbyte/pull/94346) | Add the optional `issues_expand` field to select the expands of the `issues` stream. The default keeps the current behavior |
| 6.2.0 | 2026-12-23 | [94351](https://github.com/airbytehq/airbyte/pull/94351) | `issue_worklogs` reads the IDs of updated worklogs from `GET /worklog/updated` and up to 1,000 worklogs per request from `POST /worklog/list`, and no longer sends one request per issue. The connector converts the saved state, so no reset is necessary. The records don't change. The stream now fails on HTTP 400, and when 1,000 or more worklogs have the same update time. |
| 6.2.0 | 2026-12-23 | [94349](https://github.com/airbytehq/airbyte/pull/94349) | `issue_changelogs` reads the changelogs of up to 1,000 issues per request through `POST /changelog/bulkfetch`. The connector converts the saved state, so no reset is necessary. The `created` and `updated` values are now in UTC (`+0000`) and no longer in the time zone of the authenticating user; the field types don't change. In `items`, a key without a value (`from`, `fromString`, `to`, `toString`) is now absent and no longer `null`. The stream now fails on HTTP 400. |
| 6.1.1 | 2026-11-10 | [91822](https://github.com/airbytehq/airbyte/pull/91822) | Update to source-declarative-manifest 7.47.0 base image |
| 6.1.0 | 2026-10-20 | [80198](https://github.com/airbytehq/airbyte/pull/80198) | Migrate `board_issues` and `sprint_issues` from the deprecated `/rest/agile/1.0/` issue endpoints to `/rest/software/1.0/` before Atlassian removes them after 2026-11-01. `board_issues` now retries HTTP 500 errors instead of skipping the board; boards with no columns with a mapped status are still skipped |
| 6.0.4 | 2026-10-13 | [88409](https://github.com/airbytehq/airbyte/pull/88409) | Type rendered comment bodies in `issues` (`renderedFields.comment.comments[].body`) as HTML strings. Avro/Parquet destinations now receive this value (previously null) as a string instead of a struct |
| 6.0.3 | 2026-09-17 | [86357](https://github.com/airbytehq/airbyte/pull/86357) | Fix `issues` stream failing with `UndefinedError` when an issue has no `fields.project` |
| 6.0.2 | 2026-09-10 | [85802](https://github.com/airbytehq/airbyte/pull/85802) | Stop config migration from adding empty `api_token`, `email`, and `domain` fields to OAuth or partially-migrated configs |
| 6.0.1 | 2026-07-27 | [82702](https://github.com/airbytehq/airbyte/pull/82702) | Increase `issue_worklogs` page size to 5000 to reduce the number of paginated requests |
| 6.0.0 | 2026-06-24 | [80279](https://github.com/airbytehq/airbyte/pull/80279) | Remove deprecated `issue_field_configurations` stream (Atlassian removing endpoint July 2026) |
| 5.1.1 | 2026-06-09 | [79606](https://github.com/airbytehq/airbyte/pull/79606) | Clean up cancelled RC; revert source to previous stable |
| 5.1.1-rc.1 | 2026-05-26 | [78441](https://github.com/airbytehq/airbyte/pull/78441) | Adjust default concurrency to 7 and enable progressive rollout for concurrency tuning |
| 5.1.0 | 2026-05-21 | [78130](https://github.com/airbytehq/airbyte/pull/78130) | Add Service Account authentication support |
| 5.0.0 | 2026-05-20 | [70448](https://github.com/airbytehq/airbyte/pull/70448) | Migrate the `workflows` stream from the deprecated `/rest/api/3/workflow/search` endpoint to its replacement `/rest/api/3/workflows/search`. Primary key changes from `[entityId, name]` to `[id]`, and the record schema is updated to match the new endpoint. |
| 4.4.1 | 2026-05-14 | [78088](https://github.com/airbytehq/airbyte/pull/78088) | Fix domain validation regression: auto-normalize domains with https:// prefix or trailing slashes |
| 4.4.0 | 2026-05-11 | [76067](https://github.com/airbytehq/airbyte/pull/76067) | Add OAuth 2.0 authentication support with config migration |
| 4.3.21 | 2026-05-05 | [77751](https://github.com/airbytehq/airbyte/pull/77751) | Add input validation for `domain` field |
| 4.3.20 | 2026-04-22 | [76354](https://github.com/airbytehq/airbyte/pull/76354) | Bump SDM base image for deadlock fix |
| 4.3.19 | 2026-04-21 | [76631](https://github.com/airbytehq/airbyte/pull/76631) | Update dependencies |
| 4.3.18 | 2026-04-13 | [76276](https://github.com/airbytehq/airbyte/pull/76276) | Rename "concurrent workers" to "concurrent threads" in connector spec |
| 4.3.17 | 2026-03-17 | [75080](https://github.com/airbytehq/airbyte/pull/75080) | Update dependencies |
| 4.3.16 | 2026-03-10 | [74500](https://github.com/airbytehq/airbyte/pull/74500) | Update dependencies |
| 4.3.15 | 2026-02-24 | [73898](https://github.com/airbytehq/airbyte/pull/73898) | Update dependencies |
| 4.3.14 | 2026-02-17 | [73494](https://github.com/airbytehq/airbyte/pull/73494) | Update dependencies |
| 4.3.13 | 2026-02-10 | [73044](https://github.com/airbytehq/airbyte/pull/73044) | Update dependencies |
| 4.3.12 | 2026-02-03 | [72758](https://github.com/airbytehq/airbyte/pull/72758) | Update dependencies |
| 4.3.11 | 2026-01-20 | [71963](https://github.com/airbytehq/airbyte/pull/71963) | Update dependencies |
| 4.3.10 | 2026-01-14 | [71423](https://github.com/airbytehq/airbyte/pull/71423) | Update dependencies |
| 4.3.9 | 2025-12-18 | [70533](https://github.com/airbytehq/airbyte/pull/70533) | Update dependencies |
| 4.3.8 | 2025-11-25 | [70186](https://github.com/airbytehq/airbyte/pull/70186) | Update dependencies |
| 4.3.7 | 2025-11-18 | [69571](https://github.com/airbytehq/airbyte/pull/69571) | Update dependencies |
| 4.3.6 | 2025-10-29 | [68818](https://github.com/airbytehq/airbyte/pull/68818) | Update dependencies |
| 4.3.5 | 2025-10-21 | [68478](https://github.com/airbytehq/airbyte/pull/68478) | Update dependencies |
| 4.3.4 | 2025-10-14 | [67962](https://github.com/airbytehq/airbyte/pull/67962) | Update dependencies |
| 4.3.3 | 2025-10-07 | [67375](https://github.com/airbytehq/airbyte/pull/67375) | Update dependencies |
| 4.3.2 | 2025-09-30 | [66791](https://github.com/airbytehq/airbyte/pull/66791) | Update dependencies |
| 4.3.1 | 2025-09-09 | [65900](https://github.com/airbytehq/airbyte/pull/65900) | Update dependencies |
| 4.3.0 | 2025-09-08 | [65917](https://github.com/airbytehq/airbyte/pull/65917) | Add issue_changelogs stream |
| 4.2.5 | 2025-08-27 | [65565](https://github.com/airbytehq/airbyte/pull/65565) | Increases `maxSecondsBetweenMessages` and defaults start_date to 2 years in the past |
| 4.2.4 | 2025-08-23 | [65337](https://github.com/airbytehq/airbyte/pull/65337) | Update dependencies |
| 4.2.3 | 2025-08-09 | [64583](https://github.com/airbytehq/airbyte/pull/64583) | Update dependencies |
| 4.2.2 | 2025-08-02 | [64216](https://github.com/airbytehq/airbyte/pull/64216) | Update dependencies |
| 4.2.1 | 2025-07-26 | [63916](https://github.com/airbytehq/airbyte/pull/63916) | Update dependencies |
| 4.2.0 | 2025-07-24 | [63761](https://github.com/airbytehq/airbyte/pull/63761) | Promoting release candidate 4.2.0-rc.1 to a main version. |
| 4.2.0-rc.1 | 2025-07-21 | [63366](https://github.com/airbytehq/airbyte/pull/63366) | Migrate the issues stream from `/search` to `/search/jql` due to API deprecation |
| 4.1.7 | 2025-07-19 | [63461](https://github.com/airbytehq/airbyte/pull/63461) | Update dependencies |
| 4.1.6 | 2025-07-12 | [63104](https://github.com/airbytehq/airbyte/pull/63104) | Update dependencies |
| 4.1.5 | 2025-07-05 | [62640](https://github.com/airbytehq/airbyte/pull/62640) | Update dependencies |
| 4.1.4 | 2025-06-28 | [62186](https://github.com/airbytehq/airbyte/pull/62186) | Update dependencies |
| 4.1.3 | 2025-06-21 | [61812](https://github.com/airbytehq/airbyte/pull/61812) | Update dependencies |
| 4.1.2 | 2025-06-14 | [52790](https://github.com/airbytehq/airbyte/pull/52790) | Update dependencies |
| 4.1.1 | 2025-05-26 | [60908](https://github.com/airbytehq/airbyte/pull/60908) | Update dependencies |
| 4.1.0 | 2025-05-15 | [60298](https://github.com/airbytehq/airbyte/pull/60298) | Promoting release candidate 4.1.0-rc.1 to a main version. |
| 4.1.0-rc.1 | 2025-05-12 | [59689](https://github.com/airbytehq/airbyte/pull/59689) | Migrate to manifest-only format |
| 4.0.0 | 2025-05-07 | [59172](https://github.com/airbytehq/airbyte/pull/59172) | Remove deprecated `pull_requests` stream and Python stream code |
| 3.5.4 | 2025-04-16 | [58100](https://github.com/airbytehq/airbyte/pull/58100) | Fix cdk conflicts & upgrade |
| 3.5.3 | 2025-01-25 | [52291](https://github.com/airbytehq/airbyte/pull/52291) | Update dependencies |
| 3.5.2 | 2025-01-25 | [52291](https://github.com/airbytehq/airbyte/pull/52291) | Update dependencies |
| 3.5.1 | 2025-01-24 | [52134](https://github.com/airbytehq/airbyte/pull/52134) | Fix low-code state migration |
| 3.5.0 | 2025-01-23 | [52105](https://github.com/airbytehq/airbyte/pull/52105) | Update incremental per partition streams to use concurrency |
| 3.4.8 | 2025-01-11 | [51189](https://github.com/airbytehq/airbyte/pull/51189) | Update dependencies |
| 3.4.7 | 2025-01-04 | [50886](https://github.com/airbytehq/airbyte/pull/50886) | Update dependencies |
| 3.4.6 | 2024-12-28 | [50625](https://github.com/airbytehq/airbyte/pull/50625) | Update dependencies |
| 3.4.5 | 2024-12-21 | [50108](https://github.com/airbytehq/airbyte/pull/50108) | Update dependencies |
| 3.4.4 | 2024-12-14 | [49224](https://github.com/airbytehq/airbyte/pull/49224) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 3.4.3 | 2024-12-12 | [47087](https://github.com/airbytehq/airbyte/pull/47087) | Update dependencies |
| 3.4.2 | 2024-12-09 | [48838](https://github.com/airbytehq/airbyte/pull/48838) | Fixing timezone gaps with state |
| 3.4.1 | 2024-12-09 | [48859](https://github.com/airbytehq/airbyte/pull/48859) | Add a couple of fixes regarding memory usage |
| 3.4.0 | 2024-12-05 | [48738](https://github.com/airbytehq/airbyte/pull/48738) | Enable concurrency for substreams without cursor |
| 3.3.1 | 2024-11-18 | [48539](https://github.com/airbytehq/airbyte/pull/48539) | Update dependencies |
| 3.3.0-rc.3 | 2024-11-14 | [48395](https://github.com/airbytehq/airbyte/pull/48395) | Change JQL filters comparing cursor values to use milliseconds since unix epoch so that data isn't skipped when the active timezone is a negative UTC offset |
| 3.3.0-rc.2 | 2024-11-08 | [38612](https://github.com/airbytehq/airbyte/pull/38612) | Add substream state migration. Update CDK to v6. |
| 3.3.0-rc.1 | 2024-10-28 | [38612](https://github.com/airbytehq/airbyte/pull/38612) | Migrate IssueComments and IssueWorklogs streams to low-code (This change is irreversible) |
| 3.2.1 | 2024-10-12 | [44650](https://github.com/airbytehq/airbyte/pull/44650) | Update dependencies |
| 3.2.0 | 2024-10-10 | [46344](https://github.com/airbytehq/airbyte/pull/46344) | Update CDK v5 |
| 3.1.1 | 2024-08-17 | [44251](https://github.com/airbytehq/airbyte/pull/44251) | Update dependencies |
| 3.1.0 | 2024-08-13 | [39558](https://github.com/airbytehq/airbyte/pull/39558) | Ensure config_error when state has improper format |
| 3.0.14 | 2024-08-12 | [43885](https://github.com/airbytehq/airbyte/pull/43885) | Update dependencies |
| 3.0.13 | 2024-08-10 | [43542](https://github.com/airbytehq/airbyte/pull/43542) | Update dependencies |
| 3.0.12 | 2024-08-03 | [43196](https://github.com/airbytehq/airbyte/pull/43196) | Update dependencies |
| 3.0.11 | 2024-07-27 | [42802](https://github.com/airbytehq/airbyte/pull/42802) | Update dependencies |
| 3.0.10 | 2024-07-20 | [42231](https://github.com/airbytehq/airbyte/pull/42231) | Update dependencies |
| 3.0.9 | 2024-07-13 | [41842](https://github.com/airbytehq/airbyte/pull/41842) | Update dependencies |
| 3.0.8 | 2024-07-10 | [41453](https://github.com/airbytehq/airbyte/pull/41453) | Update dependencies |
| 3.0.7 | 2024-07-09 | [41175](https://github.com/airbytehq/airbyte/pull/41175) | Update dependencies |
| 3.0.6 | 2024-07-06 | [40785](https://github.com/airbytehq/airbyte/pull/40785) | Update dependencies |
| 3.0.5 | 2024-06-27 | [40215](https://github.com/airbytehq/airbyte/pull/40215) | Replaced deprecated AirbyteLogger with logging.Logger |
| 3.0.4 | 2024-06-26 | [40549](https://github.com/airbytehq/airbyte/pull/40549) | Migrate off deprecated auth package |
| 3.0.3 | 2024-06-25 | [40444](https://github.com/airbytehq/airbyte/pull/40444) | Update dependencies |
| 3.0.2 | 2024-06-21 | [40121](https://github.com/airbytehq/airbyte/pull/40121) | Update dependencies |
| 3.0.1 | 2024-06-13 | [39458](https://github.com/airbytehq/airbyte/pull/39458) | Fix skipping custom_field_options entities when schema.items is options |
| 3.0.0 | 2024-06-14 | [39467](https://github.com/airbytehq/airbyte/pull/39467) | Update pk for Workflows stream from Id(object) to entityId, name(string, string) |
| 2.0.3 | 2024-06-10 | [39347](https://github.com/airbytehq/airbyte/pull/39347) | Update state handling for incremental Python streams |
| 2.0.2 | 2024-06-06 | [39310](https://github.com/airbytehq/airbyte/pull/39310) | Fix projects substreams for deleted projects |
| 2.0.1 | 2024-05-20 | [38341](https://github.com/airbytehq/airbyte/pull/38341) | Update CDK authenticator package |
| 2.0.0 | 2024-04-20 | [37374](https://github.com/airbytehq/airbyte/pull/37374) | Migrate to low-code and fix `Project Avatars` stream |
| 1.2.2 | 2024-04-19 | [36646](https://github.com/airbytehq/airbyte/pull/36646) | Updating to 0.80.0 CDK |
| 1.2.1 | 2024-04-12 | [36646](https://github.com/airbytehq/airbyte/pull/36646) | schema descriptions |
| 1.2.0 | 2024-03-19 | [36267](https://github.com/airbytehq/airbyte/pull/36267) | Pin airbyte-cdk version to `^0` |
| 1.1.0 | 2024-02-27 | [35656](https://github.com/airbytehq/airbyte/pull/35656) | Add new fields to streams `board_issues`, `filter_sharing`, `filters`, `issues`, `permission_schemes`, `sprint_issues`, `users_groups_detailed`, and `workflows` |
| 1.0.2 | 2024-02-12 | [35160](https://github.com/airbytehq/airbyte/pull/35160) | Manage dependencies with Poetry. |
| 1.0.1 | 2024-01-24 | [34470](https://github.com/airbytehq/airbyte/pull/34470) | Add state checkpoint interval for all streams |
| 1.0.0 | 2024-01-01 | [33715](https://github.com/airbytehq/airbyte/pull/33715) | Save state for stream `Board Issues` per `board` |
| 0.14.1 | 2023-12-19 | [33625](https://github.com/airbytehq/airbyte/pull/33625) | Skip 404 error |
| 0.14.0 | 2023-12-15 | [33532](https://github.com/airbytehq/airbyte/pull/33532) | Add lookback window |
| 0.13.0 | 2023-12-12 | [33353](https://github.com/airbytehq/airbyte/pull/33353) | Fix check command to check access for all available streams |
| 0.12.0 | 2023-12-01 | [33011](https://github.com/airbytehq/airbyte/pull/33011) | Fix BoardIssues stream; increase number of retries for backoff policy to 10 |
| 0.11.0 | 2023-11-29 | [32927](https://github.com/airbytehq/airbyte/pull/32927) | Fix incremental syncs for stream Issues |
| 0.10.2 | 2023-10-26 | [31896](https://github.com/airbytehq/airbyte/pull/31896) | Provide better guidance when configuring the connector with an invalid domain |
| 0.10.1 | 2023-10-23 | [31702](https://github.com/airbytehq/airbyte/pull/31702) | Base image migration: remove Dockerfile and use the python-connector-base image |
| 0.10.0     | 2023-10-13 | [\#31385](https://github.com/airbytehq/airbyte/pull/31385) | Fixed `aggregatetimeoriginalestimate, timeoriginalestimate` field types for the `Issues` stream schema                                                                 |
| 0.9.0      | 2023-09-26 | [\#30688](https://github.com/airbytehq/airbyte/pull/30688) | Added `createdDate` field to sprints schema, Removed `Expand Issues stream` from spec                                                                                  |
| 0.8.0      | 2023-09-26 | [\#30755](https://github.com/airbytehq/airbyte/pull/30755) | Add new streams: `Issue custom field options`, `IssueTypes`, `Project Roles`                                                                                           |
| 0.7.2      | 2023-09-19 | [\#30675](https://github.com/airbytehq/airbyte/pull/30675) | Ensure invalid URL does not trigger Sentry alert                                                                                                                       |
| 0.7.1      | 2023-09-19 | [\#30585](https://github.com/airbytehq/airbyte/pull/30585) | Add skip for 404 error in issue properties steam                                                                                                                       |
| 0.7.0      | 2023-09-17 | [\#30532](https://github.com/airbytehq/airbyte/pull/30532) | Add foreign key to stream record where it missing                                                                                                                      |
| 0.6.3      | 2023-09-19 | [\#30515](https://github.com/airbytehq/airbyte/pull/30515) | Add transform for invalid date-time format, add 404 handling for check                                                                                                 |
| 0.6.2      | 2023-09-19 | [\#30578](https://github.com/airbytehq/airbyte/pull/30578) | Fetch deleted and archived Projects                                                                                                                                    |
| 0.6.1      | 2023-09-17 | [\#30550](https://github.com/airbytehq/airbyte/pull/30550) | Update `Issues` expand settings                                                                                                                                        |
| 0.6.0      | 2023-09-17 | [\#30507](https://github.com/airbytehq/airbyte/pull/30507) | Add new stream `IssueTransitions`                                                                                                                                      |
| 0.5.0      | 2023-09-14 | [\#29960](https://github.com/airbytehq/airbyte/pull/29960) | Add `boardId` to `sprints` stream                                                                                                                                      |
| 0.3.14     | 2023-09-11 | [\#30297](https://github.com/airbytehq/airbyte/pull/30297) | Remove `requests` and `pendulum` from setup dependencies                                                                                                               |
| 0.3.13     | 2023-09-01 | [\#30108](https://github.com/airbytehq/airbyte/pull/30108) | Skip 404 error for stream `IssueWatchers`                                                                                                                              |
| 0.3.12     | 2023-06-01 | [\#26652](https://github.com/airbytehq/airbyte/pull/26652) | Expand on `leads` for `projects` stream                                                                                                                                |
| 0.3.11     | 2023-06-01 | [\#26906](https://github.com/airbytehq/airbyte/pull/26906) | Handle project permissions error                                                                                                                                       |
| 0.3.10     | 2023-05-26 | [\#26652](https://github.com/airbytehq/airbyte/pull/26652) | Fixed bug when `board` doesn't support `sprints`                                                                                                                       |
| 0.3.9      | 2023-05-16 | [\#26114](https://github.com/airbytehq/airbyte/pull/26114) | Update fields info in docs and spec, update to latest airbyte-cdk                                                                                                      |
| 0.3.8      | 2023-05-04 | [\#25798](https://github.com/airbytehq/airbyte/pull/25798) | Add sprint info to `sprint_issues` and `sprints` streams for team-managed projects                                                                                     |
| 0.3.7      | 2023-04-18 | [\#25275](https://github.com/airbytehq/airbyte/pull/25275) | Add missing types to issues json schema                                                                                                                                |
| 0.3.6      | 2023-04-10 | [\#24636](https://github.com/airbytehq/airbyte/pull/24636) | Removed Connector Domain Pattern from Spec                                                                                                                             |
| 0.3.5      | 2023-04-05 | [\#24890](https://github.com/airbytehq/airbyte/pull/24890) | Fix streams "IssuePropertyKeys", "ScreenTabFields"                                                                                                                     |
| 0.3.4      | 2023-02-14 | [\#23006](https://github.com/airbytehq/airbyte/pull/23006) | Remove caching for `Issues` stream                                                                                                                                     |
| 0.3.3      | 2023-01-04 | [\#20739](https://github.com/airbytehq/airbyte/pull/20739) | fix: check_connection fails if no projects are defined                                                                                                                 |
| 0.3.2      | 2022-12-23 | [\#20859](https://github.com/airbytehq/airbyte/pull/20859) | Fixed pagination for streams `issue_remote_links`, `sprints`                                                                                                           |
| 0.3.1      | 2022-12-14 | [\#20128](https://github.com/airbytehq/airbyte/pull/20128) | Improved code to become beta                                                                                                                                           |
| 0.3.0      | 2022-11-03 | [\#18901](https://github.com/airbytehq/airbyte/pull/18901) | Adds UserGroupsDetailed schema, fix Incremental normalization, add Incremental support for IssueComments, IssueWorklogs                                                |
| 0.2.23     | 2022-10-28 | [\#18505](https://github.com/airbytehq/airbyte/pull/18505) | Correcting `max_results` bug introduced in connector stream                                                                                                            |
| 0.2.22     | 2022-10-03 | [\#16944](https://github.com/airbytehq/airbyte/pull/16944) | Adds support for `max_results` to `users` stream                                                                                                                       |
| 0.2.21     | 2022-07-28 | [\#15135](https://github.com/airbytehq/airbyte/pull/15135) | Adds components to `fields` object on `issues` stream                                                                                                                  |
| 0.2.20     | 2022-05-25 | [\#13202](https://github.com/airbytehq/airbyte/pull/13202) | Adds resolutiondate to `fields` object on `issues` stream                                                                                                              |
| 0.2.19     | 2022-05-04 | [\#10835](https://github.com/airbytehq/airbyte/pull/10835) | Change description for array fields                                                                                                                                    |
| 0.2.18     | 2021-12-23 | [\#7378](https://github.com/airbytehq/airbyte/pull/7378)   | Adds experimental endpoint Pull Request                                                                                                                                |
| 0.2.17     | 2021-12-23 | [\#9079](https://github.com/airbytehq/airbyte/pull/9079)   | Update schema for `filters` stream + fix fetching `filters` stream                                                                                                     |
| 0.2.16     | 2021-12-21 | [\#8999](https://github.com/airbytehq/airbyte/pull/8999)   | Update connector fields title/description                                                                                                                              |
| 0.2.15     | 2021-11-01 | [\#7398](https://github.com/airbytehq/airbyte/pull/7398)   | Add option to render fields in HTML format and fix sprint_issue ids                                                                                                    |
| 0.2.14     | 2021-10-27 | [\#7408](https://github.com/airbytehq/airbyte/pull/7408)   | Fix normalization step error. Fix schemas. Fix `acceptance-test-config.yml`. Fix `streams.py`.                                                                         |
| 0.2.13     | 2021-10-20 | [\#7222](https://github.com/airbytehq/airbyte/pull/7222)   | Source Jira: Make recently added configs optional for backwards compatibility                                                                                          |
| 0.2.12     | 2021-10-19 | [\#6621](https://github.com/airbytehq/airbyte/pull/6621)   | Add Board, Epic, and Sprint streams                                                                                                                                    |
| 0.2.11     | 2021-09-02 | [\#6523](https://github.com/airbytehq/airbyte/pull/6523)   | Add cache and more streams \(boards and sprints\)                                                                                                                      |
| 0.2.9      | 2021-07-28 | [\#5426](https://github.com/airbytehq/airbyte/pull/5426)   | Changed cursor field from fields.created to fields.updated for Issues stream. Made Issues worklogs stream full refresh.                                                |
| 0.2.8      | 2021-07-28 | [\#4947](https://github.com/airbytehq/airbyte/pull/4947)   | Source Jira: fixing schemas accordingly to response.                                                                                                                   |
| 0.2.7      | 2021-07-19 | [\#4817](https://github.com/airbytehq/airbyte/pull/4817)   | Fixed `labels` schema properties issue.                                                                                                                                |
| 0.2.6      | 2021-06-15 | [\#4113](https://github.com/airbytehq/airbyte/pull/4113)   | Fixed `user` stream with the correct endpoint and query param.                                                                                                         |
| 0.2.5      | 2021-06-09 | [\#3973](https://github.com/airbytehq/airbyte/pull/3973)   | Added `AIRBYTE_ENTRYPOINT` in base Docker image for Kubernetes support.                                                                                                |
| 0.2.4      |            |                                                            | Implementing base_read acceptance test dived by stream groups.                                                                                                         |
| 0.2.3      |            |                                                            | Implementing incremental sync. Migrated to airbyte-cdk. Adding all available entities in Jira Cloud.                                                                   |

</details>
