"""Classify errors at the network boundary, separately from staging operations."""

import http.client
import re
import socket
import ssl

from airbyte_cdk.models import FailureType

from .config import AttachmentError
from .errors import AttachmentDownloadError, AttachmentFatalError

FILE_DOWNLOAD_CODES = frozenset(
    {
        "DOWNLOAD_FAILED",
        "DOWNLOAD_TIMEOUT",
        "DOWNLOAD_TRUNCATED",
        "DNS_FAILED",
        "UNSAFE_URL",
        "INVALID_REDIRECT",
        "TOO_MANY_REDIRECTS",
        "UNSUPPORTED_CONTENT_ENCODING",
        "INVALID_FILE_SIZE",
        "FILE_VERSION_CHANGED",
    }
)


def is_file_download_error(error):
    if not isinstance(error, AttachmentError):
        return False
    if error.code in FILE_DOWNLOAD_CODES:
        return True
    return re.fullmatch(r"DOWNLOAD_HTTP_[45][0-9]{2}", error.code) is not None


def is_authentication_error(error):
    if not isinstance(error, AttachmentError):
        return False
    return error.code in {"INVALID_CREDENTIALS", "AUTHENTICATION_FAILED"}


def classify_download_error(error):
    if isinstance(error, (AttachmentDownloadError, AttachmentFatalError)):
        return error
    if is_authentication_error(error):
        return AttachmentFatalError(error.code, FailureType.config_error)
    if is_file_download_error(error):
        return AttachmentDownloadError(error.code, blocked=error.blocked)
    if isinstance(error, http.client.IncompleteRead):
        return AttachmentDownloadError("DOWNLOAD_TRUNCATED")
    if isinstance(error, TimeoutError):
        return AttachmentDownloadError("DOWNLOAD_TIMEOUT")
    if isinstance(error, socket.gaierror):
        return AttachmentDownloadError("DNS_FAILED")
    if isinstance(error, ssl.SSLCertVerificationError):
        return AttachmentDownloadError("DOWNLOAD_FAILED", blocked=True)
    if isinstance(error, (OSError, http.client.HTTPException)):
        return AttachmentDownloadError("DOWNLOAD_FAILED")
    return AttachmentFatalError("SOURCE_OPERATION_FAILED", FailureType.system_error)
