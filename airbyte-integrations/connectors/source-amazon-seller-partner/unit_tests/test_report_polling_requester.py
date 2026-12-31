#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import logging

import pytest
from components import ReportPollingRequester

from airbyte_cdk.sources.types import StreamSlice


@pytest.mark.parametrize(
    ("reason", "is_missing"),
    [
        # Amazon's verbatim wording, captured from a canary against a live Vendor connection and also
        # reported in amzn/selling-partner-api-models#398.
        pytest.param(
            "Error in report request: This report type requires the reportPeriod, distributorView, "
            "sellingProgram reportOption to be specified. Please review the document for this report type "
            "on GitHub, provide a value for this reportOption in your request, and try again.",
            True,
            id="amazon_requires_to_be_specified",
        ),
        # Illustrative wordings below: not captured from Amazon.
        pytest.param("Error in report request: a required reportOption is missing.", True, id="required_is_missing"),
        pytest.param("Missing required option: reportPeriod.", True, id="missing_required_option"),
        pytest.param("reportPeriod must be specified.", True, id="must_be_specified"),
        # The option was sent and Amazon rejected its value: the user already set it.
        pytest.param("Invalid reportPeriod WEEK: dataStartTime must fall on a Sunday.", False, id="misaligned_week"),
        # Guards against a bare "requires" marker, which would misclassify this one.
        pytest.param("reportPeriod WEEK requires dataStartTime to be a Sunday.", False, id="misaligned_week_requires"),
        pytest.param("MANUFACTURING is not a valid distributorView for this vendor group.", False, id="invalid_distributor_view"),
    ],
)
def test_is_missing_report_option_error(reason: str, is_missing: bool) -> None:
    assert ReportPollingRequester._is_missing_report_option_error(reason) is is_missing


# Amazon's verbatim FATAL reasons that are not report-options problems. They must fall through to
# the existing retry path rather than raise a config error.
@pytest.mark.parametrize(
    "reason",
    [
        # Captured from the #85294 canary.
        pytest.param("The report data for the requested date range is not yet available", id="not_yet_available"),
        # Captured from the #85294 canary, also in amzn/selling-partner-api-models discussion #3785.
        pytest.param("dataStartTime and dataEndTime must be supplied", id="no_date_window"),
        # amzn/selling-partner-api-models#4701, from a weekly report request.
        pytest.param(
            "A client error occurred. Please double check that your parameters are valid and fulfill the requirements of the report type.",
            id="generic_client_error",
        ),
    ],
)
def test_given_unrelated_amazon_reason_then_not_a_report_options_error(reason: str) -> None:
    assert ReportPollingRequester._is_report_options_error(reason) is False
    assert ReportPollingRequester._is_missing_report_option_error(reason) is False


def test_given_value_error_when_building_message_then_no_add_advice() -> None:
    reason = "Invalid reportPeriod WEEK: dataStartTime must fall on a Sunday."

    message = ReportPollingRequester._report_options_error_message("GET_VENDOR_SALES_REPORT", reason)

    assert f'Amazon\'s reason: "{reason}"' in message
    assert "Check the values set for GET_VENDOR_SALES_REPORT under Report Options" in message
    assert "Add the options under Report Options" not in message
    assert "Amazon documents" not in message


def test_given_missing_option_when_building_message_then_add_advice() -> None:
    reason = "Error in report request: a required reportOption is missing."

    message = ReportPollingRequester._report_options_error_message("GET_VENDOR_SALES_REPORT", reason)

    assert "Add the options under Report Options" in message
    assert "Amazon documents reportPeriod, distributorView, sellingProgram as required" in message
    assert "Check the values set" not in message


@pytest.mark.parametrize(
    ("report_type", "expected"),
    [
        pytest.param("GET_VENDOR_SALES_REPORT", True, id="vendor_sales_sends_report_options"),
        pytest.param("GET_LEDGER_SUMMARY_VIEW_DATA", True, id="ledger_sends_report_options"),
        pytest.param("GET_BRAND_ANALYTICS_SEARCH_TERMS_REPORT", False, id="brand_analytics_hardcodes_report_period"),
        pytest.param("GET_VENDOR_FORECASTING_REPORT", False, id="forecasting_hardcodes_selling_program"),
    ],
)
def test_report_options_error_is_actionable_only_for_report_types_that_send_report_options(report_type: str, expected: bool) -> None:
    reason = "Invalid reportPeriod WEEK: dataStartTime must fall on a Sunday."
    assert ReportPollingRequester._is_actionable_report_options_error(report_type, reason) is expected


# Known limitation, pinned so any change is deliberate: the markers include bare option names, so a
# reason that names an option for a reason unrelated to its value is still treated as a config error
# and stops the whole stream instead of retrying the slice. Illustrative wording: not captured from Amazon.
def test_given_date_availability_reason_naming_an_option_then_treated_as_report_options_error() -> None:
    reason = "The report data for the requested reportPeriod is not yet available."
    assert ReportPollingRequester._is_actionable_report_options_error("GET_VENDOR_SALES_REPORT", reason) is True
    assert ReportPollingRequester._is_missing_report_option_error(reason) is False


_FEE_PREVIEW = "GET_FBA_ESTIMATED_FBA_FEES_TXT_DATA"
_US, _CA = "ATVPDKIKX0DER", "A2EUQ1WTGCTBG2"
_REQUESTED_SLICE = StreamSlice(
    partition={"marketplace_id": _CA}, cursor_slice={"start_time": "2024-06-15T00:00:00Z", "end_time": "2024-06-25T00:00:00Z"}
)


@pytest.mark.parametrize(
    ("stream_slice", "response", "marketplace", "period"),
    [
        pytest.param(
            _REQUESTED_SLICE, {}, _CA, "2024-06-15T00:00:00Z to 2024-06-25T00:00:00Z", id="response_with_only_the_required_fields"
        ),
        pytest.param(
            _REQUESTED_SLICE,
            {"marketplaceIds": [_US, _CA], "dataStartTime": "2024-06-01T00:00:00Z", "dataEndTime": "2024-06-30T23:59:59Z"},
            _CA,
            "2024-06-15T00:00:00Z to 2024-06-25T00:00:00Z",
            id="response_with_more_marketplaces_and_another_period",
        ),
        pytest.param(
            StreamSlice(partition={"marketplace_id": _CA}, cursor_slice={}),
            {"marketplaceIds": [_US, _CA], "dataStartTime": "2024-06-01T00:00:00Z", "dataEndTime": "2024-06-30T23:59:59Z"},
            _CA,
            "2024-06-01T00:00:00Z to 2024-06-30T23:59:59Z",
            id="slice_without_a_period",
        ),
        pytest.param(
            StreamSlice(partition={}, cursor_slice={"start_time": "2024-06-15T00:00:00Z"}),
            {"marketplaceIds": [_US, _CA], "dataEndTime": "2024-06-30T23:59:59Z"},
            f"{_US}, {_CA}",
            "2024-06-15T00:00:00Z to 2024-06-30T23:59:59Z",
            id="each_field_from_the_slice_or_else_from_the_response",
        ),
        pytest.param(None, {}, "unknown", "unknown to unknown", id="neither_slice_nor_response"),
    ],
)
def test_warning_about_a_cancelled_fee_preview_report_names_what_was_requested(stream_slice, response, marketplace, period, caplog) -> None:
    """
    The warning takes the marketplace and the period from the slice the report was requested for. Amazon does not have
    to return them, and it can list more marketplaces than the requested one. What the slice does not have is taken
    from the response, field by field.
    """
    requester = object.__new__(ReportPollingRequester)
    requester.config = {"marketplace_ids": [_US, _CA]}

    with caplog.at_level(logging.WARNING, logger="airbyte"):
        requester._warn_about_cancelled_report_with_a_daily_limit(
            {"reportType": _FEE_PREVIEW, "processingStatus": "CANCELLED", **response}, stream_slice
        )

    assert [record.getMessage() for record in caplog.records] == [
        f"Amazon cancelled the report {_FEE_PREVIEW} of the marketplace {marketplace} for the period {period}. No rows were loaded for "
        "this period. Amazon accepts one new request for this report per seller per day, across all marketplaces, which is one "
        "possible cause."
    ]
