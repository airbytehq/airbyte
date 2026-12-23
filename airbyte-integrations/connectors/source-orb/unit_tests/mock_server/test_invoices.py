# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json

import pytest

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.state_builder import StateBuilder


_CONFIG = {"api_key": "test-token", "start_date": "2025-01-01T00:00:00Z"}
_STATUSES = ["void", "paid", "issued", "synced"]


def _invoice(status: str, day: int) -> dict:
    return {
        "id": f"invoice-{status}",
        "status": status,
        "created_at": "2025-01-01T00:00:00+00:00",
        "invoice_date": f"2025-01-{day:02d}T00:00:00+00:00",
    }


def _request(invoice_date: str, **params: str) -> HttpRequest:
    return HttpRequest(
        "https://api.billwithorb.com/v1/invoices",
        query_params={"limit": "50", "status[]": _STATUSES, "invoice_date[gte]": invoice_date, **params},
    )


def test_invoices_request_all_non_draft_statuses_on_every_page(get_source) -> None:
    first_page = [_invoice("void", 5), _invoice("paid", 4)]
    second_page = [_invoice("issued", 3), _invoice("synced", 2)]
    first_request = _request("2025-01-01T00:00:00+00:00")
    second_request = _request("2025-01-01T00:00:00+00:00", cursor="page-2")
    with HttpMocker() as mocker:
        mocker.get(first_request, HttpResponse(json.dumps({"data": first_page, "pagination_metadata": {"next_cursor": "page-2"}})))
        mocker.get(second_request, HttpResponse(json.dumps({"data": second_page, "pagination_metadata": {"next_cursor": None}})))
        catalog = CatalogBuilder().with_stream("invoices", SyncMode.full_refresh).build()
        output = read(get_source(_CONFIG, catalog), _CONFIG, catalog)
        assert not output.errors
        assert [message.record.data for message in output.records] == first_page + second_page
        mocker.assert_number_of_calls(first_request, 1)
        mocker.assert_number_of_calls(second_request, 1)


@pytest.mark.parametrize(
    "lookback, expected_start",
    [
        pytest.param({}, "2025-01-03T00:00:00+00:00", id="no_lookback"),
        pytest.param({"lookback_window_days": 2}, "2025-01-01T00:00:00+00:00", id="lookback"),
    ],
)
def test_invoices_continue_from_state_of_earlier_versions(get_source, lookback, expected_start) -> None:
    config = {**_CONFIG, **lookback}
    state = StateBuilder().with_stream_state("invoices", {"invoice_date": "2025-01-03T00:00:00+00:00"}).build()
    request = _request(expected_start)
    with HttpMocker() as mocker:
        mocker.get(request, HttpResponse(json.dumps({"data": [_invoice("void", 5)]})))
        catalog = CatalogBuilder().with_stream("invoices", SyncMode.incremental).build()
        output = read(get_source(config, catalog, state), config, catalog, state)
        assert not output.errors
        assert [message.record.data["id"] for message in output.records] == ["invoice-void"]
        assert output.most_recent_state.stream_state.__dict__ == {"invoice_date": "2025-01-05T00:00:00+00:00"}
        mocker.assert_number_of_calls(request, 1)
