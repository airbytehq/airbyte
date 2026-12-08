#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#


import json
from typing import Dict

import pygsheets
from google.auth.transport.requests import Request
from google.oauth2 import credentials as client_account
from google.oauth2 import service_account
from pyasn1.error import PyAsn1Error
from pygsheets.client import Client as pygsheets_client

from airbyte_cdk import AirbyteLogger
from airbyte_cdk.models import FailureType
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


# the list of required scopes/permissions
# more info: https://developers.google.com/sheets/api/guides/authorizing#OAuth2Authorizing
SCOPES = [
    "https://www.googleapis.com/auth/spreadsheets",
    "https://www.googleapis.com/auth/drive.file",
]
GOOGLE_TOKEN_URI = "https://oauth2.googleapis.com/token"


class GoogleSheetsClient:
    logger = AirbyteLogger()

    def __init__(self, config: Dict):
        self.config = config
        self.retries = 100  # max number of backoff retries

    def authorize(self) -> pygsheets_client:
        credentials = self.config.get("credentials", {})
        auth_type = credentials.get("auth_type")

        if auth_type == "service":
            service_account_info = credentials.get("service_account_info")
            if isinstance(service_account_info, str):
                try:
                    service_account_info = json.loads(service_account_info)
                except json.JSONDecodeError:
                    raise AirbyteTracedException(
                        internal_message="Invalid service_account_info.",
                        message="Invalid service_account_info.",
                        failure_type=FailureType.config_error,
                    ) from None
            if not isinstance(service_account_info, dict):
                raise AirbyteTracedException(
                    internal_message="Invalid service_account_info.",
                    message="Invalid service_account_info.",
                    failure_type=FailureType.config_error,
                )
            if service_account_info.get("type") != "service_account":
                raise AirbyteTracedException(
                    internal_message="Invalid service account key field: type.",
                    message="Invalid service account key field: type.",
                    failure_type=FailureType.config_error,
                )
            if "token_uri" in service_account_info and service_account_info["token_uri"] not in (
                GOOGLE_TOKEN_URI,
                "https://accounts.google.com/o/oauth2/token",
            ):
                raise AirbyteTracedException(
                    internal_message="Invalid service account key field: token_uri.",
                    message="Invalid service account key field: token_uri.",
                    failure_type=FailureType.config_error,
                )
            # Google Auth defaults an empty domain, but does not trim whitespace.
            if "universe_domain" in service_account_info and service_account_info["universe_domain"] not in ("", "googleapis.com"):
                raise AirbyteTracedException(
                    internal_message="Invalid service account key field: universe_domain.",
                    message="Invalid service account key field: universe_domain.",
                    failure_type=FailureType.config_error,
                )
            service_account_info = dict(service_account_info, token_uri=GOOGLE_TOKEN_URI, universe_domain="googleapis.com")
            try:
                auth_creds = service_account.Credentials.from_service_account_info(service_account_info, scopes=SCOPES)
            except (ValueError, TypeError, KeyError, PyAsn1Error):
                raise AirbyteTracedException(
                    internal_message="Invalid service_account_info.",
                    message="Invalid service_account_info.",
                    failure_type=FailureType.config_error,
                ) from None
        else:
            input_creds = self.config.get("credentials")
            auth_creds = client_account.Credentials.from_authorized_user_info(info=input_creds)
        try:
            client = pygsheets.authorize(custom_credentials=auth_creds)
        except Exception as e:
            self.logger.error(f"Failed to authorize with service account. Error: {str(e)}")
            self.logger.error(f"Error type: {type(e)}")
            raise

        # Increase max number of retries if Rate Limit is reached. Error: <HttpError 429>
        client.drive.retries = self.retries  # for google drive api
        client.sheet.retries = self.retries  # for google sheets api

        # Only check token expiration for OAuth authentication
        if auth_type != "service":
            if client.oauth.expired:
                self.logger.info("Auth session is expired. Refreshing...")
                client.oauth.refresh(Request())
                if not client.oauth.expired:
                    self.logger.info("Successfully refreshed auth session")
                else:
                    self.logger.fatal("The token is expired and could not be refreshed, please check the credentials are still valid!")

        return client
