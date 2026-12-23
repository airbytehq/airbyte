import MigrationGuide from '@site/static/_migration_guides_upgrade_guide.md';

# Productboard Migration Guide

## Upgrading to 1.0.0

:::danger Risk of permanent data loss
Version 1.0.0 doesn't have the eight removed streams, and the API v1 endpoints that they used are gone, so you can't sync these tables again. If a removed stream is still turned on when a sync runs on version 1.0.0, or if you clear it, its destination table can become empty. A clear also removes the history that earlier syncs kept in Append modes. Before you upgrade, back up the tables that you want to keep, and turn off the removed streams in every connection that uses this source.
:::

Productboard retired API v1 on July 8, 2026. All streams fail on versions earlier than 1.0.0. Version 1.0.0 reads [Productboard API v2](https://developer.productboard.com/reference/introduction), which returns records in a different shape.

### Removed streams

| Removed stream | Where to find the data in version 1.0.0 |
|----------------|-----------------------------------------|
| `company-custom-fields` | Values: `fields` of `companies`, with the field ID as the key. The connector doesn't read the field definitions. |
| `custom-fields` | The connector doesn't read the field definitions. |
| `custom-fields-values` | `fields` of the entity record, with the field ID as the key. |
| `feature-release-assignments` | `relationships` of `features`, `subfeatures` and `releases`. |
| `feature-statuses` | The status of each record: `fields.status`. The connector doesn't read the full list of statuses. |
| `feedback-form-configurations` | Not available. Productboard removed it from the API. |
| `links` | `relationships` of `notes`, where `type` is `link`. |
| `tags` | The tags of each record: `fields.tags`. The connector doesn't read the full list of tags. |

### Changed streams

All nine remaining streams change: `companies`, `components`, `features`, `notes`, `objectives`, `products`, `release-groups`, `releases` and `users`. The primary key is still `id`. `createdAt`, `updatedAt` and `links` stay at the top level of the record, and `type` is now on every record. Other fields move:

| Field before 1.0.0 | Field in 1.0.0 |
|--------------------|----------------|
| `name`, `description`, `archived`, `owner`, `status`, `timeframe` | The same name under `fields` |
| `companies`: `domain` | `fields.domain` |
| `companies`: `sourceOrigin`, `sourceRecordId` | `metadata.source.system`, `metadata.source.recordId` |
| `components`, `features`: `parent` | `relationships.data`, where `type` is `parent` |
| `notes`: `title` | `fields.name` |
| `notes`: `content` | `fields.content`. For a conversation, the value is the list of its messages. |
| `notes`: `source` | `fields.source` |
| `notes`: `tags` | `fields.tags`. Each tag is now an object with a `name`, not a string. |
| `notes`: `createdBy` | `fields.creator`, without `name` |
| `notes`: `owner` | `fields.owner`, without `name` |
| `notes`: `displayUrl` | `links.html` |
| `notes`: `state` | `fields.archived` and `fields.processed` |
| `notes`: `company`, `user` | `relationships.data`, where `type` is `customer`. A note has one customer, a user or a company. To get the company of a user, read the `parent` relationship in `users`. |
| `notes`: `features` | `relationships.data`, where `type` is `link`. `importance` isn't available. |
| `notes`: `externalDisplayUrl` | `fields.source.url` |
| `notes`: `followers` | Not available |
| `releases`: `releaseGroup` | `relationships.data`, where `type` is `parent` |
| `releases`: `state` | `fields.status` |
| `users`: `companyId` | `relationships.data`, where `type` is `parent` |

These changes also affect your queries:

- **Subfeatures have their own stream.** `features` no longer returns subfeatures. Turn on the new `subfeatures` stream to sync them.
- **Relationships can be incomplete.** Each record holds only the first page of its relationships. When `relationships.links.next` isn't empty, Productboard has more relationships that the connector doesn't read.
- **Custom fields aren't in the stream schema.** Their values are under `fields`, with the field ID as the key. A destination that keeps only the declared fields doesn't write them.
- **Email addresses and names can be hidden.** Productboard returns `[redacted]` when the access token doesn't have the `members:pii:read` or `users:pii:read` scope.

### Migration steps

1. Back up the destination tables that you want to keep.
2. In every connection that uses this source, turn off the eight removed streams and save the connection.
3. Upgrade the source to version 1.0.0.
4. In each connection, open the **Schema** tab and select **Refresh source schema**.
5. To sync subfeatures, turn on the `subfeatures` stream.
6. Save the connection, and clear the streams that are turned on.
7. Run a sync. The `notes` stream syncs again from your start date.
8. Update the queries, models and dashboards that read the changed fields.

## Connector upgrade guide

<MigrationGuide />
