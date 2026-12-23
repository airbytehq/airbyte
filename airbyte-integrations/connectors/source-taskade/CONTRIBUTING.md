# Contributing to source-taskade

For general guidance on contributing to Airbyte connectors, see the
[Connector Development documentation](https://docs.airbyte.com/connector-development/).

This is a manifest-only connector: all behavior lives in `manifest.yaml`. It reads the
[Taskade REST API v1](https://www.taskade.com/api/documentation/v1) with a personal access token.

## Unique behaviors (summary)

1. **A chain of substreams.** `folders` reads each workspace, `projects` reads each folder, and `tasks` reads
   each project. Each child record gets the parent id (`workspace_id`, `folder_id`, `project_id`).
2. **Parents that cannot be read are skipped.** On the child streams, `403` and `404` are ignored with a log
   line, so one folder or project that the token owner cannot read does not fail the sync. `401` fails the
   sync as a config error.
3. **Tasks use cursor pagination.** `limit=1000` (the API maximum), then `after=<nextCursor>` while `hasMore`
   is true. The other list endpoints return all records in one response.
4. **Rate limits.** Taskade's REST API guide gives each IP address 40 requests per 60 seconds. The
   `api_budget` holds the connector at 25 requests per minute. On `429` the connector waits on `Retry-After`,
   otherwise it backs off exponentially, and gives up after five retries.
5. **Full refresh only.** The list endpoints have no filter on update time.

## Testing

- Unit tests in `unit_tests/` mock the Taskade API with `requests_mock` and run without credentials:

  ```bash
  cd unit_tests && poetry install --no-root && poetry run pytest -q
  ```

- A free Taskade account can create a personal access token at https://www.taskade.com/settings/api.
