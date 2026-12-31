#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

"""
A fake of the Selling Partner API that answers every request the connector can send, so that a test can read a whole
connection, with all of its streams, instead of a single stream.

Each record it returns names the request it was returned for, so that a test can tell from the records of a stream
which periods and marketplaces that stream has requested. This is what tells the streams apart: several of them request
the same report type, and a stream that reads the orders or the shipments of another one sends the same requests as
that stream does.
"""

import json
import re
import threading
from contextlib import contextmanager
from datetime import datetime
from typing import Any, Callable, Dict, Iterator, List, Mapping, Tuple
from urllib.parse import parse_qs, urlparse

from airbyte_cdk.sources.declarative.interpolation.interpolated_string import InterpolatedString
from airbyte_cdk.sources.declarative.parsers.manifest_reference_resolver import ManifestReferenceResolver
from airbyte_cdk.test.mock_http import HttpMocker

from .config import ACCESS_TOKEN, TIME_FORMAT
from .utils import mock_auth


AUTH_URL = "https://api.amazon.com/auth/o2/token"
SP_API_URL = "https://sellingpartnerapi-na.amazon.com"
REPORTS_URL = f"{SP_API_URL}/reports/2021-06-30"
# Amazon serves the document of a report from a pre-signed URL of another host.
DOCUMENTS_URL = "https://report-documents.test"

SETTLEMENT_REPORT = "GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE_V2"
# Record field that holds the number of the request a record was returned for, see `FakeSellingPartnerApi.request_of`.
REQUEST_FIELD = "fakeRequest"
# The columns of the seller feedback report are fixed, so its records name their request in the `Order ID` column.
SELLER_FEEDBACK_REQUEST_FIELD = "order_id"
# Amazon writes the dates of the seller feedback report in the format of the marketplace: month first in the US, day
# first elsewhere in North America.
SELLER_FEEDBACK_DATE_FORMATS = {"ATVPDKIKX0DER": "%m/%d/%y"}
SELLER_FEEDBACK_DEFAULT_DATE_FORMAT = "%d/%m/%y"


def report_documents(manifest: Mapping[str, Any]) -> Dict[str, Tuple[str, List[str], List[str]]]:
    """
    How the connector reads the document of each report type: the decoder of the document, for a JSON document the
    fields it takes the records from, and the fields of the document that the primary key of its streams is built from.
    Several streams can request one report type and read different fields of it.
    """
    documents: Dict[str, Tuple[str, List[str], List[str]]] = {}
    for stream in ManifestReferenceResolver().preprocess_manifest(dict(manifest))["definitions"]["streams"].values():
        retriever = stream["retriever"]
        if retriever["type"] != "AsyncRetriever":
            continue
        creation_requester = retriever["creation_requester"]
        # The settlement stream creates no report: it reads the reports Amazon has generated.
        report_type = (creation_requester.get("request_body_json") or {}).get("reportType", stream["name"])
        parameters = {**stream.get("$parameters", {}), **retriever.get("$parameters", {}), **creation_requester.get("$parameters", {})}
        report_type = InterpolatedString.create(report_type, parameters=parameters).eval({})
        decoder = retriever["download_decoder"]["class_name"].split(".")[-1]
        known_decoder, record_fields, key_fields = documents.setdefault(report_type, (decoder, [], []))
        if known_decoder != decoder:
            raise ValueError(f"The streams of the report type {report_type} use different decoders")
        record_fields.extend(field for field in retriever["download_extractor"]["field_path"] if field not in record_fields)
        primary_key = stream.get("primary_key") or []
        key_fields.extend(field for field in ([primary_key] if isinstance(primary_key, str) else primary_key) if field not in key_fields)
    return documents


def _digits(value: str) -> str:
    return re.sub(r"\D", "", value)


class _Refused(Exception):
    """A request Amazon answers with an error."""

    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code


class FakeSellingPartnerApi:
    """
    Serves a whole connection through the integration tests' `HttpMocker`.

    Every period that is requested has data: an orders request returns one order per marketplace, any other request one
    record, and a report is done as soon as it is created. The date a record was last updated is the end of the period
    it was requested for, so a stream that reads a period moves its cursor to the end of that period. Identifiers that
    can end up in a state are derived from the request, so that two syncs that send the same requests end with the same
    state.

    The fake answers a request of any period and with any other parameter. It refuses what it can tell is wrong: a
    request without the access token it has issued, a marketplace the selling partner is not registered in, and a
    report type the connector has no stream for. A request to another host, path or method than the ones registered
    here has no answer at all, which fails the stream that sends it.

    `requests` holds every request that asks for data, in the order received, as the operation and its parameters: the
    request that creates a report, lists the settlement reports, or lists orders, shipments or financial events. A
    record names the one it was returned for. Every row has the fields of the primary key of its stream: an order
    identifier differs from marketplace to marketplace, and a listing or a browse node has the same identifier in every
    marketplace. An item of an order or of a shipment names the request that has last
    returned its order or shipment. The connector reads orders and shipments twice, as a stream and as the parent of
    the stream of their items, in different threads. When the two streams read the same period, these are two
    requests that are the same, so an item can name either of them, and what counts is what the request it names asks
    for, not which one it is.

    `http_requests` describes every request the connector has sent to the API, these and the ones that look for a
    report, wait for it and download it, or read the items of an order or of a shipment, each attempt once. A report is
    described by the request that created it, not by its identifier, which differs from sync to sync. `calls` counts
    the requests per operation.
    """

    def __init__(
        self,
        report_documents: Mapping[str, Tuple[str, List[str], List[str]]],
        marketplace_ids: List[str],
        throttled: bool = False,
        pages: int = 1,
        reports_with_other_column_names: Tuple[Tuple[str, str], ...] = (),
    ) -> None:
        self._report_documents = report_documents
        # The number of pages in which Amazon returns the orders of a request and the items of an order.
        self._pages = pages
        # The report types and marketplaces whose flat file report Amazon returns with other column names.
        self._reports_with_other_column_names = reports_with_other_column_names
        # The marketplaces the selling partner is registered in.
        self._marketplace_ids = marketplace_ids
        # A throttled API answers the first attempt of every request with HTTP 429.
        self._throttled = throttled
        self._attempted: set = set()
        self._lock = threading.Lock()
        # The reports by their identifier: what they were requested for and the number of the request they belong to.
        self._reports: Dict[str, Dict[str, Any]] = {}
        # The number of the request that returned an order or a shipment, by the identifier the fake has given it.
        self._request_numbers: Dict[str, int] = {}
        self.requests: List[Dict[str, Any]] = []
        self.http_requests: List[str] = []
        self.calls: Dict[str, int] = {}
        # Reports that `getReports` lists for the connector to use instead of creating one, as returned by Amazon, and
        # the identifiers of the ones the connector has used.
        self.other_reports: List[Dict[str, Any]] = []
        self.other_reports_read: List[str] = []

    @contextmanager
    def mock(self) -> Iterator[None]:
        """
        Use a fresh mocker for each sync. A test can read several connections, and a refused catalog must make
        no requests at all, including authentication. Count actual token calls alongside the other operations.

        HttpMocker accepts fixed responses. A report ID, its document and the next page of orders depend on the
        incoming request, so register those callbacks on its backing mocker, as for compressed report downloads.
        """
        with HttpMocker() as http_mocker:
            mock_auth(http_mocker)
            callbacks = http_mocker._mocker
            self._register_endpoints(callbacks)
            yield
            for index, request in enumerate(callbacks.request_history):
                if request.url == AUTH_URL:
                    self.http_requests.insert(index, json.dumps({"operation": "token"}))
            assert len(self.http_requests) == len(callbacks.request_history)

    def _register_endpoints(self, callbacks: Any) -> None:
        def path(pattern: str) -> re.Pattern:
            return re.compile(re.escape(SP_API_URL) + pattern + r"(\?.*)?$")

        callbacks.post(f"{REPORTS_URL}/reports", json=self._answer("createReport", self._create_report, status_code=202))
        callbacks.get(f"{REPORTS_URL}/reports", json=self._answer("getReports", self._get_reports))
        callbacks.get(path(r"/reports/2021-06-30/reports/[^/?]+"), json=self._answer("getReport", self._get_report))
        callbacks.get(path(r"/reports/2021-06-30/documents/[^/?]+"), json=self._answer("getReportDocument", self._get_report_document))
        callbacks.get(re.compile(re.escape(DOCUMENTS_URL) + "/"), text=self._download_document)
        callbacks.get(f"{SP_API_URL}/orders/v0/orders", json=self._answer("getOrders", self._get_orders))
        callbacks.get(path(r"/orders/v0/orders/[^/?]+/orderItems"), json=self._answer("getOrderItems", self._get_order_items))
        callbacks.get(
            f"{SP_API_URL}/finances/v0/financialEventGroups",
            json=self._answer("listFinancialEventGroups", self._list_financial_event_groups),
        )
        callbacks.get(f"{SP_API_URL}/finances/v0/financialEvents", json=self._answer("listFinancialEvents", self._list_financial_events))
        callbacks.get(f"{SP_API_URL}/fba/inbound/v0/shipments", json=self._answer("getShipments", self._get_shipments))
        callbacks.get(path(r"/fba/inbound/v0/shipments/[^/?]+/items"), json=self._answer("getShipmentItems", self._get_shipment_items))
        for operation, resource, records_field in (
            ("getPurchaseOrders", "vendor/orders/v1/purchaseOrders", "orders"),
            ("getPurchaseOrdersStatus", "vendor/orders/v1/purchaseOrdersStatus", "ordersStatus"),
            ("getShippingLabels", "vendor/directFulfillment/shipping/v1/shippingLabels", "shippingLabels"),
        ):
            callbacks.get(f"{SP_API_URL}/{resource}", json=self._answer(operation, self._get_vendor_records(operation, records_field)))

    def request_of(self, record: Mapping[str, Any]) -> Mapping[str, Any]:
        """
        The request a record was returned for: the request that created its report, or the request that returned the
        record itself. For a record of an order or of a shipment it is the request that returned the order or the
        shipment, for a record of a settlement report the request that listed the report, and for a record of one of
        `other_reports` the request that read the report.
        """
        return self.requests[self.number_of(record)]

    @staticmethod
    def number_of(record: Mapping[str, Any]) -> int:
        """The position in `requests` of the request a record was returned for."""
        return int(record[REQUEST_FIELD] if REQUEST_FIELD in record else record[SELLER_FEEDBACK_REQUEST_FIELD])

    def _answer(self, operation: str, respond: Callable[[Any], Any], status_code: int = 200) -> Callable[[Any, Any], Any]:
        def answer(request: Any, context: Any) -> Any:
            attempt = (request.method, request.url, request.text)
            with self._lock:
                self.calls[operation] = self.calls.get(operation, 0) + 1
                first_attempt = attempt not in self._attempted
                self._attempted.add(attempt)
            try:
                if self._throttled and first_attempt:
                    context.status_code = 429
                    context.headers["x-amzn-RateLimit-Limit"] = "0.0167"
                    return {"errors": [{"code": "QuotaExceeded", "message": "You exceeded your quota for the requested resource."}]}
                try:
                    if request.headers.get("x-amz-access-token") != ACCESS_TOKEN:
                        raise _Refused(403, "Unauthorized", "Access to requested resource is denied.")
                    body = respond(request)
                except _Refused as refused:
                    context.status_code = refused.status_code
                    return {"errors": [{"code": refused.code, "message": str(refused)}]}
                context.status_code = status_code
                return body
            finally:
                self._log_http_request(operation, request)

        return answer

    def _log_http_request(self, operation: str, request: Any) -> None:
        """Describes a request by what it asks for. It is called once the request is answered, so a report it names is known."""
        if operation == "createReport":
            description = request.json()
        elif operation in ("getReport", "getReportDocument", "downloadDocument"):
            report = self._reports.get(self._path_part(request, -1).removeprefix("document-of-"))
            description = {"reportOf": self.requests[report["number"]]} if report else {"unknownReport": request.url}
        elif operation in ("getOrderItems", "getShipmentItems"):
            description = {"itemsOf": self._path_part(request, -2), **self._query(request)}
        else:
            description = self._query(request)
        with self._lock:
            self.http_requests.append(json.dumps({"operation": operation, **description}, sort_keys=True))

    def _check_marketplaces(self, marketplace_ids: List[str]) -> None:
        not_registered = [marketplace_id for marketplace_id in marketplace_ids if marketplace_id not in self._marketplace_ids]
        if not_registered:
            raise _Refused(400, "InvalidInput", f"The selling partner is not registered in {', '.join(not_registered)}.")

    def _log(self, operation: str, parameters: Mapping[str, Any]) -> int:
        with self._lock:
            self.requests.append({"operation": operation, **parameters})
            return len(self.requests) - 1

    @staticmethod
    def _query(request: Any) -> Dict[str, str]:
        return {name: values[0] for name, values in parse_qs(urlparse(request.url).query).items()}

    @staticmethod
    def _path_part(request: Any, index: int) -> str:
        return urlparse(request.url).path.split("/")[index]

    # Reports API

    def _create_report(self, request: Any) -> Dict[str, Any]:
        report = request.json()
        if report["reportType"] not in self._report_documents:
            raise _Refused(400, "InvalidInput", f"Report type {report['reportType']} is not valid.")
        self._check_marketplaces(report["marketplaceIds"])
        number = self._log("createReport", report)
        self._reports[f"report-{number}"] = {"number": number, **report}
        return {"reportId": f"report-{number}"}

    def _get_reports(self, request: Any) -> Dict[str, Any]:
        query = self._query(request)
        if "createdSince" not in query:
            # The connector looks for a report it can use instead of creating one.
            self._check_marketplaces(query["marketplaceIds"].split(","))
            marketplace_ids = set(query["marketplaceIds"].split(","))
            # Amazon lists a report that names one of the marketplaces, and a report that names none.
            return {
                "reports": [
                    report
                    for report in self.other_reports
                    if report["reportType"] == query["reportTypes"]
                    and ("marketplaceIds" not in report or marketplace_ids & set(report["marketplaceIds"]))
                ]
            }
        # The settlement stream lists the reports Amazon has generated: one for the listed period.
        report_id = f"settlement-{_digits(query['createdSince'])}"
        period = {"dataStartTime": query["createdSince"], "dataEndTime": query["createdUntil"]}
        self._reports[report_id] = {"number": self._log("getReports", query), "reportType": SETTLEMENT_REPORT, **period}
        return {"reports": [{"reportId": report_id, "reportType": SETTLEMENT_REPORT, "processingStatus": "DONE", **period}]}

    def _get_report(self, request: Any) -> Dict[str, Any]:
        report_id = self._path_part(request, -1)
        with self._lock:
            if report_id not in self._reports:
                # One of `other_reports`. It is served like any report, and its records name this request.
                other_report = next(report for report in self.other_reports if report["reportId"] == report_id)
                self.requests.append({"operation": "getReport", "reportId": report_id})
                self._reports[report_id] = {"number": len(self.requests) - 1, **other_report}
                self.other_reports_read.append(report_id)
        report = self._reports[report_id]
        return {
            "reportId": report_id,
            "processingStatus": "DONE",
            "reportDocumentId": f"document-of-{report_id}",
            **{field: report[field] for field in ("reportType", "marketplaceIds", "dataStartTime", "dataEndTime") if field in report},
        }

    def _get_report_document(self, request: Any) -> Dict[str, Any]:
        document_id = self._path_part(request, -1)
        return {"reportDocumentId": document_id, "url": f"{DOCUMENTS_URL}/{document_id.removeprefix('document-of-')}"}

    def _download_document(self, request: Any, context: Any) -> str:
        with self._lock:
            self.calls["downloadDocument"] = self.calls.get("downloadDocument", 0) + 1
        self._log_http_request("downloadDocument", request)
        report = self._reports[self._path_part(request, -1)]
        number = report["number"]
        decoder, record_fields, key_fields = self._report_documents[report["reportType"]]
        marketplace_id = (report.get("marketplaceIds") or ["none"])[0]
        # Some reports are requested without a period.
        end = report.get("dataEndTime")
        last_updated = datetime.strptime(end, TIME_FORMAT) if end else None
        if decoder == "GzipJsonDecoder":
            return json.dumps({field: [{REQUEST_FIELD: number}] for field in record_fields})
        if decoder == "GzipXmlDecoder":
            order = (
                # An order belongs to one marketplace, so its identifier differs from marketplace to marketplace.
                f"<AmazonOrderID>order-{marketplace_id}-{_digits(end)}</AmazonOrderID>"
                f"<LastUpdatedDate>{last_updated:%Y-%m-%dT%H:%M:%S+00:00}</LastUpdatedDate>"
                f"<{REQUEST_FIELD}>{number}</{REQUEST_FIELD}>"
            )
            return f"<AmazonEnvelope><Message><OrderReport>{order}</OrderReport></Message></AmazonEnvelope>"
        if decoder == "GetXmlBrowseTreeDataDecoder":
            nodes = [
                f"<Node><browseNodeId>{node_id}</browseNodeId><{REQUEST_FIELD}>{number}</{REQUEST_FIELD}></Node>"
                for node_id in (1000, 2000)
            ]
            return f"<Result>{''.join(nodes)}</Result>"
        if decoder == "SellerFeedbackReportsGzipCsvDecoder":
            date_format = SELLER_FEEDBACK_DATE_FORMATS.get(marketplace_id, SELLER_FEEDBACK_DEFAULT_DATE_FORMAT)
            return (
                f"Date\tRating\tComments\tYour Response\tOrder ID\tRater Email\n{last_updated.strftime(date_format)}\t5\t\t\t{number}\t\n"
            )
        if decoder == "GzipCsvDecoder":
            # One row with the columns the flat file reports are last updated by: a timestamp, or a date in the ledger reports.
            columns = {REQUEST_FIELD: str(number)}
            # The columns of the primary key. A listing has the same `listing-id` in every marketplace it is offered in,
            # which is why the key of the listings streams includes the marketplace when a source has several.
            columns.update({field: f"{field}-1" for field in key_fields})
            if last_updated:
                columns.update({"last-updated-date": f"{last_updated:%Y-%m-%dT%H:%M:%S+00:00}", "Date": f"{last_updated:%m/%d/%Y}"})
            if (report["reportType"], marketplace_id) in self._reports_with_other_column_names:
                columns = {f"other-name-of-{name}": value for name, value in columns.items()}
            return "\t".join(columns) + "\n" + "\t".join(columns.values()) + "\n"
        raise ValueError(f"The fake has no report document for the decoder {decoder}")

    # Orders API

    def _page(self, query: Mapping[str, str]) -> int:
        return int(query.get("NextToken", "page-1").removeprefix("page-"))

    def _next_page(self, page: int) -> Dict[str, str]:
        return {"NextToken": f"page-{page + 1}"} if page < self._pages else {}

    def _get_orders(self, request: Any) -> Dict[str, Any]:
        query = self._query(request)
        self._check_marketplaces(query["MarketplaceIds"].split(","))
        number = self._log("getOrders", query)
        page = self._page(query)
        orders = []
        for marketplace_id in query["MarketplaceIds"].split(","):
            order_id = f"order-{marketplace_id}-{_digits(query['LastUpdatedAfter'])}" + (f"-page-{page}" if page > 1 else "")
            self._request_numbers[order_id] = number
            orders.append(
                {
                    "AmazonOrderId": order_id,
                    "MarketplaceId": marketplace_id,
                    "LastUpdateDate": query["LastUpdatedBefore"],
                    REQUEST_FIELD: number,
                }
            )
        return {"payload": {"Orders": orders, **self._next_page(page)}}

    def _get_order_items(self, request: Any) -> Dict[str, Any]:
        order_id = self._path_part(request, -2)
        page = self._page(self._query(request))
        order_item = {
            "OrderItemId": f"item-of-{order_id}" if page == 1 else f"item-{page}-of-{order_id}",
            REQUEST_FIELD: self._request_numbers[order_id],
        }
        return {"payload": {"AmazonOrderId": order_id, "OrderItems": [order_item], **self._next_page(page)}}

    # Finances API

    def _list_financial_event_groups(self, request: Any) -> Dict[str, Any]:
        query = self._query(request)
        number = self._log("listFinancialEventGroups", query)
        group = {
            "FinancialEventGroupId": f"group-{_digits(query['FinancialEventGroupStartedAfter'])}",
            "FinancialEventGroupStart": query["FinancialEventGroupStartedBefore"],
            REQUEST_FIELD: number,
        }
        return {"payload": {"FinancialEventGroupList": [group]}}

    def _list_financial_events(self, request: Any) -> Dict[str, Any]:
        number = self._log("listFinancialEvents", self._query(request))
        return {"payload": {"FinancialEvents": {"ShipmentEventList": [], REQUEST_FIELD: number}}}

    # Fulfillment Inbound API

    def _get_shipments(self, request: Any) -> Dict[str, Any]:
        query = self._query(request)
        self._check_marketplaces([query["MarketplaceId"]])
        number = self._log("getShipments", query)
        shipment_id = f"shipment-{query['MarketplaceId']}"
        self._request_numbers[shipment_id] = number
        return {"payload": {"ShipmentData": [{"ShipmentId": shipment_id, REQUEST_FIELD: number}]}}

    def _get_shipment_items(self, request: Any) -> Dict[str, Any]:
        shipment_id = self._path_part(request, -2)
        return {"payload": {"ItemData": [{"SellerSKU": f"sku-of-{shipment_id}", REQUEST_FIELD: self._request_numbers[shipment_id]}]}}

    # Vendor APIs

    def _get_vendor_records(self, operation: str, records_field: str) -> Callable[[Any], Dict[str, Any]]:
        def respond(request: Any) -> Dict[str, Any]:
            query = self._query(request)
            number = self._log(operation, query)
            after = next(value for name, value in query.items() if name.endswith("After"))
            return {"payload": {records_field: [{"purchaseOrderNumber": f"purchase-order-{_digits(after)}", REQUEST_FIELD: number}]}}

        return respond
