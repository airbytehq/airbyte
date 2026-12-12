# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import re

import pytest
from freezegun import freeze_time
from requests_mock import Mocker

from airbyte_cdk.models import FailureType, StreamDescriptor, SyncMode
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.mock_http.request import ANY_QUERY_PARAMS

from . import HubspotTestCase
from .request_builders.api import CustomObjectsRequestBuilder


def _assert_request_too_large(output: EntrypointOutput, stream: str) -> None:
    stream_errors = [trace.trace.error for trace in output.errors if trace.trace.error.stream_descriptor == StreamDescriptor(name=stream)]
    assert len(stream_errors) == 1
    error = stream_errors[0]
    assert error.failure_type == FailureType.system_error
    assert "https://" not in error.message
    assert error.message == f"HubSpot rejected the request for stream '{stream}' as too large (HTTP 431)."


@pytest.mark.parametrize(
    ("stream", "path"),
    [
        ("contacts", "/crm/v3/objects/contact"),
        ("list_memberships", "/crm/v3/lists/42/memberships"),
        ("custom_object_contacts", "/crm/v3/objects/p123_contacts"),
    ],
)
def test_crm_list_http_431_fails_without_retry(config: dict, stream: str, path: str) -> None:
    with HttpMocker() as http_mocker:
        if stream == "custom_object_contacts":
            config = config | {"prefix_colliding_custom_objects": True}
            custom_object = {
                "name": "contacts",
                "fullyQualifiedName": "p123_contacts",
                "objectTypeId": "2-123",
                "properties": [{"name": "email", "type": "string", "fieldType": "text"}],
            }
            http_mocker.get(
                CustomObjectsRequestBuilder().build(),
                HttpResponse(json.dumps({"results": [custom_object]}), 200),
            )
        else:
            HubspotTestCase.mock_custom_objects(http_mocker)
        if stream == "contacts":
            HubspotTestCase.mock_properties(http_mocker, "contact", {"email": "string"})
        elif stream == "list_memberships":
            http_mocker.post(
                HttpRequest("https://api.hubapi.com/crm/v3/lists/search", body={"count": 1000}),
                HttpResponse(json.dumps({"lists": [{"listId": "42", "updatedAt": "2022-02-25T16:43:11Z"}]}), 200),
            )
        request = HttpRequest(f"https://api.hubapi.com{path}", query_params=ANY_QUERY_PARAMS)
        http_mocker.get(request, HttpResponse("Request Header Fields Too Large", 431))

        output = HubspotTestCase.read_from_stream(config, stream, SyncMode.full_refresh)

        http_mocker.assert_number_of_calls(request, 1)
        _assert_request_too_large(output, stream)


@pytest.mark.parametrize(
    ("config_key", "from_object", "stream_name", "association"),
    [
        ("association_streams", "companies", "associations_companies_deals", {}),
        ("custom_object_association_streams", "2-123", "custom_links", {"stream_name": "custom_links # report"}),
    ],
)
@freeze_time("2024-03-02T00:00:00Z")
def test_association_http_431_names_resolved_stream(
    requests_mock: Mocker, config: dict, config_key: str, from_object: str, stream_name: str, association: dict
) -> None:
    config = config | {"start_date": "2024-03-01T00:00:00Z", config_key: [{"from_object": from_object, "to_object": "deals"} | association]}
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={"results": []})
    requests_mock.post(
        f"https://api.hubapi.com/crm/v3/objects/{from_object}/search",
        json={"results": [{"id": "123", "properties": {"hs_lastmodifieddate": "2024-03-01T12:00:00.000Z"}}]},
    )
    rejected_request = requests_mock.post(
        f"https://api.hubapi.com/crm/v4/associations/{from_object}/deals/batch/read",
        text="Request Header Fields Too Large",
        status_code=431,
    )

    output = HubspotTestCase.read_from_stream(config, stream_name, SyncMode.full_refresh)

    assert rejected_request.call_count == 1
    _assert_request_too_large(output, stream_name)


def test_properties_http_431_names_stream(requests_mock: Mocker, config: dict) -> None:
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={"results": []})
    requests_mock.get(re.compile(r"^https://api\.hubapi\.com/crm/v3/properties/"), json={"results": []})
    rejected_request = requests_mock.get(
        "https://api.hubapi.com/crm/v3/properties/contact", text="Request Header Fields Too Large", status_code=431
    )

    output = HubspotTestCase.read_from_stream(config, "properties", SyncMode.full_refresh)

    assert rejected_request.call_count == 1
    _assert_request_too_large(output, "properties")
