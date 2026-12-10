# Paymos Source Connector for Airbyte (`source-paymos`)

Official declarative Airbyte source connector for the [Paymos](https://paymos.io) Merchant API v1 (`https://api.paymos.io`).

Paymos is a custodial crypto payment processor supporting 4 stablecoins (`USDT`, `USDC`, `USD1`, `DAI`) and gold-backed `XAUT` across 13 mainnet deposit networks (11 withdrawal networks — `NEAR` and `SUI` are deposit-only), plus 45 fiat invoicing currencies.

## Streams

- `invoices` (`GET /v1/invoices`, Payment key `pk_*`, incremental `created_at`)
- `payment_channels` (`GET /v1/payment-channels`, Payment key `pk_*`, full refresh)
- `payment_channel_deposits` (`GET /v1/payment-channel-deposits`, Payment key `pk_*`, `SyncTokenCursor`)
- `refunds` (`GET /v1/refunds`, Payment key `pk_*`, incremental `created_at`)
- `withdrawals` (`GET /v1/withdrawals`, optional Payout key `rk_*`, incremental `created_at`)
- `balances` (`GET /v1/balances`, optional Payout key `rk_*`, unified per-asset snapshot)

## Authentication

Uses `components.PaymosHmacAuthenticator` (`source_declarative_manifest.components.PaymosHmacAuthenticator`) implementing Paymos's canonical per-request `HMAC-SHA256` signature protocol (`Authorization: HMAC-SHA256 {api_key}:{base64_signature}` + `X-Request-Timestamp`), origin pinning to `https://api.paymos.io`, secret scrubbing via `add_to_secrets`, and fail-closed Payment (`pk_*`) vs Payout (`rk_*`) scope and live/test parity checks.

## Documentation

- [Paymos Overview](https://paymos.io/docs/overview)
- [Paymos Server SDKs & API Reference](https://paymos.io/docs/server-sdks)
- [Supported Currencies & Networks](https://paymos.io/docs/supported-currencies)
- [Airbyte Connector Guide (`docs/paymos.md`)](./docs/paymos.md)

## Running unit tests

```bash
pip install "airbyte-cdk==7.49.0" pytest requests-mock pyyaml
pytest unit_tests -v
```

## License

Licensed under the Elastic License 2.0 (ELv2). See [LICENSE](./LICENSE).
