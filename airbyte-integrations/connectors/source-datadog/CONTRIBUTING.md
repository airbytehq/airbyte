# Contributing to source-datadog

For general guidance on contributing to Airbyte connectors, see the
[Connector Development documentation](https://docs.airbyte.com/connector-development/).

## Unique behaviors (summary)

Full technical detail for each item lives in [AGENTS.md](./AGENTS.md), under the same number and title. Keep the two files in step.

1. **Two Keys, One Permission per Stream, No OAuth** -- Datadog offers OAuth only to approved Technology Partners ([Create an API-based integration](https://docs.datadoghq.com/extend/integrations/api_integration/)), so the connector authenticates with an API key and an application key. Each stream needs one permission on the application key, and a 403 names it.
2. **Paging Differs per Endpoint, and `monitors` Has None** -- Every paginated stream sends the largest page size Datadog documents, or the documented default where it states no maximum. On `logs` the `max_records_per_request` spec field can lower it. `monitors` has no paginator on purpose: without the `page` parameter Datadog returns all monitors in one response ([monitors API](https://docs.datadoghq.com/api/latest/monitors/#get-all-monitor-details)). `incidents` counts its own offset, because the `next_offset` Datadog returns never signals the end.
3. **`logs` and `audit_logs` Windows Share Their Boundary Because the End Bound Is Exclusive** -- Datadog cuts a time bound to the millisecond and leaves out records at the exact end of a window, so each monthly window sends the start of the next one as its end. `audit_logs` follows `start_date` and `end_date` since 2.1.0. Each sync starts one day before the saved state, because Datadog accepts logs up to 18 hours late, and ends at the time of the sync. The other list streams are full refresh: their endpoints take no time filter.
4. **Deleted Dashboards and SLOs Come From a Second Request** -- Datadog returns deleted dashboards and SLOs only when asked, so both streams read twice and the connector sets the `deleted` flag itself.
5. **Error Map** -- A 401, the two kinds of 403, a rejected log or metric query, a metric query whose rollup does not fit into a UTC day, an account without Synthetic Monitoring and an expired `metrics` page cursor each fail with a message that says what to do. Rate limits and server errors are retried, after the wait Datadog gives in `X-RateLimit-Reset`.
6. **Rate Limits Are per Endpoint and Read From Headers** -- Datadog documents no table of limits; each endpoint reports its own in response headers ([rate limits](https://docs.datadoghq.com/api/latest/rate-limits/)). The connector holds one budget per endpoint, read on a small account, and follows the `X-RateLimit-Remaining` header.
7. **Schema Fields Declared From Observed Values** -- Seven fields are in live records and not in Datadog's OpenAPI specs, so their types come from what was observed. `dashboards.is_read_only` stays undeclared, as since 2.0.0, because Datadog is retiring it; records still carry it.
8. **What Only the Mock Tests Prove** -- The test account is too small to show a second page, a deleted record or most errors, so the mock tests in `unit_tests/mock_server/` are the proof for those. The unit tests pin the CDK version of the base image.
9. **Left for the Next Major Release** -- `incident_teams`, `downtimes`, the missing `synthetic_tests` primary key, untyped timestamp fields and the unused `queries` spec field are known and need a breaking release.
10. **Each Metric Query Is a Stream That Reads Whole UTC Days** -- Every entry of `metric_queries` becomes a stream of its own, so a query added later still reads its whole history. The streams read complete days only, and the last two again on each sync, through the v1 query endpoint, whose answer the declarative extractors can read ([query timeseries points](https://docs.datadoghq.com/api/latest/metrics/#query-timeseries-points)). A future `end_date` is capped at the current UTC time before clamping, so today's partial day is never read. The connection check reads one day of each query, so a name used twice or a rejected query fails the check.

## Testing

Run the tests from the connector directory:

```bash
poe test-unit-tests          # mock tests, no credentials
poe test-integration-tests   # the CDK's standard tests, with secrets/config.json
```

- `unit_tests/pyproject.toml` pins `airbyte-cdk` to the version of the base image in `metadata.yaml`. Bump the two together.
- A unit test that runs longer than 30 seconds ends the whole run without a summary. That is the timeout catching a paginator that never stops.
- The standard tests read every stream except those listed under `empty_streams` in `acceptance-test-config.yml`. Each of those needs a mock test file, and a unit test fails when one is missing. They do not discover the metric query streams, because the test configuration holds no query, so only the mock tests cover those.
- `integration_tests/abnormal_state.json` holds a state far in the future for `logs` and `audit_logs`, in the format the cursor writes. A new incremental stream needs a state there, except the metric query streams, which exist only when the configuration holds a query.
- `integration_tests/invalid_config.json` holds made-up keys of the right length, so the failed connection test reaches Datadog and gets its 403.
