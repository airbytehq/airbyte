# Google Drive

This page contains the setup guide and reference information for the Google Drive source connector.

:::info
The Google Drive source connector pulls data from a single folder in Google Drive. Subfolders are recursively included in the sync. All files in the specified folder and all sub folders will be considered.
:::

## Prerequisites

- Drive folder link - The link to the Google Drive folder you want to sync files from (includes files located in subfolders)
<!-- env:cloud -->
- **For Airbyte Cloud:** A Google Workspace user with access to the Google Drive folder
  <!-- /env:cloud -->
  <!-- env:oss -->
- **For Airbyte Open Source:**
  - A GCP project
  - Enable the Google Drive API in your GCP project
  - Service Account Key with access to the Google Drive folder you want to replicate
  <!-- /env:oss -->

## Setup guide

The Google Drive source connector supports authentication via either OAuth or Service Account Key Authentication.

<!-- env:cloud -->

For **Airbyte Cloud** users, we highly recommend using OAuth, as it significantly simplifies the setup process and allows you to authenticate [directly from the Airbyte UI](#set-up-the-google-drive-source-connector-in-airbyte).

<!-- /env:cloud -->

<!-- env:oss -->

For **Airbyte Open Source** users, we recommend using Service Account Key Authentication. Follow the steps below to create a service account, generate a key, and enable the Google Drive API.

:::note
If you prefer to use OAuth for authentication with **Airbyte Open Source**, you can follow [Google's OAuth instructions](https://developers.google.com/identity/protocols/oauth2) to create an authentication app. Be sure to set the scopes to `https://www.googleapis.com/auth/drive.readonly`. If you also plan to sync the **Files Permissions** or **Identities** streams, include the additional Admin SDK scopes listed in [Replicate Permissions ACL](#replicate-permissions-acl). You will need to obtain your client ID, client secret, and refresh token for the connector setup.
:::

### Set up the service account key (Airbyte Open Source)

#### Create a service account

1. Open the [Service Accounts page](https://console.cloud.google.com/projectselector2/iam-admin/serviceaccounts) in your Google Cloud console.
2. Select an existing project, or create a new project.
3. At the top of the page, click **+ Create service account**.
4. Enter a name and description for the service account, then click **Create and Continue**.
5. Under **Service account permissions**, select the roles to grant to the service account, then click **Continue**. We recommend the **Viewer** role.

#### Generate a key

1. Go to the [API Console/Credentials](https://console.cloud.google.com/apis/credentials) page and click on the email address of the service account you just created.
2. In the **Keys** tab, click **+ Add key**, then click **Create new key**.
3. Select **JSON** as the Key type. This will generate and download the JSON key file that you'll use for authentication. Click **Continue**.

#### Enable the Google Drive API

1. Go to the [API Console/Library](https://console.cloud.google.com/apis/library) page.
2. Make sure you have selected the correct project from the top.
3. Find and select the **Google Drive API**.
4. Click **ENABLE**.

If your folder is viewable by anyone with its link, no further action is needed. If not, give your service account access to your folder by selecting it in Google Drive, clicking **Share**, and adding the service account's email address (the `client_email` value in your JSON key) with **Viewer** permission. See [Google's sharing instructions](https://support.google.com/drive/answer/7166529) for details.

<!-- /env:oss -->

### Set up the Google Drive source connector in Airbyte

To set up Google Drive as a source in Airbyte Cloud:

1. [Log in to your Airbyte Cloud](https://cloud.airbyte.com/workspaces) or Airbyte Open Source account.
2. In the left navigation bar, click **Sources**. In the top-right corner, click **+ New source**.
3. Find and select **Google Drive** from the list of available sources.
4. For **Source name**, enter a name to help you identify this source.
5. Select your authentication method:

<!-- env:cloud -->

#### For Airbyte Cloud

- **(Recommended)** Select **Authenticate via Google (OAuth)** from the Authentication dropdown, click **Sign in with Google** and complete the authentication workflow.

<!-- /env:cloud -->
<!-- env:oss -->

#### For Airbyte Open Source

- **(Recommended)** Select **Service Account Key Authentication** from the dropdown and enter your Google Cloud service account key in JSON format:

  ```js
  { "type": "service_account", "project_id": "YOUR_PROJECT_ID", "private_key_id": "YOUR_PRIVATE_KEY", ... }
  ```

- To authenticate your Google account via OAuth, select **Authenticate via Google (OAuth)** from the dropdown and enter your Google application's client ID, client secret, and refresh token.

<!-- /env:oss -->

6. For **Folder Link**, enter the link to the Google Drive folder. To get the link, navigate to the folder you want to sync in the Google Drive UI, and copy the current URL. The link usually looks like `https://drive.google.com/drive/folders/MY-FOLDER-ID`, but other Drive folder URLs work too, such as `https://drive.google.com/drive/u/0/folders/MY-FOLDER-ID`. To sync everything in the account's My Drive instead of one folder, use `https://drive.google.com/drive/my-drive`.
7. Under **The list of streams to sync**, add at least one stream. For each stream, enter a **Name** and select a **Format** (see [File Format Settings](#file-format-settings)). Use **Globs** to choose which files belong to the stream (see [Path Patterns](#path-patterns)). Globs defaults to `**`, which matches every file in the folder and its subfolders.
8. Configure the optional **Start Date** parameter that marks a starting date and time in UTC for data replication. Any files that have _not_ been modified since this specified date/time will _not_ be replicated. Use the provided datepicker (recommended) or enter the desired date programmatically in the format `YYYY-MM-DDTHH:mm:ssZ`. Leaving this field blank will replicate data from all files that match the stream's **Globs**.
9. (Optional) To skip files in the Google Drive trash, enable **Exclude Trashed Files**. See [Trashed files](#trashed-files).
10. Click **Set up source** and wait for the tests to complete.

## Supported sync modes

The Google Drive source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

| Feature                                        | Supported? |
| :--------------------------------------------- | :--------- |
| Full Refresh Sync                              | Yes        |
| Incremental Sync                               | Yes        |
| Replicate Incremental Deletes                  | No         |
| Replicate Multiple Files \(pattern matching\)  | Yes        |
| Replicate Multiple Streams \(distinct tables\) | Yes        |
| Namespaces                                     | No         |

## Trashed files

The Google Drive API returns files in the trash unless a request filters them out, so by default the connector syncs trashed files the same way as any other file in the folder.

To skip them, enable **Exclude Trashed Files**. The connector then ignores trashed files, the contents of trashed folders, and any subfolders of a trashed folder. This setting applies to every delivery method, including **Copy Raw Files** and the **Files Permissions** stream of **Replicate Permissions ACL**. It doesn't affect the **Identities** stream.

The connector doesn't replicate deletes, so excluding a file doesn't remove records that earlier syncs already wrote to the destination. This applies both when you turn on the setting and when someone trashes a file later. To remove those records, run a [refresh that removes records](/platform/operator-guides/refreshes), or use a Full Refresh | Overwrite sync mode, which replaces the destination data on every sync.

## Path Patterns

Path patterns use [wcmatch.glob](https://facelessuser.github.io/wcmatch/glob/) syntax with the `GLOBSTAR` and `SPLIT` flags enabled.

This connector can sync multiple files by using glob-style patterns, rather than requiring a specific path for every file. This enables:

- Referencing many files with just one pattern, e.g. `**` would indicate every file in the folder.
- Referencing future files that don't exist yet \(and therefore don't have a specific path\).

You must provide a path pattern. You can also provide many patterns split with \| for more complex directory layouts.

:::tip
When your folder contains multiple file types, use glob patterns to select only the files that match your configured format. For example, if your folder contains both CSV files and PDFs, and you've configured the connector to parse CSV files, use a pattern like `**/*.csv` to ensure only CSV files are processed. Without this filtering, the connector will attempt to parse all matched files as the configured format, which can cause parsing errors for incompatible file types.
:::

Each path pattern is a reference from the _root_ of the folder, so don't include the root folder name itself in the pattern\(s\).

Some example patterns:

- `**` : match everything. (Warning: see the tip above regarding using this glob with folders containing multiple file types.)
- `**/*.csv` : match all files with specific extension.
- `myFolder/**/*.csv` : match all csv files anywhere under myFolder.
- `*/**` : match everything at least one folder deep. (Warning: see the tip above regarding using this glob with folders containing multiple file types.)
- `*/*/*/**` : match everything at least three folders deep. (Warning: see the tip above regarding using this glob with folders containing multiple file types.)
- `**/file.*|**/file` : match every file called "file" with any extension \(or no extension\).
- `x/*/y/*` : match all files that sit in sub-folder x -&gt; any folder -&gt; folder y. (Warning: see the tip above regarding using this glob with folders containing multiple file types.)
- `**/prefix*.csv` : match all csv files with specific prefix.
- `**/prefix*.parquet` : match all parquet files with specific prefix.

Let's look at a specific example, matching the following folder layout (`MyFolder` is the folder specified in the connector config as the root folder, which the patterns are relative to):

```text
MyFolder
    -> log_files
    -> some_table_files
        -> part1.csv
        -> part2.csv
    -> images
    -> more_table_files
        -> part3.csv
    -> extras
        -> misc
            -> another_part1.csv
```

We want to pick up part1.csv, part2.csv and part3.csv \(excluding another_part1.csv for now\). We could do this a few different ways:

- We could pick up every csv file called "partX" with the single pattern `**/part*.csv`.
- To be a bit more robust, we could use the dual pattern `some_table_files/*.csv|more_table_files/*.csv` to pick up relevant files only from those exact folders.
- We could achieve the above in a single pattern by using the pattern `*table_files/*.csv`. This could however cause problems in the future if new unexpected folders started being created.
- We can also recursively wildcard, so adding the pattern `extras/**/*.csv` would pick up any csv files nested in folders below "extras", such as "extras/misc/another_part1.csv".

As you can probably tell, there are many ways to achieve the same goal with path patterns. We recommend using a pattern that ensures clarity and is robust against future additions to the directory structure.

## User Schema

When using the Avro, Jsonl, CSV or Parquet format, you can provide a schema to use for the output stream. **Note that this doesn't apply to the Document file type format.**

Providing a schema allows for more control over the output of this stream. Without a provided schema, columns and datatypes will be inferred from the first created file in the bucket matching your path pattern and suffix. This will probably be fine in most cases but there may be situations you want to enforce a schema instead, e.g.:

- You only care about a specific known subset of the columns. The other columns would all still be included, but packed into the `_ab_additional_properties` map.
- Your initial dataset is quite small \(in terms of number of records\), and you think the automatic type inference from this sample might not be representative of the data in the future.
- You want to purposely define types for every column.
- You know the names of columns that will be added to future data and want to include these in the core schema as columns rather than have them appear in the `_ab_additional_properties` map.

Or any other reason! The schema must be provided as valid JSON as a map of `{"column": "datatype"}` where each datatype is one of:

- string
- number
- integer
- object
- array
- boolean
- null

For example:

- `{"id": "integer", "location": "string", "longitude": "number", "latitude": "number"}`
- `{"username": "string", "friends": "array", "information": "object"}`

## File Format Settings

### CSV

Since CSV files are effectively plain text, providing specific reader options is often required for correct parsing of the files. These settings are applied when a CSV is created or exported so please ensure that this process happens consistently over time.

- **Header Definition**: How headers will be defined. `User Provided` assumes the CSV does not have a header row and uses the headers provided and `Autogenerated` assumes the CSV does not have a header row and the CDK will generate headers using for `f{i}` where `i` is the index starting from 0. Else, the default behavior is to use the header from the CSV file. If a user wants to autogenerate or provide column names for a CSV having headers, they can set a value for the "Skip rows before header" option to ignore the header row.
- **Delimiter**: Even though CSV is an acronym for Comma Separated Values, it is used more generally as a term for flat file data that may or may not be comma separated. The delimiter field lets you specify which character acts as the separator. To use [tab-delimiters](https://en.wikipedia.org/wiki/Tab-separated_values), you can set this value to `\t`. By default, this value is set to `,`.
- **Double Quote**: This option determines whether two quotes in a quoted CSV value denote a single quote in the data. Set to True by default.
- **Encoding**: Some data may use a different character set \(typically when different alphabets are involved\). See the [list of allowable encodings here](https://docs.python.org/3/library/codecs.html#standard-encodings). By default, this is set to `utf8`.
- **Escape Character**: An escape character can be used to prefix a reserved character and ensure correct parsing. A commonly used character is the backslash (`\`). For example, given the following data:

```
Product,Description,Price
Jeans,"Navy Blue, Bootcut, 34\"",49.99
```

The backslash (`\`) is used directly before the second double quote (`"`) to indicate that it is _not_ the closing quote for the field, but rather a literal double quote character that should be included in the value (in this example, denoting the size of the jeans in inches: `34"` ).

Leaving this field blank (default option) will disallow escaping.

- **False Values**: A set of case-sensitive strings that should be interpreted as false values.
- **Null Values**: A set of case-sensitive strings that should be interpreted as null values. For example, if the value 'NA' should be interpreted as null, enter 'NA' in this field.
- **Quote Character**: In some cases, data values may contain instances of reserved characters \(like a comma, if that's the delimiter\). CSVs can handle this by wrapping a value in defined quote characters so that on read it can parse it correctly. By default, this is set to `"`.
- **Skip Rows After Header**: The number of rows to skip after the header row.
- **Skip Rows Before Header**: The number of rows to skip before the header row.
- **Strings Can Be Null**: Whether strings can be interpreted as null values. If true, strings that match the null_values set will be interpreted as null. If false, strings that match the null_values set will be interpreted as the string itself.
- **True Values**: A set of case-sensitive strings that should be interpreted as true values.

### Parquet

Apache Parquet is a column-oriented data storage format of the Apache Hadoop ecosystem. It provides efficient data compression and encoding schemes with enhanced performance to handle complex data in bulk. At the moment, partitioned parquet datasets are unsupported. The following settings are available:

- **Convert Decimal Fields to Floats**: Whether to convert decimal fields to floats. There is a loss of precision when converting decimals to floats, so this is not recommended.

### Avro

The Avro parser uses the [Fastavro library](https://fastavro.readthedocs.io/en/latest/). The following settings are available:

- **Convert Double Fields to Strings**: Whether to convert double fields to strings. This is recommended if you have decimal numbers with a high degree of precision because there can be a loss precision when handling floating point numbers.

### JSONL

There are currently no options for JSONL parsing.

### Document File Type Format

The Document file type format is a special format that allows you to extract text from Markdown, TXT, PDF, Word, PowerPoint and Google documents. If selected, the connector will extract text from the documents and output it as a single field named `content`. The `document_key` field will hold a unique identifier for the processed file which can be used as a primary key. The content of the document will contain markdown formatting converted from the original file format. Each file matching the defined glob pattern must be a Markdown (`md`), plain text (`txt`), PDF (`pdf`), Word (`docx`), or PowerPoint (`pptx`) file, or a Google Doc, Google Slides, or Google Drawings file that the connector exports to one of those formats. Files of any other type cause a parsing error for that file.

One record will be emitted for each document. Keep in mind that large files can emit large records that might not fit into every destination as each destination has different limitations for string fields.

Before parsing, the connector exports Google-native files:

| Google file type | Exported as    |
| :--------------- | :------------- |
| Google Docs      | Word (`docx`)  |
| Google Slides    | PDF            |
| Google Drawings  | PDF            |

Google Sheets aren't exported when you sync records, so the connector can't parse them. To replicate Google Sheets from Drive, use the **Copy Raw Files** delivery method, which exports them as `xlsx`, or use the [Google Sheets source](/integrations/sources/google-sheets) instead.

#### Parsing via Unstructured.io Python Library

This connector utilizes the open source [Unstructured](https://unstructured-io.github.io/unstructured/introduction.html#product-offerings) library to perform OCR and text extraction from PDFs and MS Word files, as well as from embedded tables and images. You can read more about the parsing logic in the [Unstructured docs](https://unstructured-io.github.io/unstructured/core/partition.html) and you can learn about other Unstructured tools and services at [www.unstructured.io](https://www.unstructured.io).

### Copy Raw Files Configuration

<FieldAnchor field="delivery_method.delivery_type">

:::info

The raw file replication feature has the following requirements and limitations:
- **Supported Airbyte Versions:**
  - Cloud: All Workspaces
  - OSS / Enterprise: `v1.2.0` or later
- **Max File Size:** 1,500,000,000 bytes (about 1.5 GB) per file. The connector fails the sync when a matched file is larger than this.
- **Supported Destinations:**
  - S3: `v1.4.0` or later

:::

Copy raw files without parsing their contents. Bits are copied into the destination exactly as they appeared in the source, except for Google-native files, which the connector must export first. Recommended for use with unstructured text data, non-text and compressed files.

Format options will not be taken into account. Instead, files will be transferred to the file-based destination without parsing underlying data.

Google-native files can't be copied byte for byte, so the connector exports them and transfers the exported file, adding the new extension to the filename.

| Google file type | Transferred as      |
| :--------------- | :------------------ |
| Google Docs      | Word (`docx`)       |
| Google Sheets    | Excel (`xlsx`)      |
| Google Slides    | PowerPoint (`pptx`) |
| Google Drawings  | PDF                 |

The connector appends the extension to the name as it appears in Drive, so a Google Doc named `Report.docx` arrives in the destination as `Report.docx.docx`.

Glob patterns match the name in Drive, before the extension is appended. Google-native files typically have no extension in Drive, so a Google Doc named `Report` matches `**` or `**/Report`, but not `**/*.docx`.

</FieldAnchor>

#### Preserve Sub-Directories in File Paths

If enabled, sends subdirectory folder structure along with source file names to the destination. Otherwise, files will be synced by their names only. This option is ignored when file-based replication is not enabled.

### Replicate Permissions ACL
This mode allows to sync Google Drive files permissions (ACLs) and Identities (users and groups) from your Google Workspace.
The Identities Stream is enabled by default.

To use these features, ensure you have the correct permissions and have enabled the required Google APIs.

#### Required Google APIs
Make sure the following APIs are enabled in your Google Cloud project:

- [Google Drive API](https://console.cloud.google.com/apis/library/drive.googleapis.com)
  Provides access to read file metadata and permissions in Google Drive.
- [Google Admin SDK API](https://console.cloud.google.com/apis/library/admin.googleapis.com)
  Allows retrieval of users and groups in your Google Workspace.

#### Authorization Scopes
When setting up this connector, ensure that the following scopes are authorized in the Google consent screen:

- `https://www.googleapis.com/auth/drive.readonly` — Read-only access to file metadata and content.
- `https://www.googleapis.com/auth/admin.directory.group.readonly` — Read-only access to Google Workspace groups.
- `https://www.googleapis.com/auth/admin.directory.group.member.readonly` — Read-only access to group membership.
- `https://www.googleapis.com/auth/admin.directory.user.readonly` — Read-only access to Google Workspace user profiles.

#### Domain Field (optional)
If you are syncing **identities** (users and groups) from a different domain than the one associated with your user account, you must specify the `domain` field in the connector configuration.

#### Streams

##### 1. Files Permissions (ACLs)

This stream syncs file permissions (Access Control Lists) for files in your Google Drive. You should set up a stream name and globs.

##### 2. Identities (Users and Groups)

By default, this stream is enabled and retrieves information about **users and groups** in your Google Workspace. This helps you map file permissions (ACLs) to actual users and groups.

##### Requirements

- Ensure the **Google Admin SDK API** is enabled.
- The authenticated user must have the necessary Google Admin Directory permissions.

## Rate limits

The connector reads from the Google Drive API, which enforces [per-project and per-user quotas](https://developers.google.com/workspace/drive/api/guides/limits) measured in quota units. Listing a folder costs 100 units per request, and downloading a file costs 200 units. Large folders and file transfer syncs consume quota quickly, so concurrent Drive syncs can hit the per-minute quota and receive `403: User rate limit exceeded` or `429: Rate limit exceeded` responses. If this happens, reduce the number of concurrent syncs or request a quota increase in your Google Cloud project.

Syncs that use the **Replicate Permissions ACL** delivery method also call the Admin SDK Directory API, which has [its own quotas](https://developers.google.com/admin-sdk/directory/v1/limits).

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| ------- | ---- | ------------ | ------- |
| 0.6.8 | 2026-12-08 | [94269](https://github.com/airbytehq/airbyte/pull/94269) | Return a configuration error without library details when Google Auth fails to load a malformed or incomplete service account key. |
| 0.6.7 | 2026-12-08 | [94312](https://github.com/airbytehq/airbyte/pull/94312) | Update the CDK to 7.50.5: file transfer refuses a file whose path resolves outside its staging folder |
| 0.6.6 | 2026-12-08 | [94238](https://github.com/airbytehq/airbyte/pull/94238) | Validate service account key fields and use Google's token endpoint. |
| 0.6.5 | 2026-11-17 | [93207](https://github.com/airbytehq/airbyte/pull/93207) | Update dependencies |
| 0.6.4 | 2026-11-10 | [91555](https://github.com/airbytehq/airbyte/pull/91555) | Update dependencies |
| 0.6.3 | 2026-11-03 | [90888](https://github.com/airbytehq/airbyte/pull/90888) | Raise minimum supported Python version to 3.11 |
| 0.6.2 | 2026-11-03 | [90608](https://github.com/airbytehq/airbyte/pull/90608) | Update dependencies |
| 0.6.1 | 2026-10-27 | [89918](https://github.com/airbytehq/airbyte/pull/89918) | Update dependencies |
| 0.6.0 | 2026-10-21 | [89595](https://github.com/airbytehq/airbyte/pull/89595) | Add optional "Exclude Trashed Files" setting to skip files in the Google Drive trash |
| 0.5.40 | 2026-10-20 | [89242](https://github.com/airbytehq/airbyte/pull/89242) | Update dependencies |
| 0.5.39 | 2026-10-13 | [88658](https://github.com/airbytehq/airbyte/pull/88658) | Update dependencies |
| 0.5.38 | 2026-10-06 | [87880](https://github.com/airbytehq/airbyte/pull/87880) | Update dependencies |
| 0.5.37 | 2026-09-29 | [87198](https://github.com/airbytehq/airbyte/pull/87198) | Update dependencies |
| 0.5.36 | 2026-09-22 | [86653](https://github.com/airbytehq/airbyte/pull/86653) | Update dependencies |
| 0.5.35 | 2026-09-15 | [86072](https://github.com/airbytehq/airbyte/pull/86072) | Update dependencies |
| 0.5.34 | 2026-09-08 | [85518](https://github.com/airbytehq/airbyte/pull/85518) | Update dependencies |
| 0.5.33 | 2026-09-01 | [85247](https://github.com/airbytehq/airbyte/pull/85247) | Update dependencies |
| 0.5.32 | 2026-08-25 | [85013](https://github.com/airbytehq/airbyte/pull/85013) | Update dependencies |
| 0.5.31 | 2026-08-19 | [83838](https://github.com/airbytehq/airbyte/pull/83838) | Resolve Google-native export extensions before computing file-transfer paths |
| 0.5.30 | 2026-08-18 | [84602](https://github.com/airbytehq/airbyte/pull/84602) | Update dependencies |
| 0.5.29 | 2026-08-11 | [84223](https://github.com/airbytehq/airbyte/pull/84223) | Update CDK to ^7.25.1 |
| 0.5.28 | 2026-08-11 | [83966](https://github.com/airbytehq/airbyte/pull/83966) | Update dependencies |
| 0.5.27 | 2026-08-04 | [83492](https://github.com/airbytehq/airbyte/pull/83492) | Update dependencies |
| 0.5.26 | 2026-07-28 | [82943](https://github.com/airbytehq/airbyte/pull/82943) | Update dependencies |
| 0.5.25 | 2026-07-21 | [82459](https://github.com/airbytehq/airbyte/pull/82459) | Update dependencies |
| 0.5.24 | 2026-07-14 | [81878](https://github.com/airbytehq/airbyte/pull/81878) | Update dependencies |
| 0.5.23 | 2026-07-07 | [81443](https://github.com/airbytehq/airbyte/pull/81443) | Update dependencies |
| 0.5.22 | 2026-06-30 | [80501](https://github.com/airbytehq/airbyte/pull/80501) | Update dependencies |
| 0.5.21 | 2026-06-16 | [79912](https://github.com/airbytehq/airbyte/pull/79912) | Update dependencies |
| 0.5.20 | 2026-06-09 | [79341](https://github.com/airbytehq/airbyte/pull/79341) | Update dependencies |
| 0.5.19 | 2026-06-02 | [78739](https://github.com/airbytehq/airbyte/pull/78739) | Update dependencies |
| 0.5.18 | 2026-05-02 | [77714](https://github.com/airbytehq/airbyte/pull/77714) | Update airbyte-cdk to 7.18.1 (surface actionable check errors instead of full Python tracebacks) |
| 0.5.17 | 2026-05-02 | [77711](https://github.com/airbytehq/airbyte/pull/77711) | Update airbyte-cdk to 7.18.0 |
| 0.5.16 | 2026-04-28 | [77266](https://github.com/airbytehq/airbyte/pull/77266) | Update dependencies |
| 0.5.15 | 2026-04-21 | [76611](https://github.com/airbytehq/airbyte/pull/76611) | Update dependencies |
| 0.5.14 | 2026-04-01 | [75573](https://github.com/airbytehq/airbyte/pull/75573) | Migrate OAuth scope to scopes object array for granular scopes support |
| 0.5.13 | 2026-03-31 | [75368](https://github.com/airbytehq/airbyte/pull/75368) | Update dependencies |
| 0.5.12 | 2026-03-17 | [74923](https://github.com/airbytehq/airbyte/pull/74923) | Update dependencies |
| 0.5.11 | 2026-03-03 | [73119](https://github.com/airbytehq/airbyte/pull/73119) | Update dependencies |
| 0.5.10 | 2026-02-06 | [72377](https://github.com/airbytehq/airbyte/pull/72377) | Update dependencies |
| 0.5.9 | 2026-01-20 | [71890](https://github.com/airbytehq/airbyte/pull/71890) | Update dependencies |
| 0.5.8 | 2026-01-14 | [71735](https://github.com/airbytehq/airbyte/pull/71735) | Update dependencies |
| 0.5.7 | 2025-12-18 | [70532](https://github.com/airbytehq/airbyte/pull/70532) | Update dependencies |
| 0.5.6 | 2025-12-02 | [70289](https://github.com/airbytehq/airbyte/pull/70289) | Update dependencies |
| 0.5.5 | 2025-11-25 | [70090](https://github.com/airbytehq/airbyte/pull/70090) | Update dependencies |
| 0.5.4 | 2025-11-18 | [69386](https://github.com/airbytehq/airbyte/pull/69386) | Update dependencies |
| 0.5.3 | 2025-11-11 | [69272](https://github.com/airbytehq/airbyte/pull/69272) | Update dependencies |
| 0.5.2 | 2025-11-04 | [69158](https://github.com/airbytehq/airbyte/pull/69158) | Update dependencies |
| 0.5.1 | 2025-10-29 | [69053](https://github.com/airbytehq/airbyte/pull/69053) | Update dependencies |
| 0.5.0 | 2025-10-27 | [68618](https://github.com/airbytehq/airbyte/pull/68618) | Upgrade to Python 3.13 |
| 0.4.10 | 2025-10-21 | [68321](https://github.com/airbytehq/airbyte/pull/68321) | Update dependencies |
| 0.4.9 | 2025-10-14 | [68038](https://github.com/airbytehq/airbyte/pull/68038) | Update dependencies |
| 0.4.8 | 2025-10-07 | [67259](https://github.com/airbytehq/airbyte/pull/67259) | Update dependencies |
| 0.4.7 | 2025-09-30 | [66169](https://github.com/airbytehq/airbyte/pull/66169) | Update dependencies |
| 0.4.6 | 2025-09-10 | [66009](https://github.com/airbytehq/airbyte/pull/66009) | Update to CDK v7 |
| 0.4.5 | 2025-09-09 | [66108](https://github.com/airbytehq/airbyte/pull/66108) | Update dependencies |
| 0.4.4 | 2025-08-23 | [61127](https://github.com/airbytehq/airbyte/pull/61127) | Update dependencies |
| 0.4.3 | 2025-08-21 | [65081](https://github.com/airbytehq/airbyte/pull/65081) | Certify connector |
| 0.4.2 | 2025-05-24 | [60621](https://github.com/airbytehq/airbyte/pull/60621) | Update dependencies |
| 0.4.1 | 2025-05-10 | [58227](https://github.com/airbytehq/airbyte/pull/58227) | Update dependencies |
| 0.4.0 | 2025-05-06 | [59690](https://github.com/airbytehq/airbyte/pull/59690) | Promoting release candidate 0.4.0-rc.1 to a main version. |
| 0.4.0-rc.1 | 2025-05-05 | [57496](https://github.com/airbytehq/airbyte/pull/57496) | Adapt file-transfer records to latest protocol, requires platform >= 1.7.0, destination-s3 >= 1.8.0 |
| 0.3.4 | 2025-04-12 | [57675](https://github.com/airbytehq/airbyte/pull/57675) | Update dependencies |
| 0.3.3 | 2025-04-05 | [57072](https://github.com/airbytehq/airbyte/pull/57072) | Update dependencies |
| 0.3.2 | 2025-03-29 | [56665](https://github.com/airbytehq/airbyte/pull/56665) | Update dependencies |
| 0.3.1 | 2025-03-22 | [55938](https://github.com/airbytehq/airbyte/pull/55938) | Update dependencies |
| 0.3.0 | 2025-03-14 | [55689](https://github.com/airbytehq/airbyte/pull/55689) | Refactor to use new Stream Permissions Reader |
| 0.2.4 | 2025-03-08 | [55349](https://github.com/airbytehq/airbyte/pull/55349) | Update dependencies |
| 0.2.3 | 2025-03-01 | [54955](https://github.com/airbytehq/airbyte/pull/54955) | Update dependencies |
| 0.2.2 | 2025-02-22 | [54416](https://github.com/airbytehq/airbyte/pull/54416) | Update dependencies |
| 0.2.1 | 2025-02-15 | [53774](https://github.com/airbytehq/airbyte/pull/53774) | Update dependencies |
| 0.2.0 | 2025-02-14 | [52099](https://github.com/airbytehq/airbyte/pull/52099) | Introduce ACLs and Permissions streams |
| 0.1.2 | 2025-02-08 | [53320](https://github.com/airbytehq/airbyte/pull/53320) | Update dependencies |
| 0.1.1 | 2025-02-01 | [43895](https://github.com/airbytehq/airbyte/pull/43895) | Update dependencies |
| 0.1.0 | 2025-01-27 | [52572](https://github.com/airbytehq/airbyte/pull/52572) | Promoting release candidate 0.1.0-rc.1 to a main version. |
| 0.1.0-rc.1 | 2025-01-20 | [51585](https://github.com/airbytehq/airbyte/pull/51585) | Bump cdk to enable universal file transfer |
| 0.0.12 | 2024-06-06 | [39291](https://github.com/airbytehq/airbyte/pull/39291) | [autopull] Upgrade base image to v1.2.2 |
| 0.0.11 | 2024-05-29 | [38698](https://github.com/airbytehq/airbyte/pull/38698) | Avoid error on empty stream when running discover |
| 0.0.10 | 2024-03-28 | [36581](https://github.com/airbytehq/airbyte/pull/36581) | Manage dependencies with Poetry |
| 0.0.9 | 2024-02-06 | [34936](https://github.com/airbytehq/airbyte/pull/34936) | Bump CDK version to avoid missing SyncMode errors |
| 0.0.8 | 2024-01-30 | [34681](https://github.com/airbytehq/airbyte/pull/34681) | Unpin CDK version to make compatible with the Concurrent CDK |
| 0.0.7 | 2024-01-30 | [34661](https://github.com/airbytehq/airbyte/pull/34661) | Pin CDK version until upgrade for compatibility with the Concurrent CDK |
| 0.0.6 | 2023-12-16 | [33414](https://github.com/airbytehq/airbyte/pull/33414) | Prepare for airbyte-lib |
| 0.0.5 | 2023-12-14 | [33411](https://github.com/airbytehq/airbyte/pull/33411) | Bump CDK version to auto-set primary key for document file streams and support raw txt files |
| 0.0.4 | 2023-12-06 | [33187](https://github.com/airbytehq/airbyte/pull/33187) | Bump CDK version to hide source-defined primary key |
| 0.0.3 | 2023-11-16 | [31458](https://github.com/airbytehq/airbyte/pull/31458) | Improve folder id input and update document file type parser |
| 0.0.2 | 2023-11-02 | [31458](https://github.com/airbytehq/airbyte/pull/31458) | Allow syncs on shared drives |
| 0.0.1 | 2023-11-02 | [31458](https://github.com/airbytehq/airbyte/pull/31458) | Initial Google Drive source |

</details>
