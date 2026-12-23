# UniRate

[UniRate](https://unirateapi.com) is a currency exchange rate API covering fiat currencies and crypto assets, plus current EU VAT rates. This connector syncs the latest exchange rates for the base currencies you choose and the standard VAT rate of every EU member state.

## Prerequisites

- A UniRate API key. A [free key](https://unirateapi.com) covers both streams of this connector.

## Setup guide

1. In Airbyte, create a new source and select **UniRate**.
2. Enter your **API Key**.
3. Optionally list the **Base currencies** (ISO 4217 codes) to fetch rates for. The default is `USD`.
4. Select **Set up source**. The connection check requests the latest rates, so it fails if the key is wrong.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | Your UniRate API key, sent as the `api_key` query parameter. | |
| `base_currencies` | `array<string>` | ISO 4217 codes to fetch latest rates for. One `exchange_rates` record is emitted per code. | `["USD"]` |

## Streams

All endpoints are under `https://api.unirateapi.com/api`. See the [UniRate API documentation](https://unirateapi.com/apidocs/).

| Stream Name | Endpoint | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|----------|-------------|------------|--------------------|----------------------|
| exchange_rates | `GET /rates?from={base}` | base | No pagination | ✅ | ❌ |
| vat_rates | `GET /vat/rates` | country_code | No pagination | ✅ | ❌ |

Each `exchange_rates` record holds the base currency, the quoted amount and a `rates` object mapping currency codes to the value of one unit of the base currency. Run the sync on a schedule to build a rate history in your destination.

## Rate limits

UniRate returns HTTP 429 when the plan's request limit is reached. The connector retries with the `Retry-After` header, or with exponential backoff when the header is missing. A sync makes one request per base currency plus one for VAT rates.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.1.0 | 2026-12-21 | [94554](https://github.com/airbytehq/airbyte/pull/94554) | New Source: UniRate |

</details>
