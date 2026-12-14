"""Preserve the public attachment specification while adapting configuration for file-based CDK."""

from airbyte_cdk.sources.file_based.config.abstract_file_based_spec import AbstractFileBasedSpec
from pydantic.v1 import PrivateAttr

from .config import Config

STREAM = "attachments"
SCHEMA = {
    "type": "object",
    "additionalProperties": False,
    "properties": {
        "attachment_row_id": {"type": "string"},
        "processing_token": {"type": "string"},
        "bytes": {"type": "integer"},
        "sha256": {"type": "string"},
    },
    "required": ["attachment_row_id", "processing_token", "bytes", "sha256"],
}


class AttachmentSpec(AbstractFileBasedSpec):
    _attachment_config: Config = PrivateAttr()

    @classmethod
    def documentation_url(cls):
        return "https://docs.airbyte.com/platform/understanding-airbyte/airbyte-protocol"

    @classmethod
    def schema(cls, *args, **kwargs):
        return specification()["spec"]["connectionSpecification"]

    @property
    def attachment_config(self):
        return self._attachment_config


def parse_attachment_spec(value):
    attachment = Config.parse(dict(value))
    parsed = AttachmentSpec(
        streams=[{"name": STREAM, "primary_key": "attachment_row_id", "format": {"filetype": "jsonl"}}],
        delivery_method={"delivery_type": "use_file_transfer", "preserve_directory_structure": True},
    )
    parsed._attachment_config = attachment
    return parsed


def specification():
    def string(**kwargs):
        return dict(type="string", **kwargs)

    return {
        "type": "SPEC",
        "spec": {
            "protocolVersion": "0.2.0",
            "documentationUrl": "https://docs.airbyte.com/platform/understanding-airbyte/airbyte-protocol",
            "connectionSpecification": {
                "type": "object",
                "additionalProperties": False,
                "required": ["database", "source_instance_id", "source_type", "authentication"],
                "properties": {
                    "database": {
                        "type": "object",
                        "additionalProperties": False,
                        "required": ["dsn"],
                        "properties": {
                            "dsn": string(title="Postgres DSN", airbyte_secret=True),
                            "schema": string(default="app"),
                            "table": string(default="attachments"),
                        },
                    },
                    "source_instance_id": string(title="Application source instance ID"),
                    "source_type": string(enum=["google_drive", "jira", "confluence", "slack", "http"]),
                    "authentication": {
                        "type": "object",
                        "oneOf": [
                            {
                                "title": "Google service account",
                                "type": "object",
                                "additionalProperties": False,
                                "required": ["type", "service_account_info"],
                                "properties": {
                                    "type": string(const="google_service_account"),
                                    "service_account_info": string(airbyte_secret=True),
                                },
                            },
                            {
                                "title": "Bearer token",
                                "type": "object",
                                "additionalProperties": False,
                                "required": ["type", "token"],
                                "properties": {"type": string(const="bearer"), "token": string(airbyte_secret=True)},
                            },
                            {
                                "title": "Basic authentication",
                                "type": "object",
                                "additionalProperties": False,
                                "required": ["type", "username", "password"],
                                "properties": {
                                    "type": string(const="basic"),
                                    "username": string(),
                                    "password": string(airbyte_secret=True),
                                },
                            },
                            {
                                "title": "No authentication",
                                "type": "object",
                                "additionalProperties": False,
                                "required": ["type"],
                                "properties": {"type": string(const="none")},
                            },
                        ],
                    },
                    "allowed_hosts": {
                        "type": "array",
                        "items": string(),
                        "minItems": 1,
                        "maxItems": 32,
                        "description": "Exact download host allowlist. Only the first host receives credentials; defaults to www.googleapis.com for Google Drive.",
                    },
                    "allow_private_network": {"type": "boolean", "default": False},
                    "max_files_per_sync": {"type": "integer", "default": 100, "minimum": 1, "maximum": 10000},
                    "max_file_bytes": {"type": "integer", "default": 1073741824, "minimum": 1, "maximum": 1073741824},
                    "timeout_seconds": {"type": "integer", "default": 30, "minimum": 1, "maximum": 120},
                    "retry_attempts": {"type": "integer", "default": 3, "minimum": 1, "maximum": 5},
                    "mappings": {
                        "type": "object",
                        "title": "Approved mapping registry",
                        "description": "Registry published by the application: {version: 1, mappings: {<mapping_id>: ...}}. Not a secret; overrides AIRBYTE_ATTACHMENT_MAPPINGS_PATH when present.",
                        "airbyte_hidden": True,
                        "required": ["version", "mappings"],
                        "properties": {
                            "version": {"const": 1},
                            "mappings": {"type": "object", "minProperties": 1, "maxProperties": 256},
                        },
                    },
                },
            },
        },
    }
