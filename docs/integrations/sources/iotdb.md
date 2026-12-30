# Apache IoTDB

<HideInUI>

This page contains the setup guide and reference information for the [Apache IoTDB](https://docs.airbyte.com/integrations/sources/iotdb) source connector.

</HideInUI>

The Apache IoTDB source connector reads data from [Apache IoTDB](https://iotdb.apache.org/) 2.0.x Table-model databases. It uses the official `apache-iotdb` Python client and the native RPC protocol. It discovers one Airbyte stream for each table in the configured database and reads the table's `TIME`, `TAG`, `ATTRIBUTE`, and `FIELD` columns.

## Prerequisites

- An Apache IoTDB 2.0.x database that contains Table-model tables.
- A reachable IoTDB DataNode native RPC endpoint, usually on port `6667`.
- An IoTDB user with permission to run `SHOW TABLES`, `DESC`, and `SELECT` on the configured database and tables.
- If TLS is enabled, certificate files that are readable by the Airbyte connector process.
- The connector configuration requires `node_urls`, `database`, `username`, and `password`.

## Setup guide

### Set up Apache IoTDB

1. Create a database and one or more Table-model tables. For example:

   ```sql
   CREATE DATABASE factory;

   CREATE TABLE factory.sensor_reading (
     device_id STRING TAG,
     temperature DOUBLE FIELD,
     received_at TIMESTAMP FIELD
   );
   ```

2. Ensure the Airbyte user can read the tables. A read-only account with access to the configured database is sufficient.
3. Make sure the DataNode's native RPC port is reachable from the machine running Airbyte.

### Set up the Apache IoTDB connector in Airbyte

1. Open Airbyte and click **Sources** > **+ New source**.
2. Select **Apache IoTDB** from the source list and enter a name for the connection.
3. Enter the DataNode endpoint or endpoints in `host:port` form.
4. Enter the database name and the username and password for the IoTDB user.
5. Optionally provide a list of tables to include. If the list is empty, every table in the database is discovered.
6. Adjust **Fetch Size** if needed. The default is `5000` rows per query.
7. If the endpoint requires TLS, enable **Use SSL/TLS** and provide the relevant certificate paths.
8. Leave **Timestamp Precision** as `auto`, or set it to the server's precision (`ms`, `us`, or `ns`) when automatic detection is unavailable.
9. Click **Set up source**.

## Connector settings

| Input                     | Type             | Required | Default    | Description                                              |
| ------------------------- | ---------------- | -------- | ---------- | -------------------------------------------------------- |
| `node_urls`               | array of strings | Yes      |            | IoTDB DataNode endpoints in `host:port` form.            |
| `database`                | string           | Yes      |            | Table-model database containing the tables to sync.      |
| `username`                | string           | Yes      |            | Username with read access to the database.               |
| `password`                | string           | Yes      |            | Password for the IoTDB user.                             |
| `tables`                  | array of strings | No       | All tables | Optional table allow list.                               |
| `fetch_size`              | integer          | No       | `5000`     | Maximum number of rows per query.                        |
| `use_ssl`                 | boolean          | No       | `false`    | Use TLS for the native RPC connection.                   |
| `ca_certificate_path`     | string           | No       |            | Path to a CA certificate that verifies the server.       |
| `client_certificate_path` | string           | No       |            | Path to a client certificate for mutual TLS.             |
| `client_key_path`         | string           | No       |            | Path to the client private key for mutual TLS.           |
| `timestamp_precision`     | string           | No       | `auto`     | Server timestamp precision: `auto`, `ms`, `us`, or `ns`. |
| `connection_timeout_ms`   | integer          | No       |            | Optional connection timeout in milliseconds.             |

### Connection test

The connector opens a native session, verifies that the configured database and table allow list can be read, and determines the server's timestamp precision. No tables are modified.

## Supported sync modes

The Apache IoTDB source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

- [Full Refresh - Overwrite](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-overwrite)
- [Full Refresh - Append](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-append)
- [Incremental - Append](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/incremental-append)

Each stream has a source-defined cursor: the table's `TIME` column. The source-defined primary key is the `TIME` column followed by every `TAG` column, in table order.

## Supported Streams

The connector discovers one stream per table in the configured database. The stream name is the table name. Discovery uses `SHOW TABLES` and `DESC`.

Each record contains the table's `TIME` column and all `TAG`, `ATTRIBUTE`, and `FIELD` columns. The `TIME` column and `TIMESTAMP` fields are emitted as RFC 3339 timestamps with a time zone. `DATE` fields are emitted as dates. `BLOB` fields are emitted as Base64-encoded strings.

Incremental syncs read rows in the table's primary-key order (`TIME`, then every `TAG`) and resume after the last synced primary-key value. Complete a full refresh to re-read historical rows whose primary-key values are at or before the saved incremental position.

## Performance considerations

The connector reads each table with `ORDER BY` on its primary-key columns and a `LIMIT`. Increase **Fetch Size** for fewer queries on wide or large tables; decrease it when memory is constrained. The connector uses one native session per stream read and closes it when the read finishes.

## Data type map

| Apache IoTDB type                         | Airbyte type                                                                  |
| ----------------------------------------- | ----------------------------------------------------------------------------- |
| `BOOLEAN`                                 | `boolean`                                                                     |
| `INT32`                                   | `integer`                                                                     |
| `INT64`                                   | `integer`                                                                     |
| `FLOAT`                                   | `number`                                                                      |
| `DOUBLE`                                  | `number`                                                                      |
| `TEXT`                                    | `string`                                                                      |
| `STRING`                                  | `string`                                                                      |
| `TIMESTAMP` (including the `TIME` column) | `string` with `format: date-time` and `airbyte_type: timestamp_with_timezone` |
| `DATE`                                    | `string` with `format: date`                                                  |
| `BLOB`                                    | `string` (Base64-encoded)                                                     |

All columns except the `TIME` column may contain `NULL` values. Columns in the table's primary key are still reported in the stream's `source_defined_primary_key`.

## Limitations & Troubleshooting

### Incremental reads

Incremental state contains the last row's `TIME` value and `TAG` values. A row is read by an incremental sync only when its primary-key value is greater than the saved value. Rows added later with an older timestamp or lower tag values are not picked up by incremental syncs; use a full refresh to read them.

`TAG` columns can contain `NULL`. For rows with the same `TIME`, `NULL` tag values sort after non-`NULL` values and are included in the saved state, so an incremental sync resumes after the last row without replaying it.

### Errors

| Error                                                      | Cause                                                                                      | Fix                                                                                                    |
| ---------------------------------------------------------- | ------------------------------------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------ |
| `Unable to connect to Apache IoTDB`                        | The endpoint is unreachable, the credentials are wrong, or the database does not exist.    | Check `node_urls`, the user credentials, the database name, and network access to the native RPC port. |
| `Unable to determine the IoTDB server timestamp precision` | `SHOW VARIABLES` and `SHOW CURRENT_TIMESTAMP` are both unavailable.                        | Set `timestamp_precision` to `ms`, `us`, or `ns`.                                                      |
| `Table(s) ... were not found`                              | A configured table name is not present in the database.                                    | Correct the table name or remove it from the table allow list.                                         |
| `Unsupported IoTDB data type`                              | The table contains a datatype or column category not recognized by this connector version. | Remove the table from the source or use a supported schema.                                            |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                               |
| ------- | ---------- | -------------------------------------------------------- | ----------------------------------------------------- |
| 0.1.0   | 2026-12-29 | [94652](https://github.com/airbytehq/airbyte/pull/94652) | Initial release of the Apache IoTDB source connector. |

</details>
