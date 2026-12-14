"""Verify HTTP completeness independently of metadata size and local staging failures."""

import errno
import hashlib
import os
import socket
import tempfile
import threading
import unittest
from contextlib import suppress
from dataclasses import replace
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

from airbyte_cdk.models import FailureType
from source_attachment.config import AttachmentError, Config
from source_attachment.download import Attachment, Authentication, HttpTransport, ProviderAdapter, download_file
from source_attachment.errors import AttachmentDownloadError, AttachmentFatalError, AttachmentMetadataError
from test_source import CONTENT, config


class DownloadHandler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        self.server.requests.append(self.path)
        responses = self.server.responses
        status, headers, body = responses[min(len(self.server.requests), len(responses)) - 1]
        self.send_response(status)
        for name, value in headers:
            self.send_header(name, value)
        self.end_headers()
        with suppress(BrokenPipeError, ConnectionResetError):
            self.wfile.write(body)


class DownloadContractTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), DownloadHandler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join()

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.config = Config.parse(config(retry_attempts=3))
        self.transport = HttpTransport(self.config, Authentication(self.config))
        self.server.requests = []
        self.server.responses = [(200, [("Content-Length", str(len(CONTENT)))], CONTENT)]
        self.attachment = Attachment("id", "v1", f"http://localhost:{self.server.server_port}/file", len(CONTENT))
        self.sleep = patch("source_attachment.download.time.sleep")
        self.sleeps = self.sleep.start()
        self.addCleanup(self.sleep.stop)

    def download(self, *, attachment=None, transport=None, configuration=None):
        return download_file(
            configuration or self.config,
            transport or self.transport,
            attachment or self.attachment,
            self.directory.name,
        )

    def assert_no_staging_files(self):
        self.assertEqual([], list(Path(self.directory.name).iterdir()))

    def test_metadata_size_may_be_larger_or_smaller_than_complete_http_content(self):
        chunked = f"{len(CONTENT):x}\r\n".encode() + CONTENT + b"\r\n0\r\n\r\n"
        framings = [
            ([("Content-Length", str(len(CONTENT)))], CONTENT),
            ([], CONTENT),
            ([("Transfer-Encoding", "chunked")], chunked),
        ]
        for headers, body in framings:
            for expected in (len(CONTENT) - 5, len(CONTENT) + 5):
                with self.subTest(headers=headers, expected=expected):
                    self.server.responses = [(200, headers, body)]
                    attachment = replace(self.attachment, size=expected, md5=hashlib.md5(CONTENT).hexdigest())
                    path, size, digest = self.download(attachment=attachment)
                    self.assertEqual(CONTENT, path.read_bytes())
                    self.assertEqual(len(CONTENT), size)
                    self.assertEqual(hashlib.sha256(CONTENT).hexdigest(), digest)
                    self.assertFalse((path.parent / "payload.partial").exists())

    def test_empty_complete_content_is_valid_even_when_metadata_was_nonzero(self):
        self.server.responses = [(200, [], b"")]
        path, size, digest = self.download()
        self.assertEqual(b"", path.read_bytes())
        self.assertEqual(0, size)
        self.assertEqual(hashlib.sha256(b"").hexdigest(), digest)

    def test_short_body_and_broken_chunked_framing_exhaust_retries_without_ready_file(self):
        cases = [
            ([("Content-Length", str(len(CONTENT)))], CONTENT[:-3]),
            ([("Transfer-Encoding", "chunked")], b"20\r\nshort"),
        ]
        for headers, body in cases:
            with self.subTest(headers=headers):
                self.server.requests = []
                self.server.responses = [(200, headers, body)]
                with self.assertRaises(AttachmentDownloadError) as raised:
                    self.download()
                self.assertEqual("DOWNLOAD_TRUNCATED", raised.exception.code)
                self.assertFalse(raised.exception.blocked)
                self.assertEqual(3, len(self.server.requests))
                self.assert_no_staging_files()

    def test_invalid_or_ambiguous_headers_block_only_the_file_without_retry(self):
        headers = [
            [("Content-Length", "-1")],
            [("Content-Length", "invalid")],
            [("Content-Length", "1"), ("Content-Length", "2")],
            [("Transfer-Encoding", "chunked"), ("Content-Length", "3")],
            [("Transfer-Encoding", "gzip")],
            [("Content-Encoding", "gzip")],
        ]
        for values in headers:
            with self.subTest(headers=values):
                self.server.requests = []
                self.server.responses = [(200, values, b"abc")]
                with self.assertRaises(AttachmentDownloadError) as raised:
                    self.download()
                self.assertTrue(raised.exception.blocked)
                self.assertEqual(1, len(self.server.requests))
                self.assert_no_staging_files()

    def test_declared_and_streamed_size_limits_still_block_oversize_files(self):
        for headers in ([], [("Content-Length", str(len(CONTENT)))]):
            with self.subTest(headers=headers):
                self.server.requests = []
                self.server.responses = [(200, headers, CONTENT)]
                with self.assertRaises(AttachmentDownloadError) as raised:
                    self.download(
                        attachment=replace(self.attachment, size=1),
                        configuration=replace(self.config, max_bytes=len(CONTENT) - 1),
                    )
                self.assertEqual("INVALID_FILE_SIZE", raised.exception.code)
                self.assertTrue(raised.exception.blocked)
                self.assertEqual(1, len(self.server.requests))
                self.assert_no_staging_files()

    def test_checksum_is_still_required_when_size_differs(self):
        with self.assertRaises(AttachmentDownloadError) as raised:
            self.download(attachment=replace(self.attachment, size=1, md5="0" * 32))
        self.assertEqual("FILE_VERSION_CHANGED", raised.exception.code)
        self.assertTrue(raised.exception.blocked)
        self.assertEqual(1, len(self.server.requests))
        self.assert_no_staging_files()

    def test_transient_http_errors_retry_then_succeed_with_actual_size(self):
        for status in (408, 429, 503):
            with self.subTest(status=status):
                self.server.requests = []
                self.sleeps.reset_mock()
                self.server.responses = [
                    (status, [], b""),
                    (status, [], b""),
                    (200, [], CONTENT),
                ]
                path, size, _ = self.download(attachment=replace(self.attachment, size=1))
                self.assertEqual(CONTENT, path.read_bytes())
                self.assertEqual(len(CONTENT), size)
                self.assertEqual(3, len(self.server.requests))
                self.assertEqual([0.2, 0.4], [call.args[0] for call in self.sleeps.call_args_list])

    def test_http_exhaustion_and_file_denial_keep_distinct_queue_statuses(self):
        for status, attempts, blocked in ((503, 3, False), (403, 1, True), (404, 1, True)):
            with self.subTest(status=status):
                self.server.requests = []
                self.server.responses = [(status, [], b"PRIVATE-RESPONSE")]
                with self.assertRaises(AttachmentDownloadError) as raised:
                    self.download()
                self.assertEqual(f"DOWNLOAD_HTTP_{status}", raised.exception.code)
                self.assertEqual(blocked, raised.exception.blocked)
                self.assertEqual(attempts, len(self.server.requests))
                self.assertNotIn("PRIVATE", str(raised.exception))
                self.assert_no_staging_files()

    def test_network_timeout_and_dns_failure_retry_without_leaking_details(self):
        for cause, code in (
            (TimeoutError("PRIVATE-URL"), "DOWNLOAD_TIMEOUT"),
            (socket.gaierror("PRIVATE-DNS"), "DNS_FAILED"),
        ):
            with self.subTest(code=code):
                transport = MagicMock()
                transport.open.side_effect = cause
                with self.assertRaises(AttachmentDownloadError) as raised:
                    self.download(transport=transport)
                self.assertEqual(code, raised.exception.code)
                self.assertEqual(3, transport.open.call_count)
                self.assertNotIn("PRIVATE", str(raised.exception))
                self.assert_no_staging_files()

    def test_local_disk_failures_are_fatal_and_never_retried_as_network_errors(self):
        for operation in ("open", "fsync", "replace"):
            with self.subTest(operation=operation):
                self.server.requests = []
                original = getattr(os, operation)

                def fail_write(*args, original=original, operation=operation, **kwargs):
                    if operation == "open":
                        if str(args[0]).endswith("payload.partial"):
                            raise OSError(errno.ENOSPC, "PRIVATE-PATH")
                        return original(*args, **kwargs)
                    raise OSError(errno.ENOSPC, "PRIVATE-PATH")

                with (
                    patch("source_attachment.download.os." + operation, side_effect=fail_write),
                    self.assertRaises(AttachmentFatalError) as raised,
                ):
                    self.download()
                self.assertEqual("STAGING_IO_FAILED", raised.exception.code)
                self.assertEqual(FailureType.system_error, raised.exception.failure_type)
                self.assertLessEqual(len(self.server.requests), 1)
                self.assertNotIn("PRIVATE", str(raised.exception))
                self.assert_no_staging_files()

    def test_staging_space_is_checked_before_request_and_while_content_grows(self):
        enough = SimpleNamespace(free=1024**3)
        full = SimpleNamespace(free=0)
        for measurements, requests in (([full], 0), ([enough, enough, full], 1)):
            with self.subTest(requests=requests):
                self.server.requests = []
                with (
                    patch("source_attachment.download.shutil.disk_usage", side_effect=measurements),
                    self.assertRaises(AttachmentFatalError) as raised,
                ):
                    self.download()
                self.assertEqual("INSUFFICIENT_STAGING_SPACE", raised.exception.code)
                self.assertEqual(FailureType.transient_error, raised.exception.failure_type)
                self.assertEqual(requests, len(self.server.requests))
                self.assert_no_staging_files()

    def test_invalid_staging_root_is_fatal_before_any_request(self):
        for root in (str(Path(self.directory.name) / "missing"), "/"):
            with self.subTest(root=root), self.assertRaises(AttachmentFatalError) as raised:
                download_file(self.config, self.transport, self.attachment, root)
            self.assertEqual("INVALID_STAGING_ROOT", raised.exception.code)
        self.assertEqual([], self.server.requests)

    def test_source_authentication_failure_is_fatal_instead_of_blocking_each_file(self):
        transport = MagicMock()
        transport.open.side_effect = AttachmentError("AUTHENTICATION_FAILED", blocked=True)
        with self.assertRaises(AttachmentFatalError) as raised:
            self.download(transport=transport)
        self.assertEqual(FailureType.config_error, raised.exception.failure_type)
        transport.open.assert_called_once()
        self.assert_no_staging_files()

    def test_unknown_error_stops_without_retry_or_private_details(self):
        transport = MagicMock()
        transport.open.side_effect = RuntimeError("PRIVATE-CREDENTIAL")
        with self.assertRaises(AttachmentFatalError) as raised:
            self.download(transport=transport)
        self.assertEqual("SOURCE_OPERATION_FAILED", raised.exception.code)
        self.assertNotIn("PRIVATE", str(raised.exception))
        transport.open.assert_called_once()
        self.assert_no_staging_files()

    def test_cancellation_cleans_partial_file_and_propagates(self):
        transport = MagicMock()
        transport.open.return_value = (MagicMock(), MagicMock())
        response = transport.open.return_value[1]
        response.getheader.side_effect = lambda name, default=None: default
        response.read.side_effect = KeyboardInterrupt()
        with self.assertRaises(KeyboardInterrupt):
            self.download(transport=transport)
        transport.open.assert_called_once()
        response.close.assert_called_once()
        self.assert_no_staging_files()

    def test_total_deadline_stops_retry_after_the_budget_is_spent(self):
        with (
            patch("source_attachment.download.time.monotonic", side_effect=[0, 0, 601, 601]),
            self.assertRaises(AttachmentDownloadError) as raised,
        ):
            self.download()
        self.assertEqual("DOWNLOAD_TIMEOUT", raised.exception.code)
        self.assertEqual(1, len(self.server.requests))
        self.assert_no_staging_files()

    def test_provider_metadata_timeout_is_file_local_only_after_bounded_retry(self):
        transport = MagicMock()
        transport.json.side_effect = TimeoutError("PRIVATE-PROVIDER-URL")
        adapter = ProviderAdapter(replace(self.config, provider="google_drive"), transport)
        with self.assertRaises(AttachmentMetadataError) as raised:
            adapter.fetch_google_metadata("file-id")
        self.assertEqual("DOWNLOAD_TIMEOUT", raised.exception.code)
        self.assertFalse(raised.exception.blocked)
        self.assertEqual(3, transport.json.call_count)
        self.assertNotIn("PRIVATE", str(raised.exception))

    def test_provider_metadata_request_can_recover_before_any_file_failure(self):
        transport = MagicMock()
        item = {
            "id": "file-id",
            "url": "https://drive.google.com/file/d/file-id/view",
            "size": 3,
            "md5Checksum": "a" * 32,
        }
        transport.json.side_effect = [TimeoutError("PRIVATE"), item]
        adapter = ProviderAdapter(replace(self.config, provider="google_drive"), transport)
        attachment = adapter.resolve(item, "google_drive:file-id:" + "a" * 32)
        self.assertEqual("file-id", attachment.file_id)
        self.assertEqual(2, transport.json.call_count)

    def test_provider_metadata_invalid_json_is_blocked_but_unknown_and_auth_errors_are_fatal(self):
        cases = [
            (ValueError("PRIVATE-JSON"), AttachmentMetadataError, "INVALID_SOURCE_METADATA"),
            (
                AttachmentError("INVALID_SOURCE_METADATA", blocked=True),
                AttachmentMetadataError,
                "INVALID_SOURCE_METADATA",
            ),
            (AttachmentError("DOWNLOAD_HTTP_403", blocked=True), AttachmentMetadataError, "DOWNLOAD_HTTP_403"),
            (AttachmentError("AUTHENTICATION_FAILED", blocked=True), AttachmentFatalError, "AUTHENTICATION_FAILED"),
            (RuntimeError("PRIVATE-DETAILS"), AttachmentFatalError, "SOURCE_OPERATION_FAILED"),
        ]
        for cause, expected_type, code in cases:
            with self.subTest(code=code):
                transport = MagicMock()
                transport.json.side_effect = cause
                adapter = ProviderAdapter(replace(self.config, provider="google_drive"), transport)
                with self.assertRaises(expected_type) as raised:
                    adapter.fetch_google_metadata("file-id")
                self.assertEqual(code, raised.exception.code)
                transport.json.assert_called_once()
                self.assertNotIn("PRIVATE", str(raised.exception))
