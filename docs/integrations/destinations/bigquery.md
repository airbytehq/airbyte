# BigQuery

Setting up the BigQuery destination connector involves creating a Google Cloud service account, setting up a data loading method, and configuring the connector in the Airbyte UI.

This page describes the step-by-step process of setting up the BigQuery destination connector.

## Prerequisites

- A [Google Cloud project](https://cloud.google.com/resource-manager/docs/creating-managing-projects) with the [BigQuery API](https://cloud.google.com/service-usage/docs/enable-disable) and [billing](https://cloud.google.com/billing/docs/how-to/modify-project) enabled.
- Permission to create service accounts and grant IAM roles in the project. To use [GCS Staging](#step-2-set-up-a-loading-method), you also need permission to create a Cloud Storage bucket. If you don't have these permissions, ask your Google Cloud administrator.
- If you use Airbyte Cloud and restrict access to your Google Cloud resources by IP address, add the [Airbyte Cloud IP addresses](/platform/operating-airbyte/ip-allowlist) to your allowlist.

## Setup guide

### Step 1: Create a service account

Airbyte connects to BigQuery as a Google Cloud [service account](https://cloud.google.com/iam/docs/service-accounts). The service account needs these roles:

| Role | Grant it on | Purpose |
| :--- | :--- | :--- |
| [BigQuery User](https://cloud.google.com/bigquery/docs/access-control#bigquery.user) (`roles/bigquery.user`) | The project in **Project ID** | Run jobs, and create datasets that don't exist yet. |
| [BigQuery Data Editor](https://cloud.google.com/bigquery/docs/access-control#bigquery.dataEditor) (`roles/bigquery.dataEditor`) | The project in **Project ID**, or each dataset Airbyte writes to, including the internal dataset (`airbyte_internal` by default) | Create, change, and delete tables and their data. |
| [BigQuery Job User](https://cloud.google.com/bigquery/docs/access-control#bigquery.jobUser) (`roles/bigquery.jobUser`) | The project in **Job Execution Project ID**, if you set one | Run jobs in that project. |
| [Storage Object Admin](https://cloud.google.com/storage/docs/access-control/iam-roles#storage.objectAdmin) (`roles/storage.objectAdmin`) | The staging bucket, if you use GCS Staging | Write, read, and delete staging files. |

1. [Create a service account](https://cloud.google.com/iam/docs/service-accounts-create) in your project.
2. Grant the service account the BigQuery roles in the preceding table. If you use GCS Staging, grant **Storage Object Admin** in [Step 2](#step-2-set-up-a-loading-method), after you create the bucket.
3. [Create a JSON key](https://cloud.google.com/iam/docs/keys-create-delete#creating) for the service account and download it. You paste its contents into Airbyte in [Step 3](#step-3-set-up-bigquery-as-a-destination-in-airbyte).

:::note
Airbyte Cloud requires a service account key. On self-managed deployments, you can use [keyless authentication](#keyless-authentication) instead of a key.
:::

#### Keyless authentication

On self-managed deployments, Airbyte can authenticate to BigQuery and Cloud Storage with [Application Default Credentials (ADC)](https://cloud.google.com/docs/authentication/application-default-credentials), so you don't store any keys in Airbyte.

1. Attach the service account to the workload that runs the connector. On GKE, [bind the Kubernetes service account to the Google Cloud service account with Workload Identity Federation](https://cloud.google.com/kubernetes-engine/docs/how-to/workload-identity#kubernetes-sa-to-iam). Make sure both connection checks and syncs run with this identity.
2. Skip the JSON key in Step 1 and the HMAC key in Step 2.
3. In [Step 3](#step-3-set-up-bigquery-as-a-destination-in-airbyte), select **Default Google Credentials** under **Authentication**. If you use GCS Staging, also select **Default Google Credentials** under **Credential**.

**Authentication** and the GCS Staging **Credential** are independent. For example, you can use keyless authentication for BigQuery and an HMAC key for Cloud Storage.

### Step 2: Set up a loading method

Choose how Airbyte loads data into BigQuery:

| Loading method | How it works | Use it for |
| :--- | :--- | :--- |
| **GCS Staging (Recommended)** | Airbyte writes compressed CSV files to a Cloud Storage bucket, then loads each file into BigQuery with a load job. | Production workloads and large data volumes |
| **Batched Standard Inserts** | Airbyte uploads batches of records directly to BigQuery, without a bucket. | Small data volumes and testing |

Batched Standard Inserts doesn't need any setup. To set up GCS Staging:

1. [Create a Cloud Storage bucket](https://cloud.google.com/storage/docs/creating-buckets) in the same location as your BigQuery datasets.
2. Grant the service account from Step 1 the [Storage Object Admin](https://cloud.google.com/storage/docs/access-control/iam-roles#storage.objectAdmin) role on the bucket.
3. [Create an HMAC key](https://cloud.google.com/storage/docs/authentication/managing-hmackeys#create) for the same service account, and save its access ID and secret. Skip this step if you use [keyless authentication](#keyless-authentication).

:::warning

- The bucket must use Google-managed encryption, which is the default. Airbyte doesn't support buckets that use [customer-managed encryption keys (CMEK)](https://cloud.google.com/storage/docs/encryption/customer-managed-keys). To check, open the bucket's **Configuration** tab and look at **Encryption type**.
- Don't set a [retention policy](https://cloud.google.com/storage/docs/bucket-lock) on the bucket. A retention policy prevents Airbyte from deleting staging files after it loads them.

:::

### Step 3: Set up BigQuery as a destination in Airbyte

1. Log in to Airbyte.
2. Click **Destinations**, then click **+ New destination**.
3. Select **BigQuery** and enter a name for the destination.
4. Fill in the fields described in the following tables.
5. Click **Set up destination**. Airbyte tests the connection by writing a small table to the default dataset, through the bucket if you use GCS Staging, and then deleting it.

#### Connection fields

| Field | Description |
| :--- | :--- |
| [Project ID](https://cloud.google.com/resource-manager/docs/creating-managing-projects#identifiers) | The ID of the Google Cloud project that contains your datasets. Example: `my-project-123456` |
| [Dataset Location](https://cloud.google.com/bigquery/docs/locations) | The location of your datasets. Airbyte creates datasets that don't exist yet in this location. Example: `US` |
| [Default Dataset ID](https://cloud.google.com/bigquery/docs/datasets) | The dataset Airbyte writes to when a stream has no namespace, for example when the connection uses **Destination-defined** namespaces. Airbyte creates it if it doesn't exist. Example: `airbyte_data` |
| Loading Method | **GCS Staging (Recommended)** or **Batched Standard Inserts**. See [Step 2](#step-2-set-up-a-loading-method). |
| Authentication | **Service Account Key**: paste the entire contents of the JSON key file from Step 1, including the surrounding braces, into **Service Account Key JSON**. **Default Google Credentials**: use [keyless authentication](#keyless-authentication). Self-managed only. |

:::warning
Choose **Dataset Location** carefully. BigQuery can't move a dataset to another location, and syncs fail if a dataset that Airbyte writes to is in a different location. To join synced data with your other BigQuery data, use the same location as that data.
:::

#### GCS staging fields

These fields appear when you select **GCS Staging (Recommended)**.

| Field | Description |
| :--- | :--- |
| Credential | **HMAC Key**: use the HMAC key from Step 2. **Default Google Credentials**: use [keyless authentication](#keyless-authentication). Self-managed only. |
| HMAC Access Key | The access ID of the HMAC key. Access IDs for service accounts are 61 characters long. |
| HMAC Secret | The secret for the access ID, a 40-character base64-encoded string. |
| [GCS Bucket Name](https://cloud.google.com/storage/docs/naming-buckets) | The name of the bucket from Step 2. Example: `airbyte_sync` |
| GCS Bucket Path | The directory in the bucket where Airbyte writes staging files. Example: `data_sync/test` |
| GCS Tmp Files Post-Processing (Optional) | **Delete all tmp files from GCS** (default) deletes staging files after Airbyte loads them. **Keep all tmp files in GCS** keeps them, and you pay to store them. |

#### Sync behavior fields

| Field | Description |
| :--- | :--- |
| CDC deletion mode | How Airbyte applies deletions from CDC sources in deduped sync modes. **Hard delete** (default) removes deleted records from the table. **Soft delete** keeps a tombstone record with `_ab_cdc_deleted_at` populated. This setting has no effect in append sync modes, where Airbyte writes deletions as new rows. |

#### Advanced fields

| Field | Description |
| :--- | :--- |
| Job Execution Project ID (Optional) | The project where Airbyte runs BigQuery jobs. Leave empty to use **Project ID**. |
| Legacy raw tables (Optional) | Write only raw tables, in the format that older versions of this connector used, instead of typed tables. Default: off. See [Legacy raw tables schema](#legacy-raw-tables-schema). |
| Airbyte Internal Table Dataset Name (Optional) | The dataset for Airbyte's internal tables, such as temporary tables and, with **Legacy raw tables** enabled, raw tables. Default: `airbyte_internal` |

:::note
Use **Job Execution Project ID** to run Airbyte's load, query, and copy jobs against another project's [quotas](https://cloud.google.com/bigquery/quotas#query_jobs), for example so syncs don't compete with analytics workloads. Data still lands in datasets under **Project ID**, and some smaller queries, such as those that inspect existing tables, still run there. Grant the service account BigQuery Job User on the job project.
:::

## Output schema

Airbyte writes each stream to its own table, in the dataset that the stream's namespace maps to. Tables have typed columns, and Airbyte loads records into them directly. See [Direct-load tables](/platform/using-airbyte/core-concepts/direct-load-tables).

### Final table schema

Each table contains the columns declared in your stream schema, plus these metadata columns:

| Column | BigQuery type | Description |
| :--- | :--- | :--- |
| `_airbyte_raw_id` | `STRING` | A random UUID that Airbyte assigns to each record. |
| `_airbyte_extracted_at` | `TIMESTAMP` | When Airbyte extracted the record from the source. |
| `_airbyte_meta` | `JSON` | The sync ID, and a list of changes Airbyte made to the record, such as nulling a value that BigQuery can't store. |
| `_airbyte_generation_id` | `INT64` | The generation of the sync that wrote the record. Airbyte increments it each time you refresh the stream. |

See [Airbyte metadata fields](/platform/understanding-airbyte/airbyte-metadata-fields) for more information about these columns.

### Partitioning and clustering

Airbyte partitions and clusters tables to reduce query costs:

- **Partitioning**: By day on `_airbyte_extracted_at`, with UTC day boundaries. Filter on this column in `WHERE` clauses so BigQuery scans fewer partitions.
- **Clustering**: By `_airbyte_extracted_at`. For deduped streams, Airbyte also clusters by up to the first three primary key columns, because BigQuery allows at most four clustering columns.

:::note
Airbyte replaces a table, instead of changing it in place, at the end of overwrite syncs. It also replaces a table, copying its data, when the table's partitioning or clustering doesn't match this layout, for example after a primary key change. Airbyte checks the layout during each sync, at the point where it applies [schema changes](#schema-evolution). Replacing a table discards settings you applied to it outside Airbyte, such as labels, descriptions, or table-level access controls.
:::

### Legacy raw tables schema

With **Legacy raw tables** enabled, Airbyte writes each stream to a raw table in the internal dataset (`airbyte_internal` by default). Airbyte doesn't create typed tables, and doesn't deduplicate raw tables. Raw tables are partitioned by day and clustered on `_airbyte_extracted_at`.

Raw tables are named `<namespace>_raw__stream_<stream_name>`, where `<namespace>` is the stream's namespace, or **Default Dataset ID** if the stream has none. If the namespace or stream name contains consecutive underscores, the separator between `raw` and `stream` is one underscore longer than the longest run. For example, namespace `sales` and stream `orders__archive` produce `sales_raw___stream_orders__archive`. Airbyte then applies the [naming conventions](#naming-conventions).

| Column | BigQuery type | Description |
| :--- | :--- | :--- |
| `_airbyte_raw_id` | `STRING` | A random UUID that Airbyte assigns to each record. |
| `_airbyte_extracted_at` | `TIMESTAMP` | When Airbyte extracted the record from the source. |
| `_airbyte_loaded_at` | `TIMESTAMP` | Always `NULL` for records that current versions of this connector write. |
| `_airbyte_data` | `STRING` | The record's data, as JSON. |
| `_airbyte_meta` | `STRING` | The record's metadata, as JSON. |
| `_airbyte_generation_id` | `INT64` | The generation of the sync that wrote the record. |

### Naming conventions

Airbyte adjusts names to follow [BigQuery naming rules](https://cloud.google.com/bigquery/docs/datasets#dataset-naming):

- Airbyte removes accents from letters, then replaces every character other than ASCII letters, digits, and underscores with an underscore (`_`).
- If a table or column name starts with a digit, Airbyte adds a leading underscore. For example, `1st_orders` becomes `_1st_orders`.
- If a dataset name starts with an underscore, Airbyte adds a leading `n`, because BigQuery hides datasets whose names start with an underscore. For example, `_sales` becomes `n_sales`.
- BigQuery column names are case-insensitive. If two column names are the same after these changes, ignoring case, Airbyte adds a numeric suffix, such as `_1`, to one of them.

## Data type map

| Airbyte type | BigQuery type |
| :--- | :--- |
| STRING | STRING |
| STRING (BASE64) | STRING |
| STRING (BIG_NUMBER) | STRING |
| STRING (BIG_INTEGER) | STRING |
| NUMBER | NUMERIC |
| INTEGER | INT64 |
| BOOLEAN | BOOL |
| STRING (TIMESTAMP_WITH_TIMEZONE) | TIMESTAMP |
| STRING (TIMESTAMP_WITHOUT_TIMEZONE) | DATETIME |
| STRING (TIME_WITH_TIMEZONE) | STRING |
| STRING (TIME_WITHOUT_TIMEZONE) | TIME |
| DATE | DATE |
| OBJECT | JSON |
| ARRAY | JSON |
| UNION (`oneOf`, `anyOf`, `allOf`) | JSON |
| UNION (list of types in `type`) | One of the listed types. See [Union types](#union-types). |
| UNKNOWN | JSON |

BigQuery doesn't have a time-with-time-zone type, so Airbyte stores `TIME_WITH_TIMEZONE` values as strings, such as `14:30:00+02:00`.

### Union types

When a field's schema lists several types, such as `"type": ["string", "integer"]`, Airbyte gives the column one of those types. It ignores `null`, then picks whichever type comes first in this order: array, object, string, number, integer, boolean. For example, `["null", "string", "integer"]` becomes `STRING`, and `["boolean", "number"]` becomes `NUMERIC`.

If a field uses `oneOf`, `anyOf`, or `allOf` and allows more than one type besides `null`, it becomes `JSON`. If it allows only one type besides `null`, it gets that type.

### Precision and size limits

When a value doesn't fit its BigQuery type, Airbyte writes `NULL` instead and records the change in `_airbyte_meta`:

- **INT64**: Stores values in the range -2^63 to 2^63-1.
- **NUMERIC**: Stores up to 29 digits before the decimal point and 9 after it. Airbyte rounds values with more than 9 decimal places to 9, and records that change in `_airbyte_meta` too.
- **DATE**, **DATETIME**, and **TIMESTAMP**: Store years 0001 through 9999.

### Schema evolution

When the source schema changes, Airbyte updates the destination table during the next sync:

- **New columns**: Airbyte adds them.
- **Changed column types**: Airbyte casts the existing values to the new type. If BigQuery can't cast an existing value, the sync fails. See [Schema change fails](#schema-change-fails).
- **Removed columns**: Airbyte drops them.

When Airbyte makes these changes depends on the sync mode:

- **Full Refresh - Append** and **Incremental Sync - Append**: At the start of the sync, before Airbyte loads records.
- **Incremental Sync - Append + Deduped**: At the end of the sync, after Airbyte loads records into a temporary table and before it merges them into the destination table.
- **Full Refresh - Overwrite** and **Full Refresh - Overwrite + Deduped**: Airbyte loads records into a new table that has the new schema, then replaces the destination table with it at the end of the sync, so it doesn't cast existing values.

:::warning
When a column is no longer in the stream's schema, for example because the source removed it or you deselected it in the connection, Airbyte drops the column and its data from the destination table at the next sync. To keep the data, copy it elsewhere first.
:::

## Supported sync modes

The BigQuery destination supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/):

| Sync mode | Supported |
| :--- | :---: |
| [Full Refresh - Overwrite](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-overwrite) | Yes |
| [Full Refresh - Append](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-append) | Yes |
| [Full Refresh - Overwrite + Deduped](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-overwrite-deduped) | Yes |
| [Incremental Sync - Append](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/incremental-append) | Yes |
| [Incremental Sync - Append + Deduped](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/incremental-append-deduped) | Yes |

:::note
With **Legacy raw tables** enabled, Airbyte doesn't deduplicate records. Deduped sync modes write records to the raw table without deduplicating them.
:::

## Namespace support

This destination supports [namespaces](https://docs.airbyte.com/platform/using-airbyte/core-concepts/namespaces). The namespace maps to a BigQuery dataset.

## Troubleshooting

### Service account key errors

If the connection test or a sync fails with one of these errors, fix the key in **Service Account Key JSON**:

| Error message | Solution |
| :--- | :--- |
| `Provided Service Account Key is not valid JSON` | Paste the entire key file as one JSON object, including the surrounding braces. |
| `The Service Account Key JSON must be a Google Cloud service account key` | Use a service account key, whose `type` is `service_account`. Other credential types, such as user credentials or workload identity federation configurations, aren't supported. |
| `The Service Account Key JSON is not a complete service account key` | Paste the whole key file as Google Cloud created it, without editing it. |
| `The Service Account Key JSON is required on Airbyte-hosted data planes` | Airbyte Cloud requires a key. Select **Service Account Key** under **Authentication** and paste the key. |

### Permission errors

A `401` error, or a `403` error with reason `accessDenied`, means the credentials are invalid or the service account can't access a resource. Fix the credentials or roles before you retry the sync. Check that:

- The service account has the roles in [Step 1](#step-1-create-a-service-account), on the right projects and datasets.
- For GCS Staging, the service account has **Storage Object Admin** on the bucket, and the HMAC key belongs to the same service account.
- The connection writes only to datasets the service account can access. For example, if the connection's **Destination Namespace** is **Source-defined**, Airbyte writes to datasets named after the source's namespaces. Grant access to those datasets, or switch to **Destination-defined**.

Not every `403` is a permission problem. A `403` with reason `quotaExceeded` or `rateLimitExceeded` means the project reached a [quota or rate limit](https://cloud.google.com/bigquery/docs/troubleshoot-quotas), and one with reason `billingNotEnabled` means [billing isn't enabled](#billing-has-not-been-enabled-for-this-project). Changing credentials or roles doesn't fix these errors. For other reasons, see [BigQuery error codes](https://cloud.google.com/bigquery/docs/errors).

### Dataset location mismatch

If a sync fails with `Expected dataset <dataset> to be in location <location>, but it was in <other location>`, an existing dataset is in a different location than **Dataset Location**. BigQuery can't move datasets, so do one of the following:

- Set **Dataset Location** to the dataset's location.
- Recreate the dataset in the configured location. Copy its tables first if you need them.
- Configure the connection to write to a different dataset.

### Billing has not been enabled for this project

[Enable billing](https://cloud.google.com/billing/docs/how-to/modify-project) for the project in **Project ID**, and for the project in **Job Execution Project ID** if you set one.

### Quota exceeded for concurrent script queries per project

If a sync fails with `Quota exceeded: Your project_and_region exceeded quota for concurrent script queries per project`:

- Every workload in the project shares this [quota](https://cloud.google.com/bigquery/quotas#query_jobs), including analytics queries and Dataform pipelines.
- Set **Job Execution Project ID** to a separate project, so Airbyte's jobs use that project's quota. Data still lands in datasets under **Project ID**.
- Alternatively, reduce the number of streams or connections that sync to the project at the same time.

### Custom quota exceeded

If a sync fails with `Custom quota exceeded`, the project reached a [custom quota](https://cloud.google.com/bigquery/docs/custom-quotas) that an administrator set, such as query usage per day. Raise the quota, or wait until it resets.

### Load job timeouts

If a sync fails with `Fail to complete a load job in big query`:

- Airbyte waits up to 30 minutes for each load job, and GCS Staging load jobs time out after 10 minutes. Large batches or heavy contention in BigQuery can exceed these limits.
- Don't run concurrent syncs that load into the same table. This isn't supported and can also cause timeouts. See [Stream uniqueness](/platform/using-airbyte/configuring-schema#stream-uniqueness).
- Reduce the volume per sync, for example by using an incremental sync mode or by spreading streams across more connections.

### HTTP 400 "Request had invalid euc header" during upload

If a sync that uses **Batched Standard Inserts** fails with `BigQueryException: 400 Bad Request` and the message `Request had invalid euc header`:

- This error comes from BigQuery's resumable upload API and is often transient. Retry the sync.
- If the error recurs, switch **Loading Method** to **GCS Staging (Recommended)**, which doesn't use this API.
- If you self-manage Airbyte, check whether a proxy, VPN, or firewall modifies HTTP headers on requests to `bigquery.googleapis.com`.
- Verify that the service account key hasn't been rotated or revoked since you configured the destination.
- Reduce the number of concurrent syncs to the same table or project.

### Schema change fails

If a sync fails with `Error while updating schema for table <table> (attempting to change column <column> from <type> to <type>)`, a column's type changed in the source and BigQuery can't cast some existing values to the new type. For example, a `STRING` column that contains non-numeric text can't become `INT64`. To fix it, do one of the following:

- Change the column's type in BigQuery yourself, for example by rewriting it with `SAFE_CAST`, then sync again.
- [Refresh the stream](/platform/operator-guides/refreshes) and remove existing records, so Airbyte recreates the table with the new types.

The failed change can leave temporary columns named like `a<hash>_airbyte_tmp` in the table. After you fix the problem, Airbyte drops them during the next sync.

### Primary key contains non-clusterable JSON-typed column

In deduped sync modes, Airbyte clusters tables by their primary key columns, and BigQuery can't cluster by `JSON` columns. If one of a stream's first three primary key fields maps to `JSON` in the [data type map](#data-type-map), such as an object, an array, or a `oneOf` union, the sync fails with this error. Choose primary key fields that map to scalar types, or use a sync mode without deduplication.

## Tutorials

Now that you have set up the BigQuery destination connector, check out the following BigQuery tutorials:

- [Export Google Analytics data to BigQuery](https://airbyte.com/tutorials/export-google-analytics-to-bigquery)
- [Load data from Facebook Ads to BigQuery](https://airbyte.com/tutorials/facebook-ads-to-bigquery)
- [Replicate Salesforce data to BigQuery](https://airbyte.com/tutorials/replicate-salesforce-data-to-bigquery)
- [Partition and cluster BigQuery tables with Airbyte and dbt](https://airbyte.com/tutorials/bigquery-partition-cluster)

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| :------------ | :----------- | :----------------------------------------------------------- | :---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 3.4.1 | 2026-12-22 | [94616](https://github.com/airbytehq/airbyte/pull/94616) | Report invalid JSON in **Service Account Key JSON** with a dedicated configuration error message instead of the unsupported credential type message. |
| 3.4.0 | 2026-12-13 | [94432](https://github.com/airbytehq/airbyte/pull/94432) | Offer Default Google Credentials for BigQuery and GCS staging on self-managed deployments. Keep keys required for Cloud and clean up unfinished keyless staging uploads. |
| 3.3.0 | 2026-12-09 | [94258](https://github.com/airbytehq/airbyte/pull/94258) | Require **Service Account Key JSON** on Airbyte Cloud. The Cloud connection form marks the field as required, and a configuration without a key is rejected with a configuration error. Self-managed deployments are not affected. |
| 3.2.9 | 2026-12-09 | [94106](https://github.com/airbytehq/airbyte/pull/94106) | Internal: Write Fusion archive copies to Google Cloud Storage. Customer configuration is unchanged. |
| 3.2.8 | 2026-12-08 | [94229](https://github.com/airbytehq/airbyte/pull/94229) | Request tokens from Google's token endpoint for every service account key. A key whose `token_uri` or `universe_domain` names another address is rejected with a configuration error. |
| 3.2.7 | 2026-12-08 | [94221](https://github.com/airbytehq/airbyte/pull/94221) | Accept only service account keys in **Service Account Key JSON**. Other Google credential types are rejected with a configuration error. |
| 3.2.6 | 2026-12-03 | [89610](https://github.com/airbytehq/airbyte/pull/89610) | Fix Append+Dedup syncs failing with "Column name row_number is ambiguous" when a stream has a column named `row_number`. |
| 3.2.5 | 2026-12-03 | [94021](https://github.com/airbytehq/airbyte/pull/94021) | Update base image to java-connector-base 2.0.6 |
| 3.2.4 | 2026-11-25 | [94066](https://github.com/airbytehq/airbyte/pull/94066) | Promote rc.1 |
| 3.2.4-rc.1 | 2026-11-12 | [77517](https://github.com/airbytehq/airbyte/pull/77517) | Surface permission-denied errors from direct-load table status checks as config errors instead of system errors. |
| 3.2.3 | 2026-11-11 | [87606](https://github.com/airbytehq/airbyte/pull/87606) | Retry transient BigQuery 5xx errors on all API calls, including job inserts and uploads. |
| 3.2.2 | 2026-10-30 | [89648](https://github.com/airbytehq/airbyte/pull/89648) | Upgrade to Bulk CDK 1.1.9: fix critical CVEs in Apache MINA (mina-core 2.0.31), MINA SSHD 2.20.0 and BouncyCastle 1.86; netty 4.1.139, Hadoop 3.4.3, Parquet 1.18.1; AWS SDK 2.57.2; google-cloud-bigquery 2.73.0. |
| 3.2.1 | 2026-10-09 | [88144](https://github.com/airbytehq/airbyte/pull/88144) | Fix Standard Inserts committing a partial batch to BigQuery when a sync fails or is cancelled. |
| 3.2.0 | 2026-10-02 | [87631](https://github.com/airbytehq/airbyte/pull/87631) | Add optional Fusion S3 archiving for GCS Staging and Standard Inserts loads (off by default; enabled through environment configuration). |
| 3.1.2 | 2026-09-10 | [85804](https://github.com/airbytehq/airbyte/pull/85804) | Update loading method UI: reorder to show GCS Staging (Recommended) first, improve descriptions for both loading methods. |
| 3.1.1 | 2026-09-09 | [79178](https://github.com/airbytehq/airbyte/pull/79178) | Classify BigQuery custom quota exceeded errors as config errors instead of system errors. |
| 3.1.0 | 2026-09-03 | [85041](https://github.com/airbytehq/airbyte/pull/85041) | Add optional `job_project_id` field for BigQuery job quota isolation |
| 3.0.24 | 2026-08-24 | [84985](https://github.com/airbytehq/airbyte/pull/84985) | Upgrade to Bulk CDK 1.0.25. |
| 3.0.23 | 2026-07-16 | [82102](https://github.com/airbytehq/airbyte/pull/82102) | Use CREATE TABLE IF NOT EXISTS for non-replace table creation to prevent accidental data loss |
| 3.0.22 | 2026-07-10 | [81635](https://github.com/airbytehq/airbyte/pull/81635) | Restore PK NULL equality checks |
| 3.0.21 | 2026-06-30 | [81346](https://github.com/airbytehq/airbyte/pull/81346) | Remove unnecessary NULL PK equality checks from merge SQL |
| 3.0.20 | 2026-06-29 | [80932](https://github.com/airbytehq/airbyte/pull/80932) | Handle BigQueryException in getGenerationId() for legacy tables without _airbyte_generation_id column. |
| 3.0.19 | 2026-05-22 | [78333](https://github.com/airbytehq/airbyte/pull/78333) | Promoting release candidate 3.0.19-rc.1 to a main version. |
| 3.0.19-rc.1 | 2026-05-20 | [78239](https://github.com/airbytehq/airbyte/pull/78239) | Upgrade CDK to 1.0.13. Progressive rollout. |
| 3.0.18 | 2026-03-31 | [75913](https://github.com/airbytehq/airbyte/pull/75913) | Finalize upgrade BigQuery Cloud dependencies and CDK version |
| 3.0.18-rc.1 | 2026-03-30 | [75541](https://github.com/airbytehq/airbyte/pull/75541) | Upgrade BigQuery Cloud dependencies and CDK version |
| 3.0.17 | 2026-01-28 | [72427](https://github.com/airbytehq/airbyte/pull/72427) | Finalize upgrade CDK to 0.2.0 |
| 3.0.17-rc.1 | 2026-01-26 | [72296](https://github.com/airbytehq/airbyte/pull/72296) | Upgrade CDK to 0.2.0 |
| 3.0.16 | 2025-11-25 | [67401](https://github.com/airbytehq/airbyte/pull/67401) | Add backticks to column names in SQL generation to prevent syntax errors. |
| 3.0.15 | 2025-11-13 | [69307](https://github.com/airbytehq/airbyte/pull/69307) | Handle out-of-range timestamps/times. |
| 3.0.14 | 2025-11-11 | [69231](https://github.com/airbytehq/airbyte/pull/69231) | Upgrade to Bulk CDK 0.1.74. |
| 3.0.13 | 2025-11-05 | [69126](https://github.com/airbytehq/airbyte/pull/69126) | Upgrade to Bulk CDK 0.1.61. |
| 3.0.12 | 2025-10-31 | [69083](https://github.com/airbytehq/airbyte/pull/69083) | Fail loudly if Bigquery detects bad records. |
| 3.0.11 | 2025-10-28 | [68671](https://github.com/airbytehq/airbyte/pull/68671) | Log record count per load job. |
| 3.0.10 | 2025-10-21 | [67153](https://github.com/airbytehq/airbyte/pull/67153) | Implement new proto schema implementation |
| 3.0.9 | 2025-10-17 | [68152](https://github.com/airbytehq/airbyte/pull/68152) | Update to new TableOperationsClient interface. |
| 3.0.8 | 2025-10-06 | [67078](https://github.com/airbytehq/airbyte/pull/67078) | Remove memory limit for sync jobs to improve performance and resource utilization. |
| 3.0.7 | 2025-09-03 | [65905](https://github.com/airbytehq/airbyte/pull/65905) | Promoting release candidate 3.0.7-rc.1 to a main version. |
| 3.0.7-rc.1 | 2025-08-27 | [65114](https://github.com/airbytehq/airbyte/pull/65114) | Implement SOCKET+PROTO mode support. |
| 3.0.6 | 2025-07-24 | [63700](https://github.com/airbytehq/airbyte/pull/63700) | Improve error reporting for Billing errors. |
| 3.0.5 | 2025-07-15 | [63312](https://github.com/airbytehq/airbyte/pull/63312) | Pull in upstream fix to support null chars in GCS staging mode. |
| 3.0.4 | 2025-07-15 | [63327](https://github.com/airbytehq/airbyte/pull/63327) | Improve error reporting for Billing errors. |
| 3.0.3 | 2025-07-02 | [62495](https://github.com/airbytehq/airbyte/pull/62495) | Improve error reporting for misconfigured connections; improve support for complex types. |
| 3.0.2 | 2025-06-26 | [62106](https://github.com/airbytehq/airbyte/pull/62106) | Improve error reporting during schema evolution. |
| 3.0.1 | 2025-06-26 | [62085](https://github.com/airbytehq/airbyte/pull/62085) | Correctly handle stream names/namespaces and column names which start with a digit. |
| 3.0.0 | 2025-06-25 | [59752](https://github.com/airbytehq/airbyte/pull/59752) | Upgrade to direct-load tables; add option for soft CDC deletes. |
| 2.12.4 | 2025-06-24 | [62045](https://github.com/airbytehq/airbyte/pull/62045) | Promoting release candidate 2.12.4-rc.6 to a main version. |
| 2.12.4-rc.6 | 2025-06-24 | [62041](https://github.com/airbytehq/airbyte/pull/62041) | 2.12.4 RC 6 More retries is better retries |
| 2.12.4-rc.5 | 2025-06-23 | [62016](https://github.com/airbytehq/airbyte/pull/62016) | 2.12.4 RC 5 Handle records up to 20MiB |
| 2.12.4-rc.4 | 2025-06-23 | [62014](https://github.com/airbytehq/airbyte/pull/62014) | 2.12.4 RC 4 Improve JSON schema parser's behavior on invalid source schemas |
| 2.12.4-rc.3 | 2025-06-18 | [61702](https://github.com/airbytehq/airbyte/pull/61702) | 2.12.4 RC 3 Fix an issue with streams with special chars on bulk loader |
| 2.12.4-rc.2 | 2025-06-18 | [61700](https://github.com/airbytehq/airbyte/pull/61700) | 2.12.4 RC 2 (throw more informative error on invalid catalog) |
| 2.12.4-rc.1 | 2025-06-16 | [61637](https://github.com/airbytehq/airbyte/pull/61637) | 2.12.4 RC 1 (theoretically equivalent to 2.12.0, but with fixed global state handling in CDK) |
| 2.12.3 | 2025-06-16 | [61648](https://github.com/airbytehq/airbyte/pull/61648) | This is not the release you are looking for. identical to 2.10.2 |
| 2.12.1 | 2025-06-13 | [61588](https://github.com/airbytehq/airbyte/pull/61588) | ~~Publish version to account for possible duplicate publishing in pipeline. Noop change.~~ WARNING: THIS HAS A BUG. DO NOT USE. |
| 2.12.0 | 2025-06-06 | [61432](https://github.com/airbytehq/airbyte/pull/61432) | Improve performance in GCS staging mode by writing GZIP-compressed files. |
| 2.11.4 | 2025-05-30 | [61018](https://github.com/airbytehq/airbyte/pull/61018) | Always emit a useful error message when erroring during sync startup. |
| 2.11.3 | 2025-06-02 | [61321](https://github.com/airbytehq/airbyte/pull/61321) | CHECK operation doesn't need to drop the dataset anymore. |
| 2.11.2 | 2025-05-29 | [60986](https://github.com/airbytehq/airbyte/pull/60986) | CHECK operation uses configured default dataset instead of `airbyte_internal_test`. |
| 2.11.1 | 2025-05-29 | [60973](https://github.com/airbytehq/airbyte/pull/60973) | Improve error recovery when a stream's sync mode and schema are both changed and the previous sync exited uncleanly. |
| 2.11.0 | 2025-05-27 | [60922](https://github.com/airbytehq/airbyte/pull/60922) | Promoting release candidate 2.11.0-rc.7 to a main version. |
| 2.11.0-rc.7 | 2025-05-22 | [60865](https://github.com/airbytehq/airbyte/pull/60865) | Add a random element to the check sync namespace |
| 2.11.0-rc.6 | 2025-05-22 | [60859](https://github.com/airbytehq/airbyte/pull/60859) | Improve bigquery quota usage in standard inserts for streams with heavy load |
| 2.11.0-rc.5 | 2025-05-21 | [60841](https://github.com/airbytehq/airbyte/pull/60841) | Improve behavior in syncs with many state messages |
| 2.11.0-rc.4 | 2025-05-19 | [60791](https://github.com/airbytehq/airbyte/pull/60791) | Fix bug in detecting schema change when stream has no columns |
| 2.11.0-rc.3 | 2025-05-16 | [60324](https://github.com/airbytehq/airbyte/pull/60324) | Fix bug in syncs with many state message |
| 2.11.0-rc.2 | 2025-05-15 | [60302](https://github.com/airbytehq/airbyte/pull/60302) | Fix bugs in handling special characters / uppercase characters in column names |
| 2.11.0-rc.1 | 2025-05-08 | [59729](https://github.com/airbytehq/airbyte/pull/59729) | Version 2.11.0 RC 1 |
| 2.10.2 | 2025-04-29 | [59142](https://github.com/airbytehq/airbyte/pull/59142) | Add `europe-north2` region. |
| 2.10.1 | 2025-04-14 | [57569](https://github.com/airbytehq/airbyte/pull/57569) | Remove StringSubstitutor usage |
| 2.10.0 | 2025-04-02 | [56982](https://github.com/airbytehq/airbyte/pull/56982) | Change default raw table partitioning scheme to be on `_airbyte_extracted_at`; upgrade CDK |
| 2.9.3 | 2025-03-24 | [56355](https://github.com/airbytehq/airbyte/pull/56355) | Upgrade to airbyte/java-connector-base:2.0.1 to be M4 compatible. |
| 2.9.2 | 2025-01-10 | [51482](https://github.com/airbytehq/airbyte/pull/51482) | Use a non root base image |
| 2.9.1 | 2024-12-18 | [49902](https://github.com/airbytehq/airbyte/pull/49902) | Use a base image: airbyte/java-connector-base:1.0.0 |
| 2.9.0 | 2024-09-18 | [45433](https://github.com/airbytehq/airbyte/pull/45433) | upgrade all dependencies |
| 2.8.9 | 2024-08-20 | [44476](https://github.com/airbytehq/airbyte/pull/44476) | Increase message parsing limit to 100mb |
| 2.8.8 | 2024-08-22 | [44526](https://github.com/airbytehq/airbyte/pull/44526) | Revert protocol compliance fix |
| 2.8.7 | 2024-08-15 | [42504](https://github.com/airbytehq/airbyte/pull/42504) | Fix bug in refreshes logic (already mitigated in platform, just fixing protocol compliance) |
| 2.8.6 | 2024-07-30 | [42511](https://github.com/airbytehq/airbyte/pull/42511) | Added a copy operation to validate copy permissions in the check function |
| 2.8.5 | 2024-07-22 | [42407](https://github.com/airbytehq/airbyte/pull/42407) | Batched Standard Inserts is default loading mode |
| 2.8.4 | 2024-07-15 | [41968](https://github.com/airbytehq/airbyte/pull/41968) | Don't hang forever on empty stream list; shorten error message on INCOMPLETE stream status |
| 2.8.3 | 2024-07-12 | [41674](https://github.com/airbytehq/airbyte/pull/41674) | Upgrade to latest CDK |
| 2.8.2 | 2024-07-08 | [41041](https://github.com/airbytehq/airbyte/pull/41041) | Fix resume logic in truncate refreshes to prevent data loss |
| 2.8.1 | 2024-06-25 | [39379](https://github.com/airbytehq/airbyte/pull/39379) | Removing requirement of a redundant permission bigquery.datasets.create permission |
| 2.8.0 | 2024-06-21 | [39904](https://github.com/airbytehq/airbyte/pull/39904) | Convert all production code to kotlin |
| 2.7.1 | 2024-06-17 | [39526](https://github.com/airbytehq/airbyte/pull/39526) | Internal code change for improved error reporting in case of source/platform failure (`INCOMPLETE` stream status / empty ConfiguredCatalog). |
| 2.7.0 | 2024-06-17 | [38713](https://github.com/airbytehq/airbyte/pull/38713) | Support for [refreshes](/platform/operator-guides/refreshes) and resumable full refresh. WARNING: You must upgrade to platform 0.63.7 before upgrading to this connector version. |
| 2.6.3 | 2024-06-10 | [38331](https://github.com/airbytehq/airbyte/pull/38331) | Internal code changes in preparation for future feature release |
| 2.6.2 | 2024-06-07 | [38764](https://github.com/airbytehq/airbyte/pull/38764) | Increase message length limit to 50MiB |
| 2.6.1 | 2024-05-29 | [38770](https://github.com/airbytehq/airbyte/pull/38770) | Internal code change (switch to CDK artifact) |
| 2.6.0 | 2024-05-28 | [38359](https://github.com/airbytehq/airbyte/pull/38359) | Propagate airbyte_meta from sources; add generation_id column |
| 2.5.1 | 2024-05-22 | [38591](https://github.com/airbytehq/airbyte/pull/38591) | Bugfix to include forward-slash when cleaning up stage |
| 2.5.0 | 2024-05-22 | [38132](https://github.com/airbytehq/airbyte/pull/38132) | Major rewrite of existing code, Adapting to CDK changes introduced in [38107](https://github.com/airbytehq/airbyte/pull/38107) |
| 2.4.20 | 2024-05-13 | [38131](https://github.com/airbytehq/airbyte/pull/38131) | Cleanup `BigQueryWriteConfig` and reuse `StreamConfig`; Adapt to `StreamConfig` signature changes |
| 2.4.19 | 2024-05-10 | [38125](https://github.com/airbytehq/airbyte/pull/38125) | adopt latest CDK code |
| 2.4.18 | 2024-05-10 | [38111](https://github.com/airbytehq/airbyte/pull/38111) | No functional changes, deleting unused code |
| 2.4.17 | 2024-05-09 | [38098](https://github.com/airbytehq/airbyte/pull/38098) | Internal build structure change |
| 2.4.16 | 2024-05-08 | [37714](https://github.com/airbytehq/airbyte/pull/37714) | Adopt CDK 0.34.0 |
| 2.4.15 | 2024-05-07 | [34611](https://github.com/airbytehq/airbyte/pull/34611) | Adopt CDK 0.33.2 |
| 2.4.14 | 2024-02-25 | [37584](https://github.com/airbytehq/airbyte/pull/37584) | Remove unused insecure dependencies from CDK |
| 2.4.13 | 2024-02-25 | [36899](https://github.com/airbytehq/airbyte/pull/36899) | adopt latest CDK |
| 2.4.12 | 2024-03-04 | [35315](https://github.com/airbytehq/airbyte/pull/35315) | Adopt CDK 0.23.11 |
| 2.4.11 | 2024-02-22 | [35569](https://github.com/airbytehq/airbyte/pull/35569) | Fix logging bug. |
| 2.4.10 | 2024-02-15 | [35240](https://github.com/airbytehq/airbyte/pull/35240) | Adopt CDK 0.20.9 |
| 2.4.9 | 2024-02-15 | [35285](https://github.com/airbytehq/airbyte/pull/35285) | Adopt CDK 0.20.8 |
| 2.4.8 | 2024-02-12 | [35144](https://github.com/airbytehq/airbyte/pull/35144) | Adopt CDK 0.20.2 |
| 2.4.7 | 2024-02-12 | [35111](https://github.com/airbytehq/airbyte/pull/35111) | Adopt CDK 0.20.1 |
| 2.4.6 | 2024-02-09 | [34575](https://github.com/airbytehq/airbyte/pull/34575) | Adopt CDK 0.20.0 |
| 2.4.5 | 2024-02-08 | [34745](https://github.com/airbytehq/airbyte/pull/34745) | Adopt CDK 0.19.0 |
| 2.4.4 | 2024-02-08 | [35027](https://github.com/airbytehq/airbyte/pull/35027) | Upgrade CDK to 0.17.1 |
| 2.4.3 | 2024-02-01 | [34728](https://github.com/airbytehq/airbyte/pull/34728) | Upgrade CDK to 0.16.4; Notable changes from 0.14.2, 0.15.1 and 0.16.3 |
| 2.4.2 | 2024-01-24 | [34451](https://github.com/airbytehq/airbyte/pull/34451) | Improve logging for unparseable input |
| 2.4.1 | 2024-01-24 | [34458](https://github.com/airbytehq/airbyte/pull/34458) | Improve error reporting |
| 2.4.0 | 2024-01-24 | [34468](https://github.com/airbytehq/airbyte/pull/34468) | Upgrade CDK to 0.14.0 |
| 2.3.31      | 2024-01-22 | [\#34023](https://github.com/airbytehq/airbyte/pull/34023) | Combine DDL operations into a single execution                                                                                                                                    |
| 2.3.30      | 2024-01-12 | [\#34226](https://github.com/airbytehq/airbyte/pull/34226) | Upgrade CDK to 0.12.0; Cleanup dependencies                                                                                                                                       |
| 2.3.29      | 2024-01-09 | [\#34003](https://github.com/airbytehq/airbyte/pull/34003) | Fix loading credentials from GCP Env                                                                                                                                              |
| 2.3.28      | 2024-01-08 | [\#34021](https://github.com/airbytehq/airbyte/pull/34021) | Add idempotency ids in dummy insert for check call                                                                                                                                |
| 2.3.27      | 2024-01-05 | [\#33948](https://github.com/airbytehq/airbyte/pull/33948) | Skip retrieving initial table state when setup fails                                                                                                                              |
| 2.3.26      | 2024-01-04 | [\#33730](https://github.com/airbytehq/airbyte/pull/33730) | Internal code structure changes                                                                                                                                                   |
| 2.3.25      | 2023-12-20 | [\#33704](https://github.com/airbytehq/airbyte/pull/33704) | Update to java CDK 0.10.0 (no changes)                                                                                                                                            |
| 2.3.24      | 2023-12-20 | [\#33697](https://github.com/airbytehq/airbyte/pull/33697) | Stop creating unnecessary tmp tables                                                                                                                                              |
| 2.3.23      | 2023-12-18 | [\#33124](https://github.com/airbytehq/airbyte/pull/33124) | Make Schema Creation Separate from Table Creation                                                                                                                                 |
| 2.3.22      | 2023-12-14 | [\#33451](https://github.com/airbytehq/airbyte/pull/33451) | Remove old spec option                                                                                                                                                            |
| 2.3.21      | 2023-12-13 | [\#33232](https://github.com/airbytehq/airbyte/pull/33232) | Only run typing+deduping for a stream if the stream had any records                                                                                                               |
| 2.3.20      | 2023-12-08 | [\#33263](https://github.com/airbytehq/airbyte/pull/33263) | Adopt java CDK version 0.7.0                                                                                                                                                      |
| 2.3.19      | 2023-12-07 | [\#32326](https://github.com/airbytehq/airbyte/pull/32326) | Update common T&D interfaces                                                                                                                                                      |
| 2.3.18      | 2023-12-04 | [\#33084](https://github.com/airbytehq/airbyte/pull/33084) | T&D SQL statements moved to debug log level                                                                                                                                       |
| 2.3.17      | 2023-12-04 | [\#33078](https://github.com/airbytehq/airbyte/pull/33078) | Further increase gcs COPY timeout                                                                                                                                                 |
| 2.3.16      | 2023-11-14 | [\#32526](https://github.com/airbytehq/airbyte/pull/32526) | Clean up memory manager logs.                                                                                                                                                     |
| 2.3.15      | 2023-11-13 | [\#32468](https://github.com/airbytehq/airbyte/pull/32468) | Further error grouping enhancements                                                                                                                                               |
| 2.3.14      | 2023-11-06 | [\#32234](https://github.com/airbytehq/airbyte/pull/32234) | Remove unused config option.                                                                                                                                                      |
| 2.3.13      | 2023-11-08 | [\#32125](https://github.com/airbytehq/airbyte/pull/32125) | fix compiler warnings                                                                                                                                                             |
| 2.3.12      | 2023-11-08 | [\#32309](https://github.com/airbytehq/airbyte/pull/32309) | Revert: Use Typed object for connection config                                                                                                                                    |
| 2.3.11      | 2023-11-07 | [\#32147](https://github.com/airbytehq/airbyte/pull/32147) | Use Typed object for connection config                                                                                                                                            |
| 2.3.10      | 2023-11-07 | [\#32261](https://github.com/airbytehq/airbyte/pull/32261) | Further improve error reporting                                                                                                                                                   |
| 2.3.9       | 2023-11-07 | [\#32112](https://github.com/airbytehq/airbyte/pull/32112) | GCS staging mode: reduce flush frequency to use rate limit more efficiently                                                                                                       |
| 2.3.8       | 2023-11-06 | [\#32026](https://github.com/airbytehq/airbyte/pull/32026) | Move SAFE_CAST transaction to separate transactions                                                                                                                               |
| 2.3.7       | 2023-11-06 | [\#32190](https://github.com/airbytehq/airbyte/pull/32190) | Further improve error reporting                                                                                                                                                   |
| 2.3.6       | 2023-11-06 | [\#32193](https://github.com/airbytehq/airbyte/pull/32193) | Adopt java CDK version 0.4.1.                                                                                                                                                     |
| 2.3.5       | 2023-11-02 | [\#31983](https://github.com/airbytehq/airbyte/pull/31983) | Improve error reporting                                                                                                                                                           |
| 2.3.4       | 2023-10-31 | [\#32010](https://github.com/airbytehq/airbyte/pull/32010) | Add additional data centers.                                                                                                                                                      |
| 2.3.3       | 2023-10-30 | [\#31985](https://github.com/airbytehq/airbyte/pull/31985) | Delay upgrade deadline to Nov 7                                                                                                                                                   |
| 2.3.2       | 2023-10-30 | [\#31960](https://github.com/airbytehq/airbyte/pull/31960) | Adopt java CDK version 0.2.0.                                                                                                                                                     |
| 2.3.1       | 2023-10-27 | [\#31529](https://github.com/airbytehq/airbyte/pull/31529) | Performance enhancement (switch to a `merge` statement for incremental-dedup syncs)                                                                                               |
| 2.3.0       | 2023-10-25 | [\#31686](https://github.com/airbytehq/airbyte/pull/31686) | Opt out flag for typed and deduped tables                                                                                                                                         |
| 2.2.0       | 2023-10-25 | [\#31520](https://github.com/airbytehq/airbyte/pull/31520) | Stop deduping raw table                                                                                                                                                           |
| 2.1.6       | 2023-10-23 | [\#31717](https://github.com/airbytehq/airbyte/pull/31717) | Remove inadvertent Destination v2 check                                                                                                                                           |
| 2.1.5       | 2023-10-17 | [\#30069](https://github.com/airbytehq/airbyte/pull/30069) | Staging destination async                                                                                                                                                         |
| 2.1.4       | 2023-10-17 | [\#31191](https://github.com/airbytehq/airbyte/pull/31191) | Improve typing+deduping performance by filtering new raw records on extracted_at                                                                                                  |
| 2.1.3       | 2023-10-10 | [\#31358](https://github.com/airbytehq/airbyte/pull/31358) | Stringify array and object types for type:string column in final table                                                                                                            |
| 2.1.2       | 2023-10-10 | [\#31194](https://github.com/airbytehq/airbyte/pull/31194) | Deallocate unused per stream buffer memory when empty                                                                                                                             |
| 2.1.1       | 2023-10-10 | [\#31083](https://github.com/airbytehq/airbyte/pull/31083) | Fix precision of numeric values in async destinations                                                                                                                             |
| 2.1.0       | 2023-10-09 | [\#31149](https://github.com/airbytehq/airbyte/pull/31149) | No longer fail syncs when PKs are null - try do dedupe anyway                                                                                                                     |
| 2.0.26      | 2023-10-09 | [\#31198](https://github.com/airbytehq/airbyte/pull/31198) | Clarify configuration groups                                                                                                                                                      |
| 2.0.25      | 2023-10-09 | [\#31185](https://github.com/airbytehq/airbyte/pull/31185) | Increase staging file upload timeout to 5 minutes                                                                                                                                 |
| 2.0.24      | 2023-10-06 | [\#31139](https://github.com/airbytehq/airbyte/pull/31139) | Bump CDK version                                                                                                                                                                  |
| 2.0.23      | 2023-10-06 | [\#31129](https://github.com/airbytehq/airbyte/pull/31129) | Reduce async buffer size                                                                                                                                                          |
| 2.0.22      | 2023-10-04 | [\#31082](https://github.com/airbytehq/airbyte/pull/31082) | Revert null PK checks                                                                                                                                                             |
| 2.0.21      | 2023-10-03 | [\#31028](https://github.com/airbytehq/airbyte/pull/31028) | Update timeout                                                                                                                                                                    |
| 2.0.20      | 2023-09-26 | [\#30779](https://github.com/airbytehq/airbyte/pull/30779) | Final table PK columns become non-null and skip check for null PKs in raw records (performance)                                                                                   |
| 2.0.19      | 2023-09-26 | [\#30775](https://github.com/airbytehq/airbyte/pull/30775) | Increase async block size                                                                                                                                                         |
| 2.0.18      | 2023-09-27 | [\#30739](https://github.com/airbytehq/airbyte/pull/30739) | Fix column name collision detection                                                                                                                                               |
| 2.0.17      | 2023-09-26 | [\#30696](https://github.com/airbytehq/airbyte/pull/30696) | Attempt unsafe typing operations with an exception clause                                                                                                                         |
| 2.0.16      | 2023-09-22 | [\#30697](https://github.com/airbytehq/airbyte/pull/30697) | Improve resiliency to unclean exit during schema change                                                                                                                           |
| 2.0.15      | 2023-09-21 | [\#30640](https://github.com/airbytehq/airbyte/pull/30640) | Handle streams with identical name and namespace                                                                                                                                  |
| 2.0.14      | 2023-09-20 | [\#30069](https://github.com/airbytehq/airbyte/pull/30069) | Staging destination async                                                                                                                                                         |
| 2.0.13      | 2023-09-19 | [\#30592](https://github.com/airbytehq/airbyte/pull/30592) | Internal code changes                                                                                                                                                             |
| 2.0.12      | 2023-09-19 | [\#30319](https://github.com/airbytehq/airbyte/pull/30319) | Improved testing                                                                                                                                                                  |
| 2.0.11      | 2023-09-18 | [\#30551](https://github.com/airbytehq/airbyte/pull/30551) | GCS Staging is first loading method option                                                                                                                                        |
| 2.0.10      | 2023-09-15 | [\#30491](https://github.com/airbytehq/airbyte/pull/30491) | Improve error message display                                                                                                                                                     |
| 2.0.9       | 2023-09-14 | [\#30439](https://github.com/airbytehq/airbyte/pull/30439) | Fix a transient error                                                                                                                                                             |
| 2.0.8       | 2023-09-12 | [\#30364](https://github.com/airbytehq/airbyte/pull/30364) | Add log message                                                                                                                                                                   |
| 2.0.7       | 2023-08-29 | [\#29878](https://github.com/airbytehq/airbyte/pull/29878) | Internal code changes                                                                                                                                                             |
| 2.0.6       | 2023-09-05 | [\#29917](https://github.com/airbytehq/airbyte/pull/29917) | Improve performance by changing metadata error array construction from ARRAY_CONCAT to ARRAY_AGG                                                                                  |
| 2.0.5       | 2023-08-31 | [\#30020](https://github.com/airbytehq/airbyte/pull/30020) | Run typing and deduping tasks in parallel                                                                                                                                         |
| 2.0.4       | 2023-09-05 | [\#30117](https://github.com/airbytehq/airbyte/pull/30117) | Type and Dedupe at sync start and then every 6 hours                                                                                                                              |
| 2.0.3       | 2023-09-01 | [\#30056](https://github.com/airbytehq/airbyte/pull/30056) | Internal refactor, no behavior change                                                                                                                                             |
| 2.0.2       | 2023-09-01 | [\#30120](https://github.com/airbytehq/airbyte/pull/30120) | Improve performance on very wide streams by skipping SAFE_CAST on strings                                                                                                         |
| 2.0.1       | 2023-08-29 | [\#29972](https://github.com/airbytehq/airbyte/pull/29972) | Publish a new version to supersede old v2.0.0                                                                                                                                     |
| 2.0.0       | 2023-08-27 | [\#29783](https://github.com/airbytehq/airbyte/pull/29783) | Destinations V2                                                                                                                                                                   |
| 1.10.2      | 2023-08-24 | [\#29805](https://github.com/airbytehq/airbyte/pull/29805) | Destinations v2: Don't soft reset in migration                                                                                                                                    |
| 1.10.1      | 2023-08-23 | [\#29774](https://github.com/airbytehq/airbyte/pull/29774) | Destinations v2: Don't soft reset overwrite syncs                                                                                                                                 |
| 1.10.0      | 2023-08-21 | [\#29636](https://github.com/airbytehq/airbyte/pull/29636) | Destinations v2: Several Critical Bug Fixes (cursorless dedup, improved floating-point handling, improved special characters handling; improved error handling)                   |
| 1.9.1       | 2023-08-21 | [\#28687](https://github.com/airbytehq/airbyte/pull/28687) | Under the hood: Add dependency on Java CDK v0.0.1.                                                                                                                                |
| 1.9.0       | 2023-08-17 | [\#29560](https://github.com/airbytehq/airbyte/pull/29560) | Destinations v2: throw an error on disallowed column name prefixes                                                                                                                |
| 1.8.1       | 2023-08-17 | [\#29522](https://github.com/airbytehq/airbyte/pull/29522) | Migration BugFix - ensure raw dataset created                                                                                                                                     |
| 1.8.0       | 2023-08-17 | [\#29498](https://github.com/airbytehq/airbyte/pull/29498) | Fix checkpointing logic in GCS staging mode                                                                                                                                       |
| 1.7.8       | 2023-08-15 | [\#29461](https://github.com/airbytehq/airbyte/pull/29461) | Migration BugFix - ensure migration happens before table creation for GCS staging.                                                                                                |
| 1.7.7       | 2023-08-11 | [\#29381](https://github.com/airbytehq/airbyte/pull/29381) | Destinations v2: Add support for streams with no columns                                                                                                                          |
| 1.7.6       | 2023-08-04 | [\#28894](https://github.com/airbytehq/airbyte/pull/28894) | Destinations v2: Add v1 -> v2 migration Logic                                                                                                                                     |
| 1.7.5       | 2023-08-04 | [\#29106](https://github.com/airbytehq/airbyte/pull/29106) | Destinations v2: handle unusual CDC deletion edge case                                                                                                                            |
| 1.7.4       | 2023-08-04 | [\#29089](https://github.com/airbytehq/airbyte/pull/29089) | Destinations v2: improve special character handling in column names                                                                                                               |
| 1.7.3       | 2023-08-03 | [\#28890](https://github.com/airbytehq/airbyte/pull/28890) | Internal code updates; improved testing                                                                                                                                           |
| 1.7.2       | 2023-08-02 | [\#28976](https://github.com/airbytehq/airbyte/pull/28976) | Fix composite PK handling in v1 mode                                                                                                                                              |
| 1.7.1       | 2023-08-02 | [\#28959](https://github.com/airbytehq/airbyte/pull/28959) | Destinations v2: Fix CDC syncs in non-dedup mode                                                                                                                                  |
| 1.7.0       | 2023-08-01 | [\#28894](https://github.com/airbytehq/airbyte/pull/28894) | Destinations v2: Open up early access program opt-in                                                                                                                              |
| 1.6.0       | 2023-07-26 | [\#28723](https://github.com/airbytehq/airbyte/pull/28723) | Destinations v2: Change raw table dataset and naming convention                                                                                                                   |
| 1.5.8       | 2023-07-25 | [\#28721](https://github.com/airbytehq/airbyte/pull/28721) | Destinations v2: Handle cursor change across syncs                                                                                                                                |
| 1.5.7       | 2023-07-24 | [\#28625](https://github.com/airbytehq/airbyte/pull/28625) | Destinations v2: Limit Clustering Columns to 4                                                                                                                                    |
| 1.5.6       | 2023-07-21 | [\#28580](https://github.com/airbytehq/airbyte/pull/28580) | Destinations v2: Create dataset in user-specified location                                                                                                                        |
| 1.5.5       | 2023-07-20 | [\#28490](https://github.com/airbytehq/airbyte/pull/28490) | Destinations v2: Fix schema change detection in OVERWRITE mode when existing table is empty; other code refactoring                                                               |
| 1.5.4       | 2023-07-17 | [\#28382](https://github.com/airbytehq/airbyte/pull/28382) | Destinations v2: Schema Change Detection                                                                                                                                          |
| 1.5.3       | 2023-07-14 | [\#28345](https://github.com/airbytehq/airbyte/pull/28345) | Increment patch to trigger a rebuild                                                                                                                                              |
| 1.5.2       | 2023-07-05 | [\#27936](https://github.com/airbytehq/airbyte/pull/27936) | Internal scaffolding change for future development                                                                                                                                |
| 1.5.1       | 2023-06-30 | [\#27891](https://github.com/airbytehq/airbyte/pull/27891) | Revert bugged update                                                                                                                                                              |
| 1.5.0       | 2023-06-27 | [\#27781](https://github.com/airbytehq/airbyte/pull/27781) | License Update: Elv2                                                                                                                                                              |
| 1.4.6       | 2023-06-28 | [\#27268](https://github.com/airbytehq/airbyte/pull/27268) | Internal scaffolding change for future development                                                                                                                                |
| 1.4.5       | 2023-06-21 | [\#27555](https://github.com/airbytehq/airbyte/pull/27555) | Reduce image size                                                                                                                                                                 |
| 1.4.4       | 2023-05-25 | [\#26585](https://github.com/airbytehq/airbyte/pull/26585) | Small tweak in logs for clarity                                                                                                                                                   |
| 1.4.3       | 2023-05-17 | [\#26213](https://github.com/airbytehq/airbyte/pull/26213) | Fix bug in parsing file buffer config count                                                                                                                                       |
| 1.4.2       | 2023-05-10 | [\#25925](https://github.com/airbytehq/airbyte/pull/25925) | Testing update. Normalization tests are now done in the destination container.                                                                                                    |
| 1.4.1       | 2023-05-11 | [\#25993](https://github.com/airbytehq/airbyte/pull/25993) | Internal library update                                                                                                                                                           |
| 1.4.0       | 2023-04-29 | [\#25570](https://github.com/airbytehq/airbyte/pull/25570) | Internal library update. Bumping version to stay in sync with BigQuery-denormalized.                                                                                              |
| 1.3.4       | 2023-04-28 | [\#25588](https://github.com/airbytehq/airbyte/pull/25588) | Internal scaffolding change for future development                                                                                                                                |
| 1.3.3       | 2023-04-27 | [\#25346](https://github.com/airbytehq/airbyte/pull/25346) | Internal code cleanup                                                                                                                                                             |
| 1.3.1       | 2023-04-20 | [\#25097](https://github.com/airbytehq/airbyte/pull/25097) | Internal scaffolding change for future development                                                                                                                                |
| 1.3.0       | 2023-04-19 | [\#25287](https://github.com/airbytehq/airbyte/pull/25287) | Add parameter to configure the number of file buffers when GCS is used as the loading method                                                                                      |
| 1.2.20      | 2023-04-12 | [\#25122](https://github.com/airbytehq/airbyte/pull/25122) | Add additional data centers                                                                                                                                                       |
| 1.2.19      | 2023-03-29 | [\#24671](https://github.com/airbytehq/airbyte/pull/24671) | Fail faster in certain error cases                                                                                                                                                |
| 1.2.18      | 2023-03-23 | [\#24447](https://github.com/airbytehq/airbyte/pull/24447) | Set the Service Account Key JSON field to always_show: true so that it isn't collapsed into an optional fields section                                                            |
| 1.2.17      | 2023-03-17 | [\#23788](https://github.com/airbytehq/airbyte/pull/23788) | S3-Parquet: added handler to process null values in arrays                                                                                                                        |
| 1.2.16      | 2023-03-10 | [\#23931](https://github.com/airbytehq/airbyte/pull/23931) | Added support for periodic buffer flush                                                                                                                                           |
| 1.2.15      | 2023-03-10 | [\#23466](https://github.com/airbytehq/airbyte/pull/23466) | Changed S3 Avro type from Int to Long                                                                                                                                             |
| 1.2.14      | 2023-02-08 | [\#22497](https://github.com/airbytehq/airbyte/pull/22497) | Fixed table already exists error                                                                                                                                                  |
| 1.2.13      | 2023-01-26 | [\#20631](https://github.com/airbytehq/airbyte/pull/20631) | Added support for destination checkpointing with staging                                                                                                                          |
| 1.2.12      | 2023-01-18 | [\#21087](https://github.com/airbytehq/airbyte/pull/21087) | Wrap Authentication Errors as Config Exceptions                                                                                                                                   |
| 1.2.11      | 2023-01-18 | [\#21144](https://github.com/airbytehq/airbyte/pull/21144) | Added explicit error message if sync fails due to a config issue                                                                                                                  |
| 1.2.9       | 2022-12-14 | [\#20501](https://github.com/airbytehq/airbyte/pull/20501) | Report GCS staging failures that occur during connection check                                                                                                                    |
| 1.2.8       | 2022-11-22 | [\#19489](https://github.com/airbytehq/airbyte/pull/19489) | Added non-billable projects handle to check connection stage                                                                                                                      |
| 1.2.7       | 2022-11-11 | [\#19358](https://github.com/airbytehq/airbyte/pull/19358) | Fixed check method to capture mismatch dataset location                                                                                                                           |
| 1.2.6       | 2022-11-10 | [\#18554](https://github.com/airbytehq/airbyte/pull/18554) | Improve check connection method to handle more errors                                                                                                                             |
| 1.2.5       | 2022-10-19 | [\#18162](https://github.com/airbytehq/airbyte/pull/18162) | Improve error logs                                                                                                                                                                |
| 1.2.4       | 2022-09-26 | [\#16890](https://github.com/airbytehq/airbyte/pull/16890) | Add user-agent header                                                                                                                                                             |
| 1.2.3       | 2022-09-22 | [\#17054](https://github.com/airbytehq/airbyte/pull/17054) | Respect stream namespace                                                                                                                                                          |
| 1.2.1       | 2022-09-14 | [\#15668](https://github.com/airbytehq/airbyte/pull/15668) | (bugged, do not use) Wrap logs in AirbyteLogMessage                                                                                                                               |
| 1.2.0       | 2022-09-09 | [\#14023](https://github.com/airbytehq/airbyte/pull/14023) | (bugged, do not use) Cover arrays only if they are nested                                                                                                                         |
| 1.1.16      | 2022-09-01 | [\#16243](https://github.com/airbytehq/airbyte/pull/16243) | Fix Json to Avro conversion when there is field name clash from combined restrictions (`anyOf`, `oneOf`, `allOf` fields)                                                          |
| 1.1.15      | 2022-08-22 | [\#15787](https://github.com/airbytehq/airbyte/pull/15787) | Throw exception if job failed                                                                                                                                                     |
| 1.1.14      | 2022-08-03 | [\#14784](https://github.com/airbytehq/airbyte/pull/14784) | Enabling Application Default Credentials                                                                                                                                          |
| 1.1.13      | 2022-08-02 | [\#14801](https://github.com/airbytehq/airbyte/pull/14801) | Fix multiple log bindings                                                                                                                                                         |
| 1.1.12      | 2022-08-02 | [\#15180](https://github.com/airbytehq/airbyte/pull/15180) | Fix standard loading mode                                                                                                                                                         |
| 1.1.11      | 2022-06-24 | [\#14114](https://github.com/airbytehq/airbyte/pull/14114) | Remove "additionalProperties": false from specs for connectors with staging                                                                                                       |
| 1.1.10      | 2022-06-16 | [\#13852](https://github.com/airbytehq/airbyte/pull/13852) | Updated stacktrace format for any trace message errors                                                                                                                            |
| 1.1.9       | 2022-06-17 | [\#13753](https://github.com/airbytehq/airbyte/pull/13753) | Deprecate and remove PART_SIZE_MB fields from connectors based on StreamTransferManager                                                                                           |
| 1.1.8       | 2022-06-07 | [\#13579](https://github.com/airbytehq/airbyte/pull/13579) | Always check GCS bucket for GCS loading method to catch invalid HMAC keys.                                                                                                        |
| 1.1.7       | 2022-06-07 | [\#13424](https://github.com/airbytehq/airbyte/pull/13424) | Reordered fields for specification.                                                                                                                                               |
| 1.1.6       | 2022-05-15 | [\#12768](https://github.com/airbytehq/airbyte/pull/12768) | Clarify that the service account key json field is required on cloud.                                                                                                             |
| 1.1.5       | 2022-05-12 | [\#12805](https://github.com/airbytehq/airbyte/pull/12805) | Updated to latest base-java to emit AirbyteTraceMessage on error.                                                                                                                 |
| 1.1.4       | 2022-05-04 | [\#12578](https://github.com/airbytehq/airbyte/pull/12578) | In JSON to Avro conversion, log JSON field values that do not follow Avro schema for debugging.                                                                                   |
| 1.1.3       | 2022-05-02 | [\#12528](https://github.com/airbytehq/airbyte/pull/12528) | Update Dataset location field description                                                                                                                                         |
| 1.1.2       | 2022-04-29 | [\#12477](https://github.com/airbytehq/airbyte/pull/12477) | Dataset location is a required field                                                                                                                                              |
| 1.1.1       | 2022-04-15 | [\#12068](https://github.com/airbytehq/airbyte/pull/12068) | Fixed bug with GCS bucket conditional binding                                                                                                                                     |
| 1.1.0       | 2022-04-06 | [\#11776](https://github.com/airbytehq/airbyte/pull/11776) | Use serialized buffering strategy to reduce memory consumption.                                                                                                                   |
| 1.0.2       | 2022-03-30 | [\#11620](https://github.com/airbytehq/airbyte/pull/11620) | Updated spec                                                                                                                                                                      |
| 1.0.1       | 2022-03-24 | [\#11350](https://github.com/airbytehq/airbyte/pull/11350) | Improve check performance                                                                                                                                                         |
| 1.0.0       | 2022-03-18 | [\#11238](https://github.com/airbytehq/airbyte/pull/11238) | Updated spec and documentation                                                                                                                                                    |
| 0.6.12      | 2022-03-18 | [\#10793](https://github.com/airbytehq/airbyte/pull/10793) | Fix namespace with invalid characters                                                                                                                                             |
| 0.6.11      | 2022-03-03 | [\#10755](https://github.com/airbytehq/airbyte/pull/10755) | Make sure to kill children threads and stop JVM                                                                                                                                   |
| 0.6.8       | 2022-02-14 | [\#10256](https://github.com/airbytehq/airbyte/pull/10256) | Add `-XX:+ExitOnOutOfMemoryError` JVM option                                                                                                                                      |
| 0.6.6       | 2022-02-01 | [\#9959](https://github.com/airbytehq/airbyte/pull/9959)   | Fix null pointer exception from buffered stream consumer.                                                                                                                         |
| 0.6.6       | 2022-01-29 | [\#9745](https://github.com/airbytehq/airbyte/pull/9745)   | Integrate with Sentry.                                                                                                                                                            |
| 0.6.5       | 2022-01-18 | [\#9573](https://github.com/airbytehq/airbyte/pull/9573)   | BigQuery Destination : update description for some input fields                                                                                                                   |
| 0.6.4       | 2022-01-17 | [\#8383](https://github.com/airbytehq/airbyte/issues/8383) | Support dataset-id prefixed by project-id                                                                                                                                         |
| 0.6.3       | 2022-01-12 | [\#9415](https://github.com/airbytehq/airbyte/pull/9415)   | BigQuery Destination : Fix GCS processing of Facebook data                                                                                                                        |
| 0.6.2       | 2022-01-10 | [\#9121](https://github.com/airbytehq/airbyte/pull/9121)   | Fixed check method for GCS mode to verify if all roles assigned to user                                                                                                           |
| 0.6.1       | 2021-12-22 | [\#9039](https://github.com/airbytehq/airbyte/pull/9039)   | Added part_size configuration to UI for GCS staging                                                                                                                               |
| 0.6.0       | 2021-12-17 | [\#8788](https://github.com/airbytehq/airbyte/issues/8788) | BigQuery/BiqQuery denorm Destinations : Add possibility to use different types of GCS files                                                                                       |
| 0.5.1       | 2021-12-16 | [\#8816](https://github.com/airbytehq/airbyte/issues/8816) | Update dataset locations                                                                                                                                                          |
| 0.5.0       | 2021-10-26 | [\#7240](https://github.com/airbytehq/airbyte/issues/7240) | Output partitioned/clustered tables                                                                                                                                               |
| 0.4.1       | 2021-10-04 | [\#6733](https://github.com/airbytehq/airbyte/issues/6733) | Support dataset starting with numbers                                                                                                                                             |
| 0.4.0       | 2021-08-26 | [\#5296](https://github.com/airbytehq/airbyte/issues/5296) | Added GCS Staging uploading option                                                                                                                                                |
| 0.3.12      | 2021-08-03 | [\#3549](https://github.com/airbytehq/airbyte/issues/3549) | Add optional arg to make a possibility to change the BigQuery client's chunk\buffer size                                                                                          |
| 0.3.11      | 2021-07-30 | [\#5125](https://github.com/airbytehq/airbyte/pull/5125)   | Enable `additionalPropertities` in spec.json                                                                                                                                      |
| 0.3.10      | 2021-07-28 | [\#3549](https://github.com/airbytehq/airbyte/issues/3549) | Add extended logs and made JobId filled with region and projectId                                                                                                                 |
| 0.3.9       | 2021-07-28 | [\#5026](https://github.com/airbytehq/airbyte/pull/5026)   | Add sanitized json fields in raw tables to handle quotes in column names                                                                                                          |
| 0.3.6       | 2021-06-18 | [\#3947](https://github.com/airbytehq/airbyte/issues/3947) | Service account credentials are now optional.                                                                                                                                     |
| 0.3.4       | 2021-06-07 | [\#3277](https://github.com/airbytehq/airbyte/issues/3277) | Add dataset location option                                                                                                                                                       |

</details>
