#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import json
from typing import Any, Dict, Optional

from google.auth.exceptions import GoogleAuthError
from google.cloud import firestore
from google.oauth2 import service_account

from airbyte_cdk.models import FailureType
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


GOOGLE_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
ACCEPTED_TOKEN_URIS = frozenset(
    {
        GOOGLE_TOKEN_ENDPOINT,
        "https://accounts.google.com/o/oauth2/token",
    }
)
GOOGLE_UNIVERSE_DOMAIN = "googleapis.com"
ALLOWED_PASSTHROUGH_FIELDS = (
    "client_email",
    "private_key",
    "private_key_id",
    "project_id",
)
INVALID_CREDENTIALS_JSON_MESSAGE = "The 'credentials_json' field must contain a valid JSON document with service account access data."


def _config_error(message: str) -> AirbyteTracedException:
    return AirbyteTracedException(
        message=message,
        internal_message=message,
        failure_type=FailureType.config_error,
    )


def _parse_and_validate_service_account_info(credentials_json: str) -> Dict[str, Any]:
    try:
        json_account_info = json.loads(credentials_json)
    except (TypeError, ValueError):
        raise _config_error(INVALID_CREDENTIALS_JSON_MESSAGE) from None

    if not isinstance(json_account_info, dict):
        raise _config_error(INVALID_CREDENTIALS_JSON_MESSAGE)

    if json_account_info.get("type") != "service_account":
        raise _config_error("Invalid service account key field: type.")

    if "token_uri" in json_account_info:
        token_uri = json_account_info["token_uri"]
        if not isinstance(token_uri, str) or token_uri not in ACCEPTED_TOKEN_URIS:
            raise _config_error("Invalid service account key field: token_uri.")

    # google-auth defaults universe_domain via truthiness, so only an empty string
    # falls back to googleapis.com; whitespace strings are kept verbatim.
    if "universe_domain" in json_account_info:
        universe_domain = json_account_info["universe_domain"]
        if not isinstance(universe_domain, str) or universe_domain not in ("", GOOGLE_UNIVERSE_DOMAIN):
            raise _config_error("Invalid service account key field: universe_domain.")

    sanitized_info: Dict[str, Any] = {
        "type": "service_account",
        "token_uri": GOOGLE_TOKEN_ENDPOINT,
        "universe_domain": GOOGLE_UNIVERSE_DOMAIN,
    }
    for field in ALLOWED_PASSTHROUGH_FIELDS:
        if field in json_account_info:
            sanitized_info[field] = json_account_info[field]
    return sanitized_info


class FirestoreWriter:
    def __init__(self, project_id: str, credentials_json: Optional[str] = None):
        if not isinstance(credentials_json, str) or not credentials_json.strip():
            raise _config_error(INVALID_CREDENTIALS_JSON_MESSAGE)

        json_account_info = _parse_and_validate_service_account_info(credentials_json)
        try:
            credentials = service_account.Credentials.from_service_account_info(json_account_info).with_token_uri(GOOGLE_TOKEN_ENDPOINT)
        except (GoogleAuthError, TypeError, ValueError):
            raise _config_error(INVALID_CREDENTIALS_JSON_MESSAGE) from None

        self.client = firestore.Client(project=project_id, credentials=credentials)

    def check(self) -> bool:
        return bool(list(self.client.collections()))

    def write(self, stream: str, data: Dict[str, Any]) -> None:
        self.client.collection(stream).add(data)

    def purge(self, stream: str) -> None:
        for doc in self.client.collection(stream).stream():
            doc.reference.delete()
