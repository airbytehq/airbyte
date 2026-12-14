# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from unittest.mock import Mock, patch

import pytest
from conftest import get_source

from airbyte_cdk.models import FailureType, Status, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.utils import AirbyteTracedException


@pytest.mark.parametrize("subdomain", ["a/b", "a?b", "a#b", "a@b", "https://x.workable.com", "x.workable.com"])
def test_invalid_account_subdomain_is_rejected_before_http(subdomain: str) -> None:
    config = {"api_key": "test-token", "account_subdomain": subdomain, "start_date": "20240101T000000Z"}
    message = (
        "Configuration field 'account_subdomain' does not match the required format. "
        "Enter only your Workable account subdomain (e.g. mycompany for mycompany.workable.com), not a URL or domain."
    )
    with patch("requests.sessions.Session.send", side_effect=AssertionError("Unexpected HTTP request")) as send:
        status = get_source(config).check(Mock(), config)
        assert status.status == Status.FAILED
        assert message in status.message

        with pytest.raises(AirbyteTracedException) as error:
            get_source(config).streams(config)
        assert error.value.failure_type == FailureType.config_error
        assert error.value.message == message
        send.assert_not_called()


@pytest.mark.parametrize("subdomain", ["mycompany", "Test-432879", "a", "a" * 63])
def test_valid_account_subdomain_requests_workable_jobs(subdomain: str) -> None:
    config = {"api_key": "test-token", "account_subdomain": subdomain, "start_date": "20240101T000000Z"}
    request = HttpRequest(
        url=f"https://{subdomain.lower()}.workable.com/spi/v3/jobs",
        query_params={"created_after": config["start_date"], "limit": "100"},
        headers={"Authorization": "Bearer test-token"},
    )
    catalog = CatalogBuilder().with_stream("jobs", SyncMode.full_refresh).build()

    with HttpMocker() as http_mocker:
        http_mocker.get(request, HttpResponse('{"jobs": [{"id": "first"}], "paging": {}}', 200))
        output = read(get_source(config), config=config, catalog=catalog)

        assert output.errors == []
        assert [message.record.data["id"] for message in output.records] == ["first"]
        http_mocker.assert_number_of_calls(request, 1)
