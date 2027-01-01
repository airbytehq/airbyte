# Google Analytics 4 (GA4) Migration Guide

## Upgrading to 2.0.0

This version update only affects the schema of GA4 connections that sync <b>more than one property</b>.

Version 2.0.0 prevents the duplication of stream names by renaming some property streams with a new stream name that includes the property ID.

<b>If you only are syncing from one property, no changes will occur when you upgrade to the new version. </b> The stream names will continue to appear as:

- "daily_active_users",
- "weekly_active_users"

If you are syncing more than one property, any property after the first will have the property ID appended to the stream name.

For example, if your property IDs are: `0001`, `0002`, `0003`, the streams related to properties `0002` and `0003` will have the property ID appended to the end of the stream name.

- "daily_active_users",
- "daily_active_users_property_0002",
- "daily_active_users_property_0003",
- "weekly_active_users",
- "weekly_active_users_property_0002"
- "weekly_active_users_property_0003"

If you are syncing more than one property ID, you will need to reset those streams to ensure syncing continues accurately.

In the future, if you add an additional property ID, all new streams will append the property ID to the stream name without affecting existing streams. A reset is not required if you add the consecutive property after upgrading to 2.0.0.

## Upgrading to 2.8.0

This change affects connections that sync more than one GA4 property while
using per-property streams (`single_stream_per_report` disabled).

Starting with version 2.8.0, report streams for the second and subsequent
property IDs use a different name. For example:

| Version | Stream name for a non-first property |
|---|---|
| 2.7.7 | `website_overview_property123456789` |
| 2.8.0 and later | `website_overviewProperty123456789` |

The first configured property keeps the base stream name, without a property
suffix. Connections syncing only one property are unaffected. This is a
separate naming change from the 2.0.0 change documented above.

### Impact

Airbyte identifies streams by their stream descriptors. It does not
automatically associate the old stream name with the new one during schema
refresh. Consequently, the old stream can be treated as removed and the new
stream as added.

The old destination table may stop receiving data. A newly enabled stream
may have no previous cursor state and can begin a new initial sync from the
configured `date_ranges_start_date`, or the connector's two-year default if
that setting is unset. Destination table names and downstream references
may therefore need to be updated.

### Preserving existing per-stream state

The report streams in per-property mode use a `DatetimeBasedCursor` when
configured with a supported date dimension. The current manifest supports
`date`, `yearWeek`, `yearMonth`, and `year` as cursor fields. For a `date`
cursor, the state value is an eight-digit date, for example
`{"date": "20250101"}`.

Compatible cursor values do not, by themselves, guarantee that state can be
safely reassigned to a renamed stream. Airbyte associates state with stream
descriptors, and editing connection state can break syncs or require a full
historical sync.

Do not manually copy or re-key connection state as a generic migration step.
If preserving existing cursor progress is important, contact the Airbyte team
before changing the state. Back up the complete connection state first, and
confirm the old-to-new stream descriptor mapping and destination-table
procedure for your specific Airbyte version and deployment. Make state edits
only under Airbyte-team guidance.

### Full-backfill alternative

If the connection state cannot be safely re-keyed, enable the newly
discovered streams and allow them to perform an initial sync from the
configured `date_ranges_start_date`, or the connector's two-year default if
that setting is unset. Write into their new destination tables.
Validate the new tables before redirecting downstream consumers. Keep the
old tables available until the migration is verified.
Account for the additional historical sync volume and destination cost.
