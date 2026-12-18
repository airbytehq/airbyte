#
# Copyright (c) 2026 Paymos Labs. Licensed under the Elastic License 2.0 (ELv2).
#

"""Custom declarative components for the Paymos Airbyte source connector.

Paymos Merchant API v1 (https://api.paymos.io) requires per-request canonical
HMAC-SHA256 request signing over the HTTP method, URL path, exact wire query
string, request body SHA-256 hex digest (empty string when bodyless), and a
fresh Unix timestamp in ``X-Request-Timestamp``:

    Authorization: HMAC-SHA256 {api_key}:{base64(hmac_sha256(api_secret, payload))}
    X-Request-Timestamp: {unix_seconds}

    payload = "{timestamp}\\n{METHOD}\\n{path}\\n{query}\\n{body_sha256_hex}"

Because Airbyte's built-in YAML authenticators do not compute per-request
Base64 HMAC-SHA256 signatures over dynamic paginated query strings, this module
provides ``PaymosHmacAuthenticator`` as a bundled manifest-only component
loaded via ``source_declarative_manifest.components.PaymosHmacAuthenticator``.
"""

import base64
import hashlib
import hmac
import re
import time
from dataclasses import InitVar, dataclass
from typing import Any, Callable, Mapping, Optional, Tuple
from urllib.parse import unquote, urlsplit

import requests

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.declarative.auth.declarative_authenticator import (
    DeclarativeAuthenticator,
)
from airbyte_cdk.utils.airbyte_secrets_utils import add_to_secrets
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


PAYMOS_ALLOWED_SCHEME = "https"
PAYMOS_ALLOWED_NETLOC = "api.paymos.io"
PAYMOS_AUTHORIZATION_SCHEME = "HMAC-SHA256"
PAYMOS_TIMESTAMP_HEADER = "X-Request-Timestamp"

_PAYMENT_KEY_PREFIXES = ("pk_live_", "pk_test_")
_PAYOUT_KEY_PREFIXES = ("rk_live_", "rk_test_")
_SECRET_PREFIXES = ("sk_live_", "sk_test_", "sk_")
_DISALLOWED_KEY_PREFIXES = _SECRET_PREFIXES + ("whsec_",)
_DISALLOWED_SECRET_PREFIXES = (
    _PAYMENT_KEY_PREFIXES
    + ("pk_",)
    + _PAYOUT_KEY_PREFIXES
    + ("rk_", "whsec_")
)
# Printable ASCII (0x21..0x7E) excluding space (0x20) and colon (0x3A).
_VALID_API_KEY_RE = re.compile(r"^[!-9;-~]+$", re.ASCII)
_CONTROL_OR_C1_RE = re.compile(r"[\x00-\x1f\x7f-\x9f]")


def sha256_hex(body: Optional[Any] = None) -> str:
    """Return lowercase hex SHA-256 of raw body bytes, or ``""`` when empty.

    Paymos canonical signing defines ``body_hash`` as the empty string for
    bodyless requests — never ``sha256("")``.
    """
    if body is None or body == "" or body == b"":
        return ""
    if isinstance(body, str):
        raw = body.encode("utf-8")
    elif isinstance(body, (bytes, bytearray, memoryview)):
        raw = bytes(body)
    else:
        raise TypeError(f"Unsupported request body type for Paymos HMAC signing: {type(body).__name__}")
    if not raw:
        return ""
    return hashlib.sha256(raw).hexdigest()


def build_string_to_sign(
    timestamp: str,
    method: str,
    path: str,
    query: str = "",
    body: Optional[Any] = None,
) -> str:
    """Construct the canonical Paymos string-to-sign."""
    body_hash = sha256_hex(body)
    return f"{timestamp}\n{method.upper()}\n{path}\n{query}\n{body_hash}"


def compute_hmac_signature(api_secret: str, payload: str) -> str:
    """Compute Base64-encoded HMAC-SHA256 signature matching Paymos Merchant API v1."""
    digest = hmac.new(
        api_secret.encode("utf-8"),
        payload.encode("utf-8"),
        hashlib.sha256,
    ).digest()
    return base64.b64encode(digest).decode("ascii")


def _extract_optional_str(config: Mapping[str, Any], field_name: str) -> Optional[str]:
    """Read an optional string config value without silently stripping whitespace or control chars.

    Treats ONLY ``None`` or exact ``""`` as absent. Fails closed on non-string types
    (``int``, ``bool``, ``list``, ``dict``, etc.) and preserves raw leading/trailing
    whitespace or control characters so downstream format validators reject them.
    """
    raw = config.get(field_name)
    if raw is None or raw == "":
        return None
    if not isinstance(raw, str):
        raise _config_error(f"Invalid {field_name}: must be a string.")
    return raw


def _key_environment(api_key: Optional[str]) -> Optional[str]:
    if not api_key:
        return None
    lowered = api_key.lower()
    if lowered.startswith(("pk_live_", "rk_live_")) and len(lowered) > len("pk_live_"):
        return "live"
    if lowered.startswith(("pk_test_", "rk_test_")) and len(lowered) > len("pk_test_"):
        return "test"
    return None


def _secret_environment(api_secret: Optional[str]) -> Optional[str]:
    if not api_secret:
        return None
    lowered = api_secret.lower()
    if lowered.startswith("sk_live_") and len(lowered) > len("sk_live_"):
        return "live"
    if lowered.startswith("sk_test_") and len(lowered) > len("sk_test_"):
        return "test"
    return None


def _config_error(message: str) -> AirbyteTracedException:
    return AirbyteTracedException(
        message=message,
        internal_message=message,
        failure_type=FailureType.config_error,
    )


def _validate_key_format(api_key: str, field_name: str) -> None:
    if (
        any(ch.isspace() for ch in api_key)
        or _CONTROL_OR_C1_RE.search(api_key)
        or not _VALID_API_KEY_RE.fullmatch(api_key)
    ):
        raise _config_error(
            f"Invalid {field_name}: must be printable ASCII without spaces, colons, or control characters."
        )
    if api_key.lower().startswith(_DISALLOWED_KEY_PREFIXES):
        raise _config_error(
            f"Invalid {field_name}: secret prefix detected ('sk_' / 'whsec_'). "
            "Place API keys (pk_* or rk_*) in the key field and secrets (sk_*) in the secret field."
        )


def _validate_secret_format(api_secret: str, field_name: str) -> None:
    if any(ch.isspace() for ch in api_secret) or _CONTROL_OR_C1_RE.search(api_secret):
        raise _config_error(
            f"Invalid {field_name}: must not contain whitespace or control characters."
        )
    lowered = api_secret.lower()
    if lowered.startswith(_DISALLOWED_SECRET_PREFIXES):
        raise _config_error(
            f"Invalid {field_name}: API key or webhook secret prefix detected. "
            "Provide the API signing secret paired with your Paymos API key."
        )
    if lowered in _SECRET_PREFIXES:
        raise _config_error(f"Invalid {field_name}: secret must include material after its prefix.")


def _validate_pair_environment(
    api_key: Optional[str],
    api_secret: Optional[str],
    pair_label: str,
) -> Optional[str]:
    key_env = _key_environment(api_key)
    secret_env = _secret_environment(api_secret)
    if key_env is not None and secret_env is not None and key_env != secret_env:
        raise _config_error(
            f"{pair_label} key ({key_env}) and secret ({secret_env}) belong to different Paymos "
            "environments. Do not mix live (_live_) and sandbox (_test_) credentials."
        )
    return key_env or secret_env


@dataclass
class PaymosHmacAuthenticator(DeclarativeAuthenticator):
    """Airbyte declarative authenticator implementing Paymos HMAC-SHA256 signing.

    Enforces Paymos's strict Payment (``pk_*``) vs Payout (``rk_*``) key-scope
    isolation, live/sandbox environment parity, secret scrubbing, and origin
    pinning to ``https://api.paymos.io`` before signing every outgoing HTTP
    request (including retries with a fresh ``X-Request-Timestamp``).
    """

    config: Mapping[str, Any]
    parameters: InitVar[Mapping[str, Any]]
    key_scope: str = "payment"
    clock: Optional[Callable[[], float]] = None

    def __post_init__(self, parameters: Mapping[str, Any]) -> None:
        if self.key_scope not in ("payment", "payout"):
            raise _config_error(
                f"Unsupported Paymos authenticator key_scope: {self.key_scope!r}."
            )
        # Register configured raw string secrets with Airbyte's global log scrubber immediately.
        for secret_field in ("payment_api_secret", "payout_api_secret"):
            raw_secret = self.config.get(secret_field)
            if isinstance(raw_secret, str) and raw_secret != "":
                add_to_secrets(raw_secret)
                stripped_secret = raw_secret.strip()
                if stripped_secret and stripped_secret != raw_secret:
                    add_to_secrets(stripped_secret)

    @property
    def auth_header(self) -> str:
        """Static header name unused because signing happens per-request in ``__call__``."""
        return ""

    @property
    def token(self) -> str:
        """Static token unused because signing happens per-request in ``__call__``."""
        return ""

    def get_auth_header(self) -> Mapping[str, Any]:
        """Return empty static headers; per-request HMAC headers are attached in ``__call__``."""
        return {}

    def _validate_payment_pair(self, payment_key: str, payment_secret: str) -> None:
        _validate_key_format(payment_key, "payment_api_key")
        _validate_secret_format(payment_secret, "payment_api_secret")
        if payment_key.startswith(_PAYOUT_KEY_PREFIXES) and len(payment_key) > len("rk_live_"):
            raise _config_error(
                "A Payout key (rk_*) cannot be used for Payment streams (invoices, "
                "payment_channels, payment_channel_deposits, refunds). Provide a Payment "
                "key (pk_live_* or pk_test_*) in payment_api_key."
            )
        if not any(
            payment_key.startswith(prefix) and len(payment_key) > len(prefix)
            for prefix in _PAYMENT_KEY_PREFIXES
        ):
            raise _config_error(
                "payment_api_key must be a Paymos Payment API key starting with "
                "'pk_live_' or 'pk_test_'."
            )

    def _validate_payout_pair(self, payout_key: str, payout_secret: str) -> None:
        _validate_key_format(payout_key, "payout_api_key")
        _validate_secret_format(payout_secret, "payout_api_secret")
        if payout_key.startswith(_PAYMENT_KEY_PREFIXES) and len(payout_key) > len("pk_live_"):
            raise _config_error(
                "A Payment key (pk_*) cannot be used for Payout streams (withdrawals, balances). "
                "Provide a Payout key (rk_live_* or rk_test_*) in payout_api_key."
            )
        if not any(
            payout_key.startswith(prefix) and len(payout_key) > len(prefix)
            for prefix in _PAYOUT_KEY_PREFIXES
        ):
            raise _config_error(
                "payout_api_key must be a Paymos Payout API key starting with "
                "'rk_live_' or 'rk_test_'."
            )

    def _resolve_credentials(self) -> Tuple[str, str]:
        payment_key = _extract_optional_str(self.config, "payment_api_key")
        payment_secret = _extract_optional_str(self.config, "payment_api_secret")
        payout_key = _extract_optional_str(self.config, "payout_api_key")
        payout_secret = _extract_optional_str(self.config, "payout_api_secret")

        if bool(payment_key) != bool(payment_secret):
            raise _config_error(
                "Both payment_api_key (pk_live_* / pk_test_*) and payment_api_secret must be "
                "provided together."
            )
        if bool(payout_key) != bool(payout_secret):
            raise _config_error(
                "Both payout_api_key (rk_live_* / rk_test_*) and payout_api_secret must be "
                "provided together to sync withdrawals or balances."
            )

        # Validate every configured credential pair regardless of active stream key_scope so
        # malformed/swapped optional Payout keys fail immediately during check().
        if payment_key is not None and payment_secret is not None:
            self._validate_payment_pair(payment_key, payment_secret)
        if payout_key is not None and payout_secret is not None:
            self._validate_payout_pair(payout_key, payout_secret)

        payment_env = _validate_pair_environment(payment_key, payment_secret, "Payment API")
        payout_env = _validate_pair_environment(payout_key, payout_secret, "Payout API")
        if payment_env is not None and payout_env is not None and payment_env != payout_env:
            raise _config_error(
                f"Payment ({payment_env}) and Payout ({payout_env}) credentials belong to "
                "different Paymos environments. Configure both pairs for Production (_live_) "
                "or both pairs for Sandbox (_test_)."
            )

        if self.key_scope == "payment":
            if payment_key is None or payment_secret is None:
                raise _config_error(
                    "Payment API credentials (payment_api_key starting with 'pk_live_' or "
                    "'pk_test_' and payment_api_secret) are required for this stream."
                )
            return payment_key, payment_secret

        # key_scope == "payout"
        if payout_key is None or payout_secret is None:
            raise _config_error(
                "Payout API credentials (payout_api_key starting with 'rk_live_' or "
                "'rk_test_' and payout_api_secret) are required to sync the 'withdrawals' "
                "and 'balances' streams. Add Payout credentials in the connector settings "
                "or deselect these streams."
            )
        return payout_key, payout_secret

    def __call__(self, request: requests.PreparedRequest) -> requests.PreparedRequest:
        """Sign the finalized ``PreparedRequest`` with canonical Paymos HMAC-SHA256 headers."""
        if not request.url:
            raise _config_error("Cannot sign a Paymos API request with an empty URL.")

        parsed = urlsplit(request.url)
        if parsed.scheme != PAYMOS_ALLOWED_SCHEME or parsed.netloc.lower() != PAYMOS_ALLOWED_NETLOC:
            safe_host = parsed.netloc.rsplit("@", 1)[-1]
            raise _config_error(
                f"Refusing to sign Paymos credentials for disallowed origin "
                f"'{parsed.scheme}://{safe_host}'. Only https://api.paymos.io is permitted."
            )

        api_key, api_secret = self._resolve_credentials()

        method = (request.method or "GET").upper()
        # ASP.NET Core verifies against the URL-decoded path and the raw wire query string.
        path = unquote(parsed.path) if parsed.path else "/"
        query = f"?{parsed.query}" if parsed.query else ""
        now_fn = self.clock if self.clock is not None else time.time
        timestamp = str(int(now_fn()))

        payload = build_string_to_sign(
            timestamp=timestamp,
            method=method,
            path=path,
            query=query,
            body=request.body,
        )
        signature = compute_hmac_signature(api_secret, payload)

        request.headers["Authorization"] = f"{PAYMOS_AUTHORIZATION_SCHEME} {api_key}:{signature}"
        request.headers[PAYMOS_TIMESTAMP_HEADER] = timestamp
        return request

    def __repr__(self) -> str:
        """Never expose raw config/secrets in dataclass repr or debug logs."""
        return f"PaymosHmacAuthenticator(key_scope={self.key_scope!r})"
