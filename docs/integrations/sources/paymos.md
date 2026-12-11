# Paymos

The Paymos source syncs merchant payment, refund, withdrawal, and balance data from the [Paymos Merchant API v1](https://paymos.io/docs/server-sdks). [Paymos](https://paymos.io) is a custodial crypto payment processor supporting 4 stablecoins (`USDT`, `USDC`, `USD1`, `DAI`) and gold-backed `XAUT` across 13 mainnet deposit networks (11 withdrawal networks — `NEAR` and `SUI` are deposit-only), plus 45 fiat invoicing currencies.

## Prerequisites

- A [Paymos](https://paymos.io) merchant account. Both Sandbox and Production share `https://api.paymos.io`; your API key prefix selects the environment (`pk_test_*` / `rk_test_*` for Sandbox, `pk_live_*` / `rk_live_*` for Production).
- A **Payment API Key** (`pk_live_*` or `pk_test_*`) and **Payment API Secret** created in the Paymos Dashboard under **Developer → API Keys** — required for `invoices`, `payment_channels`, `payment_channel_deposits`, and `refunds`.
- *(Optional)* A **Payout API Key** (`rk_live_*` or `rk_test_*`) and **Payout API Secret** from the **same** environment — required only if you enable the `withdrawals` or `balances` streams. If an IP allowlist is configured on your Payout key (required on live Payout keys while your account's withdrawal whitelist is off), add your Airbyte egress static IP addresses so Paymos does not reject requests with `401 ip_not_allowed`.

See the [Paymos overview](https://paymos.io/docs/overview) and [supported currencies reference](https://paymos.io/docs/supported-currencies) for details.

## Setup guide

### Step 1: Create Paymos API credentials

1. Sign in to the Paymos Merchant Dashboard and switch to **Sandbox** or **Production**.
2. Open **Developer → API Keys** and create a **Payment** key pair (`pk_test_*` or `pk_live_*` plus its HMAC-SHA256 signing secret).
3. If you also plan to sync `withdrawals` or `balances`, create a **Payout** key pair (`rk_test_*` or `rk_live_*` plus its HMAC-SHA256 signing secret) in the **same** environment. Paymos separates Payment and Payout scopes by design, so Payment keys cannot read `withdrawals` or `balances`. If your Payout key enforces an IP allowlist, add your Airbyte worker egress IPs under **Developer → API Keys**.
4. Copy the key IDs and signing secrets — signing secrets are shown only once at creation time.

<HideInUI>

### Step 2: Set up the Paymos connector in Airbyte

1. In Airbyte, go to **Sources** and click **+ New source**.
2. Select **Paymos** from the source list and enter a **Source name**.
3. Enter your **Payment API Key** (`payment_api_key`) and **Payment API Secret** (`payment_api_secret`).
4. *(Optional)* Enter your **Payout API Key** (`payout_api_key`) and **Payout API Secret** (`payout_api_secret`) if you want to sync `withdrawals` or `balances`. Both pairs must belong to the same environment.
5. *(Optional)* Enter a **Project ID** (`project_id`, for example `prj_3Kd9...`) to scope `invoices`, `payment_channels`, and `payment_channel_deposits` to one project.
6. *(Optional)* Enter a **Start Date** (`start_date`, UTC ISO 8601 `YYYY-MM-DDTHH:MM:SSZ`) to bound initial syncs for `invoices`, `payment_channel_deposits`, `refunds`, and `withdrawals`.
7. *(Optional)* Adjust **Page Size** (`page_size`, `1` to `100`, default `100`).
8. Click **Set up source** and wait for the connection check to pass.

</HideInUI>

## Supported sync modes

The Paymos source connector supports the following [sync modes](https://docs.airbyte.com/cloud/core-concepts#connection-sync-modes):

- Full Refresh - Overwrite
- Full Refresh - Append
- Incremental - Append
- Incremental - Append + Deduped

## Supported streams

| Stream | Endpoint | Key scope | Primary key | Incremental sync |
| --- | --- | --- | --- | --- |
| `invoices` | `GET /v1/invoices` | Payment (`pk_*`) | `invoice_id` | Yes (`created_at`, 1-day lookback) |
| `payment_channels` | `GET /v1/payment-channels` | Payment (`pk_*`) | `id` | Full refresh (keyset cursor) |
| `payment_channel_deposits` | `GET /v1/payment-channel-deposits` | Payment (`pk_*`) | `id` | Yes (`SyncTokenCursor` over `next_cursor`) |
| `refunds` | `GET /v1/refunds` | Payment (`pk_*`) | `withdrawal_id` | Yes (`created_at`, RFC 3339 `created_from`, 1-day lookback) |
| `withdrawals` | `GET /v1/withdrawals` | Payout (`rk_*`) | `withdrawal_id` | Yes (`created_at`, 1-day lookback) |
| `balances` | `GET /v1/balances` | Payout (`rk_*`) | `currency` | Full refresh snapshot |

## Authentication and security

Every request is signed with Paymos's canonical per-request `HMAC-SHA256` protocol (`Authorization: HMAC-SHA256 {api_key}:{base64_signature}` and `X-Request-Timestamp`). The connector enforces HTTPS to `api.paymos.io` only, scrubs configured secrets from Airbyte logs, and validates Payment (`pk_*`) vs Payout (`rk_*`) scope isolation and live/test parity before sending any HTTP request.

## Performance and rate limits

Paymos enforces account-level API rate limits (30 requests/second on read endpoints). The connector retries `HTTP 429` responses honoring `Retry-After` and retries transient `HTTP 5xx` responses with exponential backoff (up to 5 retries). `HTTP 400`, `401`, `403`, and `HTTP 503` with `code: payment_channels_disabled` fail fast as configuration errors without burning retries.

## Limitations

- `withdrawals` and `balances` require a Payout (`rk_*`) key pair from the same environment as your Payment (`pk_*`) key pair. If you only configure Payment credentials, leave `withdrawals` and `balances` disabled in your catalog.
- Paymos does not mix Sandbox (`*_test_*`) and Production (`*_live_*`) credentials in one connection. Create separate sources for Sandbox and Production.
- The `/v1/payment-channel-deposits` cursor expires after 24 hours; if a sync has been paused for more than 24 hours and Paymos returns `HTTP 400`, reset the `payment_channel_deposits` stream to re-sync from `start_date`.

## Reference

| Version | Date | Pull Request | Subject |
| :--- | :--- | :--- | :--- |
| 0.0.1 | 2026-12-10 | — | Initial release: `invoices`, `payment_channels`, `payment_channel_deposits`, `refunds`, `withdrawals`, and `balances` |
