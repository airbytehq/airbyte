# source-openai-ads: Unique Connector Behaviors

## 1. API-Key Authentication and OAuth Roadmap

The connector currently authenticates with an API key, and each OpenAI Ads API key is scoped to one ad account ([authentication](https://developers.openai.com/ads/api-reference/authentication)). The [OpenAPI security scheme](https://developers.openai.com/ads/openapi.json#/components/securitySchemes/AdsOAuth) declares an OAuth authorization-code flow, but the connector does not implement OAuth yet. OAuth support is tracked as step 1b on the [certification epic](https://github.com/airbytehq/airbyte-internal-issues/issues/18388).

**Why this matters:** Do not describe the API as inherently API-key-only or add an OAuth configuration without completing the tracked OAuth work.

## 2. Vendor Error Mapping

The [OpenAPI spec](https://developers.openai.com/ads/openapi.json) documents only `200` responses and no error schema. For a `403` on `/ad_account/spend_limit_windows`, the connector reads the vendor's `error.message` and caps it at 300 characters; a string-valued `error` fallback is capped the same way. `429` responses are retried, honoring `Retry-After` before exponential backoff ([rate limits](https://developers.openai.com/ads/api-overview#rate-limits)), and `5xx` responses use the CDK default retry behavior.

A `404` from `/conversions/pixels` is ignored because pixel management may not be enabled for the account ([partner setup](https://developers.openai.com/ads/api-partner-setup)). A `403` from `/ad_account/spend_limit_windows` is ignored because the endpoint requires postpaid invoice billing and billing permission ([ad account](https://developers.openai.com/ads/api-reference/ad-account)). Other responses use the CDK default mapping: `401` and `403` fail as configuration errors, and other `404` responses fail.

**Why this matters:** Keep the two endpoint-specific ignores scoped to their requesters; broadening either filter could hide unrelated permissions or missing-resource failures.

## 3. Shared 600-Request Rate Limit

OpenAI documents limits of 600 requests per minute per endpoint and 1,200 per minute overall, enforced per ad account and per IP ([rate limits](https://developers.openai.com/ads/api-overview#rate-limits)). The connector uses one 600-per-minute `MovingWindowCallRatePolicy` with no matchers. The CDK assigns each request to one policy, so the per-endpoint and overall limits cannot both be modeled; the single global limit remains under both.

Airbyte Cloud connections share egress IPs, so their IP-scoped quota is shared ([Cloud IP allow list](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist)). A live GET response exposed no `x-ratelimit-*`, `ratelimit-*`, or `Retry-After` header names, so `ratelimit_remaining_header` remains unset.

**Why this matters:** Raising the single global policy above 600 requests per minute could exceed OpenAI's per-endpoint limit, and a Cloud connection's IP quota is shared with other connections.

## 4. Full-Refresh Entities and Incremental Reports

The eight entity streams (`ad_account`, `campaigns`, `ad_groups`, `ads`, `conversion_event_settings`, `conversion_pixels`, `custom_audiences`, and `spend_limit_windows`) are full refresh because their list endpoints do not accept an updated-since filter; the OpenAPI parameters include list filters such as `limit`, `after`, `before`, `order`, `name`, and `include`, but no update-time filter ([OpenAPI spec](https://developers.openai.com/ads/openapi.json)).

Insights and conversions report streams are incremental on `readable_time` and `date`, respectively. They use 14-day slices, a default 32-day lookback, and an end date clamped to the current UTC-12 date to avoid requesting a future date in any account timezone ([insights API](https://developers.openai.com/ads/api-reference/insights), [reporting](https://developers.openai.com/ads/reporting)). Conversions requests pin `attribution_window_days: 30`, `view_through_attribution_window_days: 1`, and `attribution_time_basis: ad_event_time`, OpenAI's documented defaults. The default 32-day lookback covers the 30-day click window plus two processing days, so changing the attribution window requires revisiting the lookback default.

**Why this matters:** Adding an incremental cursor to an entity stream would not make the API return only changed records; report windows and lookback behavior must remain aligned with the vendor's date-based endpoints.

## 5. Endpoint-Specific Pagination Limits

List endpoints use `CursorPagination` with `limit` and `after` request parameters, and `has_more` and `last_id` response fields. The page size is 500 for list endpoints and 2,000 for insights, matching their OpenAPI limits ([OpenAPI spec](https://developers.openai.com/ads/openapi.json)). `/ad_account` and `/ad_account/spend_limit_windows` are unpaginated.

`POST /conversions/insights` has no cursor and rejects responses over 2,000 rows, so the connector requests up to 100 entities per 14-day slice (at most 1,400 rows, below the 2,000-row HTTP 413 limit). New connections keep one global cursor. Connections upgraded from 0.1.x keep their saved per-entity cursors and add one entry per entity group, because the manifest has no custom state migration. A group's state key is its full list of entity IDs, so `/campaigns`, `/ad_groups` and `/ads` are requested with `order: asc`: a new entity then joins the last group and only that group gets a new entry. An entity added under an older parent, or a removed entity, still shifts the groups after it, so that state keeps growing until the CDK switches to a global cursor above 10,000 entries. Clearing the three conversions streams once after upgrading gives them one global cursor. There is no custom migration because `components.py` would make the connector incompatible with the Connector Builder, and the declarative migrations cannot switch per-partition state to a global cursor. Records are the same either way ([insights API](https://developers.openai.com/ads/api-reference/insights)).

**Why this matters:** Do not add cursor pagination to the conversions endpoint or exceed the 2,000-row response limit; do not add `components.py` (for example a custom state migration), which breaks Connector Builder compatibility.

## 6. GSM Acceptance Tests and Mocked Unit Tests

Acceptance tests use a GSM-managed credential for one test ad account, whose insights are mostly empty. Unit tests continue to use `requests_mock` for API responses ([authentication](https://developers.openai.com/ads/api-reference/authentication); credential tracking: [issue 18389](https://github.com/airbytehq/airbyte-internal-issues/issues/18389)).

**Why this matters:** Keep live coverage scoped to the test account and use deterministic mocked responses for unit-test behavior.
