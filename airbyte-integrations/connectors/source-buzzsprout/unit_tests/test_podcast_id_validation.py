# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import logging
from unittest.mock import patch

import pytest
from unit_tests.conftest import get_source

from airbyte_cdk.models import FailureType, Status, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import ExpectedOutcome, read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse


_CONFIG = {"api_key": "key", "podcast_id": "123", "start_date": "2024-01-01T00:00:00Z"}


@pytest.mark.parametrize(
    "podcast_id", ["123/extra", "123?query", "123#fragment", "123@name", "https://example.invalid", "www.buzzsprout.com"]
)
def test_read_rejects_invalid_podcast_id_before_http(podcast_id: str) -> None:
    config = {**_CONFIG, "podcast_id": podcast_id}
    catalog = CatalogBuilder().with_stream("episodes", SyncMode.full_refresh).build()

    with patch("requests.sessions.Session.send", side_effect=AssertionError("Unexpected HTTP request")) as send:
        output = read(get_source(config), config=config, catalog=catalog, expected_outcome=ExpectedOutcome.EXPECT_UNCAUGHT_ERROR)

    send.assert_not_called()
    assert len(output.errors) == 1
    error = output.errors[0].trace.error
    assert error.failure_type == FailureType.config_error
    assert error.message == (
        "Configuration field 'podcast_id' does not match the required format. "
        "Enter only the digits of your Buzzsprout podcast ID, not a URL or domain."
    )


def test_check_accepts_numeric_podcast_id() -> None:
    request = HttpRequest("https://www.buzzsprout.com/api/123/episodes.json")
    with HttpMocker() as http_mocker:
        http_mocker.get(request, HttpResponse(body="[]"))

        status = get_source(_CONFIG).check(logging.getLogger(__name__), _CONFIG)

        assert status.status == Status.SUCCEEDED
        http_mocker.assert_number_of_calls(request, 1)
