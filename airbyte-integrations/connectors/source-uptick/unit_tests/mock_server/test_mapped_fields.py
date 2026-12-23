# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from typing import Any

import pytest
from unit_tests.conftest import get_source

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.mock_http.request import ANY_QUERY_PARAMS
from airbyte_cdk.test.state_builder import StateBuilder
from mock_server.config import ConfigBuilder
from mock_server.request_builder import UptickRequestBuilder


_TIMESTAMPS = {"created": "2026-01-01T00:00:00.000000+0000", "updated": "2026-01-02T00:00:00.000000+0000"}
_REFERENCES = [{"type": "RelatedResource", "id": 21}, {"type": "RelatedResource", "id": 22}]


def _read_record(stream: str, attributes: dict[str, Any], relationships: dict[str, Any]) -> dict[str, Any]:
    record = {"type": "Resource", "id": 1, "attributes": {**_TIMESTAMPS, **attributes}, "relationships": relationships}
    config = ConfigBuilder().build()
    state = StateBuilder().build()
    with HttpMocker() as http_mocker:
        http_mocker.post(
            HttpRequest(
                url=UptickRequestBuilder.token_endpoint(),
                body="grant_type=password&client_id=test-client-id&client_secret=test-client-secret&username=test-user&password=test-password",
            ),
            HttpResponse(body=json.dumps({"access_token": "tok", "expires_in": 3600, "token_type": "Bearer"}), status_code=200),
        )
        http_mocker.get(
            HttpRequest(f"{UptickRequestBuilder.BASE_URL}/api/v2.16/{stream}/", query_params=ANY_QUERY_PARAMS),
            HttpResponse(body=json.dumps({"data": [record], "links": {"next": None}}), status_code=200),
        )
        output = read(
            get_source(config=config, state=state),
            config=config,
            catalog=CatalogBuilder().with_stream(stream, SyncMode.full_refresh).build(),
            state=state,
        )
    assert output.errors == []
    assert output.is_not_in_logs("does not conform")
    assert len(output.records) == 1
    return output.records[0].record.data


@pytest.mark.parametrize(
    "stream,relationship",
    [
        ("tasks", "source_service_quote"),
        ("tasks", "source_defect_quote"),
        ("properties", "parent_property"),
        ("routines", "routineservicelevel"),
        ("billingcontracts", "source_servicequote"),
        ("servicequotefixedlineitems", "routineservicetype"),
        ("servicequotedoandchargelineitems", "routineservicetype"),
    ],
)
def test_relationship_id_is_mapped(stream: str, relationship: str) -> None:
    linked = _read_record(stream, {}, {relationship: {"data": {"type": "RelatedResource", "id": 21}}})
    unlinked = _read_record(stream, {}, {relationship: {"data": None}})

    assert linked[f"{relationship}_id"] == 21
    # The protocol serializer drops top-level None values.
    assert f"{relationship}_id" not in unlinked


@pytest.mark.parametrize(
    "relationship_data,expected",
    [
        pytest.param({"data": _REFERENCES}, _REFERENCES, id="several"),
        pytest.param({"data": []}, [], id="empty"),
        pytest.param(None, [], id="missing"),
    ],
)
@pytest.mark.parametrize(
    "stream,relationship",
    [
        ("billingcontractlineitems", "levels"),
        ("servicequotefixedlineitems", "routineserviceleveltypes"),
        ("servicequotedoandchargelineitems", "routineserviceleveltypes"),
    ],
)
def test_relationship_array_is_mapped(
    stream: str, relationship: str, relationship_data: dict[str, Any] | None, expected: list[dict[str, Any]]
) -> None:
    relationships = {} if relationship_data is None else {relationship: relationship_data}
    record = _read_record(stream, {}, relationships)

    assert record[relationship] == expected


def test_appointment_attendance_is_copied() -> None:
    attended = _read_record("appointments", {"attendance_status": "attended", "attendance_minutes": 15}, {})
    unknown = _read_record("appointments", {"attendance_status": None, "attendance_minutes": None}, {})

    assert attended["attendance_status"] == "attended"
    assert attended["attendance_minutes"] == 15
    assert "attendance_status" not in unknown
    assert "attendance_minutes" not in unknown
