# exchangerates.dev

[exchangerates.dev](https://exchangerates.dev) is a currency exchange rate API. This connector syncs the daily rates of the currencies you choose against one base currency, the newest rate of every active currency, and the list of currencies the API knows.

## Prerequisites

- An exchangerates.dev API key. Create one at [exchangerates.dev](https://exchangerates.dev); the free plan needs no card. See the pricing page for the request allowance of each plan.

## Setup guide

1. In Airbyte, create a new source and select **exchangerates.dev**.
2. Enter your **API key**.
3. Enter the **Start date** (YYYY-MM-DD) of the first day of rates you want. It must not be earlier than 1980-01-01, where the history starts. A date in the future is treated as today.
4. Enter the **Currencies** to sync daily rates for, up to 10 codes such as `EUR`, `GBP` and `JPY`.
5. Optionally change the **Base currency**. The default is `USD`.
6. Select **Set up source**. The connection check requests the latest rates and the first window of daily rates, so it fails if the key, the currency codes or the start date are wrong. It counts as two requests.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | Your exchangerates.dev API key, sent in the `X-API-Key` header. | |
| `start_date` | `string` | First day of rates for the `exchange_rates` stream, `YYYY-MM-DD`. | |
| `symbols` | `array<string>` | 1 to 10 currency codes for the `exchange_rates` stream. | |
| `base_currency` | `string` | The currency the rates are quoted against. | `USD` |

## Supported sync modes

| Feature | Supported |
|---------|-----------|
| Full Refresh - Overwrite | ✅ |
| Full Refresh - Append | ✅ |
| Incremental - Append | ✅ (`exchange_rates`) |
| Incremental - Append + Deduped | ✅ (`exchange_rates`) |

## Streams

All endpoints are under `https://api.exchangerates.dev`. See the [exchangerates.dev API documentation](https://exchangerates.dev/docs/).

| Stream Name | Endpoint | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|----------|-------------|------------|--------------------|----------------------|
| exchange_rates | `GET /v1/rates/timeseries/{base}` | base, date, currency | Date windows of up to 365 days | ✅ | ✅ (`date`) |
| latest_rates | `GET /v1/rates/latest/{base}` | base, currency | No pagination | ✅ | ❌ |
| currencies | `GET /v1/rates/assets` | code | No pagination | ✅ | ❌ |

### Stream notes

- **exchange_rates** has one record per day and currency: `base`, `date`, `currency` and `rate` (how many units of the currency one unit of the base buys). Days without a stored rate, such as weekends for most fiat currencies, have no record. The first sync reads from **Start date** in windows of up to 365 days, so a long history is a few requests, not one per day.
- **exchange_rates** is incremental on `date`. Each sync starts 7 days before the last date it saw, because the rate of the current day can still change and a date two or more days back never does. Use **Incremental | Append + Deduped** to keep one record per day and currency.
- With a base other than USD, `exchange_rates` has no record for a day on which the base has no rate. In **latest_rates** a record's `base_fallback_date` is set when the base's own rate is older than `as_of`, and `rate_date` is then the older of the two dates.
- **latest_rates** returns the newest rate of every active currency, so the stream is a snapshot. Every record has `rate_date`, the day the rate is from. When the reply says a currency's rate is older than `as_of`, `fallback_date` holds that day. `as_of` is a date at 00:00 UTC, not a time of day. To keep a history of these snapshots, sync with **Full Refresh | Append**.
- **currencies** lists every code the API knows, active and retired. Retired codes (for example `DEM`) have history only: they work in **exchange_rates** for the dates in `historical_available_from` and `historical_available_to`, but not in **latest_rates**. For a compatibility alias, `canonical_code` names the code that is actually priced.
- Rates are requested with 10 decimal places.

## Rate limits and errors

A successful call counts as one request against your plan, however many days and currencies it returns. Failed calls never count. The API allows 1,000 requests a minute per key, and each plan has a daily request allowance that resets at 00:00 UTC.

- 401 and 403 fail the sync as a configuration error.
- 400 and 404 fail the sync as a configuration error. The usual cause is a currency code the API does not know: one unknown code fails the whole call. A retired currency as **Base currency** also fails, because it has history but no latest rate, and so does a **Start date** before 1980-01-01. Check the codes against the `currencies` stream.
- 429 is retried, waiting for the `Retry-After` header (up to 10 minutes) and otherwise with exponential backoff, up to 5 times. If your daily allowance is spent, the sync fails after the retries; run it again after the allowance resets.
- 500, 502, 503 and 504 are retried with the same backoff.

A sync makes one request per 365 days of history for **exchange_rates**, plus one each for **latest_rates** and **currencies**. After the first sync, a daily sync normally makes three requests. If every currency you chose is retired, the cursor stays at its last day with data, so each sync reads again from there.

## Limitations

- **exchange_rates** takes one base currency and at most 10 currencies per source. For more currencies or another base, create another source. For every active currency against one base, use **latest_rates**.
- The cursor of **exchange_rates** is one date for the whole stream. If you add a currency, change the base currency or move **Start date** earlier, reset the stream (**Clear data**) and sync again to load the older history. Otherwise the new settings only fetch from the saved date on.
- The connector syncs fiat currencies. It does not sync crypto assets.
- The connector reads the newest rate, not historical snapshots of it. If you need the latest rate stored at each sync, use **Full Refresh | Append** on **latest_rates**.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request | Subject |
|---------|------------|--------------|---------|
| 0.1.0   | 2026-12-23 | [PR_NUMBER](https://github.com/airbytehq/airbyte/pull/PR_NUMBER) | New Source: exchangerates.dev |

</details>
