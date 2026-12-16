# Track PMS Migration Guide

## Upgrading to 5.0.0

Version 5.0.0 removes two duplicate streams and removes the `_links` field from `quotes`. Connections that don't sync `quotes`, `units_daily_pricing_parent`, or `units_types_daily_pricing_parent` aren't affected.

### Removed streams

The `units_daily_pricing_parent` and `units_types_daily_pricing_parent` streams were removed. Since version 4.4.0, they returned the same records and fields as `units` and `units_types`. `units_daily_pricing_v2` and `units_types_daily_pricing_v2` now read their parent records from `units` and `units_types`, and their output is unchanged.

If you sync either removed stream:

1. Enable `units` or `units_types` in your connection if you don't already sync it.
2. Point downstream queries, models, and dashboards at the `units` or `units_types` table instead. The columns are the same.
3. Remove the two streams from the connection. If the connection's schema change setting is **Propagate all field and stream changes**, Airbyte removes them before the next sync. With **Propagate field changes only** or **Approve all changes myself**, refresh the source schema and approve the removal in the connection's **Schema** tab; until you do, syncs report the two streams as incomplete. With **Stop future syncs**, the connection pauses until you review the change.
4. Optionally, drop the `units_daily_pricing_parent` and `units_types_daily_pricing_parent` tables from your destination. Airbyte no longer updates them.

### `quotes`

The `_links` field, which holds Track's API links for the record, was removed from `quotes`. After the upgrade, `quotes` records don't include `_links`. Update downstream queries that read the `_links` column, and remove the column if you no longer need it.

The connector computes `_airbyte_record_md5` after it removes `_links`, so the first sync after the upgrade changes the hash of every `quotes` record, even if the record didn't change. If you compare hashes between syncs, expect every `quotes` record to appear changed once, between the last 4.x sync and the first 5.0.0 sync.

## Upgrading to 4.0.0
Updates the units schema and removes `units.isOccupied` and `units.cleanStatusType`. These don't return results in our testing.

Please account for any downstream changes to `units` (e.g. remove database columns).

Readded `reservations.guestBreakdown` to make the reservation rates available; however this doesn't typically return results so no declared schema has been alotted for it.
Reservation rates  are also present in `reservations.quoteBreakdown` if `guestBreakdown` doesn't have any values.

Other updates include fixes to the stream API links in the connector docs and updating error filter criteria - reducing 429 error retries from 10 to 3, and specifing a 409 error method.
* The constant backoff strategy appears to be working (these seemed to be exponential in Airbyte versions < v1.5.1).
* The Track API errouneous 409 error is set to one retry, though 0 would be preferred (the Airbyte UI, as of v1.5.1, automatically removes the number of retries alltogether if 0). Might have to circle back on this one.

## Upgrading to 3.0.0

The redundant `_embedded` field has been removed from the following streams:
* `accounting_accounts`
* `accounting_bills`
* `accounting_charges`
* `accounting_deposits`
* `accounting_transactions`
This redundant information was also prone to contain unnecessary sensitive information, like SSNs.

Accounting_accounts added a query parameter `includeRestricted=1` to pull more comprehensive account information.

The duplicated `owners_statements_transactions_pii_redacted` was dropped - it had the same configuration as `owners_statements_transactions`.

The duplicated `folios_master_rules` was dropped - it had the same configuration as `folio_rules`.

The `owners_statements_transactions._embedded` column was tweaked to keep only `paymentType` and `reservation`; other known fields obtainable by joining to other streams.

Please update and resynchronize all data from the above streams from your connections.

## Upgrading to 2.0.0

Streams have been renamed to follow the established convention and have been normalized. Please update and resynchronize all data from your connections.

This change renamed the following streams:
- `folio_logs` -> `folios_logs`

## Upgrading to 1.0.0

Streams have been renamed to follow the established convention and have been normalized. Please update and resynchronize all data from your connections.

