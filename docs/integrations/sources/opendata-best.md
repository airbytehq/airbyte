# OpenData.best

This page contains the setup guide and reference information for the OpenData.best source connector.

[OpenData.best](https://opendata.best) delivers structured, real-time public web data from more than 100 sources: e-commerce listings and prices, property listings, hotel and travel prices, job postings, local businesses, events, food delivery menus and more. Data is collected from public pages that anyone can view without logging in. Each delivered row is billed to the prepaid wallet of your OpenData API key; zero-row and failed jobs are never charged.

The connector talks to the OpenData API at `https://ai.opendata.best` over JSON-RPC 2.0 (`tools/call`). The catalog streams read the free public endpoint `POST /public/mcp`. The `account_usage` and `extraction_rows` streams use `POST /mcp` with your API key as a bearer token. See the [API guide](https://ai.opendata.best/llms.txt) for every tool and its inputs.

## Prerequisites

- An OpenData API key (it starts with `odk_`). Sign in at [shop.opendata.best](https://shop.opendata.best/pages/account/ai) and create a key there. The key's wallet pays for extraction rows; the catalog streams and `account_usage` are free.

## Setup guide

### Set up the OpenData.best connector in Airbyte

1. In the left navigation bar, click **Sources**. In the top-right corner, click **+ New source**.
2. On the Set up the source page, select **OpenData.best** from the Source type dropdown.
3. Enter a name for the connector.
4. Enter your **API Key**.
5. Enter the **Source** slug to extract from, such as `ebay-com`, `booking-com` or `zillow-com`. The `sources` stream lists every slug.
6. Enter the **Endpoint**, usually `search`. The `source_details` stream lists the endpoints of the chosen source.
7. Enter the **Endpoint inputs (JSON)**: a JSON object with the endpoint's inputs as `source_details` describes them, for example `{"keyword": "air fryer", "market": "US"}` for `ebay-com` / `search`.
8. Enter **Max rows per sync**, from 1 to 100. The default is 10. The source's own row limit per job also applies.
9. Click **Set up source**.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key. OpenData API key, starting with `odk_`. | |
| `site` | `string` | Source. Slug of the source for `source_details` and `extraction_rows`. | `ebay-com` |
| `endpoint` | `string` | Endpoint. Endpoint name of the source. | `search` |
| `arguments` | `string` | Endpoint inputs (JSON). JSON object with the endpoint inputs. | `{"keyword": "air fryer", "market": "US"}` |
| `max_results` | `integer` | Max rows per sync. Row cap for each extraction job; every delivered row is billed. | `10` |

## Supported sync modes

The OpenData.best source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes):

| Feature                       | Supported? |
| :---------------------------- | :--------- |
| Full Refresh Sync             | Yes        |
| Incremental Sync              | No         |
| Replicate Incremental Deletes | No         |
| SSL connection                | Yes        |
| Namespaces                    | No         |

## Supported Streams

| Stream | Tool | Primary key | Billed | Notes |
| :----- | :--- | :---------- | :----- | :---- |
| packs | `GET /packs` | vertical | No | One record per vertical (ecommerce, jobs, travel and so on) with its source slugs |
| sources | `search_sources` | site | No | One record per source with its category, endpoints, price per row in micro-USD and row limit. Read one category at a time |
| source_details | `describe_source` | site | No | The configured source with the input schema and an example of every endpoint |
| account_usage | `get_account_usage` | None | No | Wallet balance, held amount and rows delivered in the last 24 hours, in micro-USD. The connection check reads this stream |
| extraction_rows | `run_extraction`, then `get_job_results` | None | Yes, per delivered row | Runs one extraction job per sync on the configured source and endpoint and reads all of its rows. Each record gets `opendata_site` and `opendata_endpoint` |

Record fields of `extraction_rows` depend on the source and endpoint, so its schema accepts any field. `source_details` shows what each endpoint returns.

## Performance considerations

- Each sync of `extraction_rows` starts a new live collection job, so its records reflect the source at sync time. Choose the sync frequency with the per-row price in mind; `sources` shows each source's price.
- Most small jobs finish within one request. A longer job returns its rows in pages: the connector reads the next offset, and while the job is still collecting it waits 15 seconds and tries again, up to 30 times.
- Zero-row, failed and timed-out jobs are never charged. A job with no matching results ends the sync of `extraction_rows` with no records.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request | Subject                    |
| :------ | :--------- | :----------- | :------------------------- |
| 0.0.1   | 2026-11-30 | [94080](https://github.com/airbytehq/airbyte/pull/94080) | New source: OpenData.best |

</details>
