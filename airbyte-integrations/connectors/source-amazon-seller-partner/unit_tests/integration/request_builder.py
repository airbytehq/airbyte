#
# Copyright (c) 2024 Airbyte, Inc., all rights reserved.
#


from __future__ import annotations

import json
from datetime import datetime
from typing import Any, List, Mapping, Optional, Union

from airbyte_cdk.test.mock_http.request import ANY_QUERY_PARAMS, HttpRequest

from .config import ACCESS_TOKEN, CONFIG_END_DATE, CONFIG_START_DATE, LWA_APP_ID, LWA_CLIENT_SECRET, MARKETPLACE_ID, NOW, REFRESH_TOKEN


class RequestBuilder:
    @classmethod
    def auth_endpoint(cls) -> RequestBuilder:
        request_headers = {"Content-Type": "application/x-www-form-urlencoded"}
        request_body = f"grant_type=refresh_token&client_id={LWA_APP_ID}&client_secret={LWA_CLIENT_SECRET}&refresh_token={REFRESH_TOKEN}"
        return cls("auth/o2/token").with_base_url("https://api.amazon.com").with_headers(request_headers).with_body(request_body)

    @classmethod
    def create_report_endpoint(cls, report_name: str, report_options: Optional[dict] = None) -> RequestBuilder:
        request_body = {
            "reportType": report_name,
            "marketplaceIds": [MARKETPLACE_ID],
            "dataStartTime": "2023-01-01T00:00:00Z",
            "dataEndTime": "2023-01-30T00:00:00Z",
        }
        if report_options is not None:
            request_body["reportOptions"] = report_options
        return cls("reports/2021-06-30/reports").with_body(json.dumps(request_body))

    @classmethod
    def get_reports_endpoint(cls) -> RequestBuilder:
        """GET /reports/2021-06-30/reports — used by ReportCreationRequester to look up existing reports."""
        return cls("reports/2021-06-30/reports")

    @classmethod
    def check_report_status_endpoint(cls, report_id: str) -> RequestBuilder:
        return cls(f"reports/2021-06-30/reports/{report_id}")

    @classmethod
    def get_document_download_url_endpoint(cls, document_id: str) -> RequestBuilder:
        return cls(f"reports/2021-06-30/documents/{document_id}")

    @classmethod
    def download_document_endpoint(cls, url: str) -> RequestBuilder:
        return cls("").with_base_url(url).with_headers(None)

    @classmethod
    def orders_endpoint(
        cls, marketplace_ids: List[str], last_updated_after: str = CONFIG_START_DATE, last_updated_before: str = CONFIG_END_DATE
    ) -> RequestBuilder:
        return cls("orders/v0/orders").with_query_params(
            {
                "MarketplaceIds": ",".join(marketplace_ids),
                "MaxResultsPerPage": "100",
                "LastUpdatedAfter": last_updated_after,
                "LastUpdatedBefore": last_updated_before,
            }
        )

    @classmethod
    def orders_check_endpoint(cls, marketplace_ids: List[str]) -> RequestBuilder:
        # The connection check reads the first window of the 2017-01-25 to 2017-02-25 replication period.
        return cls.orders_endpoint(
            marketplace_ids, last_updated_after="2017-01-25T00:00:00Z", last_updated_before="2017-02-23T23:59:59Z"
        ).without_amz_date()

    @classmethod
    def order_items_endpoint(cls, order_id: str) -> RequestBuilder:
        return cls(f"orders/v0/orders/{order_id}/orderItems").with_query_params({"MaxResultsPerPage": "100"})

    @classmethod
    def vendor_direct_fulfillment_shipping_endpoint(cls) -> RequestBuilder:
        return cls("vendor/directFulfillment/shipping/v1/shippingLabels")

    @classmethod
    def vendor_orders_endpoint(cls) -> RequestBuilder:
        return cls("vendor/orders/v1/purchaseOrders")

    @classmethod
    def vendor_orders_status_endpoint(cls) -> RequestBuilder:
        return cls("vendor/orders/v1/purchaseOrdersStatus")

    @classmethod
    def fba_inbound_shipments_endpoint(cls) -> RequestBuilder:
        return cls("fba/inbound/v0/shipments")

    @classmethod
    def fba_inbound_shipment_items_endpoint(cls, shipment_id: str) -> RequestBuilder:
        return cls(f"fba/inbound/v0/shipments/{shipment_id}/items")

    def __init__(self, resource: str) -> None:
        self._resource = resource
        self._base_url = "https://sellingpartnerapi-na.amazon.com"
        self._headers = {
            "content-type": "application/json",
            "host": self._base_url.replace("https://", ""),
            "user-agent": "python-requests",
            "x-amz-access-token": ACCESS_TOKEN,
            "x-amz-date": NOW.strftime("%Y%m%dT%H%M%SZ"),
        }
        self._query_params = ANY_QUERY_PARAMS
        self._body = None

    def with_base_url(self, base_url: str) -> RequestBuilder:
        self._base_url = base_url
        return self

    def with_headers(self, headers: Optional[Union[str, Mapping[str, str]]]) -> RequestBuilder:
        self._headers = headers
        return self

    def with_query_params(self, query_params: Union[str, Mapping[str, Union[str, List[str]]]]) -> RequestBuilder:
        self._query_params = query_params
        return self

    def with_body(self, body: Union[str, bytes, Mapping[str, Any]]) -> RequestBuilder:
        self._body = body
        return self

    def _url(self) -> str:
        return f"{self._base_url}/{self._resource}" if self._resource else self._base_url

    def with_amz_date(self, instant: datetime) -> RequestBuilder:
        self._headers["x-amz-date"] = instant.strftime("%Y%m%dT%H%M%SZ")
        return self

    def without_amz_date(self) -> RequestBuilder:
        if isinstance(self._headers, dict) and "x-amz-date" in self._headers:
            self._headers = {k: v for k, v in self._headers.items() if k != "x-amz-date"}
        return self

    def build(self) -> HttpRequest:
        return HttpRequest(url=self._url(), query_params=self._query_params, headers=self._headers, body=self._body)
