#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#


import json
import urllib.parse
from typing import Any

from google.cloud import storage
from google.oauth2 import credentials, service_account

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.file_based.remote_file import UploadableRemoteFile
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


GOOGLE_TOKEN_URI = "https://oauth2.googleapis.com/token"
ALLOWED_GOOGLE_TOKEN_URIS = frozenset(
    {
        GOOGLE_TOKEN_URI,
        "https://accounts.google.com/o/oauth2/token",
    }
)
GOOGLE_UNIVERSE_DOMAIN = "googleapis.com"
INVALID_SERVICE_ACCOUNT_MESSAGE = (
    "Invalid Service Account JSON. Provide a Google service account key with "
    "type 'service_account', Google's token_uri, and the default universe_domain."
)


def _invalid_service_account_error(internal_message: str) -> AirbyteTracedException:
    return AirbyteTracedException(
        message=INVALID_SERVICE_ACCOUNT_MESSAGE,
        internal_message=internal_message,
        failure_type=FailureType.config_error,
    )


def load_service_account_credentials(service_account_json: str) -> service_account.Credentials:
    try:
        info = json.loads(service_account_json)
    except (TypeError, json.JSONDecodeError):
        raise _invalid_service_account_error("Service account credentials could not be parsed as JSON.") from None

    if not isinstance(info, dict):
        raise _invalid_service_account_error("Service account credentials must be a JSON object.") from None

    credential_type = info.get("type")
    if not isinstance(credential_type, str) or credential_type != "service_account":
        raise _invalid_service_account_error("Service account credentials must have type 'service_account'.")

    if "token_uri" in info:
        token_uri = info["token_uri"]
        if not isinstance(token_uri, str) or token_uri not in ALLOWED_GOOGLE_TOKEN_URIS:
            raise _invalid_service_account_error("Service account credentials contain an unsupported token_uri.")

    if "universe_domain" in info:
        universe_domain = info["universe_domain"]
        # Match google-auth 2.62.2 (universe_domain or DEFAULT_UNIVERSE_DOMAIN):
        # only absent, None, or "" fall back to googleapis.com; whitespace is kept verbatim.
        if universe_domain is not None and (not isinstance(universe_domain, str) or universe_domain not in ("", GOOGLE_UNIVERSE_DOMAIN)):
            raise _invalid_service_account_error("Service account credentials contain an unsupported universe_domain.")

    sanitized_info: dict[str, Any] = {
        "type": "service_account",
        "token_uri": GOOGLE_TOKEN_URI,
        "universe_domain": GOOGLE_UNIVERSE_DOMAIN,
    }
    for field in ("client_email", "private_key", "private_key_id", "project_id"):
        if field in info:
            sanitized_info[field] = info[field]

    try:
        creds = service_account.Credentials.from_service_account_info(sanitized_info)
    except (ValueError, TypeError, KeyError):
        raise _invalid_service_account_error("Service account credentials could not be loaded.") from None

    return creds.with_token_uri(GOOGLE_TOKEN_URI).with_universe_domain(GOOGLE_UNIVERSE_DOMAIN)


def get_gcs_client(config):
    if config.credentials.auth_type == "Service":
        creds = load_service_account_credentials(config.credentials.service_account)
    else:
        creds = credentials.Credentials(
            config.credentials.access_token,
            refresh_token=config.credentials.refresh_token,
            token_uri=GOOGLE_TOKEN_URI,
            client_id=config.credentials.client_id,
            client_secret=config.credentials.client_secret,
        )
    client = storage.Client(credentials=creds)
    return client


def get_gcs_blobs(config):
    client = get_gcs_client(config)
    bucket = client.get_bucket(config.gcs_bucket)
    blobs = bucket.list_blobs(prefix=config.gcs_path)
    # TODO: only support CSV initially. Change this check if implementing other file formats.
    blobs = [blob for blob in blobs if "csv" in blob.name.lower()]
    return blobs


def get_stream_name(blob):
    blob_name = blob.name
    # Remove path from stream name
    blob_name_without_path = blob_name.split("/")[-1]
    # Remove file extension from stream name
    stream_name = blob_name_without_path.replace(".csv", "")
    return stream_name


class GCSUploadableRemoteFile(UploadableRemoteFile):
    """
    Extends RemoteFile instance with displayed_uri attribute.
    displayed_uri is being used by Cursor to identify files with temporal local path in their uri attribute.
    """

    blob: Any
    displayed_uri: str = None

    def __init__(self, blob: Any, displayed_uri: str = None, **kwargs):
        super().__init__(**kwargs)
        self.blob = blob
        self.displayed_uri = displayed_uri
        self.id = self.blob.id
        self.created_at = self.blob.time_created.strftime("%Y-%m-%dT%H:%M:%S.%fZ")
        self.updated_at = self.blob.updated.strftime("%Y-%m-%dT%H:%M:%S.%fZ")

    @property
    def size(self) -> int:
        return self.blob.size

    def download_to_local_directory(self, local_file_path: str) -> None:
        self.blob.download_to_filename(local_file_path)

    @property
    def source_file_relative_path(self) -> str:
        return urllib.parse.unquote(self.blob.path)

    @property
    def file_uri_for_logging(self) -> str:
        return urllib.parse.unquote(self.blob.path)
