#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

"""
Tests for the NonAmazonOrders and NonAmazonOrderItems streams. Orders of the Non-Amazon marketplace of the United
States, such as Multi-Channel Fulfillment orders, are read by streams of their own, which leave Orders and OrderItems
as they are. A source has these streams only with the `include_non_amazon_orders` option.
"""

import logging
from pathlib import Path
from typing import Any, Dict, List, Optional

import freezegun
import pytest
import yaml

from airbyte_cdk.models import Status, SyncMode
from airbyte_cdk.test.mock_http import HttpMocker

from .conftest import get_source, get_stream_by_name
from .integration.config import NOW, ConfigBuilder
from .integration.utils import assert_only_mocked_requests, mock_auth, mock_order_items, mock_orders, read_output


logger = logging.getLogger("airbyte")

MANIFEST_PATH = Path(__file__).parent.parent / "manifest.yaml"

US = "ATVPDKIKX0DER"
CA = "A2EUQ1WTGCTBG2"
NON_AMAZON_US = "A2ZV50J4W1RKNI"

NON_AMAZON_STREAMS = ["NonAmazonOrders", "NonAmazonOrderItems"]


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


@freezegun.freeze_time(NOW.isoformat())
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
    @HttpMocker()
    def test_non_amazon_orders_request_the_non_amazon_marketplace_only(self, region, additional_marketplaces, http_mocker: HttpMocker):
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        orders = mock_orders(http_mocker, [NON_AMAZON_US])

        with assert_only_mocked_requests(http_mocker):
            output = read_output(_config_builder(region, additional_marketplaces), "NonAmazonOrders", SyncMode.incremental)

        assert output.errors == []
        http_mocker.assert_number_of_calls(orders, 1)
        assert [(record.record.data["AmazonOrderId"], record.record.data["MarketplaceId"]) for record in output.records] == [
            (f"order-{NON_AMAZON_US}", NON_AMAZON_US)
        ]
        assert {record.record.stream for record in output.records} == {"NonAmazonOrders"}
        state = output.most_recent_state
        assert state.stream_descriptor.name == "NonAmazonOrders"
        assert "LastUpdateDate" in state.stream_state.__dict__

    @HttpMocker()
    def test_non_amazon_order_items_belong_to_non_amazon_orders(self, http_mocker: HttpMocker):
        mock_auth(http_mocker)
        orders = mock_orders(http_mocker, [NON_AMAZON_US])
        items = mock_order_items(http_mocker, f"order-{NON_AMAZON_US}")

        with assert_only_mocked_requests(http_mocker):
            output = read_output(_config_builder("US", ["CA"]), "NonAmazonOrderItems", SyncMode.incremental)

        # The parent stream is NonAmazonOrders: the orders of the Amazon marketplaces are not requested.
        assert output.errors == []
        http_mocker.assert_number_of_calls(orders, 1)
        http_mocker.assert_number_of_calls(items, 1)
        assert [
            (record.record.data["OrderItemId"], record.record.data["AmazonOrderId"], record.record.data["MarketplaceId"])
            for record in output.records
        ] == [(f"item-of-order-{NON_AMAZON_US}", f"order-{NON_AMAZON_US}", NON_AMAZON_US)]

    @HttpMocker()
    def test_given_amazon_returns_the_same_order_item_id_for_every_order_then_the_items_have_different_keys(self, http_mocker: HttpMocker):
        """
        The items of Non-Amazon orders can have the OrderItemId "0". A destination that deduplicates keeps one row per
        primary key, so the items of two such orders must not have the same one.
        """
        mock_auth(http_mocker)
        orders = mock_orders(http_mocker, [NON_AMAZON_US], orders_per_marketplace=2)
        first_items = mock_order_items(http_mocker, f"order-{NON_AMAZON_US}", order_item_id="0")
        second_items = mock_order_items(http_mocker, f"order-{NON_AMAZON_US}-1", order_item_id="0")

        with assert_only_mocked_requests(http_mocker):
            primary_key = get_stream_by_name("NonAmazonOrderItems", _config("US")).as_airbyte_stream().source_defined_primary_key
            output = read_output(_config_builder("US"), "NonAmazonOrderItems", SyncMode.incremental)

        assert output.errors == []
        http_mocker.assert_number_of_calls(orders, 1)
        http_mocker.assert_number_of_calls(first_items, 1)
        http_mocker.assert_number_of_calls(second_items, 1)
        assert [record.record.data["OrderItemId"] for record in output.records] == ["0", "0"]
        keys = [tuple(record.record.data[field] for (field,) in primary_key) for record in output.records]
        assert sorted(keys) == [(f"order-{NON_AMAZON_US}", "0"), (f"order-{NON_AMAZON_US}-1", "0")]

    @HttpMocker()
    def test_given_two_items_with_the_same_order_item_id_in_one_order_then_they_share_the_key(self, http_mocker: HttpMocker):
        """
        The limit of the key of NonAmazonOrderItems, which the docs name: it tells the items of different orders apart,
        not two items of the same order that both have the OrderItemId "0". Both are emitted, and a destination that
        deduplicates keeps one of them. Whether Amazon returns such an order is not known.
        """
        mock_auth(http_mocker)
        orders = mock_orders(http_mocker, [NON_AMAZON_US])
        items = mock_order_items(http_mocker, f"order-{NON_AMAZON_US}", order_item_id="0", items_per_order=2)

        with assert_only_mocked_requests(http_mocker):
            primary_key = get_stream_by_name("NonAmazonOrderItems", _config("US")).as_airbyte_stream().source_defined_primary_key
            output = read_output(_config_builder("US"), "NonAmazonOrderItems", SyncMode.incremental)

        assert output.errors == []
        http_mocker.assert_number_of_calls(orders, 1)
        http_mocker.assert_number_of_calls(items, 1)
        assert [record.record.data["SellerSKU"] for record in output.records] == ["sku-0", "sku-1"]
        keys = [tuple(record.record.data[field] for (field,) in primary_key) for record in output.records]
        assert keys == [(f"order-{NON_AMAZON_US}", "0"), (f"order-{NON_AMAZON_US}", "0")]

    @pytest.mark.parametrize(
        "stream_name, additional_marketplaces, expected_marketplace_ids",
        [
            pytest.param("Orders", None, [US], id="orders"),
            pytest.param("Orders", ["CA"], [US, CA], id="orders_with_additional_marketplaces"),
            pytest.param("OrderItems", None, [US], id="order_items"),
        ],
    )
    @HttpMocker()
    def test_orders_never_request_the_non_amazon_marketplace(
        self, stream_name, additional_marketplaces, expected_marketplace_ids, http_mocker: HttpMocker
    ):
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        orders = mock_orders(http_mocker, expected_marketplace_ids)
        items = mock_order_items(http_mocker, f"order-{US}") if stream_name == "OrderItems" else None

        with assert_only_mocked_requests(http_mocker):
            output = read_output(_config_builder("US", additional_marketplaces), stream_name, SyncMode.incremental)

        assert output.errors == []
        http_mocker.assert_number_of_calls(orders, 1)
        if items is not None:
            http_mocker.assert_number_of_calls(items, 1)
        assert len(output.records) == len(expected_marketplace_ids)
        assert all(record.record.data["MarketplaceId"] != NON_AMAZON_US for record in output.records)

    @freezegun.freeze_time("2017-02-25T00:00:00Z")
    @HttpMocker()
    def test_connection_check_does_not_request_the_non_amazon_marketplace(self, http_mocker: HttpMocker):
        mock_auth(http_mocker)
        config = _config("US")
        config["replication_start_date"] = "2017-01-25T00:00:00Z"
        config["replication_end_date"] = "2017-02-25T00:00:00Z"
        orders = mock_orders(http_mocker, [US], check_window=(config["replication_start_date"], "2017-02-23T23:59:59Z"))

        # The check reads Orders, also with the option on: an account without Non-Amazon orders passes it as before.
        with assert_only_mocked_requests(http_mocker):
            source = get_source(config)
            result = source.check(logger, source._config)

        assert result.status == Status.SUCCEEDED
        http_mocker.assert_number_of_calls(orders, 1)
