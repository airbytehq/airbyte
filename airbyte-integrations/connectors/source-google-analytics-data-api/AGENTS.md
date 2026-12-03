> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

# source-google-analytics-data-api: Unique Behaviors

## Important
This is **Google Analytics 4 (GA4)** (`source-google-analytics-data-api`), NOT the deprecated Universal Analytics (`source-google-analytics-v4`). All work goes here.


## Important: Naming Convention — GA4 vs Universal Analytics

This connector is **Google Analytics 4 (GA4)** with package name `source-google-analytics-data-api`. It is very commonly confused with the legacy connector **Google Analytics (Universal Analytics)** with package name `source-google-analytics-v4`.

The "GA4" identifier in the modern Google Analytics connector and the legacy Universal Analytics API being on "v4" often causes these to be mixed up. Now that the legacy Universal Analytics API was fully deprecated on **July 1, 2024**, no development work will ever be done in the `source-google-analytics-v4` package again. All work should be done in `source-google-analytics-data-api` from now on.

## 1. Positional Key-Value Array Extraction

GA4's RunReport API returns dimension and metric headers separately from their values. Each row contains `dimensionValues` and `metricValues` as flat arrays of objects (e.g., `[{"value": "20231001"}, {"value": "organic"}]`), not as key-value pairs. The connector uses `KeyValueExtractor` to zip the header names with the flat value stream, chunking by the number of keys to reconstruct individual records.

Similarly, `CombinedExtractor` merges records from separate sub-extractors (one for dimensions, one for metrics) by zipping them together, so each final record contains both dimension and metric fields.

**Why this matters:** Unlike most APIs that return records as self-describing objects, GA4 returns positional data that only makes sense when paired with the separately-returned header definitions. Any change to the dimensions or metrics requested will shift all value positions, and the extraction logic must correctly chunk the flat value array by key count.

## 2. Two-Level Jinja Interpolation in Component Mappings

The manifest's `components_mapping` section uses two distinct levels of Jinja interpolation that execute at different times:

1. **Template-level interpolation** resolves `components_values` during stream template building (e.g., `{{ components_values["metrics"] }}` expands into the actual metric list from the config).
2. **Runtime interpolation** resolves `stream_slice`, `config`, and `response` during sync execution (e.g., `{{ stream_slice.start_time }}`).

To prevent the second level from being evaluated during template building (when `stream_slice` doesn't exist yet), the manifest wraps runtime expressions in `{% raw %}...{% endraw %}` blocks. For example:
```
value: "{% raw %}{{ stream_slice.start_time or config.get('date_ranges_start_date', day_delta(-730, '%Y-%m-%d')) }}{% endraw %}"
```

The schema filter condition goes even further, using string concatenation with `~` to inject template-level values into a runtime expression:
```
{{ '{{ record.keys() | list | first in ' ~ (components_values["metrics"] | tojson) ~ ' }}' }}
```

**Why this matters:** Editing any interpolation in the `components_mapping` section requires understanding which level of interpolation applies. Forgetting a `{% raw %}` wrapper will cause a template build failure when the runtime variable doesn't exist yet. Conversely, wrapping a `components_values` reference in `{% raw %}` will leave it unresolved, producing broken requests.

## 3. Fully Dynamic Stream Construction from Config

Every report stream in this connector is generated dynamically via `ConfigComponentsResolver`. The only statically-defined stream is `property_metadata`, which is also the only stream that calls the Google Analytics Admin API host; the report streams come from a single `google_analytics_stream_template` blueprint. The resolver takes user-defined custom reports (dimensions, metrics, optional pivots, cohorts, dimension filters) and the list of property IDs, then uses 12+ `ComponentMappingDefinition` entries to override nearly every part of the template:

- The API path switches between `:runReport` and `:runPivotReport` based on whether pivots are configured
- Pagination is conditionally disabled (`NoPagination`) for pivot reports since the GA4 API doesn't support pagination on pivot queries
- The incremental sync cursor is auto-detected by scanning dimensions for date-like fields (`date`, `yearWeek`, `yearMonth`, `year`), with the first match becoming the cursor field
- Stream naming follows a backward-compatible convention: the first property ID uses the plain report name, while additional property IDs get a `Property<id>` suffix (e.g., `devices` vs `devicesProperty5729978930`). With `single_stream_per_report` enabled the single stream gets a `Consolidated` suffix instead (`devicesConsolidated`)
- The schema is constructed at build time by fetching metadata from the GA4 API and filtering it against the requested metrics, then adding dimension fields via schema transformations

The property dimension is gated by `single_stream_per_report`: when disabled, the resolver creates one stream per report and property; when enabled, it creates one stream per report, partitions requests with a `ListPartitionRouter` over `property_ids`, and adds `property_id` from the partition. The gate produces `(0, True)` for `source_config_1`, so its `[1]` is a boolean and must never be concatenated into a stream name.

The `Consolidated` suffix in enabled mode is required, not cosmetic. Destination tables and incremental state are both keyed by stream name, so a consolidated stream reusing the plain report name would look to the platform like a continuation of the single-property stream: it would inherit that stream's cursor, which only ever tracked the first property ID, and every other property would resume from it instead of backfilling — silently, with no error. `test_enabling_the_flag_never_reuses_a_per_property_stream_name` pins this; the only intentional name shared between modes is the static `property_metadata`.

The same mechanism has an unavoidable consequence that naming cannot fix: adding a property ID to a connection that already has the flag enabled makes it a new **partition** on an existing stream, and `ConcurrentPerPartitionCursor._generate_slices_from_partition` seeds an unseen partition from `self._global_cursor` rather than from `start_datetime`. The new property is therefore never backfilled and the user must clear the stream. There is no declarative knob for this; it is documented as a caution in `docs/integrations/sources/google-analytics-data-api.md`.

In enabled mode the `schema_loader` mapping replaces the single loader with a **list** of loaders, one per property, which the CDK turns into a `CompositeSchemaLoader` that merges their fields into a union. This is required rather than cosmetic: a stream has exactly one schema, a field absent from it gets no destination column and is silently dropped, and GA4 custom metrics are property-specific — so building the schema from a single property would drop every custom metric defined only on the others. Conflicts resolve first-wins, so if the same metric is typed differently across properties the earliest entry in `property_ids` decides. The union costs no extra requests because the CDK forces `use_cache=True` on dynamic schema loaders and shares the cache by URL across streams.

Two mappings write the schema loader and are kept mutually exclusive with `condition`. Note that `InterpolatedBoolean.FALSE_VALUES` does not contain `None`, so a `condition` of `{{ config.get('some_flag') }}` evaluates **true** for an absent key — always supply the default, as in `{{ config.get('some_flag', False) }}`.

**Why this matters:** There is no single place in the manifest that shows what a given stream looks like at runtime. To understand the final shape of a stream, you must mentally execute the 12+ component mappings against the user's config. Adding a new feature (e.g., a new report parameter) requires adding a mapping entry and understanding how it interacts with all the conditional branches.

## 4. DimensionFilter Config Transformation

The connector uses a custom `DimensionFilterConfigTransformation` component to reshape dimension filter definitions from the user-facing config format into the format required by the GA4 RunReport API. This is performed as a record transformation at sync time, not as a config migration.

The transformation handles four filter types (`andGroup`, `orGroup`, `notExpression`, `filter`) and four sub-filter types (`stringFilter`, `inListFilter`, `numericFilter`, `betweenFilter`), each with different structural requirements. For example, `matchType` and `operation` fields arrive as single-element arrays from the config UI and must be unwrapped to plain strings.

**Why this matters:** The config schema for dimension filters looks nothing like the API request schema. If you need to add a new filter type or modify existing filter behavior, changes must be made in the `DimensionFilterConfigTransformation` component rather than in the manifest's request body interpolation, because the interpolation simply passes through the already-transformed result.

## 5. Cohort Reports Disable Date Ranges and Incremental Sync

When a custom report includes a `cohortSpec` with `enabled: "true"`, the manifest's interpolation conditionally:
- Replaces `dateRanges` in the request body with a `cohortSpec` block
- Omits the `startDate` and `endDate` fields from record transformations and schema transformations
- Skips adding the `DatetimeBasedCursor` incremental sync component entirely

This means cohort reports are always full-refresh with no incremental support, and their request body structure is fundamentally different from non-cohort reports.

**Why this matters:** The same stream template produces two structurally different API requests depending on whether cohorts are enabled. Testing or modifying cohort behavior requires tracing through all the `{% if cohort %}` conditionals scattered across multiple component mappings to understand the full impact.

## 6. Rate Limit Quota Cannot Be Self-Service Increased

Most Google APIs allow quota increases through the [API & Services dashboard on GCP](https://console.cloud.google.com/apis/dashboard?project=prod-ab-cloud-proj). However, the Google Analytics Data API is **not** one of them — the quota cannot be self-service increased from the GCP console.

If rate-limited requests increase and a higher quota is needed, you must reach out to the DoIT contact (via Ralph or Davin) to request a quota increase on our behalf.

**Why this matters:** Unlike most Google connectors where rate limit issues can be resolved by bumping quotas in the GCP console, GA4 rate limit issues require an external escalation through DoIT. This means rate limit problems cannot be quickly self-resolved and require coordination with external parties.

## 7. Custom Report Values Are Serialized in Component Mappings and Validated

`custom_reports_array` drives the dynamic report streams through `components_mapping`. The CDK renders each mapping value with Jinja, parses the result (a literal step, then YAML), and builds stream components from it; strings in the built stream — including `request_body_json` entries and the stream name — are then rendered a **second** time at runtime, with the config in scope. These rules keep config-derived values as data:

- **Serialize every config-derived value in a mapping.** Inside a larger YAML/JSON text, wrap it with `| tojson` so it stays one scalar whatever it contains. When it is the whole value of a mapping, use `{{ '%r' | format(x) }}` together with `value_type: string` (a bare `| tojson` is unwrapped by the resolver's literal step). Apply `| tojson` only to a loop variable or inside an `{% if %}` guard — it raises on an undefined value.
- **The stream name mapping (`field_path: ["name"]`) is left unserialized on purpose.** Today's YAML step normalizes report names (e.g. `Report #1` → `Report`, surrounding spaces trimmed, wrapping quotes dropped) and those normalized names are the stream names existing connections sync; serializing would rename them. The name is protected by validation instead.
- **`CustomReportsValidationStrategy` (in `components.py`, wired under `spec.config_normalization_rules.validations`) rejects template syntax before any stream is built.** A report `name`, `dimensions` item or `metrics` item containing `{` or `\`, or any other custom-report value containing `{{`, `{%` or `{#`, fails `check`, `discover` and `read` with a config error. So does a report key named `source_config_<n>`, whatever its value: the resolver stores its own values under those names (`source_config_1` holds the property ID, or the `single_stream_per_report` gate), so a report may not use them.
- **The other config fields that a mapping reads are checked in the connector against the spec's own rules.** The entrypoint already checks the config against the spec. These strategies (same place) apply the same rules inside the connector, matched the same way, so every value the spec accepts is accepted. Anything else is a config error.
  - `PropertyIdsValidationStrategy`: `property_ids` must be a list of strings matching `^[0-9]*$`. The property ID is the other config value in the stream name, and it also reaches the request path and the `property_id` record field.
  - `DateFieldValidationStrategy`: `date_ranges_start_date` and `date_ranges_end_date` must be strings matching `^[0-9]{4}-[0-9]{2}-[0-9]{2}$`. Both are written into the request body of reports that have no date dimension.
  - `BooleanFieldValidationStrategy`: `single_stream_per_report` and `keep_empty_rows` must be booleans. The first decides what `source_config_1` holds, and the second is written into the request body.
  - `lookback_window` and `window_in_days` need no strategy, because their mappings coerce them with `| int`.

  The date and boolean strategies read the field's name from a `field_name` key next to `class_name` in the manifest; keep it equal to the validator's `field_path`. When a mapping starts to read another config field, check that field the same way.

When adding or editing a mapping that reads from the config, serialize the value and keep these rules intact. `unit_tests/test_custom_reports_injection.py` pins these behaviors.

## Incremental Stream Considerations

The Google Analytics Data API v1 uses `runReport` and `runRealtimeReport` methods that accept date ranges. The connector dynamically generates report streams based on user configuration. The `google_analytics_stream_template` in the manifest defines the base template for these report streams. Report generation inherently uses date ranges and the connector handles incremental via date windowing.

| Stream | Volume Tier | Relationship | Cursor Field | API Incremental Support | Current Status | Notes |
|---|---|---|---|---|---|---|
| google_analytics_stream_template | medium | top-level parent | none | none | deferred_no_api_support | Template definition for dynamic report streams; not a standalone data endpoint |

### Future incremental stream candidates

- **No API date filter (1 streams):** `google_analytics_stream_template` — these endpoints do not expose date-based filtering. A future agent should verify via live API probing whether undocumented filter parameters are accepted.
