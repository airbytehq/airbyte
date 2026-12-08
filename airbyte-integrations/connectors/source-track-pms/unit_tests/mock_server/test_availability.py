# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json

import pytest

from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse

from .helpers import discovered_primary_keys, read_stream, request, response


AVAILABILITY_URL = "https://example.trackhs.com/api/v2/pms/{collection}/{parent_id}/availability"


@pytest.mark.parametrize(
    "stream,parent_path,parent_key,collection,partition_key,day",
    [
        ("units_availability", "pms/units", "units", "units", "unit_id", {"date": "2026-01-01", "count": 3}),
        ("nodes_availability", "pms/nodes", "nodes", "nodes", "node_id", {"date": "2026-01-01", "count": 3, "total": 5}),
    ],
)
@pytest.mark.parametrize("child_status", [200, 404])
def test_availability(
    stream: str, parent_path: str, parent_key: str, collection: str, partition_key: str, day: dict, child_status: int
) -> None:
    child_requests = {
        parent_id: HttpRequest(AVAILABILITY_URL.format(collection=collection, parent_id=parent_id)) for parent_id in (1, 2)
    }

    with HttpMocker() as http_mocker:
        http_mocker.get(request(parent_path), response(parent_key, [{"id": 1}, {"id": 2}]))
        for parent_id in (1, 2):
            body = [day, {**day, "date": "2026-01-02"}] if child_status == 200 else {"status": 404}
            http_mocker.get(child_requests[parent_id], HttpResponse(json.dumps(body), status_code=child_status))

        output = read_stream(stream)

        if child_status == 200:
            assert {(r.record.data[partition_key], r.record.data["date"]) for r in output.records} == {
                (1, "2026-01-01"),
                (1, "2026-01-02"),
                (2, "2026-01-01"),
                (2, "2026-01-02"),
            }
            assert all("_links" not in r.record.data for r in output.records)
        else:
            assert output.records == []
        for parent_id in (1, 2):
            http_mocker.assert_number_of_calls(child_requests[parent_id], 1)
        assert not any(log.log.level == "ERROR" for log in output.logs)


def test_availability_primary_keys() -> None:
    primary_keys = discovered_primary_keys()
    assert primary_keys["units_availability"] == [["unit_id"], ["date"]]
    assert primary_keys["nodes_availability"] == [["node_id"], ["date"]]


def test_groups_blocks_unit_id() -> None:
    with HttpMocker() as http_mocker:
        http_mocker.get(request("pms/groups"), response("groups", [{"id": 7}]))
        http_mocker.get(
            request("pms/groups/7/blocks"),
            response("blocks", [{"id": 1, "_embedded": {"unit": {"id": 42}}}, {"id": 2, "_embedded": {}}]),
        )

        output = read_stream("groups_blocks")

        assert {r.record.data["id"]: r.record.data.get("unit_id") for r in output.records} == {1: 42, 2: None}
        assert {r.record.data["group_id"] for r in output.records} == {7}
