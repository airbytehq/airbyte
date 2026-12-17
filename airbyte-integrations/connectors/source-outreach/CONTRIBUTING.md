# Contributing to source-outreach

For general guidance on contributing to Airbyte connectors, see the
[Connector Development documentation](https://docs.airbyte.com/connector-development/).

## Unique behaviors

### Pagination and page sizes

Every stream except `custom_field_types` follows the full URL in `links.next` until it is absent
([Pagination](https://developers.outreach.io/api/common-patterns/)). Every stream sends `sort=updatedAt` except
`events`, `duties`, `sequence_templates`, `audit_logs`, `recipients`, `compliance_requests`, `custom_field_types`,
`prospect_notes` and `account_notes`; see [Incremental sync](#incremental-sync).

- **Page size is 1000, the API maximum.** `page[size]=1001` returns `400 pageParameter.sizeInvalid`
  ("must be a number between 1 and 1000, inclusive").
- **`mailings` uses 100.** A page of 1000 returned 502 on large HTML bodies
  ([#54654](https://github.com/airbytehq/airbyte/pull/54654)).
- **`call_dispositions` and `call_purposes` are not paginated.** `/callDispositions` and `/callPurposes` ignore
  `page[size]`, return every row and send no `next` link. The paginator stays on them and stops after the first page.
- **The `page[after]` cursor is a keyset cursor.** Decoded, it holds the sort field and the last sort values
  (`{"sp":"updatedAt","sv":[...]}`), so paging continues from the last row read. A record that is updated during the
  read moves later in the sort order and is not skipped.

### Incremental sync

- Every stream is incremental on `updatedAt` and filters with `filter[updatedAt][gte]`, except `events`, `duties`, `sequence_templates`, the three below and the streams in
  [Custom field types](#custom-field-types) and [Notes](#notes). The
  filter includes the cursor value, so the last record of the previous sync is read again.
- `audit_logs` is incremental on `timestamp`, with `sort=timestamp` and `filter[timestamp][gte]`. `/auditLogs`
  rejects `sort=updatedAt` with `400 sort_parameter.unsupported_attribute`, and its records have no `updatedAt`.
  Its `id` is a UUID string, not an integer. Outreach keeps audit-log events for about 90 days, so the first sync
  returns at most that much regardless of `start_date`.
- `recipients` and `compliance_requests` are full refresh and send no sort or filter. Both endpoints return
  `400 filterParameter.unfilterableAttribute` for `filter[updatedAt]` and `400 sortParameter.unsortableAttribute` for
  `sort=updatedAt`, although the records carry `updatedAt`.
- `compliance_requests.pii` is kept on purpose as a nullable free-form object and is documented in the user docs.
  Removing it after release is a breaking schema change. `Recipient` requests return `pii: null`.
- State is saved as `%Y-%m-%dT%H:%M:%S.%_msZ`. `/callDispositions` and `/callPurposes` return `updatedAt` without
  milliseconds (`2021-07-08T18:39:55Z`), so each cursor lists both formats in `cursor_datetime_formats`. Without the
  second format the value fails to parse and the state stays at `start_date`.
- `is_data_feed: true` is set on every incremental stream: a record older than the saved cursor is dropped and stops the read.

### Activity and organization streams

| Stream | Required OAuth scope |
| :----- | :----- |
| events | `events.read` |
| teams | `teams.read` |
| roles | `roles.read` |
| profiles | `profiles.read` |
| duties | `duties.read` |
| rulesets | `rulesets.read` |
| favorites | `favorites.read` |
| mail_aliases | `mailAliases.read` |

Existing tokens without these scopes hit the shared 403 `config_error` filter.
Re-authenticate with the required scopes or deselect the affected streams.

- `events` is incremental on `createdAt`, with `sort=createdAt` and `filter[createdAt][gte]`.
  Events are immutable, and `createdAt` is the read-only insertion time. `eventAt` is the writable occurrence time;
  using it as the cursor could miss an event recorded after the last sync but occurring before the saved state.
  `/events` has no `updatedAt`; filtering on it returns 400 `filterParameter.unknownFilter`.
- `duties` is full refresh because it has no timestamps. It sends neither a cursor filter nor
  a sort: `sort=updatedAt` returns 400 `sortParameter.unknownAttribute`.
- `sequence_templates` is full refresh only: the live request with `filter[updatedAt][gte]=2000-01-01T00:00:00.000Z`,
  `newFilterSyntax=true`, `sort=updatedAt` and `page[size]=1000` returns HTTP 400 with
  `filterParameter.unfilterableAttribute` ("Filtering is not supported for attribute 'updatedAt'.") and
  `sortParameter.unsortableAttribute` ("Sort is not supported for attribute 'updatedAt'."). It sends neither the cursor filter nor the sort.

### Content and pipeline OAuth scopes

The OAuth application needs these read scopes for the new streams:

| Stream | Required scope |
| :----- | :------------- |
| `sequence_templates` | `sequenceTemplates.read` |
| `content_categories` | `contentCategories.read` |
| `content_category_memberships` | `contentCategoryMemberships.read` |
| `content_category_ownerships` | `contentCategoryOwnerships.read` |
| `opportunity_stages` | `opportunityStages.read` |
| `opportunity_prospect_roles` | `opportunityProspectRoles.read` |
| `task_priorities` | `taskPriorities.read` |

### OAuth scopes

`email_addresses`, `phone_numbers`, `recipients`, `compliance_requests` and `audit_logs` need the
`emailAddresses.read`, `phoneNumbers.read`, `recipients.read`, `complianceRequests.read` and `auditLogs.read` scopes.
A token issued before these streams existed lacks them, and selecting one of the streams fails with the 403 below
until the user re-authenticates. `/auditLogs` also needs an Outreach admin user.

### Custom field types

`custom_field_types` reads `GET /types`
([Custom field types](https://developers.outreach.io/api/reference/type)). The response is not a list of JSON:API
resources: it has one entry per object type that has admin-defined custom fields (`Account`, `Opportunity`,
`OpportunityLineItem`, `OpportunityProspectRole`, `Product`, `Prospect`, `Purchase`), with the settings of each
`customN` field under `meta.validations`. The stream lifts `meta` to the top level, so each record is
`{"type": ..., "validations": {"custom1": {...}, ...}}` with `type` as the primary key.

- The endpoint needs no extra OAuth scope, takes no paging or filter parameters and returns every entry in one response.
- `definition` is a list of options for `inclusion` and `multi_inclusion`, a currency code such as `"USD"` for
  `currency`, and `null` for the other validation types.
- An object type with no configured custom fields is left out. The test account also returns `Product` with
  Outreach's built-in picklists (`product_family`, `unit_of_measure`, `classification`).
- The test account has text, picklist, date and currency fields on `Prospect`, `Account` and `Opportunity`, set up under
  Admin > Records > (object) > Fields configuration.

### Notes

`prospect_notes` reads `GET /prospectNotes` and `account_notes` reads `GET /accountNotes`. They need the
`prospectNotes.read` and `accountNotes.read` scopes; a token without them gets 403 `forbidden` with the detail
`missing scope "prospectNotes.read"`, which the shared 403 filter turns into a `config_error`.

- Both are full refresh. The records have `createdAt` but no `updatedAt`, while `message`, `noteType` and `pinned` can
  be edited, so a `createdAt` cursor would miss edits. On a live request `sort=updatedAt` returns 400
  `sort_parameter.unsupported_attribute` and `filter[updatedAt]` returns 400 `filter_parameter.unknown_filter`, so the
  streams send neither. They page with `page[size]=1000` and `links.next` like the other streams.
- `opportunityAssociationRule` is write-only in the OpenAPI spec and is not in the schemas.
- Live responses carry an `opportunity` relationship that the OpenAPI note relationships omit. Both schemas declare it;
  it is absent from a record when the note has no opportunity.
- The CI token (`SECRET_SOURCE-OUTREACH_CREDS`) holds both notes scopes since 2026-11-17. The test account has one
  prospect note and one account note ("Airbyte test account note" on account 1), and both streams are in
  `integration_tests/configured_catalog.json`.

### Error handling

Outreach returns errors as `{"errors": [{"id", "title", "detail"}]}`
([Errors](https://developers.outreach.io/api/common-patterns/)).

| Status | Action | Source |
| :----- | :----- | :----- |
| 401 | Refresh the access token, then retry | Expired access token. Manifest filter |
| 403 | Fail as a configuration error. The message quotes `errors[0].detail`, which names the missing OAuth scope | `unauthorizedOauthScope`, seen on a live request with a token that lacks the scope. Manifest filter |
| 404 | Fail as a system error | `resourceNotFound`. No list endpoint documents a benign 404. CDK default |
| 422 | Fail as a system error | CDK default for an unmapped status |
| 429 | Wait until the time in `Retry-After`, then retry | `rateLimitExceeded`, [Rate limiting](https://developers.outreach.io/api/getting-started/#rate-limiting). CDK default action, manifest backoff |
| 503 | Retry with exponential backoff | `scheduledServerMaintenance`, [Maintenance](https://developers.outreach.io/api/getting-started/). CDK default action, manifest backoff |

The backoff strategies run in order:

1. `WaitUntilTimeFromHeader` on `Retry-After`. The docs make `Retry-After` an alias of `X-RateLimit-Reset`, which is a
   Unix epoch on live 200 and 400 responses; no live 429 has been captured. The strategy has no `min_wait`: with one set, it would return that value whenever the header is missing and
   the exponential strategy would never run.
2. `ExponentialBackoffStrategy` for everything else. A maintenance 503 sends an ISO-8601 `Retry-After`, which the
   first strategy cannot read, so it lands here.

### Rate limits and concurrency

- Outreach allows 10,000 requests per hour per user and sends `X-RateLimit-Remaining` and `X-RateLimit-Reset` (a Unix
  epoch) on every response ([Rate limiting](https://developers.outreach.io/api/getting-started/#rate-limiting)). Other
  apps authorized by the same user share the quota.
- The `api_budget` uses a `FixedWindowCallRatePolicy` of 10,000 calls and reads both headers. Each response moves the
  window's end to `X-RateLimit-Reset` and lowers the local count to `X-RateLimit-Remaining`, so when Outreach reports no
  calls left (a 429, or `X-RateLimit-Remaining: 0`), every worker waits until Outreach resets the quota and no longer.
- A `MovingWindowCallRatePolicy` was tried first. It ignores the reset time and, once told the quota is used up, holds
  every request for a full hour, even when Outreach resets in seconds.
- The CDK starts the fixed window ten days long until the first response sets its end, and it parses the reset header
  with `int()`. Both rely on Outreach sending an integer `X-RateLimit-Reset`, which it does on every live response
  seen so far.
- `maxSecondsBetweenMessages` is 7200, above the longest wait for a reset (one hour).
- `num_workers` (default 3, 2 to 10) sets how many streams are read at the same time. All workers share the budget.

### Schemas

- The API returns [JSON:API](https://jsonapi.org/) resources. The connector merges `attributes` into the record, keeps
  the top-level `id`, and replaces each relationship with the list of related ids.
- Field types come from the [OpenAPI spec](https://api.outreach.io/api/v2/schema/openapi.json). Fields the API returns
  but the spec does not list are typed from live values.

## Testing

- `unit_tests/mock_server/` has one test file per stream plus `test_error_handling.py` and `test_spec.py`. They need
  no Outreach account. Run them from `unit_tests/` with `poetry run pytest mock_server/ -vv`.
- The acceptance tests read the CI secret `SECRET_SOURCE-OUTREACH_CREDS`. Outreach issues a new refresh token with
  every access token and a refresh token stays active for 14 days
  ([Token availability](https://developers.outreach.io/api/getting-started/)). A local run that refreshes the token
  receives a refresh token the stored secret does not have, so prefer CI for credentialed runs.
- `mail_aliases` has no records in the test account; mock-server tests cover its reads.
- `snippets` and `templates` are listed in `empty_streams` although the test account has records for both. Their
  schemas type `tags` (and, on `templates`, `toRecipients`, `ccRecipients` and `bccRecipients`) as strings, but the API
  returns arrays of strings, so the records fail schema validation. Retyping a top-level field is a breaking change and
  needs its own major version.
