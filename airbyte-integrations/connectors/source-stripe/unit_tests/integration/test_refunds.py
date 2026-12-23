#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

from datetime import datetime, timedelta, timezone
from typing import List, Optional
from unittest import TestCase

import freezegun
from unit_tests.conftest import get_source

from airbyte_cdk.models import AirbyteStateMessage, ConfiguredAirbyteCatalog, StreamDescriptor, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.mock_http import HttpMocker
from airbyte_cdk.test.mock_http.response_builder import (
    FieldPath,
    HttpResponseBuilder,
    NestedPath,
    RecordBuilder,
    create_record_builder,
    create_response_builder,
    find_template,
)
from airbyte_cdk.test.state_builder import StateBuilder
from integration.config import ConfigBuilder
from integration.pagination import StripePaginationStrategy
from integration.request_builder import StripeRequestBuilder


# `charge.refund.updated` carries a refund as `data.object`, so it belongs to this stream.
_EVENT_TYPES = ["refund.created", "refund.updated", "charge.refund.updated"]

_DATA_FIELD = NestedPath(["data", "object"])
_STREAM_NAME = "refunds"
_NOW = datetime.now(timezone.utc)
_A_START_DATE = _NOW - timedelta(days=60)
_ACCOUNT_ID = "account_id"
_CLIENT_SECRET = "client_secret"
_NO_STATE = {}


def _refunds_request() -> StripeRequestBuilder:
    return StripeRequestBuilder.refunds_endpoint(_ACCOUNT_ID, _CLIENT_SECRET)


def _events_request() -> StripeRequestBuilder:
    return StripeRequestBuilder.events_endpoint(_ACCOUNT_ID, _CLIENT_SECRET)


def _config() -> ConfigBuilder:
    return (
        ConfigBuilder()
        .with_start_date(_NOW - timedelta(days=75))
        .with_account_id(_ACCOUNT_ID)
        .with_client_secret(_CLIENT_SECRET)
        .with_slice_range_in_days(365)
    )


def _catalog(sync_mode: SyncMode) -> ConfiguredAirbyteCatalog:
    return CatalogBuilder().with_stream(_STREAM_NAME, sync_mode).build()


def _an_event() -> RecordBuilder:
    return create_record_builder(
        find_template("events", __file__),
        FieldPath("data"),
        record_id_path=FieldPath("id"),
        record_cursor_path=FieldPath("created"),
    )


def _events_response() -> HttpResponseBuilder:
    return create_response_builder(find_template("events", __file__), FieldPath("data"), pagination_strategy=StripePaginationStrategy())


def _a_refund() -> RecordBuilder:
    return create_record_builder(
        find_template("refunds", __file__),
        FieldPath("data"),
        record_id_path=FieldPath("id"),
        record_cursor_path=FieldPath("created"),
    )


def _refunds_response() -> HttpResponseBuilder:
    return create_response_builder(find_template("refunds", __file__), FieldPath("data"), pagination_strategy=StripePaginationStrategy())


def _read(config_builder: ConfigBuilder, sync_mode: SyncMode, state: Optional[List[AirbyteStateMessage]] = None) -> EntrypointOutput:
    catalog = _catalog(sync_mode)
    config = config_builder.build()
    return read(get_source(config, state), config, catalog, state)


@freezegun.freeze_time(_NOW.isoformat())
class FullRefreshTest(TestCase):
    @HttpMocker()
    def test_given_many_pages_when_read_then_return_records(self, http_mocker: HttpMocker) -> None:
        http_mocker.get(
            _refunds_request().with_created_gte(_A_START_DATE).with_created_lte(_NOW).with_limit(100).build(),
            _refunds_response().with_pagination().with_record(_a_refund().with_id("last_record_id_from_first_page")).build(),
        )
        http_mocker.get(
            _refunds_request()
            .with_starting_after("last_record_id_from_first_page")
            .with_created_gte(_A_START_DATE)
            .with_created_lte(_NOW)
            .with_limit(100)
            .build(),
            _refunds_response().with_record(_a_refund()).with_record(_a_refund()).build(),
        )

        output = _read(_config().with_start_date(_A_START_DATE), SyncMode.full_refresh)

        assert len(output.records) == 3


@freezegun.freeze_time(_NOW.isoformat())
class IncrementalTest(TestCase):
    @HttpMocker()
    def test_given_no_state_when_read_then_use_refunds_endpoint(self, http_mocker: HttpMocker) -> None:
        cursor_value = int(_A_START_DATE.timestamp()) + 1
        http_mocker.get(
            _refunds_request().with_created_gte(_A_START_DATE).with_created_lte(_NOW).with_limit(100).build(),
            _refunds_response().with_record(_a_refund().with_cursor(cursor_value)).build(),
        )

        output = _read(_config().with_start_date(_A_START_DATE), SyncMode.incremental, _NO_STATE)

        most_recent_state = output.most_recent_state
        assert most_recent_state.stream_descriptor == StreamDescriptor(name=_STREAM_NAME)
        assert most_recent_state.stream_state.updated == str(cursor_value)

    @HttpMocker()
    def test_given_state_when_read_then_return_refunds_from_refund_and_charge_refund_events(self, http_mocker: HttpMocker) -> None:
        state_datetime = _NOW - timedelta(days=5)
        cursor_value = int(state_datetime.timestamp()) + 10
        http_mocker.get(
            _events_request().with_created_gte(state_datetime).with_created_lte(_NOW).with_limit(100).with_types(_EVENT_TYPES).build(),
            _events_response()
            .with_record(
                _an_event()
                .with_id("evt_refund_updated")
                .with_cursor(cursor_value - 5)
                .with_field(FieldPath("type"), "refund.updated")
                .with_field(_DATA_FIELD, _a_refund().with_id("re_1").build())
            )
            .with_record(
                _an_event()
                .with_id("evt_charge_refund_updated")
                .with_cursor(cursor_value)
                .with_field(FieldPath("type"), "charge.refund.updated")
                .with_field(_DATA_FIELD, _a_refund().with_id("re_2").build())
            )
            .build(),
        )

        output = _read(
            _config(),
            SyncMode.incremental,
            StateBuilder().with_stream_state(_STREAM_NAME, {"updated": int(state_datetime.timestamp())}).build(),
        )

        assert sorted(record.record.data["id"] for record in output.records) == ["re_1", "re_2"]
        assert all(record.record.data["object"] == "refund" for record in output.records)
        assert output.most_recent_state.stream_state.updated == str(cursor_value)
