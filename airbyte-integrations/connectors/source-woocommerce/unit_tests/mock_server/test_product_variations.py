# Copyright (c) 2024 Airbyte, Inc., all rights reserved.

"""
Tests for the product_variations stream.

This stream is a substream of products. It fetches variations for each product.
The path is /products/{product_id}/variations.
"""

import json
from pathlib import Path
from unittest import TestCase

import freezegun

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput
from airbyte_cdk.test.mock_http import HttpMocker, HttpResponse
from airbyte_cdk.test.state_builder import StateBuilder

from .config import ConfigBuilder
from .request_builder import WooCommerceRequestBuilder
from .utils import config, read_output


_STREAM_NAME = "product_variations"


def _get_response_template() -> list:
    template_path = Path(__file__).parent.parent / "resource" / "http" / "response" / "product_variations.json"
    return json.loads(template_path.read_text())


def _get_products_response_template() -> list:
    template_path = Path(__file__).parent.parent / "resource" / "http" / "response" / "products.json"
    return json.loads(template_path.read_text())


class TestProductVariationsFullRefresh(TestCase):
    """
    Tests for the product_variations stream in full refresh mode.

    The product_variations stream is a substream of products.
    It uses SubstreamPartitionRouter to fetch variations for each product.
    """

    @staticmethod
    def _read(config_: ConfigBuilder, expecting_exception: bool = False) -> EntrypointOutput:
        return read_output(
            config_builder=config_,
            stream_name=_STREAM_NAME,
            sync_mode=SyncMode.full_refresh,
            expecting_exception=expecting_exception,
        )

    @HttpMocker()
    @freezegun.freeze_time("2024-01-15T12:00:00Z")
    def test_read_records_single_parent(self, http_mocker: HttpMocker) -> None:
        """Test reading product variations for a single parent product."""
        products_response = _get_products_response_template()
        product_id = products_response[0]["id"]
        variations = _get_response_template()
        variations[0]["date_modified_gmt"] = None

        http_mocker.get(
            WooCommerceRequestBuilder.products_endpoint().with_default_params().with_modified_after("2024-01-01T00:00:00").build(),
            HttpResponse(body=json.dumps(products_response), status_code=200),
        )
        http_mocker.get(
            WooCommerceRequestBuilder.product_variations_endpoint(product_id).with_default_params().build(),
            HttpResponse(body=json.dumps(variations), status_code=200),
        )

        output = self._read(config_=config().with_start_date("2024-01-01"))
        assert len(output.records) == 1
        assert output.records[0].record.data["id"] == 101
        assert output.records[0].record.data["sku"] == "TEST-001-RED"
        assert output.records[0].record.data.get("date_modified_gmt") is None

    @HttpMocker()
    @freezegun.freeze_time("2024-01-15T12:00:00Z")
    def test_read_records_multiple_parents(self, http_mocker: HttpMocker) -> None:
        """
        Test reading product variations for multiple parent products.

        This tests the substream behavior with at least 2 parent records.
        """
        products_template = _get_products_response_template()[0]
        products_response = [
            {**products_template, "id": 99},
            {**products_template, "id": 100},
        ]

        variations_for_99 = [
            {
                "id": 101,
                "sku": "PROD-99-VAR-1",
                "price": "49.99",
                "date_created_gmt": "2024-01-10T08:00:00",
                "date_modified_gmt": "2024-01-10T08:00:00",
            }
        ]
        variations_for_100 = [
            {
                "id": 102,
                "sku": "PROD-100-VAR-1",
                "price": "59.99",
                "date_created_gmt": "2024-01-10T08:00:00",
                "date_modified_gmt": "2024-01-10T08:00:00",
            }
        ]

        http_mocker.get(
            WooCommerceRequestBuilder.products_endpoint().with_default_params().with_modified_after("2024-01-01T00:00:00").build(),
            HttpResponse(body=json.dumps(products_response), status_code=200),
        )
        http_mocker.get(
            WooCommerceRequestBuilder.product_variations_endpoint(99).with_default_params().build(),
            HttpResponse(body=json.dumps(variations_for_99), status_code=200),
        )
        http_mocker.get(
            WooCommerceRequestBuilder.product_variations_endpoint(100).with_default_params().build(),
            HttpResponse(body=json.dumps(variations_for_100), status_code=200),
        )

        output = self._read(config_=config().with_start_date("2024-01-01"))
        assert len(output.records) == 2
        skus = [r.record.data["sku"] for r in output.records]
        assert "PROD-99-VAR-1" in skus
        assert "PROD-100-VAR-1" in skus

    @HttpMocker()
    @freezegun.freeze_time("2024-01-15T12:00:00Z")
    def test_read_records_empty_parent(self, http_mocker: HttpMocker) -> None:
        """Test reading when there are no parent products."""
        http_mocker.get(
            WooCommerceRequestBuilder.products_endpoint().with_default_params().with_modified_after("2024-01-01T00:00:00").build(),
            HttpResponse(body=json.dumps([]), status_code=200),
        )

        output = self._read(config_=config().with_start_date("2024-01-01"))
        assert len(output.records) == 0

    @HttpMocker()
    @freezegun.freeze_time("2024-01-15T12:00:00Z")
    def test_read_records_fails_when_parent_listing_fails(self, http_mocker: HttpMocker) -> None:
        http_mocker.get(
            WooCommerceRequestBuilder.products_endpoint().with_default_params().with_modified_after("2024-01-01T00:00:00").build(),
            HttpResponse(body=json.dumps({"code": "woocommerce_rest_cannot_view"}), status_code=403),
        )

        output = self._read(config_=config().with_start_date("2024-01-01"), expecting_exception=True)

        assert output.errors
        assert not output.records

    @HttpMocker()
    @freezegun.freeze_time("2024-01-15T12:00:00Z")
    def test_read_records_empty_variations(self, http_mocker: HttpMocker) -> None:
        """Test reading when parent product has no variations."""
        products_response = _get_products_response_template()
        product_id = products_response[0]["id"]

        http_mocker.get(
            WooCommerceRequestBuilder.products_endpoint().with_default_params().with_modified_after("2024-01-01T00:00:00").build(),
            HttpResponse(body=json.dumps(products_response), status_code=200),
        )
        http_mocker.get(
            WooCommerceRequestBuilder.product_variations_endpoint(product_id).with_default_params().build(),
            HttpResponse(body=json.dumps([]), status_code=200),
        )

        output = self._read(config_=config().with_start_date("2024-01-01"))
        assert len(output.records) == 0

    @HttpMocker()
    @freezegun.freeze_time("2024-01-15T12:00:00Z")
    def test_read_records_pagination(self, http_mocker: HttpMocker) -> None:
        """
        Test pagination for product variations.

        The connector uses OffsetIncrement pagination with page_size=100.
        """
        products_response = _get_products_response_template()
        product_id = products_response[0]["id"]

        variations_template = {
            "id": 1,
            "sku": "VAR",
            "price": "49.99",
            "date_created_gmt": "2024-01-10T08:00:00",
            "date_modified_gmt": "2024-01-10T08:00:00",
        }

        page1_variations = []
        for i in range(100):
            var = variations_template.copy()
            var["id"] = i + 1
            page1_variations.append(var)

        page2_variations = []
        for i in range(50):
            var = variations_template.copy()
            var["id"] = 101 + i
            page2_variations.append(var)

        http_mocker.get(
            WooCommerceRequestBuilder.products_endpoint().with_default_params().with_modified_after("2024-01-01T00:00:00").build(),
            HttpResponse(body=json.dumps(products_response), status_code=200),
        )
        http_mocker.get(
            WooCommerceRequestBuilder.product_variations_endpoint(product_id).with_default_params().build(),
            HttpResponse(body=json.dumps(page1_variations), status_code=200),
        )
        http_mocker.get(
            WooCommerceRequestBuilder.product_variations_endpoint(product_id).with_default_params().with_offset(100).build(),
            HttpResponse(body=json.dumps(page2_variations), status_code=200),
        )

        output = self._read(config_=config().with_start_date("2024-01-01"))
        assert len(output.records) == 150


class TestProductVariationsIncremental(TestCase):
    @staticmethod
    def _read(config_: ConfigBuilder, state=None) -> EntrypointOutput:
        return read_output(
            config_builder=config_,
            stream_name=_STREAM_NAME,
            sync_mode=SyncMode.incremental,
            state=state,
        )

    @HttpMocker()
    @freezegun.freeze_time("2024-01-15T12:00:00Z")
    def test_incremental_sync_without_state_reads_all_variations(self, http_mocker: HttpMocker) -> None:
        products_template = _get_products_response_template()[0]
        products_response = [{**products_template, "id": 99}, {**products_template, "id": 100}]
        variations = {
            99: [{"id": 101, "sku": "PROD-99-VAR-1", "date_modified_gmt": "2024-01-10T08:00:00"}],
            100: [{"id": 102, "sku": "PROD-100-VAR-1", "date_modified_gmt": "2024-01-11T08:00:00"}],
        }

        http_mocker.get(
            WooCommerceRequestBuilder.products_endpoint().with_default_params().with_modified_after("2024-01-01T00:00:00").build(),
            HttpResponse(body=json.dumps(products_response), status_code=200),
        )
        for product_id, response in variations.items():
            http_mocker.get(
                WooCommerceRequestBuilder.product_variations_endpoint(product_id).with_default_params().build(),
                HttpResponse(body=json.dumps(response), status_code=200),
            )

        output = self._read(config_=config().with_start_date("2024-01-01"))

        assert len(output.records) == 2
        assert {record.record.data["sku"] for record in output.records} == {"PROD-99-VAR-1", "PROD-100-VAR-1"}
        assert output.state_messages
        state = output.state_messages[-1].state.stream.stream_state.__dict__
        assert state["use_global_cursor"] is True
        assert state["state"] == {"date_modified_gmt": "2024-01-11T08:00:00"}

    @HttpMocker()
    @freezegun.freeze_time("2024-01-15T12:00:00Z")
    def test_incremental_sync_emits_variations_of_changed_products(self, http_mocker: HttpMocker) -> None:
        product = {**_get_products_response_template()[0], "id": 99, "date_modified_gmt": "2024-01-12T09:00:00"}
        variation = {"id": 101, "manage_stock": "parent", "stock_quantity": 7, "date_modified_gmt": "2024-01-05T00:00:00"}
        state = (
            StateBuilder()
            .with_stream_state(
                _STREAM_NAME,
                {
                    "use_global_cursor": True,
                    "state": {"date_modified_gmt": "2024-01-10T00:00:00"},
                    "parent_state": {"products": {"date_modified_gmt": "2024-01-10T00:00:00"}},
                },
            )
            .build()
        )

        http_mocker.get(
            WooCommerceRequestBuilder.products_endpoint().with_default_params().with_modified_after("2024-01-09T00:00:00").build(),
            HttpResponse(body=json.dumps([product]), status_code=200),
        )
        http_mocker.get(
            WooCommerceRequestBuilder.product_variations_endpoint(99).with_default_params().build(),
            HttpResponse(body=json.dumps([variation]), status_code=200),
        )

        output = self._read(config_=config().with_start_date("2024-01-01"), state=state)

        assert [(r.record.data["id"], r.record.data["stock_quantity"]) for r in output.records] == [(101, 7)]
        final_state = output.state_messages[-1].state.stream.stream_state.__dict__
        assert final_state["state"] == {"date_modified_gmt": "2024-01-10T00:00:00"}
        assert final_state["parent_state"]["products"] == {"date_modified_gmt": "2024-01-12T09:00:00"}

    @HttpMocker()
    def test_product_first_listed_by_a_later_sync_returns_its_older_variations(self, http_mocker: HttpMocker) -> None:
        product = _get_products_response_template()[0]

        def mock_products(after: str, product_id: int, modified: str) -> None:
            http_mocker.get(
                WooCommerceRequestBuilder.products_endpoint().with_default_params().with_modified_after(after).build(),
                HttpResponse(body=json.dumps([{**product, "id": product_id, "date_modified_gmt": modified}]), status_code=200),
            )

        def mock_variations(product_id: int, variation_id: int, modified: str) -> None:
            http_mocker.get(
                WooCommerceRequestBuilder.product_variations_endpoint(product_id).with_default_params().build(),
                HttpResponse(body=json.dumps([{"id": variation_id, "date_modified_gmt": modified}]), status_code=200),
            )

        mock_products("2024-01-01T00:00:00", product_id=99, modified="2024-01-10T08:00:00")
        mock_variations(99, variation_id=101, modified="2024-01-10T08:00:00")
        with freezegun.freeze_time("2024-01-15T12:00:00Z"):
            first = self._read(config_=config().with_start_date("2024-01-01"))

        mock_products("2024-01-09T08:00:00", product_id=100, modified="2024-01-18T09:00:00")
        mock_variations(100, variation_id=102, modified="2023-06-01T00:00:00")
        with freezegun.freeze_time("2024-01-20T12:00:00Z"):
            second = self._read(config_=config().with_start_date("2024-01-01"), state=[first.state_messages[-1].state])

        assert [record.record.data["id"] for record in second.records] == [102]
