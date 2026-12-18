> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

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

Copy query dimension values from `keys` without Jinja: `literal_eval` can change primary-key values, including quoted queries.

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

---

## 4. Custom Report Names and Dimensions Are Held to Fixed Shapes by Validation

Each entry of `custom_reports_array` (or of the deprecated `custom_reports` string, after the config
migration) becomes a stream through the `components_mapping` of the `dynamic_streams` block. Three
things about those mappings are not obvious:

- **The report name is parsed, then rendered again.** The resolver renders the `name` mapping and parses
  the result (a Python literal step, then YAML), which is why `Report #1` becomes the stream `Report`
  and `2024` is refused. The CDK then evaluates the resolved stream name as a template again at runtime.
  The `pattern` on `name` in `spec.config_normalization_rules.validations` refuses `{` and `\` so that
  the name is plain text at both steps. Keep that pattern, and keep it inside the schema that validates
  the whole array: `ValidateAdheresToSchema` parses a string value as JSON first, so a separate validator
  on `["custom_reports_array", "*", "name"]` would refuse every ordinary name.
- **The dimension list reaches custom components as an object.** Four mappings write it into the primary
  key, the request body, `CustomReportExtractDimensionsFromKeys` and `CustomReportSchemaLoader`. It
  resolves exactly only because the `enum` in the spec and in `validations` holds every item to the five
  allowed strings. Review all four mappings before allowing a free-form dimension.
- **Adding `| tojson` or `value_type: string` to the `name` mapping renames existing streams.** The
  parsed names are the stream names that existing connections have configured (`Report #1` syncs as
  `Report`, ` padded ` as `padded`, `"quoted"` as `quoted`). Do not change the mapping without a list of
  the streams it renames.

**Why this matters:** Validation runs before any stream is built, in `check`, `discover` and `read`, and
it is the only place these rules are enforced. `unit_tests/test_custom_report_validation.py` pins the
name pattern, the dimension `enum` and the resolved definitions for both config forms.

## Incremental Stream Considerations

The Google Search Console API supports date-based filtering via `startDate`/`endDate` parameters. The connector uses Python custom components referenced from the manifest.

**Connector type:** Python custom components (hybrid manifest + Python)

**Analysis status:** Streams are Python-defined via custom components. Full stream-by-stream analysis requires Python code review.

### Future incremental stream candidates

- **All streams deferred for Python code review:** This connector defines its streams in Python code rather than declarative manifest YAML. A full stream-by-stream incremental analysis table (per the standard CONTRIBUTING.md schema) should be added by a future agent after reviewing the Python stream definitions, their `cursor_field` properties, and the API endpoints they call.
