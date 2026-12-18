# Taskade

[Taskade](https://www.taskade.com) is an AI-native workspace where Taskade Genesis turns one prompt into a live, hosted app with AI agents and automations. The Taskade source syncs the workspaces, folders, projects and tasks that a personal access token can read, from the [Taskade REST API v1](https://www.taskade.com/api/documentation/v1).

## Prerequisites

- A Taskade account with a verified email address. Taskade does not create an access token for an unverified account.
- A Taskade **personal access token**. The connector reads the workspaces, folders, projects and tasks that the token owner can open.

## Setup guide

### Set up Taskade

1. Go to [taskade.com/settings/api](https://www.taskade.com/settings/api).
2. Under **Personal access tokens**, click **Create token**.
3. Give the token a name, then copy it. Taskade shows the token only once. It starts with `tskdp_`.

A personal access token gives full access to your account. Store it like a password. See Taskade's [authentication guide](https://www.taskade.com/docs/getting-started/authentication).

<HideInUI>

### Set up the Taskade connector in Airbyte

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account or open your self-managed Airbyte instance.
2. Click **Sources** and then click **+ New source**.
3. On the Set up the source page, select **Taskade** from the Source type dropdown.
4. Enter a name for the Taskade connector.
5. For **Personal Access Token**, enter your token.
6. Click **Set up source**.

</HideInUI>

## Connector settings

| Input     | Type     | Description                                                     | Default |
| --------- | -------- | --------------------------------------------------------------- | ------- |
| `api_key` | `string` | Personal access token, sent as `Authorization: Bearer <token>`. |         |

### Connection test

The connection test reads the `workspaces` stream.

## Supported sync modes

The Taskade source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

- [Full Refresh - Overwrite](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-overwrite/)
- [Full Refresh - Append](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-append)

No stream is incremental. The list endpoints have no filter on update time, so every sync reads everything again.

## Supported streams

| Stream       | API endpoint                                   | Primary key        | Parent       | Records                                                                                                                                   |
| ------------ | ---------------------------------------------- | ------------------ | ------------ | ----------------------------------------------------------------------------------------------------------------------------------------- |
| `workspaces` | `GET /api/v1/workspaces`                       | `id`               |              | One record for each workspace: `id`, `name`.                                                                                              |
| `folders`    | `GET /api/v1/workspaces/{workspaceId}/folders` | `id`               | `workspaces` | The folders of each workspace, with `workspace_id` added. The list includes the home folder of the workspace, which has the workspace id. |
| `projects`   | `GET /api/v1/folders/{folderId}/projects`      | `id`               | `folders`    | The projects in each folder: `id`, `name`, `icon` (emoji), `completed`, with `folder_id` added.                                           |
| `tasks`      | `GET /api/v1/projects/{projectId}/tasks`       | `project_id`, `id` | `projects`   | The tasks of each project, nested tasks included: `id`, `text`, `parentId`, `completed`, with `project_id` added.                         |

The `tasks` stream uses cursor pagination. It asks for 1,000 tasks per page, and passes `nextCursor` as `after` while `hasMore` is true.

## Performance considerations

Taskade's [REST API guide](https://www.taskade.com/docs/getting-started/rest-api-guide#rate-limits) gives each IP address 40 requests per 60 seconds, and reports the current budget in the `RateLimit-*` response headers. The connector sends at most 25 requests per minute. On a `429` response, it waits for the `Retry-After` header, otherwise it backs off exponentially. It gives up after five retries.

A sync makes at least one request for each workspace, each folder and each project. An account with 500 projects thus needs at least 20 minutes for the `tasks` stream.

## Limitations & Troubleshooting

### Limitations

- **Full refresh only.** See [Supported sync modes](#supported-sync-modes).
- **Task fields.** The tasks endpoint returns `id`, `text`, `parentId` and `completed`. Dates, assignees, notes and custom field values come from separate endpoints for each task, which this version does not read.
- **Access of the token owner.** A folder or project that the token owner cannot read returns `403` or `404`. The connector skips it.

### Errors

| Error                                                                          | Cause                                                                               | Fix                                                                                                           |
| ------------------------------------------------------------------------------ | ----------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------- |
| `Taskade rejected the personal access token`                                   | A request returned `401`. The token is wrong or was revoked.                        | Create a new token at [taskade.com/settings/api](https://www.taskade.com/settings/api) and update the source. |
| `Taskade returned 403 or 404 for this parent record. Skipping it.` in the logs | The token owner cannot read a folder or project, or it was deleted during the sync. | Nothing. The sync continues without that record.                                                              |

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                   |
| ------- | ---------- | -------------------------------------------------------- | --------------------------------------------------------- |
| 0.0.1   | 2026-12-09 | [94334](https://github.com/airbytehq/airbyte/pull/94334) | Initial release by [@johnxie](https://github.com/johnxie) |

</details>
