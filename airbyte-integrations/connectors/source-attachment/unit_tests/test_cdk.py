"""Exercise the actual CDK entrypoint and file loop without external services."""

import json
import os
import subprocess
import tempfile
import unittest
from datetime import UTC, datetime, timedelta
from pathlib import Path
from unittest.mock import MagicMock, patch
from uuid import uuid4

from airbyte_cdk import AirbyteEntrypoint
from airbyte_cdk.models import FailureType
from airbyte_cdk.models.airbyte_protocol_serializers import AirbyteMessageSerializer, ConfiguredAirbyteCatalogSerializer
from airbyte_cdk.sources.file_based.file_based_source import FileBasedSource
from airbyte_cdk.sources.file_based.stream import DefaultFileBasedStream
from airbyte_cdk.utils.traced_exception import AirbyteTracedException
from airbyte_secure_codec.reader import RowDecryptionError, RowKeyAccessError
from source_attachment.config import AttachmentError
from source_attachment.cursor import AttachmentCursor
from source_attachment.diagnostics import ATTEMPT_STARTED, ATTEMPT_SUMMARY, FILE_ERROR
from source_attachment.errors import AttachmentDownloadError, AttachmentFatalError
from source_attachment.queue import PendingFile, Work
from source_attachment.source import SourceAttachment
from source_attachment.spec import SCHEMA
from source_attachment.stream import AttachmentStream
from source_attachment.stream_reader import AttachmentStreamReader
from test_diagnostics import parse_diagnostic_records
from test_source import config, configured_catalog


class CdkTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.staging = self.directory.name
        self.environment = patch.dict(os.environ, {"AIRBYTE_STAGING_DIRECTORY": self.staging})
        self.environment.start()
        self.addCleanup(self.environment.stop)
        self.config = config()
        self.catalog = configured_catalog()
        self.queue = MagicMock()
        self.queue.preview.return_value = []
        self.resolver = MagicMock()
        self.resolver.resolve.return_value = {
            "id": "id",
            "version": "v1",
            "url": "http://localhost/private-file",
            "size": 3,
        }
        self.reader = AttachmentStreamReader(
            queue_factory=MagicMock(return_value=self.queue),
            resolver_factory=MagicMock(return_value=self.resolver),
            transport_factory=MagicMock(),
        )
        self.source = SourceAttachment(config=self.config, catalog=self.catalog, reader=self.reader)
        self.path = Path(self.staging) / "payload.ready"
        self.path.write_bytes(b"abc")
        self.download = patch("source_attachment.stream_reader.download_file", return_value=(self.path, 3, "a" * 64))
        self.download_mock = self.download.start()
        self.addCleanup(self.download.stop)

    def select_files(self, count):
        works = [Work(str(uuid4()), str(uuid4()), "http:id:v1", {"raw_id": str(i)}) for i in range(count)]
        self.queue.preview.return_value = [
            PendingFile(work.id, datetime(2026, 1, 1, tzinfo=UTC) + timedelta(seconds=i), work.source_ref)
            for i, work in enumerate(works)
        ]
        by_id = {work.id: work for work in works}
        self.queue.claim.side_effect = by_id.get
        return works

    def read(self, state=None):
        return [
            AirbyteMessageSerializer.dump(message)
            for message in self.source.read(self.source.logger, self.config, self.catalog, state)
        ]

    def invoke_entrypoint(self, command, state=None):
        root = Path(self.directory.name)
        configuration = root / "config.json"
        configuration.write_text(json.dumps(self.config))
        args = [command, "--config", str(configuration)]
        if command == "read":
            catalog = root / "catalog.json"
            catalog.write_text(json.dumps(ConfiguredAirbyteCatalogSerializer.dump(self.catalog)))
            args.extend(["--catalog", str(catalog)])
        if state is not None:
            state_file = root / "state.json"
            state_file.write_text(json.dumps(state))
            args.extend(["--state", str(state_file)])
        entrypoint = AirbyteEntrypoint(self.source)
        return [json.loads(message) for message in entrypoint.run(entrypoint.parse_args(args))]

    def test_framework_owns_the_file_read_loop(self):
        self.assertIsInstance(self.source, FileBasedSource)
        self.assertIs(AttachmentStream.read_records_from_slice, DefaultFileBasedStream.read_records_from_slice)
        self.assertIsInstance(self.source.streams(self.config)[0].cursor, AttachmentCursor)

    def test_real_entrypoint_preserves_the_record_wire_contract(self):
        work = self.select_files(1)[0]
        messages = self.invoke_entrypoint("read")
        records = [message["record"] for message in messages if message["type"] == "RECORD"]
        self.assertEqual(1, len(records))
        self.assertEqual(
            {
                "attachment_row_id": work.id,
                "processing_token": work.token,
                "bytes": 3,
                "sha256": "a" * 64,
            },
            records[0]["data"],
        )
        reference = records[0]["file_reference"]
        self.assertEqual(str(self.path), reference["staging_file_url"])
        self.assertEqual(f"attachments/{work.id}/{work.token}.bin", reference["source_file_relative_path"])
        self.queue.fail.assert_not_called()
        self.queue.close.assert_called_once()
        self.resolver.close.assert_called_once()

    def test_check_and_discover_do_not_claim_or_preview_or_download(self):
        for command in ("check", "discover"):
            with self.subTest(command=command):
                messages = self.invoke_entrypoint(command)
                if command == "check":
                    self.assertEqual("SUCCEEDED", messages[-1]["connectionStatus"]["status"])
                else:
                    stream = messages[-1]["catalog"]["streams"][0]
                    self.assertEqual(SCHEMA, stream["json_schema"])
                    self.assertEqual(["full_refresh"], stream["supported_sync_modes"])
                    self.assertTrue(stream["is_file_based"])
        self.queue.begin.assert_not_called()
        self.queue.preview.assert_not_called()
        self.queue.claim.assert_not_called()
        self.reader.transport_factory.assert_not_called()

    def test_completed_airbyte_state_does_not_hide_requested_queue_files(self):
        self.select_files(1)
        state = [
            {
                "type": "STREAM",
                "stream": {
                    "stream_descriptor": {"name": "attachments"},
                    "stream_state": {"__ab_full_refresh_sync_complete": True, "history": {"old": "2026-01-01"}},
                },
            }
        ]
        messages = self.invoke_entrypoint("read", state)
        self.assertEqual(1, sum(message["type"] == "RECORD" for message in messages))
        self.queue.claim.assert_called_once()

    def test_empty_queue_finishes_without_claiming_a_file(self):
        with self.assertLogs("airbyte", level="INFO") as captured:
            messages = self.invoke_entrypoint("read")
        self.assertFalse(any(message["type"] == "RECORD" for message in messages))
        statuses = [
            message["trace"]["stream_status"]["status"]
            for message in messages
            if "stream_status" in message.get("trace", {})
        ]
        self.assertEqual(["STARTED", "COMPLETE"], statuses)
        self.queue.claim.assert_not_called()
        self.queue.close.assert_called_once()
        self.assertEqual(
            [
                (ATTEMPT_STARTED, {"schema_version": 1}),
                (ATTEMPT_SUMMARY, {"schema_version": 1, "file_error_count": 0, "outcome": "completed"}),
            ],
            parse_diagnostic_records(captured.records),
        )

    def test_old_cursor_cannot_change_queue_eligibility_or_mark_uploaded(self):
        stream = self.source.streams(self.config)[0]
        cursor = stream.cursor
        cursor.set_initial_state({"history": {"file": "2026-01-01"}})
        cursor.add_file(object())
        self.assertEqual({"queue_managed": True}, cursor.get_state())
        rows = [object(), object()]
        self.assertIs(rows, cursor.get_files_to_sync(rows, self.source.logger))
        self.queue.claim.assert_not_called()
        self.queue.fail.assert_not_called()

    def test_file_nine_timeout_is_saved_and_cdk_continues_with_file_ten(self):
        works = self.select_files(10)
        success = (self.path, 3, "a" * 64)
        self.download_mock.side_effect = [*[success] * 8, AttachmentDownloadError("DOWNLOAD_TIMEOUT"), success]
        with self.assertLogs("airbyte", level="INFO") as captured:
            messages = self.read()
        self.assertEqual(10, self.queue.claim.call_count)
        self.queue.fail.assert_called_once()
        self.assertEqual(works[8], self.queue.fail.call_args.args[0])
        self.assertIsInstance(self.queue.fail.call_args.args[1], AttachmentDownloadError)
        records = [message["record"] for message in messages if message["type"] == "RECORD"]
        self.assertEqual(9, len(records))
        self.assertEqual(works[9].id, records[-1]["data"]["attachment_row_id"])
        errors = [message["trace"]["error"] for message in messages if "error" in message.get("trace", {})]
        self.assertEqual([], errors)
        statuses = [
            message["trace"]["stream_status"]["status"]
            for message in messages
            if "stream_status" in message.get("trace", {})
        ]
        self.assertEqual(["STARTED", "RUNNING", "COMPLETE"], statuses)
        self.queue.close.assert_called_once()
        events = parse_diagnostic_records(captured.records)
        self.assertEqual([ATTEMPT_STARTED, FILE_ERROR, ATTEMPT_SUMMARY], [marker for marker, _ in events])
        self.assertEqual(works[8].id, events[1][1]["attachment_id"])
        self.assertEqual("failed", events[1][1]["status"])
        self.assertEqual({"schema_version": 1, "file_error_count": 1, "outcome": "completed"}, events[-1][1])

    def test_unknown_exception_is_sanitized_before_cdk_logs_it(self):
        self.select_files(1)
        self.resolver.resolve.side_effect = RuntimeError("PRIVATE-DATABASE-CONNECTION-STRING")
        messages = []
        with self.assertLogs("airbyte", level="ERROR") as captured, self.assertRaises(AirbyteTracedException):
            for message in self.source.read(self.source.logger, self.config, self.catalog):
                messages.append(AirbyteMessageSerializer.dump(message))
        self.assertNotIn("PRIVATE-DATABASE-CONNECTION-STRING", json.dumps(messages))
        self.assertNotIn("PRIVATE-DATABASE-CONNECTION-STRING", "\n".join(captured.output))

    def test_failed_persistence_stops_the_stream_and_closes_resources(self):
        self.select_files(2)
        self.download_mock.side_effect = AttachmentDownloadError("DOWNLOAD_TIMEOUT")
        self.queue.fail.side_effect = RuntimeError("PRIVATE-SQL")
        with self.assertLogs("airbyte", level="INFO") as captured, self.assertRaises(AirbyteTracedException):
            self.read()
        self.queue.claim.assert_called_once()
        self.queue.close.assert_called_once()
        self.resolver.close.assert_called_once()
        events = parse_diagnostic_records(captured.records)
        self.assertEqual([ATTEMPT_STARTED, ATTEMPT_SUMMARY], [marker for marker, _ in events])
        self.assertEqual("stopped", events[-1][1]["outcome"])
        self.assertEqual(0, events[-1][1]["file_error_count"])
        self.assertNotIn("PRIVATE-SQL", "\n".join(captured.output))

    def test_staging_failure_keeps_claim_for_di_reconciliation_and_stops_the_stream(self):
        self.select_files(2)
        self.download_mock.side_effect = AttachmentFatalError("STAGING_IO_FAILED", FailureType.system_error)
        messages = []
        with self.assertRaises(AirbyteTracedException):
            for message in self.source.read(self.source.logger, self.config, self.catalog):
                messages.append(AirbyteMessageSerializer.dump(message))
        self.queue.claim.assert_called_once()
        self.queue.fail.assert_not_called()
        errors = [message["trace"]["error"] for message in messages if "error" in message.get("trace", {})]
        self.assertEqual("system_error", errors[0]["failure_type"])
        self.queue.close.assert_called_once()
        self.resolver.close.assert_called_once()

    def test_preview_failure_never_claims_a_file(self):
        self.queue.preview.side_effect = RuntimeError("PRIVATE-SQL")
        with self.assertRaises(AirbyteTracedException):
            self.read()
        self.queue.claim.assert_not_called()
        self.queue.close.assert_called_once()

    def test_queue_open_failure_releases_its_connection(self):
        self.queue.begin.side_effect = AttachmentError("SOURCE_BUSY")
        with self.assertRaises(AttachmentFatalError) as raised:
            self.read()
        self.assertEqual(FailureType.transient_error, raised.exception.failure_type)
        self.queue.close.assert_called_once()
        self.reader.resolver_factory.assert_not_called()

    def test_claim_does_not_silently_switch_to_another_file(self):
        works = self.select_files(2)
        self.queue.claim.side_effect = None
        self.queue.claim.return_value = None
        with self.assertRaises(AirbyteTracedException):
            self.read()
        self.queue.claim.assert_called_once_with(works[0].id)
        self.queue.fail.assert_not_called()

    def test_installed_spec_command_emits_jsonl_through_cdk(self):
        executable = Path(__file__).resolve().parents[1] / ".venv/bin/source-attachment"
        completed = subprocess.run([str(executable), "spec"], capture_output=True, text=True, timeout=30, check=True)
        messages = [json.loads(line) for line in completed.stdout.splitlines() if line.strip()]
        specifications = [message["spec"] for message in messages if message["type"] == "SPEC"]
        self.assertEqual(1, len(specifications))
        self.assertTrue(
            specifications[0]["connectionSpecification"]["properties"]["database"]["properties"]["dsn"][
                "airbyte_secret"
            ]
        )

    def test_fatal_read_via_installed_entrypoint_exits_nonzero_with_safe_trace(self):
        root = Path(self.directory.name)
        configuration, catalog = root / "config.json", root / "catalog.json"
        configuration.write_text(json.dumps(self.config))
        invalid_catalog = ConfiguredAirbyteCatalogSerializer.dump(self.catalog)
        invalid_catalog["streams"][0]["include_files"] = False
        catalog.write_text(json.dumps(invalid_catalog))
        executable = Path(__file__).resolve().parents[1] / ".venv/bin/source-attachment"
        completed = subprocess.run(
            [str(executable), "read", "--config", str(configuration), "--catalog", str(catalog)],
            capture_output=True,
            text=True,
            timeout=30,
        )
        self.assertNotEqual(0, completed.returncode)
        messages = [json.loads(line) for line in completed.stdout.splitlines() if line.strip()]
        errors = [message["trace"]["error"] for message in messages if "error" in message.get("trace", {})]
        self.assertEqual(1, len(errors))
        self.assertEqual("Attachment processing failed (FILE_TRANSFER_REQUIRED)", errors[0]["message"])
        self.assertNotIn("PRIVATE-TEST-TOKEN", completed.stdout + completed.stderr)

    def test_record_serialization_failure_is_fatal_instead_of_being_skipped_by_cdk(self):
        self.select_files(2)
        with (
            patch("source_attachment.stream_reader.AttachmentRecordData", side_effect=RuntimeError("PRIVATE-DATA")),
            self.assertRaises(AirbyteTracedException),
        ):
            self.read()
        self.queue.claim.assert_called_once()
        self.queue.fail.assert_not_called()
        self.queue.close.assert_called_once()

    def test_metadata_prefetch_stays_bounded_when_cdk_lists_more_than_one_group(self):
        self.select_files(101)
        messages = self.read()
        self.assertEqual(101, sum(message["type"] == "RECORD" for message in messages))
        self.assertEqual([100, 1], [len(call.args[0]) for call in self.resolver.prefetch.call_args_list])
        self.assertEqual(101, self.queue.claim.call_count)

    def test_key_provider_failure_leaves_claim_processing_for_di_reconciliation(self):
        self.select_files(2)
        self.resolver.resolve.side_effect = RowKeyAccessError("PERMISSION_DENIED")
        messages = []
        with self.assertRaises(AirbyteTracedException):
            for message in self.source.read(self.source.logger, self.config, self.catalog):
                messages.append(AirbyteMessageSerializer.dump(message))
        self.queue.claim.assert_called_once()
        self.queue.fail.assert_not_called()
        self.download_mock.assert_not_called()
        errors = [message["trace"]["error"] for message in messages if "error" in message.get("trace", {})]
        self.assertEqual("config_error", errors[0]["failure_type"])
        self.assertEqual("Attachment processing failed (METADATA_DECRYPT_FAILED)", errors[0]["message"])
        self.queue.close.assert_called_once()

    def test_all_bad_metadata_files_are_blocked_and_cdk_completes_without_records(self):
        works = self.select_files(2)
        self.resolver.resolve.side_effect = RowDecryptionError()
        with self.assertLogs("airbyte", level="INFO") as captured:
            messages = self.read()
        self.assertEqual(2, self.queue.claim.call_count)
        self.assertEqual(2, self.queue.fail.call_count)
        error = self.queue.fail.call_args.args[1]
        self.assertEqual("AttachmentMetadataError", type(error).__name__)
        self.assertEqual("METADATA_DECRYPT_FAILED", error.code)
        self.assertTrue(error.blocked)
        self.download_mock.assert_not_called()
        self.assertFalse(any(message["type"] == "RECORD" for message in messages))
        self.assertFalse(any("error" in message.get("trace", {}) for message in messages))
        statuses = [
            message["trace"]["stream_status"]["status"]
            for message in messages
            if "stream_status" in message.get("trace", {})
        ]
        self.assertEqual(["STARTED", "COMPLETE"], statuses)
        events = parse_diagnostic_records(captured.records)
        self.assertEqual(
            [work.id for work in works],
            [payload["attachment_id"] for marker, payload in events if marker == FILE_ERROR],
        )
        self.assertEqual({"schema_version": 1, "file_error_count": 2, "outcome": "completed"}, events[-1][1])

    def test_file_nine_bad_metadata_does_not_prevent_file_ten_from_being_read(self):
        works = self.select_files(10)
        item = self.resolver.resolve.return_value
        self.resolver.resolve.side_effect = [*[item] * 8, RowDecryptionError(), item]
        with self.assertLogs("airbyte", level="INFO") as captured:
            messages = self.read()
        records = [message["record"] for message in messages if message["type"] == "RECORD"]
        self.assertEqual(9, len(records))
        self.assertEqual(works[9].id, records[-1]["data"]["attachment_row_id"])
        self.assertEqual(9, self.download_mock.call_count)
        self.queue.fail.assert_called_once()
        self.assertEqual(works[8], self.queue.fail.call_args.args[0])
        events = parse_diagnostic_records(captured.records)
        self.assertEqual(works[8].id, events[1][1]["attachment_id"])
        self.assertEqual("blocked", events[1][1]["status"])
        self.assertEqual("METADATA_DECRYPT_FAILED", events[1][1]["code"])
        self.assertFalse(any("error" in message.get("trace", {}) for message in messages))

    def test_stopped_summary_precedes_fatal_trace_and_incomplete_after_a_file_error(self):
        self.select_files(3)
        self.download_mock.side_effect = [
            AttachmentDownloadError("DOWNLOAD_TIMEOUT"),
            AttachmentFatalError("STAGING_IO_FAILED", FailureType.system_error),
        ]
        timeline = []
        original = self.source.logger.handle

        def capture(record):
            timeline.append(("log", record.getMessage()))
            original(record)

        with patch.object(self.source.logger, "handle", side_effect=capture), self.assertRaises(AirbyteTracedException):
            for message in self.source.read(self.source.logger, self.config, self.catalog):
                timeline.append(("message", AirbyteMessageSerializer.dump(message)))
        summaries = [
            (index, json.loads(value.split(" ", 1)[1]))
            for index, (kind, value) in enumerate(timeline)
            if kind == "log" and value.startswith(ATTEMPT_SUMMARY + " ")
        ]
        self.assertEqual(1, len(summaries))
        self.assertEqual({"schema_version": 1, "file_error_count": 1, "outcome": "stopped"}, summaries[0][1])
        terminal_messages = [
            index
            for index, (kind, value) in enumerate(timeline)
            if kind == "message" and "error" in value.get("trace", {})
        ]
        self.assertTrue(terminal_messages)
        self.assertLess(summaries[0][0], min(terminal_messages))
        incomplete = []
        for index, (kind, value) in enumerate(timeline):
            if kind != "message":
                continue
            if value.get("trace", {}).get("stream_status", {}).get("status") == "INCOMPLETE":
                incomplete.append(index)
        self.assertTrue(incomplete)
        self.assertLess(summaries[0][0], min(incomplete))
        self.assertEqual(2, self.queue.claim.call_count)
        self.queue.fail.assert_called_once()

    def test_resource_close_failure_does_not_report_normal_completion(self):
        self.select_files(1)
        self.queue.close.side_effect = RuntimeError("PRIVATE-CLOSE-ERROR")
        with self.assertLogs("airbyte", level="INFO") as captured, self.assertRaises(AirbyteTracedException):
            self.read()
        events = parse_diagnostic_records(captured.records)
        self.assertEqual("stopped", events[-1][1]["outcome"])
        self.assertNotIn("PRIVATE-CLOSE-ERROR", "\n".join(captured.output))
        self.assertIsNone(self.reader.queue)
        self.assertIsNone(self.reader.diagnostics)

    def test_cancellation_closes_resources_and_emits_stopped_without_normal_completion(self):
        self.select_files(2)
        self.download_mock.side_effect = KeyboardInterrupt()
        with self.assertLogs("airbyte", level="INFO") as captured, self.assertRaises(KeyboardInterrupt):
            self.read()
        events = parse_diagnostic_records(captured.records)
        self.assertEqual([ATTEMPT_STARTED, ATTEMPT_SUMMARY], [marker for marker, _ in events])
        self.assertEqual("stopped", events[-1][1]["outcome"])
        self.queue.fail.assert_not_called()
        self.queue.close.assert_called_once()
        self.resolver.close.assert_called_once()

    def test_attempt_diagnostics_reset_between_two_reads(self):
        self.select_files(1)
        self.download_mock.side_effect = AttachmentDownloadError("DOWNLOAD_TIMEOUT")
        with self.assertLogs("airbyte", level="INFO") as captured:
            self.read()
            self.queue.preview.return_value = []
            self.read()
        summaries = [
            payload for marker, payload in parse_diagnostic_records(captured.records) if marker == ATTEMPT_SUMMARY
        ]
        self.assertEqual([1, 0], [payload["file_error_count"] for payload in summaries])
        self.assertEqual(["completed", "completed"], [payload["outcome"] for payload in summaries])


if __name__ == "__main__":
    unittest.main()
