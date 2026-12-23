# Copyright (c) 2025 Airbyte, Inc., all rights reserved.

import json

import pytest
from freezegun import freeze_time

from airbyte_cdk.models import AirbyteStreamStatus, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.state_builder import StateBuilder
from unit_tests.mock_server.config import ConfigBuilder
from unit_tests.mock_server.conftest import create_source
from unit_tests.mock_server.helpers import (
    API_BASE,
    build_error_response,
    build_full_refresh_query,
    build_stream_response,
    get_schema_fields,
    setup_full_refresh_parent_mocks,
)


_CUSTOMER_ID = "1234567890"

_STREAM_RECORDS = {
    "ad_group_criterion": {
        "adGroup": {"id": "400001"},
        "adGroupCriterion": {
            "resourceName": "customers/1234567890/adGroupCriteria/400001~600001",
            "adGroup": "customers/1234567890/adGroups/400001",
            "criterionId": "600001",
        },
        "changeStatus": {"lastChangeDateTime": "2024-01-05 12:00:00"},
    },
    "ad_listing_group_criterion": {
        "adGroup": {"id": "400001"},
        "adGroupCriterion": {
            "resourceName": "customers/1234567890/adGroupCriteria/400001~600002",
            "criterionId": "600002",
        },
        "changeStatus": {"lastChangeDateTime": "2024-01-05 12:00:00"},
    },
    "campaign_criterion": {
        "campaign": {"id": "700001"},
        "campaignCriterion": {
            "resourceName": "customers/1234567890/campaignCriteria/700001~600003",
            "campaign": "customers/1234567890/campaigns/700001",
        },
        "changeStatus": {"lastChangeDateTime": "2024-01-05 12:00:00"},
    },
}

_KEY_FIELD_CHECKS = {
    "ad_group_criterion": ("ad_group.id", 400001),
    "ad_listing_group_criterion": ("ad_group.id", 400001),
    "campaign_criterion": ("campaign.id", 700001),
}

CRITERION_STREAMS = [
    "ad_group_criterion",
    "ad_listing_group_criterion",
    "campaign_criterion",
]


@pytest.mark.parametrize(
    "stream_name",
    [pytest.param(s, id=s) for s in CRITERION_STREAMS],
)
def test_criterion_full_refresh(stream_name):
    config = ConfigBuilder().with_start_date("2024-01-01").with_end_date("2024-01-14").build()
    with HttpMocker() as http_mocker:
        setup_full_refresh_parent_mocks(http_mocker)
        http_mocker.post(
            HttpRequest(
                url=f"{API_BASE}/customers/{_CUSTOMER_ID}/googleAds:searchStream",
                body=json.dumps({"query": build_full_refresh_query(stream_name, exclude_transformation_fields=True)}),
            ),
            build_stream_response([_STREAM_RECORDS[stream_name]]),
        )

        catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
        source = create_source(config=config, catalog=catalog)
        output = read(source, config=config, catalog=catalog)

    assert len(output.records) == 1
    record = output.records[0].record.data
    key_field, expected_value = _KEY_FIELD_CHECKS[stream_name]
    assert record[key_field] == expected_value


@pytest.mark.parametrize(
    "stream_name",
    [pytest.param(s, id=s) for s in CRITERION_STREAMS],
)
def test_criterion_403_fails_stream(stream_name):
    config = ConfigBuilder().with_start_date("2024-01-01").with_end_date("2024-01-14").build()
    with HttpMocker() as http_mocker:
        setup_full_refresh_parent_mocks(http_mocker)
        http_mocker.post(
            HttpRequest(
                url=f"{API_BASE}/customers/{_CUSTOMER_ID}/googleAds:searchStream",
                body=json.dumps({"query": build_full_refresh_query(stream_name, exclude_transformation_fields=True)}),
            ),
            HttpResponse(
                body=json.dumps({"error": {"code": 403, "message": "Permission denied"}}),
                status_code=403,
            ),
        )

        catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
        source = create_source(config=config, catalog=catalog)
        output = read(source, config=config, catalog=catalog)

    assert len(output.records) == 0
    assert [error.trace.error.failure_type.value for error in output.errors if error.trace.error.stream_descriptor] == ["config_error"]
    assert output.get_stream_statuses(stream_name)[-1] == AirbyteStreamStatus.INCOMPLETE


@freeze_time("2024-01-14 12:00:00")
def test_incremental_criterion_denied_after_successful_change_status():
    stream_name = "ad_group_criterion"
    config = ConfigBuilder().with_start_date("2024-01-01").build()
    cursor = "change_status.last_change_date_time"
    state = (
        StateBuilder()
        .with_stream_state(
            stream_name,
            {"parent_state": {"change_status": {"state": {cursor: "2024-01-10 00:00:00.000000"}}}, "use_global_cursor": True},
        )
        .build()
    )
    resource = "customers/1234567890/adGroupCriteria/400001~600001"
    change = {
        "changeStatus": {
            "adGroupCriterion": resource,
            "resourceStatus": "CHANGED",
            "lastChangeDateTime": "2024-01-12 12:00:00.000000",
        }
    }
    lookup = (
        f"SELECT {', '.join(get_schema_fields('change_status'))} FROM change_status "
        f"WHERE {cursor} BETWEEN '2024-01-10 00:00:00.000000' AND '2024-01-14 12:00:00.000000' "
        f"AND change_status.resource_type = AD_GROUP_CRITERION ORDER BY {cursor} ASC LIMIT 10000"
    )
    fields = build_full_refresh_query(stream_name, exclude_transformation_fields=True).split(" FROM ")[0]
    report = f"{fields}\n  FROM ad_group_criterion\n WHERE ad_group_criterion.resource_name IN ('{resource}')\n"
    with HttpMocker() as http_mocker:
        setup_full_refresh_parent_mocks(http_mocker)
        http_mocker.post(
            HttpRequest(url=f"{API_BASE}/customers/{_CUSTOMER_ID}/googleAds:search", body=json.dumps({"query": lookup})),
            HttpResponse(body=json.dumps({"results": [change]}), status_code=200),
        )
        http_mocker.post(
            HttpRequest(url=f"{API_BASE}/customers/{_CUSTOMER_ID}/googleAds:searchStream", body=json.dumps({"query": report})),
            build_error_response(403, "The caller does not have permission"),
        )
        catalog = CatalogBuilder().with_stream(stream_name, SyncMode.incremental).build()
        source = create_source(config=config, catalog=catalog, state=state)
        output = read(source, config=config, catalog=catalog, state=state)

    assert not output.records
    errors = [m.trace.error for m in output.errors if m.trace.error.stream_descriptor]
    assert [error.stream_descriptor.name for error in errors] == [stream_name]
    assert errors[0].failure_type.value == "config_error"
    assert "403" in errors[0].message
    assert output.get_stream_statuses(stream_name)[-1] == AirbyteStreamStatus.INCOMPLETE
    # The parent cursor does not move past the change that the denied report request did not read.
    parent_cursors = {
        message.state.stream.stream_state.__dict__["parent_state"]["change_status"]["state"][cursor] for message in output.state_messages
    }
    assert parent_cursors == {"2024-01-10 00:00:00.000000"}
