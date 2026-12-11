# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import logging
import re
from typing import Any, Mapping, Set

import pytest

from airbyte_cdk.models import AirbyteConnectionStatus, Status
from airbyte_cdk.test.mock_http import HttpMocker
from unit_tests.conftest import CONFIG, STREAM_ENDPOINTS, get_source, json_response, list_request, load_raw_manifest


CHECKED_STREAM_NAMES = ["companies", "endusers"]
PLANHAT_SOFT_QUOTA_SAFE_WORKER_COUNT = 2


def run_check() -> AirbyteConnectionStatus:
    return get_source(CONFIG).check(logging.getLogger("airbyte"), CONFIG)


def connection_specification() -> Mapping[str, Any]:
    return get_source(CONFIG).spec(logging.getLogger("airbyte")).connectionSpecification


def test_spec_requires_only_the_api_token() -> None:
    assert connection_specification()["required"] == ["api_token"]


def test_spec_marks_api_token_as_secret_string() -> None:
    api_token_property = connection_specification()["properties"]["api_token"]

    assert api_token_property["type"] == "string"
    assert api_token_property["airbyte_secret"] is True


def test_check_succeeds_when_companies_and_endusers_respond(http_mocker: HttpMocker) -> None:
    for checked_stream_name in CHECKED_STREAM_NAMES:
        http_mocker.get(list_request(checked_stream_name, with_auth_header=True), json_response([{"_id": f"{checked_stream_name}-1"}]))

    connection_status = run_check()

    assert connection_status.status == Status.SUCCEEDED


def test_check_succeeds_for_a_tenant_without_companies_or_endusers(http_mocker: HttpMocker) -> None:
    for checked_stream_name in CHECKED_STREAM_NAMES:
        http_mocker.get(list_request(checked_stream_name), json_response([]))

    connection_status = run_check()

    assert connection_status.status == Status.SUCCEEDED


@pytest.mark.parametrize("rejected_token_status_code", [401, 403])
def test_check_fails_when_api_token_is_rejected(http_mocker: HttpMocker, rejected_token_status_code: int) -> None:
    http_mocker.get(list_request("companies"), json_response({"error": "rejected"}, rejected_token_status_code))

    connection_status = run_check()

    assert connection_status.status == Status.FAILED


def test_concurrency_is_pinned_to_two_workers() -> None:
    concurrency_level = load_raw_manifest()["concurrency_level"]

    assert concurrency_level["type"] == "ConcurrencyLevel"
    assert concurrency_level["default_concurrency"] == PLANHAT_SOFT_QUOTA_SAFE_WORKER_COUNT
    assert concurrency_level["max_concurrency"] == PLANHAT_SOFT_QUOTA_SAFE_WORKER_COUNT


def test_every_defined_stream_is_registered_in_streams_and_auto_import_schema() -> None:
    manifest = load_raw_manifest()

    defined_stream_names = set(manifest["definitions"]["streams"])
    registered_stream_references = {stream["$ref"] for stream in manifest["streams"]}
    auto_import_schema_stream_names = set(manifest["metadata"]["autoImportSchema"])

    assert defined_stream_names == set(STREAM_ENDPOINTS)
    assert registered_stream_references == {f"#/definitions/streams/{stream_name}" for stream_name in STREAM_ENDPOINTS}
    assert auto_import_schema_stream_names == set(STREAM_ENDPOINTS)


def test_every_stream_has_its_own_schema() -> None:
    manifest = load_raw_manifest()

    schema_references = {
        stream_name: stream_definition["schema_loader"]["schema"]["$ref"]
        for stream_name, stream_definition in manifest["definitions"]["streams"].items()
    }

    assert schema_references == {stream_name: f"#/schemas/{stream_name}" for stream_name in STREAM_ENDPOINTS}
    assert set(manifest["schemas"]) == set(STREAM_ENDPOINTS)


def test_every_stream_extends_the_shared_base_stream() -> None:
    stream_definitions = load_raw_manifest()["definitions"]["streams"]

    base_stream_references = {stream_definition["$ref"] for stream_definition in stream_definitions.values()}

    assert base_stream_references == {"#/definitions/base_stream"}


def stream_names_listed_in_manifest_description() -> Set[str]:
    description_list_items = re.findall(r"^\s*- (.+)$", load_raw_manifest()["description"], flags=re.MULTILINE)

    return {re.sub(r"^\[(.+?)\]\(.*\)$", r"\1", list_item.strip()) for list_item in description_list_items}


def test_manifest_description_lists_exactly_the_planhat_streams() -> None:
    assert stream_names_listed_in_manifest_description() == set(STREAM_ENDPOINTS)
