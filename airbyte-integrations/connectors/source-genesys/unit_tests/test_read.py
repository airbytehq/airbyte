#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

from urllib.parse import parse_qs

import pytest
import requests
import requests_mock
from source_genesys.source import SourceGenesys

from airbyte_cdk.models import AirbyteStreamStatus, FailureType, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


CONFIG = {
    "tenant_endpoint": "Americas (US East)",
    "client_id": "cid",
    "client_secret": "csecret",
    "start_date": "2024-01-01",
}
TOKEN_URL = "https://login.mypurecloud.com/oauth/token"
API_URL = "https://api.mypurecloud.com/api/v2"


def test_read_authenticates_and_follows_pagination():
    users_url = f"{API_URL}/users"
    catalog = CatalogBuilder().with_stream("user_users", SyncMode.full_refresh).build()

    with requests_mock.Mocker() as http_mock:
        http_mock.post(TOKEN_URL, json={"access_token": "tok", "expires_in": 3600})
        http_mock.get(
            f"{users_url}?pageSize=500",
            complete_qs=True,
            json={"entities": [{"id": "1"}], "nextUri": "/api/v2/users?pageSize=500&pageNumber=2"},
        )
        http_mock.get(
            f"{users_url}?pageSize=500&pageNumber=2",
            complete_qs=True,
            json={"entities": [{"id": "2"}]},
        )

        output = read(SourceGenesys(), CONFIG, catalog)

        assert [record.record.data["id"] for record in output.records] == ["1", "2"]
        assert not output.errors

        token_request = next(request for request in http_mock.request_history if request.method == "POST")
        body = parse_qs(token_request.text)
        assert body["grant_type"] == ["client_credentials"]
        assert body["client_id"] == ["cid"]
        assert body["client_secret"] == ["csecret"]

        get_requests = [request for request in http_mock.request_history if request.method == "GET"]
        assert len(get_requests) == 2
        assert all(request.headers["Authorization"] == "Bearer tok" for request in get_requests)


@pytest.mark.parametrize("error", [requests.ReadTimeout, requests.ConnectionError])
def test_read_retries_after_transport_error(mocker, error):
    mocker.patch("time.sleep")
    catalog = CatalogBuilder().with_stream("user_users", SyncMode.full_refresh).build()

    with requests_mock.Mocker() as http_mock:
        http_mock.post(TOKEN_URL, json={"access_token": "tok", "expires_in": 3600})
        users = http_mock.get(f"{API_URL}/users", [{"exc": error}, {"json": {"entities": [{"id": "1"}]}}])

        output = read(SourceGenesys(), CONFIG, catalog)

    assert [record.record.data["id"] for record in output.records] == ["1"]
    assert not output.errors
    assert users.call_count == 2


def test_read_fails_only_the_stream_without_permission():
    """A stream that is marked complete with no records would empty its table in Full Refresh Overwrite mode."""
    catalog = (
        CatalogBuilder()
        .with_stream("telephony_providers_edges_trunks", SyncMode.full_refresh)
        .with_stream("user_users", SyncMode.full_refresh)
        .build()
    )

    with requests_mock.Mocker() as http_mock:
        http_mock.post(TOKEN_URL, json={"access_token": "tok", "expires_in": 3600})
        http_mock.get(f"{API_URL}/telephony/providers/edges/trunks", status_code=403, json={"code": "missing.any.permissions"})
        http_mock.get(f"{API_URL}/users", json={"entities": [{"id": "1"}]})

        output = read(SourceGenesys(), CONFIG, catalog)

    assert [(record.record.stream, record.record.data["id"]) for record in output.records] == [("user_users", "1")]
    assert output.get_stream_statuses("telephony_providers_edges_trunks")[-1] == AirbyteStreamStatus.INCOMPLETE
    assert output.get_stream_statuses("user_users")[-1] == AirbyteStreamStatus.COMPLETE
    stream_error = output.errors[0].trace.error
    assert stream_error.stream_descriptor.name == "telephony_providers_edges_trunks"
    assert stream_error.failure_type == FailureType.config_error
    assert "403" in stream_error.message
