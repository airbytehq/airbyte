# source-google-search-console: Unique Connector Behaviors

This document describes the biggest non-obvious gotchas in `source-google-search-console` that deviate
from standard declarative connector patterns. Read this before making changes to the connector.

---

## 1. POST-Based Search Analytics with Keys Array Response Format

All Search Analytics streams use POST requests to `/searchAnalytics/query` rather than GET requests.
Google's Search Console API returns dimension values as a positional `keys` array in each row (e.g.,
`{"keys": ["2025-01-01", "US", "DESKTOP"], "clicks": 42}`) rather than as named fields. The connector
must map each position in the `keys` array back to its corresponding dimension name using
`AddFields` transformations.

For built-in streams, this mapping is hardcoded (e.g., `record['keys'][0]` -> `date`,
`record['keys'][1]` -> `country`). For custom report streams, the
`CustomReportExtractDimensionsFromKeys` component handles this dynamically based on the dimensions
configured in the user's custom report.

**Why this matters:** The order of dimensions in the API request body determines the order of values in
the `keys` array response. If you reorder the `dimensions` list in a stream's request body without
updating the corresponding `AddFields` transformations, fields will be silently swapped (e.g., country
values will appear in the device field and vice versa).

---

## 2. Configurable Rate Limits with Low Default Quotas

Google Search Console has three layers of rate limits: per-site (1,200 req/min max), per-user
(1,200 req/min max), and per-project (40,000 req/min max). However, most new or unbilled Google Cloud
projects start with a quota of only 60 requests per minute, far below the documented maximum.

The connector exposes a `requests_per_minute` config option (default: 1200) and injects it into the
`api_budget` policy. The error handler specifically matches the string `"Search Analytics QPS quota
exceeded"` to classify rate limit errors, using a 60-second constant backoff.

**Why this matters:** The default rate limit of 1200 RPM will immediately cause rate limiting for most
new Google Cloud projects. If customers report 429 errors, the first thing to check is their actual
Google Cloud Console quota and adjust `requests_per_minute` accordingly. The connector also has a
`num_workers` config (default: 3, max: 50) that controls concurrency.

---

## 3. AggregationType Override for Compatibility

Google's [Search Analytics API](https://developers.google.com/webmaster-tools/v1/searchanalytics/query)
does not support `byProperty` for `discover` or `googleNews` search types, so the connector automatically
sends `auto` for those partitions. This is a Google API limitation, not customer-specific.
`always_use_aggregation_type_auto` remains the escape hatch for other cases and overrides all
stream-specific `aggregationType` values to `auto`.

## Incremental Stream Considerations

The Google Search Console API supports date-based filtering via `startDate`/`endDate` parameters. The connector uses Python custom components referenced from the manifest.

**Connector type:** Python custom components (hybrid manifest + Python)

**Analysis status:** Streams are Python-defined via custom components. Full stream-by-stream analysis requires Python code review.

### Future incremental stream candidates

- **All streams deferred for Python code review:** This connector defines its streams in Python code rather than declarative manifest YAML. A full stream-by-stream incremental analysis table (per the standard CONTRIBUTING.md schema) should be added by a future agent after reviewing the Python stream definitions, their `cursor_field` properties, and the API endpoints they call.

---

## 4. Two-Step Search Appearance Keyword Reports

The keyword report streams (`search_analytics_keyword_page_report`,
`search_analytics_keyword_site_report_by_page`, and `search_analytics_keyword_site_report_by_site`)
cannot request `searchAppearance` alongside other dimensions directly. They first call Search Analytics
with `dimensions: ["searchAppearance"]`, then fan out child requests with `dimensionFilterGroups` for
each valid appearance value.

The parent stream deliberately filters empty/null appearance rows before child partitioning, while concrete
appearance values such as `FAQ` are passed through as normal discovered partitions. Without the empty/null
filter, the child stream can query malformed appearance partitions.

**Why this matters:** Do not re-add a child `site_urls` router, remove the parent `RecordFilter`, or
special-case upstream appearance values when touching keyword streams. The parent slice already carries
both site and appearance context.

### Retired appearance values require no connector change

Google retires search appearance types over time. FAQ is the current example: rich results stopped
appearing in Search in May 2026, and Google's
[FAQ structured data documentation](https://developers.google.com/search/docs/appearance/structured-data/faqpage)
announced removal of FAQ rich result data from the Search Console API in August 2026. This was audited
(oncall#12701) and needs no code change. Four properties of the design make a retired value a non-event:

1. **Appearance values are discovered, never hard-coded.** The parent stream enumerates whatever
   `searchAppearance` rows the API returns, so a retired value drops out on its own.
2. **The parent is stateless.** It has no `incremental_sync` and re-queries the full configured date
   range every sync, so no stale value can be replayed from state.
3. **`search_appearance` is a plain nullable string** in all three schemas, with no enum, so a retired
   value is not a schema change.
4. **Appearances are partitions, not dynamic streams.** The catalog is fixed; no stream appears or
   disappears. (The `dynamic_streams` block is for config-driven custom reports and is unrelated.)

Do not add a filter or special case for a retired value. Because the parent enumerates over the full
configured date range, a value may legitimately keep returning historical data long after Google stops
attributing new traffic to it — excluding it by name would discard data the API is still serving.

Two things to know when a value does go away:

- `search_appearance` is part of these streams' primary key and syncs do not delete rows, so records
  already synced for a retired value stay in the destination and keep contributing to any aggregate.
- The value on each record is stamped from the partition (`AddFields`), not read from the response — the
  API cannot return `searchAppearance` alongside other dimensions. So if Google ever silently ignored an
  unrecognized filter value instead of rejecting it (the behavior documented above for *empty* values),
  the child would emit whole-site aggregate rows labelled with that value, and no single response would
  reveal it. Detecting that needs a cross-partition metric comparison, not an error handler.

---

## 5. Custom Report Names and Dimensions Are Held to Fixed Shapes by Validation

Custom reports become streams through the `components_mapping` of the `dynamic_streams` block. The
report name is parsed by the resolver and rendered again at runtime, so
`spec.config_normalization_rules.validations` refuses a name that contains `{` or `\`. The dimension
list is passed to custom components as an object, and the `enum` in the spec and in `validations` holds
it to the five allowed values. Do not remove either rule, do not allow a free-form dimension without
reviewing all four dimension mappings, and do not add `| tojson` or `value_type: string` to the `name`
mapping: that renames existing streams. See AGENTS.md for the full rules.
