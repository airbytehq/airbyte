#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import logging
from datetime import timedelta
from typing import Any, Final, Mapping, Optional, Tuple, Union

import requests

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.streams.http.requests_native_auth import TokenAuthenticator
from airbyte_cdk.sources.streams.http.requests_native_auth.oauth import (
    SingleUseRefreshTokenOauth2Authenticator,
)
from airbyte_cdk.utils import AirbyteTracedException
from airbyte_cdk.utils.datetime_helpers import AirbyteDateTime, ab_datetime_now


class MissingAccessTokenError(Exception):
    """
    Raised when the token is `None` instead of the real value
    """


class NotImplementedAuth(Exception):
    """Not implemented Auth option error"""

    logger = logging.getLogger("airbyte")

    def __init__(self, auth_method: str = None):
        self.message = f"Not implemented Auth method = {auth_method}"
        super().__init__(self.logger.error(self.message))


class ShopifyAuthenticator(TokenAuthenticator):
    """
    Making Authenticator to be able to accept Header-Based authentication.
    """

    def __init__(self, config: Mapping[str, Any]):
        self.config = config

    def get_auth_header(self) -> Mapping[str, Any]:
        auth_header: str = "X-Shopify-Access-Token"
        credentials: Mapping[str, Any] = self.config.get("credentials", self.config.get("auth_method"))
        auth_method: str = credentials.get("auth_method")

        if auth_method in ["oauth2.0", "access_token"]:
            access_token = credentials.get("access_token")
            if access_token:
                return {auth_header: access_token}
            else:
                raise MissingAccessTokenError
        elif auth_method == "api_password":
            return {auth_header: credentials.get("api_password")}
        else:
            raise NotImplementedAuth(auth_method)


class ShopifyOAuth2Authenticator(SingleUseRefreshTokenOauth2Authenticator):
    """Authenticator for Shopify OAuth2.0 with expiring, rotating refresh tokens.

    Shopify requires the `X-Shopify-Access-Token` header instead of the standard
    `Authorization: Bearer` header used by the CDK's default OAuth authenticator.
    """

    # The CDK stamps the expiry when the refresh response arrives, which is later than when Shopify
    # expires the token. Refresh early so no request goes out with a token Shopify already rejects
    # (a 401 that `ShopifyNonRetryableErrors` ignores). Shopify's reference client refreshes ~60 s early.
    TOKEN_EXPIRY_MARGIN: Final[timedelta] = timedelta(seconds=60)

    def token_has_expired(self) -> bool:
        return ab_datetime_now() > self.get_token_expiry_date() - self.TOKEN_EXPIRY_MARGIN

    def get_auth_header(self) -> Mapping[str, Any]:
        return {"X-Shopify-Access-Token": self.get_access_token()}

    def refresh_access_token(self) -> Tuple[str, AirbyteDateTime, Optional[str]]:
        try:
            return super().refresh_access_token()
        except requests.exceptions.HTTPError as error:
            # The CDK wraps only the configured 400/401 `error` bodies and re-raises any other 4xx
            # unwrapped, such as the 403 Shopify returns for bad client credentials (body undocumented).
            # Like `HttpClient._is_token_endpoint_rejection`, treat every non-429 4xx as rejected credentials.
            response = error.response
            if response is None or not 400 <= response.status_code < 500 or response.status_code == 429:
                raise
            raise AirbyteTracedException(
                message=(
                    f"Shopify rejected the access token refresh with HTTP {response.status_code}. "
                    "Re-authenticate this source. If it uses your own Shopify app, check the app's Client ID and Client Secret."
                ),
                internal_message=f"Shopify token refresh failed: {error}",
                failure_type=FailureType.config_error,
            ) from error


def build_shopify_authenticator(config: Mapping[str, Any]) -> Union[ShopifyAuthenticator, ShopifyOAuth2Authenticator]:
    """Return the appropriate authenticator based on credentials in the config.

    For OAuth2.0 with a `refresh_token` present (expiring token flow), returns a
    `ShopifyOAuth2Authenticator` that handles automatic token refresh and rotation.
    For all other auth methods, returns the static `ShopifyAuthenticator`.
    """
    credentials: Mapping[str, Any] = config.get("credentials", config.get("auth_method", {}))
    auth_method: str = credentials.get("auth_method", "")

    if auth_method == "oauth2.0" and credentials.get("refresh_token"):
        shop = config.get("shop", "")
        # Snapshot the user config so the authenticator owns a clean copy. The caller stores
        # the returned authenticator (and other runtime-only keys) back into `config`, and the
        # CDK serializes `connector_config` when emitting the refreshed-token control message;
        # sharing the same dict would put a non-JSON-serializable authenticator object into that
        # payload and crash the refresh.
        connector_config = {key: value for key, value in config.items() if key not in ("authenticator", "shop_id")}
        return ShopifyOAuth2Authenticator(
            connector_config=connector_config,
            token_refresh_endpoint=f"https://{shop}.myshopify.com/admin/oauth/access_token",
            access_token_config_path=("credentials", "access_token"),
            refresh_token_config_path=("credentials", "refresh_token"),
            token_expiry_date_config_path=("credentials", "token_expiry_date"),
            client_id=credentials.get("client_id"),
            client_secret=credentials.get("client_secret"),
            refresh_token_error_status_codes=(400, 401),
            refresh_token_error_key="error",
            refresh_token_error_values=("invalid_grant", "invalid_request"),
        )

    return ShopifyAuthenticator(config)
