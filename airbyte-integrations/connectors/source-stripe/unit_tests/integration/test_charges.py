#
# Copyright (c) 2025 Airbyte, Inc., all rights reserved.
#

import json
from datetime import datetime, timedelta, timezone
from typing import Any, Dict, List, Optional
from unittest import TestCase

import freezegun
from unit_tests.conftest import get_source

from airbyte_cdk.models import AirbyteStateMessage, ConfiguredAirbyteCatalog, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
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


_STREAM_NAME = "charges"
# Pinned by the hydrated parent, apart from the events-mode list (airbytehq/airbyte#94395 drops charge.refund.updated there).
_HYDRATED_EVENT_TYPES = [
    "charge.captured",
    "charge.expired",
    "charge.failed",
    "charge.pending",
    "charge.refunded",
    "charge.refund.updated",
    "charge.succeeded",
    "charge.updated",
    "refund.failed",
    "refund.updated",
]
# `charge.refund.updated` is left out: its `data.object` is a refund, which events mode would emit as a charge.
_EVENTS_MODE_EVENT_TYPES = [
    "charge.captured",
    "charge.expired",
    "charge.failed",
    "charge.pending",
    "charge.refunded",
    "charge.succeeded",
    "charge.updated",
]
_DATA_FIELD = NestedPath(["data", "object"])
_ACCOUNT_ID = "account_id"
_CLIENT_SECRET = "client_secret"
_NOW = datetime.now(timezone.utc)
_A_CHARGE = {"id": "ch_hydrated", "object": "charge", "amount": 100, "currency": "usd", "created": int(_NOW.timestamp())}
_A_REFUND = {"id": "re_1", "object": "refund", "amount": 50, "charge": "ch_1", "status": "succeeded", "created": int(_NOW.timestamp())}


def _config() -> ConfigBuilder:
    return (
        ConfigBuilder()
        .with_start_date(_NOW - timedelta(days=75))
        .with_account_id(_ACCOUNT_ID)
        .with_client_secret(_CLIENT_SECRET)
        .with_slice_range_in_days(365)
    )


def _catalog() -> ConfiguredAirbyteCatalog:
    return CatalogBuilder().with_stream(_STREAM_NAME, SyncMode.incremental).build()


def _events_request() -> StripeRequestBuilder:
    return StripeRequestBuilder.events_endpoint(_ACCOUNT_ID, _CLIENT_SECRET)


def _charge_request(charge_id: str) -> StripeRequestBuilder:
    return StripeRequestBuilder._for_endpoint(f"charges/{charge_id}", _ACCOUNT_ID, _CLIENT_SECRET)


def _an_event() -> RecordBuilder:
    return create_record_builder(
        find_template("events", __file__),
        FieldPath("data"),
        record_id_path=FieldPath("id"),
        record_cursor_path=FieldPath("created"),
    )


def _a_charge_event(event_id: str, cursor: int, event_type: str, data_object: dict) -> RecordBuilder:
    return _an_event().with_id(event_id).with_cursor(cursor).with_field(FieldPath("type"), event_type).with_field(_DATA_FIELD, data_object)


def _events_response() -> HttpResponseBuilder:
    return create_response_builder(find_template("events", __file__), FieldPath("data"), pagination_strategy=StripePaginationStrategy())


def _a_charge(charge_id: str) -> Dict[str, Any]:
    return {**_A_CHARGE, "id": charge_id}


def _charge_events_request(created_gte: datetime, created_lte: datetime = _NOW) -> HttpRequest:
    return (
        _events_request()
        .with_created_gte(created_gte)
        .with_created_lte(created_lte)
        .with_limit(100)
        .with_types(_HYDRATED_EVENT_TYPES)
        .build()
    )


def _flat_state(state_datetime: datetime) -> List[AirbyteStateMessage]:
    return StateBuilder().with_stream_state(_STREAM_NAME, {"updated": int(state_datetime.timestamp())}).build()


def _read_hydrated(state: List[AirbyteStateMessage], config_builder: Optional[ConfigBuilder] = None) -> EntrypointOutput:
    config = (config_builder or _config()).with_event_based_incremental_sync_mode("hydrated_events").build()
    return read(get_source(config=config, state=state), config=config, catalog=_catalog(), state=state)


@freezegun.freeze_time(_NOW.isoformat())
class ChargesEventsTest(TestCase):
    @HttpMocker()
    def test_given_events_mode_when_read_then_query_events_for_charge_objects_only(self, http_mocker: HttpMocker) -> None:
        state_datetime = _NOW - timedelta(days=5)
        cursor_value = int(state_datetime.timestamp()) + 10
        http_mocker.get(
            _events_request()
            .with_created_gte(state_datetime)
            .with_created_lte(_NOW)
            .with_limit(100)
            .with_types(_EVENTS_MODE_EVENT_TYPES)
            .build(),
            _events_response().with_record(_a_charge_event("evt_1", cursor_value, "charge.updated", _a_charge("ch_1"))).build(),
        )

        config = _config().build()
        state = _flat_state(state_datetime)
        output = read(get_source(config=config, state=state), config=config, catalog=_catalog(), state=state)

        assert [(record.record.data["id"], record.record.data["object"]) for record in output.records] == [("ch_1", "charge")]
        assert output.most_recent_state.stream_state.updated == str(cursor_value)


@freezegun.freeze_time(_NOW.isoformat())
class ChargesHydratedTest(TestCase):
    @HttpMocker()
    def test_given_hydrated_mode_when_read_then_expand_refunds_without_list_prefix(self, http_mocker: HttpMocker) -> None:
        state_datetime = _NOW - timedelta(days=5)
        cursor_value = int(state_datetime.timestamp()) + 1
        hydrated_charge = {**_A_CHARGE, "description": "fresh-from-endpoint"}

        http_mocker.get(
            _events_request()
            .with_created_gte(state_datetime)
            .with_created_lte(_NOW)
            .with_limit(100)
            .with_types(_HYDRATED_EVENT_TYPES)
            .build(),
            _events_response()
            .with_record(
                _an_event().with_cursor(cursor_value).with_field(FieldPath("type"), "charge.updated").with_field(_DATA_FIELD, _A_CHARGE)
            )
            .build(),
        )
        # `refunds`, not `data.refunds`: the `data.` prefix is only valid on list requests.
        http_mocker.get(
            _charge_request("ch_hydrated").with_expands(["refunds"]).build(),
            HttpResponse(json.dumps(hydrated_charge), 200),
        )

        config = _config().with_event_based_incremental_sync_mode("hydrated_events").build()
        state = StateBuilder().with_stream_state(_STREAM_NAME, {"updated": int(state_datetime.timestamp())}).build()
        output = read(get_source(config=config, state=state), config=config, catalog=_catalog(), state=state)

        assert len(output.records) == 1
        assert output.records[0].record.data["id"] == "ch_hydrated"
        assert output.records[0].record.data["description"] == "fresh-from-endpoint"

    @HttpMocker()
    def test_given_hydrated_mode_and_small_slice_range_when_read_then_one_events_window_and_newest_event_stamps_record(
        self, http_mocker: HttpMocker
    ) -> None:
        state_datetime = _NOW - timedelta(days=5)
        older_cursor = int(state_datetime.timestamp()) + 100
        newer_cursor = int(state_datetime.timestamp()) + 200
        charge_request = _charge_request("ch_1").with_expands(["refunds"]).build()

        # The only events request mocked: per-day windows would be unmatched and fail the read.
        http_mocker.get(
            _charge_events_request(state_datetime - timedelta(days=2)),
            _events_response()
            .with_record(_a_charge_event("evt_newer", newer_cursor, "charge.updated", _a_charge("ch_1")))
            .with_record(_a_charge_event("evt_older", older_cursor, "charge.updated", _a_charge("ch_1")))
            .build(),
        )
        http_mocker.get(charge_request, HttpResponse(json.dumps(_a_charge("ch_1")), 200))

        output = _read_hydrated(_flat_state(state_datetime), _config().with_slice_range_in_days(1).with_lookback_window_in_days(2))

        http_mocker.assert_number_of_calls(charge_request, 1)
        assert [record.record.data["updated"] for record in output.records] == [newer_cursor]

    @HttpMocker()
    def test_given_hydrated_mode_and_refund_event_when_read_then_reread_the_refunds_charge(self, http_mocker: HttpMocker) -> None:
        state_datetime = _NOW - timedelta(days=5)
        refund_cursor = int(state_datetime.timestamp()) + 100
        charge_request = _charge_request("ch_1").with_expands(["refunds"]).build()

        http_mocker.get(
            _charge_events_request(state_datetime),
            _events_response().with_record(_a_charge_event("evt_refund", refund_cursor, "charge.refund.updated", _A_REFUND)).build(),
        )
        # No /charges/re_1 mock: HttpMocker fails the read on that request.
        http_mocker.get(charge_request, HttpResponse(json.dumps(_a_charge("ch_1")), 200))

        output = _read_hydrated(_flat_state(state_datetime))

        http_mocker.assert_number_of_calls(charge_request, 1)
        assert [(record.record.data["id"], record.record.data["updated"]) for record in output.records] == [("ch_1", refund_cursor)]

    @HttpMocker()
    def test_given_hydrated_mode_and_refund_updated_event_when_read_then_reread_the_refunds_charge(self, http_mocker: HttpMocker) -> None:
        state_datetime = _NOW - timedelta(days=5)
        refund_cursor = int(state_datetime.timestamp()) + 100
        charge_request = _charge_request("ch_1").with_expands(["refunds"]).build()

        http_mocker.get(
            _charge_events_request(state_datetime),
            _events_response().with_record(_a_charge_event("evt_refund", refund_cursor, "refund.updated", _A_REFUND)).build(),
        )
        http_mocker.get(charge_request, HttpResponse(json.dumps(_a_charge("ch_1")), 200))

        output = _read_hydrated(_flat_state(state_datetime))

        http_mocker.assert_number_of_calls(charge_request, 1)
        assert [(record.record.data["id"], record.record.data["updated"]) for record in output.records] == [("ch_1", refund_cursor)]

    @HttpMocker()
    def test_given_hydrated_mode_and_refund_without_charge_key_when_read_then_no_reread(self, http_mocker: HttpMocker) -> None:
        state_datetime = _NOW - timedelta(days=5)
        refund_without_charge = {key: value for key, value in _A_REFUND.items() if key != "charge"}

        # No charges mock: an empty id would request GET /charges/ (the list endpoint) and fail the read.
        http_mocker.get(
            _charge_events_request(state_datetime),
            _events_response()
            .with_record(_a_charge_event("evt_refund", int(state_datetime.timestamp()) + 100, "refund.updated", refund_without_charge))
            .build(),
        )

        output = _read_hydrated(_flat_state(state_datetime))

        assert output.records == [] and output.errors == []

    @HttpMocker()
    def test_given_hydrated_mode_and_charge_and_refund_events_for_same_charge_when_read_then_reread_once(
        self, http_mocker: HttpMocker
    ) -> None:
        state_datetime = _NOW - timedelta(days=5)
        refund_cursor = int(state_datetime.timestamp()) + 200
        charge_request = _charge_request("ch_1").with_expands(["refunds"]).build()

        http_mocker.get(
            _charge_events_request(state_datetime),
            _events_response()
            .with_record(_a_charge_event("evt_refund", refund_cursor, "charge.refund.updated", _A_REFUND))
            .with_record(_a_charge_event("evt_charge", refund_cursor - 100, "charge.updated", _a_charge("ch_1")))
            .build(),
        )
        http_mocker.get(charge_request, HttpResponse(json.dumps(_a_charge("ch_1")), 200))

        output = _read_hydrated(_flat_state(state_datetime))

        http_mocker.assert_number_of_calls(charge_request, 1)
        assert [(record.record.data["id"], record.record.data["updated"]) for record in output.records] == [("ch_1", refund_cursor)]

    @HttpMocker()
    def test_given_state_emitted_by_hydrated_sync_when_next_sync_then_resume_events_from_its_cursor(self, http_mocker: HttpMocker) -> None:
        state_datetime = _NOW - timedelta(days=5)
        first_cursor = int(state_datetime.timestamp()) + 100
        later = _NOW + timedelta(days=1)
        second_cursor = int(later.timestamp()) - 10
        config = _config().with_lookback_window_in_days(1)

        http_mocker.get(
            _charge_events_request(state_datetime - timedelta(days=1)),
            _events_response().with_record(_a_charge_event("evt_1", first_cursor, "charge.updated", _a_charge("ch_1"))).build(),
        )
        # Sync 2 starts from the cursor sync 1 emitted, minus the 1-day lookback.
        http_mocker.get(
            _charge_events_request(datetime.fromtimestamp(first_cursor, timezone.utc) - timedelta(days=1), later),
            _events_response().with_record(_a_charge_event("evt_2", second_cursor, "charge.updated", _a_charge("ch_2"))).build(),
        )
        for charge_id in ("ch_1", "ch_2"):
            http_mocker.get(
                _charge_request(charge_id).with_expands(["refunds"]).build(), HttpResponse(json.dumps(_a_charge(charge_id)), 200)
            )

        first = _read_hydrated(_flat_state(state_datetime), config)
        with freezegun.freeze_time(later.isoformat()):
            second = _read_hydrated([first.state_messages[-1].state], config)

        assert [record.record.data["id"] for record in first.records] == ["ch_1"]
        assert [(record.record.data["id"], record.record.data["updated"]) for record in second.records] == [("ch_2", second_cursor)]

    @HttpMocker()
    def test_given_every_reread_404s_when_next_sync_then_resume_events_past_the_old_cursor(self, http_mocker: HttpMocker) -> None:
        state_datetime = _NOW - timedelta(days=5)
        first_cursor = int(state_datetime.timestamp()) + 100
        later = _NOW + timedelta(days=1)

        http_mocker.get(
            _charge_events_request(state_datetime),
            _events_response().with_record(_a_charge_event("evt_1", first_cursor, "charge.updated", _a_charge("ch_gone"))).build(),
        )
        http_mocker.get(
            _charge_request("ch_gone").with_expands(["refunds"]).build(),
            HttpResponse(json.dumps({"error": {"type": "invalid_request_error", "message": "No such charge: 'ch_gone'"}}), 404),
        )
        # No record came out of sync 1, yet its state moves the Events lower bound to the event it consumed.
        http_mocker.get(
            _charge_events_request(datetime.fromtimestamp(first_cursor, timezone.utc), later),
            _events_response()
            .with_record(_a_charge_event("evt_2", int(later.timestamp()) - 10, "charge.updated", _a_charge("ch_2")))
            .build(),
        )
        http_mocker.get(_charge_request("ch_2").with_expands(["refunds"]).build(), HttpResponse(json.dumps(_a_charge("ch_2")), 200))

        first = _read_hydrated(_flat_state(state_datetime))
        with freezegun.freeze_time(later.isoformat()):
            second = _read_hydrated([first.state_messages[-1].state])

        assert first.records == [] and first.errors == []
        assert [record.record.data["id"] for record in second.records] == ["ch_2"]
