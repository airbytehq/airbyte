# source-linkedin-ads: Unique Connector Behaviors

This document describes the biggest non-obvious gotchas in `source-linkedin-ads` that deviate from standard
declarative connector patterns. Read this before making changes to the connector.

---

## 1. Safe URL Encoding for LinkedIn's REST API Syntax

LinkedIn's REST API uses a proprietary query parameter syntax with special characters like parentheses,
colons, commas, and percent-encoded URNs (e.g., `pivot=(value:CAMPAIGN)`,
`campaigns=List(urn%3Ali%3AsponsoredCampaign%3A123)`). Standard HTTP clients encode these characters
during URL preparation, which breaks the API requests.

The connector uses a custom `SafeHttpClient` and `SafeEncodeHttpRequester` that override the prepared
request logic to call `urlencode(query_params, safe="():,%")`, preserving these characters verbatim in
the URL.

**Why this matters:** If you switch analytics streams to use the standard `HttpRequester`, every
analytics API call will fail because the parentheses and colons in pivot values and URN lists will get
double-encoded. This affects all analytics streams (ad_campaign_analytics, ad_creative_analytics, and
all ad_member_*_analytics streams).

---

## 2. Analytics Property Chunking with 18-Field Limit

LinkedIn's Ad Analytics API (`GET /adAnalytics`) requires you to specify which metric fields to return
via the `fields` query parameter. The API enforces a maximum of 20 fields per request. The connector
uses `QueryProperties` with `PropertyChunking` configured at a limit of 18 fields per chunk (reserving
2 slots for the mandatory `dateRange` and `pivotValues` fields that are always included).

Records from multiple chunks are stitched back together using `GroupByKeyMergeStrategy` keyed on
`["end_date", "string_of_pivot_values"]`. Impression-device analytics also includes
`sponsoredCampaign` in its merge key so records for different campaigns are not combined.

**Why this matters:** With ~90 analytics fields defined, each analytics record requires approximately 5
separate HTTP requests to assemble. Campaign and impression-device analytics batch up to 50 campaign
URNs per partition, while creative analytics batches up to 50 creative URNs. Member-demographic
analytics remain on the `q=analytics` finder with one campaign per request because the `q=statistics`
finder does not support `MEMBER_*` pivots. Adding new analytics fields increases the chunk count and
silently multiplies API usage across every partition.

---

## 3. Analytics Request Batching (`group_size`)

The analytics streams `ad_campaign_analytics`, `ad_creative_analytics`, and
`ad_impression_device_analytics` batch multiple parent-entity URNs into a single `adAnalytics` request
via the CDK `GroupingPartitionRouter` with `group_size: 50`. Campaign and impression-device
analytics batch campaign URNs; creative analytics batches creative URNs. Compared with one request per
parent entity, a full 50-entity batch reduces analytics request volume by 98%.

Why 50 entities per request:

- LinkedIn does not document a maximum number of campaign URNs per request. The binding constraint is URL
  length: the query string is capped at 4 KB, and the raw URL is capped at 8 KB. Exceeding either limit
  returns HTTP 414 `REQUEST_URI_TOO_LONG`.
- Each URL-encoded campaign URN (`urn%3Ali%3AsponsoredCampaign%3A<id>`) is approximately 42 bytes: a 31-byte
  fixed prefix, an approximately 9–10 digit ID, and a comma separator. Each request also carries one field
  chunk, so the worst-case query length is approximately `643 + n × (32 + id_digits)` bytes.
- At `group_size: 50`, the worst-case query string is approximately 3 KB, leaving approximately 900 bytes
  of headroom under the 4 KB cap even with long campaign IDs. A group size of 60 is also safe, but 80
  exceeds the cap with IDs of 12 or more digits and is unsafe as a default.

The `adAnalytics` API does not support pagination and caps each response at 15,000 elements. Campaign
and creative analytics can return at most 1,550 daily rows per 50-entity `P30D` request.
Impression-device analytics can return at most 7,750 rows for the five documented device categories
over the same range.

Grouping changes partition membership, so the three batched streams use a global substream cursor.

The primary key for `ad_impression_device_analytics` is
`["string_of_pivot_values", "end_date", "sponsoredCampaign"]`. The campaign field is required because
`string_of_pivot_values` contains only the device type after the `CAMPAIGN` pivot is moved to
`sponsoredCampaign`; without it, deduplication can collapse records from different campaigns that
share the same device type and date.

The eight `ad_member_*` demographic streams are not batched. Batching requires a second `CAMPAIGN` pivot
to attribute each row back to its campaign, which only the multi-pivot `q=statistics` finder supports.
However, `q=statistics` does not accept `MEMBER_*` pivots. The `q=analytics` finder is single-pivot, so
member-demographic streams cannot batch campaigns and remain one request per campaign.

---

## 4. DNS Resolution Errors Treated as Transient

The `accounts` stream relies on the CDK default error mapping to classify `InvalidURL` as a transient,
retryable error. The custom `LinkedInAdsErrorHandler` still covers the other streams, handling intermittent
DNS resolution failures that surface as `InvalidURL` exceptions in the requests library.

**Why this matters:** Preserve `InvalidURL` retries when changing either error handler so temporary DNS
failures do not permanently fail checks or syncs.

---

## 5. Millisecond Timestamps and Multiple Datetime Formats

LinkedIn's API returns timestamps in inconsistent formats across different endpoints. Entity streams
(accounts, campaigns, creatives) return `lastModified` and `created` as millisecond Unix timestamps
(e.g., `1629581275000`), while analytics streams use date objects with nested `year/month/day` fields.
The `accounts` stream flattens `changeAuditStamps` with `AddFields` and `format_datetime`, emitting
second-precision UTC RFC3339 strings and removing the nested audit stamps. Missing or null stamps are
skipped; value expressions must guard missing keys because values are evaluated before conditions.
Other streams retain `LinkedInAdsRecordExtractor` for timestamp conversion during extraction.

The manifest declares multiple `cursor_datetime_formats` per stream: `"%ms"` for millisecond
timestamps, `"%Y-%m-%dT%H:%M:%S%z"` for ISO 8601, and `"%Y-%m-%d"` for date-only analytics cursors.

**Why this matters:** If you add a new incremental stream, you must check which timestamp format that
specific LinkedIn endpoint returns and configure the correct `cursor_datetime_formats` list. Using the
wrong format will cause cursor comparisons to silently fail, either re-syncing all data on every run
or skipping records entirely.

---

## 6. Reserved Keyword Renaming for Destination Compatibility

The `transform_data` function renames the `pivot` field to `_pivot` in every analytics record. This is
because `PIVOT` is a reserved keyword in Amazon Redshift, and using it as a column name causes
normalization failures at the destination.

**Why this matters:** If you add new fields to analytics streams, check whether the field name
conflicts with reserved keywords in common destinations (Redshift, BigQuery, Snowflake). The
`DESTINATION_RESERVED_KEYWORDS` list in `components.py` is the mechanism for handling these conflicts
-- add any new reserved words there rather than creating a separate transformation.

---

## 7. Unpublished Rate Limits with Per-Endpoint Daily Caps

LinkedIn does not publish standard API rate limits. The connector's comments document that each endpoint
has its own individually tracked rate limit that resets daily, with tiers that vary by account. The
connector's OAuth app supports 15,000,000 requests/day for `/adAnalytics` endpoints specifically.

The `api_budget` is configured conservatively at 6 requests per 10 seconds for analytics endpoints, and
the default concurrency is set to 6 workers (configurable via `num_workers` up to 50). This was reduced
from a higher default after customers experienced rate limiting issues.

**Why this matters:** Because rate limits are per-endpoint and unpublished, there is no reliable way to
predict when a customer will hit limits. If customers report rate limiting, the `num_workers` config
value is the primary lever to reduce pressure. The analytics property chunking (5 requests per record
page) means the effective request rate is much higher than the visible concurrency level suggests.

LinkedIn separately limits Ad Analytics requests to 45 million metric values across a rolling five-minute
window. Metric values are calculated from the requested fields and returned records, so the call-count
budget cannot predict this limit. `LinkedInAdsDataVolumeBackoffStrategy` detects the documented response
message and waits 330 seconds before retrying. Analytics requests keep the existing five-retry limit but
allow up to 30 minutes so each retry starts after the rolling window can clear.

**Why this matters:** Do not replace the data-volume backoff with a faster generic 429 strategy. Count-based
429 responses must continue using the exponential fallback, and unrecognized response bodies must not be
treated as data-volume throttles.

---

## 8. Videos Stream: Creative References That Are Not Posts

The `videos` stream resolves each creative's `content.reference` through the Posts API
(`GET /rest/posts/{urn}`, in the internal `videos_creative_posts` stream) before fetching the video by
URN. Two kinds of creative reference cannot be fetched as a post, and neither can reference a video:

- **Message Ads (Sponsored InMail) creatives** reference `urn:li:adInMailContent:` URNs. LinkedIn
  documents the wrong-URN-type rejection as a restli `400 INVALID_URN_TYPE` that names the URN in
  `message`, but the API returns `400 UGC_VALIDATIONS_FAILED`, whose `message` is generic and whose
  offending URN appears only under `errorDetails` (observed with `Linkedin-Version: 202601`, for any
  content ID):

  ```json
  {"code": "UGC_VALIDATIONS_FAILED", "errorDetailType": "com.linkedin.common.error.BadRequest", "message": "Validations failed on the UGC entity. Please see errorDetails for more information.", "errorDetails": {"inputErrors": [{"description": "urn:li:adInMailContent:2825243 is not a valid urn type"}]}, "status": 400}
  ```

  The `IGNORE` response filter matches both shapes. Its `errorDetails` clause matches only
  `urn:li:adInMailContent:`, the one non-post reference type the Creatives API documents, so a
  `UGC_VALIDATIONS_FAILED` 400 that echoes a share or ugcPost URN for any other reason still fails the
  stream. The `message` clause keeps its original bare `URN` substring test, so a 400 whose message
  merely contains "returned" is skipped as well.
- **Creatives with an explicitly null `content.reference`.** `SubstreamPartitionRouter` skips a parent
  record whose key is missing but still emits a partition for a null value, which would request the
  literal path `posts/None`. LinkedIn rejects that with `400 "Key parameter value 'None' is invalid"`,
  which carries no URN signal. Instead of matching that message, the `creatives` instance that feeds the
  `videos_creative_posts` partitions has a `record_filter` that drops creatives without a non-empty
  reference, so the request is never sent. The filter is added through nested `$ref` overrides and
  applies only to that parent instance; the exposed `creatives` stream is unchanged.

**Why this matters:** Widening the `errorDetails` clause back to any `urn:li:` token silently drops
genuine video posts while the sync reports success, and replacing the parent `record_filter` with an
error filter would depend on an error message that has no URN signal to match. `test_videos.py` pins
both behaviors: the InMail tests use the body captured from the live API, a `UGC_VALIDATIONS_FAILED`
body naming a share URN must fail the stream, and the null-reference test mocks no `posts/None`
request, so it fails if that request is ever sent.

Each `videos` record carries `post_urn`, taken from the parent slice (`stream_slice.parent_slice.post_urn`), not
from the `id` the Posts API returns, so it always equals the creative's `content.reference` it joins to. The
stream emits one record per creative reference, and the primary key stays `id` (a key change would be
breaking): in Overwrite + Deduped a video reused across posts keeps a single, arbitrary `post_urn`.
`test_videos.py` pins the value and `test_exposed_streams_declare_the_fields_they_add` the schema declaration.

## 9. Stock Components for Connection Checks

The `accounts` check stream must stay on stock CDK components so connection checks do not import
`components.py` or require permission to execute custom code. The static
`test_check_streams_use_only_stock_components` test enforces this on every supported CDK version.

**Why this matters:** Adding a custom component anywhere in the resolved check stream can prevent
source creation and re-authentication in environments that do not trust custom code.

## 10. Custom Report Values Are Stored as Exact Data and Validated

Values from `ad_analytics_reports` and `ad_statistics_reports` feed the two custom-report dynamic
streams through `components_mapping`, whose output the CDK parses into the stream definition and renders
again at runtime. Every config-derived value in those mappings must be stored as an exact string
(`value_type: string` when the expression sits inside fixed text, `{{ '%r' | format(x) }}` with
`value_type: string` when it is the whole value); `| tojson` must not be used. The two report-name
mappings are left unserialized on purpose, to preserve existing stream names, and are guarded by
`spec.config_normalization_rules`, which re-checks each report against its spec schema and refuses `{`
or `\` in `name`. That validation must stay on stock components (see behavior 9). See AGENTS.md for the
full rules.

## Incremental Stream Considerations

The LinkedIn Marketing API supports date-based filtering on analytics and campaign/creative endpoints, which the connector already uses for 17 incremental streams. The single remaining FR parent stream (`accounts`) is a config-style endpoint listing ad accounts, which does not support date-based filtering on its list endpoint.

| Stream | Volume Tier | Relationship | Cursor Field | API Incremental Support | Current Status | Notes |
|---|---|---|---|---|---|---|
| accounts | small | top-level parent | none | none | deferred_no_api_support | Lists ad accounts; config-style, typically <10 accounts per org |
| account_users | medium | child | lastModified | lastModified | incremental |  |
| ad_campaign_analytics | medium | child | end_date | end_date | incremental |  |
| ad_creative_analytics | medium | child | end_date | end_date | incremental |  |
| ad_impression_device_analytics | medium | child | end_date | end_date | incremental |  |
| ad_member_company_analytics | medium | child | end_date | end_date | incremental |  |
| ad_member_company_size_analytics | medium | child | end_date | end_date | incremental |  |
| ad_member_country_analytics | medium | child | end_date | end_date | incremental |  |
| ad_member_industry_analytics | medium | child | end_date | end_date | incremental |  |
| ad_member_job_function_analytics | medium | child | end_date | end_date | incremental |  |
| ad_member_job_title_analytics | medium | child | end_date | end_date | incremental |  |
| ad_member_region_analytics | medium | child | end_date | end_date | incremental |  |
| ad_member_seniority_analytics | medium | child | end_date | end_date | incremental |  |
| campaign_groups | medium | child | lastModified | lastModified | incremental |  |
| campaigns | medium | child | lastModified | lastModified | incremental |  |
| conversions | medium | child | lastModified | lastModified | incremental |  |
| creatives | medium | child | lastModifiedAt | lastModifiedAt | incremental |  |
| custom_analytics_report | medium | child | end_date | end_date | incremental |  |
| lead_form_responses | medium | child | none | none | deferred_child |  |
| lead_forms | medium | child | none | none | deferred_child |  |

### Future incremental stream candidates

- **No API date filter (1 streams):** `accounts` — these endpoints do not expose date-based filtering. A future agent should verify via live API probing whether undocumented filter parameters are accepted.
- **Child streams (2 streams):** `lead_form_responses`, `lead_forms` — partitioned via `SubstreamPartitionRouter`. A follow-up session should evaluate incremental support.
