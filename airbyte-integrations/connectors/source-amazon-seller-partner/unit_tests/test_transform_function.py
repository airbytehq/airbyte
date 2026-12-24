#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#


from datetime import datetime

import pytest
from components import (
    FlatFileSettlementV2ReportsTypeTransformer,
    LedgerDetailedViewReportsTypeTransformer,
    MerchantListingsFypReportTypeTransformer,
    MerchantReportsTypeTransformer,
    SellerFeedbackReportsTypeTransformer,
)

from airbyte_cdk.models import FailureType
from airbyte_cdk.utils.traced_exception import AirbyteTracedException

from .conftest import get_stream_by_name
from .integration.utils import config


INPUT_DATES = {
    "%Y-%m-%d": ["2017-01-13", "2017-12-12", "2017-12-17", "2011-12-13"],
    "%d.%m.%y": ["13.1.17", "12.12.17", "17.12.17", "13.12.11"],
    "%y/%m/%d": ["17/1/13", "17/12/12", "17/12/17", "11/12/13"],
    "%d/%m/%y": ["13/1/17", "12/12/17", "17/12/17", "13/12/11"],
    "%m/%d/%y": ["1/13/17", "12/12/17", "12/17/17", "12/13/11"],
}
EXPECTED_DATES = ["2017-01-13", "2017-12-12", "2017-12-17", "2011-12-13"]


def parametrize_seller_feedback():
    result = []
    for marketplace_id, date_format in SellerFeedbackReportsTypeTransformer.MARKETPLACE_DATE_FORMAT_MAP.items():
        for index, input_date in enumerate(INPUT_DATES.get(date_format)):
            expected_date = EXPECTED_DATES[index]
            result.append(
                (
                    marketplace_id,
                    {"date": input_date, "rating": 1, "comments": "c", "response": "r", "order_id": "1", "rater_email": "e"},
                    {"date": expected_date, "rating": 1, "comments": "c", "response": "r", "order_id": "1", "rater_email": "e"},
                )
            )

    return result


@pytest.mark.parametrize("marketplace_id,input_data,expected_data", parametrize_seller_feedback())
def test_transform_seller_feedback(marketplace_id, input_data, expected_data):
    transformer = SellerFeedbackReportsTypeTransformer(config={"marketplace_id": marketplace_id})
    schema = get_stream_by_name("GET_SELLER_FEEDBACK_DATA", config().build()).get_json_schema()
    transformer.transform(input_data, schema)

    assert input_data == expected_data


@pytest.mark.parametrize("marketplace_id,date_format", SellerFeedbackReportsTypeTransformer.MARKETPLACE_DATE_FORMAT_MAP.items())
def test_transform_seller_feedback_four_digit_year(marketplace_id, date_format):
    input_data = {"date": datetime(2026, 9, 16).strftime(date_format.replace("%y", "%Y"))}
    transformer = SellerFeedbackReportsTypeTransformer(config={"marketplace_id": marketplace_id})
    schema = get_stream_by_name("GET_SELLER_FEEDBACK_DATA", config().build()).get_json_schema()
    transformer.transform(input_data, schema)

    assert input_data == {"date": "2026-09-16"}


@pytest.mark.parametrize("input_date", ["", None])
def test_transform_seller_feedback_empty_date(input_date):
    transformer = SellerFeedbackReportsTypeTransformer(config={"marketplace_id": "A1F83G8C2ARO7P"})
    record = {"date": input_date}
    schema = get_stream_by_name("GET_SELLER_FEEDBACK_DATA", config().build()).get_json_schema()
    transformer.transform(record, schema)
    assert record == {"date": input_date}


@pytest.mark.parametrize("input_date", ["not-a-date", "31/02/2026"])
def test_transform_seller_feedback_unsupported_date(input_date):
    transformer = SellerFeedbackReportsTypeTransformer(config={"marketplace_id": "A1F83G8C2ARO7P"})
    schema = get_stream_by_name("GET_SELLER_FEEDBACK_DATA", config().build()).get_json_schema()
    with pytest.raises(AirbyteTracedException) as exc_info:
        transformer.transform({"date": input_date}, schema)
    assert exc_info.value.failure_type == FailureType.system_error
    assert exc_info.value.message == (
        f"Could not parse the 'date' value '{input_date}' in the GET_SELLER_FEEDBACK_DATA report "
        "for marketplace A1F83G8C2ARO7P. The date format returned by Amazon is not supported by the connector."
    )


@pytest.mark.parametrize(
    ("input_data", "expected_data"),
    (
        (
            {"item-name": "GiftBox", "open-date": "2022-07-11 01:34:18 EDT", "dataEndTime": "2022-07-31"},
            {"item-name": "GiftBox", "open-date": "2022-07-11T01:34:18-04:00", "dataEndTime": "2022-07-31"},
        ),
        (
            {"item-name": "GiftBox", "open-date": "", "dataEndTime": "2022-07-31"},
            {"item-name": "GiftBox", "open-date": "", "dataEndTime": "2022-07-31"},
        ),
    ),
)
def test_transform_merchant_reports(input_data, expected_data):
    transformer = MerchantReportsTypeTransformer()
    schema = get_stream_by_name("GET_MERCHANT_LISTINGS_ALL_DATA", config().build()).get_json_schema()
    transformer.transform(input_data, schema)
    assert input_data == expected_data


@pytest.mark.parametrize(
    ("input_data", "expected_data"),
    (
        (
            {"Product name": "GiftBox", "Condition": "11", "Status Change Date": "Jul 29, 2022", "dataEndTime": "2022-07-31"},
            {"Product name": "GiftBox", "Condition": "11", "Status Change Date": "2022-07-29", "dataEndTime": "2022-07-31"},
        ),
        (
            {"Product name": "GiftBox", "Condition": "11", "Status Change Date": "", "dataEndTime": "2022-07-31"},
            {"Product name": "GiftBox", "Condition": "11", "Status Change Date": "", "dataEndTime": "2022-07-31"},
        ),
    ),
)
def test_transform_merchant_fyp_reports(input_data, expected_data):
    transformer = MerchantListingsFypReportTypeTransformer()
    schema = get_stream_by_name("GET_MERCHANTS_LISTINGS_FYP_REPORT", config().build()).get_json_schema()
    transformer.transform(input_data, schema)
    assert input_data == expected_data


@pytest.mark.parametrize(
    ("input_data", "expected_data"),
    (
        ({"Date": "07/29/2022", "dataEndTime": "2022-07-31"}, {"Date": "2022-07-29", "dataEndTime": "2022-07-31"}),
        ({"Date": "7/29/2022", "dataEndTime": "2022-07-31"}, {"Date": "2022-07-29", "dataEndTime": "2022-07-31"}),
        ({"Date": "07/2022", "dataEndTime": "2022-07-31"}, {"Date": "2022-07-01", "dataEndTime": "2022-07-31"}),
        ({"Date": "7/2022", "dataEndTime": "2022-07-31"}, {"Date": "2022-07-01", "dataEndTime": "2022-07-31"}),
        ({"Date": "", "dataEndTime": "2022-07-31"}, {"Date": "", "dataEndTime": "2022-07-31"}),
    ),
)
def test_transform_ledger_reports(input_data, expected_data):
    transformer = LedgerDetailedViewReportsTypeTransformer()
    schema = get_stream_by_name("GET_LEDGER_DETAIL_VIEW_DATA", config().build()).get_json_schema()
    transformer.transform(input_data, schema)
    assert input_data == expected_data


@pytest.mark.parametrize(
    ("input_data", "expected_data"),
    (
        (
            {"posted-date-time": "2023-11-09T18:44:35+00:00", "dataEndTime": "2022-07-31"},
            {"posted-date-time": "2023-11-09T18:44:35+00:00", "dataEndTime": "2022-07-31"},
        ),
        ({"posted-date": "", "dataEndTime": "2022-07-31"}, {"posted-date": None, "dataEndTime": "2022-07-31"}),
        ({"posted-date": "2026-09-14", "dataEndTime": "2022-07-31"}, {"posted-date": "2026-09-14", "dataEndTime": "2022-07-31"}),
        (
            {
                "settlement-start-date": "2026-09-14 22:51:31 UTC",
                "deposit-date": "2026-10-14 22:51:31 UTC",
                "posted-date-time": "2026-09-15 00:06:35 UTC",
                "dataEndTime": "2022-07-31",
            },
            {
                "settlement-start-date": "2026-09-14T22:51:31+00:00",
                "deposit-date": "2026-10-14T22:51:31+00:00",
                "posted-date-time": "2026-09-15T00:06:35+00:00",
                "dataEndTime": "2022-07-31",
            },
        ),
        ({"posted-date-time": "", "dataEndTime": "2022-07-31"}, {"posted-date-time": None, "dataEndTime": "2022-07-31"}),
        (
            {
                "settlement-start-date": "14.09.2026 22:51:31 UTC",
                "settlement-end-date": "13.10.2026 22:51:31 UTC",
                "deposit-date": "14.10.2026 22:51:31 UTC",
                "posted-date": "05.09.2026",
                "posted-date-time": "05.09.2026 00:06:35 UTC",
                "dataEndTime": "2022-07-31",
                "order-id": "06.09.2026",
            },
            {
                "settlement-start-date": "2026-09-14T22:51:31Z",
                "settlement-end-date": "2026-10-13T22:51:31Z",
                "deposit-date": "2026-10-14T22:51:31Z",
                "posted-date": "2026-09-05",
                "posted-date-time": "2026-09-05T00:06:35Z",
                "dataEndTime": "2022-07-31",
                "order-id": "06.09.2026",
            },
        ),
        (
            {"posted-date": "31.02.2026", "posted-date-time": "31.02.2026 00:06:35 UTC"},
            {"posted-date": "31.02.2026", "posted-date-time": "31.02.2026 00:06:35 UTC"},
        ),
    ),
)
def test_transform_settlement_reports(report_init_kwargs, input_data, expected_data):
    transformer = FlatFileSettlementV2ReportsTypeTransformer()
    schema = get_stream_by_name("GET_V2_SETTLEMENT_REPORT_DATA_FLAT_FILE_V2", config().build()).get_json_schema()
    transformer.transform(input_data, schema)
    assert input_data == expected_data
