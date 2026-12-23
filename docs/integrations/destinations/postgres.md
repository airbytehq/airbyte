# Postgres

This page guides you through the process of setting up the Postgres destination connector.

:::info Direct Load

Starting with version 3.0.0, the Postgres destination uses **Direct Load** architecture. This means data is written directly to final tables without using intermediate raw tables, providing improved performance and reduced storage costs.

For migration details and backward compatibility options, see the [Postgres Migration Guide](postgres-migrations.md#upgrading-to-300).

:::

## Warning

:::warning

Postgres, while an excellent relational database, is not a data warehouse. Please only consider using postgres as a destination for small data volumes (e.g. less than 10GB) or for testing purposes. For larger data volumes, we recommend using a data warehouse like BigQuery, Snowflake, or Redshift. Learn more [here](/integrations/destinations/postgres/postgres-troubleshooting#postgres-is-not-a-data-warehouse).

:::

## Prerequisites

To use the Postgres destination, you'll need:

- A Postgres server version 9.5 or above

Airbyte Cloud only supports connecting to your Postgres instances with SSL or TLS encryption. TLS is
used by default. Other than that, you can proceed with the open-source instructions below.

You'll need the following information to configure the Postgres destination:

- **Host** - The host name of the server.
- **Port** - The port number the server is listening on. Defaults to the PostgreSQL™ standard port
  number (5432).
- **Database Name** - The name of the database to write to.
- **Default Schema** - The schema Airbyte writes a stream to when the source doesn't specify a
  namespace. Defaults to `public`.
- **Username**
- **Password**
- **JDBC URL Params** (optional)

[Refer to this guide for more details](https://jdbc.postgresql.org/documentation/use/#connecting-to-the-database)

#### Configure Network Access

Make sure your Postgres database can be accessed by Airbyte. If your database is within a VPC, you
may need to allow access from the IP you're using to expose Airbyte. If you're using Airbyte Cloud,
add Airbyte's [IP addresses](/platform/operating-airbyte/ip-allowlist) to your allowlist.

## Step 1: Set up Postgres

#### **Permissions**

The connector creates the schemas and tables it syncs into, adds and alters columns as your source
schema changes, creates indexes, and renames and drops tables between syncs. The user you connect
as needs to be able to do all of that:

- Create schemas in the target database.
- Create tables and indexes, and write rows.
- Own the tables it manages, because Postgres restricts `ALTER TABLE`, `DROP TABLE`, and `RENAME` to
  a table's owner.

Creating a dedicated user and letting the connector create its own schemas satisfies all three,
because the creating role owns what it creates:

```sql
CREATE USER airbyte_user WITH PASSWORD '<password>';
GRANT CREATE ON DATABASE <database> TO airbyte_user;
```

`CREATE` on the database only allows the user to create new schemas. If you keep the connector's
default schema, `public`, or point it at any other schema that already exists, grant access to that
schema too. By default, new databases created with Postgres 15 and later don't give ordinary users
`CREATE` on `public`.

```sql
GRANT USAGE, CREATE ON SCHEMA public TO airbyte_user;
```

Don't point the connector at tables another role owns. These grants don't include table-level
privileges, and even with them the connector can't alter, rename, or drop a table it doesn't own, so
the sync fails the first time the stream's schema changes or the connection runs in overwrite mode.
Let the connector create its own tables.

You can also use a pre-existing user, but we highly recommend creating a dedicated user for Airbyte.

## Step 2: Set up the Postgres connector in Airbyte

#### Target Database

You will need to choose an existing database or create a new database that will be used to store
synced data from Airbyte.

## Naming Conventions

From
[Postgres SQL Identifiers syntax](https://www.postgresql.org/docs/current/sql-syntax-lexical.html#SQL-SYNTAX-IDENTIFIERS):

- SQL identifiers and key words must begin with a letter \(a-z, but also letters with diacritical
  marks and non-Latin letters\) or an underscore \(\_\).
- Subsequent characters in an identifier or key word can be letters, underscores, digits \(0-9\), or
  dollar signs \($\).

  Note that dollar signs are not allowed in identifiers according to the SQL standard, so their use
  might render applications less portable. The SQL standard will not define a key word that contains
  digits or starts or ends with an underscore, so identifiers of this form are safe against possible
  conflict with future extensions of the standard.

- The system uses no more than NAMEDATALEN-1 bytes of an identifier; longer names can be written in
  commands, but they will be truncated. By default, NAMEDATALEN is 64 so the maximum identifier
  length is 63 bytes
- Quoted identifiers can contain any character, except the character with code zero. \(To include a
  double quote, write two double quotes.\) This allows constructing table or column names that would
  otherwise not be possible, such as ones containing spaces or ampersands. The length limitation
  still applies.
- Quoting an identifier also makes it case-sensitive, whereas unquoted names are always folded to
  lower case.
- In order to make your applications portable and less error-prone, use consistent quoting with each
  name (either always quote it or never quote it).

:::info

Airbyte Postgres destination creates final tables and their corresponding columns using Quoted identifiers, preserving the case sensitivity. Special characters in table and column names are replaced with underscores.

When using the legacy "Raw tables only" mode, raw table and schema names are lowercased. Raw tables have a fixed set of Airbyte columns, so your source's field names aren't used as column names at all. They're preserved as-is inside the `_airbyte_data` JSONB payload.

:::

**For Airbyte Cloud:**

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. In the left navigation bar, click **Destinations**. In the top-right corner, click **new
   destination**.
3. On the Set up the destination page, enter the name for the Postgres connector and select
   **Postgres** from the Destination type dropdown.
4. Enter a name for your destination.
5. For the **Host**, **Port**, and **Database Name**, enter the hostname, port number, and name for
   your Postgres database.
6. For **Default Schema**, enter the schema Airbyte writes to when a stream has no namespace.

   :::note

   Schema names are case sensitive. The `public` schema is used by default. Streams that carry a
   namespace are written to a schema named after that namespace, not to the default schema.

   :::

7. For **User** and **Password**, enter the username and password you created in
   [Step 1](#step-1-set-up-postgres).
8. For Airbyte Open Source, toggle the switch to connect using SSL. Airbyte Cloud uses SSL by
   default.
9. For SSL Modes, select:
   - **disable** to disable encrypted communication between Airbyte and the destination
   - **allow** to enable encrypted communication only when required by the destination
   - **prefer** to allow unencrypted communication only when the destination doesn't support encryption
   - **require** to always require encryption. Note: The connection will fail if the destination doesn't
     support encryption.
   - **verify-ca** to always require encryption and verify that the destination has a valid SSL
     certificate. Enter the **CA Certificate**.
   - **verify-full** to always require encryption and verify the identity of the destination.
     Enter the **CA Certificate**, **Client Certificate**, and an unencrypted PEM private key
     in **Client Key**.

   For either mode, **Client Key Password** is optional. It sets the Java keystore password,
   not the private key passphrase. If you provide a password, use at least six characters.
   If you leave it blank, Airbyte generates one automatically.
10. To customize the JDBC connection beyond common options, specify additional supported
    [JDBC URL parameters](https://jdbc.postgresql.org/documentation/head/connect.html) as key-value
    pairs separated by the symbol & in the **JDBC URL Parameters (Advanced)** field.

    Example: key1=value1&key2=value2&key3=value3

    Each pair must have a name and a value. Values are URL-decoded, so write `%20` for a space,
    `%2B` for `+`, and `%25` for `%`. A name can't appear twice with different capitalization.
    The PostgreSQL JDBC driver matches names exactly, so write them as shown below.

    On Airbyte Cloud, the connector accepts the following parameter names. Starting with version
    3.0.29, it ignores any other name and logs a warning. A future major version will fail the
    connection check instead. Self-managed Airbyte accepts any name.

    | Purpose | Parameters |
    | :--- | :--- |
    | Timeouts and keep-alive | `connectTimeout`, `loginTimeout`, `socketTimeout`, `cancelSignalTimeout`, `queryTimeout`, `sslResponseTimeout`, `tcpKeepAlive` |
    | Network buffers | `tcpNoDelay`, `receiveBufferSize`, `sendBufferSize`, `maxSendBufferSize` |
    | Fetching and caching | `defaultRowFetchSize`, `adaptiveFetch`, `adaptiveFetchMaximum`, `adaptiveFetchMinimum`, `maxResultBuffer`, `prepareThreshold`, `preparedStatementCacheQueries`, `preparedStatementCacheSizeMiB`, `databaseMetadataCacheFields`, `databaseMetadataCacheFieldsMiB` |
    | Batched inserts | `reWriteBatchedInserts`, `reWriteBatchedInsertsSize` |
    | Logging and labels | `logServerErrorDetail`, `ApplicationName` |

    The connector now supports `connectTimeout` and defaults to 60 seconds. Setting connectTimeout
    to 0 seconds will set the timeout to the longest time available.

    **Note:** Do not use the following keys in JDBC URL Params field as they will be overwritten by
    Airbyte: `currentSchema`, `user`, `password`, `ssl`, and `sslmode`.
    With the **verify-ca** and **verify-full** SSL modes, Airbyte also sets `sslfactory`,
    `sslrootcert`, `sslpassword`, and `sslkey`.

:::warning

This is an advanced configuration option. Users are advised to use it with caution.

:::

11. For SSH Tunnel Method, select:

    - **No Tunnel** for a direct connection to the database
    - **SSH Key Authentication** to use an RSA Private as your secret for establishing the SSH
      tunnel
    - **Password Authentication** to use a password as your secret for establishing the SSH tunnel

:::warning

Since Airbyte Cloud requires encrypted communication, select **SSH Key Authentication** or
**Password Authentication** if you selected **disable**, **allow**, or **prefer** as the **SSL
Mode**; otherwise, the connection will fail.

:::

12. Click **Set up destination**.

## Optional settings

These settings are optional. Unless you have a specific reason to change them, the defaults are fine.

| Setting | Default | What it does |
| :------ | :------ | :----------- |
| **CDC deletion mode** | Hard delete | Controls what happens when a CDC source reports a deleted record. **Hard delete** removes the row from the destination table. **Soft delete** keeps the row and populates its `_ab_cdc_deleted_at` column, so you can filter deleted records downstream yourself. Only affects streams that are deduplicated and carry CDC metadata. |
| **Airbyte Internal Schema Name** | `airbyte_internal` | The schema Airbyte uses for internal tables. In legacy raw tables mode, raw tables are written here. |
| **Disable Final Tables** | Off | Turns on legacy "raw tables only" mode. Airbyte writes each record's source data into a single `_airbyte_data` JSONB column alongside the Airbyte metadata columns, instead of a typed column per field, and syncs run in append mode even when the connection uses a deduplicating sync mode. Only use this if you depend on the pre-3.0.0 raw table format. |
| **Drop tables with CASCADE** | Off | Adds `CASCADE` to the `DROP TABLE` statements the connector runs. See [Creating dependent objects](#creating-dependent-objects) before you enable it. |
| **Unconstrained numeric columns** | Off | Has no effect in version 3.0.0 and later. Number columns are always created as unconstrained `DECIMAL`. |

## Supported sync modes

The Postgres destination connector supports the
following [sync modes](/platform/using-airbyte/core-concepts/sync-modes/):

| Sync mode | Supported? |
| :--- | :--- |
| [Full Refresh - Overwrite](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-overwrite) | Yes |
| [Full Refresh - Append](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-append) | Yes |
| [Full Refresh - Overwrite + Deduped](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-overwrite-deduped) | Yes |
| [Incremental Sync - Append](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/incremental-append) | Yes |
| [Incremental Sync - Append + Deduped](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/incremental-append-deduped) | Yes |

If a deduplicating stream's primary key or cursor field doesn't exist in the stream's schema, the
sync fails with a configuration error. In legacy "raw tables only" mode, deduplication isn't
possible at all, so the connector falls back to appending and logs a warning.

## Schema map

### Output Schema (Direct Load)

The Postgres destination uses Direct Load architecture. Each stream is written directly to a final table in your configured schema. The table includes your data columns plus the following Airbyte metadata columns:

- `_airbyte_raw_id`: a uuid assigned by Airbyte to each event that is processed. The column type in
  Postgres is `VARCHAR`.
- `_airbyte_extracted_at`: a timestamp representing when the event was pulled from the data source.
  The column type in Postgres is `TIMESTAMP WITH TIME ZONE`.
- `_airbyte_meta`: a jsonb column containing metadata about the record, including sync information
  and any schema changes. The column type in Postgres is `JSONB`.
- `_airbyte_generation_id`: an identifier for the generation of the sync. The column type in
  Postgres is `BIGINT`.

Tables that a connector version earlier than 3.0.0 created don't have the `_airbyte_meta` and
`_airbyte_generation_id` columns, and normal schema evolution doesn't add them, so syncs into those
tables fail with a missing-column error. Starting with version 3.0.19, the connector can add both
columns before it writes, as nullable columns with no values for existing rows. This repair is off by
default. It's enabled by setting the `AIRBYTE_DESTINATION_POSTGRES_META_COLUMN_REPAIR` environment
variable to `true` on the connector.
Only enable it if the tables in the target schema were created by an earlier version of this
connector. The repair adds the columns to any existing table the connector writes into, including a
table you created yourself that happens to have the same name.

The connector also creates indexes on each final table. Every table gets an index on
`_airbyte_extracted_at`. Deduplicated streams additionally get an index on the primary key columns
and, when the stream has one, an index on the cursor column. The connector recreates the primary key
and cursor indexes when the stream's primary key or cursor changes.

### Output Schema (Raw Tables) - Deprecated

:::warning Deprecated

Raw tables are deprecated starting with version 3.0.0. The connector now uses Direct Load to write directly to final tables. For backward compatibility options and migration guidance, see the [Postgres Migration Guide](postgres-migrations.md#upgrading-to-300).

:::

<details>
<summary>Legacy Raw Tables Documentation</summary>

Each stream will be mapped to a separate raw table in Postgres. The default schema in which the raw
tables are created is `airbyte_internal`. This can be overridden in the configuration. Each table
will contain 4 columns:

- `_airbyte_raw_id`: a uuid assigned by Airbyte to each event that is processed. The column type in
  Postgres is `VARCHAR`.
- `_airbyte_extracted_at`: a timestamp representing when the event was pulled from the data source.
  The column type in Postgres is `TIMESTAMP WITH TIME ZONE`.
- `_airbyte_loaded_at`: a timestamp representing when the row was processed into final table. The
  column type in Postgres is `TIMESTAMP WITH TIME ZONE`.
- `_airbyte_data`: a json blob representing with the event data. The column type in Postgres is
  `JSONB`.

</details>

### Final Tables Data type mapping

| Airbyte Type               | Postgres Type            |
| :------------------------- | :----------------------- |
| string                     | VARCHAR                  |
| number                     | DECIMAL                  |
| integer                    | BIGINT                   |
| boolean                    | BOOLEAN                  |
| object                     | JSONB                    |
| array                      | JSONB                    |
| union                      | JSONB                    |
| unknown                    | JSONB                    |
| timestamp_with_timezone    | TIMESTAMP WITH TIME ZONE |
| timestamp_without_timezone | TIMESTAMP                |
| time_with_timezone         | TIME WITH TIME ZONE      |
| time_without_timezone      | TIME                     |
| date                       | DATE                     |

### Naming limitations

Postgres restricts identifiers to 63 bytes, and the connector rewrites stream and column names to
fit. It normalizes each name first: Unicode characters are decomposed and their diacritics dropped,
so `é` becomes `e`; each run of whitespace becomes a single underscore; every remaining character
that isn't an ASCII letter, digit, or underscore becomes an underscore; and a name that begins with
a digit gets an underscore prefix.

Normalizing can make different source names identical — `my.field` and `my-field` both become
`my_field`. Airbyte resolves those collisions instead of failing: colliding column names get a
numeric suffix (`my_field_1`), and colliding table names get a short hash suffix.

If the normalized name is still longer than 63 characters, the connector keeps its first 54
characters and appends an underscore and up to 8 digits of a hash of the normalized name. That hash
makes collisions between long names unlikely, but it's a non-cryptographic hash and isn't a
uniqueness guarantee. Either way, the resulting names aren't the ones your source used.

### Value limitations

The connector adapts some values to what Postgres accepts:

- Null bytes (`\u0000`) are removed before the record is written. Postgres rejects them in `text`,
  `varchar`, and `jsonb` values, so a record containing one would otherwise fail to write.
  Starting with version 3.0.17, the connector removes them everywhere they can appear: in top-level
  string values, in strings nested inside objects and arrays, and in the keys of JSON objects. If
  removing a null byte makes two keys in the same object identical, the last value wins. This edit
  isn't recorded in `_airbyte_meta`, so compare against your source if you need to know which
  records were affected.
- Values that fail the connector's size or range checks are written as `NULL`, and the record's
  `_airbyte_meta` column records a `DESTINATION_FIELD_SIZE_LIMITATION` change. This applies to
  integers outside the `BIGINT` range, numbers with an absolute value greater than `1e131072`,
  strings the connector estimates could exceed Postgres's 1 GB field limit (it assumes a
  worst case of 4 bytes per character, so any string longer than about 268 million characters),
  and timestamps outside the range Postgres supports (4713 BC to 294276 AD).
  These checks don't cover every server constraint: an absolute numeric value of exactly
  `1e131072` passes the connector's check but exceeds Postgres's 131,072-digit limit and can
  cause `COPY` to fail instead of becoming `NULL`.
- Dates and timestamps with a year later than 9999 are written without the leading `+` sign that the connector's internal representation uses for extended years (`+10000-01-01` becomes `10000-01-01`). Before version 3.0.22, PostgreSQL's `COPY` rejected these values and the sync failed.

## Creating dependent objects

:::caution

This section involves running `DROP ... CASCADE` on the tables that Airbyte produces. Make sure you
fully understand the consequences before enabling this option. **Permanent** data loss is possible
with this option!

:::

You may want to create objects that depend on the tables generated by Airbyte, such as views. If you
do so, we strongly recommend:

- Using a tool like `dbt` to automate the creation
- And using an orchestrator to trigger `dbt`.

This is because you will need to enable the "Drop tables with CASCADE" option. The connector
sometimes needs to recreate the tables; if you have created dependent objects, Postgres will require
the connector to run drop statements with CASCADE enabled. However, this will cause the connector to
**also drop the dependent objects**. Therefore, you MUST have a way to recreate those dependent
objects from scratch.

## Tutorials

Now that you have set up the Postgres destination connector, check out the following tutorials:

- [Migrate from mysql to postgres](https://airbyte.com/tutorials/migrate-from-mysql-to-postgresql)
- [Postgres replication](https://airbyte.com/tutorials/postgres-replication)

## Vendor-Specific Connector Limitations

For vendor-specific limitations and known issues, see the [Postgres Troubleshooting Guide](postgres/postgres-troubleshooting.md#vendor-specific-connector-limitations).

## Namespace support

This destination supports [namespaces](https://docs.airbyte.com/platform/using-airbyte/core-concepts/namespaces). The namespace maps to a Postgres schema.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                               | Subject                                                                                                                                                                                                                                                                                               |
|:--------|:-----------|:-----------------------------------------------------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 3.0.29  | 2026-12-17 | [94530](https://github.com/airbytehq/airbyte/pull/94530) | On Airbyte Cloud, ignore JDBC URL parameters that aren't listed in the setup guide, with a warning; a future major version will refuse them. JDBC URL parameter values are now URL-decoded. The database name is URL-encoded in the connection URL, and a host containing `/`, `?`, `#`, `&`, `,`, `@` or whitespace is refused. |
| 3.0.28  | 2026-12-15 | [94486](https://github.com/airbytehq/airbyte/pull/94486)   | Improve handling of SSL modes.                                                                                                                                                                                                                                                                        |
| 3.0.27 | 2026-12-03 | [94177](https://github.com/airbytehq/airbyte/pull/94177) | Fix Append+Dedup syncs failing when a stream has a column named `row_number`. |
| 3.0.26 | 2026-11-25 | [94065](https://github.com/airbytehq/airbyte/pull/94065) | Docker image security bump |
| 3.0.25 | 2026-11-25 | [94004](https://github.com/airbytehq/airbyte/pull/94004) | Update base image to java-connector-base 2.0.6 |
| 3.0.24  | 2026-10-29 | [89654](https://github.com/airbytehq/airbyte/pull/89654) | Upgrade to Bulk CDK 1.1.9; update Apache MINA (mina-core 2.0.31), MINA SSHD 2.20.0, BouncyCastle 1.86 and PostgreSQL JDBC driver 42.7.14. |
| 3.0.23  | 2026-10-01 | [87617](https://github.com/airbytehq/airbyte/pull/87617) | Upgrade to Bulk CDK 1.1.1. |
| 3.0.22  | 2026-09-24 | [86926](https://github.com/airbytehq/airbyte/pull/86926) | Strip the leading `+` from extended-year date/timestamp values so PostgreSQL `COPY` accepts them |
| 3.0.21 | 2026-09-15 | [86331](https://github.com/airbytehq/airbyte/pull/86331) | Version bump to republish the Cloud-specific connector spec. |
| 3.0.20  | 2026-09-11 | [85835](https://github.com/airbytehq/airbyte/pull/85835)   | Upgrade to Bulk CDK 1.1.0 and replace the startup `COUNT(*)` with an existence check, so syncs no longer scan large tables before replicating.                                                                                                                                                        |
| 3.0.19  | 2026-09-11 | [84953](https://github.com/airbytehq/airbyte/pull/84953)   | Add missing Airbyte meta columns (`_airbyte_meta`, `_airbyte_generation_id`) to tables created by pre-direct-load connector versions, and read a missing `_airbyte_generation_id` column as generation 0, when the `AIRBYTE_DESTINATION_POSTGRES_META_COLUMN_REPAIR` env var is set to `true` (off by default). |
| 3.0.18 | 2026-09-01 | [84989](https://github.com/airbytehq/airbyte/pull/84989) | Upgrade to Bulk CDK 1.0.25. |
| 3.0.17  | 2026-08-20 | [84853](https://github.com/airbytehq/airbyte/pull/84853)   | Strip null bytes nested inside objects and arrays, which PostgreSQL rejects in `jsonb` columns                                                                                                                                                                                                        |
| 3.0.16  | 2026-08-10 | [75902](https://github.com/airbytehq/airbyte/pull/75902)   | Fail the sync when a batch of records can't be loaded, instead of logging the error and continuing; strip null bytes from raw JSON data                                                                                                                                                               |
| 3.0.15  | 2026-08-10 | [83235](https://github.com/airbytehq/airbyte/pull/83235)   | Fail the sync when a database error prevents reading an existing table, instead of treating that table as missing.                                                                                                                                                                                    |
| 3.0.14  | 2026-08-05 | [82273](https://github.com/airbytehq/airbyte/pull/82273)   | Remove column DROP logic during schema evolution; upgrade CDK to 1.0.20                                                                                                                                                                                                                               |
| 3.0.13  | 2026-04-17 | [76409](https://github.com/airbytehq/airbyte/pull/76409)   | Upgrade CDK to 1.0.9.                                                                                                                                                                                                                                                                                 |
| 3.0.12  | 2026-03-26 | [75481](https://github.com/airbytehq/airbyte/pull/75481)   | Upgrade CDK to 1.0.6; fix duplicate records in dedup+truncate mode by dropping temp tables after successful upsert.                                                                                                                                                                                   |
| 3.0.11  | 2026-02-25 | [74040](https://github.com/airbytehq/airbyte/pull/74040)   | Upgrade CDK to 1.0.2 and base image to 2.0.4 for CVE patches.                                                                                                                                                                                                                                         |
| 3.0.10  | 2026-02-09 | [72858](https://github.com/airbytehq/airbyte/pull/72858)   | Update to latest CDK with `DestStream` changes; remove unused Java CDK dependencies.                                                                                                                                                                                                                  |
| 3.0.9   | 2026-01-28 | [72292](https://github.com/airbytehq/airbyte/pull/72292)   | Upgrade CDK to 0.2.0                                                                                                                                                                                                                                                                                  |
| 3.0.8   | 2026-01-28 | [72412](https://github.com/airbytehq/airbyte/pull/72412)   | Promoting release candidate 3.0.8-rc1 to a main version.                                                                                                                                                                                                                                              |
| 3.0.7   | 2026-01-20 | [71745](https://github.com/airbytehq/airbyte/pull/71745)   | Improve error message for dependent views/rules with CASCADE option guidance.                                                                                                                                                                                                                         |
| 3.0.6   | 2026-01-06 | [71146](https://github.com/airbytehq/airbyte/pull/71146)   | Fix: Only apply CASCADE to DROP COLUMN, not ALTER COLUMN TYPE during schema changes.                                                                                                                                                                                                                  |
| 3.0.5   | 2025-12-12 | [70895](https://github.com/airbytehq/airbyte/pull/70895)   | Update CDK to 0.1.86.                                                                                                                                                                                                                                                                                 |
| 3.0.4   | 2025-12-05 | [70364](https://github.com/airbytehq/airbyte/pull/70364)   | Fix: Force Append mode when "Raw tables only" mode is enabled, bypassing Dedupe mode to avoid errors.                                                                                                                                                                                                 |
| 3.0.3   | 2025-12-04 | [70347](https://github.com/airbytehq/airbyte/pull/70347)   | Fix index recreation on non-existent columns in raw tables mode.                                                                                                                                                                                                                                      |
| 3.0.2   | 2025-12-04 | [70337](https://github.com/airbytehq/airbyte/pull/70337)   | Refactor: Move raw tables mode check to index creation for better code clarity.                                                                                                                                                                                                                       |
| 3.0.1   | 2025-12-04 | [70326](https://github.com/airbytehq/airbyte/pull/70326)   | Fix `PSQLException` when running in legacy "Raw tables only" mode.                                                                                                                                                                                                                                    |
| 3.0.0   | 2025-12-03 | [69846](https://github.com/airbytehq/airbyte/pull/69846)   | **Breaking Change**: Introduces Direct Load architecture. Data is now written directly to final tables without using intermediate raw tables, providing improved performance and reduced storage costs. Raw tables are deprecated; use "Raw tables only" option if needed for backward compatibility. |
| 2.4.7   | 2025-08-29 | [65620](https://github.com/airbytehq/airbyte/pull/65620)   | Noop release.                                                                                                                                                                                                                                                                                         |
| 2.4.6   | 2025-08-26 | [63769](https://github.com/airbytehq/airbyte/pull/63769)   | Fix numeric columns synced as NULL value in incremential sync.                                                                                                                                                                                                                                        |
| 2.4.5   | 2025-04-24 | [58652](https://github.com/airbytehq/airbyte/pull/58652)   | Upgrade libraries for security patches                                                                                                                                                                                                                                                                |
| 2.4.4   | 2025-03-24 | [56355](https://github.com/airbytehq/airbyte/pull/56355)   | Upgrade to airbyte/java-connector-base:2.0.1 to be M4 compatible.                                                                                                                                                                                                                                     |
| 2.4.3   | 2025-02-14 | [53686](https://github.com/airbytehq/airbyte/pull/53686)   | Add option to use unconstrained `DECIMAL` type for numeric columns.                                                                                                                                                                                                                                   |
| 2.4.2   | 2025-01-10 | [51483](https://github.com/airbytehq/airbyte/pull/51483)   | Use a non root base image                                                                                                                                                                                                                                                                             |
| 2.4.1   | 2024-12-18 | [49885](https://github.com/airbytehq/airbyte/pull/49885)   | Use a base image: airbyte/java-connector-base:1.0.0                                                                                                                                                                                                                                                   |
| 2.4.0   | 2024-08-18 | [\#45434](https://github.com/airbytehq/airbyte/pull/45434) | upgrade all dependencies.                                                                                                                                                                                                                                                                             |
| 2.3.2   | 2024-08-07 | [\#43331](https://github.com/airbytehq/airbyte/pull/43331) | bump java CDK.                                                                                                                                                                                                                                                                                        |
| 2.3.1   | 2024-08-07 | [\#43363](https://github.com/airbytehq/airbyte/pull/43363) | Adopt latest CDK.                                                                                                                                                                                                                                                                                     |
| 2.3.0   | 2024-07-22 | [\#41954](https://github.com/airbytehq/airbyte/pull/41954) | Support for [refreshes](../../platform/operator-guides/refreshes) and resumable full refresh. WARNING: You must upgrade to platform 0.63.7 before upgrading to this connector version.                                                                                                                |
| 2.2.1   | 2024-07-22 | [\#42423](https://github.com/airbytehq/airbyte/pull/42423) | no-op. Bumping to a clean image                                                                                                                                                                                                                                                                       |
| 2.2.0   | 2024-07-22 | [\#42423](https://github.com/airbytehq/airbyte/pull/42423) | Revert refreshes support                                                                                                                                                                                                                                                                              |
| 2.1.1   | 2024-07-22 | [\#42415](https://github.com/airbytehq/airbyte/pull/42415) | fixing PostgresSqlOperations.isOtherGenerationIdInTable to close the streams coming from JdbcDatabase.unsafeQuery                                                                                                                                                                                     |
| 2.1.0   | 2024-07-22 | [\#41954](https://github.com/airbytehq/airbyte/pull/41954) | Support for [refreshes](../../platform/operator-guides/refreshes) and resumable full refresh. WARNING: You must upgrade to platform 0.63.7 before upgrading to this connector version.                                                                                                                |
| 2.0.15  | 2024-06-26 | [\#40554](https://github.com/airbytehq/airbyte/pull/40554) | Convert all strict-encrypt prod code to kotlin.                                                                                                                                                                                                                                                       |
| 2.0.14  | 2024-06-26 | [\#40563](https://github.com/airbytehq/airbyte/pull/40563) | Convert all test code to kotlin.                                                                                                                                                                                                                                                                      |
| 2.0.13  | 2024-06-13 | [\#40159](https://github.com/airbytehq/airbyte/pull/40159) | Config error on drop failure when cascade is disabled                                                                                                                                                                                                                                                 |
| 2.0.12  | 2024-06-12 | [\#39388](https://github.com/airbytehq/airbyte/pull/39388) | Sources auto-conversion to Kotlin                                                                                                                                                                                                                                                                     |
| 2.0.11  | 2024-06-10 | [\#39372](https://github.com/airbytehq/airbyte/pull/39372) | Fixed function already exists error                                                                                                                                                                                                                                                                   |
| 2.0.10  | 2024-05-07 | [\#37660](https://github.com/airbytehq/airbyte/pull/37660) | Adopt CDK 0.33.2                                                                                                                                                                                                                                                                                      |
| 2.0.9   | 2024-04-11 | [\#36974](https://github.com/airbytehq/airbyte/pull/36974) | Add option to drop with `CASCADE`                                                                                                                                                                                                                                                                     |
| 2.0.8   | 2024-04-10 | [\#36805](https://github.com/airbytehq/airbyte/pull/36805) | Adopt CDK 0.29.10 to improve long column name handling                                                                                                                                                                                                                                                |
| 2.0.7   | 2024-04-08 | [\#36768](https://github.com/airbytehq/airbyte/pull/36768) | Adopt CDK 0.29.7 to improve destination state handling                                                                                                                                                                                                                                                |
| 2.0.6   | 2024-04-05 | [\#36620](https://github.com/airbytehq/airbyte/pull/36620) | Adopt CDK 0.29.3 to use Kotlin CDK                                                                                                                                                                                                                                                                    |
| 2.0.5   | 2024-03-07 | [\#35899](https://github.com/airbytehq/airbyte/pull/35899) | Adopt CDK 0.27.3; Bugfix for case-senstive table names in v1-v2 migration, `_airbyte_meta` in raw tables                                                                                                                                                                                              |
| 2.0.4   | 2024-03-07 | [\#35899](https://github.com/airbytehq/airbyte/pull/35899) | Adopt CDK 0.23.18; Null safety check in state parsing                                                                                                                                                                                                                                                 |
| 2.0.3   | 2024-03-01 | [\#35528](https://github.com/airbytehq/airbyte/pull/35528) | Adopt CDK 0.23.11; Use Migration framework                                                                                                                                                                                                                                                            |
| 2.0.2   | 2024-03-01 | [\#35760](https://github.com/airbytehq/airbyte/pull/35760) | Mark as certified, add PSQL exception to deinterpolator                                                                                                                                                                                                                                               |
| 2.0.1   | 2024-02-22 | [\#35385](https://github.com/airbytehq/airbyte/pull/35385) | Upgrade CDK to 0.23.0; Gathering required initial state upfront                                                                                                                                                                                                                                       |
| 2.0.0   | 2024-02-09 | [\#35042](https://github.com/airbytehq/airbyte/pull/35042) | GA release V2 destinations format.                                                                                                                                                                                                                                                                    |
| 0.6.3   | 2024-02-06 | [\#34891](https://github.com/airbytehq/airbyte/pull/34891) | Remove varchar limit, use system defaults                                                                                                                                                                                                                                                             |
| 0.6.2   | 2024-01-30 | [\#34683](https://github.com/airbytehq/airbyte/pull/34683) | CDK Upgrade 0.16.3; Fix dependency mismatches in slf4j lib                                                                                                                                                                                                                                            |
| 0.6.1   | 2024-01-29 | [\#34630](https://github.com/airbytehq/airbyte/pull/34630) | CDK Upgrade; Use lowercase raw table in T+D queries.                                                                                                                                                                                                                                                  |
| 0.6.0   | 2024-01-19 | [\#34372](https://github.com/airbytehq/airbyte/pull/34372) | Add dv2 flag in spec                                                                                                                                                                                                                                                                                  |
| 0.5.5   | 2024-01-18 | [\#34236](https://github.com/airbytehq/airbyte/pull/34236) | Upgrade CDK to 0.13.1; Add indexes in raw table for query optimization                                                                                                                                                                                                                                |
| 0.5.4   | 2024-01-11 | [\#34177](https://github.com/airbytehq/airbyte/pull/34177) | Add code for DV2 beta (no user-visible changes)                                                                                                                                                                                                                                                       |
| 0.5.3   | 2024-01-10 | [\#34135](https://github.com/airbytehq/airbyte/pull/34135) | Use published CDK missed in previous release                                                                                                                                                                                                                                                          |
| 0.5.2   | 2024-01-08 | [\#33875](https://github.com/airbytehq/airbyte/pull/33875) | Update CDK to get Tunnel heartbeats feature                                                                                                                                                                                                                                                           |
| 0.5.1   | 2024-01-04 | [\#33873](https://github.com/airbytehq/airbyte/pull/33873) | Install normalization to enable DV2 beta                                                                                                                                                                                                                                                              |
| 0.5.0   | 2023-12-18 | [\#33507](https://github.com/airbytehq/airbyte/pull/33507) | Upgrade to latest CDK; Fix DATs and tests                                                                                                                                                                                                                                                             |
| 0.4.0   | 2023-06-27 | [\#27781](https://github.com/airbytehq/airbyte/pull/27781) | License Update: Elv2                                                                                                                                                                                                                                                                                  |
| 0.3.27  | 2023-04-04 | [\#24604](https://github.com/airbytehq/airbyte/pull/24604) | Support for destination checkpointing                                                                                                                                                                                                                                                                 |
| 0.3.26  | 2022-09-27 | [\#17299](https://github.com/airbytehq/airbyte/pull/17299) | Improve error handling for strict-encrypt postgres destination                                                                                                                                                                                                                                        |
| 0.3.24  | 2022-09-08 | [\#16046](https://github.com/airbytehq/airbyte/pull/16046) | Fix missing database name URL Encoding                                                                                                                                                                                                                                                                |
| 0.3.23  | 2022-07-18 | [\#16260](https://github.com/airbytehq/airbyte/pull/16260) | Prevent traffic going on an unsecured channel in strict-encryption version of destination postgres                                                                                                                                                                                                    |
| 0.3.22  | 2022-07-18 | [\#13840](https://github.com/airbytehq/airbyte/pull/13840) | Added the ability to connect using different SSL modes and SSL certificates                                                                                                                                                                                                                           |
| 0.3.21  | 2022-07-06 | [\#14479](https://github.com/airbytehq/airbyte/pull/14479) | Publish amd64 and arm64 versions of the connector                                                                                                                                                                                                                                                     |
| 0.3.20  | 2022-05-17 | [\#12820](https://github.com/airbytehq/airbyte/pull/12820) | Improved 'check' operation performance                                                                                                                                                                                                                                                                |
| 0.3.19  | 2022-04-25 | [\#12195](https://github.com/airbytehq/airbyte/pull/12195) | Add support for additional JDBC URL Params input                                                                                                                                                                                                                                                      |
| 0.3.18  | 2022-04-23 | [\#12290](https://github.com/airbytehq/airbyte/pull/12290) | Bump mina-sshd from 2.7.0 to 2.8.0                                                                                                                                                                                                                                                                    |
| 0.3.17  | 2022-04-05 | [\#11729](https://github.com/airbytehq/airbyte/pull/11729) | Fixed bug with dashes in schema name                                                                                                                                                                                                                                                                  |
| 0.3.15  | 2022-02-25 | [\#10421](https://github.com/airbytehq/airbyte/pull/10421) | Refactor JDBC parameters handling                                                                                                                                                                                                                                                                     |
| 0.3.14  | 2022-02-14 | [\#10256](https://github.com/airbytehq/airbyte/pull/10256) | (unpublished) Add `-XX:+ExitOnOutOfMemoryError` JVM option                                                                                                                                                                                                                                            |
| 0.3.13  | 2021-12-01 | [\#8371](https://github.com/airbytehq/airbyte/pull/8371)   | Fixed incorrect handling "\n" in ssh key                                                                                                                                                                                                                                                              |
| 0.3.12  | 2021-11-08 | [\#7719](https://github.com/airbytehq/airbyte/pull/7719)   | Improve handling of wide rows by buffering records based on their byte size rather than their count                                                                                                                                                                                                   |
| 0.3.11  | 2021-09-07 | [\#5743](https://github.com/airbytehq/airbyte/pull/5743)   | Add SSH Tunnel support                                                                                                                                                                                                                                                                                |
| 0.3.10  | 2021-08-11 | [\#5336](https://github.com/airbytehq/airbyte/pull/5336)   | Destination Postgres: fix \u0000\(NULL\) value processing                                                                                                                                                                                                                                             |

</details>
