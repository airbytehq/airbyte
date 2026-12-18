# Contributing to `source-paymos`

Thank you for contributing to the Paymos Airbyte declarative source connector!

## Architecture Overview

`source-paymos` is a manifest-only Airbyte low-code connector built on `docker.io/airbyte/source-declarative-manifest:7.49.0`:

- `manifest.yaml` defines all streams, error handling, pagination, incremental sync cursors (`DatetimeBasedCursor` and `SyncTokenCursor`), connection specification, and strict JSON schemas.
- `components.py` implements `PaymosHmacAuthenticator` for Paymos's per-request HMAC-SHA256 request signing and fail-closed credential scope/environment checks.
- `metadata.yaml` holds Airbyte registry metadata, `allowedHosts` (`api.paymos.io`), and the pinned `source-declarative-manifest` base image digest.
- `unit_tests/` verifies every stream, cursor, retry rule, error path, and HMAC signature against the real `airbyte-cdk` runtime using `requests_mock` (no live network calls).

## Local Setup

```bash
python -m venv .venv
source .venv/bin/activate  # On Windows: .venv\Scripts\activate
pip install "airbyte-cdk==7.49.0" pytest requests-mock pyyaml
```

## Running Tests

```bash
pytest unit_tests -v
```

All tests must run offline against `requests_mock` and must not depend on live Paymos API credentials.

## Guidelines

1. **Match the real Paymos Merchant API v1 contract:** Verify every endpoint path, query parameter name, timestamp format (`Unix seconds` vs `RFC 3339` on `/v1/refunds`), cursor rule, and wire field against the official [Paymos API documentation](https://paymos.io/docs/overview).
2. **Preserve key-scope and origin safety:** Never allow arbitrary user-supplied URLs, never weaken `allowedHosts`, and preserve strict Payment (`pk_*`) vs Payout (`rk_*`) scope isolation.
3. **Never commit real credentials:** Use clearly synthetic placeholder values in tests and `integration_tests/invalid_config.json` (never include real keys or literal `sk_live_` strings).
4. **Update schemas and docs together:** Any stream or spec change in `manifest.yaml` must update `docs/paymos.md`, `README.md`, and `unit_tests/test_paymos.py` in the same pull request.
