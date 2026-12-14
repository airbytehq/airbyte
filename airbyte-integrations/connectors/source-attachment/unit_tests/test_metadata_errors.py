"""Classify errors using typed metadata evidence, not provider message matching."""

import copy
import unittest
from unittest.mock import MagicMock

import psycopg
from airbyte_cdk.models import FailureType
from airbyte_secure_codec.reader import RowDecryptionError, RowKeyAccessError, RowOperationError
from source_attachment.config import Config
from source_attachment.errors import AttachmentFatalError, AttachmentMetadataError
from source_attachment.queue import Work
from source_attachment.resolver import RecordResolver
from test_source import ROW, TOKEN, config

MAPPINGS = {
    "version": 1,
    "mappings": {
        "test": {
            "source_type": "http",
            "schema": "metadata",
            "table": "issues",
            "raw_id_column": "_airbyte_raw_id",
            "columns": ["fields"],
            "attachment_path": "/fields/attachment",
            "reader_mapping": None,
        }
    },
}
REFERENCE = {"mapping_id": "test", "raw_id": ROW, "item_index": 0}
PRIVATE = "PRIVATE-URL-CREDENTIAL-AND-PLAINTEXT"


class MetadataErrorTests(unittest.TestCase):
    def setUp(self):
        self.connection = MagicMock()
        self.row = {"_airbyte_raw_id": ROW, "fields": {"attachment": [{"id": "file"}]}}
        self.connection.execute.return_value.fetchall.return_value = [self.row]
        self.work = Work(ROW, TOKEN, "http:file:v1", REFERENCE)

    def resolver(self, decryptor=None):
        mappings = copy.deepcopy(MAPPINGS)
        factory = None
        if decryptor is not None:
            mappings["mappings"]["test"]["reader_mapping"] = {
                "version": 2,
                "raw_id_column": "_airbyte_raw_id",
                "fields": [{"column": "fields"}],
            }
            factory = MagicMock(return_value=decryptor)
        resolver = RecordResolver(Config.parse(config()), self.connection, mappings, decryptor_factory=factory)
        self.addCleanup(resolver.close)
        return resolver

    def test_missing_record_and_attachment_are_file_local(self):
        self.connection.execute.return_value.fetchall.return_value = []
        resolver = self.resolver()
        with self.assertRaises(AttachmentMetadataError) as raised:
            resolver.resolve(self.work)
        self.assertEqual("SOURCE_RECORD_MISSING", raised.exception.code)
        self.assertTrue(raised.exception.blocked)
        self.connection.execute.return_value.fetchall.return_value = [{"_airbyte_raw_id": ROW, "fields": {}}]
        with self.assertRaises(AttachmentMetadataError) as raised:
            resolver.resolve(self.work)
        self.assertEqual("ATTACHMENT_NOT_FOUND", raised.exception.code)

    def test_invalid_mapping_is_fatal_before_reading_any_row(self):
        with self.assertRaises(AttachmentFatalError) as raised:
            RecordResolver(Config.parse(config()), self.connection, {"version": True, "mappings": {}})
        self.assertEqual("INVALID_MAPPING", raised.exception.code)
        self.assertEqual(FailureType.config_error, raised.exception.failure_type)
        self.connection.execute.assert_not_called()

    def test_bad_reference_is_file_local_and_does_not_execute_sql(self):
        resolver = self.resolver()
        for reference in ({"mapping_id": "unknown", "raw_id": ROW}, {**REFERENCE, "raw_id": "invalid"}):
            with self.subTest(reference=reference), self.assertRaises(AttachmentMetadataError) as raised:
                resolver.resolve(Work(ROW, TOKEN, "key", reference))
            self.assertEqual("INVALID_REFERENCE", raised.exception.code)
        self.connection.execute.assert_not_called()

    def test_database_errors_are_fatal_at_check_prefetch_and_single_read(self):
        cases = [
            (psycopg.OperationalError(PRIVATE), "SOURCE_OPERATION_FAILED", FailureType.transient_error),
            (psycopg.ProgrammingError(PRIVATE), "INVALID_MAPPING", FailureType.config_error),
        ]
        for cause, code, failure_type in cases:
            for operation in ("check", "prefetch", "resolve"):
                with self.subTest(operation=operation, code=code):
                    resolver = self.resolver()
                    self.connection.execute.side_effect = cause
                    with self.assertRaises(AttachmentFatalError) as raised:
                        if operation == "check":
                            resolver.check()
                        elif operation == "prefetch":
                            resolver.prefetch([REFERENCE])
                        else:
                            resolver.resolve(self.work)
                    self.assertEqual(code, raised.exception.code)
                    self.assertEqual(failure_type, raised.exception.failure_type)
                    self.assertNotIn(PRIVATE, str(raised.exception))

    def test_bad_row_data_is_distinct_from_key_provider_and_unknown_failures(self):
        cases = [
            (RowDecryptionError(), AttachmentMetadataError, None),
            (RowKeyAccessError("UNAVAILABLE"), AttachmentFatalError, FailureType.transient_error),
            (RowKeyAccessError("PERMISSION_DENIED"), AttachmentFatalError, FailureType.config_error),
            (RowKeyAccessError("CRYPTO_FAILURE"), AttachmentFatalError, FailureType.system_error),
            (RowOperationError(), AttachmentFatalError, FailureType.system_error),
            (RuntimeError(PRIVATE), AttachmentFatalError, FailureType.system_error),
        ]
        for cause, error_type, failure_type in cases:
            with self.subTest(cause=type(cause).__name__, failure_type=failure_type):
                decryptor = MagicMock()
                decryptor.decrypt_document.side_effect = cause
                resolver = self.resolver(decryptor)
                with self.assertRaises(error_type) as raised:
                    resolver.resolve(self.work)
                if failure_type is not None:
                    self.assertEqual(failure_type, raised.exception.failure_type)
                self.assertNotIn(PRIVATE, str(raised.exception))

    def test_failed_siblings_release_their_prefetch_cache_without_plaintext_fallback(self):
        decryptor = MagicMock()
        decryptor.decrypt_document.side_effect = RowDecryptionError()
        resolver = self.resolver(decryptor)
        resolver.prefetch([REFERENCE, REFERENCE])
        for _ in range(2):
            with self.assertRaises(AttachmentMetadataError):
                resolver.resolve(self.work)
        self.assertEqual({}, resolver.rows)
        self.assertEqual({}, resolver.uses)
        self.assertEqual({}, resolver.documents)
        self.assertEqual(2, decryptor.decrypt_document.call_count)


if __name__ == "__main__":
    unittest.main()
