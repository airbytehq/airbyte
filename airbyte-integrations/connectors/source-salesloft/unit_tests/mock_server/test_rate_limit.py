# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import pytest
from conftest import get_source

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from mock_server.config import ConfigBuilder


RATE_LIMIT_WINDOW_SECONDS = 60


@pytest.mark.parametrize(
    "stream_name, path",
    [
        pytest.param("users", "users", id="shared_error_handler"),
        pytest.param("emails_scoped_fields", "activities/emails", id="stream_error_handler"),
    ],
)
def test_read_continues_after_the_rate_limit_window(requests_mock, monkeypatch, stream_name: str, path: str) -> None:
    waits = []
    # The CDK also sleeps for less than one second when it polls its worker threads.
    monkeypatch.setattr("time.sleep", lambda seconds: waits.append(seconds) if seconds >= 1 else None)

    def respond(_, context) -> dict:
        if sum(waits) < RATE_LIMIT_WINDOW_SECONDS:
            context.status_code = 429
            return {}
        return {"data": [{"id": 101, "updated_at": "2020-01-02T00:00:00Z"}], "metadata": {"paging": {"next_page": None}}}

    requests_mock.get(f"https://api.salesloft.com/v2/{path}", json=respond)
    config = ConfigBuilder().with_api_key("test-api-key").build()

    output = read(get_source(config), config, CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build())

    assert not output.errors
    assert {record.record.data["id"] for record in output.records} == {101}
    assert waits == [11, 21, 41]
