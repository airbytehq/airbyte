"""CDK exceptions with public attachment codes, never raw dependency messages."""

import re

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.file_based.exceptions import BaseFileBasedSourceError
from airbyte_cdk.utils.traced_exception import AirbyteTracedException

from .config import AttachmentError

TRANSIENT_CODES = frozenset(
    {
        "SOURCE_BUSY",
        "DOWNLOAD_FAILED",
        "DOWNLOAD_TIMEOUT",
        "DOWNLOAD_TRUNCATED",
        "DNS_FAILED",
        "INSUFFICIENT_STAGING_SPACE",
    }
)


class AttachmentMetadataError(BaseFileBasedSourceError):
    def __init__(self, code: str, *, blocked: bool = False):
        self.code, self.blocked = code, blocked
        super().__init__(f"Attachment processing failed ({code})")


class AttachmentDownloadError(BaseFileBasedSourceError):
    def __init__(self, code: str, *, blocked: bool = False):
        self.code, self.blocked = code, blocked
        super().__init__(f"Attachment processing failed ({code})")


class AttachmentFatalError(AirbyteTracedException):
    def __init__(self, code: str, failure_type: FailureType):
        self.code = code
        message = f"Attachment processing failed ({code})"
        super().__init__(message=message, internal_message=message, failure_type=failure_type)


def is_transient_code(code: str) -> bool:
    if code in TRANSIENT_CODES:
        return True
    return re.fullmatch(r"DOWNLOAD_HTTP_(?:408|429|5[0-9]{2})", code) is not None


def build_fatal_error(error: Exception) -> AttachmentFatalError:
    """Convert a source-wide failure into a CDK fatal outcome with a safe connector code."""
    if isinstance(error, AttachmentFatalError):
        return error
    if not isinstance(error, (AttachmentError, AttachmentMetadataError, AttachmentDownloadError)):
        return AttachmentFatalError("SOURCE_OPERATION_FAILED", FailureType.system_error)
    if error.code == "SOURCE_OPERATION_FAILED":
        return AttachmentFatalError(error.code, FailureType.system_error)
    failure_type = FailureType.transient_error if is_transient_code(error.code) else FailureType.config_error
    return AttachmentFatalError(error.code, failure_type)
