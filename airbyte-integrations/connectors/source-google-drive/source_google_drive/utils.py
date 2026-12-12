# Copyright (c) 2023 Airbyte, Inc., all rights reserved.


import json
from typing import Any, Dict
from urllib.parse import urlparse

from airbyte_cdk import AirbyteTracedException, FailureType


INVALID_SERVICE_ACCOUNT_INFO_MESSAGE = "Invalid service_account_info."


def get_folder_id(url_string: str) -> str:
    """
    Extract the folder ID from a Google Drive folder URL.

    Takes the last path segment of the URL, which is the folder ID (ignoring trailing slashes and query parameters).
    """
    try:
        parsed_url = urlparse(url_string)
        if parsed_url.scheme != "https" or parsed_url.netloc != "drive.google.com":
            raise ValueError("Folder URL has to be of the form https://drive.google.com/drive/folders/<folder_id>")
        path_segments = list(filter(None, parsed_url.path.split("/")))
        if path_segments[-1] in ["my-drive", "home"]:
            return "root"
        if path_segments[-2] != "folders" or len(path_segments) < 3:
            raise ValueError("Folder URL has to be of the form https://drive.google.com/drive/folders/<folder_id>")
        return path_segments[-1]
    except Exception:
        raise ValueError("Folder URL is invalid")


def parse_service_account_info(value: str) -> Dict[str, Any]:
    try:
        info = json.loads(value)
    except (ValueError, TypeError):
        raise AirbyteTracedException(message=INVALID_SERVICE_ACCOUNT_INFO_MESSAGE, failure_type=FailureType.config_error) from None
    if not isinstance(info, dict):
        raise AirbyteTracedException(message=INVALID_SERVICE_ACCOUNT_INFO_MESSAGE, failure_type=FailureType.config_error)
    if info.get("type") != "service_account":
        raise AirbyteTracedException(message="Invalid service account field: type.", failure_type=FailureType.config_error)
    if "token_uri" in info and info["token_uri"] not in (
        "https://oauth2.googleapis.com/token",
        "https://accounts.google.com/o/oauth2/token",
    ):
        raise AirbyteTracedException(message="Invalid service account field: token_uri.", failure_type=FailureType.config_error)
    # Google Auth defaults falsy values without trimming whitespace.
    if "universe_domain" in info and info["universe_domain"] not in ("", "googleapis.com"):
        raise AirbyteTracedException(message="Invalid service account field: universe_domain.", failure_type=FailureType.config_error)
    info["token_uri"] = "https://oauth2.googleapis.com/token"
    info["universe_domain"] = "googleapis.com"
    return info
