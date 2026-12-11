> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

# Contributing to source-pylon

For general guidance on contributing to Airbyte connectors, see the [Connector Development documentation](https://docs.airbyte.com/connector-development/).

## Incremental Stream Considerations

The Pylon API supports cursor-based pagination on some list endpoints. The `issues` stream already uses `DatetimeBasedCursor` with `updated_at` filtering. `audit_logs` uses full refresh by default and is incremental on `action_happened_at` when `audit_logs_sync_mode` opts in. The remaining parent streams use full refresh: config-style lookups do not expose date-based filtering.

| Stream | Volume Tier | Relationship | Cursor Field | API Incremental Support | Current Status | Notes |
|---|---|---|---|---|---|---|
| accounts | small | top-level parent | none | none | deferred_no_api_support | Config-style; no date filter |
| activity_types | small | top-level parent | none | none | deferred_no_api_support | Config-style lookup |
| audit_logs | small–large (plan-dependent) | top-level parent | action_happened_at (opt-in) | action_happened_at search filter (non-Enterprise: last 30 days only) | incremental_opt_in | `ConditionalStreams` on `audit_logs_sync_mode`: `full_refresh` (default) keeps GET; incremental modes use `POST /audit-logs/search` with a `PT1H` lookback; `incremental_last_30_days` floors `start_datetime` at 29 days 23 hours ago; Admin role required; stream-specific 403 handler |
| contacts | medium | top-level parent | none | none | deferred_no_api_support | No documented date filter on list endpoint |
| custom_fields | small | top-level parent | none | none | deferred_no_api_support | Config-style lookup |
| issue_statuses | small | top-level parent | none | none | deferred_no_api_support | Config-style lookup |
| issues | medium | top-level parent | updated_at | updated_at | incremental | Uses `DatetimeBasedCursor`; state migrated from `created_at` to `updated_at` |
| knowledge_bases | small | top-level parent | none | none | deferred_no_api_support | Config-style lookup |
| macro_groups | small | top-level parent | none | none | deferred_no_api_support | Full refresh; no time filter or pagination |
| surveys | small | top-level parent | none | none | deferred_no_api_support | Full refresh; no time filter or pagination |
| tags | small | top-level parent | none | none | deferred_no_api_support | Config-style lookup |
| teams | small | top-level parent | none | none | deferred_no_api_support | Config-style lookup |
| ticket_forms | small | top-level parent | none | none | deferred_no_api_support | Config-style lookup |
| training_data | small | top-level parent | none | none | deferred_no_api_support | Full refresh; no time filter or pagination |
| user_roles | small | top-level parent | none | none | deferred_no_api_support | Config-style lookup |
| users | small | top-level parent | none | none | deferred_no_api_support | Config-style lookup |
| issue_messages | medium | child | none | none | deferred_child |  |
| issue_threads | medium | child | none | none | deferred_child |  |
| knowledge_base_articles | medium | child | none | none | deferred_child |  |

### Future incremental stream candidates

- **Audit logs:** incremental is opt-in through `audit_logs_sync_mode` so the default keeps the GET full refresh, which returns full history on Enterprise and the last 30 days elsewhere. Without full audit history (non-Enterprise plans), a search that starts more than 30 days ago returns an error. `incremental_last_30_days` therefore floors `start_datetime` at 29 days 23 hours ago; the concurrent cursor never reads below `start_datetime`, so the floor also moves saved state older than 30 days forward. `incremental_full_history` starts at `start_date` with no floor. Records carry a separate `created_at`: in a sample of 158 records from one Pylon organization (2026-11-24 to 2026-12-07), `created_at` trailed `action_happened_at` by at most 1 second. The `PT1H` lookback re-reads the hour before the cursor to cover late writes. An Admin-role token is required; `audit_logs_error_handler` keeps 403 as FAIL/config_error with stream-specific guidance to use an Admin-role token or deselect the stream.
- **Unpaginated lookups (3 streams):** `macro_groups`, `surveys`, and `training_data` have no time filter and no pagination, so they remain full refresh.
- **No API date filter (11 streams):** `accounts`, `activity_types`, `contacts`, `custom_fields`, `issue_statuses`, `knowledge_bases`, `tags`, `teams`, `ticket_forms`, `user_roles`, `users` — these endpoints do not expose date-based filtering. A future agent should verify via live API probing whether undocumented filter parameters are accepted.
- **Child streams (3 streams):** `issue_messages`, `issue_threads`, `knowledge_base_articles` — partitioned via `SubstreamPartitionRouter`. A follow-up session should evaluate incremental support.
