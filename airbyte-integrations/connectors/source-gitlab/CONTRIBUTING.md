# Contributing to source-gitlab

For general guidance on contributing to Airbyte connectors, see the [Connector Development documentation](https://docs.airbyte.com/connector-development/).

## Unique behaviors (summary)

Full technical detail for each item lives in [AGENTS.md](./AGENTS.md).

1. **Single-Use Rotating Refresh Tokens** -- GitLab replaces the refresh token every time the access token is refreshed, and the connector saves the new one after each refresh. If that save fails, the connection has to be re-authenticated.
2. **OAuth Sign-In Works With gitlab.com Only** -- OAuth is supported only for gitlab.com: with any other API URL the connector reports a configuration error, and self-hosted GitLab instances need a personal access token. OAuth for self-hosted instances isn't supported currently, but it could be considered in the future.

## Incremental stream considerations (summary)

Several child streams (`jobs`, `pipelines_extended`, `pipeline_trigger_jobs` and `merge_request_commits`) sync incrementally through their parent's `updated_at`, so changes that don't update the parent aren't picked up in incremental mode. [AGENTS.md](./AGENTS.md) has the cursor details.
