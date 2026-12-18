> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

# source-stripe: Unique Behaviors

## 1. Event-Based Incremental Sync Has Two Variants via StateDelegatingStream

Most entity streams (customers, subscriptions, invoices, charges, refunds, transfers, etc.) use `StateDelegatingStream` with a 30-day `api_retention_period`. On the first sync (no state), the connector reads directly from the entity's own endpoint (for example, `/v1/customers`). Once state exists, event-based incremental streams can follow one of two implementations selected by `event_based_incremental_sync_mode`:

- `events`: Read `/v1/events`, filter by the relevant event types, then use `DpathFlattenFields` to unwrap `data.object` and emit the object embedded in the Stripe event payload.
- `hydrated_events`: Still read `/v1/events` to determine which records changed, but then reread each changed object from the stream's own resource endpoint before emitting it. Nested collection streams such as `invoice_line_items` reread the child collection for the changed parent object.

The event-based streams are entries of one `dynamic_streams` `ParametrizedComponentsResolver` (template `streams/customers`), not of `streams:`; each entry names its `stream` definition plus the `hydrated_path` and `hydrated_parent_stream` used in hydrated mode. In hydrated mode a component mapping renames that events parent to `<stream>_hydration_events` (also its key in `parent_state`): a parent named like its child makes the CDK's recursive parent-name walk never terminate. In hydrated mode, partitioning is still manifest-only: a `GroupingPartitionRouter` wraps the events `SubstreamPartitionRouter` with `deduplicate: true`. This deduplicates duplicate object IDs before hydration, so multiple events for the same object in one sync window trigger one hydration request per unique object. Dedup keeps the first-seen event, so another mapping sets the events parent's `step` to `P365D` (one request range whatever `slice_range` is; `min_datetime` starts the window at most 30 days back): Stripe lists events newest-first, so the newest event stamps `updated` and `is_deleted`. The `charges` hydrated parent pins its own `types[]` with `refund.updated`, `refund.failed` and `charge.refund.updated` and replaces a refund's `id` with its `charge`, so refund updates reread the parent charge.

Stripe's Events API only retains events for 30 days. If the connector's state falls behind by more than 30 days (e.g., after a long pause in syncing), it automatically reverts to a full refresh from the entity endpoint rather than trying to read events that no longer exist.

`customer_balance_transactions` does not use a StateDelegatingStream parent: it reads a created-date walk of `customers` (P7D slices) plus a `cbt_customer_events` events parent for `customer.updated` and `customer.deleted`. On cold state, a custom migration seeds the events cursor at sync time, so the customer walk starts from `start_date` without replaying historical events. For 7.0.3/7.0.4 state, the migration seeds from `parent_state.customers.updated`, capped to Stripe's 30-day event retention; when that value is the walk placeholder at `start_date`, the events cursor starts at sync time while the walk backfills. Rolling back to ≤ 7.0.3 while that walk mark is more than 30 days old makes 7.0.3 take the events path and silently end the backfill; reset the stream after such a rollback.

**Why this matters:** What looks like a simple entity read is actually multiple data paths depending on whether state exists, how old it is, and which event-based mode is selected. Adding a new entity stream now means deciding whether its hydrated incremental variant should reread a detail endpoint or a child collection endpoint, in addition to defining the direct-read retriever and the event filters. If the event type strings or hydrated endpoint path are wrong, incremental syncs will silently miss updates or reread the wrong records.

`accounts` is the one exception. For a Connect platform, Stripe files a connected account's `account.updated` and `account.external_account.*` events in that connected account's own event feed, so the platform's `/v1/events` never contains them and an events-based `incremental_stream` returned nothing. Since 7.1.0 `accounts` is a plain stream rather than a `StateDelegatingStream`: it reads `/v1/accounts` with `created[gte]`/`created[lte]` windows (`accounts_cursor`: 30-day steps from `accounts_start_date`, default 2010-01-01, which also bounds `persons`, read in parallel by `num_workers` through a single static partition so no state is emitted mid-walk, as `bank_accounts` does), which picks up new connected accounts but not changes to existing ones, and it has no `api_retention_period` because it doesn't depend on the 30-day events window. Standard accounts return no `created`, so their `updated` is the sync time (`now_utc()`), as in 7.0.x. `accounts` stays in the static `streams:` list, outside the `dynamic_streams` resolver, so `event_based_incremental_sync_mode` does not apply to it.

Creation events use a cursor one second earlier than their event timestamp so update events win same-second ties and the newer payload is retained.

## 2. Silent 403/400/404 Error Ignoring

The base error handler is configured to IGNORE (not fail) responses with HTTP status 403 (permission denied), 400 (bad request), and 404 (not found). When the Stripe API returns any of these errors for a specific resource or subresource, the connector silently skips that record and continues syncing. The `bank_accounts` full-refresh `customers` requester is the exception: it ignores only 403 and 404, and fails the sync on 400 so a malformed request can't silently drop a created-date slice. Both handlers share the `ignore_403_filter` and `ignore_404_filter` definitions.

`customer_balance_transactions` is the exception: its two parents and its child IGNORE only 404, so a 400 or 403 fails the sync instead of letting the parent state skip customers.

The hydrated retrievers are the exception: they override the error handler to ignore only 404 (the object was deleted between the event and the reread), so 400 and 403 on a reread surface instead of being swallowed.

**Why this matters:** If an API key loses access to a specific Stripe resource (e.g., Issuing endpoints require special permissions), those records will silently disappear from incremental syncs without any error or warning in the sync logs. A user may not notice they are missing data until they check record counts against the Stripe dashboard.

## 3. Hydrated Mode Exists to Compensate for Events API Payload Limits

As of April 2024, the Stripe API does not support retrieving [expandable fields](https://docs.stripe.com/api/expanding_objects) from the Events API. That limitation is exactly why the connector now exposes both `events` and `hydrated_events` modes.

**Why this matters:** In `events` mode, incremental syncs still emit the non-expanded object snapshot from the event payload, so fields that require expansion may be missing or reduced to IDs. In `hydrated_events` mode, the connector uses the event only as the change signal and fetches the emitted record from the object endpoint instead, carrying the `expand[]` parameters declared for that stream's hydrated request. Those hydrated `expand[]` values are declared separately from the list ones, without the `data.` prefix, because expansion paths on a retrieve are bare while list requests prefix them with the `data` property. This is the core functional difference between the new hydrated stream and the original event stream.

## 4. Populating Data for Sandbox Accounts

Using `Stripe Sandbox Account` test credentials, connect to https://dashboard.stripe.com/ and toggle "Test mode". New records can be added here, but modifying or deleting existing records may cause CAT failures. To create payments, use [Stripe's test credit cards](https://docs.stripe.com/testing#cards) in test mode.

**Why this matters:** CAT tests depend on specific record states in the sandbox. Modifying or deleting records that tests rely on will break assertions. Only add new records when populating test data.

## 5. API Version-Dependent Data Discrepancies in Events

The data returned in event payloads depends on the Stripe API version the object was created with, not the version used to read the event. For example, `charge.refunds` may appear in events even though it is an [expandable field](https://docs.stripe.com/api/expanding_objects) that should not be present — this happens because the sandbox uses API version `2020-08-27`, and the `charge.refunds` field was only [removed in the 2022-11-15 upgrade](https://docs.stripe.com/upgrades#2022-11-15). See [Stripe API versioning](https://docs.stripe.com/api/versioning) for how versions are managed.

**Why this matters:** When debugging unexpected fields appearing (or missing) in event payloads, the root cause may be the API version the data was originally created with, not the connector's behavior. This is especially confusing in sandbox environments where the API version may be much older than production.

## Incremental Stream Considerations

The Stripe API supports `created` parameter filtering (e.g., `created[gte]`) on most list endpoints. However, Stripe does NOT support `updated_at` filtering. Since most Stripe resources are mutable (customers, subscriptions, invoices, etc.), `created`-only filtering is insufficient for true incremental sync. The `events` stream is an exception — events are immutable point-in-time records where `created[gte]` is semantically correct. Most streams therefore use the Events API for incremental syncs; `accounts` is the exception and syncs incrementally on `created` (see above).

| Stream | Volume Tier | Relationship | Cursor Field | API Incremental Support | Current Status | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| accounts | small | top-level parent | updated (set from created; sync time for standard accounts) | created_at_only | incremental | Connected accounts list; reads /v1/accounts by created window, not events (account.updated is scoped to the connected account); full refresh reads parallel 30-day windows from 2010 |
| application_fees | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| application_fees_refunds | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| authorizations | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| balance_transactions | xlarge | top-level parent | none | created_at_only | deferred_no_api_support | Effectively immutable; `created[gte]` filter available |
| bank_accounts | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| cardholders | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| cards | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| charges | large | top-level parent | none | created_at_only | deferred_no_api_support | Mutable (refunds, disputes modify); `created` only |
| checkout_sessions | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| coupons | small | top-level parent | none | created_at_only | deferred_no_api_support | Config-style; `created` only |
| credit_notes | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| customers | large | top-level parent | none | created_at_only | deferred_no_api_support | Mutable; `created` only. No `updated` filter. |
| disputes | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| early_fraud_warnings | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| events | xlarge | top-level parent | none | created_at_only | deferred_no_api_support | Immutable point-in-time records; `created[gte]` is sufficient. Candidate for incremental in a future PR. |
| external_account_bank_accounts | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| external_account_cards | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| file_links | small | top-level parent | none | created_at_only | deferred_no_api_support | `created` only |
| files | small | top-level parent | none | created_at_only | deferred_no_api_support | `created` only |
| invoice_items | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| invoice_line_items | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| invoices | large | top-level parent | none | created_at_only | deferred_no_api_support | Mutable (payments, voids); `created` only |
| payment_intents | large | top-level parent | none | created_at_only | deferred_no_api_support | Mutable (confirmations); `created` only |
| payment_methods | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| payouts | medium | top-level parent | none | created_at_only | deferred_no_api_support | Mostly immutable; `created[gte]` filter available |
| persons | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| plans | small | top-level parent | none | created_at_only | deferred_no_api_support | Config-style; `created` only |
| prices | small | top-level parent | none | created_at_only | deferred_no_api_support | Config-style; `created` only |
| products | small | top-level parent | none | created_at_only | deferred_no_api_support | Mutable; `created` only |
| promotion_codes | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| refunds | medium | top-level parent | none | created_at_only | deferred_no_api_support | Effectively immutable once created; `created` filter available |
| reviews | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| setup_intents | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| shipping_rates | small | top-level parent | none | created_at_only | deferred_no_api_support | Config-style; `created` only |
| subscription_items | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| subscription_schedule | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| subscriptions | large | top-level parent | none | created_at_only | deferred_no_api_support | Mutable (status changes); `created` only |
| top_ups | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| transactions | medium | top-level parent | none | created_at_only | deferred_no_api_support | |
| transfers | medium | top-level parent | none | created_at_only | deferred_no_api_support | Effectively immutable; `created[gte]` filter available |
| checkout_sessions_line_items | medium | child | checkout_session_updated | checkout_session_updated | incremental | |
| customer_balance_transactions | medium | child | created | created | incremental | |
| payout_balance_transactions | medium | child | updated | updated | incremental | |
| setup_attempts | medium | child | created | created | incremental | |
| transfer_reversals | medium | child | created | created | incremental | |
| usage_records | medium | child | none | created_at_only | deferred_child | |

### Future incremental stream candidates

- **No API date filter (0 streams):** none. `accounts` was listed here by mistake: `GET /v1/accounts` accepts a `created` filter, and since 7.1.0 the stream syncs incrementally on it and reads full refreshes in 30-day windows.
- **Created-at only (40 streams):** `application_fees`, `application_fees_refunds`, `authorizations`, `balance_transactions`, `bank_accounts`, `cardholders`, `cards`, `charges`, `checkout_sessions`, `coupons`, `credit_notes`, `customers`, `disputes`, `early_fraud_warnings`, `events`, `external_account_bank_accounts`, `external_account_cards`, `file_links`, `files`, `invoice_items`, `invoice_line_items`, `invoices`, `payment_intents`, `payment_methods`, `payouts`, `persons`, `plans`, `prices`, `products`, `promotion_codes`, `refunds`, `reviews`, `setup_intents`, `shipping_rates`, `subscription_items`, `subscription_schedule`, `subscriptions`, `top_ups`, `transactions`, `transfers` — these endpoints support `created` filtering but the resources are mutable, making `created_at`-only filtering insufficient for true incremental sync.
- **Child streams (1 streams):** `usage_records` — partitioned via `SubstreamPartitionRouter`. A follow-up session should evaluate incremental support.
