#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

"""
Tests for the `additional_marketplaces` option and for the marketplace field of the records: how the config is resolved
and validated, what Orders requests, which streams carry the marketplace, and what stays the same for a source with a
single marketplace (schemas, primary keys, cursors, state). The mock-server tests of report streams read per marketplace
are in `integration/test_report_based_streams.py`, and the ones of the Fulfillment Inbound streams, which are always
requested for the marketplace of `region`, in `integration/test_fba_inbound_shipments.py`.
"""

import copy
import json
import logging
from http import HTTPStatus
from pathlib import Path
from typing import Any, Dict, List, Optional

import freezegun
import pytest
import yaml
from components import (
    MARKETPLACES,
    MarketplacePartitionRouter,
    MarketplaceStateMigration,
    SellerFeedbackReportsTypeTransformer,
    ValidateMarketplacesShareEndpoint,
)

from airbyte_cdk.entrypoint import AirbyteEntrypoint
from airbyte_cdk.models import ConfiguredAirbyteCatalog, DestinationSyncMode, FailureType, Status, SyncMode
from airbyte_cdk.sources.declarative.incremental.concurrent_partition_cursor import ConcurrentPerPartitionCursor
from airbyte_cdk.sources.declarative.interpolation.interpolated_string import InterpolatedString
from airbyte_cdk.sources.declarative.parsers.manifest_reference_resolver import ManifestReferenceResolver
from airbyte_cdk.sources.declarative.partition_routers.single_partition_router import SinglePartitionRouter
from airbyte_cdk.sources.declarative.requesters.query_properties.property_selector.json_schema_property_selector import (
    JsonSchemaPropertySelector,
)
from airbyte_cdk.sources.types import StreamSlice
from airbyte_cdk.test.catalog_builder import ConfiguredAirbyteStreamBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.mock_http import HttpMocker
from airbyte_cdk.utils.traced_exception import AirbyteTracedException

from .conftest import get_source, get_stream_by_name
from .integration.config import CONFIG_START_DATE, NOW, ConfigBuilder
from .integration.request_builder import RequestBuilder
from .integration.response_builder import build_response
from .integration.utils import assert_only_mocked_requests, mock_auth, mock_order_items, mock_orders, read_output
from .integration.utils import source as get_source_with_catalog


logger = logging.getLogger("airbyte")

MANIFEST_PATH = Path(__file__).parent.parent / "manifest.yaml"

US = "ATVPDKIKX0DER"
CA = "A2EUQ1WTGCTBG2"
MX = "A1AM78C64UM0Y8"
DE = "A1PA6795UKMFR9"
UK = "A1F83G8C2ARO7P"
JP = "A1VC38T7YXB528"
AU = "A39IBJ37TRP1C6"
SG = "A19VAU5U5O7RUS"

SETTLEMENT_STREAM = "GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE_V2"
# Amazon returns `MarketplaceId` with an order, and an order item takes it over from its order.
STREAMS_WITH_AMAZON_MARKETPLACE_ID = ["Orders", "OrderItems", "NonAmazonOrders", "NonAmazonOrderItems"]
# Amazon takes no marketplace in the request of these streams and returns none with their records.
STREAMS_WITHOUT_MARKETPLACE = {
    "Seller": ["GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE_V2", "ListFinancialEventGroups", "ListFinancialEvents"],
    "Vendor": ["GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE_V2", "VendorDirectFulfillmentShipping", "VendorOrders", "VendorOrdersStatus"],
}

# `listing-id` and `browseNodeId` identify a row within one marketplace, so with several marketplaces the key of these
# streams gets `marketplaceId`. These are their keys with a single marketplace.
PRIMARY_KEYS_THAT_NEED_THE_MARKETPLACE = {
    "GET_MERCHANT_LISTINGS_DATA_BACK_COMPAT": ["listing-id"],
    "GET_XML_BROWSE_TREE_DATA": ["browseNodeId"],
    "GET_MERCHANT_LISTINGS_ALL_DATA": ["listing-id"],
    "GET_MERCHANT_LISTINGS_DATA": ["listing-id"],
    "GET_MERCHANT_LISTINGS_INACTIVE_DATA": ["listing-id"],
}
# Keys that hold an identifier Amazon assigns across marketplaces. They never change.
PRIMARY_KEYS_THAT_NEVER_CHANGE = {
    "Orders": ["AmazonOrderId"],
    "OrderItems": ["OrderItemId"],
    "FbaInboundShipments": ["ShipmentId"],
    "FbaInboundShipmentItems": ["ShipmentId", "SellerSKU"],
    "GET_XML_ALL_ORDERS_DATA_BY_ORDER_DATE_GENERAL": ["AmazonOrderID"],
}


def _config_builder(region: str = "US", additional_marketplaces: Optional[List[str]] = None, account_type: str = "Seller") -> ConfigBuilder:
    builder = ConfigBuilder().with_account_type(account_type)
    builder.build()["region"] = region
    if additional_marketplaces is not None:
        builder.with_additional_marketplaces(additional_marketplaces)
    return builder


def _config(region: str = "US", additional_marketplaces: Optional[List[str]] = None, account_type: str = "Seller") -> Dict[str, Any]:
    return dict(_config_builder(region, additional_marketplaces, account_type).build())


def _check_command(tmp_path: Path, config: Dict[str, Any]) -> Dict[str, Any]:
    """The connection status of a check that runs through the entrypoint of the connector, as the platform runs it."""
    config_path = tmp_path / "config.json"
    config_path.write_text(json.dumps(config))
    entrypoint = AirbyteEntrypoint(get_source(config))

    arguments = AirbyteEntrypoint.parse_args(["check", "--config", str(config_path)])
    messages = [json.loads(message) for message in entrypoint.run(arguments)]

    connection_statuses = [message["connectionStatus"] for message in messages if message["type"] == "CONNECTION_STATUS"]
    assert len(connection_statuses) == 1
    return connection_statuses[0]


def _primary_keys(config: Dict[str, Any]) -> Dict[str, List[str]]:
    """Primary key of every stream of the source, in the order the source lists its streams."""
    source = get_source(config)
    return {
        stream.name: [path[0] for path in stream.as_airbyte_stream().source_defined_primary_key or []]
        for stream in source.streams(source._config)
    }


def _schemas(config: Dict[str, Any]) -> Dict[str, Dict[str, Any]]:
    source = get_source(config)
    return {stream.name: stream.get_json_schema() for stream in source.streams(source._config)}


@pytest.fixture(scope="module")
def manifest() -> Dict[str, Any]:
    return yaml.safe_load(MANIFEST_PATH.read_text())


@pytest.fixture(scope="module")
def resolved_manifest(manifest) -> Dict[str, Any]:
    """The manifest with its references resolved."""
    return ManifestReferenceResolver().preprocess_manifest(manifest)


@pytest.fixture(scope="module")
def stream_definitions(resolved_manifest) -> List[Dict[str, Any]]:
    """Every stream definition of the manifest, with its references resolved."""
    return list(resolved_manifest["definitions"]["streams"].values())


@pytest.fixture(scope="module")
def listed_streams(resolved_manifest) -> List[Dict[str, Any]]:
    """Every stream the source can list for some config: the entries of `streams` and of the `ConditionalStreams` among them."""
    streams: List[Dict[str, Any]] = []
    for entry in resolved_manifest["streams"]:
        streams.extend(entry["streams"] if entry.get("type") == "ConditionalStreams" else [entry])
    return streams


def _properties(stream_definition: Dict[str, Any]) -> Dict[str, Any]:
    """The properties a stream definition declares in its schema."""
    return stream_definition["schema_loader"]["schema"]["properties"]


def _number_of_times_added(stream_definition: Dict[str, Any], field: str) -> int:
    """How many `AddFields` transformations of a stream definition add `field` to its records."""
    return sum(
        1
        for transformation in stream_definition.get("transformations", [])
        if transformation["type"] == "AddFields"
        for added_field in transformation["fields"]
        if added_field["path"] == [field]
    )


def _is_requested_per_marketplace(stream_definition: Dict[str, Any]) -> bool:
    """Whether a stream gets one partition per marketplace when the source syncs several marketplaces."""
    partition_router = stream_definition["retriever"].get("partition_router")
    return (
        isinstance(partition_router, dict)
        and partition_router.get("class_name") == "source_declarative_manifest.components.MarketplacePartitionRouter"
    )


def _remap_field(manifest: Dict[str, Any], field: str) -> Dict[str, str]:
    transformations = manifest["spec"]["config_normalization_rules"]["transformations"]
    return next(t for t in transformations if t["type"] == "ConfigRemapField" and t["field_path"] == [field])["map"]


class TestMarketplacesTable:
    """`components.MARKETPLACES` repeats what the manifest knows about each country code, so the two must not drift apart."""

    def test_additional_marketplaces_accepts_exactly_the_marketplaces_of_region(self, manifest):
        properties = manifest["spec"]["connection_specification"]["properties"]
        assert properties["additional_marketplaces"]["items"]["enum"] == properties["region"]["enum"]
        assert sorted(properties["region"]["enum"]) == sorted(MARKETPLACES)

    def test_marketplace_ids_match_the_manifest(self, manifest):
        assert _remap_field(manifest, "marketplace_id") == {code: marketplace_id for code, (marketplace_id, _) in MARKETPLACES.items()}

    def test_sp_api_regions_match_the_manifest_endpoints(self, manifest):
        endpoints = _remap_field(manifest, "endpoint")
        assert sorted(endpoints) == sorted(MARKETPLACES)
        for country_code, (_, sp_api_region) in MARKETPLACES.items():
            assert endpoints[country_code].endswith(f"-{sp_api_region}.amazon.com"), country_code

    def test_additional_marketplaces_is_optional_and_empty_by_default(self, manifest):
        connection_specification = manifest["spec"]["connection_specification"]
        assert "additional_marketplaces" not in connection_specification["required"]
        assert connection_specification["properties"]["additional_marketplaces"]["default"] == []


class TestConfig:
    @pytest.mark.parametrize(
        "region, additional_marketplaces, expected_marketplace_ids",
        [
            pytest.param("US", None, [US], id="option_not_set"),
            pytest.param("US", [], [US], id="no_additional_marketplaces"),
            pytest.param("US", ["CA", "MX"], [US, CA, MX], id="north_america"),
            pytest.param("JP", ["AU", "SG"], [JP, AU, SG], id="far_east"),
            pytest.param("US", ["US", "CA"], [US, CA], id="region_listed_again_is_used_once"),
            pytest.param("US", ["US"], [US], id="only_the_region_listed_again"),
            pytest.param("UK", ["GB", "DE"], [UK, DE], id="uk_and_gb_are_the_same_marketplace"),
            pytest.param("DE", ["GB", "UK"], [DE, UK], id="gb_and_uk_listed_together_are_used_once"),
        ],
    )
    def test_marketplace_ids_are_the_region_followed_by_the_additional_marketplaces(
        self, region, additional_marketplaces, expected_marketplace_ids
    ):
        source = get_source(_config(region, additional_marketplaces))

        assert source._config["marketplace_id"] == expected_marketplace_ids[0]
        assert source._config["marketplace_ids"] == expected_marketplace_ids
        # every stream can be built and the config validations pass
        assert source.streams(source._config)

    @pytest.mark.parametrize(
        "region, additional_marketplaces, expected_messages",
        [
            pytest.param(
                "US",
                ["DE"],
                [f"US ({US}) is served by the North America endpoint", f"DE ({DE}) is served by the Europe endpoint"],
                id="north_america_with_europe",
            ),
            pytest.param(
                "DE",
                ["FR", "US"],
                [f"DE ({DE}) is served by the Europe endpoint", f"US ({US}) is served by the North America endpoint"],
                id="europe_with_north_america",
            ),
            pytest.param(
                "US",
                ["CA", "JP", "UK"],
                [f"JP ({JP}) is served by the Far East endpoint", f"GB/UK ({UK}) is served by the Europe endpoint"],
                id="every_other_endpoint_is_named",
            ),
        ],
    )
    def test_given_marketplaces_of_another_endpoint_when_check_then_config_error(self, region, additional_marketplaces, expected_messages):
        source = get_source(_config(region, additional_marketplaces))

        with pytest.raises(AirbyteTracedException) as error:
            source.check(logger, source._config)

        assert error.value.failure_type == FailureType.config_error
        assert "Additional Marketplaces must be served by the same Selling Partner API endpoint" in error.value.message
        for expected_message in expected_messages:
            assert expected_message in error.value.message

    def test_given_marketplaces_of_another_endpoint_when_check_command_then_connection_status_is_failed(self, tmp_path):
        """The entrypoint of the connector turns the configuration error into a FAILED connection status with the same text."""
        connection_status = _check_command(tmp_path, _config("US", ["DE"]))

        assert connection_status["status"] == "FAILED"
        assert "Additional Marketplaces must be served by the same Selling Partner API endpoint" in connection_status["message"]
        assert f"DE ({DE}) is served by the Europe endpoint" in connection_status["message"]

    def test_given_marketplaces_of_another_endpoint_then_marketplaces_of_the_same_endpoint_are_not_reported(self):
        source = get_source(_config("US", ["CA", "DE"]))

        with pytest.raises(AirbyteTracedException) as error:
            source.streams(source._config)

        assert f"({CA})" not in error.value.message

    def test_given_unknown_additional_marketplace_when_check_then_config_error(self):
        """The connector itself refuses a code it does not know, for a config that has not passed the entrypoint."""
        source = get_source(_config("US", ["XX"]))

        with pytest.raises(AirbyteTracedException) as error:
            source.check(logger, source._config)

        assert error.value.failure_type == FailureType.config_error
        assert "Unsupported marketplace in the source configuration: XX." in error.value.message

    def test_given_unknown_additional_marketplace_when_check_command_then_connection_status_is_failed(self, tmp_path):
        """The entrypoint of the connector validates the config against the spec first, and refuses the code there."""
        connection_status = _check_command(tmp_path, _config("US", ["XX"]))

        assert connection_status["status"] == "FAILED"
        assert "Config validation error: 'XX' is not one of" in connection_status["message"]

    @pytest.mark.parametrize("marketplace_ids", [[], [US], ["not-a-marketplace"], None, US])
    def test_a_single_marketplace_is_never_rejected(self, marketplace_ids):
        ValidateMarketplacesShareEndpoint().validate(marketplace_ids)


@freezegun.freeze_time(NOW.isoformat())
class TestVendorConnectionCheck:
    """
    The connection check of a Vendor account reads VendorOrders, which takes no marketplace. So the check validates the
    additional marketplaces, but does not request anything for them.
    """

    @pytest.mark.parametrize(
        "additional_marketplaces",
        [
            pytest.param(None, id="option_not_set"),
            pytest.param(["CA", "MX"], id="additional_marketplaces"),
        ],
    )
    @HttpMocker()
    def test_given_vendor_account_when_check_then_only_vendor_orders_are_requested(self, additional_marketplaces, http_mocker: HttpMocker):
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        # The first VendorOrders slice spans seven days and takes no marketplace parameter.
        request = (
            RequestBuilder.vendor_orders_endpoint()
            .with_query_params({"changedAfter": CONFIG_START_DATE, "changedBefore": "2023-01-08T00:00:00Z"})
            .build()
        )
        http_mocker.get(request, build_response({"payload": {"orders": [{"purchaseOrderNumber": "PO-1"}]}}, status_code=HTTPStatus.OK))

        with assert_only_mocked_requests(http_mocker):
            source = get_source(_config("US", additional_marketplaces, account_type="Vendor"))
            result = source.check(logger, source._config)

        assert result.status == Status.SUCCEEDED
        http_mocker.assert_number_of_calls(request, 1)

    def test_given_vendor_account_with_marketplaces_of_another_endpoint_when_check_then_config_error(self):
        source = get_source(_config("US", ["DE"], account_type="Vendor"))

        with pytest.raises(AirbyteTracedException) as error:
            source.check(logger, source._config)

        assert error.value.failure_type == FailureType.config_error
        assert f"DE ({DE}) is served by the Europe endpoint" in error.value.message


def _state(output: EntrypointOutput) -> Dict[str, Any]:
    return output.most_recent_state.stream_state.__dict__


@freezegun.freeze_time(NOW.isoformat())
@pytest.mark.usefixtures("no_requests_cache")
class TestOrders:
    # The first 30 days of the connection check's 2017-01-25 to 2017-02-25 replication period.
    check_window = ("2017-01-25T00:00:00Z", "2017-02-23T23:59:59Z")

    @pytest.mark.parametrize(
        "additional_marketplaces, expected_marketplace_ids",
        [
            pytest.param(None, [US], id="option_not_set"),
            pytest.param([], [US], id="no_additional_marketplaces"),
            pytest.param(["US"], [US], id="only_the_region_listed_again"),
            pytest.param(["CA", "MX"], [US, CA, MX], id="additional_marketplaces"),
        ],
    )
    @HttpMocker()
    def test_orders_of_every_marketplace_are_requested_at_once(
        self, additional_marketplaces, expected_marketplace_ids, http_mocker: HttpMocker
    ):
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        request = mock_orders(http_mocker, expected_marketplace_ids)

        with assert_only_mocked_requests(http_mocker):
            output = read_output(_config_builder("US", additional_marketplaces), "Orders", SyncMode.incremental)

        # Amazon takes a comma-separated list of marketplaces, so the number of requests does not grow with the marketplaces.
        assert output.errors == []
        http_mocker.assert_number_of_calls(request, 1)
        assert sorted((record.record.data["AmazonOrderId"], record.record.data["MarketplaceId"]) for record in output.records) == sorted(
            (f"order-{marketplace_id}", marketplace_id) for marketplace_id in expected_marketplace_ids
        )
        # Orders are not requested per marketplace, so the state keeps its format whatever the number of marketplaces.
        state = _state(output)
        assert "LastUpdateDate" in state
        for per_partition_state_key in ("states", "state", "use_global_cursor", "lookback_window"):
            assert per_partition_state_key not in state

    @pytest.mark.parametrize(
        "additional_marketplaces, expected_marketplace_ids",
        [
            pytest.param(None, [US], id="option_not_set"),
            pytest.param(["CA"], [US, CA], id="additional_marketplaces"),
        ],
    )
    @HttpMocker()
    def test_order_items_get_the_marketplace_of_their_order(
        self, additional_marketplaces, expected_marketplace_ids, http_mocker: HttpMocker
    ):
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        orders_request = mock_orders(http_mocker, expected_marketplace_ids)
        # The only matching item requests contain MaxResultsPerPage and no MarketplaceId.
        item_requests = [mock_order_items(http_mocker, f"order-{marketplace_id}") for marketplace_id in expected_marketplace_ids]

        with assert_only_mocked_requests(http_mocker):
            output = read_output(_config_builder("US", additional_marketplaces), "OrderItems", SyncMode.incremental)

        assert output.errors == []
        http_mocker.assert_number_of_calls(orders_request, 1)
        for request in item_requests:
            http_mocker.assert_number_of_calls(request, 1)
        assert sorted(
            (record.record.data["OrderItemId"], record.record.data["AmazonOrderId"], record.record.data["MarketplaceId"])
            for record in output.records
        ) == sorted(
            (f"item-of-order-{marketplace_id}", f"order-{marketplace_id}", marketplace_id) for marketplace_id in expected_marketplace_ids
        )

    @pytest.mark.parametrize("additional_marketplaces", [None, [], ["CA", "MX"]])
    def test_orders_never_keep_a_cursor_per_marketplace(self, additional_marketplaces):
        stream = get_stream_by_name("Orders", _config("US", additional_marketplaces))

        assert not isinstance(stream.cursor, ConcurrentPerPartitionCursor)

    @pytest.mark.parametrize(
        "additional_marketplaces, expected_marketplace_ids",
        [
            pytest.param(None, [US], id="option_not_set"),
            pytest.param(["CA", "MX"], [US, CA, MX], id="additional_marketplaces"),
        ],
    )
    @freezegun.freeze_time("2017-02-25T00:00:00Z")
    @HttpMocker()
    def test_connection_check_reads_orders_of_every_marketplace(
        self, additional_marketplaces, expected_marketplace_ids, http_mocker: HttpMocker
    ):
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        request = mock_orders(http_mocker, expected_marketplace_ids, check_window=self.check_window)
        config = _config("US", additional_marketplaces)
        config["replication_start_date"] = self.check_window[0]
        config["replication_end_date"] = "2017-02-25T00:00:00Z"

        # The connection check of a Seller account reads the first record of the Orders stream, so a marketplace the
        # account cannot access fails the check.
        with assert_only_mocked_requests(http_mocker):
            source = get_source(config)
            result = source.check(logger, source._config)

        assert result.status == Status.SUCCEEDED
        http_mocker.assert_number_of_calls(request, 1)

    @pytest.mark.parametrize(
        "status_code, error_code, expected_message",
        [
            pytest.param(HTTPStatus.BAD_REQUEST, "InvalidInput", "HTTP Status Code: 400", id="invalid_input"),
            pytest.param(HTTPStatus.FORBIDDEN, "Unauthorized", "HTTP Status Code: 403", id="unauthorized"),
        ],
    )
    @freezegun.freeze_time("2017-02-25T00:00:00Z")
    @HttpMocker()
    def test_given_amazon_refuses_the_request_with_the_additional_marketplace_when_check_command_then_connection_status_is_failed(
        self, tmp_path, status_code, error_code, expected_message, http_mocker: HttpMocker
    ):
        """
        Orders are requested for all marketplaces at once, so Amazon answers the whole request with an error when the
        account cannot be read in one of them. Through the entrypoint of the connector, the check then fails: the error
        is not swallowed, and the check does not pass on the marketplace of `region` alone.
        """
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        # Every attempt must name both marketplaces, even when Amazon refuses the request and the connector retries.
        request = RequestBuilder.orders_endpoint([US, CA], *self.check_window).without_amz_date().build()
        error = {"code": error_code, "message": "Access to requested resource is denied.", "details": ""}
        http_mocker.get(request, build_response({"errors": [error]}, status_code=status_code))
        config = _config("US", ["CA"])
        config["replication_start_date"] = self.check_window[0]
        config["replication_end_date"] = "2017-02-25T00:00:00Z"

        with assert_only_mocked_requests(http_mocker):
            connection_status = _check_command(tmp_path, config)

        assert connection_status["status"] == "FAILED"
        assert "Stream Orders is not available" in connection_status["message"]
        assert expected_message in connection_status["message"]


class TestMarketplaceField:
    @pytest.mark.parametrize("additional_marketplaces", [None, ["CA"]])
    @pytest.mark.parametrize("account_type", ["Seller", "Vendor"])
    def test_every_stream_requested_for_a_marketplace_has_a_marketplace_field(self, account_type, additional_marketplaces):
        schemas = _schemas(_config("US", additional_marketplaces, account_type))

        fields = {
            name: [field for field in ("marketplaceId", "MarketplaceId") if field in schema.get("properties", {})]
            for name, schema in schemas.items()
        }
        # one field per stream, never both
        assert [name for name, marketplace_fields in fields.items() if len(marketplace_fields) > 1] == []
        without_marketplace = sorted(name for name, marketplace_fields in fields.items() if not marketplace_fields)
        assert without_marketplace == STREAMS_WITHOUT_MARKETPLACE[account_type]
        assert sorted(name for name, marketplace_fields in fields.items() if marketplace_fields == ["MarketplaceId"]) == sorted(
            name for name in STREAMS_WITH_AMAZON_MARKETPLACE_ID if name in schemas
        )

    def test_a_stream_declares_marketplace_id_exactly_when_it_adds_it(self, stream_definitions):
        """A stream that declared the field without adding it would have an empty column, and the reverse an undeclared one."""
        declares_it = [definition["name"] for definition in stream_definitions if "marketplaceId" in _properties(definition)]
        adds_it = [definition["name"] for definition in stream_definitions if _number_of_times_added(definition, "marketplaceId") > 0]

        assert declares_it == adds_it
        assert declares_it
        assert all(_number_of_times_added(definition, "marketplaceId") <= 1 for definition in stream_definitions)

    def test_order_item_streams_take_marketplace_id_from_their_order(self, stream_definitions):
        declares_it = sorted(definition["name"] for definition in stream_definitions if "MarketplaceId" in _properties(definition))
        adds_it = sorted(definition["name"] for definition in stream_definitions if _number_of_times_added(definition, "MarketplaceId") > 0)

        # Amazon returns the field with an order, so only the order item streams have to add it.
        assert declares_it == sorted(STREAMS_WITH_AMAZON_MARKETPLACE_ID)
        assert adds_it == ["NonAmazonOrderItems", "OrderItems"]

    @pytest.mark.parametrize("account_type", ["Seller", "Vendor"])
    def test_additional_marketplaces_do_not_change_any_schema(self, account_type):
        assert _schemas(_config("US", ["CA", "MX"], account_type)) == _schemas(_config("US", account_type=account_type))

    @pytest.mark.parametrize(
        "stream_name, field",
        [
            pytest.param("GET_FBA_FULFILLMENT_CUSTOMER_RETURNS_DATA", "marketplaceId", id="csv_report"),
            pytest.param("GET_BRAND_ANALYTICS_SEARCH_TERMS_REPORT", "marketplaceId", id="json_report_without_cursor"),
            pytest.param("GET_SALES_AND_TRAFFIC_REPORT", "marketplaceId", id="report_that_always_had_the_field"),
            pytest.param("FbaInboundShipments", "marketplaceId", id="fulfillment_inbound_shipments"),
            pytest.param("FbaInboundShipmentItems", "marketplaceId", id="fulfillment_inbound_shipment_items"),
            pytest.param("OrderItems", "MarketplaceId", id="order_items"),
            pytest.param("Orders", "MarketplaceId", id="orders"),
        ],
    )
    def test_marketplace_field_is_a_nullable_string(self, stream_name, field):
        schema = get_stream_by_name(stream_name, _config("US")).get_json_schema()

        assert schema["properties"][field]["type"] == ["null", "string"]

    @pytest.mark.parametrize(
        "record_marketplace_id, input_date",
        [
            pytest.param(US, "1/13/17", id="us_report_is_month_first"),
            pytest.param(CA, "13/1/17", id="ca_report_is_day_first"),
            pytest.param(None, "1/13/17", id="record_without_marketplace_uses_the_region"),
        ],
    )
    def test_seller_feedback_dates_use_the_format_of_the_marketplace_of_the_record(self, record_marketplace_id, input_date):
        transformer = SellerFeedbackReportsTypeTransformer(config={"marketplace_id": US})
        schema = get_stream_by_name("GET_SELLER_FEEDBACK_DATA", _config("US", ["CA"])).get_json_schema()
        record = {"date": input_date, "rating": 1, "comments": "c", "response": "r", "order_id": "1", "rater_email": "e"}
        if record_marketplace_id:
            record["marketplaceId"] = record_marketplace_id

        transformer.transform(record, schema)

        assert record["date"] == "2017-01-13"


class TestPartitionsAndState:
    @pytest.mark.parametrize(
        "marketplace_ids, expected_partitions",
        [
            pytest.param([US, CA], [{"marketplace_id": US}, {"marketplace_id": CA}], id="one_partition_per_marketplace"),
            pytest.param([US], [{}], id="single_marketplace_is_not_partitioned"),
        ],
    )
    @pytest.mark.parametrize("values_from_config", [False, True])
    def test_partition_router(self, values_from_config, marketplace_ids, expected_partitions):
        router = MarketplacePartitionRouter(
            values="{{ config['marketplace_ids'] }}" if values_from_config else marketplace_ids,
            cursor_field="marketplace_id",
            config={"marketplace_ids": marketplace_ids},
            parameters={},
        )

        assert [dict(stream_slice.partition) for stream_slice in router.stream_slices()] == expected_partitions
        # The CDK chooses the cursor, and with it the state format, from the type of the partition router.
        assert isinstance(router, SinglePartitionRouter) == (len(marketplace_ids) == 1)

    def test_partition_router_built_with_positional_arguments(self):
        single = MarketplacePartitionRouter([US], "marketplace_id", {}, {})
        several = MarketplacePartitionRouter("{{ config['marketplace_ids'] }}", "marketplace_id", {"marketplace_ids": [US, CA]}, {})

        assert isinstance(single, SinglePartitionRouter)
        assert [dict(stream_slice.partition) for stream_slice in several.stream_slices()] == [
            {"marketplace_id": US},
            {"marketplace_id": CA},
        ]

    @pytest.mark.parametrize("copy_function", [copy.copy, copy.deepcopy])
    def test_a_copy_of_the_partition_router_keeps_every_marketplace(self, copy_function):
        """A copy is created without the arguments of the router, which must not turn it into a router without partitions."""
        router = MarketplacePartitionRouter(values=[US, CA], cursor_field="marketplace_id", config={}, parameters={})

        router_copy = copy_function(router)

        assert type(router_copy) is MarketplacePartitionRouter
        assert [dict(stream_slice.partition) for stream_slice in router_copy.stream_slices()] == [
            {"marketplace_id": US},
            {"marketplace_id": CA},
        ]

    def test_state_migration_is_on_every_stream_requested_per_marketplace_that_has_a_cursor(self, stream_definitions):
        """
        Without the migration a stream would start again from the start date when the additional marketplaces are removed.
        On a stream that is not requested per marketplace it would rewrite a state that is not a per-marketplace state.
        """
        component = "source_declarative_manifest.components."
        with_migration = []
        expected = []
        for definition in stream_definitions:
            partition_router = definition["retriever"].get("partition_router")
            per_marketplace = (
                isinstance(partition_router, dict) and partition_router.get("class_name") == f"{component}MarketplacePartitionRouter"
            )
            if per_marketplace and "incremental_sync" in definition:
                expected.append(definition["name"])
            if "state_migrations" in definition:
                assert [migration["class_name"] for migration in definition["state_migrations"]] == [
                    f"{component}MarketplaceStateMigration"
                ], definition["name"]
                with_migration.append(definition["name"])

        assert with_migration == expected
        assert with_migration

    @pytest.mark.parametrize(
        "marketplace_ids, partition, expected_marketplace_id",
        [
            pytest.param([US, CA], {"marketplace_id": CA}, CA, id="slice_of_an_additional_marketplace"),
            pytest.param([US], {}, US, id="slice_of_a_single_marketplace"),
        ],
    )
    def test_every_stream_requested_per_marketplace_takes_the_marketplace_from_its_slice_or_else_from_region(
        self, listed_streams, marketplace_ids, partition, expected_marketplace_id
    ):
        """
        Every stream repeats the expressions for the marketplace of its request and of its records. Each of them is
        evaluated here for the slice of an additional marketplace. A stream that took the marketplace from the config
        instead would request and label the marketplace of `region` once per marketplace, without any error. Each of them
        is evaluated again for a source with a single marketplace, whose slice has no marketplace: there a stream has to
        take the marketplace of `region`, as it did before the option existed.
        """
        config = {"marketplace_id": US, "marketplace_ids": marketplace_ids}
        stream_slice = StreamSlice(partition=partition, cursor_slice={})

        def evaluate(expression: str) -> Any:
            return InterpolatedString.create(expression, parameters={}).eval(config, stream_slice=stream_slice)

        streams = [stream for stream in listed_streams if _is_requested_per_marketplace(stream)]
        with_marketplace_report_option = []
        for stream in streams:
            name, retriever = stream["name"], stream["retriever"]
            # Only reports are requested per marketplace.
            body = retriever["creation_requester"]["request_body_json"]
            assert evaluate(body["marketplaceIds"]) == [expected_marketplace_id], name
            report_options = body.get("reportOptions")
            if isinstance(report_options, dict) and "MarketplaceId" in report_options:
                assert evaluate(report_options["MarketplaceId"]) == expected_marketplace_id, name
                with_marketplace_report_option.append(name)
            added_marketplaces = [
                evaluate(added_field["value"])
                for transformation in stream.get("transformations", [])
                if transformation["type"] == "AddFields"
                for added_field in transformation["fields"]
                if added_field["path"] == ["marketplaceId"]
            ]
            assert added_marketplaces == [expected_marketplace_id], name

        names = [stream["name"] for stream in streams]
        assert "GET_AFN_INVENTORY_DATA" in names and "GET_VENDOR_SALES_REPORT" in names
        # With several marketplaces, Amazon takes the marketplace of the browse tree report from this report option.
        assert with_marketplace_report_option == ["GET_XML_BROWSE_TREE_DATA"]

    def test_fulfillment_inbound_streams_always_take_the_marketplace_of_region(self, listed_streams):
        """
        Developers report that getShipments returns the shipments of every marketplace of the account, whatever marketplace
        is requested. So these streams are requested once, for the marketplace of `region`, also with additional
        marketplaces, and their records name that marketplace as the one of their request.
        """
        config = {"marketplace_id": US, "marketplace_ids": [US, CA]}
        slice_of_an_additional_marketplace = StreamSlice(partition={"marketplace_id": CA}, cursor_slice={})

        def evaluate(expression: str) -> Any:
            return InterpolatedString.create(expression, parameters={}).eval(config, stream_slice=slice_of_an_additional_marketplace)

        streams = {stream["name"]: stream for stream in listed_streams if stream["name"].startswith("FbaInbound")}
        assert sorted(streams) == ["FbaInboundShipmentItems", "FbaInboundShipments"]
        assert not any(_is_requested_per_marketplace(stream) for stream in streams.values())
        assert evaluate(streams["FbaInboundShipments"]["retriever"]["requester"]["request_parameters"]["MarketplaceId"]) == US
        for name, stream in streams.items():
            added_marketplaces = [
                evaluate(added_field["value"])
                for transformation in stream["transformations"]
                for added_field in transformation["fields"]
                if added_field["path"] == ["marketplaceId"]
            ]
            assert added_marketplaces == [US], name

    @pytest.mark.parametrize(
        "additional_marketplaces, expected_per_partition_cursor",
        [
            pytest.param(None, False, id="option_not_set"),
            pytest.param([], False, id="no_additional_marketplaces"),
            pytest.param(["US"], False, id="only_the_region_listed_again"),
            pytest.param(["CA"], True, id="additional_marketplaces"),
        ],
    )
    def test_report_streams_keep_a_cursor_per_marketplace_only_with_additional_marketplaces(
        self, additional_marketplaces, expected_per_partition_cursor
    ):
        stream = get_stream_by_name("GET_FBA_FULFILLMENT_CUSTOMER_RETURNS_DATA", _config("US", additional_marketplaces))

        assert isinstance(stream.cursor, ConcurrentPerPartitionCursor) == expected_per_partition_cursor

    def test_settlement_report_keeps_its_own_partitions(self):
        """The settlement stream lists the reports Amazon generated; it is never requested per marketplace."""
        single = get_stream_by_name(SETTLEMENT_STREAM, _config("US"))
        several = get_stream_by_name(SETTLEMENT_STREAM, _config("US", ["CA"]))

        assert type(several.cursor) is type(single.cursor)
        assert several.get_json_schema() == single.get_json_schema()

    @pytest.mark.parametrize(
        "marketplace_ids, state, expected_state",
        [
            pytest.param(
                [US],
                {
                    "use_global_cursor": False,
                    "states": [
                        {"partition": {"marketplace_id": US}, "cursor": {"dataEndTime": "2023-01-15"}},
                        {"partition": {"marketplace_id": CA}, "cursor": {"dataEndTime": "2023-01-20"}},
                    ],
                    "state": {"dataEndTime": "2023-01-20"},
                    "lookback_window": 60,
                },
                {"dataEndTime": "2023-01-15"},
                id="cursor_of_the_remaining_marketplace",
            ),
            pytest.param(
                [MX],
                {
                    "use_global_cursor": False,
                    "states": [{"partition": {"marketplace_id": US}, "cursor": {"dataEndTime": "2023-01-15"}}],
                    "state": {"dataEndTime": "2023-01-20"},
                },
                {"dataEndTime": "2023-01-20"},
                id="shared_cursor_when_the_marketplace_has_none",
            ),
            pytest.param(
                [US],
                {"use_global_cursor": True, "state": {"dataEndTime": "2023-01-20"}, "lookback_window": 60},
                {"dataEndTime": "2023-01-20"},
                id="state_with_a_shared_cursor_only",
            ),
            pytest.param([US], {"use_global_cursor": False, "states": []}, {}, id="per_marketplace_state_without_cursors"),
            pytest.param(
                [US],
                {
                    "use_global_cursor": False,
                    "states": [{"partition": {"marketplace_id": US}, "cursor": {"dataEndTime": "2023-01-15"}}],
                    "state": {"dataEndTime": "2023-01-15"},
                    "lookback_window": 60,
                    # A connector version without the option keeps the keys above and adds its own cursor.
                    "dataEndTime": "2023-02-20",
                },
                {"dataEndTime": "2023-02-20"},
                id="plain_cursor_written_after_the_per_marketplace_state",
            ),
        ],
    )
    def test_given_single_marketplace_then_per_marketplace_state_becomes_plain_state(self, marketplace_ids, state, expected_state):
        migration = MarketplaceStateMigration(config={"marketplace_id": marketplace_ids[0], "marketplace_ids": marketplace_ids})

        assert migration.should_migrate(state)
        assert migration.migrate(state) == expected_state

    @pytest.mark.parametrize(
        "marketplace_ids, state",
        [
            pytest.param([US], {}, id="no_state"),
            pytest.param([US], {"dataEndTime": "2023-01-15"}, id="plain_state_of_a_single_marketplace"),
            pytest.param(
                [US, CA],
                {"use_global_cursor": False, "states": [{"partition": {"marketplace_id": US}, "cursor": {"dataEndTime": "2023-01-15"}}]},
                id="per_marketplace_state_of_several_marketplaces",
            ),
            pytest.param(
                [US, CA],
                {
                    "use_global_cursor": False,
                    "states": [{"partition": {"marketplace_id": US}, "cursor": {"dataEndTime": "2023-01-15"}}],
                    "state": {"dataEndTime": "2023-01-15"},
                    "lookback_window": 0,
                },
                id="per_marketplace_state_of_several_marketplaces_without_a_lookback_window",
            ),
            pytest.param([US, CA], {"dataEndTime": "2023-01-15"}, id="plain_state_of_several_marketplaces"),
        ],
    )
    def test_state_is_left_alone_when_the_cursor_can_read_it(self, marketplace_ids, state):
        migration = MarketplaceStateMigration(config={"marketplace_id": marketplace_ids[0], "marketplace_ids": marketplace_ids})

        assert not migration.should_migrate(state)

    def test_given_several_marketplaces_then_only_the_lookback_window_of_the_state_is_set_to_zero(self):
        """
        The CDK starts a marketplace that has no cursor yet at the shared cursor minus `lookback_window`, the number of
        seconds the previous sync ran. An added marketplace has to start exactly at the shared cursor, so the window is
        set to zero. Every cursor stays as it is, and the state that was passed in is not changed.
        """
        state = {
            "use_global_cursor": False,
            "states": [
                {"partition": {"marketplace_id": US}, "cursor": {"dataEndTime": "2023-01-15"}},
                {"partition": {"marketplace_id": CA}, "cursor": {"dataEndTime": "2023-01-18"}},
            ],
            "state": {"dataEndTime": "2023-01-20"},
            "lookback_window": 3600,
            "parent_state": {},
        }
        state_as_passed = copy.deepcopy(state)
        migration = MarketplaceStateMigration(config={"marketplace_id": US, "marketplace_ids": [US, CA, MX]})

        assert migration.should_migrate(state)
        assert migration.migrate(state) == {**state_as_passed, "lookback_window": 0}
        assert state == state_as_passed


def _configured_catalog(
    stream_name: str,
    primary_key: List[List[str]],
    destination_sync_mode: DestinationSyncMode = DestinationSyncMode.append_dedup,
) -> ConfiguredAirbyteCatalog:
    """The catalog of a connection that syncs one stream, with the primary key and the sync mode the connection was set up with."""
    stream = ConfiguredAirbyteStreamBuilder().with_name(stream_name).with_sync_mode(SyncMode.incremental).build()
    stream.primary_key = primary_key
    stream.destination_sync_mode = destination_sync_mode
    return ConfiguredAirbyteCatalog(streams=[stream])


@freezegun.freeze_time(NOW.isoformat())
class TestKeyOfOneMarketplaceIsRefused:
    """
    With additional marketplaces, five streams get `marketplaceId` in their primary key. A connection keeps the key it
    was set up with until its schema is refreshed. A sync that runs before that would let a destination that
    deduplicates overwrite the rows of one marketplace with the rows of another, so the connector refuses it.
    """

    @pytest.mark.parametrize("stream_name, key", [(name, key[0]) for name, key in PRIMARY_KEYS_THAT_NEED_THE_MARKETPLACE.items()])
    def test_given_several_marketplaces_and_deduplication_by_the_key_of_one_marketplace_then_config_error(self, stream_name, key):
        config = _config("US", ["CA"])
        source = get_source_with_catalog(config=config, catalog=_configured_catalog(stream_name, [[key]]))

        with pytest.raises(AirbyteTracedException) as error:
            source.streams(source._config)

        assert error.value.failure_type == FailureType.config_error
        assert f"The primary key of the stream {stream_name} has changed" in error.value.message
        assert f"it is {key} and marketplaceId" in error.value.message
        assert "Select Refresh source schema on the connection, review the changed primary key" in error.value.message

    @pytest.mark.parametrize(
        "additional_marketplaces, key, destination_sync_mode",
        [
            pytest.param(None, ["browseNodeId"], DestinationSyncMode.append_dedup, id="single_marketplace"),
            pytest.param(["US"], ["browseNodeId"], DestinationSyncMode.append_dedup, id="marketplace_of_region_added_again"),
            pytest.param(["CA"], ["browseNodeId", "marketplaceId"], DestinationSyncMode.append_dedup, id="key_with_the_marketplace"),
            pytest.param(["CA"], ["marketplaceId", "browseNodeId"], DestinationSyncMode.append_dedup, id="key_chosen_by_the_user"),
            # The router refuses the key of one field the connection was set up with. It does not judge any other key,
            # so a key that was set through the API has to name the marketplace by itself.
            pytest.param(["CA"], ["browseNodeId", "dataEndTime"], DestinationSyncMode.append_dedup, id="key_without_the_marketplace"),
            pytest.param(["CA"], ["browseNodeId"], DestinationSyncMode.append, id="append"),
            pytest.param(["CA"], ["browseNodeId"], DestinationSyncMode.overwrite, id="overwrite"),
        ],
    )
    def test_any_other_connection_is_not_refused(self, additional_marketplaces, key, destination_sync_mode):
        config = _config("US", additional_marketplaces)
        catalog = _configured_catalog("GET_XML_BROWSE_TREE_DATA", [[field] for field in key], destination_sync_mode)
        source = get_source_with_catalog(config=config, catalog=catalog)

        stream_names = [stream.name for stream in source.streams(source._config)]

        assert stream_names == list(_primary_keys(config))

    @pytest.mark.parametrize("primary_key", [None, []], ids=["no_primary_key", "empty_primary_key"])
    def test_given_no_primary_key_then_the_catalog_is_left_to_the_platform(self, primary_key):
        """
        The Airbyte protocol requires a primary key for a destination sync mode that deduplicates, so a catalog without
        one is not valid, and the platform does not send it. The router has no key to compare and leaves such a catalog
        to the platform and the destination, which are the ones to refuse it.
        """
        config = _config("US", ["CA"])
        source = get_source_with_catalog(config=config, catalog=_configured_catalog("GET_XML_BROWSE_TREE_DATA", primary_key))

        assert "GET_XML_BROWSE_TREE_DATA" in [stream.name for stream in source.streams(source._config)]

    @pytest.mark.parametrize("stream_name", ["GET_AFN_INVENTORY_DATA", "Orders", "OrderItems"])
    def test_given_several_marketplaces_then_a_stream_whose_key_does_not_change_is_not_refused(self, stream_name):
        """A stream that keeps its key is read with any key the connection has, also one that names one of its fields only."""
        config = _config("US", ["CA"])
        source = get_source_with_catalog(config=config, catalog=_configured_catalog(stream_name, [["sku"]]))

        assert stream_name in [stream.name for stream in source.streams(source._config)]

    @pytest.mark.parametrize("additional_marketplaces", [None, ["CA"]])
    def test_without_a_catalog_nothing_is_refused(self, additional_marketplaces):
        """A check and a discover have no catalog, so there is no key of a connection to look at."""
        config = _config("US", additional_marketplaces)

        assert _primary_keys(config)["GET_XML_BROWSE_TREE_DATA"] == [
            "browseNodeId",
            *(["marketplaceId"] if additional_marketplaces else []),
        ]

    def test_router_built_without_the_catalog_refuses_nothing(self):
        router = MarketplacePartitionRouter(values=[US, CA], cursor_field="marketplace_id", config={}, parameters={})

        assert router.catalog_selector is None

    def test_given_single_marketplace_then_the_router_of_a_stream_without_partitions_is_built(self):
        """The shortcut for a single marketplace comes first: the configured stream changes nothing about it."""
        catalog = _configured_catalog("GET_XML_BROWSE_TREE_DATA", [["browseNodeId"]])
        selector = JsonSchemaPropertySelector(config={}, parameters={}, configured_stream=catalog.streams[0])

        router = MarketplacePartitionRouter(values=[US], cursor_field="marketplace_id", config={}, parameters={}, catalog_selector=selector)

        assert isinstance(router, SinglePartitionRouter)

    @HttpMocker()
    def test_given_stale_key_when_read_then_the_sync_fails_before_any_request(self, http_mocker: HttpMocker):
        """Through the entrypoint: the sync ends with a configuration error that names the stream, and nothing is requested."""
        stream_name = "GET_MERCHANT_LISTINGS_ALL_DATA"
        config = _config("US", ["CA"])
        catalog = _configured_catalog(stream_name, [["listing-id"]])
        source = get_source_with_catalog(config=config, catalog=catalog)

        output = read(source, config, catalog, expecting_exception=True)

        assert output.records == []
        assert [error.trace.error.failure_type for error in output.errors] == [FailureType.config_error]
        assert f"The primary key of the stream {stream_name} has changed" in output.errors[0].trace.error.message
        # Per-request counts cannot detect an unexpected call to an unregistered endpoint.
        assert http_mocker._mocker.request_history == []


class TestListingsReportOptions:
    """
    The key of the four listings streams is built from the `listing-id` column, and the connector maps a report by the
    column names of its header. Amazon documents the `preferredReportDocumentLocale` report option for these reports, so
    a source with several marketplaces asks for English column headers. A source with a single marketplace sends the
    request it sent before `additional_marketplaces` existed.
    """

    STREAMS = (
        "GET_MERCHANT_LISTINGS_ALL_DATA",
        "GET_MERCHANT_LISTINGS_DATA",
        "GET_MERCHANT_LISTINGS_DATA_BACK_COMPAT",
        "GET_MERCHANT_LISTINGS_INACTIVE_DATA",
    )

    @staticmethod
    def _request_bodies(listed_streams: List[Dict[str, Any]], stream_name: str) -> Dict[bool, Dict[str, Any]]:
        """The request of a stream as the manifest defines it, by whether it is the variant with `marketplaceId` in its key."""
        variants = [stream for stream in listed_streams if stream["name"] == stream_name]
        assert len(variants) == 2
        return {
            "marketplaceId" in stream["primary_key"]: stream["retriever"]["creation_requester"]["request_body_json"] for stream in variants
        }

    @pytest.mark.parametrize("stream_name", STREAMS)
    def test_given_several_marketplaces_then_the_request_asks_for_english_column_headers(self, listed_streams, stream_name):
        bodies = self._request_bodies(listed_streams, stream_name)

        assert bodies[True]["reportOptions"] == {"preferredReportDocumentLocale": "en_US"}
        assert {field: value for field, value in bodies[True].items() if field != "reportOptions"} == bodies[False]

    @pytest.mark.parametrize("stream_name", STREAMS)
    def test_given_single_marketplace_then_the_request_has_no_report_options(self, listed_streams, stream_name):
        body = self._request_bodies(listed_streams, stream_name)[False]

        assert sorted(body) == ["dataEndTime", "dataStartTime", "marketplaceIds", "reportType"]

    @pytest.mark.parametrize("stream_name", STREAMS)
    def test_given_several_marketplaces_then_the_stream_refuses_a_report_without_listing_id_and_warns_about_rows_without_one(
        self, listed_streams, stream_name
    ):
        """
        The manifest writes out the variant for several marketplaces once for each of the four streams. Each of them has to
        name the check of the `listing-id` column and the warning about rows without one, both with its own stream name.
        The variant for a single marketplace has neither: it emits what it emitted before `additional_marketplaces` existed.
        """
        component = "source_declarative_manifest.components."
        variants = [stream for stream in listed_streams if stream["name"] == stream_name]
        assert len(variants) == 2
        by_key = {"marketplaceId" in stream["primary_key"]: stream for stream in variants}
        several_marketplaces, single_marketplace = by_key[True], by_key[False]

        # The check is the first transformation, so the columns it reports are the ones of the report.
        requirement = several_marketplaces["transformations"][0]
        assert (requirement.get("class_name"), requirement.get("column"), requirement.get("stream_name")) == (
            f"{component}ReportColumnRequirement",
            "listing-id",
            stream_name,
        )
        warning = several_marketplaces["retriever"]["record_selector"].get("record_filter", {})
        assert (warning.get("class_name"), warning.get("column"), warning.get("stream_name")) == (
            f"{component}RowsWithoutKeyWarning",
            "listing-id",
            stream_name,
        )

        assert "record_filter" not in single_marketplace["retriever"]["record_selector"]
        assert not any("class_name" in transformation for transformation in single_marketplace["transformations"])

    def test_no_other_stream_sends_the_locale_option(self, listed_streams):
        with_the_option = sorted(
            {
                stream["name"]
                for stream in listed_streams
                if "preferredReportDocumentLocale"
                in str((stream["retriever"].get("creation_requester") or {}).get("request_body_json", {}).get("reportOptions"))
            }
        )

        assert with_the_option == sorted(self.STREAMS)


class TestPrimaryKeys:
    """
    Primary keys never change for a source with a single marketplace. With additional marketplaces, only the keys that
    identify a row within one marketplace get `marketplaceId`.
    """

    @pytest.mark.parametrize("additional_marketplaces", [None, [], ["US"]])
    def test_given_single_marketplace_then_primary_keys_are_the_declared_ones(self, additional_marketplaces):
        primary_keys = _primary_keys(_config("US", additional_marketplaces))

        expected = {**PRIMARY_KEYS_THAT_NEED_THE_MARKETPLACE, **PRIMARY_KEYS_THAT_NEVER_CHANGE}
        assert {name: primary_keys[name] for name in expected} == expected

    @pytest.mark.parametrize("account_type", ["Seller", "Vendor"])
    def test_given_additional_marketplaces_then_marketplace_id_is_added_to_the_keys_that_need_it(self, account_type):
        single = _primary_keys(_config("US", account_type=account_type))
        several = _primary_keys(_config("US", ["CA"], account_type))

        assert {name: key for name, key in several.items() if key != single[name]} == {
            name: key + ["marketplaceId"] for name, key in PRIMARY_KEYS_THAT_NEED_THE_MARKETPLACE.items()
        }

    @pytest.mark.parametrize("account_type", ["Seller", "Vendor"])
    def test_additional_marketplaces_change_neither_the_number_nor_the_order_of_streams(self, account_type):
        single = _primary_keys(_config("US", account_type=account_type))
        several = _primary_keys(_config("US", ["CA"], account_type))

        assert list(several) == list(single)

    @pytest.mark.parametrize("account_type", ["Seller", "Vendor"])
    @pytest.mark.parametrize("additional_marketplaces", [[], ["US"]])
    def test_given_single_marketplace_then_catalog_is_the_same_as_without_the_option(self, additional_marketplaces, account_type):
        source_without_option = get_source(_config("US", account_type=account_type))
        source = get_source(_config("US", additional_marketplaces, account_type))

        assert [stream.as_airbyte_stream() for stream in source.streams(source._config)] == [
            stream.as_airbyte_stream() for stream in source_without_option.streams(source_without_option._config)
        ]
