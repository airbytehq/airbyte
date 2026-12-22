# Pinecone

## Overview

This page guides you through the process of setting up the [Pinecone](https://pinecone.io/) destination connector.

There are three parts to this:

- Processing - Split individual records into chunks so they fit the context window, and decide which fields to use as context and which are supplementary metadata.
- Embedding - Convert the text into a vector representation using a pre-trained model.
- Indexing - Store the vectors in a Pinecone index for similarity search.

## Prerequisites

To use the Pinecone destination, you need:

- A [Pinecone account](https://app.pinecone.io/) with a pre-created index. The index dimensions must match your chosen embedding method.
- An account with API access for your chosen embedding provider (OpenAI, Cohere, Azure OpenAI, or an OpenAI-compatible service). Not required if using the Fake embeddings option for testing.

You need the following information to configure the destination:

- **Embedding service API Key** - The API key for your embedding provider account.
- **Pinecone API Key** - The API key for your Pinecone project. You can find this in the [Pinecone console](https://docs.pinecone.io/guides/get-started/authentication).
- **Pinecone Environment** - The environment of your Pinecone project, such as `us-west1-gcp` for a pod-based index. The connector looks up the index host with your API key rather than this value, but Airbyte only allows traffic to `*.{environment}.pinecone.io`, so it must match the environment segment of the index host shown in the Pinecone console. A mismatch causes connection failures.
- **Pinecone Index name** - The name of the Pinecone index to load data into.

## Supported sync modes

| Sync mode | Supported? |
| :--- | :--- |
| [Full Refresh - Overwrite](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-overwrite) | Yes |
| [Full Refresh - Append](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-append) | Yes |
| [Full Refresh - Overwrite + Deduped](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/full-refresh-overwrite-deduped) | No |
| [Incremental Sync - Append](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/incremental-append) | Yes |
| [Incremental Sync - Append + Deduped](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/incremental-append-deduped) | Yes |

## Data type mapping

All fields specified as metadata fields will be stored in the metadata object of the document and can be used for filtering. The following data types are allowed for metadata fields:

- String
- Number (integer or floating point, gets converted to a 64 bit floating point)
- Booleans (true, false)
- List of String

All other fields are ignored. If the metadata for a record exceeds the size limit described in [Processing](#processing), the connector drops the fields that don't fit instead of failing the sync.

## Configuration

### Processing

Each record is split into text fields and metadata fields as configured in the **Processing** section. All text fields are concatenated into a single string and then split into chunks of the configured length. If specified, the metadata fields are stored as-is along with the embedded text chunks. Metadata fields can only be used for filtering, not for retrieval, and must be of type string, number, boolean, or list of strings. All other values are ignored. Pinecone limits total metadata to 40 KB per record. The connector reserves approximately 10 KB for internal fields, leaving about 30 KB for your own metadata per entry. The chunking process uses the [LangChain Python library](https://python.langchain.com/docs/get_started/introduction).

When specifying text fields, you can access nested fields in the record by using dot notation, e.g. `user.name` will access the `name` field in the `user` object. It's also possible to use wildcards to access all fields in an object, e.g. `users.*.name` will access all `names` fields in all entries of the `users` array.

The chunk length is measured in tokens produced by the `tiktoken` library. The maximum is 8191 tokens, which is the maximum length supported by the `text-embedding-ada-002` model. Set **Chunk overlap** to repeat part of the preceding chunk in each new chunk, which helps preserve context that spans a chunk boundary.

Choose how text is split with the **Text splitter** option:

- **By Separator** (default) - Splits on a list of separator strings, falling back to later separators when a chunk is still too long. The default list splits on paragraphs, then lines, then words, then characters.
- **By Markdown header** - Splits at Markdown headings, down to the heading level you choose.
- **By Programming Language** - Splits at boundaries that suit the language you choose, such as functions and classes.

Use **Field name mappings** to rename a field before it's written to Pinecone. Mappings apply to top-level field names, including names already flattened with dot notation.

Each chunk is written with these metadata fields:

- `text` - The chunk text that was embedded. Enable **Do not store raw text** in the **Advanced** section to store only the vector and the metadata. Retrieval augmentation then has to fetch the text from elsewhere.
- `_ab_stream` - The stream the record came from. Streams with a namespace use `{namespace}_{stream_name}`.
- `_ab_record_id` - The primary key of the record, if the stream has one. The connector uses this field to remove earlier versions of a record, which is what makes deduplication and incremental deletes work.

Vector IDs are generated as `{stream_name}#{uuid}`.

### Embedding

The connector can use one of the following embedding methods:

1. **OpenAI** - Uses the [OpenAI API](https://platform.openai.com/docs/guides/embeddings) to produce embeddings using the `text-embedding-ada-002` model with **1536 dimensions**. This integration is constrained by the [OpenAI rate limits](https://platform.openai.com/docs/guides/rate-limits/overview).

2. **Cohere** - Uses the [Cohere API](https://docs.cohere.com/reference/embed) to produce embeddings using the `embed-english-light-v2.0` model with **1024 dimensions**.

3. **Azure OpenAI** - Uses an Azure OpenAI deployment of the `text-embedding-ada-002` model with **1536 dimensions**. Provide the API key, the resource base URL (for example, `https://your-resource-name.openai.azure.com`), and the deployment name, all of which you can find on your Azure OpenAI resource in the Azure portal.

4. **OpenAI-compatible** - Uses any API that implements the OpenAI embeddings interface. Set **Base URL** to your provider's endpoint, **Model name** to the embedding model, and **Embedding dimensions** to the number of dimensions that model produces. The connector uses the **Embedding dimensions** value, not the model's actual output, when it checks your index.

For testing purposes, you can use the **Fake embeddings** integration, which generates random embeddings with **1536 dimensions**. This is suitable for testing a data pipeline without incurring embedding costs.

### Indexing

Before running the destination, use the [Pinecone console or API](https://docs.pinecone.io/guides/get-started/quickstart) to create an index. The index dimensions must match your embedding method:

| Embedding method | Dimensions |
| :--- | :--- |
| OpenAI (`text-embedding-ada-002`) | 1536 |
| Cohere (`embed-english-light-v2.0`) | 1024 |
| Azure OpenAI | 1536 |
| OpenAI-compatible | The value of **Embedding dimensions** |
| Fake | 1536 |

All streams are indexed into the same index. The `_ab_stream` metadata field distinguishes between streams. The connector supports both serverless and pod-based indexes.

`check` fails if the index doesn't exist or if its dimension doesn't match the dimension your embedding configuration produces, so a mismatch surfaces when you set up the connection rather than mid-sync.

A full refresh overwrite sync clears the stream's existing vectors before writing new ones. On a pod-based index, the connector deletes vectors whose `_ab_stream` metadata matches the stream. On a serverless index, the connector deletes vectors whose ID starts with the stream identifier. This has two side effects on serverless indexes:

- The prefix doesn't include the `#` separator, so overwriting a stream named `users` also deletes vectors from a stream named `users_archive` in the same Pinecone namespace.
- For streams with a namespace, the prefix is `{namespace}_{stream_name}`, which doesn't match vector IDs of the form `{stream_name}#{uuid}`. Existing vectors for these streams aren't deleted, so each overwrite sync adds a new copy of the data.

## Namespace support

This destination supports [namespaces](https://docs.airbyte.com/platform/using-airbyte/core-concepts/namespaces).

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| :------ | :--------- | :-------------------------------------------------------- | :--------------------------------------------------------------------------------------------------------------------------- |
| 0.2.1 | 2026-12-21 | [94573](https://github.com/airbytehq/airbyte/pull/94573) | Upgrade `airbyte-cdk` to `7.53.0` to bound response text in error messages |
| 0.2.0 | 2026-12-21 | [94567](https://github.com/airbytehq/airbyte/pull/94567) | Upgrade the Airbyte CDK to `7.52.0`. Validate destination addresses on Cloud. Limit response text in `check` error messages. |
| 0.1.53 | 2026-12-16 | [94491](https://github.com/airbytehq/airbyte/pull/94491) | Update the CDK to `7.51.3`, which replaces `orjson` with its patched fork `meteorjson` ([VU#691395](https://www.kb.cert.org/vuls/id/691395)). The minimum Python version is now 3.11. |
| 0.1.52 | 2026-10-14 | [88612](https://github.com/airbytehq/airbyte/pull/88612) | Preserve the platform-provided state message `id` so syncs no longer fail with "State message does not contain id" |
| 0.1.51 | 2026-08-13 | [84344](https://github.com/airbytehq/airbyte/pull/84344) | Update the CDK to remediate CVE-2025-68664 in the langchain dependency |
| 0.1.50 | 2026-07-02 | [81382](https://github.com/airbytehq/airbyte/pull/81382) | Upgrade pillow from 11.x to 12.3.0 to resolve security vulnerabilities GHSA-cfh3-3jmp-rvhc, GHSA-pwv6-vv43-88gr, GHSA-whj4-6x5x-4v2j, GHSA-xg8h-j46f-w952 |
| 0.1.49 | 2026-07-02 | [81396](https://github.com/airbytehq/airbyte/pull/81396) | Bump aiohttp to >= 3.13.3 to resolve GHSA-6mq8-rvhq-8wgg |
| 0.1.48 | 2026-03-17 | [75170](https://github.com/airbytehq/airbyte/pull/75170) | Add logging to check and write operations and fix `__init__` bug |
| 0.1.47 | 2026-03-17 | [75136](https://github.com/airbytehq/airbyte/pull/75136) | Emit TRACE error instead of LOG on write failure for proper error surfacing |
| 0.1.46 | 2025-10-21 | [68334](https://github.com/airbytehq/airbyte/pull/68334) | Update dependencies |
| 0.1.45 | 2025-10-14 | [61096](https://github.com/airbytehq/airbyte/pull/61096) | Update dependencies |
| 0.1.44 | 2025-05-17 | [57171](https://github.com/airbytehq/airbyte/pull/57171) | Update dependencies |
| 0.1.43 | 2025-03-29 | [56630](https://github.com/airbytehq/airbyte/pull/56630) | Update dependencies |
| 0.1.42 | 2025-03-22 | [56150](https://github.com/airbytehq/airbyte/pull/56150) | Update dependencies |
| 0.1.41 | 2025-03-08 | [55400](https://github.com/airbytehq/airbyte/pull/55400) | Update dependencies |
| 0.1.40 | 2025-03-01 | [54861](https://github.com/airbytehq/airbyte/pull/54861) | Update dependencies |
| 0.1.39 | 2025-02-22 | [54255](https://github.com/airbytehq/airbyte/pull/54255) | Update dependencies |
| 0.1.38 | 2025-02-15 | [53879](https://github.com/airbytehq/airbyte/pull/53879) | Update dependencies |
| 0.1.37 | 2025-02-08 | [53434](https://github.com/airbytehq/airbyte/pull/53434) | Update dependencies |
| 0.1.36 | 2025-02-01 | [52908](https://github.com/airbytehq/airbyte/pull/52908) | Update dependencies |
| 0.1.35 | 2025-01-25 | [51762](https://github.com/airbytehq/airbyte/pull/51762) | Update dependencies |
| 0.1.34 | 2025-01-11 | [51245](https://github.com/airbytehq/airbyte/pull/51245) | Update dependencies |
| 0.1.33 | 2025-01-04 | [50904](https://github.com/airbytehq/airbyte/pull/50904) | Update dependencies |
| 0.1.32 | 2024-12-28 | [50480](https://github.com/airbytehq/airbyte/pull/50480) | Update dependencies |
| 0.1.31 | 2024-12-21 | [50203](https://github.com/airbytehq/airbyte/pull/50203) | Update dependencies |
| 0.1.30 | 2024-12-14 | [49303](https://github.com/airbytehq/airbyte/pull/49303) | Update dependencies |
| 0.1.29 | 2024-11-25 | [48654](https://github.com/airbytehq/airbyte/pull/48654) | Update dependencies |
| 0.1.28 | 2024-11-05 | [48323](https://github.com/airbytehq/airbyte/pull/48323) | Update dependencies |
| 0.1.27 | 2024-10-29 | [47106](https://github.com/airbytehq/airbyte/pull/47106) | Update dependencies |
| 0.1.26 | 2024-10-12 | [46782](https://github.com/airbytehq/airbyte/pull/46782) | Update dependencies |
| 0.1.25 | 2024-10-05 | [46474](https://github.com/airbytehq/airbyte/pull/46474) | Update dependencies |
| 0.1.24 | 2024-09-28 | [46127](https://github.com/airbytehq/airbyte/pull/46127) | Update dependencies |
| 0.1.23 | 2024-09-21 | [45791](https://github.com/airbytehq/airbyte/pull/45791) | Update dependencies |
| 0.1.22 | 2024-09-14 | [45490](https://github.com/airbytehq/airbyte/pull/45490) | Update dependencies |
| 0.1.21 | 2024-09-07 | [45247](https://github.com/airbytehq/airbyte/pull/45247) | Update dependencies |
| 0.1.20 | 2024-08-31 | [45063](https://github.com/airbytehq/airbyte/pull/45063) | Update dependencies |
| 0.1.19 | 2024-08-24 | [44669](https://github.com/airbytehq/airbyte/pull/44669) | Update dependencies |
| 0.1.18 | 2024-08-17 | [44302](https://github.com/airbytehq/airbyte/pull/44302) | Update dependencies |
| 0.1.17 | 2024-08-12 | [43932](https://github.com/airbytehq/airbyte/pull/43932) | Update dependencies |
| 0.1.16 | 2024-08-10 | [43701](https://github.com/airbytehq/airbyte/pull/43701) | Update dependencies |
| 0.1.15 | 2024-08-03 | [43134](https://github.com/airbytehq/airbyte/pull/43134) | Update dependencies |
| 0.1.14 | 2024-07-27 | [42594](https://github.com/airbytehq/airbyte/pull/42594) | Update dependencies |
| 0.1.13 | 2024-07-20 | [42243](https://github.com/airbytehq/airbyte/pull/42243) | Update dependencies |
| 0.1.12 | 2024-07-13 | [41901](https://github.com/airbytehq/airbyte/pull/41901) | Update dependencies |
| 0.1.11 | 2024-07-10 | [41598](https://github.com/airbytehq/airbyte/pull/41598) | Update dependencies |
| 0.1.10 | 2024-07-09 | [41194](https://github.com/airbytehq/airbyte/pull/41194) | Update dependencies |
| 0.1.9 | 2024-07-07 | [40753](https://github.com/airbytehq/airbyte/pull/40753) | Fix a regression with AirbyteLogger |
| 0.1.8 | 2024-07-06 | [40780](https://github.com/airbytehq/airbyte/pull/40780) | Update dependencies |
| 0.1.7 | 2024-06-29 | [40627](https://github.com/airbytehq/airbyte/pull/40627) | Update dependencies |
| 0.1.6 | 2024-06-27 | [40215](https://github.com/airbytehq/airbyte/pull/40215) | Replaced deprecated AirbyteLogger with logging.Logger |
| 0.1.5 | 2024-06-25 | [40430](https://github.com/airbytehq/airbyte/pull/40430) | Update dependencies |
| 0.1.4 | 2024-06-22 | [40150](https://github.com/airbytehq/airbyte/pull/40150) | Update dependencies |
| 0.1.3 | 2024-06-06 | [39148](https://github.com/airbytehq/airbyte/pull/39148) | [autopull] Upgrade base image to v1.2.2 |
| 0.1.2 | 2023-05-17 | [38336](https://github.com/airbytehq/airbyte/pull/38336) | Fix for regression: Custom namespaces not created automatically |
| 0.1.1 | 2023-05-14 | [38151](https://github.com/airbytehq/airbyte/pull/38151) | Add airbyte source tag for attribution |
| 0.1.0   | 2023-05-06 | [#37756](https://github.com/airbytehq/airbyte/pull/37756) | Add support for Pinecone Serverless                                                                                          |
| 0.0.24  | 2023-04-15 | [#37333](https://github.com/airbytehq/airbyte/pull/37333) | Update CDK & pytest version to fix security vulnerabilities.                                                                 |
| 0.0.23  | 2023-03-22 | [#35911](https://github.com/airbytehq/airbyte/pull/35911) | Bump versions to latest, resolves test failures.                                                                             |
| 0.0.22  | 2023-12-11 | [#33303](https://github.com/airbytehq/airbyte/pull/33303) | Fix bug with embedding special tokens                                                                                        |
| 0.0.21  | 2023-12-01 | [#32697](https://github.com/airbytehq/airbyte/pull/32697) | Allow omitting raw text                                                                                                      |
| 0.0.20  | 2023-11-13 | [#32357](https://github.com/airbytehq/airbyte/pull/32357) | Improve spec schema                                                                                                          |
| 0.0.19 | 2023-11-09 | [#32292](https://github.com/airbytehq/airbyte/pull/32292) | Improve error messages |
| 0.0.18 | 2023-10-26 | [#31373](https://github.com/airbytehq/airbyte/pull/31373) | Add support for namespaces and fix index cleaning when namespace is defined |
| 0.0.17  | 2023-10-19 | [#31599](https://github.com/airbytehq/airbyte/pull/31599) | Base image migration: remove Dockerfile and use the python-connector-base image                                              |
| 0.0.16  | 2023-10-15 | [#31329](https://github.com/airbytehq/airbyte/pull/31329) | Add OpenAI-compatible embedder option                                                                                        |
| 0.0.15  | 2023-10-04 | [#31075](https://github.com/airbytehq/airbyte/pull/31075) | Fix OpenAI embedder batch size                                                                                               |
| 0.0.14  | 2023-09-29 | [#30820](https://github.com/airbytehq/airbyte/pull/30820) | Update CDK                                                                                                                   |
| 0.0.13  | 2023-09-26 | [#30649](https://github.com/airbytehq/airbyte/pull/30649) | Allow more text splitting options                                                                                            |
| 0.0.12  | 2023-09-25 | [#30649](https://github.com/airbytehq/airbyte/pull/30649) | Fix bug with stale documents left on starter pods                                                                            |
| 0.0.11  | 2023-09-22 | [#30649](https://github.com/airbytehq/airbyte/pull/30649) | Set visible certified flag                                                                                                   |
| 0.0.10  | 2023-09-20 | [#30514](https://github.com/airbytehq/airbyte/pull/30514) | Fix bug with failing embedding step on large records                                                                         |
| 0.0.9   | 2023-09-18 | [#30510](https://github.com/airbytehq/airbyte/pull/30510) | Fix bug with overwrite mode on starter pods                                                                                  |
| 0.0.8   | 2023-09-14 | [#30296](https://github.com/airbytehq/airbyte/pull/30296) | Add Azure embedder                                                                                                           |
| 0.0.7   | 2023-09-13 | [#30382](https://github.com/airbytehq/airbyte/pull/30382) | Promote to certified/beta                                                                                                    |
| 0.0.6   | 2023-09-09 | [#30193](https://github.com/airbytehq/airbyte/pull/30193) | Improve documentation                                                                                                        |
| 0.0.5   | 2023-09-07 | [#30133](https://github.com/airbytehq/airbyte/pull/30133) | Refactor internal structure of connector                                                                                     |
| 0.0.4   | 2023-09-05 | [30086](https://github.com/airbytehq/airbyte/pull/30086) | Switch to GRPC client for improved performance.                                                                              |
| 0.0.3   | 2023-09-01 | [#30079](https://github.com/airbytehq/airbyte/pull/30079) | Fix bug with potential data loss on append+dedup syncing. 🚨 Streams using append+dedup mode need to be reset after upgrade. |
| 0.0.2   | 2023-08-31 | [29946](https://github.com/airbytehq/airbyte/pull/29946) | Improve test coverage                                                                                                        |
| 0.0.1   | 2023-08-29 | [#29539](https://github.com/airbytehq/airbyte/pull/29539) | Pinecone connector with some embedders                                                                                       |

</details>
