#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

"""
Tests for the NonAmazonOrders and NonAmazonOrderItems streams. Orders of the Non-Amazon marketplace of the United
States, such as Multi-Channel Fulfillment orders, are read by streams of their own, which leave Orders and OrderItems
as they are. A source has these streams only with the `include_non_amazon_orders` option.
"""

import logging
import re
from pathlib import Path
from typing import Any, Dict, List, Optional
from urllib.parse import parse_qs, urlparse

import pytest
import yaml
from freezegun import freeze_time

from airbyte_cdk.models import Status, SyncMode

from .conftest import get_source, get_stream_by_name
from .integration.config import NOW, ConfigBuilder
from .integration.utils import read_output


logger = logging.getLogger("airbyte")

MANIFEST_PATH = Path(__file__).parent.parent / "manifest.yaml"

US = "ATVPDKIKX0DER"
CA = "A2EUQ1WTGCTBG2"
NON_AMAZON_US = "A2ZV50J4W1RKNI"

NON_AMAZON_STREAMS = ["NonAmazonOrders", "NonAmazonOrderItems"]

ORDERS_URL = "https://sellingpartnerapi-na.amazon.com/orders/v0/orders"
ORDER_ITEMS_URL = re.compile(r"https://sellingpartnerapi-na\.amazon\.com/orders/v0/orders/[^/?]+/orderItems", re.IGNORECASE)


def _config_builder(
    region: str = "US",
    additional_marketplaces: Optional[List[str]] = None,
    account_type: str = "Seller",
    include_non_amazon_orders: Optional[bool] = True,
) -> ConfigBuilder:
    """The config of a source with the option on, unless it is given as off or, with None, not given at all."""
    builder = ConfigBuilder().with_account_type(account_type)
    builder.build()["region"] = region
    if additional_marketplaces is not None:
        builder.with_additional_marketplaces(additional_marketplaces)
    if include_non_amazon_orders:
        builder.with_non_amazon_orders()
    elif include_non_amazon_orders is not None:
        builder.build()["include_non_amazon_orders"] = False
    return builder


def _config(
    region: str = "US",
    additional_marketplaces: Optional[List[str]] = None,
    account_type: str = "Seller",
    include_non_amazon_orders: Optional[bool] = True,
) -> Dict[str, Any]:
    return dict(_config_builder(region, additional_marketplaces, account_type, include_non_amazon_orders).build())


def _stream_names(config: Dict[str, Any]) -> List[str]:
    source = get_source(config)
    return [stream.name for stream in source.streams(source._config)]


def _mock_orders_api(requests_mock, orders_per_marketplace: int = 1, order_item_id: Optional[str] = None, items_per_order: int = 1):
    """
    Mocks the Orders API: every requested marketplace has one order, or `orders_per_marketplace`, and every order has
    one item, or `items_per_order`. The items are named after their order, unless Amazon gives all of them the same
    `order_item_id`. Returns the mocks of the orders and of the order items requests.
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
            {
                "AmazonOrderId": f"order-{marketplace_id}" + (f"-{number}" if number else ""),
                "MarketplaceId": marketplace_id,
                "LastUpdateDate": "2023-01-15T00:00:00Z",
            }
            for marketplace_id in marketplace_ids
            for number in range(orders_per_marketplace)
        ]
        return {"payload": {"Orders": orders}}

    def order_items_response(request, context):
        amazon_order_id = urlparse(request.url).path.split("/")[-2]
        items = [
            {"OrderItemId": order_item_id or f"item-of-{amazon_order_id}" + (f"-{number}" if number else ""), "SellerSKU": f"sku-{number}"}
            for number in range(items_per_order)
        ]
        return {"payload": {"AmazonOrderId": amazon_order_id, "OrderItems": items}}

    orders = requests_mock.register_uri("GET", ORDERS_URL, status_code=200, json=orders_response)
    order_items = requests_mock.register_uri("GET", ORDER_ITEMS_URL, status_code=200, json=order_items_response)
    return orders, order_items


def _requested_marketplace_ids(orders_mock) -> List[str]:
    """The `MarketplaceIds` parameter of every request sent to the orders endpoint."""
    return [parse_qs(urlparse(request.url).query)["MarketplaceIds"][0] for request in orders_mock.request_history]


class TestAvailability:
    @pytest.mark.parametrize(
        "region, additional_marketplaces, account_type, include_non_amazon_orders, expected_available",
        [
            pytest.param("US", None, "Seller", True, True, id="us_seller"),
            pytest.param("US", ["CA"], "Seller", True, True, id="us_seller_with_additional_marketplaces"),
            pytest.param("CA", ["US"], "Seller", True, True, id="us_as_additional_marketplace"),
            # The Non-Amazon marketplace of the US belongs to accounts that sell on Amazon.com, and other countries have
            # their own. A source of another marketplace of the same endpoint must not read the orders its US source reads.
            pytest.param("CA", None, "Seller", True, False, id="another_marketplace_of_north_america"),
            pytest.param("MX", ["BR", "CA"], "Seller", True, False, id="several_marketplaces_of_north_america_without_the_us"),
            pytest.param("DE", None, "Seller", True, False, id="seller_of_the_europe_endpoint"),
            pytest.param("JP", None, "Seller", True, False, id="seller_of_the_far_east_endpoint"),
            pytest.param("US", None, "Vendor", True, False, id="us_vendor"),
            pytest.param("US", None, "Seller", False, False, id="option_off"),
            pytest.param("US", None, "Seller", None, False, id="option_not_set"),
            pytest.param("US", ["CA"], "Seller", None, False, id="option_not_set_with_additional_marketplaces"),
        ],
    )
    def test_streams_exist_with_the_option_for_seller_accounts_that_sync_the_us_marketplace(
        self, region, additional_marketplaces, account_type, include_non_amazon_orders, expected_available
    ):
        stream_names = _stream_names(_config(region, additional_marketplaces, account_type, include_non_amazon_orders))

        assert [name for name in stream_names if name in NON_AMAZON_STREAMS] == (NON_AMAZON_STREAMS if expected_available else [])

    def test_option_is_off_by_default(self):
        option = yaml.safe_load(MANIFEST_PATH.read_text())["spec"]["connection_specification"]["properties"]["include_non_amazon_orders"]

        assert option["type"] == "boolean"
        assert option["default"] is False
        assert "include_non_amazon_orders" not in yaml.safe_load(MANIFEST_PATH.read_text())["spec"]["connection_specification"]["required"]

    @pytest.mark.parametrize("account_type, expected_number_of_streams", [("Seller", 48), ("Vendor", 52)])
    def test_a_source_without_the_option_has_the_catalog_it_had_before(self, account_type, expected_number_of_streams):
        """Nothing is added to the catalog of a source that does not turn the option on, so no connection gets a new stream."""
        option_not_set = get_source(_config("US", None, account_type, include_non_amazon_orders=None))
        option_off = get_source(_config("US", None, account_type, include_non_amazon_orders=False))

        catalog = [stream.as_airbyte_stream() for stream in option_not_set.streams(option_not_set._config)]

        assert len(catalog) == expected_number_of_streams
        assert not any(stream.name in NON_AMAZON_STREAMS for stream in catalog)
        assert catalog == [stream.as_airbyte_stream() for stream in option_off.streams(option_off._config)]

    @pytest.mark.parametrize("additional_marketplaces", [None, ["CA"]])
    def test_streams_are_listed_last_and_change_no_other_stream(self, additional_marketplaces):
        with_option = get_source(_config("US", additional_marketplaces))
        without_option = get_source(_config("US", additional_marketplaces, include_non_amazon_orders=None))

        catalog = [stream.as_airbyte_stream() for stream in with_option.streams(with_option._config)]

        # The first stream is the one the connection check reads, so new streams must come after it.
        assert [stream.name for stream in catalog[-2:]] == NON_AMAZON_STREAMS
        assert catalog[:-2] == [stream.as_airbyte_stream() for stream in without_option.streams(without_option._config)]

    @pytest.mark.parametrize(
        "stream_name, source_stream_name",
        [
            pytest.param("NonAmazonOrders", "Orders", id="orders"),
            pytest.param("NonAmazonOrderItems", "OrderItems", id="order_items"),
        ],
    )
    def test_streams_have_the_schema_and_cursor_of_orders(self, stream_name, source_stream_name):
        config = _config("US")
        stream = get_stream_by_name(stream_name, config).as_airbyte_stream()
        source_stream = get_stream_by_name(source_stream_name, config).as_airbyte_stream()

        assert stream.json_schema == source_stream.json_schema
        assert stream.default_cursor_field == source_stream.default_cursor_field
        assert stream.supported_sync_modes == source_stream.supported_sync_modes

    def test_primary_keys(self):
        """
        The key of NonAmazonOrderItems includes the order, because Amazon returns the same OrderItemId, "0", for the items
        of a whole class of Non-Amazon orders. Orders and OrderItems keep the keys they had before the streams existed.
        """
        keys = {
            name: get_stream_by_name(name, _config("US")).as_airbyte_stream().source_defined_primary_key
            for name in ("Orders", "OrderItems", *NON_AMAZON_STREAMS)
        }

        assert keys == {
            "Orders": [["AmazonOrderId"]],
            "OrderItems": [["OrderItemId"]],
            "NonAmazonOrders": [["AmazonOrderId"]],
            "NonAmazonOrderItems": [["AmazonOrderId"], ["OrderItemId"]],
        }


@pytest.mark.usefixtures("no_requests_cache")
class TestRead:
    @pytest.mark.parametrize(
        "region, additional_marketplaces",
        [
            pytest.param("US", None, id="us"),
            pytest.param("US", ["CA"], id="us_with_additional_marketplaces"),
            pytest.param("CA", ["US"], id="us_as_additional_marketplace"),
        ],
    )
    @freeze_time(NOW.isoformat())
    def test_non_amazon_orders_request_the_non_amazon_marketplace_only(self, requests_mock, region, additional_marketplaces):
        orders_mock, _ = _mock_orders_api(requests_mock)

        output = read_output(_config_builder(region, additional_marketplaces), "NonAmazonOrders", SyncMode.incremental)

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

    @freeze_time(NOW.isoformat())
    def test_given_amazon_returns_the_same_order_item_id_for_every_order_then_the_items_have_different_keys(self, requests_mock):
        """
        The items of Non-Amazon orders can have the OrderItemId "0". A destination that deduplicates keeps one row per
        primary key, so the items of two such orders must not have the same one.
        """
        _mock_orders_api(requests_mock, orders_per_marketplace=2, order_item_id="0")
        primary_key = get_stream_by_name("NonAmazonOrderItems", _config("US")).as_airbyte_stream().source_defined_primary_key

        output = read_output(_config_builder("US"), "NonAmazonOrderItems", SyncMode.incremental)

        assert [record.record.data["OrderItemId"] for record in output.records] == ["0", "0"]
        keys = [tuple(record.record.data[field] for (field,) in primary_key) for record in output.records]
        assert sorted(keys) == [(f"order-{NON_AMAZON_US}", "0"), (f"order-{NON_AMAZON_US}-1", "0")]

    @freeze_time(NOW.isoformat())
    def test_given_two_items_with_the_same_order_item_id_in_one_order_then_they_share_the_key(self, requests_mock):
        """
        The limit of the key of NonAmazonOrderItems, which the docs name: it tells the items of different orders apart,
        not two items of the same order that both have the OrderItemId "0". Both are emitted, and a destination that
        deduplicates keeps one of them. Whether Amazon returns such an order is not known.
        """
        _mock_orders_api(requests_mock, order_item_id="0", items_per_order=2)
        primary_key = get_stream_by_name("NonAmazonOrderItems", _config("US")).as_airbyte_stream().source_defined_primary_key

        output = read_output(_config_builder("US"), "NonAmazonOrderItems", SyncMode.incremental)

        assert [record.record.data["SellerSKU"] for record in output.records] == ["sku-0", "sku-1"]
        keys = [tuple(record.record.data[field] for (field,) in primary_key) for record in output.records]
        assert keys == [(f"order-{NON_AMAZON_US}", "0"), (f"order-{NON_AMAZON_US}", "0")]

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

        # The check reads Orders, also with the option on: an account without Non-Amazon orders passes it as before.
        result = source.check(logger, source._config)

        assert result.status == Status.SUCCEEDED
        assert set(_requested_marketplace_ids(orders_mock)) == {US}
