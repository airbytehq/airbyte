# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json

import pytest

from airbyte_cdk.models import FailureType, StreamDescriptor, SyncMode
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.mock_http.request import ANY_QUERY_PARAMS

from . import HubspotTestCase


@pytest.mark.parametrize(
    ("stream", "path"),
    [
        ("contacts", "/crm/v3/objects/contact"),
        ("list_memberships", "/crm/v3/lists/42/memberships"),
    ],
)
def test_crm_list_http_431_fails_without_retry(config: dict, stream: str, path: str) -> None:
    with HttpMocker() as http_mocker:
        HubspotTestCase.mock_custom_objects(http_mocker)
        if stream == "contacts":
            HubspotTestCase.mock_properties(http_mocker, "contact", {"email": "string"})
        else:
            http_mocker.post(
                HttpRequest("https://api.hubapi.com/crm/v3/lists/search", body={"count": 1000}),
                HttpResponse(json.dumps({"lists": [{"listId": "42", "updatedAt": "2022-02-25T16:43:11Z"}]}), 200),
            )
        request = HttpRequest(f"https://api.hubapi.com{path}", query_params=ANY_QUERY_PARAMS)
        http_mocker.get(request, HttpResponse("Request Header Fields Too Large", 431))

        output = HubspotTestCase.read_from_stream(config, stream, SyncMode.full_refresh)

        http_mocker.assert_number_of_calls(request, 1)
        stream_errors = [
            trace.trace.error for trace in output.errors if trace.trace.error.stream_descriptor == StreamDescriptor(name=stream)
        ]
        assert len(stream_errors) == 1
        error = stream_errors[0]
        assert error.failure_type == FailureType.system_error
        assert "https://" not in error.message
        assert error.message == f"HubSpot rejected the request for stream '{stream}' as too large (HTTP 431)."
