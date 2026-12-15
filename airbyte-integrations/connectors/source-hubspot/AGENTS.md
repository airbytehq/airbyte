> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

# source-hubspot: Unique Connector Behaviors

## Overview

HubSpot CRM source connector using the declarative (low-code) framework with extensive custom Python
components in `components.py`. The connector syncs data from HubSpot's CRM, marketing, and engagement
APIs.


## Key Files

- `manifest.yaml` -- Declarative stream definitions, authentication, pagination, error handling, and
  schemas (~7600 lines).
- `components.py` -- Custom Python components for behaviors that cannot be expressed in YAML alone.
- `CONTRIBUTING.md` -- High-level, human-facing summary of the behaviors documented in this file, one
  entry per section below.


## Important Patterns

- CRM search streams make additional association API calls inside the record extractor. See section 1.
- The engagements stream dynamically selects between two different API endpoints. See section 2.
- CRM search pagination uses `hs_object_id` keyset paging with `after` always set to 0. See section 3.
- Contacts, deals, and custom objects use `StateDelegatingStream` to select full-refresh or incremental
  implementations. See section 4.
- Many streams use character-based property chunking (8,000 char limit). See section 5.
- Authentication retries on 401 to handle mid-sync token expiration. See section 8.
- Values that the dynamic stream resolvers write into stream definitions are typed as text, and association
  stream settings that contain `{` or `\` are rejected. See section 10.
- CRM Search streams save progress only after a whole date window (`crm_search_window_days`, default 30)
  has been read. See section 11.


This document describes the biggest non-obvious gotchas in `source-hubspot` that deviate from standard
declarative connector patterns. Read this before making changes to the connector.

---

## 1. HubspotAssociationsExtractor: Hidden API Calls Inside Record Extraction

The CRM search streams (contacts, companies, deals, tickets, leads, listings, engagements_*, deal_splits) use
`HubspotAssociationsExtractor` as their record extractor. This extractor does **not** simply parse the
HTTP response -- it makes **additional batch POST requests** to the HubSpot Associations v4 API
(`/crm/v4/associations/{entity}/{association}/batch/read`) for every page of results.

HubSpot's CRM v3 Search API does not return association data inline with object records. To get
associations (e.g., which contacts are linked to a deal), you must make separate calls to the
Associations v4 batch read endpoint, passing in the record IDs from the primary response. This is a
fundamental limitation of HubSpot's API design -- there is no way to include association data in a
single search request.

**Why this matters:** Each page of CRM search results silently triggers N additional API calls -- one per association type configured on that stream. For example, the `deals` stream fetches associations for companies, contacts, and line items, so every single page of deals costs 4 HTTP requests total (1 search + 3 association batches). Adding a new association to a stream's config quietly increases API usage across every page of every sync.

---

## 2. EngagementsHttpRequester: Dual-Endpoint Selection at Runtime

The `engagements` stream dynamically chooses between two completely different HubSpot API endpoints at
runtime:

- **Recent Engagements API** (`/engagements/v1/engagements/recent/modified`): Used when the start
  date/state is within the last 29 days **AND** the total record count is <= 10,000.
- **All Engagements API** (`/engagements/v1/engagements/paged`): Used in all other cases.

Both are HubSpot legacy v1 endpoints. The Recent API is optimized for low-volume recent changes but
has a hard cap of 10,000 records and only covers the last 30 days. The All API has no such limits but
returns every engagement ever created, requiring client-side filtering. HubSpot does not offer a single
v1 endpoint that efficiently handles both cases, which is why the connector implements this switching
logic.

**Why this matters:** The connector makes a hidden probe request at the start of every sync to decide which endpoint to use, and that decision is locked in for the entire sync. The two endpoints have different page size limits (100 vs 250) and different data coverage (30-day window vs all-time). **Do not add `step` to the incremental sync config** -- the dual-endpoint logic requires a single slice from start_date to now.

---

## 3. HubspotCRMSearchPaginationStrategy: 10,000-Result Limit Workaround

HubSpot's CRM Search API (`POST /crm/v3/objects/{entity}/search`) enforces a hard limit of 10,000
total results per query. This is documented in
[HubSpot's API reference](https://developers.hubspot.com/docs/api/crm/search): attempting to page
beyond offset 10,000 returns a 400 error. The limit applies per-query, not per-account -- you can
issue multiple queries with different filters to access more data.

The custom pagination strategy uses keyset pagination on every page:

1. It keeps `after` at 0 and adds an `hs_object_id >= {id}` filter, where `id` is the previous
   page's last record ID plus one.
2. CRM search requests sort by `hs_object_id ASCENDING`, so each new query starts after the last
   emitted record without relying on an offset into a changing result set.
3. Short pages continue when the response has a `paging` entry; an empty page or a response without
   paging ends the stream.

This keeps each query far below HubSpot's 10,000-result cap and avoids skipped records when a record
leaves the filtered result set while the sync is running.

**Why this matters:** Offset paging over a changing result set can shift later pages and silently skip stable records. The keyset token is always `{"after": 0}` initially and then `{"after": 0, "id": M}`. This strategy affects all CRM search streams: contacts, companies, deals, tickets, leads, listings, all engagement subtypes, deal_splits, and custom objects.

---

## 4. StateDelegatingStream for Contacts, Deals, and Custom Objects

Custom HubSpot objects use `DynamicDeclarativeStream` with `StateDelegatingStream`, and the built-in
`contacts` and `deals` streams also use `StateDelegatingStream` to select between two stream implementations
based on whether incoming stream state exists:

- **No state (full refresh):** Uses `GET /crm/v3/objects/{entity}` with property chunking and
  `GroupByKeyMergeStrategy` to merge chunked responses by `id`.
- **Has state (incremental):** Uses `POST /crm/v3/objects/{entity}/search` with the CRM search
  pagination strategy and date range filters.

For contacts and deals, the full-refresh streams fetch properties from `/crm/v3/properties/{entity}`,
chunk the list endpoint's property requests, and use the same association extraction and field
transformations as the search streams. With state, contacts and deals use the CRM Search endpoint with
`lastmodifieddate` and `hs_lastmodifieddate` filters, respectively. Their web analytics parents also use
the search stream definitions. Reading the list endpoint without state avoids losing records modified
after the search date slices were generated.

For custom objects, the split exists because HubSpot's CRM Search API requires filter parameters that
depend on knowing a cursor position (i.e., state). On first sync with no state, the list endpoint
returns all objects without needing filter constraints. The search endpoint is more efficient for
incremental syncs because it supports `lastmodifieddate` filters, avoiding full scans.

**Why this matters:** These are independent stream implementations that happen to share a name. They
have different requesters, paginators, and record selectors, so a fix applied to one sub-stream will
not carry over to the other. Verify both full-refresh and incremental paths when changing
contacts, deals, or custom-object behavior.

**State after a no-state read can be later than the sync start.** The no-state sub-stream filters
client-side with no end bound and saves the newest `updatedAt` it emitted (the CDK does not cap it
at the slice end). A record that is read early and then edited before the scan finishes ends up below
that saved cursor, so the next incremental CRM Search skips the edit. This affects the first
incremental sync of a new connection and any sync after a reset or refresh; full refresh does not read
state and is unaffected. Do not "fix" this with an `end_datetime` on the no-state sub-stream: the
client-side filter would then drop records edited mid-sync, which is the full-refresh loss the list
endpoint avoids. Until the saved cursor is capped at the sync start, users should set `lookback_window`
to at least the duration of a no-state sync. `test_crm_first_sync_state_overshoot_is_covered_by_lookback_window`
covers both the loss and the mitigation.

When `prefix_colliding_custom_objects` is enabled, custom objects whose name matches a built-in stream are exposed as `custom_object_<name>`. It is opt-in because, with the flag off, a colliding custom object replaces the built-in stream at read time (the CDK resolves streams by name and dynamic streams come last), and some existing connections depend on that. When adding a built-in stream, update the built-in name list in `definitions.custom_object_stream_name` in `manifest.yaml`; `test_custom_objects_never_collide_with_any_builtin_stream` guards it.

---

## 5. Property Chunking with Character-Based Limits

Many streams use `PropertyChunking` to split property requests into chunks with an **8,000 character
limit** (not a count limit). This affects `contacts` and `deals` read without state, `deals_archived`,
property history streams (companies, contacts, deals), forms, custom objects, and base CRM object
streams (goals, products, line_items).

HubSpot's CRM v3 list endpoints accept property names as query parameters (e.g.,
`?properties=name,email,phone,...`). Because HubSpot accounts can have hundreds of custom properties
with long names, the resulting URL can exceed HTTP URL length limits imposed by HubSpot's
infrastructure and intermediary proxies. HubSpot does not document a specific URL length limit. Since
December 2026, list requests whose URL is longer than roughly 10,700 characters fail with
`431 Request Header Fields Too Large`, so the connector uses an 8,000 character threshold. The limit
applies only to the `properties` value, counting each name plus 3 characters for its encoded comma
(`%2C`), so the rest of the URL fits in the remaining room. Properties are fetched dynamically (for
example from `/properties/v2/{entity}/properties`, or `/crm/v3/properties/{entity}` for `contacts` and
`deals`) and then split into character-bounded chunks.

**Why this matters:** This means what looks like a single page of 100 records may actually require N HTTP requests, sent one after another, behind the scenes (one per property chunk), all stitched together before being emitted. If a user adds many custom properties to their HubSpot objects, the number of HTTP calls per page silently multiplies. CRM search streams (POST) send properties in the request body and don't need chunking -- only GET-based list endpoints are affected.

---

## 6. Per-Record API Enrichment (Campaigns, Marketing Emails and Flows)

Three streams make **additional API calls during record transformation** to enrich each record:

- **Campaigns:** HubSpot's campaign list endpoint (`/email/public/v1/campaigns`) only returns a
  summary with `id`, `appId`, `appName`, and `lastUpdatedTime`. To get full campaign details
  (subject, counters, etc.), the connector makes a separate GET request to
  `/email/public/v1/campaigns/{id}` for each record. This is a limitation of HubSpot's email campaign
  API which has no "list with full details" endpoint.
- **Marketing Emails:** HubSpot's v3 email API separates content data and performance statistics into
  different endpoints. For every email record, the connector makes a GET request to
  `/marketing/v3/emails/{emailId}/statistics` to fetch performance metrics.
- **Flows:** HubSpot's Flows v4 list endpoint (`/automation/v4/flows`) returns only summaries
  (`id`, `name`, `flowType`, `isEnabled`, `objectTypeId`, `revisionId`, `createdAt`, `updatedAt`,
  `uuid`). The action graph and enrollment criteria require a GET to `/automation/v4/flows/{flowId}`
  per record, performed by `HubspotFlowDetailsTransformation`.

**Why this matters:** Unlike the association extractor (which batches per page), these enrichments make one extra HTTP call per individual record. A sync of 50,000 campaigns means 50,000 additional API calls on top of the pagination calls. This is the most API-intensive pattern in the connector and the most likely to hit rate limits on large accounts.

Two details of the `flows` implementation are worth preserving if you touch it:

- Its record selector sets `transform_before_filtering: false` so the client-side incremental filter
  runs **before** the enrichment. Flipping this to `true` would silently issue a detail request for
  every flow in the portal on every sync, not just the changed ones.
- Unlike `AddFieldsFromEndpointTransformation`, a failed detail request logs a warning and emits the
  summary record instead of failing the stream. HubSpot requires extra `*.sensitive.read` scopes for
  flows referencing sensitive data, so a single restricted flow would otherwise break the sync.

HubSpot also offers `POST /automation/v4/flows/batch/read`, which would collapse the per-record calls
into one request per page. It is not used: the batch size limit is undocumented, it returns HTTP 207
for partial failures (requiring separate partial-error handling), and flow counts are low enough
(hundreds per portal) that the simpler per-record pattern is adequate.

---

## 7. Mixed Datetime Formats Across Streams

HubSpot's API uses inconsistent datetime formats across different endpoint versions:

- **Legacy v1 endpoints** (engagements, campaigns, workflows, email_events,
  subscription_changes, form_submissions) return **millisecond Unix timestamps** (e.g.,
  `1672531200000`). The connector uses the `%ms` format string for these.
- `deal_pipelines` calls Pipelines API 2026-09, and `DealPipelinesV1ShapeTransformation` converts the records back to the V1 shape (ms timestamps, `pipelineId`/`stageId`, `active`, constant `objectType`/`objectTypeId`, and `default` from `id == "default"`) to keep output stable.
- **CRM v3 endpoints** (contacts, companies, deals, tickets, etc.) return **ISO 8601 strings** with
  varying precision:
  - `%Y-%m-%dT%H:%M:%S.%fZ` (with milliseconds, e.g., `2023-01-01T00:00:00.000Z`)
  - `%Y-%m-%dT%H:%M:%SZ` (without fractional seconds)
  - `%Y-%m-%dT%H:%M:%S%z` (with timezone offset)

This inconsistency stems from HubSpot's gradual API evolution -- v1 endpoints were designed around
Unix timestamps, while v3 adopted ISO 8601. HubSpot has not standardized across versions and the v1
endpoints are still actively used for resources not yet available in v3.

Additionally, previous versions of the connector stored state values as millisecond strings even for
streams that now use ISO 8601. Most streams list multiple `cursor_datetime_formats` to handle both
current API responses and legacy state values. The `MigrateEmptyStringState` migration (used by nearly
every incremental stream) also handles a legacy bug where previous connector versions stored empty
strings as cursor values.

**Why this matters:** If you add a new stream and configure the wrong datetime format, cursor comparisons will silently break -- either skipping records or re-syncing everything on every run. Most streams list multiple `cursor_datetime_formats` to handle both current API responses and legacy state values from older connector versions.

---

## 8. Authentication: 401 Retry

The error handler retries on HTTP 401 (authentication expired). This is unusual -- most connectors
fail immediately on 401. HubSpot OAuth access tokens have a 30-minute lifetime, and for long-running
syncs the token can expire mid-sync. The `OAuthAuthenticator` transparently refreshes the token on
retry, making this seamless. Without this retry, any sync lasting longer than 30 minutes would fail
partway through.

The connector also handles HTTP 530 (Cloudflare Origin DNS Error) as a credentials failure. HubSpot
returns this non-standard status code when the API token format is incorrect, rather than a standard
401 or 403.

HubSpot uses standard OAuth 2.0 with long-lived refresh tokens via `/oauth/v1/token`. Unlike
source-airtable (short-lived refresh tokens) or source-gong (requires config update after token
exchange), HubSpot's refresh tokens do not expire and do not require special handling.

---

## 9. API Rate Budget: Differentiated Rate Limits

HubSpot enforces different rate limits depending on the API category. The connector models this with
two separate rate limit policies:

- **CRM Search endpoints** (`POST /crm/v3/objects/*/search`): 5 requests/second, 300 requests/minute.
  [HubSpot documents this](https://developers.hubspot.com/docs/api/crm/search) as a stricter limit
  specifically for search operations.
- **All other endpoints:** 10 requests/second, 100 requests per 10 seconds. HubSpot's general limit
  for OAuth apps is 110 requests per 10 seconds.

The error handler uses dual backoff on 429 responses: first the `Retry-After` header, then exponential
backoff as fallback. This dual approach is necessary because HubSpot does not always include the
`Retry-After` header on 429 responses.

---

## 10. Dynamic Stream Mappings: Config and API Values Stay Text

The three `dynamic_streams` resolvers write values into stream templates. `HttpComponentsResolver`
builds one stream per custom object returned by `GET /crm/v3/schemas`, and two
`ConfigComponentsResolver`s build one stream per entry of `association_streams` and
`custom_object_association_streams`. Each `components_mapping` value is a Jinja template, and the CDK
does more than render it:

- The rendered text goes through `ast.literal_eval`, and for `ConfigComponentsResolver` then through
  `yaml.safe_load`. Without `value_type`, text such as `None`, `2024`, `[a]` or `a: b` becomes a
  non-string object. With `value_type: string` the result stays a string and the YAML step is skipped.
- Values under the stream's `$parameters` are copied onto every component of the stream whose field of
  the same name is empty, custom components included (`HubspotErrorHandler`,
  `HubspotCRMSearchPaginationStrategy`).
- Some resolved strings are rendered again at runtime: the stream name once per record (and read as a
  literal again), and every string in `request_body_json` once per request.

The mappings follow these rules, and `unit_tests/test_dynamic_stream_values.py` pins them:

- **`from_object` and `to_object`** in both association resolvers use `| trim(' \\t\\r\\n')` and
  `value_type: string`, so they always resolve to text. Keep the doubled backslashes: YAML turns each
  pair into one and Jinja decodes the escape. The association template's `$parameters` placeholders for
  these keys are empty, so the values do reach component fields. There is no `'%r' | format(...)`: an
  identifier typed with quotes (`'p_my_custom_object'`) resolves without them, as it always has.
- **Association stream names** (the `name` mappings of both association resolvers) are deliberately left
  as they are. The literal and YAML steps normalize names (`Report #1` resolves to `Report`,
  ` Padded name ` to `Padded name`, `"Quoted name"` to `Quoted name`), so any serializer or `value_type`
  there would rename existing streams. Instead, `AssociationStreamsValidationStrategy`, wired as two
  `DpathValidator`s under `spec.config_normalization_rules`, refuses these settings with a config error
  that names the position, before any stream is built and before any request is sent:
  - `from_object` or `to_object` containing `{` or `\`, because the default stream name is built from
    them, or `#`: with `value_type: string` a ` #` is no longer dropped as a YAML comment, and in a request
    path it would start the URL fragment.
  - A `stream_name` containing `{` or `\` that does not resolve to exactly the text typed: it contains
    `{{`, `{%` or `{#`, `ast.literal_eval` reads it, or `yaml.safe_load` returns anything other than the
    same string. Every Jinja delimiter starts with `{`, so only a name that already holds a delimiter, or
    that one of the parse steps changes, can resolve to a template. Names such as `Budget {FY26}` or
    `C:\data\q1` keep resolving to themselves; quoted, padded, multi-line or ` #`-suffixed names with
    `{` or `\` are refused.

  When a config has neither array, `DpathValidator` logs `Validation skipped. Key not found` at INFO;
  that is expected.
- **Custom object stream names** come from HubSpot. `definitions.custom_object_stream_name` replaces the
  `{` that opens `{{`, `{%` or `{#` with `_` (an object named `pets{{}}` becomes the stream `pets{_}}`),
  and the three name mappings use `value_type: string` without `'%r'`. The name is read as a literal
  again for every record, so an object named `"cars"` must keep resolving to `cars`. Objects named
  `None`, `True` or `False` resolve to streams of that name.
- **Custom object properties** reach the CRM search body through
  `{{ parameters['schema_properties'] | map(attribute='name') | select('string') | list }}`. The result
  of an expression is not rendered again, so property names are sent as they are. `$parameters.entity`
  uses `'%r' | format(...)` with `value_type: string`; the two only work together, because the literal
  step strips the quotes that `'%r'` adds.
- **The custom object template's `$parameters` placeholders** (`custom_entity`,
  `schema_properties_placeholder`) must stay non-empty. Propagation never overwrites a component field
  that already has a value, so these placeholders keep the resolved values off component fields.

**Why this matters:** An untyped mapping can turn a config value or a name from HubSpot into a list, a mapping or a number, which changes the stream definition or fails `discover` for the whole source, and a value that ends up as the text of a string the CDK renders again is evaluated as a template. Do not change the association stream name mappings, do not add `'%r'` or `tojson` to any stream name mapping (both rename streams), and do not write config or API values into request body strings: read them from `$parameters` through an expression.

## 11. CRM Search Windows: Progress Is Saved Only Per Window

`base_crm_search_incremental_stream` slices each sync into date windows on the cursor property
(`step`, 30 days by default). Within a window, records are sorted by `hs_object_id`, not by date, so the
cursor cannot be saved part-way through a window. State is saved only when a window has been read
completely, and the concurrent cursor only moves past the first unbroken run of finished windows. With
`num_worker` > 1, several windows are read at the same time and share the 5-per-second search budget, so
each one finishes later than it would alone.

On accounts where most records were modified within a few weeks, a window can hold hundreds of thousands
of records and take many hours. A sync that fails before the window finishes saves nothing for that
stream, and the next attempt reads the window again (and an Append destination writes the records
again). The optional `crm_search_window_days` setting (1 to 30, default 30) sets `step`; smaller windows
save progress more often at the cost of about one extra search request per window, including empty
ones. Each stream pays that cost separately against the shared search budget: with 1-day windows from
the default 2006 start date, about 7,500 requests per stream, or about 75,000 (about 4 hours) for a new
connection that syncs the ten search streams that have no list-endpoint first sync.

The smallest window is 1 day. If more records were modified on one day than an attempt can read (an
import, or a workflow that touched every record), that window still restarts on every attempt.

The setting reaches only streams built on `base_crm_search_incremental_stream`: `companies`, `contacts`,
`deals`, `deal_splits`, the five `engagements_*` search streams, `leads`, `listings` and `tickets`. It
does not reach:

- **Custom objects.** The `incremental_stream` in the custom object `DynamicDeclarativeStream` template
  references `#/definitions/incremental_sync` with no `step`, so the CDK uses `timedelta.max` and each
  incremental sync is a single window from the saved cursor to now. Adding a `step` there would change
  the request pattern of every custom object connection, so it is not done here.
  `test_custom_object_search_ignores_crm_search_window_days` pins this; update the docs if it changes.
- **Association streams.** `base_crm_search_incremental_parent_stream` keeps its own `step: P30D`.

The CDK reports the saved cursor as the most recent record in the first unbroken run of finished
windows, or the run's start if it has no records (`_get_latest_complete_time`). Empty windows before the
first window with records therefore leave the saved cursor at the start date.

**Why this matters:** A small, rare failure (for example a destination error once every few hundred
batches) can stop a large first sync from ever finishing, because every attempt restarts the same
window. Do not raise the default without considering this. Saving a record ID inside a window would
remove the limit but needs a custom cursor. `contacts` and `deals` without state read from the list
endpoint, which has no windows (section 4), so the setting applies only to their later syncs.

---

## Incremental Stream Considerations

The HubSpot API supports incremental data access via the CRM Search API with `lastmodifieddate` filtering and dedicated incremental endpoints. The connector uses Python custom components referenced from the manifest. The connector already supports incremental sync for most high-volume CRM streams (contacts, companies, deals, tickets, etc.).

**Connector type:** Python custom components (hybrid manifest + Python)

**Analysis status:** Streams are Python-defined via custom components. The connector is mature with extensive incremental support already in place.

### Future incremental stream candidates

- **All streams deferred for Python code review:** This connector defines its streams in Python code rather than declarative manifest YAML. A full stream-by-stream incremental analysis table (per the standard CONTRIBUTING.md schema) should be added by a future agent after reviewing the Python stream definitions, their `cursor_field` properties, and the API endpoints they call.
