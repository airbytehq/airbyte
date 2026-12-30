#
# Copyright (c) 2024 Airbyte, Inc., all rights reserved.
#


import gzip
import json
from enum import Enum
from http import HTTPStatus
from typing import List, Optional

import freezegun
import pendulum
import pytest
import requests_mock

from airbyte_cdk.models import AirbyteStateMessage, FailureType, Level, SyncMode
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.mock_http.matcher import HttpRequestMatcher
from airbyte_cdk.test.state_builder import StateBuilder

from ..conftest import get_source
from .config import CONFIG_END_DATE, CONFIG_START_DATE, MARKETPLACE_ID, NOW, ConfigBuilder
from .request_builder import RequestBuilder
from .response_builder import build_response, response_with_status
from .utils import (
    assert_message_in_log_output,
    assert_only_mocked_requests,
    config,
    find_template,
    get_stream_by_name,
    mock_auth,
    read_output,
)


_DOCUMENT_DOWNLOAD_URL = "https://test.com/download"
_REPORT_ID = "6789087632"
_REPORT_DOCUMENT_ID = "report_document_id"

DEFAULT_EXPECTED_NUMBER_OF_RECORDS = 2  # every test file in resource/http/response contains 2 records
STREAMS = (
    ("GET_FLAT_FILE_ACTIONABLE_ORDER_DATA_SHIPPING", "csv"),
    ("GET_ORDER_REPORT_DATA_SHIPPING", "xml"),
    ("GET_AMAZON_FULFILLED_SHIPMENTS_DATA_GENERAL", "csv"),
    ("GET_FBA_FULFILLMENT_REMOVAL_ORDER_DETAIL_DATA", "csv"),
    ("GET_FBA_FULFILLMENT_REMOVAL_SHIPMENT_DETAIL_DATA", "csv"),
    ("GET_SELLER_FEEDBACK_DATA", "csv"),
    ("GET_FBA_FULFILLMENT_CUSTOMER_SHIPMENT_REPLACEMENT_DATA", "csv"),
    ("GET_LEDGER_DETAIL_VIEW_DATA", "csv"),
    ("GET_AFN_INVENTORY_DATA_BY_COUNTRY", "csv"),
    ("GET_FLAT_FILE_RETURNS_DATA_BY_RETURN_DATE", "csv"),
    ("GET_FBA_FULFILLMENT_CUSTOMER_RETURNS_DATA", "csv"),
    ("GET_AFN_INVENTORY_DATA", "csv"),
    ("GET_MERCHANT_CANCELLED_LISTINGS_DATA", "csv"),
    ("GET_FBA_FULFILLMENT_CUSTOMER_SHIPMENT_PROMOTION_DATA", "csv"),
    ("GET_LEDGER_SUMMARY_VIEW_DATA", "csv"),
    ("GET_FLAT_FILE_ARCHIVED_ORDERS_DATA_BY_ORDER_DATE", "csv"),
    ("GET_FBA_ESTIMATED_FBA_FEES_TXT_DATA", "csv"),
    ("GET_FBA_INVENTORY_PLANNING_DATA", "csv"),
    ("GET_FBA_STORAGE_FEE_CHARGES_DATA", "csv"),
    ("GET_FBA_MYI_UNSUPPRESSED_INVENTORY_DATA", "csv"),
    ("GET_STRANDED_INVENTORY_UI_DATA", "csv"),
    ("GET_FBA_REIMBURSEMENTS_DATA", "csv"),
)


class ReportProcessingStatus(str, Enum):
    CANCELLED = "CANCELLED"
    DONE = "DONE"
    FATAL = "FATAL"
    IN_PROGRESS = "IN_PROGRESS"
    IN_QUEUE = "IN_QUEUE"


def _create_report_request(report_name: str) -> RequestBuilder:
    """
    A POST request needed to start generating a report on Amazon SP platform.
    Performed in ReportsAmazonSPStream._create_report method.
    """
    return RequestBuilder.create_report_endpoint(report_name)


def _check_report_status_request(report_id: str) -> RequestBuilder:
    """
    A GET request needed to check the report generating status.
    Performed in ReportsAmazonSPStream._retrieve_report method.
    """

    return RequestBuilder.check_report_status_endpoint(report_id)


def _get_document_download_url_request(document_id: str) -> RequestBuilder:
    """
    A GET request which returns a URL for the report download.
    """

    return RequestBuilder.get_document_download_url_endpoint(document_id)


def _get_reports_request() -> RequestBuilder:
    """
    A GET request used by ReportCreationRequester to look up existing reports
    before creating a new one.
    """
    return RequestBuilder.get_reports_endpoint()


def _download_document_request(url: str) -> RequestBuilder:
    """
    A GET request which actually downloads the report.
    Performed in ReportsAmazonSPStream.download_and_decompress_report_document method.
    """

    return RequestBuilder.download_document_endpoint(url)


def _create_report_response(report_id: str, status_code: Optional[HTTPStatus] = HTTPStatus.ACCEPTED) -> HttpResponse:
    response_body = {"reportId": report_id}
    return build_response(response_body, status_code=status_code)


def _check_report_status_response(
    report_name: str,
    processing_status: Optional[ReportProcessingStatus] = ReportProcessingStatus.DONE,
    report_document_id: Optional[str] = None,
) -> HttpResponse:
    if processing_status == ReportProcessingStatus.DONE and not report_document_id:
        raise ValueError("report_document_id value should be passed when processing_status is 'DONE'.")

    response_body = {
        "reportType": report_name,
        "processingStatus": processing_status,
        "marketplaceIds": [MARKETPLACE_ID],
        "reportId": _REPORT_ID,
        "dataEndTime": CONFIG_END_DATE,
        "createdTime": CONFIG_START_DATE,
        "dataStartTime": CONFIG_START_DATE,
        "reportDocumentId": report_document_id,
    }
    if processing_status == ReportProcessingStatus.DONE:
        response_body.update(
            {
                "processingEndTime": CONFIG_START_DATE,
                "processingStartTime": CONFIG_START_DATE,
            }
        )

    return build_response(response_body, status_code=HTTPStatus.OK)


def _get_document_download_url_response(
    document_download_url: str, report_document_id: str, compressed: Optional[bool] = False
) -> HttpResponse:
    response_body = {"reportDocumentId": report_document_id, "url": document_download_url}
    if compressed:
        # See https://developer-docs.amazon.com/sp-api/docs/reports-api-v2021-06-30-reference#compressionalgorithm
        response_body["compressionAlgorithm"] = "GZIP"
    return build_response(response_body, status_code=HTTPStatus.OK)


def _get_reports_response(reports: Optional[List[dict]] = None) -> HttpResponse:
    """Response for GET /reports — returns an empty list by default (no existing reports found)."""
    response_body = {"reports": reports or []}
    return build_response(response_body, status_code=HTTPStatus.OK)


def _download_document_response(stream_name: str, data_format: Optional[str] = "csv", compressed: Optional[bool] = False) -> HttpResponse:
    response_body = find_template(stream_name, __file__, data_format)
    if compressed:
        response_body = gzip.compress(response_body.encode("iso-8859-1"))
    return HttpResponse(body=response_body, status_code=HTTPStatus.OK)


@freezegun.freeze_time(NOW.isoformat())
class TestFullRefresh:
    @staticmethod
    def _read(stream_name: str, config_: ConfigBuilder, expecting_exception: bool = False) -> EntrypointOutput:
        return read_output(
            config_builder=config_,
            stream_name=stream_name,
            sync_mode=SyncMode.full_refresh,
            expecting_exception=expecting_exception,
        )

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @HttpMocker()
    def test_given_report_when_read_then_return_records(self, stream_name: str, data_format: str, http_mocker: HttpMocker) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.post(_create_report_request(stream_name).build(), _create_report_response(_REPORT_ID))
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=data_format),
        )

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @HttpMocker()
    def test_given_compressed_report_when_read_then_return_records(
        self, stream_name: str, data_format: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.post(_create_report_request(stream_name).build(), _create_report_response(_REPORT_ID))
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID, compressed=True),
        )

        # a workaround to pass compressed document to the mocked response
        document_request = _download_document_request(_DOCUMENT_DOWNLOAD_URL).build()
        document_response = _download_document_response(stream_name, data_format=data_format, compressed=True)
        document_request_matcher = HttpRequestMatcher(document_request, minimum_number_of_expected_match=1)
        # http_mocker._matchers.append(document_request_matcher)

        http_mocker._mocker.get(
            requests_mock.ANY,
            additional_matcher=http_mocker._matches_wrapper(document_request_matcher),
            response_list=[{"content": document_response.body, "status_code": document_response.status_code}],
        )

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @HttpMocker()
    def test_given_http_status_500_then_200_when_create_report_then_retry_and_return_records(
        self, stream_name: str, data_format: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.post(
            _create_report_request(stream_name).build(),
            [response_with_status(status_code=HTTPStatus.INTERNAL_SERVER_ERROR), _create_report_response(_REPORT_ID)],
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=data_format),
        )

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @HttpMocker()
    def test_given_http_status_500_then_200_when_retrieve_report_then_retry_and_return_records(
        self, stream_name: str, data_format: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.post(_create_report_request(stream_name).build(), _create_report_response(_REPORT_ID))
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            [
                response_with_status(status_code=HTTPStatus.INTERNAL_SERVER_ERROR),
                _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
            ],
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=data_format),
        )

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @HttpMocker()
    def test_given_http_status_500_then_200_when_get_document_url_then_retry_and_return_records(
        self, stream_name: str, data_format: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.post(_create_report_request(stream_name).build(), _create_report_response(_REPORT_ID))
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            [
                response_with_status(status_code=HTTPStatus.INTERNAL_SERVER_ERROR),
                _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
            ],
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=data_format),
        )

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @HttpMocker()
    def test_given_http_status_500_then_200_when_download_document_then_retry_and_return_records(
        self, stream_name: str, data_format: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.post(_create_report_request(stream_name).build(), _create_report_response(_REPORT_ID))
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            [
                response_with_status(status_code=HTTPStatus.INTERNAL_SERVER_ERROR),
                _download_document_response(stream_name, data_format=data_format),
            ],
        )

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @HttpMocker()
    def test_given_report_access_forbidden_when_read_then_no_records_and_error_logged(
        self, stream_name: str, data_format: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)

        # Mock GET /reports (ReportCreationRequester pre-check) returning empty list
        http_mocker.get(_get_reports_request().build(), _get_reports_response())

        http_mocker.post(_create_report_request(stream_name).build(), response_with_status(status_code=HTTPStatus.FORBIDDEN))

        output = self._read(stream_name, config())
        message_on_access_forbidden = "Forbidden. You don't have permission to access this resource."
        assert output.errors[0].trace.error.failure_type == FailureType.config_error
        assert message_on_access_forbidden in output.errors[0].trace.error.message

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @HttpMocker()
    def test_given_report_status_cancelled_when_read_then_stream_skipped_with_no_records(
        self, stream_name: str, data_format: str, http_mocker: HttpMocker
    ) -> None:
        """CANCELLED reports are mapped to SKIPPED status in the CDK — the partition is
        silently dropped (no retries, no record fetching, no error). Per SP-API docs,
        CANCELLED means 'no data to return'."""
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().build(), _get_reports_response())

        http_mocker.post(_create_report_request(stream_name).build(), _create_report_response(_REPORT_ID))
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, processing_status=ReportProcessingStatus.CANCELLED),
        )

        output = self._read(stream_name, config())
        assert len(output.records) == 0
        assert len(output.errors) == 0

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @freezegun.freeze_time(NOW.isoformat(), tick=True)
    @HttpMocker()
    def test_given_report_status_fatal_when_read_then_exception_raised(
        self, stream_name: str, data_format: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)

        # Use without_amz_date() because tick=True advances time, changing x-amz-date header.
        # Provide 3 responses each to cover _DEFAULT_MAX_JOB_RETRY = 3 retry cycles.
        http_mocker.get(
            _get_reports_request().without_amz_date().build(),
            [_get_reports_response()] * 3,
        )
        http_mocker.post(
            _create_report_request(stream_name).without_amz_date().build(),
            [_create_report_response(_REPORT_ID)] * 3,
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).without_amz_date().build(),
            [
                _check_report_status_response(
                    stream_name, processing_status=ReportProcessingStatus.FATAL, report_document_id=_REPORT_DOCUMENT_ID
                )
            ]
            * 3,
        )

        output = self._read(stream_name, config().with_failed_retry_wait_time_in_seconds(1), expecting_exception=True)
        assert output.errors[-1].trace.error.failure_type == FailureType.config_error
        config_end_date = CONFIG_END_DATE
        assert (
            f"At least one job could not be completed for slice {{\\'start_time\\': \\'{CONFIG_START_DATE}\\', \\'end_time\\': \\'{config_end_date}\\'}}"
        ) in output.errors[-1].trace.error.message

    @pytest.mark.parametrize(
        ("stream_name", "date_field", "expected_date_value"),
        (
            ("GET_SELLER_FEEDBACK_DATA", "date", "2023-10-20"),
            ("GET_LEDGER_DETAIL_VIEW_DATA", "Date", "2023-11-21"),
            ("GET_LEDGER_SUMMARY_VIEW_DATA", "Date", "2023-12-22"),
        ),
    )
    @HttpMocker()
    def test_given_report_with_incorrect_date_format_when_read_then_formatted(
        self, stream_name: str, date_field: str, expected_date_value: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)

        http_mocker.post(_create_report_request(stream_name).build(), _create_report_response(_REPORT_ID))
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(_download_document_request(_DOCUMENT_DOWNLOAD_URL).build(), _download_document_response(stream_name))

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS
        assert output.records[0].record.data.get(date_field) == expected_date_value

    @HttpMocker()
    def test_seller_feedback_uk_four_digit_year(self, http_mocker: HttpMocker) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        stream_name = "GET_SELLER_FEEDBACK_DATA"
        marketplace_id = "A1F83G8C2ARO7P"
        config_builder = config()
        config_builder.build()["region"] = "UK"

        def uk_request(request: RequestBuilder):
            request.with_base_url("https://sellingpartnerapi-eu.amazon.com")
            request._headers["host"] = "sellingpartnerapi-eu.amazon.com"
            return request.build()

        request_body = {
            "reportType": stream_name,
            "marketplaceIds": [marketplace_id],
            "dataStartTime": CONFIG_START_DATE,
            "dataEndTime": CONFIG_END_DATE,
        }
        http_mocker.get(uk_request(_get_reports_request()), _get_reports_response())
        http_mocker.post(
            uk_request(_create_report_request(stream_name).with_body(json.dumps(request_body))), _create_report_response(_REPORT_ID)
        )
        http_mocker.get(
            uk_request(_check_report_status_request(_REPORT_ID)),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            uk_request(_get_document_download_url_request(_REPORT_DOCUMENT_ID)),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            HttpResponse(
                body="Date\tRating\tComments\tYour Response\tOrder ID\tRater Email\n16/09/2026\t5\tGreat\t\torder-1\t\n",
                status_code=HTTPStatus.OK,
            ),
        )

        output = self._read(stream_name, config_builder)
        assert len(output.records) == 1
        assert output.records[0].record.data["date"] == "2026-09-16"
        assert output.records[0].record.data["order_id"] == "order-1"

    @pytest.mark.parametrize(
        ("stream_name", "new_columns", "expected_values"),
        (
            (
                "GET_FBA_MYI_UNSUPPRESSED_INVENTORY_DATA",
                (
                    "afn-fulfillable-quantity-local",
                    "afn-fulfillable-quantity-remote",
                    "afn-fc-transfer-quantity",
                    "afn-onhand-buyable-quantity",
                    "store",
                ),
                [["2", "1", "3", "25", "US"], ["0", "4", "0", "12", "US"]],
            ),
            ("GET_LEDGER_DETAIL_VIEW_DATA", ("Store",), [["US"], ["US"]]),
            ("GET_LEDGER_SUMMARY_VIEW_DATA", ("Store",), [["US"], ["US"]]),
        ),
    )
    @HttpMocker()
    def test_given_report_with_new_documented_columns_when_read_then_columns_emitted_and_declared(
        self, stream_name: str, new_columns: tuple, expected_values: list, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().build(), _get_reports_response())
        http_mocker.post(_create_report_request(stream_name).build(), _create_report_response(_REPORT_ID))
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(_download_document_request(_DOCUMENT_DOWNLOAD_URL).build(), _download_document_response(stream_name))

        output = self._read(stream_name, config())
        values = [[record.record.data[column] for column in new_columns] for record in output.records]
        assert values == expected_values

        properties = get_stream_by_name(stream_name, config().build()).get_json_schema()["properties"]
        assert {column: properties.get(column, {}).get("type") for column in new_columns} == dict.fromkeys(new_columns, ["null", "string"])

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @HttpMocker()
    def test_given_http_error_500_on_create_report_when_read_then_no_records_and_error_logged(
        self, stream_name: str, data_format: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)

        # Mock GET /reports (ReportCreationRequester pre-check) returning empty list
        http_mocker.get(_get_reports_request().build(), _get_reports_response())

        http_mocker.post(
            _create_report_request(stream_name).build(),
            response_with_status(status_code=HTTPStatus.INTERNAL_SERVER_ERROR),
        )

        message_on_backoff_exception = "Max retry limit reached after"

        output = self._read(stream_name, config())

        assert list(filter(lambda error: error.trace.error.failure_type == FailureType.config_error, output.errors))
        assert_message_in_log_output(message=message_on_backoff_exception, entrypoint_output=output, log_level=Level.ERROR)

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @HttpMocker()
    def test_given_http_error_not_support_account_id_of_type_vendor_when_read_then_no_records_and_error_logged(
        self, stream_name: str, data_format: str, http_mocker: HttpMocker
    ):
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)

        # Mock GET /reports (ReportCreationRequester pre-check) returning empty list
        http_mocker.get(_get_reports_request().build(), _get_reports_response())

        response_body = {
            "errors": [
                {
                    "code": "InvalidInput",
                    "message": "Report type 301 does not support account ID of type class com.amazon.partner.account.id.VendorGroupId.",
                    "details": "",
                }
            ]
        }
        http_mocker.post(
            _create_report_request(stream_name).build(),
            response_with_status(status_code=HTTPStatus.BAD_REQUEST, body=response_body),
        )

        warning_message = (
            "'POST' request to 'https://sellingpartnerapi-na.amazon.com/reports/2021-06-30/reports' failed with status code '400' and"
            " error message: 'Report type 301 does not support account ID of type class com.amazon.partner.account.id.VendorGroupId.'."
        )

        output = self._read(stream_name, config())

        assert list(filter(lambda error: error.trace.error.failure_type == FailureType.config_error, output.errors))
        assert_message_in_log_output(message=warning_message, entrypoint_output=output, log_level=Level.ERROR)


@freezegun.freeze_time(NOW.isoformat())
class TestIncremental:
    default_cursor_field = "dataEndTime"

    @staticmethod
    def _read(
        stream_name: str,
        config_: ConfigBuilder,
        state: Optional[List[AirbyteStateMessage]] = None,
        expecting_exception: bool = False,
    ) -> EntrypointOutput:
        return read_output(
            config_builder=config_,
            stream_name=stream_name,
            sync_mode=SyncMode.incremental,
            state=state,
            expecting_exception=expecting_exception,
        )

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @HttpMocker()
    def test_given_report_when_read_then_default_cursor_field_added_to_every_record(
        self, stream_name: str, data_format: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)

        http_mocker.post(_create_report_request(stream_name).build(), _create_report_response(_REPORT_ID))
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=data_format),
        )

        output = self._read(stream_name, config())
        assert all([self.default_cursor_field in record.record.data for record in output.records])

    @pytest.mark.parametrize(("stream_name", "data_format"), STREAMS)
    @HttpMocker()
    def test_given_report_when_read_then_state_message_produced_and_state_match_latest_record(
        self, stream_name: str, data_format: str, http_mocker: HttpMocker
    ) -> None:
        """
        This test requires datetime from the records to be higher than the start date of the stream else the cursor value will be the start date
        """
        _config = config()
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)

        http_mocker.post(_create_report_request(stream_name).build(), _create_report_response(_REPORT_ID))
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=data_format),
        )

        output = self._read(stream_name, _config)
        assert (
            len(output.state_messages) == 2
        )  # we have two messages here, one for the slice and once of the "ensure_at_least_one_state_emitted"

        cursor_field = get_stream_by_name(stream_name, _config.build()).cursor_field
        cursor_value_from_latest_record = output.records[-1].record.data.get(cursor_field)

        most_recent_state = output.most_recent_state.stream_state
        # format between record and cursor value can differ hence we rely on pendulum parsing to ignore those discrepancies
        assert pendulum.parse(most_recent_state.__dict__[cursor_field]) == pendulum.parse(cursor_value_from_latest_record)

    @pytest.mark.parametrize(
        "stream_name, cursor_field, state_cursor_value",
        [
            pytest.param("GET_AMAZON_FULFILLED_SHIPMENTS_DATA_GENERAL", "dataEndTime", "2023-01-15T00:00:00Z", id="data_end_time"),
        ],
    )
    @HttpMocker()
    def test_given_hourly_lookback_window_when_incremental_read_then_create_report_uses_adjusted_start_time(
        self, stream_name: str, cursor_field: str, state_cursor_value: str, http_mocker: HttpMocker
    ) -> None:
        initial_state = StateBuilder().with_stream_state(stream_name, {cursor_field: state_cursor_value}).build()
        create_report_request_body = {
            "reportType": stream_name,
            "marketplaceIds": [MARKETPLACE_ID],
            "dataStartTime": "2023-01-14T18:00:00Z",
            "dataEndTime": CONFIG_END_DATE,
        }

        http_mocker.clear_all_matchers()
        http_mocker.get(_get_reports_request().without_amz_date().build(), _get_reports_response())
        mock_auth(http_mocker)
        http_mocker.post(
            _create_report_request(stream_name).with_body(json.dumps(create_report_request_body)).without_amz_date().build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format="csv"),
        )

        output = self._read(
            stream_name,
            config().with_report_stream_lookback_window_in_hours(6),
            state=initial_state,
        )
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize(
        "stream_name, cursor_field, state_cursor_value, create_report_request_body, download_response_stream_name",
        [
            pytest.param(
                "GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH",
                "queryEndDate",
                "2023-01-15T00:00:00Z",
                {
                    "reportType": "GET_SALES_AND_TRAFFIC_REPORT",
                    "dataStartTime": "2023-01-15T00:00:00Z",
                    "dataEndTime": "2023-01-16T00:00:00Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                    "reportOptions": {"dateGranularity": "MONTH", "asinGranularity": "PARENT"},
                },
                "GET_SALES_AND_TRAFFIC_REPORT",
                id="monthly_sales_and_traffic",
            ),
            pytest.param(
                "GET_VENDOR_SALES_REPORT",
                "endDate",
                "2023-01-15T00:00:00Z",
                {
                    "reportType": "GET_VENDOR_SALES_REPORT",
                    # Window is day-aligned from the slice start day (lookback is still not applied here).
                    "dataStartTime": "2023-01-15T00:00:00Z",
                    "dataEndTime": "2023-01-15T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                "GET_VENDOR_SALES_REPORT",
                id="vendor_sales_date_only",
            ),
        ],
    )
    @HttpMocker()
    def test_given_hourly_lookback_window_when_unsupported_report_stream_then_create_report_does_not_apply_lookback(
        self,
        stream_name: str,
        cursor_field: str,
        state_cursor_value: str,
        create_report_request_body: dict,
        download_response_stream_name: str,
        http_mocker: HttpMocker,
    ) -> None:
        initial_state = StateBuilder().with_stream_state(stream_name, {cursor_field: state_cursor_value}).build()

        http_mocker.clear_all_matchers()
        http_mocker.get(_get_reports_request().without_amz_date().build(), _get_reports_response())
        mock_auth(http_mocker)
        http_mocker.post(
            _create_report_request(stream_name).with_body(json.dumps(create_report_request_body)).without_amz_date().build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(download_response_stream_name, data_format="json"),
        )

        config_builder = config().with_report_stream_lookback_window_in_hours(6).with_end_date(pendulum.parse("2023-01-16T00:00:00Z"))
        if "VENDOR" in stream_name:
            config_builder = config_builder.with_account_type("Vendor")
        output = self._read(
            stream_name,
            config_builder,
            state=initial_state,
        )
        assert len(output.records) > 0

    @pytest.mark.parametrize(
        "stream_name, cursor_field, create_report_request_body, download_response_stream_name, account_type",
        [
            pytest.param(
                "GET_SALES_AND_TRAFFIC_REPORT",
                "queryEndDate",
                {
                    "reportType": "GET_SALES_AND_TRAFFIC_REPORT",
                    "dataStartTime": "2023-01-29T00:00:00Z",
                    "dataEndTime": "2023-01-29T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                    "reportOptions": {"asinGranularity": "PARENT"},
                },
                "GET_SALES_AND_TRAFFIC_REPORT",
                "Seller",
                id="sales_and_traffic",
            ),
            pytest.param(
                "GET_SALES_AND_TRAFFIC_REPORT_BY_DATE",
                "queryEndDate",
                {
                    "reportType": "GET_SALES_AND_TRAFFIC_REPORT",
                    "dataStartTime": "2023-01-29T00:00:00Z",
                    "dataEndTime": "2023-01-29T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                "GET_SALES_AND_TRAFFIC_REPORT",
                "Seller",
                id="sales_and_traffic_by_date",
            ),
            pytest.param(
                "GET_VENDOR_SALES_REPORT",
                "endDate",
                {
                    "reportType": "GET_VENDOR_SALES_REPORT",
                    "dataStartTime": "2023-01-29T00:00:00Z",
                    "dataEndTime": "2023-01-29T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                "GET_VENDOR_SALES_REPORT",
                "Vendor",
                id="vendor_sales",
            ),
        ],
    )
    @HttpMocker()
    def test_given_off_midnight_state_when_incremental_read_then_report_window_is_day_aligned(
        self,
        stream_name: str,
        cursor_field: str,
        create_report_request_body: dict,
        download_response_stream_name: str,
        account_type: str,
        http_mocker: HttpMocker,
    ) -> None:
        """Regression test for the off-midnight window drift (oncall #12765).

        When a prior sync ends mid-day, the slice bounds drift off midnight
        (e.g. 2023-01-29T13:27:00Z). The daily report streams must still request a single,
        day-aligned calendar-day window ([<day>T00:00:00Z, <day>T23:59:59Z]) instead of the raw
        drifted slice bounds, otherwise the API rounds the off-midnight window outward to every
        calendar day it spans and sums them, inflating the day's metrics. The emitted cursor value
        must likewise be day-aligned so destination deduplication compares stable per-day values.

        The mocked create-report matcher only matches the day-aligned body, so a drifted window
        would produce zero records and fail the assertions below.
        """
        initial_state = StateBuilder().with_stream_state(stream_name, {cursor_field: "2023-01-29T13:27:00Z"}).build()

        http_mocker.clear_all_matchers()
        http_mocker.get(_get_reports_request().without_amz_date().build(), _get_reports_response())
        mock_auth(http_mocker)
        http_mocker.post(
            _create_report_request(stream_name).with_body(json.dumps(create_report_request_body)).without_amz_date().build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(download_response_stream_name, data_format="json"),
        )

        config_builder = config().with_end_date(pendulum.parse("2023-01-30T13:27:00Z"))
        if account_type == "Vendor":
            config_builder = config_builder.with_account_type("Vendor")

        output = self._read(stream_name, config_builder, state=initial_state)

        assert len(output.records) > 0
        assert all(record.record.data.get(cursor_field) == "2023-01-29T23:59:59Z" for record in output.records)

    @HttpMocker()
    def test_given_cancelled_report_when_incremental_read_then_state_unchanged(self, http_mocker: HttpMocker) -> None:
        """When a CANCELLED report is skipped (via SKIPPED status mapping), verify that:
        1. The initial state before the read is preserved
        2. No records are returned
        3. No errors are raised
        4. The state after the read matches the initial state (no advancement)
        This validates that skipping a CANCELLED report does not corrupt or advance the cursor.
        """
        stream_name = "GET_AMAZON_FULFILLED_SHIPMENTS_DATA_GENERAL"
        cursor_field = self.default_cursor_field
        initial_cursor_value = "2023-01-15T00:00:00Z"

        initial_state = StateBuilder().with_stream_state(stream_name, {cursor_field: initial_cursor_value}).build()

        # Verify initial state is set correctly before the read
        assert len(initial_state) == 1
        assert initial_state[0].stream.stream_state.__dict__[cursor_field] == initial_cursor_value

        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().build(), _get_reports_response())

        # When state is provided, the stream slices from the cursor value to config end date.
        # The POST body must match the state-based slice dates.
        create_body = json.dumps(
            {
                "reportType": stream_name,
                "marketplaceIds": [MARKETPLACE_ID],
                "dataStartTime": initial_cursor_value,
                "dataEndTime": CONFIG_END_DATE,
            }
        )
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_body).build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, processing_status=ReportProcessingStatus.CANCELLED),
        )

        output = self._read(stream_name, config(), state=initial_state)

        # No records should be returned for a CANCELLED (skipped) report
        assert len(output.records) == 0
        # No errors should be raised — SKIPPED is a clean terminal status
        assert len(output.errors) == 0
        # State should be emitted but cursor should not advance past the initial value
        assert output.most_recent_state is not None
        most_recent_state = output.most_recent_state.stream_state
        assert pendulum.parse(most_recent_state.__dict__[cursor_field]) == pendulum.parse(initial_cursor_value)

    @HttpMocker()
    def test_given_done_empty_report_when_incremental_read_then_state_unchanged(self, http_mocker: HttpMocker) -> None:
        """When a DONE report contains no data rows (empty CSV with headers only), verify that:
        1. The initial state before the read is preserved
        2. No records are returned
        3. No errors are raised
        4. The state after the read matches the initial state (no advancement)
        This validates that an empty DONE report does not corrupt or advance the cursor.
        """
        stream_name = "GET_AMAZON_FULFILLED_SHIPMENTS_DATA_GENERAL"
        cursor_field = self.default_cursor_field
        initial_cursor_value = "2023-01-15T00:00:00Z"

        initial_state = StateBuilder().with_stream_state(stream_name, {cursor_field: initial_cursor_value}).build()

        # Verify initial state is set correctly before the read
        assert len(initial_state) == 1
        assert initial_state[0].stream.stream_state.__dict__[cursor_field] == initial_cursor_value

        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().build(), _get_reports_response())

        # When state is provided, the stream slices from the cursor value to config end date.
        create_body = json.dumps(
            {
                "reportType": stream_name,
                "marketplaceIds": [MARKETPLACE_ID],
                "dataStartTime": initial_cursor_value,
                "dataEndTime": CONFIG_END_DATE,
            }
        )
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_body).build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        # Return a CSV with only the header row — no data rows
        empty_csv_headers = (
            "amazon-order-id\tmerchant-order-id\tshipment-id\tshipment-item-id\t"
            "amazon-order-item-id\tmerchant-order-item-id\tpurchase-date\tpayments-date\t"
            "shipment-date\treporting-date\tbuyer-email\tbuyer-name\tbuyer-phone-number\t"
            "sku\tproduct-name\tquantity-shipped\tcurrency\titem-price\titem-tax\t"
            "shipping-price\tshipping-tax\tgift-wrap-price\tgift-wrap-tax\tship-service-level\t"
            "recipient-name\tship-address-1\tship-address-2\tship-address-3\tship-city\t"
            "ship-state\tship-postal-code\tship-country\tship-phone-number\tbill-address-1\t"
            "bill-address-2\tbill-address-3\tbill-city\tbill-state\tbill-postal-code\t"
            "bill-country\titem-promotion-discount\tship-promotion-discount\tcarrier\t"
            "tracking-number\testimated-arrival-date\tfulfillment-center-id\t"
            "fulfillment-channel\tsales-channel\n"
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            HttpResponse(body=empty_csv_headers, status_code=HTTPStatus.OK),
        )

        output = self._read(stream_name, config(), state=initial_state)

        # No records should be returned for an empty report document
        assert len(output.records) == 0
        # No errors should be raised — the report completed normally, just had no data
        assert len(output.errors) == 0
        # State should be emitted but cursor should not advance past the initial value
        assert output.most_recent_state is not None
        most_recent_state = output.most_recent_state.stream_state
        assert pendulum.parse(most_recent_state.__dict__[cursor_field]) == pendulum.parse(initial_cursor_value)


@freezegun.freeze_time(NOW.isoformat())
class TestVendorSalesReportsFullRefresh:
    data_format = "json"
    selling_program = ("RETAIL", "FRESH")

    @staticmethod
    def _read(stream_name: str, config_: ConfigBuilder, expecting_exception: bool = False) -> EntrypointOutput:
        return read_output(
            config_builder=config_.with_account_type("Vendor"),
            stream_name=stream_name,
            sync_mode=SyncMode.full_refresh,
            expecting_exception=expecting_exception,
        )

    @staticmethod
    def _get_stream_name(selling_program: str) -> str:
        return f"GET_VENDOR_FORECASTING_{selling_program}_REPORT"

    @staticmethod
    def _get_report_request_body(selling_program: str) -> str:
        return json.dumps(
            {
                "reportType": "GET_VENDOR_FORECASTING_REPORT",
                "marketplaceIds": [MARKETPLACE_ID],
                "reportOptions": {"sellingProgram": selling_program},
            }
        )

    @pytest.mark.parametrize("selling_program", selling_program)
    @HttpMocker()
    def test_given_report_when_read_then_return_records(self, selling_program: str, http_mocker: HttpMocker) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        stream_name = self._get_stream_name(selling_program)
        create_report_request_body = self._get_report_request_body(selling_program)
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )

        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=self.data_format),
        )

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize("selling_program", selling_program)
    @HttpMocker()
    def test_given_compressed_report_when_read_then_return_records(self, selling_program: str, http_mocker: HttpMocker) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        stream_name = self._get_stream_name(selling_program)
        create_report_request_body = self._get_report_request_body(selling_program)
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID, compressed=True),
        )

        # a workaround to pass compressed document to the mocked response
        document_request = _download_document_request(_DOCUMENT_DOWNLOAD_URL).build()
        document_response = _download_document_response(stream_name, data_format=self.data_format, compressed=True)
        document_request_matcher = HttpRequestMatcher(document_request, minimum_number_of_expected_match=1)
        # http_mocker._matchers.append(document_request_matcher)

        http_mocker._mocker.get(
            requests_mock.ANY,
            additional_matcher=http_mocker._matches_wrapper(document_request_matcher),
            response_list=[{"content": document_response.body, "status_code": document_response.status_code}],
        )

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize("selling_program", selling_program)
    @HttpMocker()
    def test_given_http_status_500_then_200_when_create_report_then_retry_and_return_records(
        self, selling_program: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        stream_name = self._get_stream_name(selling_program)
        create_report_request_body = self._get_report_request_body(selling_program)
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).build(),
            [response_with_status(status_code=HTTPStatus.INTERNAL_SERVER_ERROR), _create_report_response(_REPORT_ID)],
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=self.data_format),
        )

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize("selling_program", selling_program)
    @HttpMocker()
    def test_given_http_status_500_then_200_when_retrieve_report_then_retry_and_return_records(
        self, selling_program: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        stream_name = self._get_stream_name(selling_program)
        create_report_request_body = self._get_report_request_body(selling_program)
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            [
                response_with_status(status_code=HTTPStatus.INTERNAL_SERVER_ERROR),
                _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
            ],
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=self.data_format),
        )

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize("selling_program", selling_program)
    @HttpMocker()
    def test_given_http_status_500_then_200_when_get_document_url_then_retry_and_return_records(
        self, selling_program: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        stream_name = self._get_stream_name(selling_program)
        create_report_request_body = self._get_report_request_body(selling_program)
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            [
                response_with_status(status_code=HTTPStatus.INTERNAL_SERVER_ERROR),
                _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
            ],
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=self.data_format),
        )

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize("selling_program", selling_program)
    @HttpMocker()
    def test_given_http_status_500_then_200_when_download_document_then_retry_and_return_records(
        self, selling_program: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        stream_name = self._get_stream_name(selling_program)
        create_report_request_body = self._get_report_request_body(selling_program)
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            [
                response_with_status(status_code=HTTPStatus.INTERNAL_SERVER_ERROR),
                _download_document_response(stream_name, data_format=self.data_format),
            ],
        )

        output = self._read(stream_name, config())
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize("selling_program", selling_program)
    @HttpMocker()
    def test_given_report_access_forbidden_when_read_then_no_records_and_error_logged(
        self, selling_program: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        stream_name = self._get_stream_name(selling_program)
        create_report_request_body = self._get_report_request_body(selling_program)

        # Mock GET /reports (ReportCreationRequester pre-check) returning empty list
        http_mocker.get(_get_reports_request().build(), _get_reports_response())

        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).build(),
            response_with_status(status_code=HTTPStatus.FORBIDDEN),
        )

        output = self._read(stream_name, config())
        message_on_access_forbidden = "Forbidden. You don't have permission to access this resource."
        assert output.errors[0].trace.error.failure_type == FailureType.config_error
        assert message_on_access_forbidden in output.errors[0].trace.error.message

    @pytest.mark.parametrize("selling_program", selling_program)
    @HttpMocker()
    def test_given_report_status_cancelled_when_read_then_stream_skipped_with_no_records(
        self, selling_program: str, http_mocker: HttpMocker
    ) -> None:
        """CANCELLED reports are mapped to SKIPPED status in the CDK — the partition is
        silently dropped (no retries, no record fetching, no error)."""
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().build(), _get_reports_response())
        stream_name = self._get_stream_name(selling_program)
        create_report_request_body = self._get_report_request_body(selling_program)
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, processing_status=ReportProcessingStatus.CANCELLED),
        )

        output = self._read(stream_name, config())
        assert len(output.records) == 0
        assert len(output.errors) == 0

    @pytest.mark.parametrize("selling_program", selling_program)
    @freezegun.freeze_time(NOW.isoformat(), tick=True)
    @HttpMocker()
    def test_given_report_status_fatal_when_read_then_exception_raised(self, selling_program: str, http_mocker: HttpMocker) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        stream_name = self._get_stream_name(selling_program)
        create_report_request_body = self._get_report_request_body(selling_program)

        # Use without_amz_date() because tick=True advances time, changing x-amz-date header.
        # Provide 3 responses each to cover _DEFAULT_MAX_JOB_RETRY = 3 retry cycles.
        http_mocker.get(
            _get_reports_request().without_amz_date().build(),
            [_get_reports_response()] * 3,
        )
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).without_amz_date().build(),
            [_create_report_response(_REPORT_ID)] * 3,
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).without_amz_date().build(),
            [
                _check_report_status_response(
                    stream_name, processing_status=ReportProcessingStatus.FATAL, report_document_id=_REPORT_DOCUMENT_ID
                )
            ]
            * 3,
        )

        output = self._read(stream_name, config().with_failed_retry_wait_time_in_seconds(1), expecting_exception=True)
        assert output.errors[-1].trace.error.failure_type == FailureType.config_error
        assert "At least one job could not be completed for slice {}" in output.errors[-1].trace.error.message

    @pytest.mark.parametrize("selling_program", selling_program)
    @HttpMocker()
    def test_given_http_error_500_on_create_report_when_read_then_no_records_and_error_logged(
        self, selling_program: str, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        stream_name = self._get_stream_name(selling_program)
        create_report_request_body = self._get_report_request_body(selling_program)

        # Mock GET /reports (ReportCreationRequester pre-check) returning empty list
        http_mocker.get(_get_reports_request().build(), _get_reports_response())

        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).build(),
            response_with_status(status_code=HTTPStatus.INTERNAL_SERVER_ERROR),
        )

        message_on_backoff_exception = "Max retry limit reached after"

        output = self._read(stream_name, config())

        assert list(filter(lambda error: error.trace.error.failure_type == FailureType.config_error, output.errors))
        assert_message_in_log_output(message=message_on_backoff_exception, entrypoint_output=output, log_level=Level.ERROR)


@freezegun.freeze_time(NOW.isoformat())
class TestSalesAndTrafficReportRequestBody:
    """
    Tests validating that GET_SALES_AND_TRAFFIC_REPORT and GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH
    streams include the correct reportOptions (asinGranularity) in the create report POST request body.
    """

    data_format = "json"

    @staticmethod
    def _read(stream_name: str, config_: ConfigBuilder, expecting_exception: bool = False) -> EntrypointOutput:
        return read_output(
            config_builder=config_,
            stream_name=stream_name,
            sync_mode=SyncMode.full_refresh,
            expecting_exception=expecting_exception,
        )

    @staticmethod
    def _get_report_request_body(report_options: dict, data_end_time: str = "2023-01-30T00:00:00Z") -> dict:
        return {
            "reportType": "GET_SALES_AND_TRAFFIC_REPORT",
            "marketplaceIds": [MARKETPLACE_ID],
            "dataStartTime": "2023-01-01T00:00:00Z",
            "dataEndTime": data_end_time,
            "reportOptions": report_options,
        }

    @HttpMocker()
    def test_default_config_sends_asin_granularity_parent(self, http_mocker: HttpMocker) -> None:
        """With default config (no asinGranularity set), reportOptions.asinGranularity = PARENT."""
        stream_name = "GET_SALES_AND_TRAFFIC_REPORT"
        http_mocker.clear_all_matchers()

        create_report_request_body = self._get_report_request_body({"asinGranularity": "PARENT"}, data_end_time="2023-01-01T23:59:59Z")
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).build(),
            _create_report_response(_REPORT_ID),
        )
        mock_auth(http_mocker)
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=self.data_format),
        )

        output = self._read(stream_name, config().with_end_date(pendulum.datetime(2023, 1, 2)))
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @HttpMocker()
    def test_child_granularity_config_sends_asin_granularity_child(self, http_mocker: HttpMocker) -> None:
        """With asinGranularity set to CHILD, reportOptions.asinGranularity = CHILD."""
        stream_name = "GET_SALES_AND_TRAFFIC_REPORT"
        http_mocker.clear_all_matchers()

        create_report_request_body = self._get_report_request_body({"asinGranularity": "CHILD"}, data_end_time="2023-01-01T23:59:59Z")
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).build(),
            _create_report_response(_REPORT_ID),
        )
        mock_auth(http_mocker)
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=self.data_format),
        )

        output = self._read(stream_name, config().with_asin_granularity("CHILD").with_end_date(pendulum.datetime(2023, 1, 2)))
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @HttpMocker()
    def test_by_month_stream_sends_date_granularity_and_asin_granularity(self, http_mocker: HttpMocker) -> None:
        """GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH includes both dateGranularity=MONTH and configured asinGranularity."""
        stream_name = "GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH"
        http_mocker.clear_all_matchers()

        create_report_request_body = self._get_report_request_body({"dateGranularity": "MONTH", "asinGranularity": "SKU"})
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_report_request_body).build(),
            _create_report_response(_REPORT_ID),
        )
        mock_auth(http_mocker)
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response("GET_SALES_AND_TRAFFIC_REPORT", data_format=self.data_format),
        )

        output = self._read(stream_name, config().with_asin_granularity("SKU"))
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS


class TestFatalReportErrorSurfacing:
    """
    A FATAL report means Amazon accepted createReport but could not produce the report, and the
    reason lives in a separate error document. ReportPollingRequester fetches that document so the
    reason reaches the user instead of the CDK's generic retry-exhausted message.
    """

    # A vendor analytics stream, so the FATAL path is exercised on exactly the streams the
    # customer hit. The reads below pin a one-day window so there is a single slice and a single,
    # fixed request body.
    _STREAM_NAME = "GET_VENDOR_SALES_REPORT"
    _SLICE_END_DATE = pendulum.datetime(2023, 1, 2)
    _ERROR_DOCUMENT_ID = "fatal_error_document_id"
    _ERROR_DOCUMENT_URL = "https://test.com/fatal-error-document"

    # Amazon's verbatim wording, captured from a canary prerelease against the affected Vendor
    # connection. Pinned because the marker matching depends on the exact phrasing: note
    # "reportOption" is singular, and the "on GitHub" pointer refers to docs Amazon archived in 2024.
    _AMAZON_REPORT_OPTIONS_REASON = (
        "Error in report request: This report type requires the reportPeriod, distributorView, "
        "sellingProgram reportOption to be specified. Please review the document for this report "
        "type on GitHub, provide a value for this reportOption in your request, and try again."
    )
    _DOC_URL = "https://developer-docs.amazon.com/sp-api/docs/report-type-values-analytics"

    @classmethod
    def _read(cls, stream_name: str, config_: ConfigBuilder) -> EntrypointOutput:
        return read_output(
            config_builder=config_.with_account_type("Vendor").with_end_date(cls._SLICE_END_DATE),
            stream_name=stream_name,
            sync_mode=SyncMode.full_refresh,
            expecting_exception=True,
        )

    def _mock_fatal_flow(
        self,
        http_mocker: HttpMocker,
        error_document_body: Optional[str],
        report_document_id: Optional[str] = _ERROR_DOCUMENT_ID,
        attempts: int = 3,
    ) -> None:
        """
        Mock a report that goes FATAL. tick=True advances time, so without_amz_date() is needed.

        `attempts` is the number of times the CDK is expected to create the report: 3 for
        _DEFAULT_MAX_JOB_RETRY when the failure is retried, and 1 when a config error aborts the
        job loop on the first attempt.
        """
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().without_amz_date().build(), [_get_reports_response()] * attempts)
        create_body = json.dumps(
            {
                "reportType": self._STREAM_NAME,
                "dataStartTime": "2023-01-01T00:00:00Z",
                "dataEndTime": "2023-01-01T23:59:59Z",
                "marketplaceIds": [MARKETPLACE_ID],
            }
        )
        http_mocker.post(
            _create_report_request(self._STREAM_NAME).with_body(create_body).without_amz_date().build(),
            [_create_report_response(_REPORT_ID)] * attempts,
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).without_amz_date().build(),
            [
                _check_report_status_response(
                    self._STREAM_NAME,
                    processing_status=ReportProcessingStatus.FATAL,
                    report_document_id=report_document_id,
                )
            ]
            * attempts,
        )
        if report_document_id is not None:
            http_mocker.get(
                _get_document_download_url_request(report_document_id).without_amz_date().build(),
                [_get_document_download_url_response(self._ERROR_DOCUMENT_URL, report_document_id)] * attempts,
            )
        if error_document_body is not None:
            http_mocker.get(
                _download_document_request(self._ERROR_DOCUMENT_URL).build(),
                [HttpResponse(body=error_document_body, status_code=HTTPStatus.OK)] * attempts,
            )

    @freezegun.freeze_time(NOW.isoformat(), tick=True)
    @HttpMocker()
    def test_given_fatal_report_options_error_when_read_then_config_error_quotes_amazon_once(self, http_mocker: HttpMocker) -> None:
        """Amazon's real wording names the options itself, so the message must not restate them."""
        # attempts=1: a config error is breaking, so the sync aborts without burning retries.
        self._mock_fatal_flow(http_mocker, json.dumps({"errorDetails": self._AMAZON_REPORT_OPTIONS_REASON}), attempts=1)

        output = self._read(self._STREAM_NAME, config().with_failed_retry_wait_time_in_seconds(1))

        # Assert on our own message alone: output.errors also carries the CDK's combined
        # "streams did not sync successfully" error, which re-embeds the same reason.
        error = next(error.trace.error for error in output.errors if error.trace.error.message.startswith("Amazon rejected"))
        message = error.message
        assert self._AMAZON_REPORT_OPTIONS_REASON in message
        # Asserted on our own error: the CDK's trailing summary is config_error regardless.
        assert error.failure_type == FailureType.config_error
        # Point the user at where to set the options, and past Amazon's retired GitHub reference.
        assert "Report Options" in message
        assert self._DOC_URL in message
        assert "archived in 2024" in message
        # Amazon already listed the options, so our own list must not be appended alongside it:
        # each option name appears exactly once, inside Amazon's quote.
        for option in ("reportPeriod", "distributorView", "sellingProgram"):
            assert message.count(option) == 1, f"{option} restated alongside Amazon's own list"
        assert "Amazon documents" not in message

    @freezegun.freeze_time(NOW.isoformat(), tick=True)
    @HttpMocker()
    def test_given_fatal_report_options_error_without_names_when_read_then_documented_options_named(self, http_mocker: HttpMocker) -> None:
        """When Amazon's reason names no options, fall back to the documented list for the report type."""
        amazon_reason = "Error in report request: a required reportOption is missing."
        self._mock_fatal_flow(http_mocker, json.dumps({"errorDetails": amazon_reason}), attempts=1)

        output = self._read(self._STREAM_NAME, config().with_failed_retry_wait_time_in_seconds(1))

        error = next(error.trace.error for error in output.errors if error.trace.error.message.startswith("Amazon rejected"))
        message = error.message
        assert amazon_reason in message
        # Asserted on our own error: the CDK's trailing summary is config_error regardless.
        assert error.failure_type == FailureType.config_error
        assert "Amazon documents reportPeriod, distributorView, sellingProgram as required" in message
        # Amazon said nothing about GitHub here, so the archival note must not appear.
        assert "archived in 2024" not in message
        assert self._DOC_URL in message

    # Amazon's verbatim wordings for FATAL reasons that are not report-options problems.
    @pytest.mark.parametrize(
        "amazon_reason",
        [
            # Captured from the #85294 canary: the trailing day had not been published yet.
            pytest.param("The report data for the requested date range is not yet available", id="not_yet_available"),
            # Captured from the #85294 canary, also in amzn/selling-partner-api-models discussion #3785.
            pytest.param("dataStartTime and dataEndTime must be supplied", id="no_date_window"),
            # amzn/selling-partner-api-models#4701: a weekly report request that went FATAL. Amazon's
            # generic parameter error names no option, so it must not be classified as one.
            pytest.param(
                "A client error occurred. Please double check that your parameters are valid and fulfill the "
                "requirements of the report type.",
                id="generic_client_error",
            ),
        ],
    )
    @freezegun.freeze_time(NOW.isoformat(), tick=True)
    @HttpMocker()
    def test_given_fatal_unrelated_error_when_read_then_reason_logged_and_not_config_error(
        self, amazon_reason: str, http_mocker: HttpMocker
    ) -> None:
        """An unrelated FATAL reason is logged but must not be reported as a report-options problem."""
        # Default attempts=3: the failure is not breaking, so the CDK still retries it.
        self._mock_fatal_flow(http_mocker, json.dumps({"errorDetails": amazon_reason}))

        output = self._read(self._STREAM_NAME, config().with_failed_retry_wait_time_in_seconds(1))

        assert_message_in_log_output(amazon_reason, output, log_level=Level.ERROR)
        # The stream fails through the CDK's retry-exhausted path, typed system_error. The CDK's
        # trailing "streams did not sync successfully" summary is always config_error, so the
        # failure type is asserted on the stream's own error rather than across output.errors.
        retry_exhausted = [
            error
            for error in output.errors
            if error.trace.error.message == "One or more async jobs failed after exhausting all retry attempts."
        ]
        assert retry_exhausted and all(error.trace.error.failure_type == FailureType.system_error for error in retry_exhausted)
        assert not any(error.trace.error.message.startswith("Amazon rejected") for error in output.errors)
        error_messages = " ".join(error.trace.error.message for error in output.errors)
        assert "Add the options under Report Options" not in error_messages

    # Illustrative wordings: Amazon's exact text for these cases has not been captured live. Each
    # mentions an option because its value was rejected, not because it is missing.
    @pytest.mark.parametrize(
        "amazon_reason",
        [
            pytest.param("Invalid reportPeriod WEEK: dataStartTime must fall on a Sunday.", id="misaligned_week"),
            pytest.param("reportPeriod WEEK requires dataStartTime to be a Sunday.", id="misaligned_week_requires"),
            pytest.param("MANUFACTURING is not a valid distributorView for this vendor group.", id="invalid_distributor_view"),
        ],
    )
    @freezegun.freeze_time(NOW.isoformat(), tick=True)
    @HttpMocker()
    def test_given_fatal_invalid_report_option_value_when_read_then_config_error_without_add_advice(
        self, amazon_reason: str, http_mocker: HttpMocker
    ) -> None:
        """An option Amazon rejected was already set, so the user must not be told to add it."""
        # attempts=1: still a config error, so the sync aborts without burning retries.
        self._mock_fatal_flow(http_mocker, json.dumps({"errorDetails": amazon_reason}), attempts=1)

        output = self._read(self._STREAM_NAME, config().with_failed_retry_wait_time_in_seconds(1))

        error = next(error.trace.error for error in output.errors if error.trace.error.message.startswith("Amazon rejected"))
        message = error.message
        assert amazon_reason in message
        # Asserted on our own error: the CDK's trailing summary is config_error regardless.
        assert error.failure_type == FailureType.config_error
        assert "Add the options under Report Options" not in message
        assert "Amazon documents" not in message
        assert f"Check the values set for {self._STREAM_NAME} under Report Options" in message
        assert self._DOC_URL in message

    @freezegun.freeze_time(NOW.isoformat(), tick=True)
    @HttpMocker()
    def test_given_fatal_without_error_document_when_read_then_reported_without_reason(self, http_mocker: HttpMocker) -> None:
        """A FATAL report with no reportDocumentId must not break the existing failure path."""
        self._mock_fatal_flow(http_mocker, error_document_body=None, report_document_id=None)

        output = self._read(self._STREAM_NAME, config().with_failed_retry_wait_time_in_seconds(1))

        assert_message_in_log_output("without an error document explaining why", output, log_level=Level.ERROR)
        assert output.errors

    @freezegun.freeze_time(NOW.isoformat(), tick=True)
    @HttpMocker()
    def test_given_fatal_report_options_error_on_stream_with_hardcoded_options_when_read_then_not_config_error(
        self, http_mocker: HttpMocker
    ) -> None:
        """
        GET_BRAND_ANALYTICS_SEARCH_TERMS_REPORT hardcodes reportOptions (reportPeriod: WEEK), so a
        report-options FATAL there is a connector bug, not a user config problem: the reason is
        logged and the report keeps the retry path, ending in a system_error like any other FATAL.
        """
        stream_name = "GET_BRAND_ANALYTICS_SEARCH_TERMS_REPORT"
        attempts = 3
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().without_amz_date().build(), [_get_reports_response()] * attempts)
        # NOW is 2024-06-01, a Saturday, so the stream's WEEK window resolves to the prior Sun-Sat.
        create_body = json.dumps(
            {
                "reportType": stream_name,
                "marketplaceIds": [MARKETPLACE_ID],
                "dataStartTime": "2024-05-19T00:00:00Z",
                "dataEndTime": "2024-05-25T23:59:59Z",
                "reportOptions": {"reportPeriod": "WEEK"},
            }
        )
        http_mocker.post(
            _create_report_request(stream_name).with_body(create_body).without_amz_date().build(),
            [_create_report_response(_REPORT_ID)] * attempts,
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).without_amz_date().build(),
            [
                _check_report_status_response(
                    stream_name,
                    processing_status=ReportProcessingStatus.FATAL,
                    report_document_id=self._ERROR_DOCUMENT_ID,
                )
            ]
            * attempts,
        )
        http_mocker.get(
            _get_document_download_url_request(self._ERROR_DOCUMENT_ID).without_amz_date().build(),
            [_get_document_download_url_response(self._ERROR_DOCUMENT_URL, self._ERROR_DOCUMENT_ID)] * attempts,
        )
        http_mocker.get(
            _download_document_request(self._ERROR_DOCUMENT_URL).build(),
            [HttpResponse(body=json.dumps({"errorDetails": self._AMAZON_REPORT_OPTIONS_REASON}), status_code=HTTPStatus.OK)] * attempts,
        )

        output = self._read(stream_name, config().with_failed_retry_wait_time_in_seconds(1))

        assert_message_in_log_output(self._AMAZON_REPORT_OPTIONS_REASON, output, log_level=Level.ERROR)
        # Same assertion as the unrelated-reason test: the stream fails through the CDK's
        # retry-exhausted path, typed system_error, not through the report-options config_error.
        retry_exhausted = [
            error
            for error in output.errors
            if error.trace.error.message == "One or more async jobs failed after exhausting all retry attempts."
        ]
        assert retry_exhausted and all(error.trace.error.failure_type == FailureType.system_error for error in retry_exhausted)
        assert not any(error.trace.error.message.startswith("Amazon rejected") for error in output.errors)


@freezegun.freeze_time(NOW.isoformat())
class TestVendorReportOptionsForwarding:
    """
    The four vendor retail analytics streams declare their own request_body_json, which replaces
    rather than merges with the shared creation_requester, so configured Report Options used to be
    validated and then dropped (issue #77617).

    They now forward configured options, and - critically - still send no reportOptions key at all
    when nothing is configured, so the request body for an unconfigured connection is unchanged.
    The connector supplies no defaults of its own for these reports.
    """

    _VENDOR_STREAMS = (
        "GET_VENDOR_SALES_REPORT",
        "GET_VENDOR_INVENTORY_REPORT",
        "GET_VENDOR_TRAFFIC_REPORT",
        "GET_VENDOR_NET_PURE_PRODUCT_MARGIN_REPORT",
    )

    @staticmethod
    def _read(stream_name: str, config_: ConfigBuilder) -> EntrypointOutput:
        return read_output(
            config_builder=config_.with_account_type("Vendor"),
            stream_name=stream_name,
            sync_mode=SyncMode.full_refresh,
        )

    @staticmethod
    def _expected_body(stream_name: str, report_options: Optional[dict]) -> dict:
        # All four streams send the same day-aligned window derived from the slice.
        body = {
            "reportType": stream_name,
            "dataStartTime": "2023-01-01T00:00:00Z",
            "dataEndTime": "2023-01-01T23:59:59Z",
            "marketplaceIds": [MARKETPLACE_ID],
        }
        if report_options is not None:
            body["reportOptions"] = report_options
        return body

    def _mock_report_flow(self, http_mocker: HttpMocker, stream_name: str, body: dict) -> None:
        http_mocker.clear_all_matchers()
        http_mocker.get(_get_reports_request().build(), _get_reports_response())
        mock_auth(http_mocker)
        # The byte-exact body matcher is the assertion: an unexpected or missing reportOptions
        # key means no matcher matches and the read produces no records.
        http_mocker.post(
            _create_report_request(stream_name).with_body(json.dumps(body)).build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format="json"),
        )

    @pytest.mark.parametrize("stream_name", _VENDOR_STREAMS)
    @HttpMocker()
    def test_given_no_report_options_configured_when_read_then_report_options_omitted(
        self, stream_name: str, http_mocker: HttpMocker
    ) -> None:
        """No configured options means no reportOptions key - the connector invents no defaults."""
        self._mock_report_flow(http_mocker, stream_name, self._expected_body(stream_name, None))

        output = self._read(stream_name, config().with_end_date(pendulum.datetime(2023, 1, 2)))
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize("stream_name", _VENDOR_STREAMS)
    @HttpMocker()
    def test_given_report_options_configured_when_read_then_options_sent(self, stream_name: str, http_mocker: HttpMocker) -> None:
        """Configured options are forwarded verbatim, including reportPeriod."""
        configured_options = {
            "reportPeriod": "WEEK",
            "distributorView": "SOURCING",
            "sellingProgram": "FRESH",
        }
        self._mock_report_flow(http_mocker, stream_name, self._expected_body(stream_name, configured_options))

        report_options = [
            {
                "report_name": stream_name,
                "stream_name": stream_name,
                "options_list": [{"option_name": name, "option_value": value} for name, value in configured_options.items()],
            }
        ]
        output = self._read(
            stream_name,
            config().with_report_options_list(report_options).with_end_date(pendulum.datetime(2023, 1, 2)),
        )
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @HttpMocker()
    def test_given_report_options_for_other_stream_when_read_then_options_not_sent(self, http_mocker: HttpMocker) -> None:
        """Options configured for another stream must not leak into this stream's request body."""
        stream_name = "GET_VENDOR_SALES_REPORT"
        self._mock_report_flow(http_mocker, stream_name, self._expected_body(stream_name, None))

        report_options = [
            {
                "report_name": "GET_VENDOR_TRAFFIC_REPORT",
                "stream_name": "GET_VENDOR_TRAFFIC_REPORT",
                "options_list": [{"option_name": "reportPeriod", "option_value": "WEEK"}],
            }
        ]
        output = self._read(
            stream_name,
            config().with_report_options_list(report_options).with_end_date(pendulum.datetime(2023, 1, 2)),
        )
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS


@freezegun.freeze_time(NOW.isoformat())
class TestVendorAnalyticsAvailabilityHoldback:
    """
    Amazon publishes the vendor retail analytics reports "72 hours after the close of the period"
    (https://developer-docs.amazon.com/sp-api/docs/report-type-values-analytics). Requesting a day it
    has not published yet makes the report FATAL with "The report data for the requested date range
    is not yet available", which fails the stream rather than skipping the day, so the cursor holds
    the newest requested day four calendar days back — a slice for day D closes at D 23:59:59 and is
    published 72h after that, so four days is the smallest holdback that is safe at any time of day.

    Every assertion here is a byte-exact create-report matcher: HttpMocker fails an unmatched
    request, so a day requested inside the holdback window fails the test rather than passing
    silently.
    """

    _VENDOR_STREAMS = (
        "GET_VENDOR_SALES_REPORT",
        "GET_VENDOR_TRAFFIC_REPORT",
        "GET_VENDOR_NET_PURE_PRODUCT_MARGIN_REPORT",
    )

    @staticmethod
    def _read(stream_name: str, config_: ConfigBuilder) -> EntrypointOutput:
        return read_output(
            config_builder=config_.with_account_type("Vendor"),
            stream_name=stream_name,
            sync_mode=SyncMode.full_refresh,
        )

    @staticmethod
    def _mock_report_flow(http_mocker: HttpMocker, stream_name: str, days: List[str]) -> None:
        """Mock one full create/poll/download cycle per expected day, keyed by a byte-exact body."""
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().build(), [_get_reports_response()] * len(days))
        for index, day in enumerate(days):
            report_id = f"{_REPORT_ID}_{index}"
            document_id = f"{_REPORT_DOCUMENT_ID}_{index}"
            download_url = f"{_DOCUMENT_DOWNLOAD_URL}/{index}"
            body = {
                "reportType": stream_name,
                "dataStartTime": f"{day}T00:00:00Z",
                "dataEndTime": f"{day}T23:59:59Z",
                "marketplaceIds": [MARKETPLACE_ID],
            }
            http_mocker.post(
                _create_report_request(stream_name).with_body(json.dumps(body)).build(),
                _create_report_response(report_id),
            )
            http_mocker.get(
                _check_report_status_request(report_id).build(),
                _check_report_status_response(stream_name, report_document_id=document_id),
            )
            http_mocker.get(
                _get_document_download_url_request(document_id).build(),
                _get_document_download_url_response(download_url, document_id),
            )
            http_mocker.get(
                _download_document_request(download_url).build(),
                _download_document_response(stream_name, data_format="json"),
            )

    @pytest.mark.parametrize("stream_name", _VENDOR_STREAMS)
    @HttpMocker()
    def test_given_no_end_date_when_read_then_newest_requested_day_is_four_days_back(
        self, stream_name: str, http_mocker: HttpMocker
    ) -> None:
        """
        NOW is 2024-06-01T00:00:00Z, so the cursor's end bound is 2024-05-28T00:00:00Z. The bound is
        exclusive, so the newest day requested is 2024-05-27 — published 2024-05-30T23:59:59Z, well
        inside NOW.

        2024-05-28 onwards is deliberately not mocked: requesting any of those days is the bug this
        guards against.
        """
        self._mock_report_flow(http_mocker, stream_name, days=["2024-05-26", "2024-05-27"])

        output = self._read(stream_name, config().without_end_date().with_start_date(pendulum.datetime(2024, 5, 26)))

        assert len(output.records) == 2 * DEFAULT_EXPECTED_NUMBER_OF_RECORDS
        # Records alone are not enough: an unmocked day fails its own job and leaves the mocked
        # days' records in place, so the error check is what actually pins the requested day set.
        assert not output.errors

    @pytest.mark.parametrize("stream_name", _VENDOR_STREAMS)
    @HttpMocker()
    def test_given_start_date_inside_holdback_window_when_read_then_no_report_requested(
        self, stream_name: str, http_mocker: HttpMocker
    ) -> None:
        """
        A start date newer than the holdback bound yields no slices rather than a failure.

        No endpoint at all is mocked — not even the token refresh — so the read is only clean if it
        makes no HTTP call whatsoever.
        """
        http_mocker.clear_all_matchers()

        output = self._read(stream_name, config().without_end_date().with_start_date(pendulum.datetime(2024, 5, 30)))

        assert output.records == []
        assert not output.errors

    @pytest.mark.parametrize("stream_name", _VENDOR_STREAMS)
    @HttpMocker()
    def test_given_explicit_end_date_when_read_then_holdback_not_applied(self, stream_name: str, http_mocker: HttpMocker) -> None:
        """
        An explicitly configured replication_end_date is honoured as-is, matching the pre-migration
        Python connector where availability_sla_days only ever moved the "now" bound. 2024-05-31 is
        inside the holdback window, so it is only requested because the config asked for it.
        """
        self._mock_report_flow(http_mocker, stream_name, days=["2024-05-31"])

        output = self._read(
            stream_name,
            config().with_start_date(pendulum.datetime(2024, 5, 31)).with_end_date(pendulum.datetime(2024, 6, 1)),
        )

        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS


@freezegun.freeze_time(NOW.isoformat())
class TestVendorJsonReportsFullRefresh:
    """Tests for vendor JSON report streams: Traffic, Net Pure Product Margin, and Real-Time Inventory."""

    data_format = "json"

    @staticmethod
    def _read(stream_name: str, config_: ConfigBuilder, expecting_exception: bool = False) -> EntrypointOutput:
        return read_output(
            config_builder=config_.with_account_type("Vendor"),
            stream_name=stream_name,
            sync_mode=SyncMode.full_refresh,
            expecting_exception=expecting_exception,
        )

    @pytest.mark.parametrize(
        "stream_name, create_report_body",
        [
            pytest.param(
                "GET_VENDOR_TRAFFIC_REPORT",
                {
                    "reportType": "GET_VENDOR_TRAFFIC_REPORT",
                    "dataStartTime": "2023-01-01T00:00:00Z",
                    "dataEndTime": "2023-01-01T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_traffic_report",
            ),
            pytest.param(
                "GET_VENDOR_NET_PURE_PRODUCT_MARGIN_REPORT",
                {
                    "reportType": "GET_VENDOR_NET_PURE_PRODUCT_MARGIN_REPORT",
                    "dataStartTime": "2023-01-01T00:00:00Z",
                    "dataEndTime": "2023-01-01T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_net_pure_product_margin_report",
            ),
            pytest.param(
                "GET_VENDOR_REAL_TIME_INVENTORY_REPORT",
                {
                    "reportType": "GET_VENDOR_REAL_TIME_INVENTORY_REPORT",
                    "dataStartTime": "2023-01-01T00:00:00Z",
                    "dataEndTime": "2023-01-01T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_real_time_inventory_report",
            ),
        ],
    )
    @HttpMocker()
    def test_given_report_when_read_then_return_records(self, stream_name: str, create_report_body: dict, http_mocker: HttpMocker) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().build(), _get_reports_response())
        http_mocker.post(
            _create_report_request(stream_name).with_body(json.dumps(create_report_body)).build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=self.data_format),
        )

        # These streams have P1D incremental sync; each daily slice returns 2 records
        single_day_config = (
            config().with_start_date(pendulum.parse(CONFIG_START_DATE)).with_end_date(pendulum.parse(CONFIG_START_DATE).add(days=1))
        )
        output = self._read(stream_name, single_day_config)
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize(
        "stream_name, create_report_body",
        [
            pytest.param(
                "GET_VENDOR_TRAFFIC_REPORT",
                {
                    "reportType": "GET_VENDOR_TRAFFIC_REPORT",
                    "dataStartTime": "2023-01-01T00:00:00Z",
                    "dataEndTime": "2023-01-01T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_traffic_report",
            ),
            pytest.param(
                "GET_VENDOR_NET_PURE_PRODUCT_MARGIN_REPORT",
                {
                    "reportType": "GET_VENDOR_NET_PURE_PRODUCT_MARGIN_REPORT",
                    "dataStartTime": "2023-01-01T00:00:00Z",
                    "dataEndTime": "2023-01-01T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_net_pure_product_margin_report",
            ),
            pytest.param(
                "GET_VENDOR_REAL_TIME_INVENTORY_REPORT",
                {
                    "reportType": "GET_VENDOR_REAL_TIME_INVENTORY_REPORT",
                    "dataStartTime": "2023-01-01T00:00:00Z",
                    "dataEndTime": "2023-01-01T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_real_time_inventory_report",
            ),
        ],
    )
    @HttpMocker()
    def test_given_report_access_forbidden_when_read_then_config_error(
        self, stream_name: str, create_report_body: dict, http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)

        http_mocker.get(_get_reports_request().build(), _get_reports_response())
        http_mocker.post(
            _create_report_request(stream_name).with_body(json.dumps(create_report_body)).build(),
            response_with_status(status_code=HTTPStatus.FORBIDDEN),
        )

        single_day_config = (
            config().with_start_date(pendulum.parse(CONFIG_START_DATE)).with_end_date(pendulum.parse(CONFIG_START_DATE).add(days=1))
        )
        output = self._read(stream_name, single_day_config)
        message_on_access_forbidden = "Forbidden. You don't have permission to access this resource."
        assert output.errors[0].trace.error.failure_type == FailureType.config_error
        assert message_on_access_forbidden in output.errors[0].trace.error.message


@freezegun.freeze_time(NOW.isoformat())
class TestVendorJsonReportsIncremental:
    """Tests for incremental sync of vendor JSON report streams."""

    data_format = "json"

    @staticmethod
    def _read(stream_name: str, config_: ConfigBuilder, state: Optional[List[AirbyteStateMessage]] = None) -> EntrypointOutput:
        return read_output(
            config_builder=config_.with_account_type("Vendor"),
            stream_name=stream_name,
            sync_mode=SyncMode.incremental,
            state=state,
        )

    @pytest.mark.parametrize(
        "stream_name, cursor_field, create_report_body",
        [
            pytest.param(
                "GET_VENDOR_TRAFFIC_REPORT",
                "endDate",
                {
                    "reportType": "GET_VENDOR_TRAFFIC_REPORT",
                    "dataStartTime": "2023-01-29T00:00:00Z",
                    "dataEndTime": "2023-01-29T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_traffic_report",
            ),
            pytest.param(
                "GET_VENDOR_INVENTORY_REPORT",
                "endDate",
                {
                    "reportType": "GET_VENDOR_INVENTORY_REPORT",
                    "dataStartTime": "2023-01-29T00:00:00Z",
                    "dataEndTime": "2023-01-29T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_inventory_report",
            ),
            pytest.param(
                "GET_VENDOR_NET_PURE_PRODUCT_MARGIN_REPORT",
                "endDate",
                {
                    "reportType": "GET_VENDOR_NET_PURE_PRODUCT_MARGIN_REPORT",
                    "dataStartTime": "2023-01-29T00:00:00Z",
                    "dataEndTime": "2023-01-29T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_net_pure_product_margin_report",
            ),
            pytest.param(
                "GET_VENDOR_REAL_TIME_INVENTORY_REPORT",
                "endTime",
                {
                    "reportType": "GET_VENDOR_REAL_TIME_INVENTORY_REPORT",
                    "dataStartTime": "2023-01-29T00:00:00Z",
                    "dataEndTime": "2023-01-29T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_real_time_inventory_report",
            ),
        ],
    )
    @HttpMocker()
    def test_given_state_when_read_incrementally_then_return_records(
        self, stream_name: str, cursor_field: str, create_report_body: dict, http_mocker: HttpMocker
    ) -> None:
        cursor_value = "2023-01-29T00:00:00Z"
        initial_state = StateBuilder().with_stream_state(stream_name, {cursor_field: cursor_value}).build()

        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().build(), _get_reports_response())
        http_mocker.post(
            _create_report_request(stream_name).with_body(json.dumps(create_report_body)).build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=self.data_format),
        )

        output = self._read(stream_name, config(), state=initial_state)
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @pytest.mark.parametrize(
        "stream_name, cursor_field, create_report_body",
        [
            pytest.param(
                "GET_VENDOR_TRAFFIC_REPORT",
                "endDate",
                {
                    "reportType": "GET_VENDOR_TRAFFIC_REPORT",
                    "dataStartTime": "2023-01-29T00:00:00Z",
                    "dataEndTime": "2023-01-29T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_traffic_report",
            ),
            pytest.param(
                "GET_VENDOR_INVENTORY_REPORT",
                "endDate",
                {
                    "reportType": "GET_VENDOR_INVENTORY_REPORT",
                    "dataStartTime": "2023-01-29T00:00:00Z",
                    "dataEndTime": "2023-01-29T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_inventory_report",
            ),
            pytest.param(
                "GET_VENDOR_NET_PURE_PRODUCT_MARGIN_REPORT",
                "endDate",
                {
                    "reportType": "GET_VENDOR_NET_PURE_PRODUCT_MARGIN_REPORT",
                    "dataStartTime": "2023-01-29T00:00:00Z",
                    "dataEndTime": "2023-01-29T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_net_pure_product_margin_report",
            ),
            pytest.param(
                "GET_VENDOR_REAL_TIME_INVENTORY_REPORT",
                "endTime",
                {
                    "reportType": "GET_VENDOR_REAL_TIME_INVENTORY_REPORT",
                    "dataStartTime": "2023-01-29T00:00:00Z",
                    "dataEndTime": "2023-01-29T23:59:59Z",
                    "marketplaceIds": [MARKETPLACE_ID],
                },
                id="vendor_real_time_inventory_report",
            ),
        ],
    )
    @HttpMocker()
    def test_given_off_midnight_state_when_incremental_read_then_report_window_is_day_aligned(
        self, stream_name: str, cursor_field: str, create_report_body: dict, http_mocker: HttpMocker
    ) -> None:
        """Regression test for the off-midnight window drift (oncall #13097).

        These P1D vendor streams replace the shared creation requester's ``request_body_json``
        wholesale, so before the fix they sent no ``dataStartTime``/``dataEndTime`` at all while
        still labelling every record with the raw, off-midnight slice end. The window must now be a
        single day-aligned calendar day derived from the slice start day, and the emitted cursor
        value must be day-aligned too so destination deduplication compares stable per-day values.

        The mocked create-report matcher only matches the day-aligned body, so a missing or drifted
        window would produce zero records and fail the assertions below.
        """
        initial_state = StateBuilder().with_stream_state(stream_name, {cursor_field: "2023-01-29T13:27:00Z"}).build()

        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().build(), _get_reports_response())
        http_mocker.post(
            _create_report_request(stream_name).with_body(json.dumps(create_report_body)).build(),
            _create_report_response(_REPORT_ID),
        )
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name, data_format=self.data_format),
        )

        output = self._read(stream_name, config().with_end_date(pendulum.parse("2023-01-30T13:27:00Z")), state=initial_state)

        assert not output.errors
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS
        assert all(record.record.data.get(cursor_field) == "2023-01-29T23:59:59Z" for record in output.records)
        # The day-aligned cursor is what stops the drift from recurring: the next slice starts at
        # 2023-01-30T00:00:00Z (cursor_granularity is PT1S), so every later slice is day-aligned too.
        assert output.most_recent_state.stream_state.__dict__[cursor_field] == "2023-01-29T23:59:59Z"


class TestVendorInventoryAvailabilityHoldback:
    """
    GET_VENDOR_INVENTORY_REPORT is published on the same ~72h-after-close schedule as the other
    vendor retail analytics reports, so its cursor ends four days back too: NOW is
    2024-06-01T00:00:00Z, making the exclusive end bound 2024-05-28T00:00:00Z.
    """

    _STREAM_NAME = "GET_VENDOR_INVENTORY_REPORT"

    @staticmethod
    def _read(config_: ConfigBuilder) -> EntrypointOutput:
        return read_output(
            config_builder=config_.with_account_type("Vendor"),
            stream_name="GET_VENDOR_INVENTORY_REPORT",
            sync_mode=SyncMode.incremental,
        )

    @freezegun.freeze_time(NOW.isoformat(), tick=True)
    @HttpMocker()
    def test_given_start_date_inside_holdback_window_when_read_then_no_report_requested(self, http_mocker: HttpMocker) -> None:
        """
        A start date newer than the holdback bound yields no slices rather than a failure.

        No endpoint at all is mocked — not even the token refresh — so the read is only clean if it
        makes no HTTP call whatsoever.
        """
        http_mocker.clear_all_matchers()

        output = self._read(config().without_end_date().with_start_date(pendulum.datetime(2024, 5, 30)))

        assert output.records == []
        assert not output.errors


@freezegun.freeze_time(NOW.isoformat())
class TestReportOptions:
    """Tests that report_options_list config entries are reflected in the POST /reports request body."""

    @staticmethod
    def _read(stream_name: str, config_: ConfigBuilder) -> EntrypointOutput:
        return read_output(
            config_builder=config_,
            stream_name=stream_name,
            sync_mode=SyncMode.full_refresh,
        )

    @staticmethod
    def _mock_report_flow(http_mocker: HttpMocker, stream_name: str, create_report_request: RequestBuilder) -> None:
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.post(create_report_request.build(), _create_report_response(_REPORT_ID))
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            _download_document_response(stream_name),
        )

    @pytest.mark.parametrize("stream_name", ("GET_LEDGER_DETAIL_VIEW_DATA", "GET_LEDGER_SUMMARY_VIEW_DATA"))
    @pytest.mark.parametrize("matching_key", ("stream_name", "report_name"))
    @HttpMocker()
    def test_given_report_options_list_when_read_then_options_included_in_request_body(
        self, matching_key: str, stream_name: str, http_mocker: HttpMocker
    ) -> None:
        """When report_options_list is configured for a ledger stream (matched by either
        stream_name or report_name - the latter covers legacy configs where stream_name is
        a custom alias), the options must appear as reportOptions in the POST /reports body."""
        configured_options = {"option1": "value1", "option2": "value2"}

        self._mock_report_flow(
            http_mocker,
            stream_name,
            RequestBuilder.create_report_endpoint(stream_name, report_options=configured_options),
        )

        # Both keys are required by the spec; only one of them matches the stream under test.
        entry = {"stream_name": "custom_stream_alias", "report_name": "GET_SELLER_FEEDBACK_DATA", matching_key: stream_name}
        entry["options_list"] = [{"option_name": k, "option_value": v} for k, v in configured_options.items()]
        _config = config().with_report_options_list([entry])

        output = self._read(stream_name, _config)
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS

    @HttpMocker()
    def test_given_report_options_for_other_stream_when_read_then_options_not_included_in_request_body(
        self, http_mocker: HttpMocker
    ) -> None:
        """Options configured for a different stream must not leak into the ledger stream's
        POST /reports request body - the reportOptions key must be omitted entirely."""
        stream_name = "GET_LEDGER_DETAIL_VIEW_DATA"

        # _create_report_request builds the body without a reportOptions key; the byte-exact
        # body matcher fails if any options leak in.
        self._mock_report_flow(http_mocker, stream_name, _create_report_request(stream_name))

        _config = config().with_report_options_list(
            [
                {
                    "stream_name": "GET_SELLER_FEEDBACK_DATA",
                    "report_name": "GET_SELLER_FEEDBACK_DATA",
                    "options_list": [{"option_name": "leaked", "option_value": "should_not_appear"}],
                }
            ]
        )

        output = self._read(stream_name, _config)
        assert len(output.records) == DEFAULT_EXPECTED_NUMBER_OF_RECORDS


@freezegun.freeze_time(NOW.isoformat())
class TestAdditionalMarketplaces:
    """
    Every record of a report carries the marketplace the report was requested for. With `additional_marketplaces`, a
    report stream is requested once per marketplace and keeps a cursor per marketplace. Without them the requests and
    the state are the same as before the option existed, and the state survives adding and removing marketplaces.
    """

    stream_name = "GET_AMAZON_FULFILLED_SHIPMENTS_DATA_GENERAL"
    cursor_field = "dataEndTime"
    us_marketplace_id = MARKETPLACE_ID
    ca_marketplace_id = "A2EUQ1WTGCTBG2"
    # A GET_XML_BROWSE_TREE_DATA report with two browse nodes.
    browse_tree_document = (
        "<Result>"
        "<Node><browseNodeId>1000</browseNodeId><browseNodeName>Books</browseNodeName><hasChildren>false</hasChildren></Node>"
        "<Node><browseNodeId>2000</browseNodeId><browseNodeName>Music</browseNodeName><hasChildren>false</hasChildren></Node>"
        "</Result>"
    )

    @staticmethod
    def _read(
        stream_name: str,
        config_: ConfigBuilder,
        sync_mode: SyncMode = SyncMode.incremental,
        state: Optional[List[AirbyteStateMessage]] = None,
    ) -> EntrypointOutput:
        return read_output(config_builder=config_, stream_name=stream_name, sync_mode=sync_mode, state=state)

    def _create_report_request_body(self, marketplace_id: str, data_start_time: str = CONFIG_START_DATE) -> dict:
        return {
            "reportType": self.stream_name,
            "marketplaceIds": [marketplace_id],
            "dataStartTime": data_start_time,
            "dataEndTime": CONFIG_END_DATE,
        }

    @staticmethod
    def _mock_report(
        http_mocker: HttpMocker,
        stream_name: str,
        create_report_request_body: dict,
        data_format: str = "csv",
        report_suffix: str = "",
        processing_status: ReportProcessingStatus = ReportProcessingStatus.DONE,
        document: Optional[str] = None,
        request_time: pendulum.DateTime = NOW,
    ) -> HttpRequest:
        """
        Mocks a report from its creation to its download. The report is identified by the marketplace it is requested for,
        and by `report_suffix` when a test requests more than one report for a marketplace. A report that is not DONE has
        no document to download. `document` is the content of the report, by default the response template of the stream.
        """
        marketplace = create_report_request_body["marketplaceIds"][0].lower() + report_suffix
        report_id = f"report-{marketplace}"
        report_document_id = f"document-{marketplace}"
        document_download_url = f"https://test.com/download/{marketplace}"
        create_request = _create_report_request(stream_name).with_body(create_report_request_body).with_amz_date(request_time).build()
        http_mocker.post(create_request, _create_report_response(report_id))
        if processing_status != ReportProcessingStatus.DONE:
            http_mocker.get(
                _check_report_status_request(report_id).with_amz_date(request_time).build(),
                _check_report_status_response(stream_name, processing_status=processing_status),
            )
            return create_request
        http_mocker.get(
            _check_report_status_request(report_id).with_amz_date(request_time).build(),
            _check_report_status_response(stream_name, report_document_id=report_document_id),
        )
        http_mocker.get(
            _get_document_download_url_request(report_document_id).with_amz_date(request_time).build(),
            _get_document_download_url_response(document_download_url, report_document_id),
        )
        if document is None:
            document_response = _download_document_response(stream_name, data_format=data_format)
        else:
            document_response = HttpResponse(body=document, status_code=HTTPStatus.OK)
        http_mocker.get(_download_document_request(document_download_url).build(), document_response)
        return create_request

    @staticmethod
    def _mock_auth_and_report_lookup(http_mocker: HttpMocker) -> None:
        """
        Mocks the token request and the lookup of existing reports. Call it after every report is mocked.

        The reports are mocked with a dict as request body, and to compare a request with a dict the HTTP mocker parses the
        body of the request as JSON. Mocks are tried from the last one registered, so the form-encoded token request has to
        meet its own mock before it meets the mock of a report.
        """
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().build(), _get_reports_response())

    @staticmethod
    def _records_per_marketplace(output: EntrypointOutput) -> dict:
        records_per_marketplace: dict = {}
        for record in output.records:
            marketplace_id = record.record.data.get("marketplaceId")
            records_per_marketplace[marketplace_id] = records_per_marketplace.get(marketplace_id, 0) + 1
        return records_per_marketplace

    @staticmethod
    def _cursors_per_marketplace(output: EntrypointOutput) -> dict:
        state = output.most_recent_state.stream_state.__dict__
        return {partition_state["partition"]["marketplace_id"]: partition_state["cursor"] for partition_state in state["states"]}

    @HttpMocker()
    def test_given_additional_marketplaces_when_read_then_report_requested_for_each_marketplace(self, http_mocker: HttpMocker) -> None:
        http_mocker.clear_all_matchers()
        # The HTTP mocker fails the test unless every mocked request is sent, so both marketplaces must be requested.
        self._mock_report(http_mocker, self.stream_name, self._create_report_request_body(self.us_marketplace_id))
        self._mock_report(http_mocker, self.stream_name, self._create_report_request_body(self.ca_marketplace_id))
        self._mock_auth_and_report_lookup(http_mocker)

        output = self._read(self.stream_name, config().with_additional_marketplaces(["CA"]))

        assert self._records_per_marketplace(output) == {
            self.us_marketplace_id: DEFAULT_EXPECTED_NUMBER_OF_RECORDS,
            self.ca_marketplace_id: DEFAULT_EXPECTED_NUMBER_OF_RECORDS,
        }
        cursors = self._cursors_per_marketplace(output)
        assert sorted(cursors) == sorted([self.us_marketplace_id, self.ca_marketplace_id])
        for cursor in cursors.values():
            assert pendulum.parse(cursor[self.cursor_field]) == pendulum.parse(CONFIG_END_DATE)

    @pytest.mark.parametrize(
        "additional_marketplaces",
        [
            pytest.param(None, id="option_not_set"),
            pytest.param([], id="no_additional_marketplaces"),
            pytest.param(["US"], id="only_the_region_listed_again"),
        ],
    )
    @HttpMocker()
    def test_given_no_additional_marketplaces_when_read_then_request_and_state_are_unchanged(
        self, additional_marketplaces: Optional[List[str]], http_mocker: HttpMocker
    ) -> None:
        http_mocker.clear_all_matchers()
        self._mock_report(http_mocker, self.stream_name, self._create_report_request_body(self.us_marketplace_id))
        self._mock_auth_and_report_lookup(http_mocker)
        config_builder = config()
        if additional_marketplaces is not None:
            config_builder = config_builder.with_additional_marketplaces(additional_marketplaces)

        output = self._read(self.stream_name, config_builder)

        # The record carries the marketplace with a single marketplace too.
        assert self._records_per_marketplace(output) == {self.us_marketplace_id: DEFAULT_EXPECTED_NUMBER_OF_RECORDS}
        state = output.most_recent_state.stream_state.__dict__
        assert pendulum.parse(state[self.cursor_field]) == pendulum.parse(CONFIG_END_DATE)
        for per_partition_state_key in ("states", "state", "use_global_cursor", "lookback_window"):
            assert per_partition_state_key not in state

    @HttpMocker()
    def test_given_state_of_single_marketplace_when_marketplaces_added_then_every_marketplace_continues_from_it(
        self, http_mocker: HttpMocker
    ) -> None:
        """
        The state a stream had before marketplaces were added is the starting point of every marketplace, so the added
        marketplaces are not read from the start date.
        """
        state_cursor_value = "2023-01-15T00:00:00Z"
        initial_state = StateBuilder().with_stream_state(self.stream_name, {self.cursor_field: state_cursor_value}).build()
        http_mocker.clear_all_matchers()
        for marketplace_id in (self.us_marketplace_id, self.ca_marketplace_id):
            self._mock_report(
                http_mocker, self.stream_name, self._create_report_request_body(marketplace_id, data_start_time=state_cursor_value)
            )
        self._mock_auth_and_report_lookup(http_mocker)

        output = self._read(self.stream_name, config().with_additional_marketplaces(["CA"]), state=initial_state)

        assert self._records_per_marketplace(output) == {
            self.us_marketplace_id: DEFAULT_EXPECTED_NUMBER_OF_RECORDS,
            self.ca_marketplace_id: DEFAULT_EXPECTED_NUMBER_OF_RECORDS,
        }
        assert sorted(self._cursors_per_marketplace(output)) == sorted([self.us_marketplace_id, self.ca_marketplace_id])

    @pytest.mark.parametrize(
        "region, expected_data_start_time",
        [
            pytest.param("US", "2023-01-15T00:00:00Z", id="cursor_of_the_remaining_marketplace"),
            pytest.param("MX", "2023-01-20T00:00:00Z", id="shared_cursor_when_the_marketplace_has_none"),
        ],
    )
    @HttpMocker()
    def test_given_state_of_several_marketplaces_when_marketplaces_removed_then_stream_continues_from_it(
        self, region: str, expected_data_start_time: str, http_mocker: HttpMocker
    ) -> None:
        """
        The state a stream had with several marketplaces is not read again from the start date once the source syncs a
        single marketplace: the stream continues from the cursor of that marketplace and goes back to the plain state.
        """
        marketplace_id = {"US": self.us_marketplace_id, "MX": "A1AM78C64UM0Y8"}[region]
        per_marketplace_state = {
            "use_global_cursor": False,
            "states": [
                {"partition": {"marketplace_id": self.us_marketplace_id}, "cursor": {self.cursor_field: "2023-01-15T00:00:00Z"}},
                {"partition": {"marketplace_id": self.ca_marketplace_id}, "cursor": {self.cursor_field: "2023-01-20T00:00:00Z"}},
            ],
            "state": {self.cursor_field: "2023-01-20T00:00:00Z"},
            "lookback_window": 0,
        }
        initial_state = StateBuilder().with_stream_state(self.stream_name, per_marketplace_state).build()
        http_mocker.clear_all_matchers()
        self._mock_report(
            http_mocker, self.stream_name, self._create_report_request_body(marketplace_id, data_start_time=expected_data_start_time)
        )
        self._mock_auth_and_report_lookup(http_mocker)
        config_builder = config()
        config_builder.build()["region"] = region

        output = self._read(self.stream_name, config_builder, state=initial_state)

        assert self._records_per_marketplace(output) == {marketplace_id: DEFAULT_EXPECTED_NUMBER_OF_RECORDS}
        state = output.most_recent_state.stream_state.__dict__
        assert pendulum.parse(state[self.cursor_field]) == pendulum.parse(CONFIG_END_DATE)
        for per_partition_state_key in ("states", "state", "use_global_cursor", "lookback_window"):
            assert per_partition_state_key not in state

    @HttpMocker()
    def test_given_state_of_several_marketplaces_when_marketplace_added_then_it_starts_from_the_shared_cursor(
        self, http_mocker: HttpMocker
    ) -> None:
        """
        A marketplace added to a stream that already has a cursor per marketplace starts exactly at the cursor the state
        shares between the marketplaces. The marketplaces that were there before continue from their own cursor.

        The state has a `lookback_window`, as every state the CDK saves for such a stream: the number of seconds the
        sync before ran. The CDK starts a marketplace without a cursor that long before the shared cursor, so the first
        report of the added marketplace would reach into the period before it. The state migration prevents that. Only
        the reports that start exactly at these cursors have a response here, so an earlier start fails the read.
        """
        mx_marketplace_id = "A1AM78C64UM0Y8"
        own_cursors = {self.us_marketplace_id: "2023-01-15T00:00:00Z", self.ca_marketplace_id: "2023-01-18T00:00:00Z"}
        shared_cursor = "2023-01-20T00:00:00Z"
        per_marketplace_state = {
            "use_global_cursor": False,
            "states": [
                {"partition": {"marketplace_id": marketplace_id}, "cursor": {self.cursor_field: cursor}}
                for marketplace_id, cursor in own_cursors.items()
            ],
            "state": {self.cursor_field: shared_cursor},
            "lookback_window": 3600,
        }
        initial_state = StateBuilder().with_stream_state(self.stream_name, per_marketplace_state).build()
        http_mocker.clear_all_matchers()
        for marketplace_id, data_start_time in {**own_cursors, mx_marketplace_id: shared_cursor}.items():
            self._mock_report(
                http_mocker, self.stream_name, self._create_report_request_body(marketplace_id, data_start_time=data_start_time)
            )
        self._mock_auth_and_report_lookup(http_mocker)

        output = self._read(self.stream_name, config().with_additional_marketplaces(["CA", "MX"]), state=initial_state)

        assert output.errors == []
        marketplace_ids = [self.us_marketplace_id, self.ca_marketplace_id, mx_marketplace_id]
        assert self._records_per_marketplace(output) == dict.fromkeys(marketplace_ids, DEFAULT_EXPECTED_NUMBER_OF_RECORDS)
        assert sorted(self._cursors_per_marketplace(output)) == sorted(marketplace_ids)

    def test_given_end_date_at_the_shared_cursor_when_marketplace_added_then_nothing_before_it_is_requested_for_it(self) -> None:
        """
        An added marketplace starts at the cursor the marketplaces share, and not before it. With an End Date the other
        marketplaces have reached in an earlier sync, that cursor is the End Date, so no report that covers an earlier
        period is requested for the added marketplace, and the rows from before the cursor are not loaded for it.

        The test looks at the periods the cursor of the stream hands out, not at the requests. What a stream requests
        once it has reached a fixed End Date depends on the version of the CDK, with one marketplace as well: nothing, or
        the empty period from the End Date to the End Date.
        """
        mx_marketplace_id = "A1AM78C64UM0Y8"
        own_cursor = "2023-01-28T00:00:00Z"
        per_marketplace_state = {
            "use_global_cursor": False,
            "states": [
                {"partition": {"marketplace_id": marketplace_id}, "cursor": {self.cursor_field: own_cursor}}
                for marketplace_id in (self.us_marketplace_id, self.ca_marketplace_id)
            ],
            "state": {self.cursor_field: CONFIG_END_DATE},
            "lookback_window": 3600,
        }
        initial_state = StateBuilder().with_stream_state(self.stream_name, per_marketplace_state).build()
        config_ = config().with_additional_marketplaces(["CA", "MX"]).build()
        source = get_source(config_, state=initial_state)
        stream = next(stream for stream in source.streams(source._config) if stream.name == self.stream_name)

        periods: dict = {}
        for stream_slice in stream.cursor.stream_slices():
            period = (stream_slice.cursor_slice["start_time"], stream_slice.cursor_slice["end_time"])
            periods.setdefault(stream_slice.partition["marketplace_id"], []).append(period)

        # The marketplaces that have not reached the End Date continue from their own cursor.
        assert periods[self.us_marketplace_id] == [(own_cursor, CONFIG_END_DATE)]
        assert periods[self.ca_marketplace_id] == [(own_cursor, CONFIG_END_DATE)]
        assert periods.get(mx_marketplace_id, []) in ([], [(CONFIG_END_DATE, CONFIG_END_DATE)])

    def _assert_reports_for_an_added_marketplace(
        self,
        http_mocker: HttpMocker,
        stream_name: str,
        cursor_field: str,
        cursor: str,
        now: str,
        periods: list[tuple[str, str]],
        end_date: Optional[str] = None,
        lookback_hours: Optional[int] = None,
        allow_no_reports: bool = False,
    ) -> None:
        """
        Reads a stream of a US source that has synced CA and now adds MX, on `now`. The marketplaces it has synced, and
        the cursor they share, are at `cursor`, and the state has the `lookback_window` the CDK saves. `lookback_hours`
        is the Report Stream Lookback Window of the source. Only the expected periods for each marketplace have
        responses. Count each create request so a repeated period cannot replace a missing one.
        """
        mx_marketplace_id = "A1AM78C64UM0Y8"
        marketplace_ids = [self.us_marketplace_id, self.ca_marketplace_id, mx_marketplace_id]
        per_marketplace_state = {
            "use_global_cursor": False,
            "states": [
                {"partition": {"marketplace_id": marketplace_id}, "cursor": {cursor_field: cursor}}
                for marketplace_id in (self.us_marketplace_id, self.ca_marketplace_id)
            ],
            "state": {cursor_field: cursor},
            "lookback_window": 3600,
        }
        config_builder = config().with_additional_marketplaces(["CA", "MX"])
        if lookback_hours is not None:
            config_builder.with_report_stream_lookback_window_in_hours(lookback_hours)
        if end_date:
            config_builder.with_end_date(pendulum.parse(end_date))
        else:
            del config_builder.build()["replication_end_date"]

        listings = stream_name == "GET_MERCHANT_LISTINGS_DATA"
        requests = []
        for marketplace_id in marketplace_ids:
            for start, end in periods:
                body = {
                    "reportType": stream_name,
                    "marketplaceIds": [marketplace_id],
                    "dataStartTime": start,
                    "dataEndTime": end,
                    "reportOptions": {"preferredReportDocumentLocale": "en_US"} if listings else {"asinGranularity": "PARENT"},
                }
                requests.append(
                    self._mock_report(
                        http_mocker,
                        stream_name,
                        body,
                        report_suffix=f"-{start[:10]}",
                        request_time=pendulum.parse(now),
                        document=self.listings_document if listings else None,
                        data_format="csv" if listings else "json",
                    )
                )
        mock_auth(http_mocker)
        with freezegun.freeze_time(now), assert_only_mocked_requests(http_mocker):
            output = self._read(
                stream_name, config_builder, state=StateBuilder().with_stream_state(stream_name, per_marketplace_state).build()
            )

        assert output.errors == []
        # At a fixed end date the CDK either skips all three marketplaces or reads the same day for all three.
        calls = 0 if allow_no_reports and not output.records else 1
        for request in requests:
            http_mocker.assert_number_of_calls(request, calls)

    @HttpMocker()
    def test_given_no_lookback_setting_when_marketplace_added_then_it_is_requested_with_the_lookback_of_the_stream(
        self, http_mocker: HttpMocker
    ) -> None:
        """
        An added marketplace starts at the cursor the marketplaces share, and from there it is requested as the others
        are, with the lookback of the stream. GET_MERCHANT_LISTINGS_DATA looks back 24 hours when Report Stream Lookback
        Window is not set, so the first report of the added marketplace starts a day before the shared cursor. The
        `lookback_window` of the state, the seconds the sync before ran, adds nothing to that.
        """
        self._assert_reports_for_an_added_marketplace(
            http_mocker,
            "GET_MERCHANT_LISTINGS_DATA",
            "dataEndTime",
            cursor="2024-06-21T00:00:00Z",
            now="2024-06-21T00:00:00Z",
            periods=[("2024-06-20T00:00:00Z", "2024-06-21T00:00:00Z")],
        )

    def test_given_daily_report_at_the_end_date_when_marketplace_added_then_at_most_the_day_of_the_shared_cursor_is_requested(self) -> None:
        """
        A daily report stream requests whole days. With the marketplaces at a fixed End Date, the added marketplace is
        requested as they are: not at all, or for the day of the shared cursor, which depends on the version of the
        CDK, with one marketplace as well. No earlier day is requested for it.
        """
        end_date = "2024-06-15T23:59:59Z"
        # A context manager allows zero calls. The decorator requires every mock to be used.
        with HttpMocker() as http_mocker:
            self._assert_reports_for_an_added_marketplace(
                http_mocker,
                "GET_SALES_AND_TRAFFIC_REPORT",
                "queryEndDate",
                cursor=end_date,
                now="2024-06-25T00:00:00Z",
                end_date=end_date,
                periods=[("2024-06-15T00:00:00Z", end_date)],
                allow_no_reports=True,
            )

    @HttpMocker()
    def test_given_lookback_setting_and_daily_report_at_the_end_date_when_marketplace_added_then_the_days_of_the_lookback_are_requested(
        self, http_mocker: HttpMocker
    ) -> None:
        """
        The Report Stream Lookback Window of the source applies to an added marketplace as to the others, also at a
        fixed End Date. With 48 hours, the two days before the day of the shared cursor are requested for it, as for the
        marketplaces that have reached that cursor before. No day before the lookback is requested: the
        `lookback_window` of the state adds nothing to it.
        """
        end_date = "2024-06-15T23:59:59Z"
        self._assert_reports_for_an_added_marketplace(
            http_mocker,
            "GET_SALES_AND_TRAFFIC_REPORT",
            "queryEndDate",
            cursor=end_date,
            now="2024-06-25T00:00:00Z",
            end_date=end_date,
            lookback_hours=48,
            periods=[
                ("2024-06-13T00:00:00Z", "2024-06-13T23:59:59Z"),
                ("2024-06-14T00:00:00Z", "2024-06-14T23:59:59Z"),
            ],
        )

    @HttpMocker()
    def test_given_state_of_first_sync_when_read_again_then_every_marketplace_continues_from_its_cursor(
        self, http_mocker: HttpMocker
    ) -> None:
        """The state a sync with several marketplaces emits is read by the next sync, so no marketplace starts over."""
        second_sync_end_date = "2023-02-15T00:00:00Z"
        marketplace_ids = (self.us_marketplace_id, self.ca_marketplace_id)
        http_mocker.clear_all_matchers()
        for marketplace_id in marketplace_ids:
            self._mock_report(http_mocker, self.stream_name, self._create_report_request_body(marketplace_id))
            second_sync_request_body = {
                **self._create_report_request_body(marketplace_id, data_start_time=CONFIG_END_DATE),
                "dataEndTime": second_sync_end_date,
            }
            self._mock_report(http_mocker, self.stream_name, second_sync_request_body, report_suffix="-second-sync")
        self._mock_auth_and_report_lookup(http_mocker)

        with assert_only_mocked_requests(http_mocker):
            first_sync = self._read(self.stream_name, config().with_additional_marketplaces(["CA"]))
            state_of_first_sync = (
                StateBuilder().with_stream_state(self.stream_name, first_sync.most_recent_state.stream_state.__dict__).build()
            )
            second_sync = self._read(
                self.stream_name,
                config().with_end_date(pendulum.parse(second_sync_end_date)).with_additional_marketplaces(["CA"]),
                state=state_of_first_sync,
            )

        assert self._records_per_marketplace(second_sync) == dict.fromkeys(marketplace_ids, DEFAULT_EXPECTED_NUMBER_OF_RECORDS)
        cursors = self._cursors_per_marketplace(second_sync)
        assert sorted(cursors) == sorted(marketplace_ids)
        for cursor in cursors.values():
            assert pendulum.parse(cursor[self.cursor_field]) == pendulum.parse(second_sync_end_date)

    @freezegun.freeze_time(NOW.isoformat(), tick=True)
    @HttpMocker()
    def test_given_report_of_one_marketplace_is_fatal_when_read_then_the_other_marketplace_is_synced(self, http_mocker: HttpMocker) -> None:
        """
        A report Amazon could not produce fails its own marketplace only. The other marketplace is read and keeps its
        progress, and the cursor of the failed marketplace does not move, so the next sync requests the same period again.
        """
        attempts = 3  # the CDK creates a failed report again until it reaches _DEFAULT_MAX_JOB_RETRY
        us_document_url = "https://test.com/download/us"
        http_mocker.clear_all_matchers()
        # tick=True moves the clock during the read, so the requests are mocked without the x-amz-date header.
        http_mocker.post(
            _create_report_request(self.stream_name)
            .with_body(self._create_report_request_body(self.us_marketplace_id))
            .without_amz_date()
            .build(),
            _create_report_response("report-us"),
        )
        http_mocker.get(
            _check_report_status_request("report-us").without_amz_date().build(),
            _check_report_status_response(self.stream_name, report_document_id="document-us"),
        )
        http_mocker.get(
            _get_document_download_url_request("document-us").without_amz_date().build(),
            _get_document_download_url_response(us_document_url, "document-us"),
        )
        http_mocker.get(_download_document_request(us_document_url).build(), _download_document_response(self.stream_name))
        http_mocker.post(
            _create_report_request(self.stream_name)
            .with_body(self._create_report_request_body(self.ca_marketplace_id))
            .without_amz_date()
            .build(),
            [_create_report_response("report-ca")] * attempts,
        )
        http_mocker.get(
            _check_report_status_request("report-ca").without_amz_date().build(),
            [_check_report_status_response(self.stream_name, processing_status=ReportProcessingStatus.FATAL)] * attempts,
        )
        # After the reports, for the reason given in `_mock_auth_and_report_lookup`.
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().without_amz_date().build(), _get_reports_response())

        output = read_output(
            config_builder=config().with_additional_marketplaces(["CA"]).with_failed_retry_wait_time_in_seconds(1),
            stream_name=self.stream_name,
            sync_mode=SyncMode.incremental,
            expecting_exception=True,
        )

        assert self._records_per_marketplace(output) == {self.us_marketplace_id: DEFAULT_EXPECTED_NUMBER_OF_RECORDS}
        assert any(
            error.trace.error.message == "One or more async jobs failed after exhausting all retry attempts." for error in output.errors
        )
        cursors = self._cursors_per_marketplace(output)
        assert pendulum.parse(cursors[self.us_marketplace_id][self.cursor_field]) == pendulum.parse(CONFIG_END_DATE)
        # A marketplace that has read nothing has no cursor or the start date as its cursor.
        cursor_of_failed_marketplace = cursors.get(self.ca_marketplace_id, {}).get(self.cursor_field, CONFIG_START_DATE)
        assert pendulum.parse(cursor_of_failed_marketplace) == pendulum.parse(CONFIG_START_DATE)

    @HttpMocker()
    def test_given_additional_marketplaces_when_read_sales_and_traffic_then_marketplace_id_is_the_requested_marketplace(
        self, http_mocker: HttpMocker
    ) -> None:
        """This stream had `marketplaceId` before report streams could be requested per marketplace."""
        stream_name = "GET_SALES_AND_TRAFFIC_REPORT"
        http_mocker.clear_all_matchers()
        for marketplace_id in (self.us_marketplace_id, self.ca_marketplace_id):
            create_report_request_body = {
                "reportType": stream_name,
                "marketplaceIds": [marketplace_id],
                "dataStartTime": "2023-01-01T00:00:00Z",
                "dataEndTime": "2023-01-01T23:59:59Z",
                "reportOptions": {"asinGranularity": "PARENT"},
            }
            self._mock_report(http_mocker, stream_name, create_report_request_body, data_format="json")
        # The request of this stream has report options, so with several marketplaces the connector does not look for an
        # existing report. The HTTP mocker fails a test that mocks a request which is not sent, so no lookup is mocked.
        mock_auth(http_mocker)

        output = self._read(
            stream_name,
            config().with_end_date(pendulum.datetime(2023, 1, 2)).with_additional_marketplaces(["CA"]),
            sync_mode=SyncMode.full_refresh,
        )

        assert self._records_per_marketplace(output) == {
            self.us_marketplace_id: DEFAULT_EXPECTED_NUMBER_OF_RECORDS,
            self.ca_marketplace_id: DEFAULT_EXPECTED_NUMBER_OF_RECORDS,
        }

    @HttpMocker()
    def test_given_additional_marketplaces_when_read_stream_without_cursor_then_report_requested_for_each_marketplace(
        self, http_mocker: HttpMocker
    ) -> None:
        stream_name = "GET_VENDOR_FORECASTING_RETAIL_REPORT"
        http_mocker.clear_all_matchers()
        for marketplace_id in (self.us_marketplace_id, self.ca_marketplace_id):
            create_report_request_body = {
                "reportType": "GET_VENDOR_FORECASTING_REPORT",
                "marketplaceIds": [marketplace_id],
                "reportOptions": {"sellingProgram": "RETAIL"},
            }
            self._mock_report(http_mocker, stream_name, create_report_request_body, data_format="json")
        # The request of this stream has report options, so with several marketplaces the connector does not look for an
        # existing report. The HTTP mocker fails a test that mocks a request which is not sent, so no lookup is mocked.
        mock_auth(http_mocker)

        output = self._read(
            stream_name,
            config().with_account_type("Vendor").with_additional_marketplaces(["CA"]),
            sync_mode=SyncMode.full_refresh,
        )

        assert self._records_per_marketplace(output) == {
            self.us_marketplace_id: DEFAULT_EXPECTED_NUMBER_OF_RECORDS,
            self.ca_marketplace_id: DEFAULT_EXPECTED_NUMBER_OF_RECORDS,
        }

    @pytest.mark.parametrize("additional_marketplaces", [[], ["CA"]], ids=["one_marketplace", "additional_marketplaces"])
    @HttpMocker()
    def test_given_cursor_in_the_middle_of_a_month_when_read_monthly_sales_and_traffic_then_periods_start_on_the_day_of_the_cursor(
        self, http_mocker: HttpMocker, additional_marketplaces: List[str]
    ) -> None:
        """
        With a US cursor of June 20 the stream requests June 20 to July 19 and July 20 to the time of the sync.
        Amazon expands the requests to whole calendar months, so both contain July. When configured, CA starts
        one month earlier and also requests May 20 to June 19. Those 31 days distinguish a month from a 30-day step.
        """
        http_mocker.clear_all_matchers()
        stream_name = "GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH"
        cursor = {"queryEndDate": "2024-06-20T00:00:00Z"}
        state = (
            {
                "use_global_cursor": False,
                "states": [
                    {"partition": {"marketplace_id": self.us_marketplace_id}, "cursor": cursor},
                    {"partition": {"marketplace_id": self.ca_marketplace_id}, "cursor": {"queryEndDate": "2024-05-20T00:00:00Z"}},
                ],
                "state": cursor,
            }
            if additional_marketplaces
            else cursor
        )
        config_builder = config().with_additional_marketplaces(additional_marketplaces) if additional_marketplaces else config()
        del config_builder.build()["replication_end_date"]

        now = pendulum.datetime(2024, 7, 26)
        periods = [
            ("2024-06-20T00:00:00Z", "2024-07-19T23:59:59Z"),
            ("2024-07-20T00:00:00Z", "2024-07-26T00:00:00Z"),
        ]
        periods_by_marketplace = {self.us_marketplace_id: periods}
        if additional_marketplaces:
            periods_by_marketplace[self.ca_marketplace_id] = [("2024-05-20T00:00:00Z", "2024-06-19T23:59:59Z"), *periods]
        requests = []
        for marketplace_id, expected_periods in periods_by_marketplace.items():
            for start, end in expected_periods:
                body = {
                    "reportType": "GET_SALES_AND_TRAFFIC_REPORT",
                    "marketplaceIds": [marketplace_id],
                    "dataStartTime": start,
                    "dataEndTime": end,
                    "reportOptions": {"dateGranularity": "MONTH", "asinGranularity": "PARENT"},
                }
                requests.append(
                    self._mock_report(
                        http_mocker, body["reportType"], body, data_format="json", report_suffix=f"-{start[:10]}", request_time=now
                    )
                )
        mock_auth(http_mocker)
        if not additional_marketplaces:
            http_mocker.get(_get_reports_request().with_amz_date(now).build(), _get_reports_response())

        with freezegun.freeze_time(now.isoformat()), assert_only_mocked_requests(http_mocker):
            output = self._read(stream_name, config_builder, state=StateBuilder().with_stream_state(stream_name, state).build())

        assert output.errors == []
        for request in requests:
            http_mocker.assert_number_of_calls(request, 1)

    @pytest.mark.parametrize(
        "stream_name, additional_marketplaces, cancelled_marketplace, fields_of_the_response, expected_warnings",
        [
            pytest.param(
                "GET_FBA_ESTIMATED_FBA_FEES_TXT_DATA", ["CA"], "CA", "as_requested", 1, id="fee_preview_with_several_marketplaces"
            ),
            pytest.param(
                "GET_FBA_ESTIMATED_FBA_FEES_TXT_DATA", ["CA"], "CA", "required_only", 1, id="response_with_only_the_required_fields"
            ),
            pytest.param(
                "GET_FBA_ESTIMATED_FBA_FEES_TXT_DATA", ["CA"], "CA", "broader", 1, id="response_with_more_marketplaces_and_a_longer_period"
            ),
            pytest.param("GET_FBA_ESTIMATED_FBA_FEES_TXT_DATA", [], "US", "as_requested", 0, id="fee_preview_with_one_marketplace"),
            pytest.param(
                "GET_AMAZON_FULFILLED_SHIPMENTS_DATA_GENERAL",
                ["CA"],
                "CA",
                "as_requested",
                0,
                id="another_report_with_several_marketplaces",
            ),
        ],
    )
    @HttpMocker()
    def test_given_fee_preview_report_is_cancelled_when_read_with_several_marketplaces_then_one_warning_names_the_marketplace(
        self,
        http_mocker: HttpMocker,
        stream_name: str,
        additional_marketplaces: List[str],
        cancelled_marketplace: str,
        fields_of_the_response: str,
        expected_warnings: int,
    ) -> None:
        """
        Amazon accepts one new request for the Fee Preview report per seller per day, across all marketplaces, and
        cancels the others. A cancelled report is skipped like a report without data, so with several marketplaces a
        marketplace whose report is cancelled in every sync would look like an empty one. The connector logs one
        warning for such a report, with the marketplace, the period and the report type. The report is skipped as
        before: no error, and the cursor of the marketplace does not move.

        The warning names the marketplace and the period that were requested. Amazon does not have to return them with
        the status of a report, and it can return more marketplaces and another period than the requested ones.
        """
        marketplace_ids = {"US": self.us_marketplace_id, "CA": self.ca_marketplace_id}
        cancelled_marketplace_id = marketplace_ids[cancelled_marketplace]
        http_mocker.clear_all_matchers()
        for marketplace_id in [self.us_marketplace_id, *(marketplace_ids[code] for code in additional_marketplaces)]:
            request_body = {
                "reportType": stream_name,
                "marketplaceIds": [marketplace_id],
                "dataStartTime": CONFIG_START_DATE,
                "dataEndTime": CONFIG_END_DATE,
            }
            if marketplace_id != cancelled_marketplace_id:
                self._mock_report(http_mocker, stream_name, request_body)
                continue
            report_id = f"report-{marketplace_id.lower()}"
            http_mocker.post(_create_report_request(stream_name).with_body(request_body).build(), _create_report_response(report_id))
            # The status of the report as Amazon returns it. Only these four fields are required.
            cancelled_report = {
                "reportId": report_id,
                "reportType": stream_name,
                "processingStatus": "CANCELLED",
                "createdTime": CONFIG_START_DATE,
            }
            if fields_of_the_response == "as_requested":
                cancelled_report.update(request_body)
            elif fields_of_the_response == "broader":
                cancelled_report.update(
                    marketplaceIds=[self.us_marketplace_id, self.ca_marketplace_id],
                    dataStartTime="2000-01-01T00:00:00Z",
                    dataEndTime="2000-12-31T23:59:59Z",
                )
            http_mocker.get(
                _check_report_status_request(report_id).build(), HttpResponse(body=json.dumps(cancelled_report), status_code=HTTPStatus.OK)
            )
        self._mock_auth_and_report_lookup(http_mocker)

        output = self._read(
            stream_name, config().with_additional_marketplaces(additional_marketplaces) if additional_marketplaces else config()
        )

        assert len(output.errors) == 0
        assert all(record.record.data["marketplaceId"] != cancelled_marketplace_id for record in output.records)
        warnings = [
            log.log.message for log in output.logs if log.log.level == Level.WARN and "Amazon cancelled the report" in log.log.message
        ]
        assert warnings == expected_warnings * [
            f"Amazon cancelled the report {stream_name} of the marketplace {cancelled_marketplace_id} for the period "
            f"{CONFIG_START_DATE} to {CONFIG_END_DATE}. No rows were loaded for this period. Amazon accepts one new request for this "
            "report per seller per day, across all marketplaces, which is one possible cause."
        ]
        if additional_marketplaces:
            cursors = self._cursors_per_marketplace(output)
            assert pendulum.parse(cursors[cancelled_marketplace_id][self.cursor_field]) == pendulum.parse(CONFIG_START_DATE)

    listings_stream_name = "GET_MERCHANT_LISTINGS_ALL_DATA"
    # A listings report with two listings. `listing-id` is its third column.
    listings_document = (
        "item-name\titem-description\tlisting-id\tseller-sku\tprice\tquantity\n"
        "Book\tA book\t0101ABCDEFG\tSKU-1\t10.00\t5\n"
        "Pen\tA pen\t0102ABCDEFG\tSKU-2\t2.00\t7\n"
    )
    # The same report as Amazon could return it with the column names of another language.
    listings_document_with_other_column_names = (
        "nom-de-l-article\tdescription-de-l-article\tnumero-de-l-offre\tsku-du-vendeur\tprix\tquantite\n"
        "Livre\tUn livre\t0101ABCDEFG\tSKU-1\t10.00\t5\n"
        "Stylo\tUn stylo\t0102ABCDEFG\tSKU-2\t2.00\t7\n"
    )

    def _listings_request_body(self, marketplace_id: str, several_marketplaces: bool = True) -> dict:
        """
        The request of a listings report. With several marketplaces it asks for English column headers, because the key
        of the stream is built from the `listing-id` column. With a single marketplace it is the request of 7.0.6.
        """
        body = {
            "reportType": self.listings_stream_name,
            "marketplaceIds": [marketplace_id],
            "dataStartTime": CONFIG_START_DATE,
            "dataEndTime": CONFIG_END_DATE,
        }
        if several_marketplaces:
            body["reportOptions"] = {"preferredReportDocumentLocale": "en_US"}
        return body

    def _mock_auth_for_listings(self, http_mocker: HttpMocker, several_marketplaces: bool = True) -> None:
        """
        With several marketplaces a listings report has a report option, so the connector does not look for an existing
        report, and the HTTP mocker fails a test that mocks a request which is not sent. Call it after the reports.
        """
        if several_marketplaces:
            mock_auth(http_mocker)
        else:
            self._mock_auth_and_report_lookup(http_mocker)

    @pytest.mark.parametrize(
        "refused_marketplace, what_to_do",
        [
            pytest.param(
                "CA", "remove this marketplace from Additional Marketplaces or deselect this stream.", id="additional_marketplace"
            ),
            pytest.param(
                "US",
                "deselect this stream: it is the marketplace selected in Marketplace, which cannot be removed.",
                id="marketplace_of_the_marketplace_setting",
            ),
        ],
    )
    @HttpMocker()
    def test_given_listings_report_without_listing_id_column_when_read_then_it_is_refused_and_the_other_marketplace_is_synced(
        self, http_mocker: HttpMocker, refused_marketplace: str, what_to_do: str
    ) -> None:
        """
        With several marketplaces the primary key of a listings stream is `listing-id` and `marketplaceId`. A report
        that Amazon returns with other column names has no `listing-id`, so its rows would have no key. The stream
        refuses that report: no row of it is emitted, the error names the stream, the marketplace and the columns it
        found, and the cursor of that marketplace does not move, so the next sync requests the period again. The
        marketplace whose report has the column is read and keeps its progress. The request asks for English column
        headers, and Amazon documents that a report from its cache can still have the headers of another locale. What
        the error tells the user to do depends on the marketplace: an additional marketplace can be removed, the one of
        the Marketplace setting cannot.
        """
        marketplace_ids = {"US": self.us_marketplace_id, "CA": self.ca_marketplace_id}
        refused_marketplace_id = marketplace_ids.pop(refused_marketplace)
        (read_marketplace_id,) = marketplace_ids.values()
        http_mocker.clear_all_matchers()
        self._mock_report(
            http_mocker, self.listings_stream_name, self._listings_request_body(read_marketplace_id), document=self.listings_document
        )
        self._mock_report(
            http_mocker,
            self.listings_stream_name,
            self._listings_request_body(refused_marketplace_id),
            document=self.listings_document_with_other_column_names,
        )
        self._mock_auth_for_listings(http_mocker)

        output = read_output(
            config_builder=config().with_additional_marketplaces(["CA"]),
            stream_name=self.listings_stream_name,
            sync_mode=SyncMode.incremental,
            expecting_exception=True,
        )

        assert [record.record.data["listing-id"] for record in output.records] == ["0101ABCDEFG", "0102ABCDEFG"]
        assert self._records_per_marketplace(output) == {read_marketplace_id: 2}
        refusals = [error.trace.error for error in output.errors if "has no listing-id column" in error.trace.error.message]
        assert refusals
        for refusal in refusals:
            assert refusal.failure_type == FailureType.config_error
            assert refusal.message == (
                f"The report {self.listings_stream_name} of the marketplace {refused_marketplace_id} has no listing-id column, so its rows "
                "have no primary key. The columns of the report are: nom-de-l-article, description-de-l-article, numero-de-l-offre, "
                "sku-du-vendeur, prix, quantite. No row of this report was loaded, and the cursor of this marketplace was not moved. "
                "The connector asked Amazon for English column headers. Amazon does not cache reports by locale, so within its cache "
                "period of one to six hours it can return the headers in another locale. The next sync requests the report again. "
                "If this keeps happening, " + what_to_do
            )
        cursors = self._cursors_per_marketplace(output)
        assert pendulum.parse(cursors[read_marketplace_id][self.cursor_field]) == pendulum.parse(CONFIG_END_DATE)
        # A marketplace that has read nothing has no cursor or the start date as its cursor.
        cursor_of_refused_marketplace = cursors.get(refused_marketplace_id, {}).get(self.cursor_field, CONFIG_START_DATE)
        assert pendulum.parse(cursor_of_refused_marketplace) == pendulum.parse(CONFIG_START_DATE)

    @HttpMocker()
    def test_given_listings_report_with_byte_order_mark_when_read_then_it_is_not_refused(self, http_mocker: HttpMocker) -> None:
        """
        The decoder reads a report as ISO-8859-1, so the byte order mark of a UTF-8 report ends up in the name of its
        first column. `listing-id` is not the first column of a listings report, so the report still has it and is read.
        """
        http_mocker.clear_all_matchers()
        for marketplace_id in (self.us_marketplace_id, self.ca_marketplace_id):
            self._mock_report(
                http_mocker,
                self.listings_stream_name,
                self._listings_request_body(marketplace_id),
                document="\ufeff" + self.listings_document,
            )
        self._mock_auth_for_listings(http_mocker)

        output = self._read(self.listings_stream_name, config().with_additional_marketplaces(["CA"]))

        assert len(output.errors) == 0
        assert self._records_per_marketplace(output) == {self.us_marketplace_id: 2, self.ca_marketplace_id: 2}
        assert all(record.record.data["listing-id"] for record in output.records)
        assert all("item-name" not in record.record.data for record in output.records)

    @HttpMocker()
    def test_given_single_marketplace_when_listings_report_has_no_listing_id_column_then_it_is_read_as_before(
        self, http_mocker: HttpMocker
    ) -> None:
        """
        A source with a single marketplace does not refuse a listings report: it emits its rows as it did before
        `additional_marketplaces` existed, with the columns the report has, and moves its cursor.
        """
        http_mocker.clear_all_matchers()
        self._mock_report(
            http_mocker,
            self.listings_stream_name,
            self._listings_request_body(self.us_marketplace_id, several_marketplaces=False),
            document=self.listings_document_with_other_column_names,
        )
        self._mock_auth_for_listings(http_mocker, several_marketplaces=False)

        output = self._read(self.listings_stream_name, config())

        assert len(output.errors) == 0
        assert [record.record.data["numero-de-l-offre"] for record in output.records] == ["0101ABCDEFG", "0102ABCDEFG"]
        assert all("listing-id" not in record.record.data for record in output.records)
        state = output.most_recent_state.stream_state.__dict__
        assert pendulum.parse(state[self.cursor_field]) == pendulum.parse(CONFIG_END_DATE)

    @staticmethod
    def _warnings_about_rows_without_listing_id(output: EntrypointOutput) -> List[str]:
        return [log.log.message for log in output.logs if log.log.level == Level.WARN and "without a usable listing-id" in log.log.message]

    @pytest.mark.parametrize(
        "rows_of_ca, rows_with_an_empty_value, rows_without_the_cell, keys_of_these_rows",
        [
            pytest.param(
                ["Book\tA book\t\tSKU-1\t10.00\t5", "Pen\tA pen\t  \tSKU-2\t2.00\t7"], 2, 0, {"", "  "}, id="empty_and_whitespace_values"
            ),
            pytest.param(
                ["Book\tA book", "Pen", "Cup\tA cup\t0103ABCDEFG\tSKU-3\t4.00\t1"], 0, 2, {None}, id="rows_shorter_than_the_header"
            ),
            pytest.param(
                ["Book\tA book\t\tSKU-1\t10.00\t5", "Pen\tA pen", "Cup\tA cup\t0103ABCDEFG\tSKU-3\t4.00\t1"], 1, 1, {"", None}, id="both"
            ),
            pytest.param(
                [
                    "Book\tA book\t\tSKU-1\t10.00\t5",
                    "Pen\tA pen\t\tSKU-2\t2.00\t7",
                    "Cup\tA cup\t  \tSKU-3\t4.00\t1",
                    "Bag\tA bag\t  \tSKU-4\t9.00\t2",
                    "Hat\tA hat",
                    "Map",
                ],
                4,
                2,
                {"", "  ", None},
                id="two_rows_of_each_kind_have_three_keys",
            ),
        ],
    )
    @HttpMocker()
    def test_given_listings_rows_without_a_usable_listing_id_when_read_then_they_are_emitted_and_one_warning_counts_them(
        self,
        http_mocker: HttpMocker,
        rows_of_ca: List[str],
        rows_with_an_empty_value: int,
        rows_without_the_cell: int,
        keys_of_these_rows: set,
    ) -> None:
        """
        The report has a `listing-id` column. The connector emits rows whose cell is empty or contains only whitespace
        and rows that end before that cell. One warning counts the two cases separately for the affected marketplace.
        The test checks the values the connector emits. It does not run a destination or deduplicate the rows.
        The report of the other marketplace has no such row and gets no warning.
        """
        header = "item-name\titem-description\tlisting-id\tseller-sku\tprice\tquantity"
        http_mocker.clear_all_matchers()
        self._mock_report(
            http_mocker, self.listings_stream_name, self._listings_request_body(self.us_marketplace_id), document=self.listings_document
        )
        self._mock_report(
            http_mocker,
            self.listings_stream_name,
            self._listings_request_body(self.ca_marketplace_id),
            document="\n".join([header, *rows_of_ca]) + "\n",
        )
        self._mock_auth_for_listings(http_mocker)

        output = self._read(self.listings_stream_name, config().with_additional_marketplaces(["CA"]))

        assert len(output.errors) == 0
        assert self._records_per_marketplace(output) == {self.us_marketplace_id: 2, self.ca_marketplace_id: len(rows_of_ca)}
        rows = [record.record.data for record in output.records if record.record.data["marketplaceId"] == self.ca_marketplace_id]
        assert [row["item-name"] for row in rows] == [row.split("\t")[0] for row in rows_of_ca]
        without_listing_id = rows_with_an_empty_value + rows_without_the_cell
        rows_without_listing_id = [row for row in rows if not (row.get("listing-id") or "").strip()]
        assert len(rows_without_listing_id) == without_listing_id
        # Empty strings, spaces and missing cells remain distinct in the emitted records.
        assert {row.get("listing-id") for row in rows_without_listing_id} == keys_of_these_rows
        assert self._warnings_about_rows_without_listing_id(output) == [
            f"The report {self.listings_stream_name} of the marketplace {self.ca_marketplace_id} for the period {CONFIG_START_DATE} to "
            f"{CONFIG_END_DATE} has {without_listing_id} rows without a usable listing-id: {rows_with_an_empty_value} with an empty or "
            f"whitespace-only value and {rows_without_the_cell} that end before the listing-id cell. The connector emitted these rows. "
            "With the default primary key, rows with the same listing-id share a key within this marketplace. A destination that "
            "deduplicates can merge them. Use Append without deduplication to preserve every row."
        ]

    @pytest.mark.parametrize("additional_marketplaces", [[], ["CA"]], ids=["one_marketplace", "additional_marketplaces"])
    @HttpMocker()
    def test_given_no_warning_about_rows_without_listing_id_when_every_row_has_one_or_the_source_has_one_marketplace(
        self, http_mocker: HttpMocker, additional_marketplaces: List[str]
    ) -> None:
        """
        A report whose rows all have a `listing-id` gets no warning. Neither does a source with a single marketplace,
        whose report here has a row without one: it reads its listings as before `additional_marketplaces` existed.
        """
        document_with_an_empty_listing_id = (
            "item-name\titem-description\tlisting-id\tseller-sku\tprice\tquantity\nBook\tA book\t\tSKU-1\t10.00\t5\n"
        )
        http_mocker.clear_all_matchers()
        self._mock_report(
            http_mocker,
            self.listings_stream_name,
            self._listings_request_body(self.us_marketplace_id, several_marketplaces=bool(additional_marketplaces)),
            document=self.listings_document if additional_marketplaces else document_with_an_empty_listing_id,
        )
        if additional_marketplaces:
            self._mock_report(
                http_mocker, self.listings_stream_name, self._listings_request_body(self.ca_marketplace_id), document=self.listings_document
            )
        self._mock_auth_for_listings(http_mocker, several_marketplaces=bool(additional_marketplaces))

        output = self._read(
            self.listings_stream_name,
            config().with_additional_marketplaces(additional_marketplaces) if additional_marketplaces else config(),
        )

        assert len(output.errors) == 0
        assert len(output.records) == (4 if additional_marketplaces else 1)
        assert self._warnings_about_rows_without_listing_id(output) == []

    @pytest.mark.parametrize(
        "document",
        [
            pytest.param("", id="empty_document"),
            pytest.param("nom-de-l-article\tdescription-de-l-article\tnumero-de-l-offre\n", id="other_column_names_and_no_rows"),
        ],
    )
    @HttpMocker()
    def test_given_listings_report_without_rows_when_read_then_it_is_not_refused(self, http_mocker: HttpMocker, document: str) -> None:
        """A report without rows has nothing that could be loaded without a key, whatever its header is."""
        http_mocker.clear_all_matchers()
        self._mock_report(
            http_mocker, self.listings_stream_name, self._listings_request_body(self.us_marketplace_id), document=self.listings_document
        )
        self._mock_report(http_mocker, self.listings_stream_name, self._listings_request_body(self.ca_marketplace_id), document=document)
        self._mock_auth_for_listings(http_mocker)

        output = self._read(self.listings_stream_name, config().with_additional_marketplaces(["CA"]))

        assert len(output.errors) == 0
        assert self._records_per_marketplace(output) == {self.us_marketplace_id: 2}

    @pytest.mark.parametrize(
        "report_without_data",
        [
            pytest.param({"processing_status": ReportProcessingStatus.CANCELLED}, id="cancelled_report"),
            pytest.param({"document": "amazon-order-id\tsku\n"}, id="done_report_without_rows"),
        ],
    )
    @HttpMocker()
    def test_given_marketplace_without_data_when_read_then_its_cursor_does_not_move(
        self, report_without_data: dict, http_mocker: HttpMocker
    ) -> None:
        """
        Amazon cancels a report it has no data for, or finishes it without rows. Neither is an error, and the marketplace
        that has data is read. But the marketplace without data keeps its cursor at the start date, so the next sync
        requests its whole period again.
        """
        http_mocker.clear_all_matchers()
        self._mock_report(http_mocker, self.stream_name, self._create_report_request_body(self.us_marketplace_id))
        self._mock_report(http_mocker, self.stream_name, self._create_report_request_body(self.ca_marketplace_id), **report_without_data)
        self._mock_auth_and_report_lookup(http_mocker)

        output = self._read(self.stream_name, config().with_additional_marketplaces(["CA"]))

        assert self._records_per_marketplace(output) == {self.us_marketplace_id: DEFAULT_EXPECTED_NUMBER_OF_RECORDS}
        assert len(output.errors) == 0
        cursors = self._cursors_per_marketplace(output)
        assert pendulum.parse(cursors[self.us_marketplace_id][self.cursor_field]) == pendulum.parse(CONFIG_END_DATE)
        assert pendulum.parse(cursors[self.ca_marketplace_id][self.cursor_field]) == pendulum.parse(CONFIG_START_DATE)

    @HttpMocker()
    def test_given_additional_marketplaces_when_read_seller_feedback_then_dates_are_read_in_the_format_of_each_marketplace(
        self, http_mocker: HttpMocker
    ) -> None:
        """
        Amazon writes the dates of this report in the format of the marketplace: month first for the US, day first for
        Canada. Neither date below can be read in the format of the other marketplace.
        """
        stream_name = "GET_SELLER_FEEDBACK_DATA"
        header = "Date\tRating\tComments\tYour Response\tOrder ID\tRater Email\n"
        documents = {
            self.us_marketplace_id: header + "01/20/23\t5\tGreat\t\torder-us\t\n",
            self.ca_marketplace_id: header + "20/01/23\t4\tGood\t\torder-ca\t\n",
        }
        http_mocker.clear_all_matchers()
        for marketplace_id, document in documents.items():
            create_report_request_body = {**self._create_report_request_body(marketplace_id), "reportType": stream_name}
            self._mock_report(http_mocker, stream_name, create_report_request_body, document=document)
        self._mock_auth_and_report_lookup(http_mocker)

        output = self._read(stream_name, config().with_additional_marketplaces(["CA"]))

        records = [record.record.data for record in output.records]
        assert len(records) == 2
        dates = {(record["marketplaceId"], record["order_id"]): record["date"] for record in records}
        assert dates == {(self.us_marketplace_id, "order-us"): "2023-01-20", (self.ca_marketplace_id, "order-ca"): "2023-01-20"}

    @HttpMocker()
    def test_given_additional_marketplaces_when_read_browse_tree_then_each_report_names_the_store_of_its_marketplace(
        self, http_mocker: HttpMocker
    ) -> None:
        """
        Amazon takes the marketplace of this report from the `MarketplaceId` report option, not from `marketplaceIds`,
        so each report has to name its marketplace there. A browse node id identifies a node within one marketplace, so with
        several marketplaces the primary key of the stream includes the marketplace.

        The connector does not look for an existing report here, as it does for the other reports: Amazon does not list
        the report options of a report, so a report of the same type, period and marketplace may be the tree of another
        one. The HTTP mocker fails a test that mocks a request which is not sent, so the lookup is not mocked.
        """
        stream_name = "GET_XML_BROWSE_TREE_DATA"
        marketplace_ids = (self.us_marketplace_id, self.ca_marketplace_id)
        http_mocker.clear_all_matchers()
        for marketplace_id in marketplace_ids:
            create_report_request_body = {
                **self._create_report_request_body(marketplace_id),
                "reportType": stream_name,
                "reportOptions": {"MarketplaceId": marketplace_id},
            }
            self._mock_report(http_mocker, stream_name, create_report_request_body, document=self.browse_tree_document)
        mock_auth(http_mocker)
        config_builder = config().with_additional_marketplaces(["CA"])

        with assert_only_mocked_requests(http_mocker):
            output = self._read(stream_name, config_builder)
            primary_key = get_stream_by_name(stream_name, config_builder.build()).as_airbyte_stream().source_defined_primary_key

        # Both marketplaces have the same browse node ids, which only the marketplace tells apart.
        browse_nodes = sorted((record.record.data["browseNodeId"], record.record.data["marketplaceId"]) for record in output.records)
        assert browse_nodes == sorted((node_id, marketplace_id) for node_id in ("1000", "2000") for marketplace_id in marketplace_ids)
        assert primary_key == [["browseNodeId"], ["marketplaceId"]]

    @HttpMocker()
    def test_given_single_marketplace_when_read_browse_tree_then_request_body_is_unchanged(self, http_mocker: HttpMocker) -> None:
        """
        With a single marketplace the request for the browse tree is what it was before `additional_marketplaces` existed.
        The request builder mocks the body as a string, which is compared byte for byte and has no `reportOptions`.
        """
        stream_name = "GET_XML_BROWSE_TREE_DATA"
        http_mocker.clear_all_matchers()
        mock_auth(http_mocker)
        http_mocker.get(_get_reports_request().build(), _get_reports_response())
        http_mocker.post(_create_report_request(stream_name).build(), _create_report_response(_REPORT_ID))
        http_mocker.get(
            _check_report_status_request(_REPORT_ID).build(),
            _check_report_status_response(stream_name, report_document_id=_REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _get_document_download_url_request(_REPORT_DOCUMENT_ID).build(),
            _get_document_download_url_response(_DOCUMENT_DOWNLOAD_URL, _REPORT_DOCUMENT_ID),
        )
        http_mocker.get(
            _download_document_request(_DOCUMENT_DOWNLOAD_URL).build(),
            HttpResponse(body=self.browse_tree_document, status_code=HTTPStatus.OK),
        )

        with assert_only_mocked_requests(http_mocker):
            output = self._read(stream_name, config())
            primary_key = get_stream_by_name(stream_name, config().build()).as_airbyte_stream().source_defined_primary_key

        assert self._records_per_marketplace(output) == {self.us_marketplace_id: 2}
        assert primary_key == [["browseNodeId"]]
