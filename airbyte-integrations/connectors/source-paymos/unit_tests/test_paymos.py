# Copyright (c) 2026 Paymos Labs. Licensed under the Elastic License 2.0 (ELv2).

"""Unit tests for Airbyte declarative source `source-paymos` against real `airbyte-cdk`."""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import logging
import time
import uuid
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, unquote, urlsplit

import jsonschema
import pytest
import requests
import requests_mock
import yaml

from airbyte_cdk.models import (
    AirbyteMessage,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    FailureType,
    Status,
    SyncMode,
    Type,
)
from airbyte_cdk.sources.declarative.yaml_declarative_source import (
    YamlDeclarativeSource,
)
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.state_builder import StateBuilder
from airbyte_cdk.utils.traced_exception import AirbyteTracedException
from source_declarative_manifest.components import (
    PAYMOS_TIMESTAMP_HEADER,
    PaymosHmacAuthenticator,
    build_string_to_sign,
    compute_hmac_signature,
    sha256_hex,
)

_CI_MANIFEST_DIR = Path("/airbyte/integration_code/source_declarative_manifest")
CONNECTOR_ROOT = (
    _CI_MANIFEST_DIR if _CI_MANIFEST_DIR.exists() else Path(__file__).resolve().parent.parent
)
MANIFEST_PATH = CONNECTOR_ROOT / "manifest.yaml"
METADATA_PATH = Path(__file__).resolve().parent.parent / "metadata.yaml"
LOGGER = logging.getLogger("source_paymos_test")

# Build synthetic test credentials dynamically so no secret-scanner literal is hardcoded.
TEST_PK = "_".join(("pk", "test", "airbyte", "pay", "001"))
TEST_PK_SECRET = "_".join(("sk", "test", "airbyte", "pay", "secret", "001"))
TEST_RK = "_".join(("rk", "test", "airbyte", "out", "001"))
TEST_RK_SECRET = "_".join(("sk", "test", "airbyte", "out", "secret", "001"))
LIVE_PK = "_".join(("pk", "live", "airbyte", "pay", "001"))
LIVE_PK_SECRET = "_".join(("sk", "live", "airbyte", "pay", "secret", "001"))
LIVE_RK = "_".join(("rk", "live", "airbyte", "out", "001"))
LIVE_RK_SECRET = "_".join(("sk", "live", "airbyte", "out", "secret", "001"))

BASE_PAYMENT_CONFIG: dict[str, Any] = {
    "payment_api_key": TEST_PK,
    "payment_api_secret": TEST_PK_SECRET,
}

FULL_CONFIG: dict[str, Any] = {
    "payment_api_key": TEST_PK,
    "payment_api_secret": TEST_PK_SECRET,
    "payout_api_key": TEST_RK,
    "payout_api_secret": TEST_RK_SECRET,
    "project_id": "prj_airbyte01",
    "start_date": "2026-12-01T00:00:00Z",
    "page_size": 100,
}


def build_source(
    config: dict[str, Any] | None = None,
    state: Any = None,
) -> YamlDeclarativeSource:
    cfg = config if config is not None else BASE_PAYMENT_CONFIG
    return YamlDeclarativeSource(
        path_to_yaml=str(MANIFEST_PATH),
        catalog=CatalogBuilder().build(),
        config=cfg,
        state=state if state is not None else StateBuilder().build(),
    )


def read_stream(
    stream_name: str,
    config: dict[str, Any] | None = None,
    *,
    sync_mode: SyncMode = SyncMode.full_refresh,
    state: Any = None,
) -> list[AirbyteMessage]:
    cfg = config if config is not None else BASE_PAYMENT_CONFIG
    source = build_source(cfg, state=state)
    catalog = source.discover(LOGGER, cfg)
    target = next(s for s in catalog.streams if s.name == stream_name)
    configured = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=target,
                sync_mode=sync_mode,
                destination_sync_mode=DestinationSyncMode.overwrite,
            )
        ]
    )
    return list(source.read(LOGGER, cfg, configured, state=state))


def extract_records(messages: list[AirbyteMessage]) -> list[dict[str, Any]]:
    return [m.record.data for m in messages if m.type == Type.RECORD and m.record is not None]


def verify_wire_hmac(request: Any, expected_key: str, expected_secret: str) -> None:
    """Verify outgoing wire request carries a valid Paymos HMAC-SHA256 signature."""
    auth = request.headers.get("Authorization")
    ts = request.headers.get(PAYMOS_TIMESTAMP_HEADER)
    assert auth is not None and auth.startswith(f"HMAC-SHA256 {expected_key}:")
    assert ts is not None and ts.isdigit()

    parsed = urlsplit(request.url)
    assert parsed.scheme == "https"
    assert parsed.netloc.lower() == "api.paymos.io"

    path = unquote(parsed.path) if parsed.path else "/"
    query = f"?{parsed.query}" if parsed.query else ""
    body = request.body or b""
    if isinstance(body, str):
        body = body.encode("utf-8")
    body_hash = hashlib.sha256(body).hexdigest() if body else ""
    sts = f"{ts}\n{request.method.upper()}\n{path}\n{query}\n{body_hash}"
    expected_sig = base64.b64encode(
        hmac.new(expected_secret.encode("utf-8"), sts.encode("utf-8"), hashlib.sha256).digest()
    ).decode("ascii")
    assert auth == f"HMAC-SHA256 {expected_key}:{expected_sig}"


# ── Manifest, Spec & Metadata validation ──────────────────────────────────────


def test_metadata_yaml_and_allowed_hosts() -> None:
    meta = yaml.safe_load(METADATA_PATH.read_text(encoding="utf-8"))
    assert meta["metadataSpecVersion"] == "1.0"
    data = meta["data"]
    assert data["connectorType"] == "source"
    assert data["dockerRepository"] == "airbyte/source-paymos"
    assert data["allowedHosts"]["hosts"] == ["api.paymos.io"]
    assert data["documentationUrl"] == "https://docs.airbyte.com/integrations/sources/paymos"
    assert "language:manifest-only" in data["tags"]
    assert "cdk:low-code" in data["tags"]
    assert (Path(__file__).resolve().parent.parent / data["icon"]).is_file()


def test_spec_and_discover_all_six_streams() -> None:
    source = build_source(BASE_PAYMENT_CONFIG)
    spec = source.spec(LOGGER)
    props = spec.connectionSpecification["properties"]
    assert set(spec.connectionSpecification["required"]) == {
        "payment_api_key",
        "payment_api_secret",
    }
    assert props["payment_api_secret"]["airbyte_secret"] is True
    assert props["payout_api_secret"]["airbyte_secret"] is True

    catalog = source.discover(LOGGER, BASE_PAYMENT_CONFIG)
    streams = {s.name: s for s in catalog.streams}
    assert set(streams.keys()) == {
        "invoices",
        "payment_channels",
        "payment_channel_deposits",
        "refunds",
        "withdrawals",
        "balances",
    }
    assert streams["invoices"].source_defined_primary_key == [["invoice_id"]]
    assert streams["payment_channels"].source_defined_primary_key == [["id"]]
    assert streams["payment_channel_deposits"].source_defined_primary_key == [["id"]]
    assert streams["refunds"].source_defined_primary_key == [["withdrawal_id"]]
    assert streams["withdrawals"].source_defined_primary_key == [["withdrawal_id"]]
    assert streams["balances"].source_defined_primary_key == [["currency"]]


# ── Connection Check ──────────────────────────────────────────────────────────


def test_check_connection_success() -> None:
    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/invoices",
            json={"items": [], "next_cursor": None},
        )
        source = build_source(BASE_PAYMENT_CONFIG)
        result = source.check(LOGGER, BASE_PAYMENT_CONFIG)
        assert result.status == Status.SUCCEEDED
        assert len(m.request_history) == 1
        verify_wire_hmac(m.request_history[0], TEST_PK, TEST_PK_SECRET)
        qs = parse_qs(urlsplit(m.request_history[0].url).query, keep_blank_values=True)
        # Ensure empty project_id is not sent as a blank query param
        assert qs.get("project_id", []) != [""]
        assert qs["limit"] == ["100"]


def test_check_connection_401_fails_fast_without_retries() -> None:
    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/invoices",
            status_code=401,
            json={
                "type": "https://paymos.io/docs/errors/codes#invalid_signature",
                "title": "Unauthorized",
                "status": 401,
                "detail": "Invalid signature",
            },
        )
        source = build_source(BASE_PAYMENT_CONFIG)
        result = source.check(LOGGER, BASE_PAYMENT_CONFIG)
        assert result.status == Status.FAILED
        assert len(m.request_history) == 1


# ── Invoices Stream ───────────────────────────────────────────────────────────


def test_invoices_multi_page_pagination_and_filters() -> None:
    page1 = {
        "items": [
            {
                "invoice_id": "inv_001",
                "project_id": "prj_airbyte01",
                "external_order_id": "ord-1",
                "client_id": "cust-1",
                "status": "paid",
                "is_final": True,
                "is_test": True,
                "amount": "100.00",
                "currency": "USDT",
                "network": "TRC20",
                "created_at": 1796083200,
                "expires_at": 1796086800,
                "completed_at": 1796083500,
                "paid_late_at": None,
            }
        ],
        "next_cursor": "cur_inv_2",
    }
    page2 = {
        "items": [
            {
                "invoice_id": "inv_002",
                "project_id": "prj_airbyte01",
                "external_order_id": "ord-2",
                "client_id": None,
                "status": "paid_over",
                "is_final": True,
                "is_test": True,
                "amount": "1.25",
                "currency": "XAUT",
                "network": "ERC20",
                "created_at": 1796090400,
                "expires_at": 1796094000,
                "completed_at": 1796090600,
                "paid_late_at": None,
            }
        ],
        "next_cursor": None,
    }
    with requests_mock.Mocker() as m:
        m.get("https://api.paymos.io/v1/invoices", [{"json": page1}, {"json": page2}])
        records = extract_records(read_stream("invoices", FULL_CONFIG))

    assert [r["invoice_id"] for r in records] == ["inv_001", "inv_002"]
    assert len(m.request_history) == 2
    for req in m.request_history:
        verify_wire_hmac(req, TEST_PK, TEST_PK_SECRET)
    q0 = parse_qs(urlsplit(m.request_history[0].url).query)
    q1 = parse_qs(urlsplit(m.request_history[1].url).query)
    assert q0["project_id"] == ["prj_airbyte01"]
    assert q0["limit"] == ["100"]
    assert q0["created_from"][0].isdigit()
    assert q1["cursor"] == ["cur_inv_2"]


# ── Payment Channels Stream ───────────────────────────────────────────────────


def test_payment_channels_pagination() -> None:
    p1 = {
        "items": [
            {
                "id": "pch_001",
                "project_id": "prj_airbyte01",
                "external_id": "user-42",
                "status": "active",
                "is_accepting_payments": True,
                "is_fully_provisioned": True,
                "is_test": True,
                "applied_fee_percent": 1.0,
                "customer_fee_percent": 0,
                "networks": [],
                "created_at": 1796083200,
                "updated_at": 1796083200,
            }
        ],
        "next_cursor": "pch_next",
    }
    p2 = {
        "items": [
            {
                "id": "pch_002",
                "project_id": "prj_airbyte01",
                "external_id": "user-43",
                "status": "blocked",
                "is_accepting_payments": False,
                "is_fully_provisioned": True,
                "is_test": True,
                "applied_fee_percent": 1.0,
                "customer_fee_percent": 0,
                "networks": [],
                "created_at": 1796169600,
                "updated_at": 1796169600,
            }
        ],
        "next_cursor": None,
    }
    with requests_mock.Mocker() as m:
        m.get("https://api.paymos.io/v1/payment-channels", [{"json": p1}, {"json": p2}])
        records = extract_records(read_stream("payment_channels", FULL_CONFIG))

    assert [r["id"] for r in records] == ["pch_001", "pch_002"]
    assert len(m.request_history) == 2
    for req in m.request_history:
        verify_wire_hmac(req, TEST_PK, TEST_PK_SECRET)


def test_payment_channels_disabled_503_fails_fast_without_retries() -> None:
    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/payment-channels",
            status_code=503,
            json={"code": "payment_channels_disabled", "status": 503, "detail": "Disabled"},
        )
        with pytest.raises(AirbyteTracedException) as exc_info:
            read_stream("payment_channels", FULL_CONFIG)
        assert exc_info.value.failure_type == FailureType.config_error
        assert len(m.request_history) == 1


# ── Payment Channel Deposits Stream (Non-null next_cursor + SyncTokenCursor) ─


def _deposit_item(idx: int) -> dict[str, Any]:
    return {
        "id": f"pcd_{idx:04d}",
        "payment_channel_id": "pch_001",
        "project_id": "prj_airbyte01",
        "payment_channel_external_id": "user-42",
        "status": "confirmed",
        "is_final": True,
        "is_test": True,
        "currency": "USDT",
        "network": "TRC20",
        "chain_id": 728126428,
        "contract_address": "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t",
        "gross": "50.00",
        "fee": "0.50",
        "net": "49.50",
        "applied_fee_percent": 1.0,
        "customer_fee_percent": 0,
        "tx_hash": f"0x{idx:064x}",
        "transfer_id": f"tr_{idx:04d}",
        "source_address": "TLa2f6VPqDgRE67v1736s7bJ8Ray5wYjU7",
        "destination_address": "TNPeeaaFB7K9cmo4uQpcU32zGK8G1NYqeL",
        "block_height": 70000000 + idx,
        "first_included_block_timestamp": 1796083200,
        "explorer_url": f"https://tronscan.org/#/transaction/0x{idx:064x}",
        "created_at": 1796083200,
        "updated_at": 1796083260,
        "confirmed_at": 1796083260,
    }


def test_deposits_stops_on_empty_page_even_with_non_null_next_cursor() -> None:
    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/payment-channel-deposits",
            json={"items": [], "next_cursor": "still_non_null_cursor"},
        )
        records = extract_records(read_stream("payment_channel_deposits", FULL_CONFIG))

    assert records == []
    assert len(m.request_history) == 1
    verify_wire_hmac(m.request_history[0], TEST_PK, TEST_PK_SECRET)


def test_deposits_paginates_full_page_then_stops_on_short_page() -> None:
    cfg = {**FULL_CONFIG, "page_size": 2}
    page1 = {"items": [_deposit_item(0), _deposit_item(1)], "next_cursor": "dep_cur_2"}
    page2 = {"items": [_deposit_item(2)], "next_cursor": "dep_cur_3"}
    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/payment-channel-deposits",
            [{"json": page1}, {"json": page2}],
        )
        records = extract_records(read_stream("payment_channel_deposits", cfg))

    assert [r["id"] for r in records] == ["pcd_0000", "pcd_0001", "pcd_0002"]
    assert len(m.request_history) == 2
    assert parse_qs(urlsplit(m.request_history[1].url).query)["cursor"] == ["dep_cur_2"]


def test_deposits_stops_when_blocked_position_reported() -> None:
    cfg = {**FULL_CONFIG, "page_size": 2}
    page1 = {
        "items": [_deposit_item(0), _deposit_item(1)],
        "next_cursor": "dep_cur_blocked",
        "blocked": {"deposit_id": "pcd_9999", "reason": "booked_auth_missing"},
    }
    with requests_mock.Mocker() as m:
        m.get("https://api.paymos.io/v1/payment-channel-deposits", json=page1)
        records = extract_records(read_stream("payment_channel_deposits", cfg))

    assert len(records) == 2
    assert len(m.request_history) == 1


# ── Refunds Stream (RFC 3339 created_from + Payment key) ──────────────────────


def test_refunds_uses_rfc3339_created_from_and_payment_key() -> None:
    page1 = {
        "items": [
            {
                "withdrawal_id": "wdr_ref_001",
                "invoice_id": "inv_001",
                "mode": "full",
                "status": "completed",
                "is_final": True,
                "is_test": True,
                "amount": "100.00",
                "currency": "USDT",
                "network": "TRC20",
                "created_at": 1796085000,
            }
        ],
        "next_cursor": None,
    }
    with requests_mock.Mocker() as m:
        m.get("https://api.paymos.io/v1/refunds", json=page1)
        records = extract_records(read_stream("refunds", FULL_CONFIG))

    assert [r["withdrawal_id"] for r in records] == ["wdr_ref_001"]
    assert len(m.request_history) == 1
    verify_wire_hmac(m.request_history[0], TEST_PK, TEST_PK_SECRET)
    q0 = parse_qs(urlsplit(m.request_history[0].url).query)
    assert q0["created_from"] == ["2026-12-01T00:00:00Z"]


# ── Payout Streams (Withdrawals & Balances — rk_* key required) ───────────────


def test_withdrawals_uses_payout_key_and_paginates() -> None:
    p1 = {
        "items": [
            {
                "withdrawal_id": "wdr_001",
                "external_order_id": "payout-1",
                "status": "completed",
                "is_final": True,
                "is_test": True,
                "amount": "200.00",
                "fee": "0.95",
                "currency": "USDT",
                "network": "TRC20",
                "destination_address": "TNPeeaaFB7K9cmo4uQpcU32zGK8G1NYqeL",
                "created_at": 1796083200,
                "completed_at": 1796083320,
                "failed_at": None,
                "cancelled_at": None,
            }
        ],
        "next_cursor": "wdr_p2",
    }
    p2 = {
        "items": [
            {
                "withdrawal_id": "wdr_002",
                "external_order_id": "payout-2",
                "status": "failed",
                "is_final": True,
                "is_test": True,
                "amount": "50.00",
                "fee": "0.10",
                "currency": "USDC",
                "network": "BASE",
                "destination_address": "0x000000000000000000000000000000000000dEaD",
                "created_at": 1796169600,
                "completed_at": None,
                "failed_at": 1796169660,
                "cancelled_at": None,
            }
        ],
        "next_cursor": None,
    }
    with requests_mock.Mocker() as m:
        m.get("https://api.paymos.io/v1/withdrawals", [{"json": p1}, {"json": p2}])
        records = extract_records(read_stream("withdrawals", FULL_CONFIG))

    assert [r["withdrawal_id"] for r in records] == ["wdr_001", "wdr_002"]
    assert len(m.request_history) == 2
    for req in m.request_history:
        verify_wire_hmac(req, TEST_RK, TEST_RK_SECRET)


def test_balances_reads_root_json_array_with_payout_key() -> None:
    payload = [
        {"currency": "USDT", "available": "1250.50"},
        {"currency": "USDC", "available": "400.00"},
        {"currency": "XAUT", "available": "0.500000"},
    ]
    with requests_mock.Mocker() as m:
        m.get("https://api.paymos.io/v1/balances", json=payload)
        records = extract_records(read_stream("balances", FULL_CONFIG))

    assert records == payload
    assert len(m.request_history) == 1
    verify_wire_hmac(m.request_history[0], TEST_RK, TEST_RK_SECRET)


def test_payout_stream_without_payout_keys_fails_closed_before_http() -> None:
    with requests_mock.Mocker() as m:
        with pytest.raises(AirbyteTracedException) as exc_info:
            read_stream("balances", BASE_PAYMENT_CONFIG)
        assert exc_info.value.failure_type == FailureType.config_error
        assert len(m.request_history) == 0


# ── Retry & Error Handling ────────────────────────────────────────────────────


def test_429_and_503_retried_with_fresh_hmac_signature(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(time, "sleep", lambda _s: None)
    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/invoices",
            [
                {"status_code": 429, "headers": {"Retry-After": "0"}, "json": {"detail": "slow down"}},
                {"status_code": 503, "headers": {"Retry-After": "0"}, "json": {"detail": "unavailable"}},
                {
                    "status_code": 200,
                    "json": {"items": [{"invoice_id": "inv_ok", "created_at": 1796083200}], "next_cursor": None},
                },
            ],
        )
        records = extract_records(read_stream("invoices", BASE_PAYMENT_CONFIG))

    assert [r["invoice_id"] for r in records] == ["inv_ok"]
    assert len(m.request_history) == 3
    for req in m.request_history:
        verify_wire_hmac(req, TEST_PK, TEST_PK_SECRET)


def test_403_fails_fast_as_config_error() -> None:
    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/balances",
            status_code=403,
            json={"code": "payout_key_required", "status": 403},
        )
        with pytest.raises(AirbyteTracedException) as exc_info:
            read_stream("balances", FULL_CONFIG)
        assert exc_info.value.failure_type == FailureType.config_error
        assert len(m.request_history) == 1


# ── Security & Authenticator Unit Tests ───────────────────────────────────────


def test_swapped_keys_and_mixed_environments_fail_closed() -> None:
    req_pay = requests.Request("GET", "https://api.paymos.io/v1/invoices").prepare()
    req_out = requests.Request("GET", "https://api.paymos.io/v1/balances").prepare()

    # rk_* in Payment slot
    with pytest.raises(AirbyteTracedException) as e1:
        PaymosHmacAuthenticator(
            config={"payment_api_key": TEST_RK, "payment_api_secret": TEST_PK_SECRET},
            parameters={},
            key_scope="payment",
        )(req_pay)
    assert e1.value.failure_type == FailureType.config_error

    # pk_* in Payout slot
    with pytest.raises(AirbyteTracedException) as e2:
        PaymosHmacAuthenticator(
            config={
                "payment_api_key": TEST_PK,
                "payment_api_secret": TEST_PK_SECRET,
                "payout_api_key": TEST_PK,
                "payout_api_secret": TEST_RK_SECRET,
            },
            parameters={},
            key_scope="payout",
        )(req_out)
    assert e2.value.failure_type == FailureType.config_error

    # Mixed live key + test secret
    with pytest.raises(AirbyteTracedException) as e3:
        PaymosHmacAuthenticator(
            config={"payment_api_key": LIVE_PK, "payment_api_secret": TEST_PK_SECRET},
            parameters={},
            key_scope="payment",
        )(req_pay)
    assert e3.value.failure_type == FailureType.config_error

    # Mixed live payment + test payout
    with pytest.raises(AirbyteTracedException) as e4:
        PaymosHmacAuthenticator(
            config={
                "payment_api_key": LIVE_PK,
                "payment_api_secret": LIVE_PK_SECRET,
                "payout_api_key": TEST_RK,
                "payout_api_secret": TEST_RK_SECRET,
            },
            parameters={},
            key_scope="payout",
        )(req_out)
    assert e4.value.failure_type == FailureType.config_error

    # Partial payout credentials fail closed even on payment scope
    with pytest.raises(AirbyteTracedException) as e5:
        PaymosHmacAuthenticator(
            config={
                "payment_api_key": TEST_PK,
                "payment_api_secret": TEST_PK_SECRET,
                "payout_api_key": TEST_RK,
            },
            parameters={},
            key_scope="payment",
        )(req_pay)
    assert e5.value.failure_type == FailureType.config_error


def test_authenticator_rejects_untrusted_hosts_and_cleartext_http() -> None:
    auth = PaymosHmacAuthenticator(config=BASE_PAYMENT_CONFIG, parameters={}, key_scope="payment")
    for bad_url in (
        "http://api.paymos.io/v1/invoices",
        "https://evil.example.com/v1/invoices",
        "https://169.254.169.254/latest/meta-data/",
        "https://localhost/v1/invoices",
    ):
        req = requests.Request("GET", bad_url).prepare()
        with pytest.raises(AirbyteTracedException) as exc_info:
            auth(req)
        assert exc_info.value.failure_type == FailureType.config_error


def test_authenticator_repr_never_leaks_secrets() -> None:
    auth = PaymosHmacAuthenticator(config=FULL_CONFIG, parameters={}, key_scope="payment")
    text = f"{auth!r} {auth!s}"
    assert TEST_PK_SECRET not in text
    assert TEST_RK_SECRET not in text
    assert auth.get_auth_header() == {}


def test_hmac_empty_body_uses_empty_string_not_empty_sha256() -> None:
    assert sha256_hex(None) == ""
    assert sha256_hex(b"") == ""
    assert sha256_hex("") == ""
    payload = build_string_to_sign("1700000000", "get", "/v1/invoices", "?limit=100", b"")
    assert payload == "1700000000\nGET\n/v1/invoices\n?limit=100\n"
    expected = base64.b64encode(
        hmac.new(TEST_PK_SECRET.encode("utf-8"), payload.encode("utf-8"), hashlib.sha256).digest()
    ).decode("ascii")
    assert compute_hmac_signature(TEST_PK_SECRET, payload) == expected


# ── Incremental State Resume, Lookback & Upstream Submission Hygiene ──────────


def test_deposits_sync_token_cursor_state_commit_and_multi_page_resume() -> None:
    """`SyncTokenCursor` commits `next_cursor`, replays it on run 2, and paginates run 2 without key collision."""
    cfg = {**FULL_CONFIG, "page_size": 2}
    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/payment-channel-deposits",
            [
                {"json": {"items": [_deposit_item(0), _deposit_item(1)], "next_cursor": "dep_r1_p2"}},
                {"json": {"items": [_deposit_item(2)], "next_cursor": "dep_r1_final"}},
            ],
        )
        msgs1 = read_stream("payment_channel_deposits", cfg, sync_mode=SyncMode.incremental)

    assert [r["id"] for r in extract_records(msgs1)] == ["pcd_0000", "pcd_0001", "pcd_0002"]
    state_msgs1 = [msg.state for msg in msgs1 if msg.type == Type.STATE and msg.state is not None]
    assert state_msgs1
    saved_state = state_msgs1[-1]
    assert saved_state.stream.stream_state.__dict__["state_type"] == "sync_token"
    assert saved_state.stream.stream_state.__dict__["token"] == "dep_r1_final"

    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/payment-channel-deposits",
            [
                {"json": {"items": [_deposit_item(3), _deposit_item(4)], "next_cursor": "dep_r2_p2"}},
                {"json": {"items": [_deposit_item(5)], "next_cursor": "dep_r2_final"}},
            ],
        )
        msgs2 = read_stream(
            "payment_channel_deposits",
            cfg,
            sync_mode=SyncMode.incremental,
            state=[saved_state],
        )

    assert [r["id"] for r in extract_records(msgs2)] == ["pcd_0003", "pcd_0004", "pcd_0005"]
    assert len(m.request_history) == 2
    q0 = parse_qs(urlsplit(m.request_history[0].url).query)
    q1 = parse_qs(urlsplit(m.request_history[1].url).query)
    assert q0["cursor"] == ["dep_r1_final"]
    assert q1["cursor"] == ["dep_r2_p2"]
    state_msgs2 = [msg.state for msg in msgs2 if msg.type == Type.STATE and msg.state is not None]
    assert state_msgs2[-1].stream.stream_state.__dict__["token"] == "dep_r2_final"


def test_incremental_lookback_window_on_invoices_and_refunds() -> None:
    """Resuming from a saved cursor rewinds `created_from` by P1D (86400s) for late status updates."""
    day3_unix = 1796256000  # 2026-12-03T00:00:00Z
    day2_unix = day3_unix - 86400  # 2026-12-02T00:00:00Z

    inv_state = StateBuilder().with_stream_state("invoices", {"created_at": str(day3_unix)}).build()
    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/invoices",
            json={"items": [{"invoice_id": "inv_late", "created_at": day3_unix + 60}], "next_cursor": None},
        )
        records = extract_records(
            read_stream("invoices", FULL_CONFIG, sync_mode=SyncMode.incremental, state=inv_state)
        )
    assert [r["invoice_id"] for r in records] == ["inv_late"]
    assert parse_qs(urlsplit(m.request_history[0].url).query)["created_from"] == [str(day2_unix)]

    ref_state = StateBuilder().with_stream_state("refunds", {"created_at": "2026-12-03T00:00:00Z"}).build()
    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/refunds",
            json={"items": [{"withdrawal_id": "wdr_ref_late", "created_at": day3_unix + 60}], "next_cursor": None},
        )
        ref_records = extract_records(
            read_stream("refunds", FULL_CONFIG, sync_mode=SyncMode.incremental, state=ref_state)
        )
    assert [r["withdrawal_id"] for r in ref_records] == ["wdr_ref_late"]
    assert parse_qs(urlsplit(m.request_history[0].url).query)["created_from"] == ["2026-12-02T00:00:00Z"]


def test_expired_deposit_cursor_400_fails_fast_as_config_error() -> None:
    stale_state = (
        StateBuilder()
        .with_stream_state("payment_channel_deposits", {"state_type": "sync_token", "token": "cur_expired"})
        .build()
    )
    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/payment-channel-deposits",
            status_code=400,
            json={"code": "pagination_cursor_invalid", "status": 400, "detail": "Cursor expired"},
        )
        with pytest.raises(AirbyteTracedException) as exc_info:
            read_stream(
                "payment_channel_deposits",
                FULL_CONFIG,
                sync_mode=SyncMode.incremental,
                state=stale_state,
            )
        assert exc_info.value.failure_type == FailureType.config_error
        assert len(m.request_history) == 1


def test_project_id_omitted_on_refunds_withdrawals_and_balances() -> None:
    """Paymos rejects unknown query parameters with HTTP 400, so `project_id` must never be sent to non-project endpoints."""
    with requests_mock.Mocker() as m:
        m.get("https://api.paymos.io/v1/refunds", json={"items": [], "next_cursor": None})
        m.get("https://api.paymos.io/v1/withdrawals", json={"items": [], "next_cursor": None})
        m.get("https://api.paymos.io/v1/balances", json=[])
        read_stream("refunds", FULL_CONFIG)
        read_stream("withdrawals", FULL_CONFIG)
        read_stream("balances", FULL_CONFIG)

    for req in m.request_history:
        qs = parse_qs(urlsplit(req.url).query, keep_blank_values=True)
        assert "project_id" not in qs


def test_invalid_config_file_scanner_hygiene_and_check_failure() -> None:
    invalid_path = Path(__file__).resolve().parent.parent / "integration_tests" / "invalid_config.json"
    raw = invalid_path.read_text(encoding="utf-8")
    assert "sk_live_" not in raw
    assert "sk_test_" not in raw
    cfg = json.loads(raw)
    with requests_mock.Mocker() as m:
        m.get("https://api.paymos.io/v1/invoices", status_code=401, json={"code": "invalid_credentials"})
        result = build_source(cfg).check(LOGGER, cfg)
    assert result.status == Status.FAILED
    assert len(m.request_history) == 1


def test_all_stream_schemas_valid_draft7_and_metadata_assets() -> None:
    catalog = build_source(BASE_PAYMENT_CONFIG).discover(LOGGER, BASE_PAYMENT_CONFIG)
    for stream in catalog.streams:
        jsonschema.Draft7Validator.check_schema(stream.json_schema)
        assert stream.json_schema["additionalProperties"] is True

    meta = yaml.safe_load(METADATA_PATH.read_text(encoding="utf-8"))["data"]
    assert meta["license"] == "ELv2"
    assert uuid.UUID(meta["definitionId"]).version == 4
    assert meta["connectorBuildOptions"]["baseImage"] == (
        "docker.io/airbyte/source-declarative-manifest:7.49.0"
        "@sha256:349bbed19f7f62315db4f04d87e2b0b52f9fd4b1131d78d6a981db1681d627ad"
    )
    svg_root = ET.fromstring((Path(__file__).resolve().parent.parent / meta["icon"]).read_text(encoding="utf-8"))
    assert svg_root.tag.endswith("svg")
    assert svg_root.attrib.get("viewBox")


# ── Hostile Audit Regression Tests ────────────────────────────────────────────


def test_payment_channel_deposits_disabled_503_fails_fast_without_retries() -> None:
    """HTTP 503 with RFC 9457 `status: 503` and `code: payment_channels_disabled` fails fast on deposits too."""
    with requests_mock.Mocker() as m:
        m.get(
            "https://api.paymos.io/v1/payment-channel-deposits",
            status_code=503,
            json={"code": "payment_channels_disabled", "status": 503, "detail": "Disabled"},
        )
        with pytest.raises(AirbyteTracedException) as exc_info:
            read_stream("payment_channel_deposits", FULL_CONFIG)
        assert exc_info.value.failure_type == FailureType.config_error
        assert len(m.request_history) == 1


@pytest.mark.parametrize(
    ("stream_name", "url", "ok_payload"),
    [
        (
            "payment_channels",
            "https://api.paymos.io/v1/payment-channels",
            {
                "items": [
                    {
                        "id": "pch_retry_ok",
                        "project_id": "prj_airbyte01",
                        "external_id": "user-99",
                        "status": "active",
                        "is_accepting_payments": True,
                        "is_fully_provisioned": True,
                        "is_test": True,
                        "applied_fee_percent": 1.0,
                        "customer_fee_percent": 0,
                        "networks": [],
                        "created_at": 1796083200,
                        "updated_at": 1796083200,
                    }
                ],
                "next_cursor": None,
            },
        ),
        (
            "payment_channel_deposits",
            "https://api.paymos.io/v1/payment-channel-deposits",
            {"items": [_deposit_item(9)], "next_cursor": "dep_retry_ok"},
        ),
    ],
)
def test_payment_channel_streams_retry_transient_json_and_html_503(
    monkeypatch: pytest.MonkeyPatch,
    stream_name: str,
    url: str,
    ok_payload: dict[str, Any],
) -> None:
    """Transient JSON 503 (`service_unavailable`) and HTML 503 must retry, not fail fast as disabled."""
    monkeypatch.setattr(time, "sleep", lambda _s: None)
    with requests_mock.Mocker() as m:
        m.get(
            url,
            [
                {
                    "status_code": 503,
                    "headers": {"Retry-After": "0"},
                    "json": {"status": 503, "code": "service_unavailable", "detail": "Temporary outage"},
                },
                {
                    "status_code": 503,
                    "headers": {"Retry-After": "0", "Content-Type": "text/html"},
                    "text": "<html><body>503 Service Temporarily Unavailable</body></html>",
                },
                {"status_code": 200, "json": ok_payload},
            ],
        )
        records = extract_records(read_stream(stream_name, FULL_CONFIG))

    assert len(records) == 1
    assert len(m.request_history) == 3
    for req in m.request_history:
        verify_wire_hmac(req, TEST_PK, TEST_PK_SECRET)


@pytest.mark.parametrize(
    "bad_payout_override",
    [
        {"payout_api_key": TEST_PK, "payout_api_secret": TEST_RK_SECRET},
        {"payout_api_key": TEST_RK_SECRET, "payout_api_secret": TEST_RK_SECRET},
        {"payout_api_key": f"{TEST_RK}\x00", "payout_api_secret": TEST_RK_SECRET},
        {"payout_api_key": TEST_RK, "payout_api_secret": f"{TEST_RK_SECRET}\n"},
    ],
)
def test_check_fails_immediately_when_optional_payout_creds_are_invalid(
    bad_payout_override: dict[str, Any],
) -> None:
    """Malformed or wrong-scope optional Payout creds must fail check() immediately with zero HTTP calls."""
    cfg = {**BASE_PAYMENT_CONFIG, **bad_payout_override}
    with requests_mock.Mocker() as m:
        result = build_source(cfg).check(LOGGER, cfg)
    assert result.status == Status.FAILED
    assert len(m.request_history) == 0


def test_payout_scope_also_validates_configured_payment_creds_before_http() -> None:
    """Malformed or wrong-scope Payment creds fail immediately even when reading a Payout stream."""
    cfg = {
        "payment_api_key": TEST_RK,
        "payment_api_secret": TEST_PK_SECRET,
        "payout_api_key": TEST_RK,
        "payout_api_secret": TEST_RK_SECRET,
    }
    with requests_mock.Mocker() as m:
        with pytest.raises(AirbyteTracedException) as exc_info:
            read_stream("balances", cfg)
        assert exc_info.value.failure_type == FailureType.config_error
        assert len(m.request_history) == 0


@pytest.mark.parametrize(
    "bad_config",
    [
        {"payment_api_key": f" {TEST_PK}", "payment_api_secret": TEST_PK_SECRET},
        {"payment_api_key": f"{TEST_PK} ", "payment_api_secret": TEST_PK_SECRET},
        {"payment_api_key": f"{TEST_PK}\r\n", "payment_api_secret": TEST_PK_SECRET},
        {"payment_api_key": TEST_PK, "payment_api_secret": f"{TEST_PK_SECRET}\n"},
        {"payment_api_key": TEST_PK, "payment_api_secret": f" {TEST_PK_SECRET}"},
        {"payment_api_key": TEST_PK, "payment_api_secret": f"{TEST_PK_SECRET}\x00"},
        {"payment_api_key": "   ", "payment_api_secret": TEST_PK_SECRET},
        {"payment_api_key": 12345, "payment_api_secret": TEST_PK_SECRET},
        {"payment_api_key": [TEST_PK], "payment_api_secret": TEST_PK_SECRET},
        {"payment_api_key": TEST_PK, "payment_api_secret": True},
        {**BASE_PAYMENT_CONFIG, "payout_api_key": "   ", "payout_api_secret": TEST_RK_SECRET},
        {**BASE_PAYMENT_CONFIG, "payout_api_key": 999, "payout_api_secret": TEST_RK_SECRET},
    ],
)
def test_credentials_reject_whitespace_control_chars_and_non_strings(bad_config: dict[str, Any]) -> None:
    """Never silently strip whitespace/control chars or coerce non-strings in credentials."""
    req = requests.Request("GET", "https://api.paymos.io/v1/invoices").prepare()
    with pytest.raises(AirbyteTracedException) as exc_info:
        PaymosHmacAuthenticator(config=bad_config, parameters={}, key_scope="payment")(req)
    assert exc_info.value.failure_type == FailureType.config_error


def test_empty_string_optional_payout_fields_treated_as_absent() -> None:
    """Exact empty string '' on optional Payout fields is treated as absent for Payment streams."""
    cfg = {**BASE_PAYMENT_CONFIG, "payout_api_key": "", "payout_api_secret": ""}
    with requests_mock.Mocker() as m:
        m.get("https://api.paymos.io/v1/invoices", json={"items": [], "next_cursor": None})
        result = build_source(cfg).check(LOGGER, cfg)
    assert result.status == Status.SUCCEEDED
    assert len(m.request_history) == 1


def test_disallowed_origin_error_strips_embedded_userinfo() -> None:
    """Disallowed-origin errors never echo URL userinfo credentials."""
    auth = PaymosHmacAuthenticator(config=BASE_PAYMENT_CONFIG, parameters={}, key_scope="payment")
    for rogue_url in (
        "https://alice:top_secret_pwd@evil.example.com/v1/invoices",
        "https://alice:top_secret_pwd@api.paymos.io/v1/invoices",
    ):
        req = requests.Request("GET", rogue_url).prepare()
        with pytest.raises(AirbyteTracedException) as exc_info:
            auth(req)
        assert exc_info.value.failure_type == FailureType.config_error
        combined = f"{exc_info.value.message} {exc_info.value.internal_message}"
        assert "alice" not in combined
        assert "top_secret_pwd" not in combined


def test_license_docs_and_pyproject_audit_hygiene() -> None:
    root = Path(__file__).resolve().parent.parent
    license_text = (root / "LICENSE").read_text(encoding="utf-8")
    assert len(license_text) > 3000
    for clause in ("Elastic License 2.0 (ELv2)", "Acceptance", "Copyright License", "Limitations", "Patents", "No Liability", "Definitions"):
        assert clause in license_text

    docs_candidates = (
        root / "docs" / "paymos.md",
        root.parents[2] / "docs" / "integrations" / "sources" / "paymos.md",
    )
    docs_path = next((p for p in docs_candidates if p.is_file()), docs_candidates[0])
    docs_text = docs_path.read_text(encoding="utf-8")
    assert "IP allowlist" in docs_text
    assert "ip_not_allowed" in docs_text

    pyproject_text = (root / "unit_tests" / "pyproject.toml").read_text(encoding="utf-8")
    assert "jsonschema" in pyproject_text
    assert 'pytest = ">=8,<10"' in pyproject_text
