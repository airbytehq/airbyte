# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from typing import Any, Dict, Mapping

import pytest
from jsonschema import Draft7Validator

from airbyte_cdk.models import AirbyteStream, SyncMode
from airbyte_cdk.test.entrypoint_wrapper import discover
from airbyte_cdk.test.mock_http import HttpMocker, HttpResponse
from airbyte_cdk.test.mock_http.response_builder import (
    FieldPath,
    HttpResponseBuilder,
    RecordBuilder,
    RootPath,
    create_record_builder,
    create_response_builder,
    find_template,
)
from unit_tests.conftest import CONFIG, STREAM_ENDPOINTS, get_source, list_request, read_full_refresh, records_of


DEALS_PAGE_SIZE = STREAM_ENDPOINTS["deals"].page_size

PLANHAT_EXAMPLE_DEAL_TEMPLATE = "deals"
DEAL_WITH_EVERY_DOCUMENTED_FIELD_TEMPLATE = "deals_with_every_documented_field"

PLANHAT_DEAL_PROPERTY_TYPES = {
    "_id": "objectId",
    "name": "string",
    "companyId": "objectId",
    "companyName": "string",
    "externalId": "string",
    "sourceId": "string",
    "stage": "string",
    "ownerId": "objectId",
    "followers": "array",
    "mrr": "number",
    "arr": "number",
    "total": "number",
    "fees": "number",
    "currency": "string",
    "closeDate": "date",
    "renewalDate": "date",
    "startDate": "date",
    "endDate": "date",
    "subscriptionsCount": "number",
    "feesCount": "number",
    "activeSubscriptionsCount": "number",
    "comment": "string",
    "custom": "object",
    "path": "array",
    "createdAt": "date time",
    "updatedAt": "date time",
}

JSON_SCHEMA_TYPE_OF_PLANHAT_TYPE = {
    "objectId": "string",
    "string": "string",
    "date": "string",
    "date time": "string",
    "number": "number",
    "array": "array",
    "object": "object",
}


def deal_template(template_name: str) -> Dict[str, Any]:
    return find_template(template_name, __file__)[0]


def deal_record(template_name: str = PLANHAT_EXAMPLE_DEAL_TEMPLATE) -> RecordBuilder:
    return create_record_builder(
        find_template(template_name, __file__),
        RootPath(),
        record_id_path=FieldPath("_id"),
        record_cursor_path=FieldPath("updatedAt"),
    )


def deals_response() -> HttpResponseBuilder:
    return create_response_builder(find_template(PLANHAT_EXAMPLE_DEAL_TEMPLATE, __file__), RootPath())


def deals_page(first_deal_index: int, number_of_deals: int) -> HttpResponse:
    response = deals_response()

    for deal_index in range(first_deal_index, first_deal_index + number_of_deals):
        response.with_record(deal_record().with_id(f"deal-{deal_index}"))

    return response.build()


def discovered_deals_stream() -> AirbyteStream:
    discovered_streams = discover(get_source(CONFIG), CONFIG).catalog.catalog.streams

    return next(stream for stream in discovered_streams if stream.name == "deals")


def test_deals_schema_declares_every_documented_deal_field() -> None:
    assert set(discovered_deals_stream().json_schema["properties"]) == set(PLANHAT_DEAL_PROPERTY_TYPES)


def test_deal_with_every_documented_field_template_covers_every_documented_deal_field() -> None:
    assert set(deal_template(DEAL_WITH_EVERY_DOCUMENTED_FIELD_TEMPLATE)) == set(PLANHAT_DEAL_PROPERTY_TYPES)


def test_planhat_example_deal_template_uses_only_documented_fields() -> None:
    assert set(deal_template(PLANHAT_EXAMPLE_DEAL_TEMPLATE)) <= set(PLANHAT_DEAL_PROPERTY_TYPES)


@pytest.mark.parametrize("field_name", sorted(PLANHAT_DEAL_PROPERTY_TYPES))
def test_deals_schema_field_type_matches_planhat_property_type(field_name: str) -> None:
    declared_types = discovered_deals_stream().json_schema["properties"][field_name]["type"]

    expected_json_schema_type = JSON_SCHEMA_TYPE_OF_PLANHAT_TYPE[PLANHAT_DEAL_PROPERTY_TYPES[field_name]]

    assert declared_types == [expected_json_schema_type, "null"]


@pytest.mark.parametrize(
    "array_field_name, expected_item_schema",
    [
        ("followers", {"type": "string"}),
        ("path", {"type": "object", "properties": {"id": {"type": ["string", "null"]}, "model": {"type": ["string", "null"]}}}),
    ],
)
def test_deals_schema_array_items_match_planhat_shape(array_field_name: str, expected_item_schema: Mapping[str, Any]) -> None:
    assert discovered_deals_stream().json_schema["properties"][array_field_name]["items"] == expected_item_schema


def test_deals_schema_makes_every_field_nullable() -> None:
    non_nullable_field_names = [
        field_name
        for field_name, field_schema in discovered_deals_stream().json_schema["properties"].items()
        if "null" not in field_schema["type"]
    ]

    assert non_nullable_field_names == []


def test_deals_schema_allows_undeclared_fields() -> None:
    assert discovered_deals_stream().json_schema["additionalProperties"] is True


@pytest.mark.parametrize("template_name", [PLANHAT_EXAMPLE_DEAL_TEMPLATE, DEAL_WITH_EVERY_DOCUMENTED_FIELD_TEMPLATE])
def test_deal_template_conforms_to_deals_schema(template_name: str) -> None:
    deals_schema_validator = Draft7Validator(discovered_deals_stream().json_schema)

    schema_violations = [violation.message for violation in deals_schema_validator.iter_errors(deal_template(template_name))]

    assert schema_violations == []


def test_deals_is_full_refresh_only_with_id_primary_key() -> None:
    deals_stream = discovered_deals_stream()

    assert deals_stream.supported_sync_modes == [SyncMode.full_refresh]
    assert deals_stream.source_defined_primary_key == [["_id"]]


@pytest.mark.parametrize("template_name", [PLANHAT_EXAMPLE_DEAL_TEMPLATE, DEAL_WITH_EVERY_DOCUMENTED_FIELD_TEMPLATE])
def test_deal_is_read_unchanged(http_mocker: HttpMocker, template_name: str) -> None:
    http_mocker.get(list_request("deals"), deals_response().with_record(deal_record(template_name)).build())

    output = read_full_refresh("deals")

    assert records_of(output, "deals") == [deal_template(template_name)]
    assert not output.errors


def test_deals_request_sends_bearer_token_and_page_size_limit(http_mocker: HttpMocker) -> None:
    http_mocker.get(list_request("deals", with_auth_header=True), deals_response().with_record(deal_record()).build())

    output = read_full_refresh("deals")

    assert len(records_of(output, "deals")) == 1


def test_deals_record_keeps_fields_missing_from_schema(http_mocker: HttpMocker) -> None:
    deal_with_undeclared_field = deal_record().with_field(FieldPath("brandNewField"), "kept")

    http_mocker.get(list_request("deals"), deals_response().with_record(deal_with_undeclared_field).build())

    output = read_full_refresh("deals")

    assert records_of(output, "deals")[0]["brandNewField"] == "kept"
    assert not output.errors


def test_deals_follows_offset_pagination_until_a_short_page(http_mocker: HttpMocker) -> None:
    http_mocker.get(list_request("deals", offset=0), deals_page(0, DEALS_PAGE_SIZE))
    http_mocker.get(list_request("deals", offset=DEALS_PAGE_SIZE), deals_page(DEALS_PAGE_SIZE, DEALS_PAGE_SIZE))
    http_mocker.get(list_request("deals", offset=2 * DEALS_PAGE_SIZE), deals_page(2 * DEALS_PAGE_SIZE, 3))

    output = read_full_refresh("deals")

    read_deal_ids = [deal["_id"] for deal in records_of(output, "deals")]

    assert read_deal_ids == [f"deal-{deal_index}" for deal_index in range(2 * DEALS_PAGE_SIZE + 3)]
    assert not output.errors


def test_deals_stops_after_a_full_page_followed_by_an_empty_page(http_mocker: HttpMocker) -> None:
    http_mocker.get(list_request("deals", offset=0), deals_page(0, DEALS_PAGE_SIZE))
    http_mocker.get(list_request("deals", offset=DEALS_PAGE_SIZE), deals_response().build())

    output = read_full_refresh("deals")

    assert len(records_of(output, "deals")) == DEALS_PAGE_SIZE
    assert not output.errors


def test_deals_emits_nothing_when_tenant_has_no_deals(http_mocker: HttpMocker) -> None:
    http_mocker.get(list_request("deals"), deals_response().build())

    output = read_full_refresh("deals")

    assert records_of(output, "deals") == []
    assert not output.errors
