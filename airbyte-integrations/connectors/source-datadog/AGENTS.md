> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

# source-datadog: Unique Connector Behaviors

`CONTRIBUTING.md` summarizes the same behaviors for people. Keep the two files in step: a change to one of them is a change to the other.

Vendor facts below come from Datadog's OpenAPI specs at commit `068d9b5` of `DataDog/datadog-api-client-python` ([v1](https://github.com/DataDog/datadog-api-client-python/blob/068d9b5b97ed42a375bdba4d57868e8d9010b7c1/.generator/schemas/v1/openapi.yaml), [v2](https://raw.githubusercontent.com/DataDog/datadog-api-client-python/068d9b5b97ed42a375bdba4d57868e8d9010b7c1/.generator/schemas/v2/openapi.yaml)), named by operation, or were read live against a small test account on the date given.

## 1. Two Keys, One Permission per Stream, No OAuth

Every request carries an API key (`DD-API-KEY`) and an application key (`DD-APPLICATION-KEY`), both set once on `definitions.base_requester`. The connector has no OAuth flow because Datadog does not offer one to it: "OAuth is available only to approved Technology Partners developing official Datadog integrations. Standalone OAuth clients are not supported." ([Create an API-based integration](https://docs.datadoghq.com/extend/integrations/api_integration/)).

An application key can be scoped: "Scoped application keys are granted only the scopes specified by the user" ([API and application keys](https://docs.datadoghq.com/account_management/api-app-keys/)). A key can therefore read some streams and get a 403 on others. Each stream declares the permission its endpoint needs in `$parameters.required_permission`, taken from the `x-permission` of its operation, and the 403 message names it (section 5).

| Stream | Operation | Permission |
| --- | --- | --- |
| `audit_logs` | `ListAuditLogs` | `audit_logs_read` |
| `dashboards` | `ListDashboards` | `dashboards_read` |
| `downtimes` | `ListDowntimes` (v1) | `monitors_read` |
| `incidents` | `ListIncidents` | `incident_read` |
| `logs` | `ListLogsGet` | `logs_read_data` |
| `metrics` | `ListTagConfigurations` | `metrics_read` |
| `monitors` | `ListMonitors` | `monitors_read` |
| `service_level_objectives` | `ListSLOs` | `slos_read` |
| `synthetic_tests` | `ListTests` | `synthetics_read` |
| `users` | `ListUsers` | `user_access_read` |
| `metric_timeseries_<name>` | `QueryMetrics` (v1) | `timeseries_query` |
| `incident_teams` | none: `GET /api/v2/teams` is no longer in the spec | none declared |

**Why this matters:** The connection check reads `dashboards` and one recent day of each metric query, so a scoped key can pass the check and still fail on another stream. `check.config_overrides` empties `start_date` and `end_date` for the check only, because a start date of today leaves no whole day to read. A new stream must declare `required_permission`, or its 403 message can only say "a permission that this stream requires".

## 2. Paging Differs per Endpoint, and `monitors` Has None

Each paginated stream sends the largest page size the vendor documents, or the documented default where the spec states no maximum.

| Stream | Size sent | What the vendor states | Next page |
| --- | --- | --- | --- |
| `audit_logs` | `page[limit]=1000` | default 10, maximum 1000 (`ListAuditLogs`) | `page[cursor]` from `meta.page.after` |
| `logs` | `page[limit]` from the `max_records_per_request` spec field, 5000 by default | default 10, maximum 5000 (`ListLogsGet`); 5001 is a 400 "Limit can't be more than 5000" (live, 2026-11-12) | `page[cursor]` from `meta.page.after` |
| `incidents` | `page[size]=100` | default 10, "The maximum allowed value is 100" (`ListIncidents`) | `page[offset]`, counted on the records read |
| `dashboards` | `count=100` | default 100, no maximum stated (`ListDashboards`) | `start`, counted on the records read |
| `service_level_objectives` | `limit=1000` | default 1000, no maximum stated (`ListSLOs`) | `offset`, counted on the records read |
| `synthetic_tests` | `page_size=100` | default 100, no maximum stated; `page_number` "Starts at zero" (`ListTests`) | `page_number` |
| `metrics` | `page[size]=10000` | default and maximum 10000 (`ListTagConfigurations`); 10001 is a 400 (live, 2026-11-12) | `page[cursor]` from `meta.pagination.next_cursor` |
| `users` | `page[size]=100` | default 10, "The maximum allowed value is 100" (`ListUsers`) | `page[number]` |
| `monitors` | none | `page`: "If this argument is not specified, the request returns all monitors without pagination." (`ListMonitors`) | none |
| `downtimes` | none | the deprecated v1 list takes no paging parameter (`ListDowntimes`) | none |

`incidents` pages by a counted offset and ignores `meta.pagination.next_offset`. When nothing is left, `next_offset` equals the offset that was sent (live, 2026-11-13: offset 5 on an empty list answers `next_offset: 5`), so a paginator that follows it repeats the last request without end. The three cursor streams (`audit_logs`, `logs`, `metrics`) stop on a missing or null cursor, on a null `meta`, and on an empty page.

The first request is the one Datadog's own client sends ([datadog-api-client-python](https://github.com/DataDog/datadog-api-client-python)): the size alone for `dashboards`, `incidents` and `service_level_objectives`, and the size with `page_number=0` for `synthetic_tests`.

`metrics` also sends `window[seconds]=5184000`. The window is "Only return metrics that have been actively reporting in this window", one hour by default and 60 days at most, so the stream lists the metrics of the last 60 days. `page[size]` must always be sent: without it "the response is not paginated and is capped at 250,000 metrics by default, with no indication when results are left out".

**Why this matters:** A larger size is a 400 on `logs` and `metrics`. Adding `page` to `monitors` switches that endpoint to pages of 100. Following `next_offset` on `incidents` hangs the sync as soon as an account holds an incident.

## 3. `logs` and `audit_logs` Windows Share Their Boundary Because the End Bound Is Exclusive

Both streams share one `DatetimeBasedCursor` (`definitions.timestamp_cursor`) on `sync_date`, a copy of `attributes.timestamp` made by `definitions.sync_date_from_timestamp`. Among the list streams only these two are incremental: `ListLogsGet` and `ListAuditLogs` are the only list operations the connector calls that take a time bound (`filter[from]`, `filter[to]`). The metric query streams have a cursor of their own (section 10). The window applies to full refresh syncs as well. Before 2.1.0 `audit_logs` sent no time bound and ignored `start_date` and `end_date`. It follows both now, so a connection with an `end_date` in the past gets audit events only up to that date.

Datadog reads `filter[from]` as inclusive and `filter[to]` as exclusive, and it cuts both bounds down to the millisecond before it compares. The spec only says "Minimum timestamp" and "Maximum timestamp". Read live on 2026-11-13 on both endpoints: a `filter[to]` equal to a record's timestamp does not return the record, and neither does one 999 microseconds after it; one millisecond after it does. A `filter[from]` 999 microseconds after the timestamp still returns the record; one millisecond after it does not.

The range is cut into monthly windows (`step: P1M`), and each window sends the start of the next window as its `filter[to]`. With an inclusive start and an exclusive end, two windows that share that instant read every record once: it is the shared instant that closes the gap, not the precision of the bound. Two windows meet at `filter[to]=...-11-01T00:00:00.000000Z` and `filter[from]=...-11-01T00:00:00.000000Z`.

The cursor cannot send that bound itself. In the CDK a window ends one `cursor_granularity` (one microsecond) before the next one starts, at `...T23:59:59.999999Z`. So the cursor declares no `end_time_option`, and `filter[to]` comes from `request_parameters` as the end of the window plus one microsecond (`definitions.window_end_bound`, shared by both streams). The last window sends its end plus one microsecond too, which Datadog reads as the end itself. Both endpoints accept six fractional digits (live, 2026-11-13).

The cursor writes its bounds and its state as `%Y-%m-%dT%H:%M:%S.%fZ`. The microseconds are there for the CDK, not for Datadog: the format has to be as fine as `cursor_granularity`, or the CDK cannot see that two windows are adjacent and the state never advances.

Three other settings look equivalent and are not:

- Sending the cursor's own end as `filter[to]` (`...T23:59:59.999999Z`, then `...T00:00:00.000000Z`) loses every record stamped `...T23:59:59.999Z`. Datadog reads that end as `...59.999`, exclusive, and the next window starts at `...00.000`.
- Second-precision bounds with a step of one second (`...T23:59:59Z`, then `...T00:00:00Z`) lose every record of the last second of each window, because the end bound is exclusive.
- Second-precision bounds with the microsecond step, which the connector had before 2.1.0, never advance the cursor. Adjacent windows look one second apart, the CDK cannot merge them, and the saved state stays in the first window, so every sync reads the whole range again.

The saved state is the timestamp of the newest record, for example `{"sync_date": "2026-11-12T21:01:40.305000Z"}`. `cursor_datetime_formats` lists both the microsecond format and `%Y-%m-%dT%H:%M:%SZ`, so a state saved before 2.1.0 is still read, and 2.0.25 reads a state saved by 2.1.0.

`lookback_window` is `P1D`: every sync starts one day before the saved state. Datadog drops a log whose timestamp is more than 18 hours in the past when it arrives ([log pipelines](https://docs.datadoghq.com/logs/log_configuration/pipelines/), [logs troubleshooting](https://docs.datadoghq.com/logs/troubleshooting/)), so a late log cannot be more than 18 hours behind and one day covers it. With an empty `end_date` the window ends at the time of the sync, cut to the second; with an empty `start_date` it starts 30 days before the sync.

`logs` sends the `query` config field as `filter[query]`. `audit_logs` does not: the field holds a log search, and `ListAuditLogs` takes "Search query following Audit Logs syntax".

**Why this matters:** A record lost at the seam of two windows is lost for good: the next sync starts one day before the saved state and never goes back that far. A change to `datetime_format`, `cursor_granularity`, `cursor_datetime_formats` or `definitions.window_end_bound` changes which records are read at a seam and whether a saved state still parses. The state in `integration_tests/abnormal_state.json` must be in the format the cursor writes, or the standard tests fail.

## 4. Deleted Dashboards and SLOs Come From a Second Request

Datadog returns deleted records only on request. `ListDashboards` takes `filter[deleted]`: "When `true`, this query returns only deleted custom-created or cloned dashboards." `ListSLOs` takes `is_deleted`: "Whether to return only deleted service level objective objects."

`dashboards` and `service_level_objectives` each have a `ListPartitionRouter` with the values `false` and `true`, so each stream runs its paginated read twice, and an `AddFields` transformation sets a boolean `deleted` from the partition that returned the record. The vendor's list items (`DashboardSummaryDefinition`, `ServiceLevelObjective`) document no deletion field, so the request is the only thing that tells a deleted record from an active one. The primary key stays `id`, because a record comes back in one partition only.

**Why this matters:** `deleted` is set by the connector, not by Datadog. Removing the router drops deleted records without an error. The deleted side is proven by mock tests only: the test account held no deleted dashboard or SLO on 2026-11-13.

## 5. Error Map

Every stream uses `definitions.error_handler`: a `DefaultErrorHandler` with `max_retries: 5` that waits for `X-RateLimit-Reset` (the seconds until the limit resets) and otherwise backs off exponentially with factor 5. Error bodies are `{"errors": [string]}` (`APIErrorResponse`).

| Status | Stream | Cause | Action | Message |
| --- | --- | --- | --- | --- |
| 403 whose `errors` hold "Failed permission authorization checks" | all | the application key lacks the permission of the endpoint (live, 2026-11-13) | FAIL, `config_error` | "The Application Key lacks the `<permission>` permission: `<Datadog's text>`. Grant `<permission>` to the Application Key in Datadog." |
| 401, any other 403 | all | 401: a key that is too short, not hexadecimal or empty, or an application key of 40 zeros. 403: a well-formed key that is wrong, or valid keys sent to another site (live, 2026-11-13) | FAIL, `config_error` | "Datadog rejected the API Key or the Application Key: `<Datadog's text>`. Check that both keys are complete and valid and belong to the selected Site." |
| 400 | `logs` | the log search query does not parse (live, 2026-11-13) | FAIL, `config_error` | "Datadog rejected the log search query: `<Datadog's text>`. Check the Query field." |
| 400, or a 200 whose `error` holds "Invalid query" | `metric_timeseries_<name>` | the metric query does not parse, or Datadog cannot run it as written (mock test only) | FAIL, `config_error` | "Datadog rejected a metric query: `<Datadog's text>`. Check the Metric queries field." |
| any other 200 whose `status` is not `ok` | `metric_timeseries_<name>` | `MetricsQueryResponse` reports a failed query in `status` and `error`, such as a query that timed out (mock test only) | FAIL, `system_error` | "Datadog could not run a metric query: `<Datadog's text>`" |
| 200 with a series whose `interval` does not divide 86400, or whose `end` is not before `to_date` | `metric_timeseries_<name>` | the rollup of the query does not fit into a UTC day: its length in seconds does not divide a day, or it is a `weekly` or `monthly` rollup (answers read live on 2026-12-19, section 10; the filter runs in mock tests only) | FAIL, `config_error` | "A metric query has a rollup that does not fit into a UTC day, so its values would be incomplete. In the Metric queries field, end the query with a rollup in seconds that divides 86400, such as .rollup(sum, 3600)." |
| 404 | `synthetic_tests` | "Synthetic Monitoring is not activated for the user." (`ListTests`) | FAIL, `config_error` | "Synthetic Monitoring is not active for this Datadog account. Deselect the synthetic_tests stream or activate Synthetic Monitoring in Datadog." |
| 410 | `metrics` | "An expired cursor returns `410 Gone`; restart from the first page without `page[cursor]`." (`ListTagConfigurations`) | FAIL, `transient_error` | "The page cursor of the Datadog metrics list is expired. The next sync reads the list from the first page." |
| 429 | all | rate limit | CDK default: retry, after the wait `X-RateLimit-Reset` gives | |
| 408, 5xx | all | transient | CDK default: retry | |
| other 4xx | all | | CDK default: fail | the CDK's text |

The missing-permission filter matches on a `predicate` over the response body and declares no `http_codes`. The CDK matches a filter on its codes or on its predicate or on `error_message_contains`, so a filter with a code and a text condition would take every 403. The CDK also asks every filter about every response, a successful page included, so the predicate reads only the top-level `errors` of the body. `error_message_contains` is not used: on a response that is a list it searches the fields of every record, and a monitor whose message quotes Datadog's text would fail its page. If rendering a predicate raises a `TypeError`, the CDK treats the filter as matched, so keep the guarded way the template reads the body.

The templates that read the body accept a body that is not JSON, a JSON body that is not an object, a body without `errors`, and an `errors` value that is not a list of strings. The messages cut Datadog's text at 300 characters.

A 429 body can carry `status: error` next to `errors` (`DataDog/datadog-agent#28497` quotes one), and a 5xx body may have the same shape, so the `status` filter of the metric query streams ignores any body that has `errors`. It tests `not response.get('errors')` and not `'errors' not in response`: a failed 200 that carries `errors: []` must still fail the stream, or the saved state moves past a day that was not read. It declares no `http_codes` either, because a filter matches on its codes or on its predicate, and `200` would fail every successful answer. A failed 200 is a `config_error` only when its `error` holds "Invalid query", which the filter for the 400 also matches: a query that timed out is not a mistake in the configuration.

`logs`, `metrics`, `synthetic_tests` and the metric query streams have a handler of their own that lists the stream's filters first and then the two shared filters by `$ref`.

**Why this matters:** A `config_error` stops the retries and shows its message to the user, so each one must name a cause the user can fix. A filter added to `definitions.error_handler` has to be added to the four stream handlers as well. A retry of the `metrics` 410 cannot succeed: without its filter the CDK repeats the request five times and then fails with a system error.

## 6. Rate Limits Are per Endpoint and Read From Headers

Datadog publishes no table of limits: "The rate limits for endpoints vary and are included in the headers" ([rate limits](https://docs.datadoghq.com/api/latest/rate-limits/)). A successful response carries `X-RateLimit-Limit`, `X-RateLimit-Period`, `X-RateLimit-Remaining`, `X-RateLimit-Reset` and `X-RateLimit-Name`, and no `Retry-After`.

| Endpoint | Limit | Period | `X-RateLimit-Name` | Read live |
| --- | --- | --- | --- | --- |
| `/api/v2/audit/events` | 100 | 60 s | `audit_logs_public_search_api` | 2026-11-13 |
| `/api/v1/dashboard` | 60 | 60 s | `get_custom_dashboards` | 2026-11-12 |
| `/api/v1/downtime` | 60 | 60 s | `get_all_downtimes` | 2026-11-12 |
| `/api/v2/incidents` | 100 | 60 s | `incidents_list` | 2026-11-12 |
| `/api/v2/logs/events` | 300 | 60 s | `logs_public_search_api` | 2026-11-12 |
| `/api/v2/metrics` | 50 | 10 s | `metrics_list_v2_api` | 2026-11-12 |
| `/api/v1/monitor` | 1000 | 10 s | `get_all_monitors` | 2026-11-12 |
| `/api/v1/query` | 600 | 10 s | `batch_query` | 2026-12-17 |
| `/api/v1/slo` | 1000 | 10 s | `slo_get_all` | 2026-11-12 |
| `/api/v1/synthetics/tests` | 12000 | 60 s | `synthetics_get_all_tests` | 2026-11-12 |
| `/api/v2/users` | no rate-limit header | | | 2026-11-12 |

`api_budget` has one `MovingWindowCallRatePolicy` per row with a limit. The path patterns are anchored (`^/api/v1/slo$`), so a policy applies to the list endpoint its limit was read on and to nothing else. `ratelimit_remaining_header: X-RateLimit-Remaining` keeps the local count honest: when Datadog reports zero calls left, or answers 429, the CDK fills the local window and the next call waits for it. After a 429 the retry therefore waits the header's time and then what is left of the window.

`ratelimit_reset_header` is not declared on purpose. `X-RateLimit-Reset` is the "time in seconds until next reset", and the CDK reads a reset header as a point in time. With a reset header declared, a moving-window policy also stops syncing its count with the API.

`concurrency_level` reads the `num_workers` spec field (3 by default, from 2 to 10). All workers share the budget.

**Why this matters:** The limits were read on one small account and are not a contract, so `X-RateLimit-Remaining` matters more than the numbers. A stream on a new endpoint needs a policy of its own, read from that endpoint's headers. An unanchored pattern would put a neighbouring path under the wrong limit.

## 7. Schema Fields Declared From Observed Values

Most properties are typed from the vendor's schemas. These are in live records and not in the spec, so they are declared with the kind that was observed:

| Field | Declared as | Seen |
| --- | --- | --- |
| `monitors.creator.id` | integer | 2026-11-12 |
| `monitors.matching_downtimes[].active` | boolean | 2026-11-12 |
| `monitors.matching_downtimes[].monitor_id` | integer | 2026-11-12 |
| `monitors.matching_downtimes[].groups` | array, with no `items`: only an empty list was ever seen | 2026-11-12 |
| `users.attributes.allowed_login_methods` | array of strings | 2026-11-12 |
| `users.attributes.is_access_configurable_bot` | boolean | 2026-11-12 |
| `logs.attributes.source` | string | 2026-11-13; absent from the same records a day earlier |

`dashboards.is_read_only` stays undeclared, as since 2.0.0. Datadog is removing support for it and recommends `restricted_roles` or Restriction Policies instead ([guide](https://docs.datadoghq.com/dashboards/guide/is-read-only-deprecation/)), and 2.0.0 removed it from the schema as a breaking change. The API still returns it, so records carry it as an undeclared boolean, in 2.0.25 and in 2.1.0. Do not declare it again: that adds a column that a later major release has to remove. Do not strip it from the records either, with a `RemoveFields` or any other transformation: removing a field that the released version emits is a breaking change.

Every schema keeps `additionalProperties: true`, so a field the schema lacks never fails a sync.

**Why this matters:** The types in the table rest on one account's records, not on a vendor reference. Before a release, compare each stream's properties with the vendor's schema for its list item, and read the test account for fields the spec does not list.

## 8. What Only the Mock Tests Prove

`unit_tests/pyproject.toml` pins `airbyte-cdk` to the exact version of the base image in `metadata.yaml`. The tests assert things the CDK decides, such as the one second it adds to a backoff wait, so bump the two together.

The unit tests have a 30-second timeout with `timeout_method = "thread"`. A paginator that never stops fails there. The thread method ends the whole run at once, without a summary; it was chosen because with the signal method a reader thread outlived the mock and called the real API.

No test waits for real. The retry tests replace `time.sleep` and run on `users`, the one endpoint without a budget policy: with `time.sleep` replaced, a 429 on a budgeted endpoint makes the budget's wait loop spin. `now_is()` in `unit_tests/conftest.py` sets the clock that the manifest's macros read and nothing else.

The standard tests read every discovered stream except those under `empty_streams` in `acceptance-test-config.yml`, and a unit test checks that each of those has a mock test file. As of 2026-11-13 the test account could not show these, so only mock tests cover them:

- a second page on any stream, and any record of `incidents`, `synthetic_tests` and `downtimes`;
- the deleted side of `dashboards` and `service_level_objectives`;
- a 429 and its wait, the `synthetic_tests` 404 and the `metrics` 410.

The standard tests do not discover the metric query streams, because the test configuration holds no query. Only the mock tests cover them; section 10 lists what was read live by hand.

**Why this matters:** A green run of the standard tests says little about paging, deleted records and error handling on this account. A change there needs the mock tests, and where it matters a read against a larger account.

## 9. Left for the Next Major Release

These are known and deliberately untouched, because fixing them changes a key, a type or the list of streams:

- `incident_teams` calls `GET /api/v2/teams`, which answers 404 and is no longer in the spec, so the stream fails on every sync. Its paginator also looks for the next offset in the last record, so a page with records would fail after emitting them. A mock test records both.
- `downtimes` reads the deprecated v1 list ("This endpoint has been deprecated. Please use v2 endpoints."), which does not return downtimes created with the v2 API. The v2 list has another record shape and needs the `monitors_downtime` permission.
- `synthetic_tests` declares no primary key.
- Several timestamp fields of existing streams are declared as plain strings or numbers, without `format: date-time`. `sync_date` of `logs` and `audit_logs` is among them: a format added to a field that is already declared is a breaking change, and a unit test keeps it out.
- The spec field `queries` is read by no stream.

**Why this matters:** Each of these is a breaking change for existing connections. Do not fold one into a minor release.

## 10. Each Metric Query Is a Stream That Reads Whole UTC Days

Every entry of the `metric_queries` spec field becomes a stream named `metric_timeseries_` plus the entry's `name` (`dynamic_streams` with a `ConfigComponentsResolver`). With no entry there is no such stream, so a connection that does not set the field discovers the same catalog as before. The older `queries` field stays unread (section 9): a connection may hold values there that this version never ran, and a new stream from each could fail its sync.

One stream with a partition for each query looks simpler and loses data. In the CDK a partition without a saved state starts from the stream's global cursor, so a query added to a connection that already synced would skip everything before the last sync, without an error.

The streams call `GET /api/v1/query` (`QueryMetrics`) and not `POST /api/v2/query/timeseries`, which Datadog recommends. The v2 answer holds `times`, `series` and `values` as parallel arrays, which the declarative extractors cannot join. The v1 answer holds the points inside each series, so a `RecordExpander` emits one record for each point.

Each request covers one UTC day (`step: P1D` with `clamping: DAY`). The cursor caps `end_date` at the current UTC time before clamping, so the day of the sync is never read, even with a future end date. After the cap it adds one second, because the clamping rounds the end down to midnight and would leave out a day that ends at 23:59:59. The cap is there twice: inside the expression, because a second added to `9999-12-31T23:59:59Z` overflows, and as `max_datetime`, because in a sync that runs at 23:59:59 the added second reaches midnight and the day of the sync would be read. `start_datetime` is rounded up to the next midnight UTC: the CDK rounds the first window up but not the start of the saved state, so with a start later in the day the two never join, the state never advances, and every sync reads the whole range again.

A rollup has to fit into a UTC day. Datadog answers a request with the buckets that start inside the window, and each holds its whole period, including the part after the window (read live, below). A rollup in seconds that divides 86400 gives the buckets of exactly that day. With any other length in seconds the buckets are not aligned to the day: the bucket that began before the window is not in the answer and the last one can run into the next day, so the points of a day do not add up to that day. A `weekly` or `monthly` rollup answers only on the day its period starts, with one point for the period so far. A response filter therefore fails the stream when the `interval` of a series is a number above 0 that does not divide 86400 (section 5). It reads `interval` because `end` does not show every such rollup: with `.rollup(sum, 25200)` the `end` was after `to_date` on one day and before it on another. The filter also fails a series whose `end` is not before `to_date`. No answer that was read needed this second test, and it stays as a guard for a series without a usable `interval`. The filter walks the series in a loop with a `namespace` flag, because no Jinja test takes the value of the series as the divisor: `selectattr('interval', 'divisibleby', 86400)` asks whether `interval` is a multiple of a day. The `record_filter` drops null points and any bucket that starts outside the window.

A `daily` rollup with a time zone passes the filter and is read. Datadog answers one point for each local day, stamped at the local midnight inside the window, with the value of the whole local day, and reports `interval` and `end` as for a UTC day. The newest point is incomplete when the sync runs before its local day has ended. The lookback reads it again on a later sync, and a deduping sync mode then replaces the row.

`lookback_window` is `P2D`: each sync reads the last two days again, because points can arrive late. A function that carries a value from one point to the next, such as `cumsum()` or `integral()`, starts again in every request, so its total restarts at every midnight UTC; the docs page tells users to calculate a running total in the destination.

Read live on 2026-12-17:

- `to` is exclusive: a request that ends at midnight does not return the bucket that starts there.
- `interval` is in seconds (3600 for an hourly rollup), although the spec says milliseconds.
- An answer with more than 5,000 series came back complete: the number of points equaled the sum of a separate count metric. Datadog states no maximum, so this proves the size that was seen and nothing larger.

Read live on 2026-12-19, in requests for whole UTC days. In every answer `to_date` was the `to` of the request, in milliseconds:

- A rollup in seconds that divides 86400, no rollup (Datadog used 300 seconds) and `daily`: `end` is one second before `to_date`.
- `daily` with a time zone 8 hours behind UTC: `interval` is 86400 and `end` is one second before `to_date`, as for a UTC day. The answer holds one point, 8 hours after the start of the window, and its value is the whole local day, including the 8 hours after `to`.
- `weekly`: the answer has a series only on the day the week starts, a Sunday, with one point at the start of the window for the week so far. `interval` is 604800, and `end` is almost 6 days after `to_date`. `monthly` answers the same way on the first of the month, with an `interval` of 2678400 for 31 days, and a rollup of 172800 seconds on every second day.
- A rollup in seconds that does not divide 86400 (50000, 25200 and 7000 were read): the points start with the first bucket that begins inside the window, and they do not add up to the day. `end` was after `to_date` in some answers and before it in others.
- `daily` with a time zone on a day when the clocks change there (a 25-hour day in two zones and a 23-hour day in one): `interval` is still 86400 and `end` is one second before `to_date`, and the value of the point is the whole 23 or 25 hours of that local day. The filter does not fail the stream on those days.

`request_parameters.to` is computed from the epoch of the window end. `format_datetime` with `%s` on a datetime object uses the time zone of the machine, so it must be given the string.

The connection check reads the first whole day of the last 30 for each query (`check.dynamic_streams_check_configs`), so a name used twice or a query that Datadog rejects fails the check and not the first sync. It sends one request for each query; `stream_count: 1` would check the first query only and miss a bad second one. The cost is that the platform normally runs the check again before a sync that follows a failed one, so a query that Datadog starts to reject then stops that whole sync and not only its own stream. The day that the check reads shows a rollup in seconds that is shorter than a day and does not divide it, because such a rollup answers on every day. A `weekly` or `monthly` rollup, or one in seconds that is longer than a day, answers only on the day a period starts, so on any other day the check passes and the first sync fails.

The primary key is `query_index`, `scope` and `timestamp`. `query` is a column of every record and not part of the key: within one stream it adds nothing to the key, and the SQL Server destination types a string key column as `VARCHAR(200)`, so a longer query would fail every deduping sync there. `scope` has the same limit and has to stay, because it separates the series. Changing the key after a release is a breaking change.

The query text reaches the stream as data. One mapping writes it to `$parameters.metric_query`, and the request parameter and the `query` field read `parameters['metric_query']`. A mapping that writes the text into `request_parameters` or into the `AddFields` value makes the CDK render it as a template a second time: `{{ 1 + 1 }}` in a query is then sent as `2`, and a metric name that contains `stream_state` fails the stream before any request. The `metric_query: placeholder` line has to stay, because a mapping only updates a path that exists.

**Why this matters:** A change of the step, the clamping or the filter can store the value of a partial day under the timestamp of a whole one, and nothing fails. Renaming an entry starts a new stream; changing the query under the same name keeps the old cursor, so the new query needs a refresh to fill its history.
