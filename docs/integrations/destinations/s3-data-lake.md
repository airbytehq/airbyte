# S3 Data Lake

This page guides you through setting up the S3 Data Lake destination connector.

This connector is Airbyte's official support for the Iceberg protocol on S3. It writes the Iceberg table format to S3 or an S3-compatible storage backend using a supported Iceberg catalog.

## Prerequisites

The S3 Data Lake connector requires two things.

1. An S3 storage bucket or S3-compatible storage backend.
2. A supported Iceberg catalog. Currently, the connector supports these catalogs:

    - REST
    - AWS Glue
    - Nessie
    - Polaris

If you're using Airbyte Cloud and this destination uses IP-based access controls, add
Airbyte's [IP addresses](/platform/operating-airbyte/ip-allowlist) to your allowlist.

## Setup guide

Follow these steps to set up your S3 storage and Iceberg catalog permissions.

### S3 setup and permissions

S3 setup consists of creating an IAM policy and authenticating.

:::note
If you use S3-compatible storage instead of Amazon S3, set the **S3 Endpoint** field to your storage endpoint, for example `http://localhost:9000`. Leave this field empty for Amazon S3.
:::

#### Create an IAM policy

Create an IAM policy that grants access to your bucket. Later, you attach this policy to the IAM user or role that the connector authenticates as.

1. Open the [IAM console](https://console.aws.amazon.com/iam/home#home).
2. In the IAM dashboard, select **Policies** > **Create Policy**.
3. Select the **JSON** tab and paste the following JSON into the Policy editor. Substitute your own bucket name on the highlighted lines.

    ```json
    {
      "Version": "2012-10-17",
      "Statement": [
        {
          "Effect": "Allow",
          "Action": [
            "s3:GetObject*",
            "s3:PutObject",
            "s3:PutObjectAcl",
            "s3:DeleteObject",
            "s3:ListBucket*"
          ],
          "Resource": [
            // highlight-next-line
            "arn:aws:s3:::YOUR_BUCKET_NAME/*",
            // highlight-next-line
            "arn:aws:s3:::YOUR_BUCKET_NAME"
          ]
        }
      ]
    }
    ```

   :::note
   Object-level permissions alone aren't sufficient to authenticate. Include **bucket-level** permissions as provided in the preceding example.
   :::

4. Click **Next**, give your policy a descriptive name, then click **Create policy**.

#### Authenticate {#authentication-s3}

In the Airbyte destination form, enter the destination name, **S3 Bucket Name**, **S3 Bucket Region**, and **Warehouse Location**. If you use a custom S3 endpoint, also enter it in **S3 Endpoint**.

Under **AWS Authentication**, choose one of these methods:

| Method | What to enter | Supported catalogs |
| :--- | :--- | :--- |
| **Access Key** | **AWS Access Key ID** and **AWS Secret Access Key**, both required. Airbyte uses the pair for S3 and, if selected, AWS Glue. | Glue, Nessie, Polaris, REST |
| **IAM Role** | **Role ARN**, required. Airbyte assumes the role and uses its temporary credentials for both S3 and AWS Glue. | Glue |
| **Default AWS Credentials** | Nothing. Airbyte uses the AWS SDK's default credential chain, such as an instance profile, for both S3 and AWS Glue. This option is available only on self-managed open-source deployments. | Glue |

Select **Access Key** or **IAM Role** on Airbyte Cloud. Don't enter both an access key pair and a role.

After configuring AWS authentication, choose **Glue**, **Nessie**, **Polaris**, or **REST** under **Catalog Type** and complete its setup below. Nessie, Polaris, and REST use the AWS keys for S3; configure catalog authentication separately where applicable.

Existing destinations continue to read their saved AWS credentials without a migration. A Cloud destination that lacks an access key pair or a role must add one. If you select a method in **AWS Authentication** when editing an existing destination, it replaces the legacy credential selection. A legacy Glue configuration with both a role and keys continues to use the role until you select a method.

<details>
  <summary>Authenticate with an IAM user (Self-Managed or Cloud, with any catalog)</summary>

Use an existing or new [Access Key ID and Secret Access Key](https://docs.aws.amazon.com/general/latest/gr/aws-sec-cred-types.html).

1. In the IAM dashboard, click **Users**.

2. If you're using an existing IAM user, select that user, then click **Add permissions** > **Add permission**. If you're creating a new user, click **Add users**.

3. Click **Attach policies directly**, then check the box for your policy. Click **Next** > **Add permissions**.

4. Click the **Security credentials** tab > **Create access key**. The AWS console prompts you to select a use case and add optional tags to your access key.

5. Click **Create access key**. Take note of your keys.

6. In Airbyte, select **Access Key** under **AWS Authentication** and enter both keys.

</details>

<!-- env:cloud -->
<details>
<summary>Authenticate with an IAM role (Cloud with Glue catalog only)</summary>

:::note
S3 authentication with an IAM role is only available on the Cloud Pro and Enterprise Flex plans. It isn't available on the Standard or Plus plans. An Airbyte team member must enable it for your organization, so [contact the Sales team](https://airbyte.com/company/talk-to-sales) if you'd like to use this feature.
:::

1. In the IAM dashboard, click **Roles**, then **Create role**.

2. Choose the **Custom trust policy** trusted entity type, and paste in the following trust policy. It allows Airbyte's AWS user to assume this role, but only when Airbyte sends your Airbyte workspace ID as the external ID. You can find your workspace ID in the URL of your workspace page. Airbyte always sends the ID of the workspace that runs the sync, which prevents the "confused deputy" problem: other Airbyte workspaces can't use your role, even if they know its ARN.

    ```json
    {
        "Version": "2012-10-17",
        "Statement": [
            {
                "Effect": "Allow",
                "Principal": {
                    "AWS": "arn:aws:iam::094410056844:user/delegated_access_user"
                },
                "Action": "sts:AssumeRole",
                "Condition": {
                    "StringEquals": {
                        "sts:ExternalId": "{your-airbyte-workspace-id}"
                    }
                }
            }
        ]
    }
    ```

3. Click **Next**. On the **Add permissions** step, check the box for the policy you created earlier, then click **Next**.

4. Enter a name for the role, then click **Create role**. Open the role and take note of its ARN.

5. In Airbyte, select **IAM Role** under **AWS Authentication**, enter the **Role ARN**, and select **Glue** under **Catalog Type**.

</details>

<!-- /env:cloud -->

<!-- env:oss -->
On a self-managed deployment, **IAM Role** can use your connector pods' AWS identity to assume a role. The AWS SDK finds that identity through its [default credentials chain](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/credentials-chain.html), for example through IRSA, EKS Pod Identity, or an EC2 instance profile. Give that identity permission to call `sts:AssumeRole` on the target role, and configure the target role's trust policy to trust that identity. Attach the S3 and Glue permissions to the target role. Select **IAM Role** under **AWS Authentication**, enter the target **Role ARN**, and select **Glue** under **Catalog Type**.

If you instead provide the connector runtime with `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, and `AWS_ASSUME_ROLE_EXTERNAL_ID`, the connector uses those credentials to assume the role. Configure the target role's trust policy to require the external ID only when you're supplying one.
<!-- /env:oss -->

### Iceberg catalog setup and permissions

The rest of the setup process differs depending on the catalog you're using.

#### AWS Glue

1. Update the IAM policy you created previously to add a second statement granting Glue permissions. Glue actions require Glue resource ARNs, not S3 ARNs, so they must be in a separate statement.

    ```json
    {
      "Version": "2012-10-17",
      "Statement": [
        {
          "Effect": "Allow",
          "Action": [
            "s3:GetObject*",
            "s3:PutObject",
            "s3:PutObjectAcl",
            "s3:DeleteObject",
            "s3:ListBucket*"
          ],
          "Resource": [
            "arn:aws:s3:::YOUR_BUCKET_NAME/*",
            "arn:aws:s3:::YOUR_BUCKET_NAME"
          ]
        },
        // highlight-start
        {
          "Effect": "Allow",
          "Action": [
            "glue:TagResource",
            "glue:UnTagResource",
            "glue:BatchCreatePartition",
            "glue:BatchDeletePartition",
            "glue:BatchDeleteTable",
            "glue:BatchGetPartition",
            "glue:CreateDatabase",
            "glue:CreateTable",
            "glue:CreatePartition",
            "glue:DeletePartition",
            "glue:DeleteTable",
            "glue:GetDatabase",
            "glue:GetPartition",
            "glue:GetPartitions",
            "glue:GetTable",
            "glue:GetTables",
            "glue:UpdateDatabase",
            "glue:UpdatePartition",
            "glue:UpdateTable"
          ],
          "Resource": [
            "arn:aws:glue:*:*:catalog",
            "arn:aws:glue:*:*:database/*",
            "arn:aws:glue:*:*:table/*/*"
          ]
        }
        // highlight-end
      ]
    }
    ```

    :::tip
    To restrict Glue access to a specific region and account, replace the `*` wildcards in the Glue ARNs with your AWS region and account ID (for example, `arn:aws:glue:us-east-1:123456789012:catalog`).
    :::

2. Set the **warehouse location** option to `s3://<bucket name>/path/within/bucket`.

3. If you have an existing Glue table, and you want to replace that table with an Airbyte-managed Iceberg table, drop the Glue table. If you don't, you'll encounter the error `Input Glue table is not an iceberg table: <your table name>`.

   Dropping Glue tables from the console [may not immediately delete them](https://boto3.amazonaws.com/v1/documentation/api/latest/reference/services/glue/client/batch_delete_table.html). Either wait for AWS to finish their background processing, or use the AWS API to drop all table versions.

4. If you are using [AWS Lake Formation](https://docs.aws.amazon.com/lake-formation/), you must grant some permissions via Lake Formation:
    1. You must grant `Data location_access` on the S3 path.
    2. If you intend to have the connector create the database(s) on your behalf, you must also grant `Create database` on the catalog.
    3. (Advanced option) If you want to create the database(s) manually, and have the connector write into only those specific database(s), then you must grant `Create table, Describe` on the database(s).

#### Nessie

To authenticate with Nessie, do two things.

1. Set the URI of your Nessie catalog and an access token to authenticate to that catalog.

2. Set the **Warehouse location** option to `s3://<bucket name>/path/within/bucket`.

#### Polaris

To authenticate with Apache Polaris, follow these steps.

1. Set up your Polaris catalog and create a principal with the necessary permissions. Refer to the [Apache Polaris documentation](https://polaris.apache.org/) for detailed setup instructions.

2. When creating a principal in Polaris, you'll receive OAuth credentials (Client ID and Client Secret). Keep these credentials secure.

3. Grant the required privileges to your principal's catalog role. You can either:

   **Option A: Grant the broad `CATALOG_MANAGE_CONTENT` privilege** (recommended for simplicity):
    - This single privilege allows the connector to manage tables and namespaces in the catalog

   **Option B: Grant specific granular privileges**:
    - `TABLE_LIST` - List tables in a namespace
    - `TABLE_CREATE` - Create new tables
    - `TABLE_DROP` - Delete tables
    - `TABLE_READ_PROPERTIES` - Read table metadata
    - `TABLE_WRITE_PROPERTIES` - Update table metadata
    - `TABLE_WRITE_DATA` - Write data to tables
    - `NAMESPACE_LIST` - List namespaces
    - `NAMESPACE_CREATE` - Create new namespaces
    - `NAMESPACE_READ_PROPERTIES` - Read namespace metadata

4. In the Airbyte connector configuration, provide the following information:

    - **Polaris Server URI**: The base URL of your Polaris server. For example: `http://localhost:8181/api/catalog`
    - **Catalog Name**: The name of the catalog you created in Polaris (e.g., `quickstart_catalog`)
    - **Client ID**: The OAuth Client ID provided when creating the principal
    - **Client Secret**: The OAuth Client Secret provided when creating the principal
    - **OAuth Scope**: The scope to request when authenticating, in the format `PRINCIPAL_ROLE:<role_name>`. For example: `PRINCIPAL_ROLE:catalog_admin`
    - **OAuth2 Server URI**: The OAuth2 token endpoint, for example `https://polaris.example.com/oauth/tokens`. This field is optional today, but a future connector version requires it, so set it if you know it.
    - **Default namespace**: The namespace to be used for table identifiers when the destination namespace is set to "Destination-defined" or "Source-defined"

5. Set the **Warehouse location** option to `s3://<bucket name>/path/within/bucket`.

6. Ensure that your Polaris catalog has been configured with the appropriate storage credentials to access your S3 bucket.

#### REST

Enter the URI of your REST catalog and the default namespace.

## Supported sync modes

| Sync mode | Supported? |
| :--- | :--- |
| [Full Refresh - Overwrite](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-overwrite) | Yes |
| [Full Refresh - Append](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-append) | Yes |
| [Full Refresh - Overwrite + Deduped](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-overwrite-deduped) | Yes |
| [Incremental Sync - Append](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/incremental-append) | Yes |
| [Incremental Sync - Append + Deduped](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/incremental-append-deduped) | Yes |

## Output schema

### How Airbyte generates the Iceberg schema

In each stream, Airbyte maps top-level fields to Iceberg fields. Airbyte writes objects and unions as string columns containing serialized JSON. Arrays keep their structure: if the source schema declares the array's item type, Airbyte writes an Iceberg `list` column of the mapped item type. Arrays without a declared item type become string columns containing serialized JSON.

This is the full mapping between Airbyte types and Iceberg types.

| Airbyte type                           | Iceberg type                     |
|----------------------------------------|----------------------------------|
| Boolean                                | Boolean                          |
| Date                                   | Date                             |
| Integer                                | Long                             |
| Number                                 | Double (String for primary keys) |
| String                                 | String                           |
| Time with timezone*                    | Time                             |
| Time without timezone                  | Time                             |
| Timestamp with timezone*               | Timestamp with timezone          |
| Timestamp without timezone             | Timestamp without timezone       |
| Object                                 | String (JSON-serialized value)   |
| Array with a declared item type        | List of the mapped item type     |
| Array without a declared item type     | String (JSON-serialized value)   |
| Union                                  | String (JSON-serialized value)   |

*Airbyte converts the `time with timezone` and `timestamp with timezone` types to Coordinated Universal Time (UTC) before writing to the Iceberg file.

### Managing schema evolution

This connector never rewrites existing Iceberg data files. This means Airbyte can only handle specific source schema changes.

- Adding or removing a column
- Widening a column
- Changing the primary key

You have the following options to manage schema evolution.

- To handle unsupported schema changes automatically, use [Full Refresh - Overwrite](../../platform/using-airbyte/core-concepts/sync-modes/full-refresh-overwrite) as your [sync mode](../../platform/using-airbyte/core-concepts/sync-modes).
- To handle unsupported schema changes as they occur, wait for a sync to fail, then take action to restore it. Either:

    - Manually edit your table schema in Iceberg directly.
    - [Refresh](../../platform/operator-guides/refreshes) your connection in Airbyte.
    - [Clear](../../platform/operator-guides/clear) your connection in Airbyte.

### Naming

Like most Airbyte destination connectors, the S3 Data Lake connector may modify identifiers (stream name/namespace, column names) for compatibility with the destination.

In particular, when using AWS Glue, the connector will:

- Lowercase all stream [table names and namespaces](https://docs.aws.amazon.com/glue/latest/webapi/API_Table.html)
- Change any non-alphanumeric character in a table name/namespace to an [underscore](https://docs.aws.amazon.com/glue/latest/dg/define-database.html) for compatibility with Athena

### Column names

By default, column names are written to Iceberg exactly as they appear in the source (for example `Foo.Bar` or `userId`). Some query engines cannot read tables with mixed-case or special-character column names through a Glue catalog.

Enable the **Normalize Column Names** option to normalize every column name before it is written. The connector applies these rules, in order:

1. Removes accents and other combining marks (`café` becomes `cafe`).
2. Replaces whitespace and every character other than a letter, digit, or underscore with an underscore (`Foo.Bar` becomes `Foo_Bar`).
3. Converts the name to lowercase (`Foo_Bar` becomes `foo_bar`).
4. Prefixes the result with an underscore if it's one of these SQL reserved words, which common query engines reject as unquoted column names: `constraint`, `current_date`, `current_time`, `current_timestamp`, `current_user`, `localtime`, `localtimestamp`. For example, `CURRENT_DATE` becomes `_current_date`.

Names that normalize to the same value are made unique with a numeric suffix (`ID` and `id` become `id` and `id_1`). Airbyte's own `_airbyte_*` columns already satisfy these rules and are never renamed. The option applies to every catalog type and only affects top-level column names, not the keys inside JSON-serialized object columns.

:::caution Changing the option on an existing connection
Enabling **Normalize Column Names** on a connection whose tables already exist changes the column names of those tables. The connector refuses to sync until you [clear the stream's data](../../platform/operator-guides/clear) and run a full refresh, which recreates the table with the new column names. Clear the affected streams before disabling the option as well.
:::

## Deduplication

This connector uses a merge-on-read strategy to support deduplication.

- Airbyte translates the stream's primary keys to Iceberg's [identifier columns](https://iceberg.apache.org/spec/#identifier-field-ids).
- An "upsert" is an [equality-based delete](https://iceberg.apache.org/spec/#equality-delete-files) on that row's primary key, followed by an insertion of the new data.

### Number-type primary keys

When a primary key field has the Airbyte `Number` type, the connector stores it as an Iceberg `StringType` instead of `DoubleType`. This preserves deduplication correctness (Iceberg identifier fields don't support `DoubleType`), but means that ordering and comparison on these columns is lexicographic, not numeric (e.g., `"9" > "10"`). Downstream queries that assume numeric comparison on these fields may need adjustment.

### Assumptions about primary keys

The S3 Data Lake connector assumes that one of two things is true:

- The source never emits the same primary key twice in a single sync attempt.
- If the source emits the same primary key multiple times in a single attempt, it always emits those records in cursor order from oldest to newest.

If these conditions aren't met, you may see inaccurate data in Iceberg in the form of older records taking precedence over newer records. If this happens, use append or overwrite as your [sync modes](../../platform/using-airbyte/core-concepts/sync-modes/).

An unknown number of API sources have streams that don't meet these conditions. Airbyte knows [Stripe](../sources/stripe) and [Monday](../sources/monday) don't, but there are probably others.

## Branching and data availability

Iceberg supports [Git-like semantics](https://iceberg.apache.org/docs/latest/branching/) over your data. This connector leverages those semantics to provide resilient syncs.

New destinations use the `main` branch. Existing destinations with a saved custom branch continue to use that branch.

- In each sync, each microbatch creates a new snapshot.

- During truncate syncs, the connector writes the refreshed data to a unique `airbyte_staging_<uuid>` branch and replaces the `main` branch with that staging branch at the end of a successful sync. Since most query engines target the `main` branch, people can query your data until the end of a truncate sync, at which point it's atomically swapped to the new version. The connector removes the staging branch after a successful promotion, and preserves it after failed syncs so retries can recover staged data.

### Branch replacement

At the end of stream sync, we replace the current `main` branch with the unique staging branch we were working on. We intentionally avoid fast-forwarding to better handle potential compaction issues.
**Important Warning**: Any changes made to the `main` branch outside of Airbyte's operations after a sync begins will be lost during this process.

## Compaction

:::caution
**Do not run compaction during a truncate refresh sync to prevent data loss.**
During a truncate refresh sync, the system deletes all files that don't belong to the latest generation. This includes:

- Files without generation IDs (compacted files)
- Files from previous generations

If compaction runs simultaneously with the sync, it will delete files from the current generation, causing data loss. The system identifies generations by parsing file names for generation IDs.
:::

## Considerations and limitations

This section documents known considerations and limitations about how this Iceberg destination interacts with other products.

### Snowflake

Airbyte uses Iceberg row-level deletes to mark older versions of records as outdated. If you're using Iceberg tables for Snowflake, Snowflake doesn't recognize native Iceberg row-level deletes for Iceberg tables with external catalogs like Glue ([see Snowflake's docs](https://docs.snowflake.com/en/user-guide/tables-iceberg#considerations-and-limitations)). As a result, your query results return all versions of a record.

For example, the following table contains three versions of the 'Alice' record.

| `id` | `name` | `updated_at`     | `_airbyte_extracted_at` |
|:-----|:-------|:-----------------|:------------------------|
| 1    | Alice  | 2024-03-01 10:00 | 2024-03-01 10:10        |
| 1    | Alice  | 2024-03-02 12:00 | 2024-03-02 12:10        |
| 1    | Alice  | 2024-03-03 14:00 | 2024-03-03 14:10        |

To mitigate this, generate a flag to detect outdated records. Airbyte generates an `airbyte_extracted_at` [metadata field](../../platform/understanding-airbyte/airbyte-metadata-fields) that assists with this.

```sql
row_number() over (partition by {primary_key} order by {cursor}, _airbyte_extracted_at)) != 1 OR _ab_cdc_deleted_at IS NOT NULL as is_outdated;
```

Now, you can identify the latest version of the 'Alice' record by querying whether `is_outdated` is false.

| `id` | `name` | `updated_at`     | `_airbyte_extracted_at` | `row_number` | `is_outdated` |
|:-----|:-------|:-----------------|:------------------------|--------------|---------------|
| 1    | Alice  | 2024-03-01 10:00 | 2024-03-01 10:10        | 3            | True          |
| 1    | Alice  | 2024-03-02 12:00 | 2024-03-02 12:10        | 2            | True          |
| 1    | Alice  | 2024-03-03 14:00 | 2024-03-03 14:10        | 1            | False         |

## Namespace support

This destination supports [namespaces](https://docs.airbyte.com/platform/using-airbyte/core-concepts/namespaces).

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| :------------ | :----------- | :----------------------------------------------------------- | :---------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 0.5.1 | 2026-12-10 | [94332](https://github.com/airbytehq/airbyte/pull/94332) | On Airbyte Cloud, ignore S3 ACL and grant settings supplied by REST and Polaris catalogs. |
| 0.5.0 | 2026-12-10 | [94261](https://github.com/airbytehq/airbyte/pull/94261) | Add an AWS Authentication section with access keys, an IAM role for Glue, or default credentials for self-managed Glue. Allow the default chain to bootstrap Glue role assumption only on self-managed deployments. Pin REST and Polaris S3 credentials on Cloud. New destinations use the `main` branch; existing credentials and branch settings are still read. |
| 0.4.4 | 2026-12-10 | [94377](https://github.com/airbytehq/airbyte/pull/94377) | Upgrade to Bulk CDK 1.2.3: stop logging environment variable values from the test harness and redact credentials in config `toString()`. |
| 0.4.3 | 2026-11-20 | [94022](https://github.com/airbytehq/airbyte/pull/94022) | Update base image to java-connector-base 2.0.6 |
| 0.4.2 | 2026-10-22 | [89644](https://github.com/airbytehq/airbyte/pull/89644) | Upgrade to Bulk CDK 1.1.9: fix critical CVEs in Apache MINA (mina-core 2.0.31), MINA SSHD 2.20.0 and BouncyCastle 1.86; netty 4.1.139, Hadoop 3.4.3, Parquet 1.18.1; AWS SDK 2.57.2; drop Jetty from the Hadoop client. |
| 0.4.1 | 2026-10-09 | [87621](https://github.com/airbytehq/airbyte/pull/87621) | Upgrade to Bulk CDK 1.1.1. |
| 0.4.0 | 2026-09-15 | [85827](https://github.com/airbytehq/airbyte/pull/85827) | Add `normalize_column_names` option: lowercase column names, replace non-alphanumeric characters with underscores, and prefix SQL reserved keywords. |
| 0.3.53 | 2026-08-24 | [84994](https://github.com/airbytehq/airbyte/pull/84994) | Upgrade to Bulk CDK 1.0.25. |
| 0.3.52 | 2026-06-23 | [80349](https://github.com/airbytehq/airbyte/pull/80349) | Remove awssdk:bundle fat jar to fix OOMKilled during CHECK operations |
| 0.3.51 | 2026-06-15 | [79123](https://github.com/airbytehq/airbyte/pull/79123) | Update Apache Iceberg dependencies. |
| 0.3.50 | 2026-06-08 | [79112](https://github.com/airbytehq/airbyte/pull/79112) | Use unique staging branches and clean them up after each sync. |
| 0.3.49 | 2026-05-20 | [78232](https://github.com/airbytehq/airbyte/pull/78232) | Upgrade CDK to 1.0.13 |
| 0.3.48 | 2026-05-04 | [77677](https://github.com/airbytehq/airbyte/pull/77677) | Add configurable flush batch size for aggregate publishing. |
| 0.3.47 | 2026-04-17 | [76410](https://github.com/airbytehq/airbyte/pull/76410) | Upgrade CDK to 1.0.9. |
| 0.3.46 | 2026-03-30 | [75628](https://github.com/airbytehq/airbyte/pull/75628) | Upgrade CDK to 1.0.7: fix sort order handling during schema evolution. |
| 0.3.45 | 2026-03-13 | [74326](https://github.com/airbytehq/airbyte/pull/74326) | Upgrade CDK to 1.0.5: Number-type primary keys are now stored as String (enabling dedup on numeric PKs); fix schema evolution when replacing identifier columns |
| 0.3.44 | 2026-02-09 | [72848](https://github.com/airbytehq/airbyte/pull/72848) | Enable Speed. |
| 0.3.43 | 2026-01-30 | [72482](https://github.com/airbytehq/airbyte/pull/72482) | Release on dataflow. |
| 0.3.43-rc.1 | 2026-01-29 | [72443](https://github.com/airbytehq/airbyte/pull/72443) | Update to dataflow. |
| 0.3.42 | 2026-01-12 | [70205](https://github.com/airbytehq/airbyte/pull/70205) | Implement support for scope and OAuth server URI attributes for Polaris catalog |
| 0.3.41 | 2025-11-07 | [69232](https://github.com/airbytehq/airbyte/pull/69232) | Upgrade to Bulk CDK 0.1.69. Changes to handle changes in commit patterns |
| 0.3.40 | 2025-11-05 | [69133](https://github.com/airbytehq/airbyte/pull/69133) | Upgrade to Bulk CDK 0.1.61. |
| 0.3.39 | 2025-10-15 | [68108](https://github.com/airbytehq/airbyte/pull/68108) | Implement Polaris support |
| 0.3.38 | 2025-10-07 | [67005](https://github.com/airbytehq/airbyte/pull/67005) | Fix: Treat empty string role_arn as null to prevent misleading config errors |
| 0.3.37 | 2025-10-07 | [67150](https://github.com/airbytehq/airbyte/pull/67150) | Fix check operation to use unique table names, preventing conflicts with stale metadata and concurrent operations |
| 0.3.36 | 2025-09-25 | [66711](https://github.com/airbytehq/airbyte/pull/66711) | CHECK operation uses configured default dataset instead of `airbyte_test_namespace` |
| 0.3.35 | 2025-07-23 | [63746](https://github.com/airbytehq/airbyte/pull/63746) | Remove unnecessary properties from table |
| 0.3.34 | 2025-07-15 | [62952](https://github.com/airbytehq/airbyte/pull/62952) | Update CDK version |
| 0.3.33 | 2025-07-11 | [62888](https://github.com/airbytehq/airbyte/pull/62888) | Update CDK version to handle compaction issue when deleting files in a truncate refresh scenario |
| 0.3.32 | 2025-07-08 | [62852](https://github.com/airbytehq/airbyte/pull/62852) | Fix metadata (revert accidental archiving) |
| 0.3.31 | 2025-07-07 | [62835](https://github.com/airbytehq/airbyte/pull/62835) | Pin to latest CDK version 0.522 |
| 0.3.30 | 2025-07-07 | [62105](https://github.com/airbytehq/airbyte/pull/62105) | ReplaceBranch to staging from main instead of fast forwarding |
| 0.3.29 | 2025-06-13 | [61588](https://github.com/airbytehq/airbyte/pull/61588) | ~~Publish version to account for possible duplicate publishing in pipeline. Noop change.~~ WARNING: THIS HAS A BUG. DO NOT USE. |
| 0.3.28 | 2025-05-07 | [59710](https://github.com/airbytehq/airbyte/pull/59710) | CDK backpressure bugfix |
| 0.3.27 | 2025-04-21 | [58146](https://github.com/airbytehq/airbyte/pull/58146) | Upgrade to latest CDK |
| 0.3.26 | 2025-04-17 | [58104](https://github.com/airbytehq/airbyte/pull/58104) | Chore: Now passing a string around for the region |
| 0.3.25 | 2025-04-16 | [58085](https://github.com/airbytehq/airbyte/pull/58085) | Internal refactoring |
| 0.3.24 | 2025-03-27 | [56435](https://github.com/airbytehq/airbyte/pull/56435) | Bug fix: Correctly handle non-positive numbers. |
| 0.3.23 | 2025-03-25 | [56395](https://github.com/airbytehq/airbyte/pull/56395) | Bug fix: Correctly coerce values inside nested arrays. |
| 0.3.22 | 2025-03-24 | [56355](https://github.com/airbytehq/airbyte/pull/56355) | Upgrade to airbyte/java-connector-base:2.0.1 to be M4 compatible. |
| 0.3.21      | 2025-03-22 | [\#56347](https://github.com/airbytehq/airbyte/pull/56347) | Bugfix: stream start does not always await iceberg setup                                                                                                        |
| 0.3.20      | 2025-03-24 | [\#55849](https://github.com/airbytehq/airbyte/pull/55849) | Internal refactoring                                                                                                                                            |
| 0.3.19      | 2025-03-19 | [\#55798](https://github.com/airbytehq/airbyte/pull/55798) | CDK: Typing improvements                                                                                                                                        |
| 0.3.18      | 2025-03-18 | [\#55811](https://github.com/airbytehq/airbyte/pull/55811) | CDK: Pass DestinationStream around vs Descriptor                                                                                                                |
| 0.3.17      | 2025-03-13 | [\#55737](https://github.com/airbytehq/airbyte/pull/55737) | CDK: Pass DestinationRecordRaw around instead of DestinationRecordAirbyteValue                                                                                  |
| 0.3.16      | 2025-03-13 | [\#55755](https://github.com/airbytehq/airbyte/pull/55755) | Exclude number fields from identifier fields                                                                                                                    |
| 0.3.15      | 2025-02-28 | [\#54724](https://github.com/airbytehq/airbyte/pull/54724) | Certify connector                                                                                                                                               |
| 0.3.14      | 2025-02-14 | [\#53241](https://github.com/airbytehq/airbyte/pull/53241) | New CDK interface; perf improvements, skip initial record staging                                                                                               |
| 0.3.13      | 2025-02-14 | [\#53697](https://github.com/airbytehq/airbyte/pull/53697) | Internal refactor                                                                                                                                               |
| 0.3.12      | 2025-02-12 | [\#53170](https://github.com/airbytehq/airbyte/pull/53170) | Improve documentation, tweak error handling of invalid schema evolution                                                                                         |
| 0.3.11      | 2025-02-12 | [\#53216](https://github.com/airbytehq/airbyte/pull/53216) | Support arbitrary schema change in overwrite / truncate refresh / clear sync                                                                                    |
| 0.3.10      | 2025-02-11 | [\#53622](https://github.com/airbytehq/airbyte/pull/53622) | Enable the Nessie integration tests                                                                                                                             |
| 0.3.9       | 2025-02-10 | [\#53165](https://github.com/airbytehq/airbyte/pull/53165) | Very basic usability improvements and documentation                                                                                                             |
| 0.3.8       | 2025-02-10 | [\#52666](https://github.com/airbytehq/airbyte/pull/52666) | Change the chunk size to 1.5Gb                                                                                                                                  |
| 0.3.7       | 2025-02-07 | [\#53141](https://github.com/airbytehq/airbyte/pull/53141) | Adding integration tests around the Rest catalog                                                                                                                |
| 0.3.6       | 2025-02-06 | [\#53172](https://github.com/airbytehq/airbyte/pull/53172) | Internal refactor                                                                                                                                               |
| 0.3.5       | 2025-02-06 | [\#53164](https://github.com/airbytehq/airbyte/pull/53164) | Improve error message on null primary key in dedup mode                                                                                                         |
| 0.3.4       | 2025-02-05 | [\#53173](https://github.com/airbytehq/airbyte/pull/53173) | Tweak spec wording                                                                                                                                              |
| 0.3.3       | 2025-02-05 | [\#53176](https://github.com/airbytehq/airbyte/pull/53176) | Fix time_with_timezone handling (values are now adjusted to UTC)                                                                                                |
| 0.3.2       | 2025-02-04 | [\#52690](https://github.com/airbytehq/airbyte/pull/52690) | Handle special characters in stream name/namespace when using AWS Glue                                                                                          |
| 0.3.1       | 2025-02-03 | [\#52633](https://github.com/airbytehq/airbyte/pull/52633) | Fix dedup                                                                                                                                                       |
| 0.3.0       | 2025-01-31 | [\#52639](https://github.com/airbytehq/airbyte/pull/52639) | Make the database/namespace a required field                                                                                                                    |
| 0.2.23      | 2025-01-27 | [\#51600](https://github.com/airbytehq/airbyte/pull/51600) | Internal refactor                                                                                                                                               |
| 0.2.22      | 2025-01-22 | [\#52081](https://github.com/airbytehq/airbyte/pull/52081) | Implement support for REST catalog                                                                                                                              |
| 0.2.21      | 2025-01-27 | [\#52564](https://github.com/airbytehq/airbyte/pull/52564) | Fix crash on stream with 0 records                                                                                                                              |
| 0.2.20      | 2025-01-23 | [\#52068](https://github.com/airbytehq/airbyte/pull/52068) | Add support for default namespace (/database name)                                                                                                              |
| 0.2.19      | 2025-01-16 | [\#51595](https://github.com/airbytehq/airbyte/pull/51595) | Clarifications in connector config options                                                                                                                      |
| 0.2.18      | 2025-01-15 | [\#51042](https://github.com/airbytehq/airbyte/pull/51042) | Write structs as JSON strings instead of Iceberg structs.                                                                                                       |
| 0.2.17      | 2025-01-14 | [\#51542](https://github.com/airbytehq/airbyte/pull/51542) | New identifier fields should be marked as required.                                                                                                             |
| 0.2.16      | 2025-01-14 | [\#51538](https://github.com/airbytehq/airbyte/pull/51538) | Update identifier fields if incoming fields are different than existing ones                                                                                    |
| 0.2.15      | 2025-01-14 | [\#51530](https://github.com/airbytehq/airbyte/pull/51530) | Set AWS region for S3 bucket for nessie catalog                                                                                                                 |
| 0.2.14      | 2025-01-14 | [\#50413](https://github.com/airbytehq/airbyte/pull/50413) | Update existing table schema based on the incoming schema                                                                                                       |
| 0.2.13      | 2025-01-14 | [\#50412](https://github.com/airbytehq/airbyte/pull/50412) | Implement logic to determine super types between iceberg types                                                                                                  |
| 0.2.12      | 2025-01-10 | [\#50876](https://github.com/airbytehq/airbyte/pull/50876) | Add support for AWS instance profile auth                                                                                                                       |
| 0.2.11      | 2025-01-10 | [\#50971](https://github.com/airbytehq/airbyte/pull/50971) | Internal refactor in AWS auth flow                                                                                                                              |
| 0.2.10      | 2025-01-09 | [\#50400](https://github.com/airbytehq/airbyte/pull/50400) | Add S3DataLakeTypesComparator                                                                                                                                   |
| 0.2.9       | 2025-01-09 | [\#51022](https://github.com/airbytehq/airbyte/pull/51022) | Rename all classes and files from Iceberg V2                                                                                                                    |
| 0.2.8       | 2025-01-09 | [\#51012](https://github.com/airbytehq/airbyte/pull/51012) | Rename/Cleanup package from Iceberg V2                                                                                                                          |
| 0.2.7       | 2025-01-09 | [\#50957](https://github.com/airbytehq/airbyte/pull/50957) | Add support for GLUE RBAC (Assume role)                                                                                                                         |
| 0.2.6       | 2025-01-08 | [\#50991](https://github.com/airbytehq/airbyte/pull/50991) | Initial public release.                                                                                                                                         |

</details>
