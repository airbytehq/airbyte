"""Integration checks use an explicitly supplied disposable local database."""

import json
import os
import subprocess
import tempfile
import threading
import unittest
import uuid
from dataclasses import replace
from http.server import ThreadingHTTPServer
from pathlib import Path

import psycopg
from airbyte_cdk.models.airbyte_protocol_serializers import ConfiguredAirbyteCatalogSerializer
from psycopg import sql
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb
from source_attachment.config import AttachmentError, Config
from source_attachment.errors import AttachmentMetadataError
from source_attachment.queue import PostgresQueue
from source_attachment.resolver import RecordResolver
from test_source import CONTENT, Handler, config, configured_catalog


@unittest.skipUnless(
    os.environ.get("ATTACHMENT_TEST_DSN"), "Set ATTACHMENT_TEST_DSN to an isolated local test database"
)
class QueueIntegrationTests(unittest.TestCase):
    def setUp(self):
        self.dsn = os.environ["ATTACHMENT_TEST_DSN"]
        self.schema = "attachment_test_" + uuid.uuid4().hex[:12]
        self.admin = psycopg.connect(self.dsn, autocommit=True)
        schema = Path(__file__).resolve().parents[1] / "source_attachment/schema.sql"
        self.admin.execute(
            schema.read_text().replace("EXISTS app;", "EXISTS " + self.schema + ";").replace("app.", self.schema + ".")
        )
        self.table = sql.Identifier(self.schema, "attachments")
        self.c = Config.parse(
            {
                "database": {"dsn": self.dsn, "schema": self.schema},
                "source_instance_id": "instance-a",
                "source_type": "http",
                "authentication": {"type": "none"},
                "allowed_hosts": ["example.com"],
            }
        )
        self.queues = []

    def tearDown(self):
        for q in self.queues:
            q.close()
        self.admin.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(self.schema)))
        self.admin.close()

    def queue(self, c=None):
        q = PostgresQueue(c or self.c)
        self.queues.append(q)
        return q

    def insert(self, **fields):
        defaults = {
            "source_instance_id": "instance-a",
            "source_type": "http",
            "source_file_key": uuid.uuid4().hex,
            "source_ref": Jsonb({"mapping_id": "test", "raw_id": str(uuid.uuid4())}),
            "requested": True,
        }
        defaults.update(fields)
        return str(
            self.admin.execute(
                sql.SQL("INSERT INTO {} ({}) VALUES ({}) RETURNING id").format(
                    self.table,
                    sql.SQL(",").join(map(sql.Identifier, defaults)),
                    sql.SQL(",").join(sql.Placeholder() for _ in defaults),
                ),
                list(defaults.values()),
            ).fetchone()[0]
        )

    def test_only_requested_due_rows_in_this_instance_are_claimed(self):
        expected = self.insert()
        self.insert(requested=False)
        self.insert(source_instance_id="instance-b")
        self.insert(source_type="jira")
        self.insert(next_retry_at="2999-01-01")
        q = self.queue()
        q.begin()
        w = q.claim()
        self.assertEqual(expected, w.id)
        self.assertIsNone(q.claim())
        row = self.admin.execute(
            sql.SQL("SELECT status,attempt_count,s3_uri,processing_token FROM {} WHERE id=%s").format(self.table),
            (w.id,),
        ).fetchone()
        self.assertEqual(("processing", 1, None), row[:3])
        self.assertEqual(w.token, str(row[3]))

    def test_concurrent_source_job_is_blocked_by_session_lock(self):
        q = self.queue()
        q.begin()
        with self.assertRaises(AttachmentError) as e:
            self.queue().begin()
        self.assertEqual("SOURCE_BUSY", e.exception.code)

    def test_snapshot_excludes_requests_added_after_start(self):
        q = self.queue()
        q.begin()
        self.insert()
        self.assertIsNone(q.claim())

    def test_uploaded_rows_are_skipped(self):
        self.insert(status="uploaded", processing_token=uuid.uuid4(), s3_uri="s3://test/file", uploaded_at="2026-01-01")
        q = self.queue()
        q.begin()
        self.assertIsNone(q.claim())

    def test_failed_claim_is_not_reclaimed_in_same_snapshot(self):
        self.insert()
        q = self.queue()
        q.begin()
        w = q.claim()
        q.fail(w, AttachmentError("DOWNLOAD_FAILED"))
        self.assertIsNone(q.claim())
        row = self.admin.execute(
            sql.SQL("SELECT status,last_error_code,next_retry_at FROM {} WHERE id=%s").format(self.table), (w.id,)
        ).fetchone()
        self.assertEqual(("failed", "DOWNLOAD_FAILED"), row[:2])
        self.assertIsNotNone(row[2])

    def test_old_processing_token_cannot_update_new_attempt(self):
        self.insert()
        q = self.queue()
        q.begin()
        w = q.claim()
        with self.assertRaises(AttachmentError):
            q.fail(replace(w, token=str(uuid.uuid4())), AttachmentError("BAD"))
        self.assertEqual(
            "processing",
            self.admin.execute(sql.SQL("SELECT status FROM {} WHERE id=%s").format(self.table), (w.id,)).fetchone()[0],
        )

    def test_crash_recovery_requires_reconciliation_and_preserves_token(self):
        self.insert()
        q = self.queue()
        q.begin()
        w = q.claim()
        q.close()
        self.queues.remove(q)
        with self.assertRaises(AttachmentError) as e:
            self.queue().begin()
        self.assertEqual("RECOVERY_REQUIRED", e.exception.code)
        row = self.admin.execute(
            sql.SQL("SELECT processing_token,status FROM {} WHERE id=%s").format(self.table), (w.id,)
        ).fetchone()
        self.assertEqual(w.token, str(row[0]))
        self.assertEqual("processing", row[1])

    def test_peek_previews_the_files_claim_takes_next_without_claiming_them(self):
        refs = [{"mapping_id": "test", "raw_id": str(uuid.uuid4())} for _ in range(3)]
        ids = [self.insert(source_ref=Jsonb(ref)) for ref in refs]
        q = self.queue()
        q.begin()
        self.assertEqual(refs[:2], q.peek(2))
        self.assertEqual(refs, q.peek(10))
        statuses = self.admin.execute(
            sql.SQL("SELECT DISTINCT status, attempt_count FROM {}").format(self.table)
        ).fetchall()
        self.assertEqual([("pending", 0)], statuses)
        self.assertEqual(ids, [q.claim().id for _ in refs])
        self.assertEqual([], q.peek(10))

    def test_peek_applies_the_same_filters_as_claim(self):
        expected = {"mapping_id": "test", "raw_id": str(uuid.uuid4())}
        self.insert(source_ref=Jsonb(expected))
        self.insert(requested=False)
        self.insert(source_instance_id="instance-b")
        self.insert(source_type="jira")
        self.insert(next_retry_at="2999-01-01")
        self.insert(status="blocked")
        q = self.queue()
        q.begin()
        self.assertEqual([expected], q.peek(10))
        self.insert()
        self.assertEqual([expected], q.peek(10))
        q.claim()
        self.assertEqual([], q.peek(10))
        self.assertIsNone(q.claim())

    def test_cdk_preview_returns_identity_without_claiming(self):
        reference = {"mapping_id": "test", "raw_id": str(uuid.uuid4())}
        expected = self.insert(source_ref=Jsonb(reference))
        q = self.queue()
        q.begin()
        preview = q.preview(1)
        self.assertEqual(expected, preview[0].id)
        self.assertEqual(reference, preview[0].source_ref)
        self.assertIsNotNone(preview[0].created_at.tzinfo)
        row = self.admin.execute(
            sql.SQL("SELECT status,attempt_count FROM {} WHERE id=%s").format(self.table), (expected,)
        ).fetchone()
        self.assertEqual(("pending", 0), row)

    def test_claim_by_id_never_claims_a_different_file(self):
        first, second = self.insert(), self.insert()
        q = self.queue()
        q.begin()
        self.assertEqual(second, q.claim(second).id)
        self.assertIsNone(q.claim(second))
        self.assertIsNone(q.claim(str(uuid.uuid4())))
        self.assertEqual(first, q.claim(first).id)

    def test_claim_by_id_keeps_instance_requested_and_retry_filters(self):
        due = self.insert()
        excluded = [
            self.insert(source_instance_id="instance-b"),
            self.insert(requested=False),
            self.insert(next_retry_at="2999-01-01"),
            self.insert(status="blocked"),
        ]
        q = self.queue()
        q.begin()
        for attachment_id in excluded:
            self.assertIsNone(q.claim(attachment_id))
        self.assertEqual(due, q.claim(due).id)

    def test_cdk_preview_refuses_invalid_limits(self):
        q = self.queue()
        q.begin()
        for limit in (True, 0, -1, "1"):
            with self.subTest(limit=limit), self.assertRaises(AttachmentError):
                q.preview(limit)

    def test_cli_continues_after_file_nine_http_failure_and_persists_queue_results(self):
        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(thread.join)
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        Handler.calls = []
        metadata_table = sql.Identifier(self.schema, "metadata")
        self.admin.execute(
            sql.SQL("CREATE TABLE {} (_airbyte_raw_id uuid PRIMARY KEY, fields jsonb)").format(metadata_table)
        )
        attachments = []
        for index in range(10):
            raw_id = str(uuid.uuid4())
            path = "/always-fail" if index == 8 else "/file"
            item = {
                "id": str(index),
                "version": "v1",
                "url": f"http://localhost:{server.server_port}" + path,
                "size": len(CONTENT),
            }
            self.admin.execute(
                sql.SQL("INSERT INTO {} VALUES (%s,%s)").format(metadata_table), (raw_id, Jsonb({"file": item}))
            )
            attachments.append(
                self.insert(
                    source_file_key=f"http:{index}:v1",
                    source_ref=Jsonb({"mapping_id": "test", "raw_id": raw_id}),
                    created_at=f"2026-01-01 00:00:{index:02d}+00",
                )
            )
        registry = {
            "version": 1,
            "mappings": {
                "test": {
                    "source_type": "http",
                    "schema": self.schema,
                    "table": "metadata",
                    "raw_id_column": "_airbyte_raw_id",
                    "columns": ["fields"],
                    "attachment_path": "/fields/file",
                    "reader_mapping": None,
                }
            },
        }
        connector = Path(__file__).resolve().parents[1]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            configuration, catalog = root / "config.json", root / "catalog.json"
            configuration.write_text(
                json.dumps(
                    config(
                        database={"dsn": self.dsn, "schema": self.schema},
                        source_instance_id="instance-a",
                        mappings=registry,
                    )
                )
            )
            catalog.write_text(json.dumps(ConfiguredAirbyteCatalogSerializer.dump(configured_catalog())))
            completed = subprocess.run(
                [
                    str(connector / ".venv/bin/source-attachment"),
                    "read",
                    "--config",
                    str(configuration),
                    "--catalog",
                    str(catalog),
                ],
                env={**os.environ, "AIRBYTE_STAGING_DIRECTORY": directory},
                capture_output=True,
                text=True,
                timeout=30,
            )
            self.assertEqual(0, completed.returncode, completed.stdout + completed.stderr)
            messages = [json.loads(line) for line in completed.stdout.splitlines() if line.strip()]
        records = [message["record"] for message in messages if message["type"] == "RECORD"]
        self.assertEqual(9, len(records))
        self.assertEqual(attachments[-1], records[-1]["data"]["attachment_row_id"])
        self.assertFalse(any("error" in message.get("trace", {}) for message in messages))
        log_messages = [message["log"]["message"] for message in messages if message["type"] == "LOG"]
        file_events = [
            json.loads(message.split(" ", 1)[1])
            for message in log_messages
            if message.startswith("DI_ATTACHMENT_FILE_ERROR ")
        ]
        self.assertEqual(1, len(file_events))
        self.assertEqual(attachments[8], file_events[0]["attachment_id"])
        self.assertEqual("DOWNLOAD_HTTP_503", file_events[0]["code"])
        self.assertEqual("failed", file_events[0]["status"])
        self.assertNotIn("PRIVATE", "\n".join(log_messages))
        summaries = [
            json.loads(message.split(" ", 1)[1])
            for message in log_messages
            if message.startswith("DI_ATTACHMENT_ATTEMPT_SUMMARY ")
        ]
        self.assertEqual([{"schema_version": 1, "file_error_count": 1, "outcome": "completed"}], summaries)
        self.assertEqual(2, sum(path == "/always-fail" for path, _ in Handler.calls))
        rows = self.admin.execute(
            sql.SQL(
                "SELECT id,status,attempt_count,next_retry_at,processing_token,last_error_code FROM {} ORDER BY created_at,id"
            ).format(self.table)
        ).fetchall()
        self.assertEqual(["processing"] * 8 + ["failed", "processing"], [row[1] for row in rows])
        self.assertTrue(all(row[2] == 1 for row in rows))
        self.assertIsNotNone(rows[8][3])
        self.assertTrue(all(row[4] is not None for row in rows))
        self.assertEqual("DOWNLOAD_HTTP_503", rows[8][5])


@unittest.skipUnless(
    os.environ.get("ATTACHMENT_TEST_DSN"), "Set ATTACHMENT_TEST_DSN to an isolated local test database"
)
class ResolverQueryIntegrationTests(unittest.TestCase):
    """The prefetch query against a real table whose raw ID is VARCHAR, as the destination writes it."""

    def setUp(self):
        self.schema = "resolver_test_" + uuid.uuid4().hex[:12]
        self.conn = psycopg.connect(os.environ["ATTACHMENT_TEST_DSN"], autocommit=True, row_factory=dict_row)
        self.conn.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(self.schema)))
        self.table = sql.Identifier(self.schema, "issues")
        self.conn.execute(
            sql.SQL('CREATE TABLE {} ("_airbyte_raw_id" varchar NOT NULL, fields jsonb NOT NULL)').format(self.table)
        )
        self.conn.execute(sql.SQL('CREATE INDEX idx_raw_id ON {} (("_airbyte_raw_id"::uuid))').format(self.table))
        self.ids = [str(uuid.uuid4()) for _ in range(3)]
        for i, raw in enumerate(self.ids):
            attachments = [{"id": f"{i}-{n}", "url": "https://example.com/f"} for n in range(i + 1)]
            self.conn.execute(
                sql.SQL("INSERT INTO {} VALUES (%s, %s)").format(self.table), (raw, Jsonb({"attachments": attachments}))
            )
        mappings = {
            "version": 1,
            "mappings": {
                "issues": {
                    "source_type": "http",
                    "schema": self.schema,
                    "table": "issues",
                    "raw_id_column": "_airbyte_raw_id",
                    "columns": ["fields"],
                    "attachment_path": "/fields/attachments",
                    "reader_mapping": None,
                }
            },
        }
        config = Config.parse(
            {
                "database": {"dsn": os.environ["ATTACHMENT_TEST_DSN"]},
                "source_instance_id": "instance-a",
                "source_type": "http",
                "authentication": {"type": "none"},
                "allowed_hosts": ["example.com"],
            }
        )
        self.resolver = RecordResolver(config, self.conn, mappings)

    def tearDown(self):
        self.resolver.close()
        self.conn.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(self.schema)))
        self.conn.close()

    def work(self, raw, index):
        from source_attachment.queue import Work

        return Work(
            str(uuid.uuid4()),
            str(uuid.uuid4()),
            "http:x:v1",
            {"mapping_id": "issues", "raw_id": raw, "item_index": index},
        )

    def test_prefetch_serves_each_file_from_one_query_and_reports_missing_records(self):
        missing = str(uuid.uuid4())
        refs = [{"mapping_id": "issues", "raw_id": raw, "item_index": 0} for raw in [*self.ids, missing]]
        refs.append({"mapping_id": "issues", "raw_id": self.ids[2], "item_index": 2})
        self.resolver.prefetch(refs)
        self.assertEqual(set(self.ids) | {missing}, {raw for _, raw in self.resolver.rows})
        self.assertEqual("0-0", self.resolver.resolve(self.work(self.ids[0], 0))["id"])
        self.assertEqual("1-0", self.resolver.resolve(self.work(self.ids[1], 0))["id"])
        self.assertEqual("2-0", self.resolver.resolve(self.work(self.ids[2], 0))["id"])
        self.assertEqual("2-2", self.resolver.resolve(self.work(self.ids[2], 2))["id"])
        with self.assertRaises(AttachmentMetadataError) as e:
            self.resolver.resolve(self.work(missing, 0))
        self.assertEqual("SOURCE_RECORD_MISSING", e.exception.code)

    def test_a_single_lookup_without_prefetch_uses_the_same_uuid_comparison(self):
        self.assertEqual("1-1", self.resolver.resolve(self.work(self.ids[1], 1))["id"])

    def test_both_lookups_use_the_raw_id_expression_index(self):
        self.conn.execute(
            sql.SQL("INSERT INTO {} SELECT gen_random_uuid()::text, '{{}}' FROM generate_series(1,20000)").format(
                self.table
            )
        )
        self.conn.execute(sql.SQL("ANALYZE {}").format(self.table))
        for wanted in ([self.ids[0]], [self.ids[0], self.ids[1]]):
            query = sql.SQL('EXPLAIN SELECT fields FROM {} WHERE "_airbyte_raw_id"::uuid = ANY(%s::uuid[])').format(
                self.table
            )
            plan = "\n".join(next(iter(r.values())) for r in self.conn.execute(query, (wanted,)).fetchall())
            self.assertIn("idx_raw_id", plan)
