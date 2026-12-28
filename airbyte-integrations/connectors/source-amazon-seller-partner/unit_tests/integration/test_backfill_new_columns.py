#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

"""
What a connection that was set up before this version does on its first sync with it, with the connection setting
"Backfill new or renamed columns" of the Airbyte platform off and on.

This version adds a column with the marketplace to most streams. With the setting off, which it is unless someone has
switched it on, the platform hands every stream its saved state, and the stream continues where it stopped. With the
setting on, in a connection that propagates schema changes, the platform removes the saved state of a stream before the
sync in which it detects a new column, if the stream is synced incrementally. Such a stream reads again from the start
date. The other streams keep their state. See https://docs.airbyte.com/platform/using-airbyte/schema-change-management.

The tests read whole connections, every stream of a Seller and of a Vendor source, from `FakeSellingPartnerApi`:

- without any state, which shows what each stream requests when it starts from the start date,
- with the state the connection has saved, as the platform hands it over with the setting off,
- with that state without the state of the streams with a new column, as the platform hands it over with the setting on.

The platform is not part of these tests. They remove the state themselves, of the streams its rule names, in each of
the ways it can hand over a stream without a state. The rule and the ways were read in its code.

The saved state in `resource/state` was emitted by version 7.0.6, the last one before the marketplace columns, in a sync
of the same connections against the same fake on `SAVED_AT`. `resource/requests` has the requests for data 7.0.6 sends
when it continues from that state on `NOW`, by stream, and `resource/http_requests` every request of that sync, with
the ones that look for a report, wait for it and download it. With its state kept, a stream has to send exactly these
requests, and the connection no request more or less. All of them were written by reading the connections with `_sync`
in a copy of the connector that has the manifest and the components of 7.0.6. A later version that changes the requests
of a stream on purpose changes them in these files.

The connections are read again with marketplaces in Additional Marketplaces: with the state of 7.0.6, when the
marketplaces are added together with the upgrade, with the state this version saves once it has synced them, and with
that state after the marketplaces are removed again. Each marketplace of a stream then gets the requests of 7.0.6.
The Seller sources that change their settings also turn on Include Non-Amazon Orders, which gives a connection two
streams without a state next to the streams that have one.
"""

import copy
import dataclasses
import functools
import hashlib
import json
import re
from collections import Counter
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Any, Callable, Dict, List, Mapping, Optional, Tuple
from unittest.mock import Mock

import freezegun
import pendulum
import pytest
import yaml
from components import ReportCreationRequester

from airbyte_cdk.models import (
    AirbyteStateMessageSerializer,
    AirbyteStream,
    AirbyteStreamStatus,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    SyncMode,
)
from airbyte_cdk.models.airbyte_protocol_serializers import AirbyteStreamSerializer
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.sources.declarative.interpolation.interpolated_string import InterpolatedString
from airbyte_cdk.sources.declarative.parsers.manifest_reference_resolver import ManifestReferenceResolver
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.utils.data import get_unit_test_folder

from .config import MARKETPLACE_ID, TIME_FORMAT, ConfigBuilder
from .fake_selling_partner_api import REQUEST_FIELD, SELLER_FEEDBACK_REQUEST_FIELD, FakeSellingPartnerApi, report_documents


_MANIFEST_PATH = Path(__file__).parent.parent.parent / "manifest.yaml"

US = MARKETPLACE_ID
CA = "A2EUQ1WTGCTBG2"
BR = "A2Q3Y263D00KWC"
NON_AMAZON_US = "A2ZV50J4W1RKNI"
# The marketplaces the selling partner of the tests is registered in. The fake refuses a request for any other one.
MARKETPLACES_OF_THE_ACCOUNT = [US, CA, NON_AMAZON_US]

# The syncs of the tests run on `NOW`. The connections sync from `START_DATE` and saved their state on `SAVED_AT`, which
# is the day the state in `resource/state` is from. Every day in between is above 12, so that a date read in the format
# of another marketplace is an error.
NOW = pendulum.datetime(year=2024, month=6, day=25)
START_DATE = NOW.subtract(days=10)
SAVED_AT = NOW.subtract(days=4, hours=12)

# The column this version adds: `marketplaceId` to the report and the Fulfillment Inbound streams, `MarketplaceId` to
# OrderItems.
MARKETPLACE_COLUMNS = ("marketplaceId", "MarketplaceId")
# Streams whose marketplace column is older than this version: Amazon returns `MarketplaceId` with an order, and these
# two reports had `marketplaceId` before. For the platform they have no new column.
STREAMS_THAT_HAD_A_MARKETPLACE_COLUMN = ("Orders", "GET_SALES_AND_TRAFFIC_REPORT", "GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH")
# The streams a Seller source gets when it turns on Include Non-Amazon Orders. A connection gets them without a state.
# A source that does not turn the option on has the streams of 7.0.6 and no others.
NON_AMAZON_STREAMS = ("NonAmazonOrders", "NonAmazonOrderItems")
# How the fake describes the request for an access token.
TOKEN_REQUEST = json.dumps({"operation": "token"})
# The Fulfillment Inbound streams are requested for the marketplace of `region`, whatever marketplaces are added.
FULFILLMENT_INBOUND_STREAMS = ("FbaInboundShipments", "FbaInboundShipmentItems")
# The report streams whose request has report options, fixed ones or the ones of the Report Options setting. Amazon does
# not list the options of an existing report, so with several marketplaces these streams do not look for a report they
# could use instead of creating one.
STREAMS_WITH_REPORT_OPTIONS = (
    "GET_BRAND_ANALYTICS_ALTERNATE_PURCHASE_REPORT",
    "GET_BRAND_ANALYTICS_ITEM_COMPARISON_REPORT",
    "GET_BRAND_ANALYTICS_MARKET_BASKET_REPORT",
    "GET_BRAND_ANALYTICS_REPEAT_PURCHASE_REPORT",
    "GET_BRAND_ANALYTICS_SEARCH_TERMS_REPORT",
    "GET_LEDGER_DETAIL_VIEW_DATA",
    "GET_LEDGER_SUMMARY_VIEW_DATA",
    "GET_SALES_AND_TRAFFIC_REPORT",
    "GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH",
    "GET_VENDOR_FORECASTING_FRESH_REPORT",
    "GET_VENDOR_FORECASTING_RETAIL_REPORT",
    "GET_VENDOR_INVENTORY_REPORT",
    "GET_VENDOR_NET_PURE_PRODUCT_MARGIN_REPORT",
    "GET_VENDOR_SALES_REPORT",
    "GET_VENDOR_TRAFFIC_REPORT",
)
# The listings streams, whose key includes the marketplace when a source has several. Only then they ask for English
# column headers with a report option.
LISTINGS_STREAMS = (
    "GET_MERCHANT_LISTINGS_ALL_DATA",
    "GET_MERCHANT_LISTINGS_DATA",
    "GET_MERCHANT_LISTINGS_DATA_BACK_COMPAT",
    "GET_MERCHANT_LISTINGS_INACTIVE_DATA",
)
# With several marketplaces, the browse tree report and the listings reports have an option too, and
# GET_SALES_AND_TRAFFIC_REPORT_BY_DATE, which sends no options, sends no lookup either: its report type is the one of
# the two Sales and Traffic streams above.
STREAMS_WITHOUT_LOOKUP_FOR_SEVERAL_MARKETPLACES = (
    *STREAMS_WITH_REPORT_OPTIONS,
    *LISTINGS_STREAMS,
    "GET_SALES_AND_TRAFFIC_REPORT_BY_DATE",
    "GET_XML_BROWSE_TREE_DATA",
)


def _report_options_for_several_marketplaces(report_type: str, marketplace_id: str) -> Optional[Dict[str, str]]:
    """The report options a report has only when the source has several marketplaces."""
    if report_type == "GET_XML_BROWSE_TREE_DATA":
        return {"MarketplaceId": marketplace_id}
    if report_type in LISTINGS_STREAMS:
        return {"preferredReportDocumentLocale": "en_US"}
    return None


# The incremental streams of 7.0.6 that get no new column, so they keep their state whatever the setting is, each with
# the digest of the columns it had in 7.0.6, see `_columns`. A stream that gets a column, or a column of another type,
# loses its state as well when the setting is on. It has to leave this list, and the migration guide has to say so.
INCREMENTAL_STREAMS_WITHOUT_NEW_COLUMN = {
    "Seller": {
        "GET_SALES_AND_TRAFFIC_REPORT": "1b57409b27be",
        "GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH": "1b57409b27be",
        "GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE_V2": "6ed7d21243ff",
        "ListFinancialEventGroups": "703638dc4ad1",
        "ListFinancialEvents": "ee7c6890f1bd",
        "Orders": "c05b29efc743",
    },
    "Vendor": {
        "GET_SALES_AND_TRAFFIC_REPORT": "1b57409b27be",
        "GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH": "1b57409b27be",
        "GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE_V2": "6ed7d21243ff",
        "VendorDirectFulfillmentShipping": "8ba2e75f59cb",
        "VendorOrders": "18bcd4e392d2",
        "VendorOrdersStatus": "37c85c6eb7cf",
    },
}

# How the platform hands over a stream whose state it has removed: with its descriptor and no state, which is what
# the sync that detects the new column gets, with a null state, or not at all, as after a retry of that sync.
STATE_REMOVED_FROM_MESSAGE = "state_removed_from_message"
STATE_SET_TO_NULL = "state_set_to_null"
MESSAGE_REMOVED = "message_removed"


@dataclass(frozen=True)
class Connection:
    account_type: str
    additional_marketplaces: Tuple[str, ...] = ()
    # The streams the connection syncs, by default every stream of the source.
    selected_streams: Optional[Tuple[str, ...]] = None
    # Whether the connection syncs only the streams that a source of the other account type does not have.
    only_streams_of_its_account_type: bool = False
    # Whether Include Non-Amazon Orders is on.
    non_amazon_orders: bool = False

    @property
    def marketplace_ids(self) -> List[str]:
        return [US] + [{"CA": CA}[country_code] for country_code in self.additional_marketplaces]

    @property
    def config(self) -> Dict[str, Any]:
        """The settings of a source that was set up before this version, with the marketplaces added if there are any."""
        builder = ConfigBuilder().with_account_type(self.account_type).with_start_date(START_DATE).without_end_date()
        if self.additional_marketplaces:
            builder.with_additional_marketplaces(list(self.additional_marketplaces))
        if self.non_amazon_orders:
            builder.with_non_amazon_orders()
        return dict(builder.build())

    def marketplaces_of(self, stream_name: str) -> List[str]:
        """
        The marketplaces a stream reads. Reports are requested once per marketplace of the source, and orders for all of
        them at once. Fulfillment Inbound shipments are requested for the marketplace of `region` only.
        """
        if stream_name in NON_AMAZON_STREAMS:
            return [NON_AMAZON_US]
        return self.marketplace_ids[:1] if stream_name in FULFILLMENT_INBOUND_STREAMS else self.marketplace_ids


@functools.lru_cache(maxsize=None)
def _manifest() -> Dict[str, Any]:
    return yaml.safe_load(_MANIFEST_PATH.read_text())


@functools.lru_cache(maxsize=None)
def _report_documents() -> Dict[str, Tuple[str, List[str], List[str]]]:
    return report_documents(_manifest())


def _source(connection: Connection, catalog: Any, state: List[Any]) -> ConcurrentDeclarativeSource:
    """
    The source as the image of the connector builds it. `YamlDeclarativeSource` adds nothing but reading the manifest
    from its file, which takes most of the time of building a source and is done once here.
    """
    return ConcurrentDeclarativeSource(catalog=catalog, config=connection.config, state=state, source_config=copy.deepcopy(_manifest()))


@functools.lru_cache(maxsize=None)
def _streams_of_source(
    account_type: str, additional_marketplaces: Tuple[str, ...] = (), non_amazon_orders: bool = False
) -> Dict[str, AirbyteStream]:
    with freezegun.freeze_time(NOW.isoformat()):
        source_settings = Connection(account_type, additional_marketplaces, non_amazon_orders=non_amazon_orders)
        source = _source(source_settings, CatalogBuilder().build(), [])
        return {stream.name: stream.as_airbyte_stream() for stream in source.streams(source._config)}


def _streams(connection: Connection) -> Dict[str, AirbyteStream]:
    """The streams a connection syncs, as the source discovers them."""
    streams = _streams_of_source(connection.account_type, connection.additional_marketplaces, connection.non_amazon_orders)
    if connection.only_streams_of_its_account_type:
        other_account_type = "Vendor" if connection.account_type == "Seller" else "Seller"
        streams_of_other_account_type = _streams_of_source(other_account_type, connection.additional_marketplaces)
        streams = {name: stream for name, stream in streams.items() if name not in streams_of_other_account_type}
    return {name: stream for name, stream in streams.items() if connection.selected_streams is None or name in connection.selected_streams}


def _is_incremental(stream: AirbyteStream) -> bool:
    return SyncMode.incremental in stream.supported_sync_modes


@functools.lru_cache(maxsize=None)
def _catalog_of_7_0_6(account_type: str) -> Dict[str, AirbyteStream]:
    """
    The streams 7.0.6 discovers for a source with one marketplace, with their sync modes, cursors and primary keys,
    written by reading its catalog. The schemas are left out: the connector does not read them from the catalog of a
    connection.
    """
    catalog_path = get_unit_test_folder(__file__) / "resource" / "catalog" / f"{account_type.lower()}_7.0.6.json"
    streams = json.loads(catalog_path.read_text())
    return {stream["name"]: AirbyteStreamSerializer.load({**stream, "json_schema": {}}) for stream in streams}


def _configured_catalog(streams: Mapping[str, AirbyteStream]) -> ConfiguredAirbyteCatalog:
    """
    The catalog of a connection as the platform saves it: every stream incrementally if it can be, with the cursor and
    the primary key the source has discovered, and deduplicated in the destination if it has both.
    """
    configured_streams = []
    for stream in streams.values():
        incremental = _is_incremental(stream)
        deduplicated = incremental and bool(stream.source_defined_primary_key)
        configured_streams.append(
            ConfiguredAirbyteStream(
                stream=stream,
                sync_mode=SyncMode.incremental if incremental else SyncMode.full_refresh,
                destination_sync_mode=DestinationSyncMode.append_dedup if deduplicated else DestinationSyncMode.append,
                cursor_field=stream.default_cursor_field if incremental else None,
                primary_key=stream.source_defined_primary_key,
            )
        )
    return ConfiguredAirbyteCatalog(streams=configured_streams)


def _marketplace_column(stream: AirbyteStream) -> Optional[str]:
    return next((column for column in MARKETPLACE_COLUMNS if column in stream.json_schema["properties"]), None)


def _columns(stream: AirbyteStream) -> str:
    """
    A digest of the columns of a stream: of every field at every level with its schema, which is what the platform
    compares to detect a new column or a changed type.
    """

    def fields(schema: Mapping[str, Any], path: Tuple[str, ...] = ()) -> List[Tuple[Tuple[str, ...], Any]]:
        found = []
        for name, field in (schema.get("properties") or {}).items():
            found.append(((*path, name), field))
            found.extend(fields(field, (*path, name)))
            if isinstance(field.get("items"), dict):
                found.extend(fields(field["items"], (*path, name, "[]")))
        return found

    columns = {".".join(path): field for path, field in fields(stream.json_schema)}
    return hashlib.sha256(json.dumps(columns, sort_keys=True).encode()).hexdigest()[:12]


@functools.lru_cache(maxsize=None)
def _state_of_7_0_6(account_type: str) -> Tuple[Dict[str, Any], ...]:
    """The state messages of a connection that version 7.0.6 has synced, one for each of its streams."""
    state_path = get_unit_test_folder(__file__) / "resource" / "state" / f"{account_type.lower()}_7.0.6.json"
    return tuple(json.loads(state_path.read_text()))


def _streams_of_7_0_6(account_type: str) -> List[str]:
    return [message["stream"]["stream_descriptor"]["name"] for message in _state_of_7_0_6(account_type)]


@functools.lru_cache(maxsize=None)
def _requests_of_7_0_6(account_type: str) -> Dict[str, List[Dict[str, Any]]]:
    """The requests version 7.0.6 sends for each stream of a connection when it continues from `_state_of_7_0_6` on `NOW`."""
    requests_path = get_unit_test_folder(__file__) / "resource" / "requests" / f"{account_type.lower()}_7.0.6.json"
    return json.loads(requests_path.read_text())


def _requests_that_continue(connection: Connection, stream_name: str) -> List[str]:
    """
    What a stream of a connection has to request when it continues from its saved state: what 7.0.6 requests, once for
    each marketplace the stream is requested for. Orders are requested for all marketplaces at once. With several
    marketplaces, the browse tree report names its marketplace in a report option, which Amazon takes it from, and the
    listings reports ask for English column headers in one.
    """
    marketplace_ids = connection.marketplaces_of(stream_name)
    requests = []
    for request in _requests_of_7_0_6(connection.account_type)[stream_name]:
        if "marketplaceIds" in request:
            for marketplace_id in marketplace_ids:
                report = {**request, "marketplaceIds": [marketplace_id]}
                report_options = _report_options_for_several_marketplaces(request["reportType"], marketplace_id)
                if report_options and len(marketplace_ids) > 1:
                    report["reportOptions"] = report_options
                requests.append(report)
        elif "MarketplaceIds" in request:
            requests.append({**request, "MarketplaceIds": ",".join(marketplace_ids)})
        elif "MarketplaceId" in request:
            requests.extend({**request, "MarketplaceId": marketplace_id} for marketplace_id in marketplace_ids)
        else:
            requests.append(request)
    return sorted(json.dumps(request, sort_keys=True) for request in requests)


@functools.lru_cache(maxsize=None)
def _http_requests_of_7_0_6(account_type: str) -> Dict[str, int]:
    """
    Every request version 7.0.6 sends when a connection continues from `_state_of_7_0_6` on `NOW`, as the fake describes
    it, with the number of times it is sent.
    """
    requests_path = get_unit_test_folder(__file__) / "resource" / "http_requests" / f"{account_type.lower()}_7.0.6.json"
    return json.loads(requests_path.read_text())


def _http_requests_that_continue(connection: Connection) -> Dict[str, int]:
    """
    Every request a connection has to send when its streams continue from their saved state: the requests of 7.0.6,
    once for each marketplace a report is requested for. The orders of all marketplaces are requested at once, and
    each of them has an order with its items. With several marketplaces, the browse tree report names its marketplace
    in a report option, and a stream whose report can have report options does not look for an existing report.

    A connection that syncs a part of the streams of 7.0.6 has to send the requests of these streams. A request for a
    token belongs to no stream. How many of them a connection sends depends on the streams it has, so they are
    expected only of a connection that has exactly the streams of 7.0.6.
    """
    marketplace_ids = connection.marketplace_ids
    several_marketplaces = len(marketplace_ids) > 1
    requests_of_7_0_6 = _requests_of_7_0_6(connection.account_type)
    streams = [name for name in _streams(connection) if name in requests_of_7_0_6]
    has_the_streams_of_7_0_6 = sorted(_streams(connection)) == sorted(requests_of_7_0_6)

    def what_is_requested(request: Mapping[str, Any]) -> str:
        """The report type of a request that is about a report, and the operation of any other request."""
        about = request.get("reportOf", request)
        return about.get("reportType") or about.get("reportTypes") or about["operation"]

    requested_by_the_streams = {what_is_requested(request) for name in streams for request in requests_of_7_0_6[name]}
    requested_by_other_streams = {
        what_is_requested(request) for name in set(requests_of_7_0_6) - set(streams) for request in requests_of_7_0_6[name]
    }
    # Otherwise the requests of 7.0.6 could not be told apart by stream here.
    assert not requested_by_the_streams & requested_by_other_streams
    # The items of an order or of a shipment are requested by the stream that reads the orders or the shipments for them.
    parents = {"getOrderItems": "getOrders", "getShipmentItems": "getShipments"}

    def reports_created(stream_name: str, report_type: str) -> int:
        return sum(
            1
            for request in requests_of_7_0_6[stream_name]
            if request["operation"] == "createReport" and request["reportType"] == report_type
        )

    expected: Dict[str, int] = Counter()
    for description, times in _http_requests_of_7_0_6(connection.account_type).items():
        request = json.loads(description)
        report = request.get("reportOf", request)
        if request["operation"] == "token":
            if not has_the_streams_of_7_0_6:
                continue
            requests = [request]
        elif parents.get(request["operation"], what_is_requested(request)) not in requested_by_the_streams:
            continue
        elif request["operation"] == "getReports" and "marketplaceIds" in request:
            # The lookup of a report the connector could use instead of creating one. 7.0.6 sends one before each report
            # it creates. With several marketplaces, a stream whose report can have report options sends none.
            report_type = request["reportTypes"]
            assert times == sum(reports_created(name, report_type) for name in streams), report_type
            if several_marketplaces:
                times = sum(
                    reports_created(name, report_type) for name in streams if name not in STREAMS_WITHOUT_LOOKUP_FOR_SEVERAL_MARKETPLACES
                )
            requests = [{**request, "marketplaceIds": marketplace_id} for marketplace_id in marketplace_ids] if times else []
        elif "marketplaceIds" in report:
            reports = [{**report, "marketplaceIds": [marketplace_id]} for marketplace_id in marketplace_ids]
            if several_marketplaces and _report_options_for_several_marketplaces(report["reportType"], ""):
                reports = [
                    {
                        **report_,
                        "reportOptions": _report_options_for_several_marketplaces(report["reportType"], report_["marketplaceIds"][0]),
                    }
                    for report_ in reports
                ]
            requests = [{**request, "reportOf": report_} if "reportOf" in request else report_ for report_ in reports]
        elif "MarketplaceIds" in request:
            requests = [{**request, "MarketplaceIds": ",".join(marketplace_ids)}]
        elif request["operation"] == "getOrderItems":
            orders = [request["itemsOf"].replace(MARKETPLACE_ID, marketplace_id) for marketplace_id in marketplace_ids]
            requests = [{**request, "itemsOf": order} for order in orders]
        else:
            requests = [request]
        for request_ in requests:
            expected[json.dumps(request_, sort_keys=True)] += times
    return dict(expected)


def _streams_with_new_column(connection: Connection) -> List[str]:
    """
    The streams whose state the platform removes when "Backfill new or renamed columns" is on: the streams the
    connection had before this version, that it syncs incrementally and that have a column they did not have.
    """
    return [
        name
        for name, stream in _streams(connection).items()
        if name in _streams_of_7_0_6(connection.account_type)
        and _is_incremental(stream)
        and _marketplace_column(stream)
        and name not in STREAMS_THAT_HAD_A_MARKETPLACE_COLUMN
    ]


def _without_state_of(state: List[Dict[str, Any]], stream_names: List[str], how: str = STATE_REMOVED_FROM_MESSAGE) -> List[Dict[str, Any]]:
    """The state as the platform hands it over once it has removed the state of some streams."""
    remaining = []
    for message in state:
        descriptor = message["stream"]["stream_descriptor"]
        if descriptor["name"] not in stream_names:
            remaining.append(message)
        elif how == STATE_REMOVED_FROM_MESSAGE:
            remaining.append({"type": "STREAM", "stream": {"stream_descriptor": descriptor}})
        elif how == STATE_SET_TO_NULL:
            remaining.append({"type": "STREAM", "stream": {"stream_descriptor": descriptor, "stream_state": None}})
    return remaining


def _times(state: Any) -> List[datetime]:
    """Every point in time of a state. A cursor value in another format than `TIME_FORMAT` is an error."""
    if isinstance(state, dict):
        return [time for value in state.values() for time in _times(value)]
    if isinstance(state, list):
        return [time for value in state for time in _times(value)]
    if isinstance(state, str) and re.match(r"\d{4}-\d{2}-\d{2}", state):
        return [datetime.strptime(state, TIME_FORMAT)]
    return []


def _cursors(state: Mapping[str, Any]) -> Dict[Optional[str], datetime]:
    """
    The point in time each cursor of a state has reached: of each marketplace, for a stream that keeps a cursor per
    marketplace, and else of the stream, under the key None. A stream that keeps a cursor per order or per settlement
    report counts as one that has a cursor of the stream.
    """
    partitions = state.get("states")
    if partitions is not None and all("marketplace_id" in partition["partition"] for partition in partitions):
        return {partition["partition"]["marketplace_id"]: max(_times(partition["cursor"])) for partition in partitions}
    return {None: max(_times(state))}


def _format(state: Any) -> Any:
    """
    The format of a state: its keys and the types of their values, at every level. The partitions of a state that keeps
    a cursor per partition count once, however many there are.
    """
    if isinstance(state, dict):
        return {key: _format(value) for key, value in state.items()}
    if isinstance(state, list):
        return sorted({json.dumps(_format(value), sort_keys=True) for value in state})
    return type(state).__name__


def _marketplaces(request: Mapping[str, Any]) -> Tuple[str, ...]:
    """The marketplaces a request names: in the body of a report, in the parameters of orders and shipments."""
    if "marketplaceIds" in request:
        return tuple(request["marketplaceIds"])
    marketplace_ids = request.get("MarketplaceIds") or request.get("MarketplaceId")
    return tuple(marketplace_ids.split(",")) if marketplace_ids else ()


class Sync:
    """What a sync of a connection has requested and what it has emitted, by stream."""

    def __init__(self, output: EntrypointOutput, api: FakeSellingPartnerApi, stream_names: List[str]) -> None:
        self.api = api
        self.stream_names = stream_names
        self.errors = [error.trace.error.message for error in output.errors]
        self._records: Dict[str, List[Dict[str, Any]]] = {}
        for message in output.records:
            self._records.setdefault(message.record.stream, []).append(message.record.data)
        self._states: Dict[str, Any] = {}
        for message in output.state_messages:
            stream_state = AirbyteStateMessageSerializer.dump(message.state)["stream"]
            self._states[stream_state["stream_descriptor"]["name"]] = stream_state.get("stream_state")
        self.completed_streams = [name for name in stream_names if output.get_stream_statuses(name)[-1:] == [AirbyteStreamStatus.COMPLETE]]

    @property
    def streams_with_output(self) -> List[str]:
        return sorted(set(self._records) | set(self._states))

    @property
    def state_messages(self) -> List[Dict[str, Any]]:
        """The last state of every stream, as the platform saves it and hands it to the next sync."""
        return [
            {"type": "STREAM", "stream": {"stream_descriptor": {"name": name}, "stream_state": state}}
            for name, state in self._states.items()
        ]

    def state(self, stream_name: str) -> Any:
        return self._states.get(stream_name)

    def records(self, stream_name: str) -> List[Dict[str, Any]]:
        return self._records.get(stream_name, [])

    def data(self, stream_name: str) -> List[str]:
        """The records of a stream without the number of their request, which differs from sync to sync."""
        records = self.records(stream_name)
        return sorted(
            json.dumps(
                {field: value for field, value in record.items() if field not in (REQUEST_FIELD, SELLER_FEEDBACK_REQUEST_FIELD)},
                sort_keys=True,
            )
            for record in records
        )

    def requests(self, stream_name: str) -> List[str]:
        """
        The requests for data the records of a stream refer to, each of them once, by what it asks for: its operation
        and its parameters.

        Two streams can send the same request: the shipments are read by FbaInboundShipments and again by
        FbaInboundShipmentItems, which reads them as its parent, and the orders likewise. The fake cannot tell which of
        the two requests an item belongs to, see `FakeSellingPartnerApi`, so the number of the request a record names
        is not looked at here, only what that request asks for.
        """
        return sorted({json.dumps(self.api.request_of(record), sort_keys=True) for record in self.records(stream_name)})

    def _requests_sent_and_referred_to(self) -> Tuple[Counter, Counter]:
        """
        How often each request for data was sent, and how many streams have records that refer to it. A stream counts
        once for a request, however many records it has of it.
        """
        sent = Counter(json.dumps(request, sort_keys=True) for request in self.api.requests)
        referred_to = Counter(request for stream_name in self._records for request in self.requests(stream_name))
        return sent, referred_to

    def requests_without_records(self) -> List[str]:
        """The requests for data that were sent more often than there are streams whose records refer to them."""
        sent, referred_to = self._requests_sent_and_referred_to()
        return sorted((sent - referred_to).elements())

    def requests_not_sent(self) -> List[str]:
        """The requests for data that the records of more streams refer to than were sent."""
        sent, referred_to = self._requests_sent_and_referred_to()
        return sorted((referred_to - sent).elements())

    def http_requests(self) -> Dict[str, int]:
        """Every request of the sync as the fake describes it, with the number of times it was sent."""
        return dict(Counter(self.api.http_requests))

    def first_requested_times(self, stream_name: str) -> Dict[Tuple[str, ...], datetime]:
        """The earliest point in time a stream has requested, for each set of marketplaces it has sent requests for."""
        first_requested: Dict[Tuple[str, ...], datetime] = {}
        for request in map(json.loads, self.requests(stream_name)):
            times = _times(request)
            if times:
                marketplaces = _marketplaces(request)
                first_requested[marketplaces] = min(times + [first_requested.get(marketplaces, times[0])])
        return first_requested

    def reports(self, stream_name: Optional[str] = None) -> List[Dict[str, Any]]:
        """The reports the sync has created, or the ones of them a stream has read."""
        requests = self.api.requests if stream_name is None else map(json.loads, self.requests(stream_name))
        return [request for request in requests if request["operation"] == "createReport"]


def _sync(
    requests_mock: Any,
    connection: Connection,
    state: Optional[List[Dict[str, Any]]] = None,
    at: pendulum.DateTime = NOW,
    throttled: bool = False,
    other_reports: Optional[List[Dict[str, Any]]] = None,
    catalog_saved_by_7_0_6: bool = False,
    **amazon: Any,
) -> Sync:
    """
    Reads a connection as the platform runs it: with the catalog of the connection, see `_configured_catalog`, and with
    the state parsed from the state messages the way the entrypoint of the connector parses its state file. The catalog
    is the one this version discovers, as after a schema refresh, or the one 7.0.6 has discovered and the platform has
    saved, which the connection has until its schema is refreshed. `amazon` is what Amazon does differently in this
    sync, see `FakeSellingPartnerApi`.
    """
    with freezegun.freeze_time(at.isoformat()):
        api = FakeSellingPartnerApi(requests_mock, _report_documents(), MARKETPLACES_OF_THE_ACCOUNT, throttled=throttled, **amazon)
        api.other_reports.extend(other_reports or [])
        streams = _streams(connection)
        if catalog_saved_by_7_0_6:
            streams = {name: stream for name, stream in _catalog_of_7_0_6(connection.account_type).items() if name in streams}
        catalog = _configured_catalog(streams)
        state_messages = [AirbyteStateMessageSerializer.load(message) for message in state or []]
        source = _source(connection, catalog, state_messages)
        source.write_config = Mock()
        # This ensures the transformed config is used
        config = source.configure(config=connection.config, temp_dir="/fake/path/config.json")
        return Sync(read(source, config, catalog, state_messages), api, list(streams))


# A sync of a whole connection takes seconds, and every test of a connection looks at the same few syncs. Each of them
# runs once, in the first test that needs it.
_SYNCS: Dict[Tuple[Any, ...], Sync] = {}


def _once(key: Tuple[Any, ...], sync: Callable[[], Sync]) -> Sync:
    if key not in _SYNCS:
        _SYNCS[key] = sync()
    return _SYNCS[key]


def _reports_amazon_lists(first_sync: Sync, several_marketplaces: bool) -> List[Dict[str, Any]]:
    """
    Reports that `getReports` returns when a stream reads again from the start date, for exactly the type, the period
    and the marketplace of every report that stream asks for. The connector must use none of them. One is the report of
    an earlier sync, which is done. For a source with several marketplaces there are more, all in progress. One was
    asked for by another application, for one more marketplace: it lists that marketplace as well. One does not name
    its marketplaces, so Amazon lists it for each of them. And for a report that can have report options, one is for
    exactly that marketplace: Amazon does not list the options a report was created with, so it can be a report with
    other options, such as the monthly Sales and Traffic report for the daily one, which has the same report type, or
    the browse tree of another marketplace. A source with one marketplace uses reports in progress as 7.0.6 does, so
    they are not listed for it.
    """
    reports = {}
    for stream_name in first_sync.stream_names:
        for request in first_sync.reports(stream_name):
            if "dataStartTime" not in request:
                continue
            period = {field: request[field] for field in ("reportType", "dataStartTime", "dataEndTime")}
            created = {"createdTime": SAVED_AT.strftime(TIME_FORMAT)}
            # Two streams can ask for the same report type, period and marketplace. Amazon lists one report for both.
            name = "-".join([*period.values(), *request["marketplaceIds"]])
            reports[f"earlier-sync-{name}"] = {"processingStatus": "DONE", "marketplaceIds": request["marketplaceIds"], **period, **created}
            if several_marketplaces:
                in_progress = {"processingStatus": "IN_PROGRESS", **period, **created}
                reports[f"other-application-{name}"] = {**in_progress, "marketplaceIds": [*request["marketplaceIds"], BR]}
                reports[f"without-marketplaces-{name}"] = in_progress
                if stream_name in STREAMS_WITHOUT_LOOKUP_FOR_SEVERAL_MARKETPLACES:
                    reports[f"with-other-report-options-{name}"] = {**in_progress, "marketplaceIds": request["marketplaceIds"]}
    # In an order that does not depend on the order in which the threads of the first sync have sent their requests.
    return [{"reportId": report_id, **report} for report_id, report in sorted(reports.items())]


class _ExistingConnection:
    """
    The tests of one connection that existed before this version. A subclass names the connection and tells who has
    saved its state: 7.0.6 or, once it has synced with this version, this version.
    """

    connection: Connection
    # The additional marketplaces the source had when this version saved the state. None if 7.0.6 has saved the state.
    state_saved_with_marketplaces: Optional[Tuple[str, ...]] = None

    @pytest.fixture(autouse=True)
    def _selling_partner_api(self, requests_mock: Any, no_requests_cache: None) -> None:
        self._requests_mock = requests_mock

    def _key(self, sync_name: str) -> Tuple[Any, ...]:
        return (self.connection, self.state_saved_with_marketplaces, sync_name)

    @property
    def saved_state(self) -> List[Dict[str, Any]]:
        if self.state_saved_with_marketplaces is None:
            return list(_state_of_7_0_6(self.connection.account_type))
        # The connection has synced with this version before the platform detected the new columns: the platform looks
        # for schema changes at most once a day, or once in 15 minutes on Airbyte Cloud. It has no new streams yet.
        streams = tuple(name for name in _streams(self.connection) if name in _streams_of_7_0_6(self.connection.account_type))
        connection = Connection(self.connection.account_type, self.state_saved_with_marketplaces, selected_streams=streams)
        return _once((connection, "sync that saved the state"), lambda: _sync(self._requests_mock, connection, at=SAVED_AT)).state_messages

    @property
    def streams_with_new_column(self) -> List[str]:
        return _streams_with_new_column(self.connection)

    def first_sync(self) -> Sync:
        """The sync of the connection without any state: every stream reads from the start date."""
        return _once((self.connection, "first sync"), lambda: _sync(self._requests_mock, self.connection))

    def sync_with_state_kept(self) -> Sync:
        """The sync with "Backfill new or renamed columns" off: every stream gets its saved state."""
        return _once(self._key("state kept"), lambda: _sync(self._requests_mock, self.connection, self.saved_state))

    def sync_with_state_removed(self) -> Sync:
        """
        The sync with "Backfill new or renamed columns" on: the streams with a new column get no state. Amazon lists
        reports for the periods these streams read again, see `_reports_amazon_lists`.
        """

        def sync() -> Sync:
            state = _without_state_of(self.saved_state, self.streams_with_new_column)
            other_reports = _reports_amazon_lists(self.first_sync(), several_marketplaces=bool(self.connection.additional_marketplaces))
            return _sync(self._requests_mock, self.connection, state, other_reports=other_reports)

        return _once(self._key("state removed"), sync)

    def sync_with_catalog_saved_by_7_0_6(self) -> Sync:
        """The sync with the saved state before the schema of the connection is refreshed: it has the catalog of 7.0.6."""
        return _once(
            self._key("catalog saved by 7.0.6"),
            lambda: _sync(self._requests_mock, self.connection, self.saved_state, catalog_saved_by_7_0_6=True),
        )

    def continues_from_saved_state(self, stream_name: str) -> bool:
        """Whether a stream has a cursor and a saved state. Any other stream reads the same in every sync."""
        has_saved_state = any(message["stream"]["stream_descriptor"]["name"] == stream_name for message in self.saved_state)
        return has_saved_state and _is_incremental(_streams(self.connection)[stream_name])

    def saved_cursor(self, stream_name: str) -> datetime:
        """The point in time a stream has synced up to. Every marketplace of a stream has synced up to the same one."""
        return max(
            time
            for message in self.saved_state
            if message["stream"]["stream_descriptor"]["name"] == stream_name
            for time in _times(message)
        )

    def marketplaces_with_a_cursor(self, stream_name: str) -> List[Optional[str]]:
        """
        The cursors a stream has to keep: one per marketplace if it creates a report for each marketplace of a source
        with several, and else one for the stream, named None as in `_cursors`. Every other stream of 7.0.6, also the
        one of the orders of all marketplaces, sends requests that do not depend on the number of marketplaces.
        """
        creates_reports = any(
            request["operation"] == "createReport" for request in _requests_of_7_0_6(self.connection.account_type).get(stream_name, [])
        )
        if creates_reports and len(self.connection.marketplace_ids) > 1:
            return list(self.connection.marketplace_ids)
        return [None]

    def saved_format(self, stream_name: str) -> Any:
        return next(
            _format(message["stream"]["stream_state"])
            for message in self.saved_state
            if message["stream"]["stream_descriptor"]["name"] == stream_name
        )

    def assert_every_stream_is_read(self, sync: Sync) -> None:
        """No stream fails or is left out, and every stream reads the reports the sync has created for it and no others."""
        assert sync.api.other_reports_read == []
        assert sync.errors == []
        assert sync.completed_streams == sync.stream_names
        assert sorted(sync.streams_with_output) == sorted(sync.stream_names)
        for name, stream in _streams(self.connection).items():
            assert sync.records(name), name
            assert sync.state(name), name
            # A valid state: every cursor value is a point in time in the format of 7.0.6, none of them in the future.
            assert all(time <= NOW.naive() for time in _times(sync.state(name))), name
            # No marketplace is left without a cursor, and there is no cursor of anything else.
            if _is_incremental(stream):
                assert sorted(_cursors(sync.state(name)), key=str) == sorted(self.marketplaces_with_a_cursor(name), key=str), name
        # Every record has the primary key of its stream, and no two records of a stream have the same one.
        for name, stream in _streams(self.connection).items():
            key_fields = [field for (field,) in stream.source_defined_primary_key or []]
            keys = [tuple(record.get(field) for field in key_fields) for record in sync.records(name)]
            assert all(value not in (None, "") for key in keys for value in key), (name, key_fields, keys[:3])
            assert not key_fields or len(set(keys)) == len(keys), (name, key_fields, keys[:6])
        # For each request for data, described by its operation and parameters, the number of times it was sent is the
        # number of streams whose records refer to it. So none is sent in vain or once more than the streams need, no
        # report is left unread, and no stream has its records from a request that only another stream has sent. This
        # is a comparison of numbers: of two requests that are the same, it does not tell which one a record came from,
        # and a stream counts once however many records it has. The requests that look for a report, wait for it and
        # download it are not counted here. The test of the state kept compares every HTTP request, as the fake
        # describes it, and the number of times it is sent with 7.0.6.
        assert sync.requests_without_records() == []
        assert sync.requests_not_sent() == []

    def assert_same(self, sync: Sync, expected: Sync, stream_name: str) -> None:
        """A stream has sent the same requests, emitted the same records and ended with the same state as in another sync."""
        assert sync.requests(stream_name) == expected.requests(stream_name), stream_name
        assert sync.data(stream_name) == expected.data(stream_name), stream_name
        assert sync.state(stream_name) == expected.state(stream_name), stream_name

    def test_given_no_state_when_read_then_every_stream_reads_from_the_start_date(self) -> None:
        """What a stream does without a state is what the other tests compare a stream that has lost its state with."""
        sync = self.first_sync()

        self.assert_every_stream_is_read(sync)
        for name, stream in _streams(self.connection).items():
            if _is_incremental(stream):
                assert set(sync.first_requested_times(name).values()) == {START_DATE.naive()}, name

    def test_given_state_kept_when_read_then_every_stream_continues_from_its_saved_state(self) -> None:
        first_sync = self.first_sync()

        sync = self.sync_with_state_kept()

        self.assert_every_stream_is_read(sync)
        for name in sync.stream_names:
            if name not in _streams_of_7_0_6(self.connection.account_type):
                # A stream this version adds has no state yet, and reads as in a first sync.
                self.assert_same(sync, first_sync, name)
                continue
            # The stream sends the requests of 7.0.6, nothing more and nothing less, for each of its marketplaces. How
            # often a request is sent is compared for the whole connection, here below and in
            # `assert_every_stream_is_read`.
            assert sync.requests(name) == _requests_that_continue(self.connection, name), name
            if not self.continues_from_saved_state(name):
                continue
            # A first sync sends other requests, so the stream has not started over.
            assert sync.requests(name) != first_sync.requests(name), name
            # The state is not reset. It has the cursors it has to have, which `assert_every_stream_is_read` has
            # compared, and each of them has moved on from the saved cursor: no marketplace is left behind.
            for marketplace_id, cursor in _cursors(sync.state(name)).items():
                assert cursor > self.saved_cursor(name), (name, marketplace_id)
            # The state has the format a first sync writes. If the source has the marketplaces the state was saved
            # with, that is the format it was saved in.
            assert _format(sync.state(name)) == _format(first_sync.state(name)), name
            if (self.state_saved_with_marketplaces or ()) == self.connection.additional_marketplaces:
                assert _format(sync.state(name)) == self.saved_format(name), name
        # The connection sends the requests of 7.0.6 and no other: every one of them, also the ones that look for a
        # report, wait for it and download it, as often as 7.0.6 sends it. A stream this version adds has no request
        # of 7.0.6, and reads as in a first sync, see above.
        expected_http_requests = _http_requests_that_continue(self.connection)
        http_requests = {
            request: times
            for request, times in sync.http_requests().items()
            if NON_AMAZON_US not in request and (request != TOKEN_REQUEST or TOKEN_REQUEST in expected_http_requests)
        }
        assert http_requests == expected_http_requests

    def test_given_state_removed_for_streams_with_new_column_when_read_then_only_they_read_again_from_the_start_date(self) -> None:
        first_sync = self.first_sync()
        sync_with_state_kept = self.sync_with_state_kept()

        sync = self.sync_with_state_removed()

        self.assert_every_stream_is_read(sync)
        for name in sync.stream_names:
            if name in self.streams_with_new_column:
                # The stream does what it does without any state, and ends with the state of a first sync.
                assert set(sync.first_requested_times(name).values()) == {START_DATE.naive()}, name
                self.assert_same(sync, first_sync, name)
            else:
                # The other streams do not notice: a stream with a saved state continues from it.
                self.assert_same(sync, sync_with_state_kept, name)
        # The streams share the rate limits of Amazon, of one report a minute for all of them. The sync creates the
        # reports of a first sync for the streams that read again, and no report more than that for any other stream.
        assert len(sync.reports()) == sum(
            len((first_sync if name in self.streams_with_new_column else sync_with_state_kept).reports(name)) for name in sync.stream_names
        )

    def test_given_catalog_saved_by_7_0_6_when_read_then_streams_read_as_with_the_refreshed_catalog_or_the_sync_is_refused(self) -> None:
        """
        Until its schema is refreshed, a connection has the catalog the platform has saved for it: the streams of 7.0.6
        with the cursors and the primary keys 7.0.6 has discovered. The connector reads it as it reads the refreshed
        catalog. The one exception is a source with several marketplaces that deduplicates a stream whose primary key
        includes the marketplace now: its saved key is the key of one marketplace, and the sync is refused before any
        request, see `MarketplacePartitionRouter`.
        """
        streams_of_7_0_6 = [name for name in _streams(self.connection) if name in _streams_of_7_0_6(self.connection.account_type)]
        with_stale_key = [
            name
            for name in streams_of_7_0_6
            if _is_incremental(_streams(self.connection)[name])
            and _streams(self.connection)[name].source_defined_primary_key
            != _catalog_of_7_0_6(self.connection.account_type)[name].source_defined_primary_key
        ]

        sync = self.sync_with_catalog_saved_by_7_0_6()

        if with_stale_key:
            assert len(self.connection.marketplace_ids) > 1
            assert sync.errors and all("has changed" in error and "Refresh source schema" in error for error in sync.errors)
            assert any(name in error for name in with_stale_key for error in sync.errors)
            assert sync.api.http_requests == []
            assert sync.streams_with_output == []
            return
        assert sync.errors == []
        assert sorted(sync.streams_with_output) == sorted(streams_of_7_0_6)
        for name in streams_of_7_0_6:
            self.assert_same(sync, self.sync_with_state_kept(), name)

    @pytest.mark.parametrize("sync_name", ["first_sync", "sync_with_state_kept", "sync_with_state_removed"])
    def test_every_record_names_the_marketplace_it_was_requested_for(self, sync_name: str) -> None:
        sync: Sync = getattr(self, sync_name)()

        for name, stream in _streams(self.connection).items():
            column = _marketplace_column(stream)
            if column is None:
                assert not any(set(MARKETPLACE_COLUMNS) & set(record) for record in sync.records(name)), name
                continue
            marketplaces = set()
            for record in sync.records(name):
                requested_marketplaces = _marketplaces(sync.api.request_of(record))
                # An orders request names every marketplace, and each order, with its items, belongs to one of them.
                expected = record["AmazonOrderId"].split("-")[1] if len(requested_marketplaces) > 1 else requested_marketplaces[0]
                assert record[column] == expected, name
                marketplaces.add(record[column])
            assert marketplaces == set(self.connection.marketplaces_of(name)), name


class _SellerConnection(_ExistingConnection):
    """The tests of a connection that has the order streams of a Seller source."""

    def test_given_orders_and_items_of_several_pages_when_read_then_every_page_is_read(self) -> None:
        """
        Amazon returns the orders of a request, and the items of an order, in pages, and names the next page in each
        answer. The orders of a period are read twice, by the stream of the orders and by the stream of their items,
        which reads them as its parent. Each of the two reads has to request the first page and then every page an
        answer names, and every page of the items of every order has to be requested once.
        """
        order_streams = [name for name in ("Orders", "OrderItems", *NON_AMAZON_STREAMS) if name in _streams(self.connection)]
        assert "Orders" in order_streams and "OrderItems" in order_streams
        connection = dataclasses.replace(self.connection, selected_streams=tuple(order_streams))
        pages = 3
        page_tokens = [None, *(f"page-{page}" for page in range(2, pages + 1))]

        sync = _sync(self._requests_mock, connection, pages=pages)

        assert sync.errors == []
        assert sync.completed_streams == sync.stream_names
        http_requests = [json.loads(request) for request in sync.api.http_requests]
        orders_of_the_connection = []
        for orders_stream, items_stream in (("Orders", "OrderItems"), NON_AMAZON_STREAMS):
            if orders_stream not in order_streams:
                continue
            marketplaces = connection.marketplaces_of(orders_stream)
            pages_requested = Counter(
                request.get("NextToken")
                for request in http_requests
                if request["operation"] == "getOrders" and request["MarketplaceIds"] == ",".join(marketplaces)
            )
            assert pages_requested == {page_token: 2 for page_token in page_tokens}, orders_stream
            # What the fake returns for a sync without state: one order per marketplace on every page.
            orders = sorted(
                f"order-{marketplace_id}-{START_DATE:%Y%m%d%H%M%S}" + (f"-page-{page}" if page > 1 else "")
                for marketplace_id in marketplaces
                for page in range(1, pages + 1)
            )
            assert sorted(record["AmazonOrderId"] for record in sync.records(orders_stream)) == orders, orders_stream
            item_pages_requested = Counter(
                (request["itemsOf"], request.get("NextToken"))
                for request in http_requests
                if request["operation"] == "getOrderItems" and request["itemsOf"] in orders
            )
            assert item_pages_requested == {(order, page_token): 1 for order in orders for page_token in page_tokens}, items_stream
            items = sorted(
                f"item-of-{order}" if page == 1 else f"item-{page}-of-{order}" for order in orders for page in range(1, pages + 1)
            )
            assert sorted(record["OrderItemId"] for record in sync.records(items_stream)) == items, items_stream
            orders_of_the_connection.extend(orders)
        operations = Counter(request["operation"] for request in http_requests)
        assert operations["getOrderItems"] == pages * len(orders_of_the_connection)
        assert sync.requests_without_records() == []
        assert sync.requests_not_sent() == []


class _SellerConnectionWithSeveralMarketplaces(_SellerConnection):
    """The tests of a Seller connection with several marketplaces, whose listings streams have the marketplace in their key."""

    def test_given_listings_report_of_one_marketplace_without_listing_id_when_read_then_only_that_stream_fails(self) -> None:
        """
        With several marketplaces, a listings stream refuses a report that has no `listing-id` column. That fails the
        stream: no row of the report is emitted and the cursor of its marketplace does not move. The marketplace whose
        report has the column is read, and every other stream reads what it reads in a sync without that report.
        """
        refused_stream, refused_marketplace = "GET_MERCHANT_LISTINGS_ALL_DATA", self.connection.marketplace_ids[-1]
        assert len(self.connection.marketplace_ids) > 1 and refused_stream in _streams(self.connection)

        sync = _sync(self._requests_mock, self.connection, reports_with_other_column_names=((refused_stream, refused_marketplace),))

        assert len(sync.errors) >= 1
        assert any(
            f"The report {refused_stream} of the marketplace {refused_marketplace} has no listing-id column" in error
            for error in sync.errors
        )
        assert sorted(sync.completed_streams) == sorted(name for name in sync.stream_names if name != refused_stream)
        assert {record["marketplaceId"] for record in sync.records(refused_stream)} <= set(self.connection.marketplace_ids) - {
            refused_marketplace
        }
        # The cursor of the refused marketplace is where the read of this sync started, and the other one has moved.
        cursors = _cursors(sync.state(refused_stream))
        assert cursors[refused_marketplace] == _cursors(self.first_sync().state(refused_stream))[refused_marketplace] - (NOW - START_DATE)
        assert all(cursor == NOW.naive() for marketplace_id, cursor in cursors.items() if marketplace_id != refused_marketplace)
        for name in sync.stream_names:
            if name != refused_stream:
                self.assert_same(sync, self.first_sync(), name)


class TestSeller(_SellerConnection):
    connection = Connection("Seller")

    # Streams of every kind: order items with the stream of their orders, shipment items without the stream of their
    # shipments, and reports with and without a new column. The order streams share one rate limit, and the reports
    # another.
    SOME_STREAMS = (
        "Orders",
        "OrderItems",
        "ListFinancialEvents",
        "FbaInboundShipmentItems",
        "GET_MERCHANT_LISTINGS_ALL_DATA",
        "GET_SALES_AND_TRAFFIC_REPORT_BY_DATE",
        "GET_SALES_AND_TRAFFIC_REPORT",
        "GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE_V2",
    )

    @pytest.mark.parametrize("how", [STATE_REMOVED_FROM_MESSAGE, STATE_SET_TO_NULL, MESSAGE_REMOVED])
    def test_given_some_streams_selected_when_state_removed_then_they_read_as_in_the_whole_connection(self, how: str) -> None:
        """
        A connection that syncs some of the streams gets the state of all of them, in whichever way the platform hands
        over a stream without state. A stream reads the same whatever streams are synced with it.
        """
        connection = Connection("Seller", selected_streams=self.SOME_STREAMS)
        state = _without_state_of(self.saved_state, self.streams_with_new_column, how)

        sync = _sync(self._requests_mock, connection, state)

        assert sync.errors == []
        assert sync.streams_with_output == sorted(self.SOME_STREAMS)
        for name in self.SOME_STREAMS:
            self.assert_same(sync, self.sync_with_state_removed(), name)

    def test_given_amazon_throttles_every_request_when_state_removed_then_streams_read_the_same(self) -> None:
        """
        The streams that read again from the start date send more requests against the rate limits they share with the
        other streams. Amazon answers the first attempt of every request with HTTP 429 here.
        """
        connection = Connection("Seller", selected_streams=self.SOME_STREAMS)
        state = _without_state_of(self.saved_state, self.streams_with_new_column)

        sync = _sync(self._requests_mock, connection, state, throttled=True)

        assert sync.errors == []
        for name in self.SOME_STREAMS:
            self.assert_same(sync, self.sync_with_state_removed(), name)
        assert sync.api.calls["createReport"] == 2 * len(sync.reports())


class TestVendor(_ExistingConnection):
    connection = Connection("Vendor")


class TestSellerThatAddsMarketplaces(_SellerConnectionWithSeveralMarketplaces):
    """
    Marketplaces are added together with the upgrade: the state is the one 7.0.6 saved for the marketplace of `region`.
    The source also turns on Include Non-Amazon Orders, as the other Seller sources with changed settings do.
    """

    connection = Connection("Seller", additional_marketplaces=("CA",), non_amazon_orders=True)


class TestSellerWithAdditionalMarketplaces(_SellerConnectionWithSeveralMarketplaces):
    """The connection has synced its marketplaces with this version, so its streams have a cursor per marketplace."""

    connection = Connection("Seller", additional_marketplaces=("CA",), non_amazon_orders=True)
    state_saved_with_marketplaces = ("CA",)


class TestSellerThatRemovesMarketplaces(_SellerConnection):
    """The marketplaces are removed again: the streams have a cursor per marketplace, and the source syncs one marketplace."""

    connection = Connection("Seller", non_amazon_orders=True)
    state_saved_with_marketplaces = ("CA",)


class TestVendorThatAddsMarketplaces(_ExistingConnection):
    """
    The streams only a Vendor source has. A Seller source has the other streams of a Vendor source as well, and the
    tests of a Seller source with additional marketplaces read them.
    """

    connection = Connection("Vendor", additional_marketplaces=("CA",), only_streams_of_its_account_type=True)


class TestVendorWithAdditionalMarketplaces(_ExistingConnection):
    connection = Connection("Vendor", additional_marketplaces=("CA",), only_streams_of_its_account_type=True)
    state_saved_with_marketplaces = ("CA",)


class TestVendorThatRemovesMarketplaces(_ExistingConnection):
    connection = Connection("Vendor", only_streams_of_its_account_type=True)
    state_saved_with_marketplaces = ("CA",)


def test_the_streams_these_tests_expect_no_lookup_of_are_the_streams_whose_request_has_report_options() -> None:
    """
    The expectations for a source with several marketplaces name the streams that send no lookup. They are the streams
    whose request has a `reportOptions` entry in the manifest, so a stream that gets one has to be added here, and the
    streams that request the report type of one of them without options, which the requester has to know by name.
    """
    report_types: Dict[str, str] = {}
    with_report_options = []
    for stream in ManifestReferenceResolver().preprocess_manifest(copy.deepcopy(_manifest()))["definitions"]["streams"].values():
        retriever = stream["retriever"]
        if retriever["type"] != "AsyncRetriever":
            continue
        request = retriever["creation_requester"].get("request_body_json") or {}
        parameters = {**stream.get("$parameters", {}), **retriever.get("$parameters", {})}
        report_types[stream["name"]] = InterpolatedString.create(request.get("reportType", stream["name"]), parameters=parameters).eval({})
        if "reportOptions" in request:
            with_report_options.append(stream["name"])
    types_with_report_options = {report_types[name] for name in with_report_options}
    same_type_without_report_options = sorted(
        name for name, report_type in report_types.items() if report_type in types_with_report_options and name not in with_report_options
    )

    assert sorted(with_report_options) == sorted(STREAMS_WITH_REPORT_OPTIONS)
    assert same_type_without_report_options == ["GET_SALES_AND_TRAFFIC_REPORT_BY_DATE"]
    assert {report_types[name] for name in same_type_without_report_options} == set(
        ReportCreationRequester._REPORT_TYPES_ANOTHER_STREAM_REQUESTS_WITH_REPORT_OPTIONS
    )


@pytest.mark.parametrize("non_amazon_orders", [False, True], ids=["as_set_up", "with_non_amazon_orders"])
@pytest.mark.parametrize("additional_marketplaces", [(), ("CA",)], ids=["one_marketplace", "additional_marketplaces"])
@pytest.mark.parametrize("account_type", ["Seller", "Vendor"])
def test_the_state_these_tests_remove_is_the_state_of_the_incremental_streams_with_a_new_column(
    account_type: str, additional_marketplaces: Tuple[str, ...], non_amazon_orders: bool
) -> None:
    """
    Given the platform removes the state of an incremental stream that has got a new column, these are the streams that
    lose their state and the ones that keep it. The test does not ask the platform. It holds the list the other tests
    remove the state by, and the release notes name, to the columns the streams have: a column added to a stream that
    is named here as keeping its state fails it.
    """
    source = Connection(account_type, additional_marketplaces, non_amazon_orders=non_amazon_orders)
    streams = _streams(source)
    streams_of_7_0_6 = _streams_of_7_0_6(account_type)
    with_new_column = _streams_with_new_column(source)

    keep_their_state = [name for name in streams_of_7_0_6 if _is_incremental(streams[name]) and name not in with_new_column]

    # The streams that keep their state have the columns they had in 7.0.6, and every other incremental stream has a new one.
    assert {name: _columns(streams[name]) for name in keep_their_state} == INCREMENTAL_STREAMS_WITHOUT_NEW_COLUMN[account_type]
    assert with_new_column
    # A source has the streams of 7.0.6. Only a Seller source that turns on Include Non-Amazon Orders has two more. They
    # have no state to remove: the connection gets them as new streams, not as streams with a new column.
    has_non_amazon_streams = non_amazon_orders and account_type == "Seller"
    assert sorted(set(streams) - set(streams_of_7_0_6)) == (sorted(NON_AMAZON_STREAMS) if has_non_amazon_streams else [])
    assert sorted(set(streams_of_7_0_6) - set(streams)) == []


def _test_classes(base: type) -> List[type]:
    """The classes that test a connection: the ones that name it."""
    classes = []
    for subclass in base.__subclasses__():
        classes.extend([subclass] if "connection" in vars(subclass) else [])
        classes.extend(_test_classes(subclass))
    return classes


def test_every_stream_is_read_with_one_and_with_several_marketplaces() -> None:
    """The connections of this module cover every stream a source can have, with one marketplace and with several."""
    for additional_marketplaces in ((), ("CA",)):
        streams_of_sources = set(_streams_of_source("Seller", additional_marketplaces, non_amazon_orders=True)) | set(
            _streams_of_source("Vendor", additional_marketplaces)
        )
        connections = [
            test_class.connection
            for test_class in _test_classes(_ExistingConnection)
            if test_class.connection.additional_marketplaces == additional_marketplaces
        ]

        assert {name for connection in connections for name in _streams(connection)} == streams_of_sources
