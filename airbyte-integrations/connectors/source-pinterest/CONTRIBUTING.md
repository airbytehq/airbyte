# source-pinterest: Unique Behaviors

## 1. Analytics Retry Wait Time Parsed from Response Body Text

The `PinterestAnalyticsBackoffStrategy` extracts the retry wait time from the response body's `message` field using a regex pattern (`Retry after N seconds`), not from standard HTTP headers like `Retry-After`. Pinterest's analytics endpoints return rate limit information as human-readable text embedded in the error message rather than in response headers.

**Why this matters:** Standard retry logic that only reads HTTP headers will miss Pinterest's retry guidance entirely and fall back to exponential backoff. The connector's regex-based extraction is brittle and will break if Pinterest changes the wording of their error message. If the regex fails to match, it falls back to exponential backoff capped at 120 seconds.

## 2. Custom Report Values Are Validated First and Written by Type-Preserving Mappings

Each entry of `custom_reports` becomes a stream through a `ConfigComponentsResolver`. Before the resolver runs, `spec.config_normalization_rules.validations` checks `custom_reports` twice: `CustomReportsValidationStrategy` (in `components.py`) rejects a report name that contains `{` or `\` and template syntax in every other value, and a stock schema validator enforces the spec's `custom_reports` schema. The component mappings then write each value in a form that keeps its type and exact text: `'%r' | format(...)` with `value_type: string` for a string, `select('string') | list` for a list, and an `is number` guard for a number. The stream name mapping is intentionally left as it was, because changing it would rename existing streams.

**Why this matters:** A new config-derived mapping must use one of these forms, and a new custom report field must be declared in the spec. Changing the name mapping renames streams and needs a breaking-change evaluation. See `AGENTS.md` for the details.

## Incremental Stream Considerations

The Pinterest API supports date-based filtering on analytics endpoints. The connector uses Python custom components referenced from the manifest.

**Connector type:** Python custom components (hybrid manifest + Python)

**Analysis status:** Streams are Python-defined via custom components. Full stream-by-stream analysis requires Python code review.

### Future incremental stream candidates

- **All streams deferred for Python code review:** This connector defines its streams in Python code rather than declarative manifest YAML. A full stream-by-stream incremental analysis table (per the standard CONTRIBUTING.md schema) should be added by a future agent after reviewing the Python stream definitions, their `cursor_field` properties, and the API endpoints they call.
