"""Reader-side KMS providers: key URI rules, an OpenBao Transit decrypt client and the remote-KEK factory.

Nothing here touches the network at import or construction time. Readers only decrypt, so the OpenBao
`Aead` has no encrypt. The OpenBao Proxy, not this code, holds the AppRole identity and injects its token.
"""
import base64
import binascii
import http.client
import json
import os
import re
import socket
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

import tink
from tink import aead

GCP_KMS = "gcp-kms"
OPENBAO_TRANSIT = "openbao-transit"
ADDRESS_ENV = "AIRBYTE_OPENBAO_ADDR"
ALLOW_INSECURE_ENV = "AIRBYTE_OPENBAO_ALLOW_INSECURE_HTTP"

_KEY_URI = {
    GCP_KMS: re.compile(
        r"gcp-kms://projects/[A-Za-z0-9._-]+/locations/[A-Za-z0-9_-]+/keyRings/[A-Za-z0-9_-]+/cryptoKeys/[A-Za-z0-9_-]+",
        re.ASCII),
    OPENBAO_TRANSIT: re.compile(r"openbao://([A-Za-z0-9_-]+)/keys/([A-Za-z0-9_-]+)", re.ASCII),
}
_NAME = re.compile(r"[A-Za-z0-9_-]+", re.ASCII)
_CIPHERTEXT = re.compile(r"vault:v[1-9][0-9]*:[A-Za-z0-9+/]+=*", re.ASCII)

CRYPTO_FAILURE = "CRYPTO_FAILURE"
UNAVAILABLE = "UNAVAILABLE"
DEADLINE_EXCEEDED = "DEADLINE_EXCEEDED"
MAX_ATTEMPTS = 3
REQUEST_TIMEOUT = 3.0
TOTAL_BUDGET = 10.0
BACKOFF_START = 0.2
BACKOFF_MAX = 1.0
MAX_BODY_BYTES = 64 * 1024
MAX_CIPHERTEXT_BYTES = 16 * 1024


def is_supported_provider(provider):
    return isinstance(provider, str) and provider in _KEY_URI


def is_valid_key_uri(provider, uri):
    return is_supported_provider(provider) and isinstance(uri, str) and _KEY_URI[provider].fullmatch(uri) is not None


def openbao_key(uri):
    """(mount, key) of an `openbao://<mount>/keys/<key>` URI."""
    match = _KEY_URI[OPENBAO_TRANSIT].fullmatch(uri) if isinstance(uri, str) else None
    if match is None:
        raise OpenBaoError(CRYPTO_FAILURE)
    return match.group(1), match.group(2)


class OpenBaoError(tink.TinkError):
    """Failure of an OpenBao call. Carries only a status-style code, never the body, address or token."""

    def __init__(self, code=CRYPTO_FAILURE):
        self.code = code
        super().__init__("OpenBao Transit request failed")


def unwrap_key_access_error(error):
    """Unwrap only the typed exception stored by the official Tink GCP adapter."""
    from google.api_core import exceptions

    if not isinstance(error, tink.TinkError):
        return error
    if len(error.args) != 1:
        return error
    wrapped = error.args[0]
    return wrapped if isinstance(wrapped, exceptions.GoogleAPIError) else error


def classify_key_access_error(error):
    """Return a status code from typed provider errors, never from their message text."""
    if isinstance(error, OpenBaoError):
        allowed = {
            CRYPTO_FAILURE, UNAVAILABLE, DEADLINE_EXCEEDED, "RESOURCE_EXHAUSTED",
            "INVALID_ARGUMENT", "PERMISSION_DENIED", "UNAUTHENTICATED", "NOT_FOUND", "FAILED_PRECONDITION", "INTERNAL",
        }
        return error.code if error.code in allowed else CRYPTO_FAILURE
    from google.api_core import exceptions
    from google.auth import exceptions as auth_exceptions

    error = unwrap_key_access_error(error)
    kinds = (
        ((exceptions.ServiceUnavailable, exceptions.BadGateway, auth_exceptions.TransportError), UNAVAILABLE),
        ((exceptions.DeadlineExceeded, exceptions.GatewayTimeout, TimeoutError), DEADLINE_EXCEEDED),
        ((exceptions.TooManyRequests,), "RESOURCE_EXHAUSTED"),
        ((exceptions.Forbidden,), "PERMISSION_DENIED"),
        ((exceptions.Unauthorized, auth_exceptions.DefaultCredentialsError, auth_exceptions.RefreshError), "UNAUTHENTICATED"),
        ((exceptions.NotFound,), "NOT_FOUND"),
        ((exceptions.FailedPrecondition,), "FAILED_PRECONDITION"),
        ((exceptions.BadRequest,), "INVALID_ARGUMENT"),
        ((exceptions.InternalServerError,), "INTERNAL"),
        ((ValueError,), "INVALID_ARGUMENT"),
    )
    for types, code in kinds:
        if isinstance(error, types):
            return code
    return CRYPTO_FAILURE


class _Retryable(Exception):
    def __init__(self, code):
        self.code = code


def parse_openbao_address(address, allow_insecure_http=False):
    """Base URL of the OpenBao Proxy: `https`, or `http` only when allowed and the host stays local.

    The Proxy and the reader exchange cleartext keysets, so a mistyped LAN address must not be accepted
    over plain HTTP. Local means loopback, `*.svc` or `*.svc.cluster.local`.
    """
    def invalid():
        return ValueError("Invalid OpenBao address")

    if not isinstance(address, str) or not address.strip():
        raise ValueError("Missing OpenBao address")
    value = address.strip()
    if any(ord(char) < 33 or ord(char) > 126 for char in value):
        raise invalid()
    try:
        parts = urllib.parse.urlsplit(value)
        host, port = parts.hostname, parts.port
    except ValueError:
        raise invalid() from None
    if (parts.scheme not in ("http", "https") or not host or parts.username is not None
            or parts.password is not None or parts.query or parts.fragment or parts.path not in ("", "/")
            or port == 0):
        raise invalid()
    if parts.scheme == "http":
        local = host in ("localhost", "127.0.0.1", "::1") or host.endswith((".svc", ".svc.cluster.local"))
        if not (allow_insecure_http and local):
            raise invalid()
    shown = f"[{host}]" if ":" in host else host
    return f"{parts.scheme}://{shown}" + (f":{port}" if port is not None else "")


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def _new_opener():
    # No environment proxies: cleartext keysets must not be forwarded anywhere else.
    return urllib.request.build_opener(urllib.request.ProxyHandler({}), _NoRedirect)


class OpenBaoTransitClient:
    """Minimal Transit client for the OpenBao Proxy: no token, bounded retries, bounded responses."""

    def __init__(self, base, *, opener=None, clock=time.monotonic, sleep=time.sleep):
        self._base, self._opener = base, opener or _new_opener()
        self._clock, self._sleep = clock, sleep

    def decrypt(self, mount, key, ciphertext, associated_data):
        if not isinstance(ciphertext, bytes) or not 0 < len(ciphertext) <= MAX_CIPHERTEXT_BYTES:
            raise OpenBaoError(CRYPTO_FAILURE)
        try:
            text = ciphertext.decode("ascii")
        except UnicodeDecodeError:
            raise OpenBaoError(CRYPTO_FAILURE) from None
        if _CIPHERTEXT.fullmatch(text) is None:
            raise OpenBaoError(CRYPTO_FAILURE)
        body = {"ciphertext": text}
        if associated_data:
            body["associated_data"] = base64.b64encode(associated_data).decode("ascii")
        plaintext = self._call("decrypt", mount, key, body, "plaintext")
        try:
            return base64.b64decode(plaintext, validate=True)
        except (binascii.Error, ValueError):
            raise OpenBaoError(CRYPTO_FAILURE) from None

    def _call(self, operation, mount, key, body, field):
        if _NAME.fullmatch(mount) is None or _NAME.fullmatch(key) is None:
            raise OpenBaoError(CRYPTO_FAILURE)
        payload = json.dumps(body).encode("utf-8")
        url = f"{self._base}/v1/{mount}/{operation}/{key}"
        deadline = self._clock() + TOTAL_BUDGET
        attempt = 0
        while True:
            remaining = deadline - self._clock()
            if remaining <= 0:
                raise OpenBaoError(DEADLINE_EXCEEDED)
            try:
                value = self._parse(self._send(url, payload, min(REQUEST_TIMEOUT, remaining)), field)
                if self._clock() >= deadline:
                    raise OpenBaoError(DEADLINE_EXCEEDED)
                return value
            except _Retryable as retry:
                code = retry.code
            attempt += 1
            if attempt >= MAX_ATTEMPTS:
                raise OpenBaoError(code)
            left = deadline - self._clock()
            if left <= 0:
                raise OpenBaoError(DEADLINE_EXCEEDED)
            self._sleep(min(min(BACKOFF_START * 2 ** (attempt - 1), BACKOFF_MAX), left))

    def _send(self, url, payload, timeout):
        deadline = time.monotonic() + timeout
        request = urllib.request.Request(url, data=payload, method="POST", headers={
            "Content-Type": "application/json", "Accept": "application/json", "X-Vault-Request": "true"})
        try:
            with self._opener.open(request, timeout=timeout) as response:
                status = response.status
                data = self._read_body(response, deadline)
        except urllib.error.HTTPError as error:
            error.close()
            status, data = error.code, b""
        except (socket.timeout, TimeoutError):
            raise _Retryable(DEADLINE_EXCEEDED) from None
        except urllib.error.URLError as error:
            raise _Retryable(DEADLINE_EXCEEDED if isinstance(error.reason, (socket.timeout, TimeoutError))
                             else UNAVAILABLE) from None
        except (OSError, http.client.HTTPException):
            raise _Retryable(UNAVAILABLE) from None
        if status == 200:
            if len(data) > MAX_BODY_BYTES:
                raise OpenBaoError(CRYPTO_FAILURE)
            return data
        if status == 429:
            raise _Retryable("RESOURCE_EXHAUSTED")
        if status in (502, 503, 504):
            raise _Retryable(UNAVAILABLE)
        raise OpenBaoError({400: "INVALID_ARGUMENT", 401: "UNAUTHENTICATED", 403: "PERMISSION_DENIED", 404: "NOT_FOUND",
                            412: "FAILED_PRECONDITION", 500: "INTERNAL"}.get(status, CRYPTO_FAILURE))

    @staticmethod
    def _read_body(response, deadline):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise _Retryable(DEADLINE_EXCEEDED)
        expired = threading.Event()
        # close() can wait for a buffered read's lock. Shutdown a duplicate of the
        # public response descriptor instead: it interrupts HTTP and HTTPS reads,
        # without taking ownership of the response's descriptor or its buffers.
        with socket.socket(fileno=os.dup(response.fileno())) as transport:
            def expire():
                expired.set()
                try:
                    transport.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass

            timer = threading.Timer(remaining, expire)
            timer.daemon = True
            timer.start()
            try:
                try:
                    data = response.read(MAX_BODY_BYTES + 1)
                except (OSError, http.client.HTTPException):
                    if expired.is_set():
                        raise _Retryable(DEADLINE_EXCEEDED) from None
                    raise
            finally:
                timer.cancel()
                timer.join()
        if expired.is_set() or time.monotonic() >= deadline:
            raise _Retryable(DEADLINE_EXCEEDED)
        return data

    @staticmethod
    def _parse(data, field):
        try:
            value = json.loads(data)["data"][field]
        except (ValueError, KeyError, TypeError):
            raise OpenBaoError(CRYPTO_FAILURE) from None
        if not isinstance(value, str):
            raise OpenBaoError(CRYPTO_FAILURE)
        return value


class OpenBaoTransitAead(aead.Aead):
    """Decrypt-only Aead over an OpenBao Transit key. AAD travels as `associated_data`, like the writer."""

    def __init__(self, client, mount, key):
        self._client, self._mount, self._key = client, mount, key

    def encrypt(self, plaintext, associated_data):
        raise OpenBaoError(CRYPTO_FAILURE)

    def decrypt(self, ciphertext, associated_data):
        return self._client.decrypt(self._mount, self._key, ciphertext, associated_data)


class RemoteKek:
    """`remote(profile) -> Aead`, choosing the provider per profile; each client is opened lazily, once.

    A reader registry may mix providers because old data stays readable under its original profile.
    The OpenBao address comes from the argument or `AIRBYTE_OPENBAO_ADDR`; plain HTTP additionally needs
    `allow_insecure_http` or `AIRBYTE_OPENBAO_ALLOW_INSECURE_HTTP=true`. Google KMS uses ADC/WIF.
    """

    def __init__(self, *, openbao_address=None, allow_insecure_http=None, env=None, opener=None):
        self._env = os.environ if env is None else env
        self._address, self._allow_insecure, self._opener = openbao_address, allow_insecure_http, opener
        self._gcp, self._openbao = None, None

    def __call__(self, profile):
        provider = profile.get("provider") if isinstance(profile, dict) else None
        if provider == GCP_KMS:
            if self._gcp is None:
                from .crypto import GcpRemoteKek  # google-cloud-kms only when a GCP profile is used
                self._gcp = GcpRemoteKek()
            return self._gcp(profile)
        if provider == OPENBAO_TRANSIT:
            mount, key = openbao_key(profile.get("kms_key_uri"))
            return OpenBaoTransitAead(self._openbao_client(), mount, key)
        raise OpenBaoError(CRYPTO_FAILURE)

    def _openbao_client(self):
        if self._openbao is None:
            allow = self._allow_insecure
            if allow is None:
                allow = self._env.get(ALLOW_INSECURE_ENV) == "true"
            address = self._address or self._env.get(ADDRESS_ENV)
            self._openbao = OpenBaoTransitClient(parse_openbao_address(address, allow), opener=self._opener)
        return self._openbao

    def close(self):
        if self._gcp is not None:
            self._gcp.close()
            self._gcp = None
        self._openbao = None
