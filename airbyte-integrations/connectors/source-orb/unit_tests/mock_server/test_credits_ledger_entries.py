# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json

import pytest

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse


_BASE_URL = "https://api.billwithorb.com/v1"
_CONFIG = {"api_key": "test-token", "start_date": "2025-01-01T00:00:00Z", "end_date": "2025-01-02T00:00:00Z"}
_DATES = {"limit": "50", "created_at[gte]": "2025-01-01T00:00:00+00:00", "created_at[lte]": "2025-01-02T00:00:00+00:00"}


def _ledger_request(customer_id):
    return HttpRequest(f"{_BASE_URL}/customers/{customer_id}/credits/ledger", query_params={"entry_status": "committed", **_DATES})


def _response(*items):
    return HttpResponse(json.dumps({"data": list(items)}))


def _customer(index):
    return {"id": f"customer-{index}", "created_at": "2025-01-01T06:00:00Z"}


def _entry(index):
    return {
        "id": f"entry-{index}",
        "created_at": f"2025-01-01T1{index}:00:00Z",
        "amount": 5,
        "customer": {"id": f"customer-{index}"},
        "credit_block": {"id": f"block-{index}", "expiry_date": "2026-01-01T00:00:00Z", "per_unit_cost_basis": 0.5},
        "event_id": f"event-{index}",
    }


def _record(index):
    return {
        "id": f"entry-{index}",
        "created_at": f"2025-01-01T1{index}:00:00Z",
        "amount": 5,
        "customer_id": f"customer-{index}",
        "block_expiry_date": "2026-01-01T00:00:00Z",
        "credit_block_id": f"block-{index}",
        "credit_block_per_unit_cost_basis": 0.5,
        "event": {"id": f"event-{index}"},
    }


@pytest.mark.parametrize("rate_limited", [False, True])
def test_ledger_entries_of_all_customers_are_read(get_source, rate_limited) -> None:
    first_answers = [HttpResponse(json.dumps({"title": "Too many requests"}), 429)] if rate_limited else []
    catalog = CatalogBuilder().with_stream("credits_ledger_entries", SyncMode.incremental).build()
    first_request, second_request = _ledger_request("customer-1"), _ledger_request("customer-2")
    with HttpMocker() as mocker:
        mocker.get(HttpRequest(f"{_BASE_URL}/customers", query_params=_DATES), _response(_customer(1), _customer(2)))
        mocker.get(first_request, [*first_answers, _response(_entry(1))])
        mocker.get(second_request, _response(_entry(2)))
        output = read(get_source(_CONFIG, catalog), _CONFIG, catalog)

        assert not output.errors
        assert sorted((message.record.data for message in output.records), key=lambda record: record["id"]) == [_record(1), _record(2)]
        mocker.assert_number_of_calls(first_request, 2 if rate_limited else 1)
        mocker.assert_number_of_calls(second_request, 1)

    state = output.most_recent_state.stream_state.__dict__
    assert {item["partition"]["customer_id"]: item["cursor"] for item in state["states"]} == {
        "customer-1": {"created_at": "2025-01-01T11:00:00+00:00"},
        "customer-2": {"created_at": "2025-01-01T12:00:00+00:00"},
    }
