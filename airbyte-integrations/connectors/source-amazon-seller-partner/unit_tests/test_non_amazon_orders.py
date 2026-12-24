#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

"""
Tests for the NonAmazonOrders and NonAmazonOrderItems streams. Orders of the Non-Amazon marketplace of the United
States, such as Multi-Channel Fulfillment orders, are read by streams of their own, which leave Orders and OrderItems
as they are.
"""

import logging
import re
from typing import Any, Dict, List, Optional
from urllib.parse import parse_qs, urlparse

import pytest
from freezegun import freeze_time

from airbyte_cdk.models import Status, SyncMode

from .conftest import get_source, get_stream_by_name
from .integration.config import NOW, ConfigBuilder
from .integration.utils import read_output


logger = logging.getLogger("airbyte")

US = "ATVPDKIKX0DER"
CA = "A2EUQ1WTGCTBG2"
NON_AMAZON_US = "A2ZV50J4W1RKNI"

NON_AMAZON_STREAMS = ["NonAmazonOrders", "NonAmazonOrderItems"]

ORDERS_URL = "https://sellingpartnerapi-na.amazon.com/orders/v0/orders"
ORDER_ITEMS_URL = re.compile(r"https://sellingpartnerapi-na\.amazon\.com/orders/v0/orders/[^/?]+/orderItems", re.IGNORECASE)


def _config_builder(region: str = "US", additional_marketplaces: Optional[List[str]] = None, account_type: str = "Seller") -> ConfigBuilder:
    builder = ConfigBuilder().with_account_type(account_type)
    builder.build()["region"] = region
    if additional_marketplaces is not None:
        builder.with_additional_marketplaces(additional_marketplaces)
    return builder


def _config(region: str = "US", additional_marketplaces: Optional[List[str]] = None, account_type: str = "Seller") -> Dict[str, Any]:
    return dict(_config_builder(region, additional_marketplaces, account_type).build())


def _stream_names(config: Dict[str, Any]) -> List[str]:
    source = get_source(config)
    return [stream.name for stream in source.streams(source._config)]


def _mock_orders_api(requests_mock):
    """
    Mocks the Orders API: every requested marketplace has one order, which has one item. Returns the mocks of the
    orders and of the order items requests.
    """
    requests_mock.register_uri(
        "POST",
        "https://api.amazon.com/auth/o2/token",
        status_code=200,
        json={"access_token": "access_token", "expires_in": "3600"},
    )

    def orders_response(request, context):
        marketplace_ids = parse_qs(urlparse(request.url).query)["MarketplaceIds"][0].split(",")
        orders = [
            {"AmazonOrderId": f"order-{marketplace_id}", "MarketplaceId": marketplace_id, "LastUpdateDate": "2023-01-15T00:00:00Z"}
            for marketplace_id in marketplace_ids
        ]
        return {"payload": {"Orders": orders}}

    def order_items_response(request, context):
        amazon_order_id = urlparse(request.url).path.split("/")[-2]
        return {"payload": {"AmazonOrderId": amazon_order_id, "OrderItems": [{"OrderItemId": f"item-of-{amazon_order_id}"}]}}

    orders = requests_mock.register_uri("GET", ORDERS_URL, status_code=200, json=orders_response)
    order_items = requests_mock.register_uri("GET", ORDER_ITEMS_URL, status_code=200, json=order_items_response)
    return orders, order_items


def _requested_marketplace_ids(orders_mock) -> List[str]:
    """The `MarketplaceIds` parameter of every request sent to the orders endpoint."""
    return [parse_qs(urlparse(request.url).query)["MarketplaceIds"][0] for request in orders_mock.request_history]


class TestAvailability:
    @pytest.mark.parametrize(
        "region, additional_marketplaces, account_type, expected_available",
        [
            pytest.param("US", None, "Seller", True, id="us_seller"),
            pytest.param("US", ["CA"], "Seller", True, id="us_seller_with_additional_marketplaces"),
            pytest.param("CA", ["US"], "Seller", True, id="us_as_additional_marketplace"),
            pytest.param("CA", None, "Seller", False, id="seller_without_the_us_marketplace"),
            pytest.param("CA", ["MX"], "Seller", False, id="several_marketplaces_without_the_us_marketplace"),
            pytest.param("DE", None, "Seller", False, id="seller_of_another_endpoint"),
            pytest.param("US", None, "Vendor", False, id="us_vendor"),
        ],
    )
    def test_streams_exist_for_seller_accounts_that_sync_the_us_marketplace(
        self, region, additional_marketplaces, account_type, expected_available
    ):
        stream_names = _stream_names(_config(region, additional_marketplaces, account_type))

        assert [name for name in stream_names if name in NON_AMAZON_STREAMS] == (NON_AMAZON_STREAMS if expected_available else [])

    @pytest.mark.parametrize("additional_marketplaces", [None, ["CA"]])
    def test_streams_are_listed_last_and_change_no_other_stream(self, additional_marketplaces):
        with_us = _stream_names(_config("US", additional_marketplaces))
        without_us = _stream_names(_config("CA", ["MX"] if additional_marketplaces else None))

        # The first stream is the one the connection check reads, so new streams must come after it.
        assert with_us[-2:] == NON_AMAZON_STREAMS
        assert with_us[:-2] == without_us

    @pytest.mark.parametrize(
        "stream_name, source_stream_name",
        [
            pytest.param("NonAmazonOrders", "Orders", id="orders"),
            pytest.param("NonAmazonOrderItems", "OrderItems", id="order_items"),
        ],
    )
    def test_streams_have_the_schema_key_and_cursor_of_orders(self, stream_name, source_stream_name):
        config = _config("US")
        stream = get_stream_by_name(stream_name, config).as_airbyte_stream()
        source_stream = get_stream_by_name(source_stream_name, config).as_airbyte_stream()

        assert stream.json_schema == source_stream.json_schema
        assert stream.source_defined_primary_key == source_stream.source_defined_primary_key
        assert stream.default_cursor_field == source_stream.default_cursor_field
        assert stream.supported_sync_modes == source_stream.supported_sync_modes


@pytest.mark.usefixtures("no_requests_cache")
class TestRead:
    @pytest.mark.parametrize("additional_marketplaces", [None, ["CA"]])
    @freeze_time(NOW.isoformat())
    def test_non_amazon_orders_request_the_non_amazon_marketplace_only(self, requests_mock, additional_marketplaces):
        orders_mock, _ = _mock_orders_api(requests_mock)

        output = read_output(_config_builder("US", additional_marketplaces), "NonAmazonOrders", SyncMode.incremental)

        assert set(_requested_marketplace_ids(orders_mock)) == {NON_AMAZON_US}
        assert [(record.record.data["AmazonOrderId"], record.record.data["MarketplaceId"]) for record in output.records] == [
            (f"order-{NON_AMAZON_US}", NON_AMAZON_US)
        ]
        assert {record.record.stream for record in output.records} == {"NonAmazonOrders"}
        state = output.most_recent_state
        assert state.stream_descriptor.name == "NonAmazonOrders"
        assert "LastUpdateDate" in state.stream_state.__dict__

    @freeze_time(NOW.isoformat())
    def test_non_amazon_order_items_belong_to_non_amazon_orders(self, requests_mock):
        orders_mock, _ = _mock_orders_api(requests_mock)

        output = read_output(_config_builder("US", ["CA"]), "NonAmazonOrderItems", SyncMode.incremental)

        # The parent stream is NonAmazonOrders: the orders of the Amazon marketplaces are not requested.
        assert set(_requested_marketplace_ids(orders_mock)) == {NON_AMAZON_US}
        assert [
            (record.record.data["OrderItemId"], record.record.data["AmazonOrderId"], record.record.data["MarketplaceId"])
            for record in output.records
        ] == [(f"item-of-order-{NON_AMAZON_US}", f"order-{NON_AMAZON_US}", NON_AMAZON_US)]

    @pytest.mark.parametrize(
        "stream_name, additional_marketplaces, expected_marketplace_ids",
        [
            pytest.param("Orders", None, US, id="orders"),
            pytest.param("Orders", ["CA"], f"{US},{CA}", id="orders_with_additional_marketplaces"),
            pytest.param("OrderItems", None, US, id="order_items"),
        ],
    )
    @freeze_time(NOW.isoformat())
    def test_orders_never_request_the_non_amazon_marketplace(
        self, requests_mock, stream_name, additional_marketplaces, expected_marketplace_ids
    ):
        orders_mock, _ = _mock_orders_api(requests_mock)

        output = read_output(_config_builder("US", additional_marketplaces), stream_name, SyncMode.incremental)

        assert set(_requested_marketplace_ids(orders_mock)) == {expected_marketplace_ids}
        assert all(record.record.data["MarketplaceId"] != NON_AMAZON_US for record in output.records)

    @freeze_time("2017-02-25T00:00:00Z")
    def test_connection_check_does_not_request_the_non_amazon_marketplace(self, requests_mock):
        orders_mock, _ = _mock_orders_api(requests_mock)
        config = _config("US")
        config["replication_start_date"] = "2017-01-25T00:00:00Z"
        config["replication_end_date"] = "2017-02-25T00:00:00Z"
        source = get_source(config)

        # A source of an account without Non-Amazon orders must pass the check as before.
        result = source.check(logger, source._config)

        assert result.status == Status.SUCCEEDED
        assert set(_requested_marketplace_ids(orders_mock)) == {US}
