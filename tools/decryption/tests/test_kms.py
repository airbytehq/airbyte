import base64
import json
import os
import socket
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest import mock

import tink
from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from tink import _secret_key_access, aead
from tink.proto import tink_pb2

from airbyte_secure_codec import kms
from airbyte_secure_codec.envelope import EnvelopeCodec, EnvelopeError
from airbyte_secure_codec.kms import OpenBaoError, OpenBaoTransitAead, OpenBaoTransitClient, RemoteKek
from airbyte_secure_codec.s3_streaming import FileDecryptionError, StreamingFileReader
from fake_kms import TEST_KEK

GCP_URI = "gcp-kms://projects/p/locations/global/keyRings/r/cryptoKeys/k"
BAO_URI = "openbao://transit_test/keys/test-key"


class FakeTransit:
    """PUBLIC test-only Transit: AES-GCM with the shared test key, honouring associated_data."""

    def __init__(self, key=TEST_KEK):
        self.seen, self.sleeps = [], []
        self.body_delay = self.trickle_delay = 0.0
        self.responder = self.transit
        self._primitive = AESGCM(key)
        outer = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                body = self.rfile.read(int(self.headers.get("Content-Length", 0))).decode()
                request = {"path": self.path, "headers": {k.lower(): v for k, v in self.headers.items()}, "body": body}
                outer.seen.append(request)
                status, text, hang, extra = outer.responder(request, len(outer.seen))
                if hang:
                    time.sleep(hang)
                data = text.encode()
                try:
                    self.send_response(status)
                    for key, value in extra.items():
                        self.send_header(key, value)
                    self.send_header("Content-Length", str(len(data)))
                    self.end_headers()
                    self.wfile.flush()
                    if outer.body_delay:
                        time.sleep(outer.body_delay)
                    if outer.trickle_delay:
                        for byte in data:
                            self.wfile.write(bytes([byte]))
                            self.wfile.flush()
                            time.sleep(outer.trickle_delay)
                    else:
                        self.wfile.write(data)
                except OSError:
                    pass

            def log_message(self, *args):
                pass

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.daemon_threads = True
        self.base = f"http://127.0.0.1:{self.server.server_address[1]}"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def transit(self, request, _n):
        body = json.loads(request["body"])
        aad = base64.b64decode(body["associated_data"]) if "associated_data" in body else b""
        try:
            if "/encrypt/" in request["path"]:
                nonce = os.urandom(12)
                sealed = nonce + self._primitive.encrypt(nonce, base64.b64decode(body["plaintext"]), aad)
                return 200, json.dumps({"data": {"ciphertext": "vault:v1:" + base64.b64encode(sealed).decode()},
                                        "warnings": ["w"], "lease_id": ""}), 0, {}
            raw = base64.b64decode(body["ciphertext"].removeprefix("vault:v1:"))
            clear = self._primitive.decrypt(raw[:12], raw[12:], aad)
            return 200, json.dumps({"data": {"plaintext": base64.b64encode(clear).decode()}}), 0, {}
        except (InvalidTag, ValueError):
            return 400, '{"errors":["CANARY-body decryption failed"]}', 0, {}

    def client(self, clock=time.monotonic):
        return OpenBaoTransitClient(self.base, clock=clock, sleep=self.sleeps.append)

    def stop(self):
        self.server.shutdown()
        self.server.server_close()


class _TestWriter(aead.Aead):
    """TEST ONLY: wraps through the fake Transit's encrypt, as the Kotlin writer does."""

    def __init__(self, transit):
        self._transit = transit

    def encrypt(self, plaintext, associated_data):
        body = {"plaintext": base64.b64encode(plaintext).decode(), "associated_data": base64.b64encode(associated_data).decode()}
        status, text, _, _ = self._transit.transit({"path": "/v1/transit_test/encrypt/test-key", "body": json.dumps(body)}, 0)
        return json.loads(text)["data"]["ciphertext"].encode()

    def decrypt(self, ciphertext, associated_data):
        raise tink.TinkError("writer is encrypt-only")


class OpenBaoProviderTest(unittest.TestCase):
    def setUp(self):
        aead.register()
        self.transit = FakeTransit()
        self.addCleanup(self.transit.stop)

    def reader_aead(self, clock=time.monotonic):
        return OpenBaoTransitAead(self.transit.client(clock), "transit_test", "test-key")

    def wrapped(self, plaintext=b"keyset-bytes", aad=b"\x01\xff\x00"):
        return _TestWriter(self.transit).encrypt(plaintext, aad)

    def test_decrypt_request_shape_and_round_trip(self):
        aad = bytes([1, 2, 255, 0])
        clear = os.urandom(64)
        wrapped = self.wrapped(clear, aad)
        self.transit.seen.clear()
        self.assertEqual(clear, self.reader_aead().decrypt(wrapped, aad))
        request = self.transit.seen[0]
        self.assertEqual("/v1/transit_test/decrypt/test-key", request["path"])
        self.assertEqual("true", request["headers"]["x-vault-request"])
        self.assertNotIn("x-vault-token", request["headers"])
        self.assertNotIn("authorization", request["headers"])
        body = json.loads(request["body"])
        self.assertEqual(wrapped.decode(), body["ciphertext"])
        self.assertEqual(aad, base64.b64decode(body["associated_data"]))

    def test_wrong_or_missing_aad_is_rejected_and_reader_cannot_encrypt(self):
        wrapped = self.wrapped()
        for aad in (b"other", b""):
            with self.assertRaises(OpenBaoError) as caught:
                self.reader_aead().decrypt(wrapped, aad)
            self.assertEqual("INVALID_ARGUMENT", caught.exception.code)
        with self.assertRaises(OpenBaoError):
            self.reader_aead().encrypt(b"x", b"y")

    def test_statuses_map_to_codes_and_only_transient_ones_retry(self):
        for status, code, requests in [(400, "INVALID_ARGUMENT", 1), (401, "UNAUTHENTICATED", 1), (403, "PERMISSION_DENIED", 1),
                                       (404, "NOT_FOUND", 1), (412, "FAILED_PRECONDITION", 1),
                                       (418, "CRYPTO_FAILURE", 1), (500, "INTERNAL", 1),
                                       (429, "RESOURCE_EXHAUSTED", 3), (502, "UNAVAILABLE", 3),
                                       (503, "UNAVAILABLE", 3), (504, "UNAVAILABLE", 3)]:
            with self.subTest(status=status):
                self.transit.seen.clear()
                self.transit.sleeps.clear()
                self.transit.responder = lambda r, n, s=status: (s, '{"errors":["CANARY-body"]}', 0, {})
                with self.assertRaises(OpenBaoError) as caught:
                    self.reader_aead().decrypt(b"vault:v1:AAAA", b"aad")
                self.assertEqual(code, caught.exception.code)
                self.assertEqual(requests, len(self.transit.seen))
                self.assertEqual(requests - 1, len(self.transit.sleeps))

    def test_transient_failure_then_success_backs_off(self):
        clear = b"payload"
        wrapped = self.wrapped(clear, b"aad")
        self.transit.sleeps.clear()
        self.transit.responder = lambda r, n: (503, "", 0, {}) if n == 1 else self.transit.transit(r, n)
        self.assertEqual(clear, self.reader_aead().decrypt(wrapped, b"aad"))
        self.assertEqual([0.2], self.transit.sleeps)

    def test_backoff_doubles_up_to_the_cap(self):
        self.transit.responder = lambda r, n: (503, "", 0, {})
        with self.assertRaises(OpenBaoError):
            self.reader_aead().decrypt(b"vault:v1:AAAA", b"aad")
        self.assertEqual([0.2, 0.4], self.transit.sleeps)

    def test_exhausted_budget_fails_before_any_request(self):
        ticks = iter([0.0, 11.0])
        with self.assertRaises(OpenBaoError) as caught:
            self.reader_aead(lambda: next(ticks, 11.0)).decrypt(b"vault:v1:AAAA", b"aad")
        self.assertEqual("DEADLINE_EXCEEDED", caught.exception.code)
        self.assertEqual([], self.transit.seen)

    def test_request_timeout_is_a_deadline_error(self):
        self.transit.responder = lambda r, n: (200, "{}", 1.5, {})
        ticks = iter([0.0, 9.8])  # leaves 0.2s for the first attempt, then the budget is gone
        with self.assertRaises(OpenBaoError) as caught:
            self.reader_aead(lambda: next(ticks, 11.0)).decrypt(b"vault:v1:AAAA", b"aad")
        self.assertEqual("DEADLINE_EXCEEDED", caught.exception.code)

    def test_connection_failure_is_unavailable_and_retried(self):
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            closed = probe.getsockname()[1]
        client = OpenBaoTransitClient(f"http://127.0.0.1:{closed}", sleep=self.transit.sleeps.append)
        with self.assertRaises(OpenBaoError) as caught:
            OpenBaoTransitAead(client, "transit_test", "test-key").decrypt(b"vault:v1:AAAA", b"aad")
        self.assertEqual("UNAVAILABLE", caught.exception.code)
        self.assertEqual(2, len(self.transit.sleeps))

    def test_stalled_and_trickling_response_bodies_obey_the_total_budget(self):
        wrapped = self.wrapped(aad=b"aad")
        for body_delay, trickle_delay in [(1.0, 0.0), (0.0, 0.03)]:
            with self.subTest(body_delay=body_delay, trickle_delay=trickle_delay):
                self.transit.body_delay, self.transit.trickle_delay = body_delay, trickle_delay
                with mock.patch.object(kms, "TOTAL_BUDGET", 0.25), mock.patch.object(kms, "REQUEST_TIMEOUT", 0.2):
                    started = time.monotonic()
                    with self.assertRaises(OpenBaoError) as caught:
                        self.reader_aead().decrypt(wrapped, b"aad")
                    self.assertEqual("DEADLINE_EXCEEDED", caught.exception.code)
                    self.assertLess(time.monotonic() - started, 0.8)

    def test_malformed_or_hostile_responses_are_rejected(self):
        for body in ["not json", "{}", '{"data":{}}', '{"data":{"plaintext":5}}', '{"data":{"plaintext":"!!!"}}',
                     "x" * 70000]:
            with self.subTest(body=body[:30]):
                self.transit.responder = lambda r, n, b=body: (200, b, 0, {})
                with self.assertRaises(OpenBaoError) as caught:
                    self.reader_aead().decrypt(b"vault:v1:AAAA", b"aad")
                self.assertEqual("CRYPTO_FAILURE", caught.exception.code)

    def test_ciphertext_and_names_are_validated_before_any_request(self):
        client = self.transit.client()
        for bad in (b"", b"plain", b"vault:v0:AAAA", b"vault:v1:" + b"A" * 20000, "é".encode()):
            with self.assertRaises(OpenBaoError):
                client.decrypt("transit_test", "test-key", bad, b"aad")
        for mount, key in (("../sys", "k"), ("transit", "a/b")):
            with self.assertRaises(OpenBaoError):
                client.decrypt(mount, key, b"vault:v1:AAAA", b"aad")
        self.assertEqual([], self.transit.seen)

    def test_errors_never_carry_address_body_or_cause(self):
        self.transit.responder = lambda r, n: (403, '{"errors":["CANARY-body 127.0.0.1"]}', 0, {})
        with self.assertRaises(OpenBaoError) as caught:
            self.reader_aead().decrypt(b"vault:v1:AAAA", b"aad")
        error = caught.exception
        self.assertEqual("OpenBao Transit request failed", str(error))
        self.assertIsNone(error.__cause__)
        self.assertNotIn("CANARY", repr(error))

    def test_environment_proxies_are_ignored_and_redirects_are_not_followed(self):
        wrapped, clear = self.wrapped(b"data", b"aad"), b"data"
        with mock.patch.dict(os.environ, {"http_proxy": "http://127.0.0.1:9", "HTTP_PROXY": "http://127.0.0.1:9"}):
            self.assertEqual(clear, self.reader_aead().decrypt(wrapped, b"aad"))
        other = FakeTransit()
        self.addCleanup(other.stop)
        self.transit.responder = lambda r, n: (307, "", 0, {"Location": other.base + r["path"]})
        with self.assertRaises(OpenBaoError) as caught:
            self.reader_aead().decrypt(wrapped, b"aad")
        self.assertEqual("CRYPTO_FAILURE", caught.exception.code)
        self.assertEqual([], other.seen)

    def test_tink_unwraps_a_keyset_written_through_transit_with_the_same_aad_only(self):
        handle = tink.new_keyset_handle(aead.aead_key_templates.AES256_GCM)
        serialized = tink.proto_keyset_format.serialize(handle, _secret_key_access.TOKEN)
        aad = b"io.airbyte.destination-secure-postgres/keyset/v1:pii-bao-v1"
        encrypted = tink_pb2.EncryptedKeyset(encrypted_keyset=_TestWriter(self.transit).encrypt(serialized, aad)).SerializeToString()
        reopened = tink.proto_keyset_format.parse_encrypted(encrypted, self.reader_aead(), aad).primitive(aead.Aead)
        ciphertext = handle.primitive(aead.Aead).encrypt(b"hello", b"ctx")
        self.assertEqual(b"hello", reopened.decrypt(ciphertext, b"ctx"))
        with self.assertRaises(tink.TinkError):
            tink.proto_keyset_format.parse_encrypted(encrypted, self.reader_aead(), b"other")


class AddressAndRegistryTest(unittest.TestCase):
    def test_address_rules(self):
        self.assertEqual("https://bao.example.com:8200", kms.parse_openbao_address("https://bao.example.com:8200/"))
        self.assertEqual("http://127.0.0.1:8100", kms.parse_openbao_address("http://127.0.0.1:8100", True))
        self.assertEqual("http://[::1]:8100", kms.parse_openbao_address("http://[::1]:8100", True))
        self.assertEqual("http://openbao-writer-proxy.airbyte-abctl.svc.cluster.local:8100",
                         kms.parse_openbao_address("http://openbao-writer-proxy.airbyte-abctl.svc.cluster.local:8100", True))
        for address, allow in [("http://127.0.0.1:8100", False), ("http://192.0.2.10:8200", True),
                               ("http://bao.example.com", True), ("https://u:p@bao.example.com", False),
                               ("https://bao.example.com/v1", False), ("https://bao.example.com?x=1", False),
                               ("https://bao.example.com#f", False), ("ftp://bao.example.com", False),
                               ("https://", False), ("https://bao.example.com:0", False), ("not a uri", False),
                               ("https://bao.example.com:99999", False), ("   ", False), (None, False)]:
            with self.subTest(address=address, allow=allow):
                with self.assertRaises(ValueError) as caught:
                    kms.parse_openbao_address(address, allow)
                self.assertNotIn("192.0.2.10", str(caught.exception))
                self.assertNotIn("bao.example.com", str(caught.exception))

    def test_key_uri_grammar(self):
        self.assertTrue(kms.is_valid_key_uri(kms.GCP_KMS, GCP_URI))
        self.assertTrue(kms.is_valid_key_uri(kms.OPENBAO_TRANSIT, BAO_URI))
        self.assertEqual(("transit_test", "test-key"), kms.openbao_key(BAO_URI))
        self.assertFalse(kms.is_valid_key_uri(kms.GCP_KMS, BAO_URI))
        self.assertFalse(kms.is_valid_key_uri(kms.OPENBAO_TRANSIT, GCP_URI))
        for uri in ["openbao://transit/keys/../x", "openbao://a/b/keys/k", "openbao://transit/keys/k/extra",
                    "openbao:///keys/k", "openbao://transit/keys/k?x=1", "openbao://user@transit/keys/k",
                    "openbao://transit/keys/k\n", "OPENBAO://transit/keys/k", 5, None]:
            with self.subTest(uri=uri):
                self.assertFalse(kms.is_valid_key_uri(kms.OPENBAO_TRANSIT, uri))
        for provider in ("aws-kms", "", None, ["gcp-kms"], {"a": 1}):
            self.assertFalse(kms.is_supported_provider(provider))

    def registry(self, profiles):
        return {"version": 1, "profiles": profiles}

    def test_field_registry_accepts_openbao_and_mixed_providers_and_rejects_mismatches(self):
        profile = lambda provider, uri: {"provider": provider, "kms_key_uri": uri, "dek_algorithm": "AES-256-GCM", "payload_version": 1}
        EnvelopeCodec(self.registry({"bao": profile("openbao-transit", BAO_URI)}))
        EnvelopeCodec(self.registry({"bao": profile("openbao-transit", BAO_URI), "gcp": profile("gcp-kms", GCP_URI)}))
        for bad in (profile("gcp-kms", BAO_URI), profile("openbao-transit", GCP_URI), profile("aws-kms", "x"),
                    profile("openbao-transit", "openbao://transit/keys/../x")):
            with self.subTest(bad=bad), self.assertRaises(EnvelopeError):
                EnvelopeCodec(self.registry({"bad": bad}))

    def test_file_registry_accepts_openbao_and_rejects_mismatches(self):
        profile = lambda provider, uri: {"provider": provider, "kms_key_uri": uri, "streaming_algorithm": "AES128_GCM_HKDF_1MB",
                                         "file_format_version": 1}
        StreamingFileReader(self.registry({"bao": profile("openbao-transit", BAO_URI)}), lambda p: None, ["bao"])
        StreamingFileReader(self.registry({"bao": profile("openbao-transit", BAO_URI), "gcp": profile("gcp-kms", GCP_URI)}),
                            lambda p: None, ["bao", "gcp"])
        for bad in (profile("gcp-kms", BAO_URI), profile("openbao-transit", GCP_URI), profile("aws-kms", "x")):
            with self.subTest(bad=bad), self.assertRaises(FileDecryptionError):
                StreamingFileReader(self.registry({"bad": bad}), lambda p: None, ["bad"])


class RemoteKekTest(unittest.TestCase):
    def setUp(self):
        self.transit = FakeTransit()
        self.addCleanup(self.transit.stop)
        self.bao = {"provider": "openbao-transit", "kms_key_uri": BAO_URI}

    def test_openbao_profile_uses_the_configured_proxy_without_google(self):
        with mock.patch("airbyte_secure_codec.crypto.GcpRemoteKek") as gcp:
            remote = RemoteKek(openbao_address=self.transit.base, allow_insecure_http=True)
            remote.close()
            wrapped = _TestWriter(self.transit).encrypt(b"k", b"aad")
            self.assertEqual(b"k", remote(self.bao).decrypt(wrapped, b"aad"))
            remote.close()
        gcp.assert_not_called()

    def test_address_and_flag_can_come_from_the_environment(self):
        env = {kms.ADDRESS_ENV: self.transit.base, kms.ALLOW_INSECURE_ENV: "true"}
        wrapped = _TestWriter(self.transit).encrypt(b"k", b"aad")
        self.assertEqual(b"k", RemoteKek(env=env)(self.bao).decrypt(wrapped, b"aad"))
        for env in ({}, {kms.ADDRESS_ENV: self.transit.base}):
            with self.subTest(env=env), self.assertRaises(ValueError):
                RemoteKek(env=env)(self.bao)

    def test_gcp_profile_opens_google_lazily_and_close_releases_it(self):
        fake = mock.MagicMock()
        with mock.patch("airbyte_secure_codec.crypto.GcpRemoteKek", return_value=fake) as gcp:
            remote = RemoteKek(env={})
            gcp.assert_not_called()
            profile = {"provider": "gcp-kms", "kms_key_uri": GCP_URI}
            remote(profile)
            remote(profile)
            gcp.assert_called_once_with()
            remote.close()
            fake.close.assert_called_once_with()

    def test_unknown_provider_or_bad_uri_is_rejected(self):
        remote = RemoteKek(openbao_address=self.transit.base, allow_insecure_http=True)
        for profile in ({"provider": "aws-kms", "kms_key_uri": "x"}, {"provider": "openbao-transit", "kms_key_uri": GCP_URI},
                        {}, None):
            with self.subTest(profile=profile), self.assertRaises(tink.TinkError):
                remote(profile)
        self.assertEqual([], self.transit.seen)


if __name__ == "__main__":
    unittest.main()
