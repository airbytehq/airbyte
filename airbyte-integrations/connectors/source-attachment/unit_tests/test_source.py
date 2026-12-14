import copy
import hashlib
import json
import os
import tempfile
import threading
import unittest
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import ClassVar
from unittest.mock import MagicMock, patch

from airbyte_cdk.models.airbyte_protocol_serializers import AirbyteMessageSerializer, ConfiguredAirbyteCatalogSerializer
from airbyte_cdk.utils.traced_exception import AirbyteTracedException
from source_attachment.config import AttachmentError, Config
from source_attachment.download import Attachment, Authentication, HttpTransport, ProviderAdapter, download_file
from source_attachment.errors import AttachmentDownloadError, AttachmentMetadataError
from source_attachment.queue import PendingFile, Work
from source_attachment.resolver import RecordResolver
from source_attachment.source import SourceAttachment, discover
from source_attachment.spec import SCHEMA, specification
from source_attachment.stream_reader import AttachmentStreamReader

ROW = "00000000-0000-4000-8000-000000000001"
TOKEN = "00000000-0000-4000-8000-000000000002"
CONTENT = b"test attachment\x00\xff" * 100


def configured_catalog(streams=None):
    if streams is None:
        streams = [
            {
                "stream": {
                    "name": "attachments",
                    "json_schema": SCHEMA,
                    "is_file_based": True,
                    "supported_sync_modes": ["full_refresh"],
                },
                "sync_mode": "full_refresh",
                "destination_sync_mode": "append",
                "include_files": True,
            }
        ]
    return ConfiguredAirbyteCatalogSerializer.load({"streams": streams})


def read_messages(config, catalog, **reader_factories):
    reader = AttachmentStreamReader(**reader_factories)
    source = SourceAttachment(config=config, catalog=catalog, reader=reader)
    return [AirbyteMessageSerializer.dump(message) for message in source.read(source.logger, config, catalog)]


def config(**extra):
    c = {
        "database": {"dsn": "postgresql://test.invalid/db"},
        "source_instance_id": "test-instance",
        "source_type": "http",
        "authentication": {"type": "bearer", "token": "PRIVATE-TEST-TOKEN"},
        "allowed_hosts": ["localhost", "127.0.0.1"],
        "allow_private_network": True,
        "retry_attempts": 2,
    }
    c.update(extra)
    return c


class Handler(BaseHTTPRequestHandler):
    calls: ClassVar[list] = []

    def log_message(self, *args):
        pass

    def do_GET(self):
        type(self).calls.append((self.path, self.headers.get("Authorization")))
        if self.path == "/redirect":
            self.send_response(302)
            self.send_header("Location", f"http://127.0.0.1:{self.server.server_port}/file")
            self.end_headers()
            return
        if self.path == "/unsafe":
            self.send_response(302)
            self.send_header("Location", "https://unapproved.invalid/PRIVATE-URL")
            self.end_headers()
            return
        if self.path == "/always-fail":
            self.send_response(503)
            self.end_headers()
            return
        if self.path == "/retry" and sum(x[0] == "/retry" for x in self.calls) == 1:
            self.send_response(503)
            self.end_headers()
            return
        self.send_response(200)
        if self.path != "/overrun":
            self.send_header("Content-Length", str(len(CONTENT)))
        self.end_headers()
        data = CONTENT[:-3] if self.path == "/short" else CONTENT + b"extra" if self.path == "/overrun" else CONTENT
        self.wfile.write(data)


class DownloadTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join()

    def setUp(self):
        Handler.calls = []
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.c = Config.parse(config())
        self.transport = HttpTransport(self.c, Authentication(self.c))
        self.url = f"http://localhost:{self.server.server_port}"

    def attachment(self, path="/file", md5=None):
        return Attachment("id", "v1", self.url + path, len(CONTENT), md5)

    def test_completed_private_file_and_checksum(self):
        p, n, d = download_file(
            self.c, self.transport, self.attachment(md5=hashlib.md5(CONTENT).hexdigest()), self.dir.name
        )
        self.assertEqual(CONTENT, p.read_bytes())
        self.assertEqual(n, len(CONTENT))
        self.assertEqual(d, hashlib.sha256(CONTENT).hexdigest())
        self.assertEqual(0o600, p.stat().st_mode & 0o777)
        self.assertEqual(0o700, p.parent.stat().st_mode & 0o777)

    def test_cross_origin_redirect_strips_credentials(self):
        download_file(self.c, self.transport, self.attachment("/redirect"), self.dir.name)
        self.assertEqual("Bearer PRIVATE-TEST-TOKEN", Handler.calls[0][1])
        self.assertIsNone(Handler.calls[1][1])

    def test_secondary_allowlisted_host_never_receives_instance_credential(self):
        c = replace(self.c, hosts=("127.0.0.1", "localhost"))
        download_file(c, HttpTransport(c, Authentication(c)), self.attachment(), self.dir.name)
        self.assertIsNone(Handler.calls[0][1])

    def test_redirect_outside_allowlist_is_rejected_and_redacted(self):
        with self.assertRaises(AttachmentDownloadError) as e:
            download_file(self.c, self.transport, self.attachment("/unsafe"), self.dir.name)
        self.assertNotIn("PRIVATE", str(e.exception))
        self.assertEqual([], list(Path(self.dir.name).iterdir()))

    def test_short_and_wrong_checksum_leave_no_staging_file(self):
        for a in [self.attachment("/short"), self.attachment(md5="0" * 32)]:
            with self.subTest(url=a.url):
                with self.assertRaises(AttachmentDownloadError):
                    download_file(self.c, self.transport, a, self.dir.name)
                self.assertEqual([], list(Path(self.dir.name).iterdir()))

    def test_transient_http_retry_is_bounded(self):
        p, _, _ = download_file(self.c, self.transport, self.attachment("/retry"), self.dir.name)
        self.assertEqual(CONTENT, p.read_bytes())
        self.assertEqual(2, sum(x[0] == "/retry" for x in Handler.calls))

    def test_recovered_download_emits_no_file_error_marker(self):
        queue, resolver, _events = self.fakes(1)

        def retry_file(work):
            return {"id": "id", "version": "v1", "url": self.url + "/retry", "size": len(CONTENT)}

        resolver.resolve = retry_file
        with self.assertLogs("airbyte", level="INFO") as captured:
            messages = self.run_source(queue, resolver)
        self.assertEqual(1, sum(message["type"] == "RECORD" for message in messages))
        self.assertEqual(2, sum(path == "/retry" for path, _ in Handler.calls))
        self.assertEqual([], queue.failed)
        self.assertFalse(
            any(record.getMessage().startswith("DI_ATTACHMENT_FILE_ERROR ") for record in captured.records)
        )

    def test_private_dns_is_rejected_when_disabled(self):
        c = replace(self.c, private_network=False)
        with self.assertRaises(AttachmentError):
            HttpTransport(c, Authentication(c)).open("https://localhost/file")

    def test_credential_url_is_rejected_before_network(self):
        with self.assertRaises(AttachmentError):
            self.transport.open("http://user:PRIVATE@localhost/file")

    def test_source_protocol_preserves_tokens_and_does_not_mark_uploaded(self):
        work = Work(ROW, TOKEN, "http:id:v1", {})

        class Queue:
            conn = None

            def __init__(self, _):
                self.works = [work]
                self.closed = False
                self.failed = []

            def begin(self):
                pass

            def preview(self, limit):
                return [PendingFile(w.id, datetime(2026, 1, 1, tzinfo=UTC), w.source_ref) for w in self.works[:limit]]

            def claim(self, attachment_id):
                return self.works.pop() if self.works else None

            def fail(self, *args):
                self.failed.append(args)

            def close(self):
                self.closed = True

        class Resolver:
            def __init__(inner, *args):
                pass

            def prefetch(inner, refs):
                pass

            def resolve(inner, w):
                return {"id": "id", "version": "v1", "url": self.url + "/file", "size": len(CONTENT) - 5}

            def close(inner):
                pass

        q = Queue(None)
        with patch.dict(os.environ, {"AIRBYTE_STAGING_DIRECTORY": self.dir.name}):
            messages = read_messages(
                config(), configured_catalog(), queue_factory=lambda _: q, resolver_factory=Resolver
            )
        records = [m["record"] for m in messages if m["type"] == "RECORD"]
        self.assertEqual(1, len(records))
        r = records[0]
        self.assertEqual(TOKEN, r["data"]["processing_token"])
        self.assertEqual(ROW, r["data"]["attachment_row_id"])
        self.assertEqual(len(CONTENT), r["data"]["bytes"])
        self.assertEqual(len(CONTENT), r["file_reference"]["file_size_bytes"])
        self.assertEqual(CONTENT, Path(r["file_reference"]["staging_file_url"]).read_bytes())
        self.assertNotIn("localhost", json.dumps(r["data"]))
        self.assertNotIn("PRIVATE", json.dumps(r))
        self.assertTrue(q.closed)
        self.assertEqual([], q.failed)
        statuses = [m["trace"]["stream_status"]["status"] for m in messages if "stream_status" in m.get("trace", {})]
        self.assertEqual(["STARTED", "RUNNING", "COMPLETE"], statuses)

    def run_source(self, queue, resolver, **extra):
        with patch.dict(os.environ, {"AIRBYTE_STAGING_DIRECTORY": self.dir.name}):
            return read_messages(
                config(**extra),
                configured_catalog(),
                queue_factory=lambda _: queue,
                resolver_factory=lambda *a: resolver,
            )

    def fakes(self, count):
        events = []

        class Queue:
            conn = None

            def __init__(inner, _=None):
                inner.works = [
                    Work(f"00000000-0000-4000-8000-{i:012d}", TOKEN, "http:id:v1", {"raw_id": str(i)})
                    for i in range(count)
                ]
                inner.failed = []

            def begin(inner):
                pass

            def preview(inner, limit):
                events.append(("preview", limit))
                return [
                    PendingFile(w.id, datetime(2026, 1, 1, tzinfo=UTC) + timedelta(seconds=i), w.source_ref)
                    for i, w in enumerate(inner.works[:limit])
                ]

            def claim(inner, attachment_id):
                events.append("claim")
                if inner.works:
                    self.assertEqual(attachment_id, inner.works[0].id)
                return inner.works.pop(0) if inner.works else None

            def fail(inner, *args):
                inner.failed.append(args)

            def close(inner):
                pass

        class Resolver:
            def prefetch(inner, refs):
                events.append(("prefetch", len(refs)))

            def resolve(inner, w):
                events.append("resolve")
                return {"id": "id", "version": "v1", "url": self.url + "/file", "size": len(CONTENT)}

            def close(inner):
                pass

        return Queue(), Resolver(), events

    def test_metadata_is_prefetched_once_per_group_and_files_are_still_claimed_one_by_one(self):
        queue, resolver, events = self.fakes(3)
        messages = self.run_source(queue, resolver)
        self.assertEqual(3, sum(m["type"] == "RECORD" for m in messages))
        # One preview and one prefetch cover all three files; each file is claimed right before its own turn.
        self.assertEqual(
            [("preview", 100), ("prefetch", 3), "claim", "resolve", "claim", "resolve", "claim", "resolve"], events
        )

    def test_max_files_bounds_the_preview_and_the_number_of_files(self):
        queue, resolver, events = self.fakes(5)
        messages = self.run_source(queue, resolver, max_files_per_sync=2)
        self.assertEqual(2, sum(m["type"] == "RECORD" for m in messages))
        self.assertEqual([("preview", 2), ("prefetch", 2)], [e for e in events if e not in {"claim", "resolve"}])
        self.assertEqual(3, len(queue.works))

    def test_a_failed_prefetch_claims_no_file(self):
        queue, resolver, events = self.fakes(2)

        def broken(refs):
            raise RuntimeError("database unavailable")

        resolver.prefetch = broken
        with self.assertRaises(AirbyteTracedException):
            self.run_source(queue, resolver)
        self.assertNotIn("claim", events)
        self.assertEqual(2, len(queue.works))
        self.assertEqual([], queue.failed)

    def test_missing_metadata_is_saved_for_each_file_and_the_stream_completes(self):
        queue, resolver, _events = self.fakes(3)

        def missing(w):
            raise AttachmentError("SOURCE_RECORD_MISSING", blocked=True)

        resolver.resolve = missing
        messages = self.run_source(queue, resolver)
        self.assertEqual(3, len(queue.failed))
        self.assertEqual(0, len(queue.works))
        self.assertFalse(any(m["type"] == "RECORD" for m in messages))
        self.assertFalse(any("error" in m.get("trace", {}) for m in messages))

    def test_source_requires_file_transfer_catalog(self):
        with self.assertRaises(AirbyteTracedException):
            read_messages(config(), configured_catalog([]))


class ConfigAndProviderTests(unittest.TestCase):
    def test_protocol_spec_secrets_and_discovery(self):
        s = specification()["spec"]["connectionSpecification"]
        self.assertTrue(s["properties"]["database"]["properties"]["dsn"]["airbyte_secret"])
        self.assertTrue(discover()["catalog"]["streams"][0]["is_file_based"])

    def test_spec_accepts_mappings_as_a_non_secret(self):
        spec = specification()["spec"]["connectionSpecification"]["properties"]["mappings"]
        self.assertNotIn("airbyte_secret", spec)
        self.assertEqual({"version", "mappings"}, set(spec["required"]))

    def test_mappings_in_config_are_parsed_and_must_be_an_object(self):
        registry = {"version": 1, "mappings": {"m": {}}}
        self.assertEqual(registry, Config.parse(config(mappings=registry)).mappings)
        self.assertIsNone(Config.parse(config()).mappings)
        for bad in ([], "mappings.json", 1, None):
            with self.assertRaises(AttachmentError):
                Config.parse(config(mappings=bad))

    def test_invalid_config(self):
        for c in [
            config(max_file_bytes=True),
            config(source_type="unknown"),
            config(allowed_hosts=["*.example.com"]),
            config(authentication={"type": "bearer", "token": "x\ny"}),
            config(allow_private_network="true"),
        ]:
            with self.assertRaises(AttachmentError):
                Config.parse(c)

    def test_provider_file_version_is_checked_before_download(self):
        c = Config.parse(config())
        t = HttpTransport(c, Authentication(c))
        a = ProviderAdapter(c, t)
        with self.assertRaises(AttachmentError):
            a.resolve({"id": "id", "version": "v2", "url": "https://localhost/file", "size": 1}, "http:id:v1")

    def test_google_view_url_is_converted_to_media_url_with_revision_check(self):
        class Fake:
            def json(self, url):
                return {"id": "file-id", "md5Checksum": "a" * 32, "size": "3"}

            def validate_url(self, url):
                pass

        c = replace(Config.parse(config()), provider="google_drive")
        a = ProviderAdapter(c, Fake())
        item = {
            "id": "file-id",
            "url": "https://drive.google.com/file/d/file-id/view",
            "size": 3,
            "md5Checksum": "a" * 32,
        }
        r = a.resolve(item, "google_drive:file-id:" + "a" * 32)
        self.assertIn("alt=media", r.url)
        item["url"] = "https://drive.google.com/file/d/other/view"
        with self.assertRaises(AttachmentError):
            a.resolve(item, "google_drive:file-id:" + "a" * 32)

    def test_provider_adapter_shapes(self):
        cases = [
            ("jira", {"id": "1", "content": "https://localhost/file", "size": 1}, "jira:1:immutable-v1"),
            (
                "confluence",
                {
                    "id": "1",
                    "version": {"number": 2},
                    "_links": {"base": "https://localhost/wiki", "download": "/wiki/file"},
                    "extensions": {"fileSize": 1},
                },
                "confluence:1:2",
            ),
            (
                "slack",
                {"id": "1", "updated": 2, "url_private_download": "https://localhost/file", "size": 1},
                "slack:1:2",
            ),
        ]
        for provider, item, key in cases:
            c = replace(Config.parse(config()), provider=provider)
            a = ProviderAdapter(c, HttpTransport(c, Authentication(c)))
            self.assertEqual(key, a.resolve(item, key).key(provider))

    def test_google_metadata_revision_check_is_not_relaxed_by_actual_size_downloads(self):
        c = replace(Config.parse(config()), provider="google_drive")
        item = {
            "id": "file-id",
            "url": "https://drive.google.com/file/d/file-id/view",
            "size": 3,
            "md5Checksum": "a" * 32,
        }
        transport = MagicMock()
        adapter = ProviderAdapter(c, transport)
        for change in ({"id": "different"}, {"size": "4"}, {"md5Checksum": "b" * 32}):
            with self.subTest(change=change):
                transport.json.return_value = {**item, **change}
                with self.assertRaises(AttachmentError) as raised:
                    adapter.resolve(item, "google_drive:file-id:" + "a" * 32)
                self.assertEqual("FILE_VERSION_CHANGED", raised.exception.code)

    def test_confluence_download_is_pinned_to_catalogued_version(self):
        c = replace(Config.parse(config()), provider="confluence")
        adapter = ProviderAdapter(c, HttpTransport(c, Authentication(c)))
        item = {
            "id": "1",
            "version": {"number": 2},
            "_links": {"base": "https://localhost/wiki", "download": "/wiki/file?version=3&download=true"},
            "extensions": {"fileSize": 1},
        }
        result = adapter.resolve(item, "confluence:1:2")
        self.assertEqual("https://localhost/wiki/file?download=true&version=2", result.url)

    def test_slack_hosted_file_without_updated_has_immutable_identity(self):
        c = replace(Config.parse(config()), provider="slack")
        adapter = ProviderAdapter(c, HttpTransport(c, Authentication(c)))
        item = {
            "id": "F123",
            "mode": "hosted",
            "editable": False,
            "is_external": False,
            "url_private_download": "https://localhost/file",
            "size": 1,
        }
        self.assertEqual("slack:F123:immutable-v1", adapter.resolve(item, "slack:F123:immutable-v1").key("slack"))
        for change in ({"editable": True}, {"mode": "snippet"}, {"is_external": True}):
            with self.assertRaises(AttachmentError):
                adapter.resolve({**item, **change}, "slack:F123:immutable-v1")


class ResolverTests(unittest.TestCase):
    def fixture(self, shape="node"):
        import base64

        import tink
        from airbyte_secure_codec import encode
        from airbyte_secure_codec.compression import compress
        from airbyte_secure_codec.crypto import keyset_aad
        from airbyte_secure_codec.envelope import JSON_PREFIX, EncryptionContext, EnvelopeCodec, EnvelopeHeader
        from airbyte_secure_codec.reader import RowDecryptor
        from tink import aead

        aead.register()
        kek = tink.new_keyset_handle(aead.aead_key_templates.AES256_GCM).primitive(aead.Aead)
        handle = tink.new_keyset_handle(aead.aead_key_templates.AES256_GCM)
        encrypted = tink.proto_keyset_format.serialize_encrypted(handle, kek, keyset_aad("test-v1"))
        registry = {
            "version": 1,
            "profiles": {
                "test-v1": {
                    "provider": "gcp-kms",
                    "kms_key_uri": "gcp-kms://projects/test/locations/global/keyRings/test/cryptoKeys/test",
                    "dek_algorithm": "AES-256-GCM",
                    "payload_version": 1,
                }
            },
        }
        mapping = {
            "version": 2,
            "dataset_id": "test-data",
            "stream_id": "test-stream",
            "raw_id_column": "_airbyte_raw_id",
            "fields": [
                {
                    "field_id": "attachment",
                    "column": "fields",
                    "storage": "jsonb_node",
                    "path": "/attachment",
                    "aad_path": "/fields/attachment",
                    "type": "auto",
                    "nullable": False,
                    "profile_ids": ["test-v1"],
                }
            ],
        }
        frames = EnvelopeCodec(registry)
        header = EnvelopeHeader(
            "test-v1", "test-stream", "attachment", keyset_sha256=hashlib.sha256(encrypted).digest()
        )
        item = [{"id": "file", "url": "https://localhost/PRIVATE", "version": "v1", "size": 10}]

        def protect(value, kind, path):
            context = EncryptionContext("test-data", "test-stream", "attachment", ROW, path)
            return frames.encode(
                header,
                handle.primitive(aead.Aead).encrypt(
                    compress(encode(value, kind)), frames.associated_data(header, context)
                ),
                context,
            )

        if shape == "bytea":
            mapping["fields"][0] = {
                "field_id": "attachment",
                "column": "fields",
                "storage": "bytea",
                "encoding": "native",
                "type": "auto",
                "nullable": False,
                "profile_ids": ["test-v1"],
            }
            payload = protect({"attachment": item}, "json", None)
        elif shape == "wildcard":
            mapping["fields"][0].update(path="/attachment/*/url", aad_path="/fields/attachment/*/url")
            node = (
                JSON_PREFIX + base64.b64encode(protect(item[0]["url"], "string", "/fields/attachment/0/url")).decode()
            )
            payload = {"attachment": [dict(item[0], url=node)]}
        else:
            payload = {
                "attachment": JSON_PREFIX + base64.b64encode(protect(item, "json", "/fields/attachment")).decode()
            }
        row = {"_airbyte_raw_id": ROW, "fields": payload, "_airbyte_encrypted_keyset": encrypted}
        return row, mapping, registry, lambda m: RowDecryptor(registry, m, lambda _: kek)

    def resolver(self, row, mapping, factory):
        class Conn:
            def execute(self, *args):
                return self

            def fetchall(self):
                return [row]

        mappings = {
            "version": 1,
            "mappings": {
                "test": {
                    "source_type": "http",
                    "schema": "metadata",
                    "table": "issues",
                    "raw_id_column": "_airbyte_raw_id",
                    "columns": ["fields"],
                    "attachment_path": "/fields/attachment",
                    "reader_mapping": mapping,
                }
            },
        }
        return RecordResolver(Config.parse(config()), Conn(), mappings, decryptor_factory=factory)

    def test_whole_encrypted_array_is_restored_before_selecting_file(self):
        row, m, _, f = self.fixture()
        original = copy.deepcopy(row)
        r = self.resolver(row, m, f)
        try:
            result = r.resolve(Work(ROW, TOKEN, "key", {"mapping_id": "test", "raw_id": ROW, "item_index": 0}))
            self.assertEqual("https://localhost/PRIVATE", result["url"])
            self.assertEqual(original, row)
        finally:
            r.close()

    def test_bytea_whole_column_and_wildcard_url_mappings(self):
        for shape in ["bytea", "wildcard"]:
            with self.subTest(shape=shape):
                row, m, _, f = self.fixture(shape)
                r = self.resolver(row, m, f)
                try:
                    value = r.resolve(Work(ROW, TOKEN, "key", {"mapping_id": "test", "raw_id": ROW, "item_index": 0}))
                    self.assertEqual("https://localhost/PRIVATE", value["url"])
                finally:
                    r.close()

    def test_wrong_raw_id_or_row_keyset_is_blocked_without_plaintext_fallback(self):
        for change in ["id", "keyset"]:
            row, m, _, f = self.fixture()
            if change == "id":
                row["_airbyte_raw_id"] = TOKEN
            else:
                row["_airbyte_encrypted_keyset"] = b"bad-keyset"
            r = self.resolver(row, m, f)
            with self.assertRaises(AttachmentMetadataError) as e:
                r.resolve(Work(ROW, TOKEN, "key", {"mapping_id": "test", "raw_id": ROW, "item_index": 0}))
            self.assertNotIn("PRIVATE", str(e.exception))
            r.close()

    def test_unknown_mapping_and_record_sql_are_not_accepted(self):
        row, m, _, f = self.fixture()
        r = self.resolver(row, m, f)
        with self.assertRaises(AttachmentMetadataError):
            r.resolve(
                Work(ROW, TOKEN, "key", {"mapping_id": "test", "raw_id": ROW, "item_index": 0, "sql": "SELECT secret"})
            )
        with self.assertRaises(AttachmentMetadataError):
            r.resolve(Work(ROW, TOKEN, "key", {"mapping_id": "untrusted", "raw_id": ROW}))
        r.close()

    def recording(self, rows, factory):
        """A resolver over a connection that serves `rows` by raw ID and records every query it receives."""
        queries = []

        class Conn:
            def execute(inner, query, params=None):
                queries.append(params)
                inner.wanted = params[0] if params else []
                return inner

            def fetchall(inner):
                return [r for r in rows if str(r["_airbyte_raw_id"]) in inner.wanted]

        mapping = self.resolver({}, factory.mapping, factory.make).mappings["test"]
        registry = {"version": 1, "mappings": {"test": mapping}}
        return RecordResolver(Config.parse(config()), Conn(), registry, decryptor_factory=factory.make), queries

    def counting(self, shape="node"):
        row, m, _, f = self.fixture(shape)

        class Decryptor:
            calls = 0

            def __init__(inner, mapping):
                inner.real = f(mapping)

            def decrypt_document(inner, value):
                Decryptor.calls += 1
                return inner.real.decrypt_document(value)

            def close(inner):
                inner.real.close()

        class Factory:
            mapping = m
            make = Decryptor
            decryptor = Decryptor

        return row, Factory

    def ref(self, raw=ROW, index=0):
        return {"mapping_id": "test", "raw_id": raw, "item_index": index}

    def test_prefetch_reads_a_shared_record_once_and_decrypts_it_once(self):
        row, factory = self.counting()
        r, queries = self.recording([row], factory)
        try:
            r.prefetch([self.ref(), self.ref()])
            first = r.resolve(Work(ROW, TOKEN, "k", self.ref()))
            second = r.resolve(Work(ROW, TOKEN, "k", self.ref()))
            self.assertEqual("https://localhost/PRIVATE", first["url"])
            self.assertEqual(first, second)
            self.assertEqual(1, len(queries))
            self.assertEqual([[ROW]], [q[0] for q in queries])
            self.assertEqual(1, factory.decryptor.calls)
            # Each file gets its own copy of the shared record.
            first["url"] = "changed"
            self.assertEqual("https://localhost/PRIVATE", second["url"])
            # The cache is released after the last queued file used the record.
            self.assertEqual({}, r.rows)
            self.assertEqual({}, r.documents)
        finally:
            r.close()

    def test_a_record_missing_from_the_prefetch_fails_only_its_own_file(self):
        row, factory = self.counting()
        r, queries = self.recording([row], factory)
        try:
            r.prefetch([self.ref(), self.ref(TOKEN)])
            self.assertEqual(1, len(queries))
            self.assertEqual("https://localhost/PRIVATE", r.resolve(Work(ROW, TOKEN, "k", self.ref()))["url"])
            with self.assertRaises(AttachmentMetadataError) as e:
                r.resolve(Work(TOKEN, TOKEN, "k", self.ref(TOKEN)))
            self.assertEqual(("SOURCE_RECORD_MISSING", True), (e.exception.code, e.exception.blocked))
        finally:
            r.close()

    def test_a_raw_id_that_matches_two_rows_is_not_accepted(self):
        row, factory = self.counting()
        r, _ = self.recording([row, dict(row)], factory)
        try:
            r.prefetch([self.ref()])
            with self.assertRaises(AttachmentMetadataError) as e:
                r.resolve(Work(ROW, TOKEN, "k", self.ref()))
            self.assertEqual("SOURCE_RECORD_MISSING", e.exception.code)
        finally:
            r.close()

    def test_a_malformed_reference_does_not_break_the_prefetch_of_the_others(self):
        row, factory = self.counting()
        r, queries = self.recording([row], factory)
        try:
            r.prefetch(
                [{"mapping_id": "untrusted", "raw_id": ROW}, {"mapping_id": "test"}, "not-a-reference", self.ref()]
            )
            self.assertEqual([[ROW]], [q[0] for q in queries])
            self.assertEqual("https://localhost/PRIVATE", r.resolve(Work(ROW, TOKEN, "k", self.ref()))["url"])
            with self.assertRaises(AttachmentMetadataError) as e:
                r.resolve(Work(ROW, TOKEN, "k", {"mapping_id": "untrusted", "raw_id": ROW}))
            self.assertEqual("INVALID_REFERENCE", e.exception.code)
        finally:
            r.close()

    def test_a_record_the_prefetch_did_not_cover_is_read_on_its_own(self):
        row, factory = self.counting()
        r, queries = self.recording([row], factory)
        try:
            r.prefetch([])
            self.assertEqual("https://localhost/PRIVATE", r.resolve(Work(ROW, TOKEN, "k", self.ref()))["url"])
            self.assertEqual([[ROW]], [q[0] for q in queries])
        finally:
            r.close()

    def test_a_decrypt_failure_in_the_prefetched_record_blocks_the_file_that_needs_it(self):
        row, factory = self.counting()
        bad = dict(row, _airbyte_encrypted_keyset=b"bad-keyset")
        r, _ = self.recording([bad], factory)
        try:
            r.prefetch([self.ref()])
            with self.assertRaises(AttachmentMetadataError) as e:
                r.resolve(Work(ROW, TOKEN, "k", self.ref()))
            self.assertEqual(("METADATA_DECRYPT_FAILED", True), (e.exception.code, e.exception.blocked))
            self.assertNotIn("PRIVATE", str(e.exception))
        finally:
            r.close()

    def test_lookups_compare_raw_ids_as_uuid_so_the_expression_index_is_used(self):
        row, m, _, f = self.fixture()
        seen = []

        class Conn:
            def execute(inner, query, params=None):
                seen.append(repr(query))
                return inner

            def fetchall(inner):
                return [row]

        mappings = self.resolver(row, m, f).mappings
        r = RecordResolver(Config.parse(config()), Conn(), {"version": 1, "mappings": mappings}, decryptor_factory=f)
        try:
            r.resolve(Work(ROW, TOKEN, "k", self.ref()))
            r.prefetch([self.ref()])
        finally:
            r.close()
        self.assertEqual(2, len(seen))
        for text in seen:
            self.assertIn("::uuid", text)
            self.assertNotIn("::text", text)


if __name__ == "__main__":
    unittest.main()
