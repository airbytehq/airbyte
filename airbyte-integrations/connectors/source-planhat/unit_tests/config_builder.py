# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from typing import Any, Dict, Mapping


class ConfigBuilder:
    def __init__(self) -> None:
        self._config: Dict[str, Any] = {}

    def with_auth(self, credentials: Mapping[str, str]) -> "ConfigBuilder":
        self._config["credentials"] = dict(credentials)
        return self

    def with_api_token(self, api_token: str) -> "ConfigBuilder":
        return self.with_auth({"auth_type": "api_token", "api_token": api_token})

    def with_oauth(self, client_id: str, client_secret: str, refresh_token: str) -> "ConfigBuilder":
        return self.with_auth(
            {
                "auth_type": "oauth2.0",
                "client_id": client_id,
                "client_secret": client_secret,
                "refresh_token": refresh_token,
            }
        )

    def with_top_level_api_token(self, api_token: str) -> "ConfigBuilder":
        self._config["api_token"] = api_token
        return self

    def build(self) -> Dict[str, Any]:
        return dict(self._config)
