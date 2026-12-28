> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

# source-pinterest: Unique Behaviors

## 1. Analytics Retry Wait Time Parsed from Response Body Text

The `PinterestAnalyticsBackoffStrategy` extracts the retry wait time from the response body's `message` field using a regex pattern (`Retry after N seconds`), not from standard HTTP headers like `Retry-After`. Pinterest's analytics endpoints return rate limit information as human-readable text embedded in the error message rather than in response headers.

**Why this matters:** Standard retry logic that only reads HTTP headers will miss Pinterest's retry guidance entirely and fall back to exponential backoff. The connector's regex-based extraction is brittle and will break if Pinterest changes the wording of their error message. If the regex fails to match, it falls back to exponential backoff capped at 120 seconds.

## 2. Custom Report Values Are Validated First and Written by Type-Preserving Mappings

Each entry of `custom_reports` becomes a stream through the `ConfigComponentsResolver` in `custom_reports_dynamic_stream`. The resolver renders every `components_mapping` value with Jinja and then parses the rendered text: first as a Python literal, then as YAML unless the mapping sets `value_type: string`. Because of that parsing, each config-derived mapping uses one of three forms so the resolved value is exactly the configured one:

- **A string** (`level`, `granularity`, `conversion_report_time`, `start_datetime`): `{{ '%r' | format(x) }}` together with `value_type: string`. The literal step reads the quoted text back as the same string and the YAML step is skipped.
- **A list of strings** (`columns`, `attribution_types`, the three status lists): `{{ x | select('string') | list }}`. The literal step reads the list back as is, and entries that are not strings are dropped. Use `select('string')`, not `map('string')`: the CDK replaces Jinja's `string` filter with its own.
- **A number** (the three window-day fields): an `is number` guard. Anything that is not a number is not rendered, so the field is left out of the request.

Mapping output is rendered again later: every key and value of the request body on each request, `incremental_sync.start_datetime` when the cursor is built, and the stream name on every record. For that reason `spec.config_normalization_rules.validations` runs two validators on `custom_reports` before the resolver, in `check`, `discover` and `read`:

- `CustomReportsValidationStrategy` (in `components.py`) rejects a report `name` that contains `{` or `\`, and template syntax (`{{`, `{%`, `{#`) in every other value.
- The stock `ValidateAdheresToSchema` validator enforces the spec's own `custom_reports` schema (enums, types, the `start_date` pattern).

The stream name mapping (`field_path: [name]`) deliberately keeps its YAML step and is not written in the string form above. The YAML step changes some ordinary names today (`Report #1` resolves to `custom__report`, a trailing space is dropped), so making the name exact would rename existing streams, which loses their state and creates new destination tables. The name rule in `CustomReportsValidationStrategy` is its protection instead.

**Why this matters:** A new mapping that pastes a config value as plain text (`{{ components_values['x'] }}`) can resolve to a different type or different text than the user configured. Use one of the three forms above for any new config-derived mapping, do not use `| tojson` as the whole value of a mapping (the literal step removes its quotes), add any new custom report field to the spec so the schema validator covers it, and do not change the name mapping without a breaking-change evaluation. `unit_tests/test_custom_report_mappings.py` pins the resolved definitions and stream names.

## Incremental Stream Considerations

The Pinterest API supports date-based filtering on analytics endpoints. The connector uses Python custom components referenced from the manifest.

**Connector type:** Python custom components (hybrid manifest + Python)

**Analysis status:** Streams are Python-defined via custom components. Full stream-by-stream analysis requires Python code review.

### Future incremental stream candidates

- **All streams deferred for Python code review:** This connector defines its streams in Python code rather than declarative manifest YAML. A full stream-by-stream incremental analysis table (per the standard CONTRIBUTING.md schema) should be added by a future agent after reviewing the Python stream definitions, their `cursor_field` properties, and the API endpoints they call.
