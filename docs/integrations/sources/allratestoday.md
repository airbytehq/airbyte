# AllRatesToday

[AllRatesToday](https://allratestoday.com) is an exchange rate API. This connector syncs the latest official rate tables of central banks and tax or customs authorities, the current mid-market rates, and the list of authorities covered.

## Prerequisites

- An AllRatesToday API key. Create a free key at [allratestoday.com/register](https://allratestoday.com/register).

## Setup guide

1. In Airbyte, create a new source and select **AllRatesToday**.
2. Enter your **API key**.
3. Optionally change **Central banks**, the codes to read official tables for. The default is `ecb`. The `central_banks` stream lists every code.
4. Optionally change **Base currencies** for the market rates. The default is `USD`.
5. Select **Set up source**. The connection check makes two requests: the list of banks and the table of the first bank you entered.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | Your AllRatesToday API key, sent as a bearer token. | |
| `banks` | `array<string>` | Codes of the central banks and authorities for `central_bank_rates`. | `["ecb"]` |
| `base_currencies` | `array<string>` | Base currencies for `market_rates`. | `["USD"]` |

## Supported sync modes

| Feature | Supported |
|---------|-----------|
| Full Refresh - Overwrite | ✅ |
| Full Refresh - Append | ✅ |
| Full Refresh - Overwrite + Deduped | ✅ |
| Incremental | ❌ |

## Streams

| Stream Name | Endpoint | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|----------|-------------|------------|--------------------|----------------------|
| central_bank_rates | `GET /api/v1/central-bank/{bank}/latest` | bank, rate_date, base, quote, type | No pagination | ✅ | ❌ |
| market_rates | `GET /api/v1/rates` | source, target | No pagination | ✅ | ❌ |
| central_banks | `GET /api/v1/central-banks` | code | No pagination | ✅ | ❌ |

### Stream notes

- **central_bank_rates** has one record per currency pair and rate type in the newest table of each bank. `rate_date` is the date of the table, which can be earlier than today on weekends and holidays. `stale` is true when the table is older than the bank's usual schedule.
- To build up a history of official rates, sync **central_bank_rates** with **Full Refresh | Append** and deduplicate on the primary key.
- **market_rates** has the current rate of every currency against each base currency. A base currency the API does not know returns no records.

## Limitations

- The connector reads the latest rates only. It does not load past dates.

## Rate limits and errors

Each sync makes one request per central bank, one per base currency, and one for the list of banks. Each request counts against your plan.

- 401 and 403 fail the sync as a configuration error.
- 400 and 404 fail the sync as a configuration error. The usual cause is an unknown code in **Central banks**.
- 429 and 5xx responses are retried up to 5 times, waiting for the `Retry-After` header if there is one.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request | Subject |
|---------|------------|--------------|---------|
| 0.1.0   | 2026-12-30 | [94664](https://github.com/airbytehq/airbyte/pull/94664) | New Source: AllRatesToday |

</details>
