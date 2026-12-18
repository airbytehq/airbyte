import MigrationGuide from '@site/static/_migration_guides_upgrade_guide.md';

# Webflow Migration Guide

## Upgrading to 1.0.0

:::danger Risk of permanent data loss
This upgrade needs a clear of all streams. Clearing a stream deletes its data in the destination, and the next sync reads only the items that are still in Webflow. Items that were deleted in Webflow don't come back. Copy the tables first if you need this data.
:::

Version 1.0.0 reads every collection from the [Webflow Data API v2](https://developers.webflow.com/data/docs/migrating-to-v2). Earlier versions use the v1 API, which Webflow [deprecated](https://developers.webflow.com/data/docs/webflow-v1-api-deprecation-notice) and no longer maintains.

### Who is affected

All connections that use the Webflow source.

### What changed

- **API token**: legacy v1 tokens don't work. You need a v2 site token with the **CMS: Read** permission.
- **Accept Version**: this option is removed. The connector ignores a value that you saved before.
- **System fields**: they have the names of the v2 API, as the table below shows.
- **Collection fields**: they are now inside the `fieldData` object. For example, `name` is now `fieldData.name`, and `post-body` is now `fieldData.post-body`. Destinations that write one column for each top-level field now write one object column, `fieldData`, instead of one column for each collection field.
- **Primary key**: each stream now has the primary key `id`.

| Before 1.0.0 | From 1.0.0 | Type from 1.0.0 |
| :--- | :--- | :--- |
| `_id` | `id` | String |
| `_archived` | `isArchived` | Boolean |
| `_draft` | `isDraft` | Boolean |
| `created-on` | `createdOn` | Timestamp |
| `updated-on` | `lastUpdated` | Timestamp |
| `published-on` | `lastPublished` | Timestamp |
| All collection fields, including `name` and `slug` | Inside `fieldData` | Object |
| `_cid`, `_locale`, `created-by`, `updated-by`, `published-by` | Removed, because the v2 API doesn't return them | |
| | `cmsLocaleId` (new) | String |

The stream names are the names of your collections, as before. Each stream contains the items of the primary locale of your site, including drafts and archived items.

### Upgrade steps

1. In Webflow, create a v2 site token with the **CMS: Read** permission. See [Create an API token](/integrations/sources/webflow#create-an-api-token). Only a site administrator can create a site token.
2. Copy the destination tables that contain data you want to keep.
3. Upgrade the Webflow source to version 1.0.0.
4. Open the source settings, replace **API token** with the new token, then save.
5. In each connection that uses the source, refresh the source schema and save.
6. Clear all streams of the connection.
7. If Airbyte disabled the connection, turn it back on.
8. Run a sync.
9. Update the queries, models and dashboards that read these tables to the new field names.

## Connector upgrade guide

<MigrationGuide />
