# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import pytest

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse

from .conftest import get_source


_GROUPS_URL = "https://api.app.shortcut.com/api/v3/groups"
_CONFIG = {"api_key_2": "test-token", "start_date": "2026-01-01T00:00:00Z"}


@pytest.mark.parametrize(("stream", "expected_id"), [("groups", "group-1"), ("groups_stories", 42)])
def test_read_groups_without_unsupported_query_parameter(stream, expected_id):
    with HttpMocker() as http_mocker:
        http_mocker.get(
            HttpRequest(_GROUPS_URL, query_params={"includes_description": "true"}),
            HttpResponse(
                body='{"message": "Invalid parameters", "errors": {"includes_description": "disallowed-key"}}',
                status_code=400,
            ),
        )
        http_mocker.get(HttpRequest(_GROUPS_URL), HttpResponse(body='[{"id": "group-1"}]', status_code=200))
        if stream == "groups_stories":
            http_mocker.get(
                HttpRequest(f"{_GROUPS_URL}/group-1/stories"),
                HttpResponse(body='[{"id": 42, "updated_at": "2026-01-02T00:00:00Z"}]', status_code=200),
            )

        catalog = CatalogBuilder().with_stream(stream, SyncMode.full_refresh).build()
        output = read(get_source(_CONFIG), _CONFIG, catalog)

    assert not output.errors
    assert [message.record.data["id"] for message in output.records] == [expected_id]
