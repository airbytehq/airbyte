# Zendesk Chat Migration Guide

import MigrationGuide from '@site/static/_migration_guides_upgrade_guide.md';

## Upgrading to 3.0.0

:::danger Risk of permanent data loss
Turn off the `agent_timeline` stream in every connection that syncs it before you upgrade. If a sync runs on version 3.0.0 while the stream is still selected, the destination can replace its table with an empty one in overwrite modes. Airbyte can't read that history from Zendesk again.
:::

Version 3.0.0 removes the `agent_timeline` stream. No other stream changes.

### What changed

Zendesk is [ending access to its Incremental APIs for third-party integrations](https://support.zendesk.com/hc/en-us/articles/11275429993498) such as Airbyte between December 2, 2026 and January 19, 2027. The affected endpoints include the incremental agent timeline export (`/api/v2/chat/incremental/agent_timeline`) that the `agent_timeline` stream reads from, and Zendesk lists no alternative endpoint for it. Blocked requests return HTTP 403, so the stream can't sync after Zendesk applies the change to your account.

### Who is affected

Sources with at least one connection, including paused connections, that selects `agent_timeline`. Airbyte keeps such a source on version 2.x until you upgrade it. On Airbyte Cloud, every connection on that source is disabled after January 19, 2027 until the upgrade. On Airbyte Cloud, sources whose connections never select the stream are upgraded automatically and need no action. The other streams (`accounts`, `agents`, `bans`, `chats`, `departments`, `goals`, `roles`, `routing_settings`, `shortcuts`, `skills` and `triggers`) don't change.

### Upgrade steps

1. In every connection on the source that selects `agent_timeline`, including paused connections, turn the stream off in the stream selection and save. Do this before you upgrade.
2. Upgrade the Zendesk Chat source to version 3.0.0. See [Update the connector version](#update-the-connector-version) at the end of this page. On self-managed Airbyte, first update the connector definition to 3.0.0. See [Self-managed plans: update the local connector image](#self-managed-plans-update-the-local-connector-image).
3. Refresh the source schema for each connection and save, so the stream leaves the catalog.
4. If Airbyte disabled a connection on this source, turn it back on.
5. Keep syncing. No stream needs a clear or a re-sync, so the "Clear data from affected streams" section at the end of this page doesn't apply to this upgrade. The agent timeline data already synced stays in your destination table. Don't clear or delete that table unless you no longer need the history.

On self-managed Airbyte the upgrade is opt-in, but version 2.x can't sync `agent_timeline` after Zendesk blocks the export for your account.

### Update downstream queries

Models, dashboards and exports that read the `agent_timeline` table keep working on the data already synced, but the table stops receiving new rows. Point anything that needs ongoing agent timeline data at another source, such as Zendesk's own reporting.

## Upgrading to 2.0.0

:::danger Risk of permanent data loss
The `chats` fields `deleted`, `update_timestamp` and `engagements` are no longer available after this upgrade, and chats deleted in Zendesk are no longer returned. Chats that sync again arrive without these fields, so wherever a new row replaces the old one the stored values are lost. A full refresh sync that overwrites the table, a clear or a refresh removes the stored values for every chat and removes the rows of deleted chats. If you need these columns or rows, export them before upgrading and before the upgrade deadline of December 1, 2026, after which connections are upgraded automatically.
:::

Zendesk [stops serving its Incremental Exports API to third-party integrations](https://support.zendesk.com/hc/en-us/articles/11275429993498) such as Airbyte between December 2, 2026 and January 19, 2027. Version 2.0.0 moves the `chats` stream off that API: chats are now found with the [Search Chats](https://developer.zendesk.com/api-reference/live-chat/chat-api/chats/#search-chats) endpoint and fetched in full with the [List Chats](https://developer.zendesk.com/api-reference/live-chat/chat-api/chats/#list-chats) endpoint. Only the `chats` stream is affected.

What changed in the `chats` stream:

- The cursor field is now `timestamp` (when the chat started) instead of `update_timestamp`. Existing incremental state is migrated automatically, so the next sync continues from where the previous version stopped without skipping chats.
- The fields `deleted`, `update_timestamp` and `engagements` are no longer available from the new endpoints and are removed from the stream schema. `tags` on offline messages, always an empty list before, is now absent. The export also sent a few fields that were never part of the schema and are gone as well: `abandon_time`, `dropped`, `proactive`, `skills_fulfilled` and `skills_requested` on chats.
- Deleted chats are no longer reported. Previously a deleted chat arrived with `deleted` set to `true`; now the source no longer returns it. An incremental sync leaves its existing row in your destination as it is. A full refresh sync that overwrites the table, a clear or a refresh rebuilds the table without it, so the row of a deleted chat is removed.
- Chats updated after they first synced are still synced again, because the search covers every chat whose last update falls in the synced window. Every sync also starts its search one day before the end of the last search window in which earlier syncs found chats (a one-day lookback), so the chats updated during that day are sent again, which the previous version did not do. These repeats carry the same primary key. A connection in Incremental | Append + Deduped keeps one row per chat. A connection in Incremental | Append gets an additional row for each repeat, so counts and sums over its `chats` table grow: deduplicate on `id` in the queries and models that read such a table.

What to do after upgrading:

- If a connection syncs `chats` incrementally, Airbyte pauses it after the upgrade because its cursor field `update_timestamp` no longer exists in the source. Open the connection, refresh the source schema, accept the new cursor field `timestamp` and resume the connection. When Airbyte then asks whether to clear or refresh the `chats` stream, skip it: no clear is required, the migrated state continues the sync without re-reading from the start date, and a clear or refresh would remove the stored values of the three dropped fields and the rows of deleted chats.
- If a connection syncs `chats` in full refresh mode, it is not paused and needs no schema action, but its first sync after the upgrade writes `chats` without `deleted`, `update_timestamp` and `engagements` and, when it overwrites the table, without the rows of chats deleted in Zendesk. Export these columns and rows first if you need them. Refreshing the source schema is optional and only removes the three dropped fields from the catalog.
- If a connection does not sync `chats`, no action is required.
- Update any downstream query, model or dashboard that reads `chats.deleted`, `chats.update_timestamp` or `chats.engagements`.

## Upgrading to 1.0.0

The Live Chat API [changed its URL structure](https://developer.zendesk.com/api-reference/live-chat/introduction/) to use the Zendesk subdomain.
The `subdomain` field of the connector configuration is now required.
You can find your Zendesk subdomain by following instructions [here](https://support.zendesk.com/hc/en-us/articles/4409381383578-Where-can-I-find-my-Zendesk-subdomain).

## Connector upgrade guide

<MigrationGuide />
