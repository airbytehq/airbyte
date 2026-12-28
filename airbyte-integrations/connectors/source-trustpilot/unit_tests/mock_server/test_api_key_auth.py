# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json

import pytest
from conftest import get_source

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse


_BASE_URL = "https://api.trustpilot.com/v1"
_API_KEY = "test-api-key"
_RECORD = {"id": "unit-id", "name": "example.com"}


@pytest.mark.parametrize(
    "stream, request_, body",
    [
        ("configured_business_units", HttpRequest(f"{_BASE_URL}/business-units/find", query_params={"name": "example.com"}), [_RECORD]),
        ("business_units", HttpRequest(f"{_BASE_URL}/business-units/all", query_params={"perPage": "1000"}), {"businessUnits": [_RECORD]}),
    ],
)
def test_api_key_auth_sends_one_apikey_header(stream: str, request_: HttpRequest, body: object) -> None:
    config = {
        "credentials": {"auth_type": "apikey", "client_id": _API_KEY},
        "start_date": "2024-01-01T00:00:00Z",
        "business_units": ["example.com"],
    }
    catalog = CatalogBuilder().with_stream(stream, SyncMode.full_refresh).build()
    with HttpMocker() as http_mocker:
        http_mocker.get(request_, HttpResponse(body=json.dumps(body), status_code=200))

        output = read(get_source(config, catalog), config=config, catalog=catalog)

    assert output.errors == []
    assert [record.record.data["id"] for record in output.records] == ["unit-id"]
    headers = [request.headers for request in http_mocker._mocker.request_history]
    assert [h.get("apikey") for h in headers] == [_API_KEY]
    assert not any("Authorization" in h for h in headers)
