# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import urllib.parse
from datetime import datetime, timezone
from io import BytesIO
from unittest import TestCase
from unittest.mock import patch

import components
import freezegun
from conftest import get_source

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest
from airbyte_cdk.test.mock_http.request import ANY_QUERY_PARAMS
from mock_server.config import ConfigBuilder
from mock_server.response_builder import JiraJqlResponseBuilder


_NOW = datetime.now(timezone.utc)
_DOMAIN = "airbyteio.atlassian.net"
_CLOUD_ID = "12345678-1234-1234-1234-123456789abc"
_ISSUES_URL = f"https://api.atlassian.com/ex/jira/{_CLOUD_ID}/rest/api/3/search/jql"


class _FakeAtlassian:
    """Fake `urllib.request.urlopen` serving the tenant_info and OAuth token endpoints."""

    def __init__(self, expires_in: int) -> None:
        self._expires_in = expires_in
        self.token_requests = []

    def __call__(self, req, timeout=None):
        if req.full_url.endswith("/_edge/tenant_info"):
            return BytesIO(json.dumps({"cloudId": _CLOUD_ID}).encode())
        if req.full_url == "https://auth.atlassian.com/oauth/token":
            self.token_requests.append(urllib.parse.parse_qs(req.data.decode()))
            token = f"token-{len(self.token_requests)}"
            return BytesIO(json.dumps({"access_token": token, "expires_in": self._expires_in, "token_type": "Bearer"}).encode())
        raise AssertionError(f"Unexpected urlopen call: {req.full_url}")


def _config():
    config = ConfigBuilder().with_domain(_DOMAIN).build()
    config["credentials"] = {
        "auth_type": "Service Account (OAuth 2.0)",
        "client_id": "sa-client-id",
        "client_secret": "sa-client-secret",
    }
    return config


def _issue(issue_id: str) -> dict:
    return {
        "id": issue_id,
        "key": f"PROJ-{issue_id}",
        "fields": {
            "summary": f"Issue {issue_id}",
            "project": {"id": "10001", "key": "PROJ"},
            "created": "2024-01-01T00:00:00.000+0000",
            "updated": "2024-01-15T00:00:00.000+0000",
        },
    }


def _issues_request(token: str) -> HttpRequest:
    return HttpRequest(_ISSUES_URL, query_params=ANY_QUERY_PARAMS, headers={"Authorization": f"Bearer {token}"})


@freezegun.freeze_time(_NOW.isoformat())
class TestServiceAccountOAuthRead(TestCase):
    """
    End-to-end reads with the 'Service Account (OAuth 2.0)' auth option.

    Requests must go to the Atlassian API gateway with a Bearer token obtained via
    the client credentials grant, and the token must be re-requested once it expires.
    """

    def setUp(self) -> None:
        components.JiraServiceAccountOAuthAuthenticator._token_cache.clear()

    def tearDown(self) -> None:
        components.JiraServiceAccountOAuthAuthenticator._token_cache.clear()

    def _read_two_pages(self, http_mocker: HttpMocker, fake: _FakeAtlassian, page_tokens):
        page1 = (
            JiraJqlResponseBuilder()
            .with_records([_issue("10001")])
            .with_pagination(start_at=0, max_results=1, total=2, is_last=False, next_page_token="next")
            .build()
        )
        page2 = (
            JiraJqlResponseBuilder()
            .with_records([_issue("10002")])
            .with_pagination(start_at=1, max_results=1, total=2, is_last=True)
            .build()
        )
        if page_tokens[0] == page_tokens[1]:
            http_mocker.get(_issues_request(page_tokens[0]), [page1, page2])
        else:
            http_mocker.get(_issues_request(page_tokens[0]), page1)
            http_mocker.get(_issues_request(page_tokens[1]), page2)

        config = _config()
        with patch("urllib.request.urlopen", side_effect=fake):
            source = get_source(config=config)
            catalog = CatalogBuilder().with_stream("issues", SyncMode.full_refresh).build()
            return read(source, config=config, catalog=catalog)

    @HttpMocker()
    def test_read_uses_gateway_and_reuses_valid_token(self, http_mocker: HttpMocker):
        fake = _FakeAtlassian(expires_in=3600)

        output = self._read_two_pages(http_mocker, fake, ("token-1", "token-1"))

        assert not output.errors
        assert [r.record.data["id"] for r in output.records] == ["10001", "10002"]
        assert len(fake.token_requests) == 1
        assert fake.token_requests[0]["grant_type"] == ["client_credentials"]

    @HttpMocker()
    def test_expired_token_is_renewed_mid_sync(self, http_mocker: HttpMocker):
        # A token whose lifetime is within the renewal margin is already expired when the
        # next request is made, which is what happens to a sync running past the 1h lifetime.
        fake = _FakeAtlassian(expires_in=components.JiraServiceAccountOAuthAuthenticator._EXPIRY_MARGIN_SECONDS)

        output = self._read_two_pages(http_mocker, fake, ("token-1", "token-2"))

        assert not output.errors
        assert [r.record.data["id"] for r in output.records] == ["10001", "10002"]
        assert len(fake.token_requests) == 2
        assert all(r["grant_type"] == ["client_credentials"] for r in fake.token_requests)
