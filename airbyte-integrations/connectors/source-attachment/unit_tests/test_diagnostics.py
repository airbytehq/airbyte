"""Exercise public markers using CDK's actual Airbyte LOG formatter."""

import io
import json
import logging
import unittest
from unittest.mock import MagicMock
from uuid import uuid4

from airbyte_cdk.logger import AirbyteLogFormatter
from airbyte_cdk.models.airbyte_protocol_serializers import AirbyteMessageSerializer
from source_attachment.diagnostics import (
    ATTEMPT_STARTED,
    ATTEMPT_SUMMARY,
    FILE_ERROR,
    AttachmentAttemptLogs,
    build_file_error_event,
)
from source_attachment.errors import AttachmentDownloadError, AttachmentFatalError, AttachmentMetadataError
from source_attachment.queue import Work


def parse_diagnostic_records(records):
    events = []
    for record in records:
        marker, separator, payload = record.getMessage().partition(" ")
        if not separator:
            continue
        if marker in {ATTEMPT_STARTED, ATTEMPT_SUMMARY, FILE_ERROR}:
            events.append((marker, json.loads(payload)))
    return events


class DiagnosticTests(unittest.TestCase):
    def setUp(self):
        self.output = io.StringIO()
        self.handler = logging.StreamHandler(self.output)
        self.handler.setFormatter(AirbyteLogFormatter())
        self.logger = logging.getLogger("attachment-diagnostics-test-" + uuid4().hex)
        self.logger.setLevel(logging.INFO)
        self.logger.propagate = False
        self.logger.addHandler(self.handler)
        self.addCleanup(self.logger.removeHandler, self.handler)
        self.addCleanup(self.handler.close)
        self.logs = AttachmentAttemptLogs(self.logger)
        self.work = Work(str(uuid4()), "PRIVATE-TOKEN", "PRIVATE-URL", {"value": "PRIVATE-PLAINTEXT"})

    def messages(self):
        messages = [json.loads(line) for line in self.output.getvalue().splitlines()]
        for message in messages:
            AirbyteMessageSerializer.load(message)
            self.assertEqual("LOG", message["type"])
        return messages

    def test_file_error_is_protocol_log_with_only_public_fields_and_no_stacktrace(self):
        self.logs.start()
        event = build_file_error_event(self.work, AttachmentDownloadError("DOWNLOAD_TIMEOUT"))
        self.logs.report_file_error(event)
        self.logs.finish("completed")
        messages = self.messages()
        self.assertEqual(["INFO", "ERROR", "INFO"], [message["log"]["level"] for message in messages])
        markers = [message["log"]["message"].split(" ", 1) for message in messages]
        self.assertEqual([ATTEMPT_STARTED, FILE_ERROR, ATTEMPT_SUMMARY], [marker for marker, _ in markers])
        self.assertEqual(
            {
                "schema_version": 1,
                "attachment_id": self.work.id,
                "code": "DOWNLOAD_TIMEOUT",
                "message": "File download timed out after retries.",
                "status": "failed",
            },
            json.loads(markers[1][1]),
        )
        self.assertEqual(
            {"schema_version": 1, "file_error_count": 1, "outcome": "completed"}, json.loads(markers[2][1])
        )
        self.assertNotIn("PRIVATE", self.output.getvalue())
        self.assertNotIn("stack_trace", self.output.getvalue())

    def test_blocked_metadata_and_http_denial_have_safe_public_messages(self):
        for error in (
            AttachmentMetadataError("METADATA_DECRYPT_FAILED", blocked=True),
            AttachmentDownloadError("DOWNLOAD_HTTP_403", blocked=True),
        ):
            with self.subTest(code=error.code):
                event = build_file_error_event(self.work, error)
                self.assertEqual("blocked", event["status"])
                self.assertEqual(error.code, event["code"])
                self.assertNotIn("PRIVATE", json.dumps(event))

    def test_untrusted_codes_statuses_and_attachment_ids_are_not_emitted(self):
        cases = [
            (self.work, AttachmentMetadataError("https://PRIVATE-URL")),
            (self.work, AttachmentMetadataError("ATTACHMENT_NOT_FOUND", blocked="PRIVATE-STATUS")),
            (Work("PRIVATE-ID", "token", "key", {}), AttachmentDownloadError("DOWNLOAD_TIMEOUT")),
        ]
        for work, error in cases:
            with self.subTest(code=error.code), self.assertRaises(AttachmentFatalError) as raised:
                build_file_error_event(work, error)
            self.assertNotIn("PRIVATE", str(raised.exception))
        self.assertEqual([], self.messages())

    def test_summary_counts_events_and_is_not_changed_to_completed_after_stop(self):
        self.logs.start()
        event = build_file_error_event(self.work, AttachmentDownloadError("DOWNLOAD_TIMEOUT"))
        self.logs.report_file_error(event)
        self.logs.report_file_error(event)
        self.logs.finish("stopped")
        self.logs.finish("completed")
        messages = self.messages()
        summaries = [
            json.loads(message["log"]["message"].split(" ", 1)[1])
            for message in messages
            if message["log"]["message"].startswith(ATTEMPT_SUMMARY + " ")
        ]
        self.assertEqual([{"schema_version": 1, "file_error_count": 2, "outcome": "stopped"}], summaries)

    def test_logger_failure_does_not_publish_a_complete_summary(self):
        logger = MagicMock()
        logs = AttachmentAttemptLogs(logger)
        logs.start()
        logger.log.side_effect = RuntimeError("PRIVATE-LOGGING-ERROR")
        with self.assertRaises(AttachmentFatalError) as raised:
            logs.report_file_error(build_file_error_event(self.work, AttachmentDownloadError("DOWNLOAD_TIMEOUT")))
        self.assertNotIn("PRIVATE", str(raised.exception))
        self.assertEqual(0, logs.file_error_count)
        logger.log.side_effect = None
        logs.finish("stopped")
        self.assertEqual(2, logger.log.call_count)
        self.assertFalse(logs.finished)
