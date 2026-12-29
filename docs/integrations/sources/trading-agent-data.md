# Trading Agent Data

[Trading Agent Data](https://www.tradingagentapp.com) supplies company accounts from official registers and regulators in 14 markets: revenue, profit, assets, equity and more, for about 4.3 million companies and other entities, most of them private companies. This connector syncs the accounts of the companies you list into your destination. Every figure keeps its period end, its date and its source notice.

Markets: Belgium, Denmark, Estonia, France, Latvia, Slovakia and Sweden (company registers), Japan, South Korea, Taiwan, the United States and Uzbekistan (securities filings), New Zealand (registered charities) and Australia (tax figures of large entities).

## Prerequisites

- An API key. The public key `demo` reads about 60 sample companies, so you can try the connector without an account. For other companies, create a key at [tradingagentapp.com/account/api-keys](https://www.tradingagentapp.com/account/api-keys). An account key reads the latest financial year of every company; earlier years come with a [data licence](https://www.tradingagentapp.com/fundamentals).
- The IDs of the companies you want: the registration number with the country's ending, such as `0403091220.BE` (Solvay), or a US stock symbol, such as `AAPL`. The [developer guide](https://www.tradingagentapp.com/developers) lists the form for each market, and its search endpoint finds an ID from a name.

## Setup guide

1. In Airbyte, create a new source and select **Trading Agent Data**.
2. Enter your **API Key**, or `demo`.
3. Enter the **Company IDs**.
4. Optional: name the **Lines** to sync, such as `revenue`, `net_income` and `equity`, and set the **First Period End**.
5. Select **Set up source**. The connection check reads the first company in your list, and fails if there are no accounts under that ID.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | Your API key. The key `demo` reads the sample companies. | |
| `company_ids` | `array` | Registration numbers with the country's ending, or US stock symbols. Each ID once. | |
| `lines` | `array` | The lines to sync. Empty syncs all of them. | |
| `period_end_from` | `string` | Sync periods that end on or after this day (YYYY-MM-DD). | |
| `skip_unknown_companies` | `boolean` | On, a sync leaves out a company ID that has no accounts. Off, the sync stops and names it. | `true` |

## Streams

| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|--------------------|----------------------|
| accounts | ticker, metric, period_end, fp, filed, basis | No pagination | ✅ | ❌ |
| companies | ticker | No pagination | ✅ | ❌ |

Both streams make one request for each company.

### Stream notes

- **accounts** has one record for each figure of each period. `metric` is the line, `value` and `unit` the figure and its currency, `period_end` the last day of the period, and `basis` tells group accounts (`consolidated`) from the company's own (`solo`).
- `filed` is the date from which a figure counts as on file. To rebuild what was known on a past day, keep the records with `filed` on or before that day. Then, for each `ticker`, `metric`, `period_end`, `fp` and `basis`, take the one with the latest `filed`.
- A line the company did not state has no record. It is not zero.
- **companies** has one record for each company: name, register, link to its page in the register, address and industry code where the source gives them.
- Keep `source_attribution` with the figures. The sources ask for it.

### Error handling

- 401 and 403 fail the sync as a configuration error, with the reason.
- 404 skips the company, unless **Skip Unknown Companies** is off. The connection check always reports it for the first company in the list.
- 429 is retried after the time in `Retry-After`, and server errors with exponential backoff, up to 5 times.

## Limitations

- There is no incremental sync. Accounts change once or a few times a year, so a weekly or monthly full refresh is enough for most uses.
- For a whole market, bulk files in CSV and Parquet are a better fit. See [data delivery](https://www.tradingagentapp.com/fundamentals).

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.1.0 | 2026-12-30 | [94655](https://github.com/airbytehq/airbyte/pull/94655) | New Source: Trading Agent Data |

</details>
