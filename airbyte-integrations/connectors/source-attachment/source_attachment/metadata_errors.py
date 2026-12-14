"""Classify metadata failures by typed evidence before CDK handles the file."""

import psycopg
from airbyte_cdk.models import FailureType
from airbyte_secure_codec.reader import ReaderMappingError, RowDecryptionError, RowKeyAccessError, RowOperationError

from .config import AttachmentError
from .errors import AttachmentFatalError, AttachmentMetadataError, build_fatal_error

FILE_METADATA_CODES = frozenset(
    {
        "INVALID_REFERENCE",
        "SOURCE_RECORD_MISSING",
        "ATTACHMENT_NOT_FOUND",
        "INVALID_SOURCE_METADATA",
        "FILE_ID_MISMATCH",
        "UNSUPPORTED_FILE_VERSION",
        "FILE_VERSION_CHANGED",
        "INVALID_FILE_SIZE",
        "UNSAFE_URL",
    }
)
TRANSIENT_KEY_CODES = frozenset({"UNAVAILABLE", "DEADLINE_EXCEEDED", "RESOURCE_EXHAUSTED"})
CONFIG_KEY_CODES = frozenset(
    {
        "INVALID_ARGUMENT",
        "PERMISSION_DENIED",
        "UNAUTHENTICATED",
        "NOT_FOUND",
        "FAILED_PRECONDITION",
    }
)


def resolve_key_failure_type(code):
    if code in TRANSIENT_KEY_CODES:
        return FailureType.transient_error
    if code in CONFIG_KEY_CODES:
        return FailureType.config_error
    return FailureType.system_error


def is_file_metadata_error(error):
    if not isinstance(error, AttachmentError):
        return False
    return error.code in FILE_METADATA_CODES


def classify_metadata_error(error):
    if isinstance(error, (AttachmentMetadataError, AttachmentFatalError)):
        return error
    if isinstance(error, RowKeyAccessError):
        return AttachmentFatalError("METADATA_DECRYPT_FAILED", resolve_key_failure_type(error.code))
    if isinstance(error, RowOperationError):
        return AttachmentFatalError("SOURCE_OPERATION_FAILED", FailureType.system_error)
    if isinstance(error, RowDecryptionError):
        return AttachmentMetadataError("METADATA_DECRYPT_FAILED", blocked=True)
    if isinstance(error, (ReaderMappingError, psycopg.ProgrammingError)):
        return AttachmentFatalError("INVALID_MAPPING", FailureType.config_error)
    if isinstance(error, (psycopg.OperationalError, psycopg.InterfaceError)):
        return AttachmentFatalError("SOURCE_OPERATION_FAILED", FailureType.transient_error)
    if is_file_metadata_error(error):
        return AttachmentMetadataError(error.code, blocked=True)
    return build_fatal_error(error)
