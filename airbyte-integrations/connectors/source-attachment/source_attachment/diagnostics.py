"""Emit bounded, public file diagnostics through the CDK protocol logger."""

import json
import logging
import re

from airbyte_cdk.models import FailureType

from .config import canonical_uuid
from .errors import AttachmentFatalError

ATTEMPT_STARTED = "DI_ATTACHMENT_ATTEMPT_STARTED"
FILE_ERROR = "DI_ATTACHMENT_FILE_ERROR"
ATTEMPT_SUMMARY = "DI_ATTACHMENT_ATTEMPT_SUMMARY"

FILE_ERROR_MESSAGES = {
    "INVALID_REFERENCE": "Attachment metadata reference is invalid.",
    "SOURCE_RECORD_MISSING": "Referenced metadata record is missing or ambiguous.",
    "ATTACHMENT_NOT_FOUND": "Attachment was not found in the metadata record.",
    "METADATA_DECRYPT_FAILED": "Attachment metadata could not be decrypted.",
    "INVALID_SOURCE_METADATA": "Attachment metadata is invalid.",
    "FILE_ID_MISMATCH": "Attachment identity does not match the metadata.",
    "UNSUPPORTED_FILE_VERSION": "Attachment version is unsupported.",
    "FILE_VERSION_CHANGED": "Attachment version or checksum changed.",
    "INVALID_FILE_SIZE": "File size is invalid or exceeds the limit.",
    "UNSAFE_URL": "File URL is not permitted.",
    "INVALID_REDIRECT": "File download returned an invalid redirect.",
    "TOO_MANY_REDIRECTS": "File download exceeded the redirect limit.",
    "UNSUPPORTED_CONTENT_ENCODING": "File download returned an unsupported content encoding.",
    "DOWNLOAD_FAILED": "File download failed after retries or returned an invalid response.",
    "DOWNLOAD_TIMEOUT": "File download timed out after retries.",
    "DOWNLOAD_TRUNCATED": "File download remained incomplete after retries.",
    "DNS_FAILED": "File host could not be resolved after retries.",
}


def resolve_file_error_message(code):
    if not isinstance(code, str):
        raise AttachmentFatalError("SOURCE_OPERATION_FAILED", FailureType.system_error)
    if code in FILE_ERROR_MESSAGES:
        return FILE_ERROR_MESSAGES[code]
    if re.fullmatch(r"DOWNLOAD_HTTP_[45][0-9]{2}", code):
        return f"File request failed with HTTP {code[-3:]} after applicable retries."
    raise AttachmentFatalError("SOURCE_OPERATION_FAILED", FailureType.system_error)


def build_file_error_event(work, error):
    try:
        attachment_id = canonical_uuid(work.id)
        if type(error.blocked) is not bool:
            raise ValueError("Invalid file error status")
        message = resolve_file_error_message(error.code)
        return {
            "schema_version": 1,
            "attachment_id": attachment_id,
            "code": error.code,
            "message": message,
            "status": "blocked" if error.blocked else "failed",
        }
    except AttachmentFatalError:
        raise
    except Exception:
        raise AttachmentFatalError("SOURCE_OPERATION_FAILED", FailureType.system_error) from None


class AttachmentAttemptLogs:
    def __init__(self, logger):
        self.logger = logger
        self.file_error_count = 0
        self.finished = False
        self.log_failed = False

    def emit_event(self, marker, payload, level):
        try:
            message = marker + " " + json.dumps(payload, separators=(",", ":"), ensure_ascii=True)
            self.logger.log(level, message)
        except Exception:
            self.log_failed = True
            raise AttachmentFatalError("SOURCE_OPERATION_FAILED", FailureType.system_error) from None

    def start(self):
        self.emit_event(ATTEMPT_STARTED, {"schema_version": 1}, logging.INFO)

    def report_file_error(self, event):
        self.emit_event(FILE_ERROR, event, logging.ERROR)
        self.file_error_count += 1

    def finish(self, outcome):
        if self.finished:
            return
        if self.log_failed:
            return
        self.emit_event(
            ATTEMPT_SUMMARY,
            {"schema_version": 1, "file_error_count": self.file_error_count, "outcome": outcome},
            logging.INFO,
        )
        self.finished = True
