# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from typing import Dict
from urllib.parse import urlencode

from airbyte_cdk.test.mock_http import HttpRequest


class OAuthRequestBuilder:
    URL = "https://api.planhat.com/oauth/token"

    def __init__(self) -> None:
        self._params: Dict[str, str] = {}

    def with_client_id(self, client_id: str) -> "OAuthRequestBuilder":
        self._params["client_id"] = client_id
        return self

    def with_client_secret(self, client_secret: str) -> "OAuthRequestBuilder":
        self._params["client_secret"] = client_secret
        return self

    def with_refresh_token(self, refresh_token: str) -> "OAuthRequestBuilder":
        self._params["refresh_token"] = refresh_token
        return self

    def build(self) -> HttpRequest:
        body = urlencode(
            {
                "grant_type": "refresh_token",
                "client_id": self._params["client_id"],
                "client_secret": self._params["client_secret"],
                "refresh_token": self._params["refresh_token"],
            }
        )

        return HttpRequest(url=self.URL, body=body)
