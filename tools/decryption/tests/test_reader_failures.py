"""Keep row corruption distinct from key access and unexpected reader failures."""

import unittest
from unittest.mock import MagicMock

import tink
from airbyte_secure_codec.kms import OpenBaoError
from airbyte_secure_codec.reader import RowDecryptionError, RowDecryptor, RowKeyAccessError, RowOperationError
from google.api_core import exceptions
from google.auth.exceptions import DefaultCredentialsError
from test_reader import MAPPING, RAW_ID, REGISTRY, encrypted, keyset_for
from tink import aead

PRIVATE = "PRIVATE-PROVIDER-BODY-AND-CREDENTIAL"


class FailingKey(aead.Aead):
    def __init__(self, error):
        self.error = error

    def encrypt(self, plaintext, associated_data):
        raise AssertionError("A reader must never encrypt")

    def decrypt(self, ciphertext, associated_data):
        raise self.error


class ReaderFailureTests(unittest.TestCase):
    def setUp(self):
        blob = encrypted("private row value")
        self.row = {"_airbyte_raw_id": RAW_ID, "email": blob, "_airbyte_encrypted_keyset": keyset_for(blob)}
        self.mapping = {**MAPPING, "fields": [MAPPING["fields"][0]]}

    def test_provider_status_survives_both_reader_layers_without_its_raw_message(self):
        cases = [
            (OpenBaoError("UNAVAILABLE"), "UNAVAILABLE"),
            (OpenBaoError("PERMISSION_DENIED"), "PERMISSION_DENIED"),
            (OpenBaoError("DEADLINE_EXCEEDED"), "DEADLINE_EXCEEDED"),
            (OpenBaoError(PRIVATE), "CRYPTO_FAILURE"),
            (tink.TinkError(exceptions.ServiceUnavailable(PRIVATE)), "UNAVAILABLE"),
            (tink.TinkError(exceptions.PermissionDenied(PRIVATE)), "PERMISSION_DENIED"),
            (tink.TinkError(exceptions.ResourceExhausted(PRIVATE)), "RESOURCE_EXHAUSTED"),
            (tink.TinkError(exceptions.FailedPrecondition(PRIVATE)), "FAILED_PRECONDITION"),
            (RuntimeError(PRIVATE), "CRYPTO_FAILURE"),
        ]
        for cause, code in cases:
            with self.subTest(code=code):
                reader = RowDecryptor(REGISTRY, self.mapping, lambda _, cause=cause: FailingKey(cause))
                try:
                    with self.assertRaises(RowKeyAccessError) as raised:
                        reader.decrypt_document(self.row)
                    self.assertEqual(code, raised.exception.code)
                    self.assertIsNone(raised.exception.__cause__)
                    self.assertNotIn(PRIVATE, str(raised.exception))
                finally:
                    reader.close()

    def test_provider_factory_authentication_error_remains_a_key_access_failure(self):
        factory = MagicMock(side_effect=DefaultCredentialsError(PRIVATE))
        reader = RowDecryptor(REGISTRY, self.mapping, factory)
        with self.assertRaises(RowKeyAccessError) as raised:
            reader.decrypt_document(self.row)
        self.assertEqual("UNAUTHENTICATED", raised.exception.code)
        self.assertNotIn(PRIVATE, str(raised.exception))
        reader.close()

    def test_proven_bad_row_fails_before_any_provider_operation(self):
        factory = MagicMock()
        reader = RowDecryptor(REGISTRY, self.mapping, factory)
        with self.assertRaises(RowDecryptionError) as raised:
            reader.decrypt_document({**self.row, "_airbyte_encrypted_keyset": b"invalid keyset"})
        self.assertIs(type(raised.exception), RowDecryptionError)
        factory.assert_not_called()
        reader.close()

    def test_unexpected_reader_error_is_not_reclassified_as_row_corruption(self):
        reader = RowDecryptor(REGISTRY, self.mapping, MagicMock())
        reader._reader.decrypt = MagicMock(side_effect=RuntimeError(PRIVATE))
        with self.assertRaises(RowOperationError) as raised:
            reader.decrypt_document(self.row)
        self.assertNotIn(PRIVATE, str(raised.exception))
        self.assertIsNone(raised.exception.__cause__)
        reader.close()

    def test_malformed_encoded_cells_are_row_corruption_before_key_access(self):
        for encoding, value in [("postgres_hex", "\\xgg"), ("base64", "é"), ("base64", "A===")]:
            with self.subTest(encoding=encoding, value=value):
                mapping = {**self.mapping, "fields": [dict(self.mapping["fields"][0], encoding=encoding)]}
                factory = MagicMock()
                reader = RowDecryptor(REGISTRY, mapping, factory)
                try:
                    with self.assertRaises(RowDecryptionError) as raised:
                        reader.decrypt_document({**self.row, "email": value})
                    self.assertIs(type(raised.exception), RowDecryptionError)
                    self.assertIsNone(raised.exception.__cause__)
                    factory.assert_not_called()
                finally:
                    reader.close()


if __name__ == "__main__":
    unittest.main()
