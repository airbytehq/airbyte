# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from datetime import datetime, timedelta, timezone
from urllib.parse import parse_qs

from conftest import get_source

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse


_BASE_URL = "https://api.trustpilot.com/v1"
_TOKEN_URL = f"{_BASE_URL}/oauth/oauth-business-users-for-applications/accesstoken"
_BUSINESS_UNITS_URL = f"{_BASE_URL}/business-units/find"
_STREAM = "configured_business_units"
_BUSINESS_UNIT = "example.com"
_CLIENT_ID = "test-client-id"
_ACCESS_TOKEN = "configured-access-token"
_REFRESH_TOKEN = "configured-refresh-token"
_NEW_ACCESS_TOKEN = "new-access-token"
_RECORD = {"id": "unit-id", "name": _BUSINESS_UNIT}


def _read_business_units(token_expires_in: timedelta) -> EntrypointOutput:
    config = {
        "credentials": {
            "auth_type": "oauth2.0",
            "client_id": _CLIENT_ID,
            "client_secret": "test-client-secret",
            "access_token": _ACCESS_TOKEN,
            "refresh_token": _REFRESH_TOKEN,
            "token_expiry_date": (datetime.now(timezone.utc) + token_expires_in).isoformat(),
        },
        "start_date": "2024-01-01T00:00:00Z",
        "business_units": [_BUSINESS_UNIT],
    }
    catalog = CatalogBuilder().with_stream(_STREAM, SyncMode.full_refresh).build()
    return read(get_source(config, catalog), config=config, catalog=catalog)


def _business_units_request(access_token: str) -> HttpRequest:
    return HttpRequest(
        _BUSINESS_UNITS_URL,
        query_params={"name": _BUSINESS_UNIT},
        headers={"Authorization": f"Bearer {access_token}"},
    )


def _mock_token_endpoint(http_mocker: HttpMocker) -> None:
    http_mocker._mocker.post(
        _TOKEN_URL,
        json={"access_token": _NEW_ACCESS_TOKEN, "refresh_token": "rotated-refresh-token", "expires_in": 3600},
    )


def _refresh_requests(http_mocker: HttpMocker) -> list[dict[str, list[str]]]:
    return [
        parse_qs(request.body, keep_blank_values=True)
        for request in http_mocker._mocker.request_history
        if request.method == "POST" and request.url == _TOKEN_URL
    ]


def _assert_business_units_api_key(http_mocker: HttpMocker) -> None:
    assert [
        request.headers.get("apikey")
        for request in http_mocker._mocker.request_history
        if request.method == "GET" and request.url.startswith(f"{_BUSINESS_UNITS_URL}?")
    ] == [_CLIENT_ID]


def test_expired_access_token_refreshes_with_configured_refresh_token() -> None:
    request = _business_units_request(_NEW_ACCESS_TOKEN)
    with HttpMocker() as http_mocker:
        _mock_token_endpoint(http_mocker)
        http_mocker.get(request, HttpResponse(body=json.dumps([_RECORD]), status_code=200))

        output = _read_business_units(timedelta(days=-1))

    assert _refresh_requests(http_mocker) == [
        {
            "grant_type": ["refresh_token"],
            "refresh_token": [_REFRESH_TOKEN],
            "client_id": [_CLIENT_ID],
            "client_secret": ["test-client-secret"],
        }
    ]
    _assert_business_units_api_key(http_mocker)
    http_mocker.assert_number_of_calls(request, 1)
    assert output.errors == []
    assert [record.record.data for record in output.records] == [_RECORD]


def test_unexpired_access_token_is_used_without_refreshing() -> None:
    request = _business_units_request(_ACCESS_TOKEN)
    with HttpMocker() as http_mocker:
        _mock_token_endpoint(http_mocker)
        http_mocker.get(request, HttpResponse(body=json.dumps([_RECORD]), status_code=200))

        output = _read_business_units(timedelta(days=1))

    assert _refresh_requests(http_mocker) == []
    _assert_business_units_api_key(http_mocker)
    http_mocker.assert_number_of_calls(request, 1)
    assert output.errors == []
    assert [record.record.data for record in output.records] == [_RECORD]
