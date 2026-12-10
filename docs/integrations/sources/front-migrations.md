import MigrationGuide from '@site/static/_migration_guides_upgrade_guide.md';

# Front Migration Guide

## Upgrading to 1.0.0

Version 1.0.0 sends the incremental cursor and the **Start date** to the Front API for two streams: `events` filters on the event's emission time (`q[after]`) and `contacts` on the contact's last update (`q[updated_after]`). Before 1.0.0 the connector sent neither, so every sync read and emitted every record (an Incremental | Append sync appended the whole history again) and the start date had no effect.

### What changed

| Sync | `events` and `contacts` before 1.0.0 | `events` and `contacts` from 1.0.0 |
| :--- | :--- | :--- |
| Incremental, with a saved state | Every record, on every sync | Records from the saved state minus one day, never before the start date |
| Without a state: new connection, clear, refresh, every Full Refresh sync | Every record | Records from the start date |

The other streams, the schemas, the primary keys and the state format don't change.

### Who is affected

Connections that sync `events` or `contacts` with a start date later than their oldest Front data. After the upgrade, a sync without a state no longer reads events emitted, or contacts last updated, before the start date. For `contacts`, that is every contact nobody has edited since the start date, however old the contact is.

- A Full Refresh | Overwrite or Overwrite + Deduped sync, a **Clear data** and a **Refresh and remove records** remove the older rows from the destination.
- A Full Refresh | Append sync, a **Refresh and retain records** or a new connection no longer reads them. Rows already in the destination stay.

Incremental syncs that already have a state keep every row they have written. Front can give an event an emission time earlier than when it was created, for example for imported messages. An incremental sync no longer reads such an event when its emission time is more than one day before the saved state; a refresh of `events` reads it.

To read older records later, set an earlier start date. Full Refresh syncs read them on the next sync. For an incremental stream, refresh the stream.

### What to do

1. Check the **Start date** of each Front source that syncs `events` or `contacts`.
2. To keep the output of earlier versions, set the start date before your Front account was created, then upgrade. Before 1.0.0 the start date has no effect, so you can change it now.

No schema refresh or data clear is needed.

## Connector upgrade guide

<MigrationGuide />
