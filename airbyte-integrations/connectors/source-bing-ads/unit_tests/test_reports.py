#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import pytest
from conftest import create_zip_from_csv, find_stream, get_source
from freezegun import freeze_time

from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.state_builder import StateBuilder


TEST_CONFIG = {
    "developer_token": "developer_token",
    "client_id": "client_id",
    "refresh_token": "refresh_token",
    "reports_start_date": "2020-01-01",
    "tenant_id": "common",
}


@freeze_time("2024-01-01")
@pytest.mark.parametrize(
    "stream_name",
    [
        "ad_performance_report_daily",
        "ad_performance_report_weekly",
        "ad_performance_report_monthly",
        "age_gender_audience_report_daily",
        "age_gender_audience_report_weekly",
        "age_gender_audience_report_monthly",
        "account_impression_performance_report_daily",
        "account_impression_performance_report_weekly",
        "account_impression_performance_report_monthly",
        "account_performance_report_daily",
        "account_performance_report_weekly",
        "account_performance_report_monthly",
        "audience_performance_report_daily",
        "audience_performance_report_weekly",
        "audience_performance_report_monthly",
        "keyword_performance_report_daily",
        "keyword_performance_report_weekly",
        "keyword_performance_report_monthly",
        "ad_group_performance_report_daily",
        "ad_group_performance_report_weekly",
        "ad_group_performance_report_monthly",
        "ad_group_impression_performance_report_daily",
        "ad_group_impression_performance_report_weekly",
        "ad_group_impression_performance_report_monthly",
        "campaign_performance_report_daily",
        "campaign_performance_report_weekly",
        "campaign_performance_report_monthly",
        "campaign_impression_performance_report_daily",
        "campaign_impression_performance_report_weekly",
        "campaign_impression_performance_report_monthly",
        "geographic_performance_report_daily",
        "geographic_performance_report_weekly",
        "geographic_performance_report_monthly",
        "goals_and_funnels_report_daily",
        "goals_and_funnels_report_weekly",
        "goals_and_funnels_report_monthly",
        "product_dimension_performance_report_daily",
        "product_dimension_performance_report_weekly",
        "product_dimension_performance_report_monthly",
        "product_search_query_performance_report_daily",
        "product_search_query_performance_report_weekly",
        "product_search_query_performance_report_monthly",
        "search_query_performance_report_daily",
        "search_query_performance_report_weekly",
        "search_query_performance_report_monthly",
        "user_location_performance_report_daily",
        "user_location_performance_report_weekly",
        "user_location_performance_report_monthly",
    ],
)
def test_get_updated_state_new_state_daily_weekly_monthly(stream_name, mock_auth_token, mock_user_query, mock_account_query, requests_mock):
    requests_mock.post(
        "https://reporting.api.bingads.microsoft.com/Reporting/v13/GenerateReport/Submit",
        status_code=200,
        json={"ReportRequestId": "thisisthereport_requestid"},
    )
    requests_mock.post(
        "https://reporting.api.bingads.microsoft.com/Reporting/v13/GenerateReport/Poll",
        status_code=200,
        json={
            "ReportRequestStatus": {
                "Status": "Success",
                "ReportDownloadUrl": "https://bingadsappsstorageprod.blob.core.windows.net:443/download-url",
            }
        },
    )
    requests_mock.get(
        "https://bingadsappsstorageprod.blob.core.windows.net:443/download-url",
        status_code=200,
        content=create_zip_from_csv("report_base_data"),
    )

    stream_state = {"1": {"TimePeriod": "2020-01-01"}}
    state = StateBuilder().with_stream_state(stream_name, stream_state).build()
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
    source = get_source(TEST_CONFIG, state)
    output = read(source, TEST_CONFIG, catalog, state)

    updated_state = output.most_recent_state.stream_state.state["TimePeriod"]
    assert updated_state == "2023-01-01"


def test_get_report_record_timestamp_without_aggregation(config, mock_user_query, mock_auth_token):
    stream_report = find_stream("budget_summary_report", config)
    record = {"Date": "08/13/2024"}
    expected_record = {"Date": "2024-08-13"}
    transformed_record = list(
        stream_report.retriever.record_selector.filter_and_transform(all_data=[record], stream_state={}, stream_slice={}, records_schema={})
    )[0]
    assert transformed_record["Date"] == expected_record["Date"]


def _primary_key(stream):
    """Source-defined primary key as a flat list of field names.

    Read through the catalog because CDK 7 `DefaultStream` has no `primary_key` attribute.
    """
    return [path[0] for path in stream.as_airbyte_stream().source_defined_primary_key or []]


def test_search_query_performance_primary_key_distinguishes_rows_by_all_requested_dimensions(config):
    stream = find_stream("search_query_performance_report_daily", config)
    primary_key = _primary_key(stream)
    assert primary_key == [
        "TimePeriod",
        "CustomerId",
        "AccountId",
        "CampaignId",
        "AdGroupId",
        "AdId",
        "AdGroupCriterionId",
        "KeywordId",
        "Keyword",
        "SearchQuery",
        "AdType",
        "CampaignType",
        "Language",
        "Network",
        "DeviceType",
        "DeviceOS",
        "BidMatchType",
        "DeliveredMatchType",
        "TopVsOther",
        "DestinationUrl",
        "Goal",
        "GoalType",
    ]
    record = {
        "TimePeriod": "2025-01-01",
        "CustomerId": "111111",
        "AccountId": "222222",
        "CampaignId": "333333",
        "AdGroupId": "444444",
        "AdId": "555555",
        "AdGroupCriterionId": "666666",
        "KeywordId": "777777",
        "Keyword": "airbyte",
        "SearchQuery": "airbyte cloud",
        "AdType": "ExpandedText",
        "CampaignType": "Search",
        "Language": "English",
        "Network": "OwnedAndOperatedAndSyndicatedSearch",
        "DeviceType": "Computer",
        "DeviceOS": "Windows",
        "BidMatchType": "Exact",
        "DeliveredMatchType": "Exact",
        "TopVsOther": "Top",
        "DestinationUrl": "https://airbyte.example/landing-a",
        "Goal": "Signup",
        "GoalType": "Url",
    }
    duplicate_old_key_record = {
        **record,
        "CustomerId": "111112",
        "AdGroupId": "444445",
        "AdId": "555556",
        "AdGroupCriterionId": "666667",
        "KeywordId": "777778",
        "Network": "Content",
        "BidMatchType": "Phrase",
        "DestinationUrl": "https://airbyte.example/landing-b",
        "Goal": "Trial",
        "GoalType": "Event",
    }

    assert tuple(record[field] for field in primary_key) != tuple(duplicate_old_key_record[field] for field in primary_key)


# Advertiser-editable settings that Microsoft reports at their current value. An edit changes
# them on every lookback day that is re-pulled, so having them in the primary key made append+dedup
# keep both the pre-edit and post-edit rows. See https://github.com/airbytehq/oncall/issues/14022.
REMOVED_PRIMARY_KEY_COLUMNS = {
    "campaign_performance_report": {"CustomParameters"},
    "ad_group_performance_report": {"CustomParameters"},
    "ad_group_impression_performance_report": {"CustomParameters"},
    "keyword_performance_report": {"CustomParameters", "BidStrategyType"},
}

# Columns that can come from a lower level than the report's key (for example, a keyword's URL or
# custom parameters in a report keyed by AdId), so they may split rows within one report. They stay
# in the key until there is evidence that removing them can't merge distinct rows (oncall 12253).
RETAINED_PRIMARY_KEY_COLUMNS = {
    "campaign_performance_report": {"BudgetName", "CampaignLabels"},
    "keyword_performance_report": {"DestinationUrl", "FinalUrlSuffix", "KeywordLabels"},
    "ad_performance_report": {"CustomParameters", "DestinationUrl", "AdDescription", "AdDescription2"},
    "search_query_performance_report": {"DestinationUrl"},
    "product_search_query_performance_report": {"DestinationUrl"},
}


@pytest.mark.parametrize(
    "report, stream_name",
    [
        (report, f"{report}_{aggregation}")
        for report in REMOVED_PRIMARY_KEY_COLUMNS
        for aggregation in ("hourly", "daily", "weekly", "monthly")
    ],
)
def test_report_primary_key_excludes_editable_settings(config, report, stream_name):
    primary_key = _primary_key(find_stream(stream_name, config))
    assert primary_key
    assert not REMOVED_PRIMARY_KEY_COLUMNS[report] & set(primary_key)


@pytest.mark.parametrize(
    "report, stream_name",
    [
        (report, f"{report}_{aggregation}")
        for report in RETAINED_PRIMARY_KEY_COLUMNS
        for aggregation in ("hourly", "daily", "weekly", "monthly")
    ],
)
def test_report_primary_key_keeps_columns_that_may_split_rows(config, report, stream_name):
    primary_key = _primary_key(find_stream(stream_name, config))
    assert RETAINED_PRIMARY_KEY_COLUMNS[report] <= set(primary_key)


@pytest.mark.parametrize(
    "stream_name, edited_columns",
    [
        ("campaign_performance_report_daily", {"CustomParameters": "{_promo}=winter"}),
        ("keyword_performance_report_daily", {"BidStrategyType": "MaxClicks", "CustomParameters": "{_promo}=winter"}),
    ],
)
def test_report_rows_dedupe_after_editable_setting_changes(config, stream_name, edited_columns):
    """Re-pulling a lookback day after an edit must produce the same key as the original row."""
    primary_key = _primary_key(find_stream(stream_name, config))
    first_sync_row = {field: f"{field}-value" for field in primary_key}
    first_sync_row.update({"CustomParameters": "{_promo}=fall", "BidStrategyType": "MaxConversions"})
    resynced_row_after_edit = {**first_sync_row, **edited_columns}
    other_segment_row = {**first_sync_row, "DeviceType": "other-device"}

    def key(row):
        return tuple(row[field] for field in primary_key)

    assert "DeviceType" in primary_key
    assert key(resynced_row_after_edit) == key(first_sync_row)
    assert key(other_segment_row) != key(first_sync_row)


@freeze_time("2024-01-01")
@pytest.mark.parametrize(
    "stream_name",
    (
        "ad_performance_report_hourly",
        "age_gender_audience_report_hourly",
        "account_impression_performance_report_hourly",
        "account_performance_report_hourly",
        "audience_performance_report_hourly",
        "keyword_performance_report_hourly",
        "ad_group_performance_report_hourly",
        "ad_group_impression_performance_report_hourly",
        "campaign_performance_report_hourly",
        "campaign_impression_performance_report_hourly",
        "geographic_performance_report_hourly",
        "goals_and_funnels_report_hourly",
        "product_dimension_performance_report_hourly",
        "product_search_query_performance_report_hourly",
        "search_query_performance_report_hourly",
        "user_location_performance_report_hourly",
    ),
)
def test_get_report_record_timestamp_hourly(stream_name, mock_auth_token, mock_user_query, mock_account_query, requests_mock):
    requests_mock.post(
        "https://reporting.api.bingads.microsoft.com/Reporting/v13/GenerateReport/Submit",
        status_code=200,
        json={"ReportRequestId": "thisisthereport_requestid"},
    )
    requests_mock.post(
        "https://reporting.api.bingads.microsoft.com/Reporting/v13/GenerateReport/Poll",
        status_code=200,
        json={
            "ReportRequestStatus": {
                "Status": "Success",
                "ReportDownloadUrl": "https://bingadsappsstorageprod.blob.core.windows.net:443/download-url",
            }
        },
    )
    requests_mock.get(
        "https://bingadsappsstorageprod.blob.core.windows.net:443/download-url",
        status_code=200,
        content=create_zip_from_csv("report_base_data_hourly"),
    )
    stream_state = {"1": {"TimePeriod": "2020-01-01T10:00:00+00:00"}}
    state = StateBuilder().with_stream_state(stream_name, stream_state).build()
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
    source = get_source(TEST_CONFIG, state)
    output = read(source, TEST_CONFIG, catalog, state)
    assert "2023-01-01T15:00:00+00:00" == output.records[0].record.data["TimePeriod"]


@pytest.mark.parametrize(
    "test_name,config,custom_report_config,expected_name",
    [
        (
            "camel_case_conversion_enabled_by_default",
            {},  # Default config with no disable flag at custom report level
            {"name": "MyCustomReport"},
            "my_custom_report",
        ),
        (
            "camel_case_conversion_enabled_explicitly",
            {},
            {"name": "CampaignPerformanceDaily", "disable_custom_report_names_camel_to_snake_conversion": False},
            "campaign_performance_daily",
        ),
        (
            "camel_case_conversion_disabled",
            {},
            {"name": "MyExactReportName", "disable_custom_report_names_camel_to_snake_conversion": True},
            "MyExactReportName",
        ),
        (
            "snake_case_unchanged_when_enabled",
            {},
            {"name": "already_snake_case"},
            "already_snake_case",
        ),
        (
            "snake_case_unchanged_when_disabled",
            {},
            {"name": "already_snake_case", "disable_custom_report_names_camel_to_snake_conversion": True},
            "already_snake_case",
        ),
        (
            "complex_camel_case_conversion_enabled",
            {},
            {"name": "MyVeryComplexReportNameWithManyWords"},
            "my_very_complex_report_name_with_many_words",
        ),
        (
            "complex_camel_case_conversion_disabled",
            {},
            {"name": "MyVeryComplexReportNameWithManyWords", "disable_custom_report_names_camel_to_snake_conversion": True},
            "MyVeryComplexReportNameWithManyWords",
        ),
        (
            "single_word_unchanged",
            {},
            {"name": "report"},
            "report",
        ),
        (
            "single_capital_word_converted",
            {},
            {"name": "Report"},
            "report",
        ),
        (
            "single_capital_word_unchanged_when_disabled",
            {},
            {"name": "Report", "disable_custom_report_names_camel_to_snake_conversion": True},
            "Report",
        ),
    ],
)
def test_custom_report_name_conversion(test_name, config, custom_report_config, expected_name):
    """Test that custom report name conversion works correctly based on configuration."""
    # Base custom report configuration with required fields
    base_custom_report = {
        "reporting_object": "AccountPerformanceReportRequest",
        "report_columns": ["AccountId", "AccountName", "Impressions", "Clicks"],
        "report_aggregation": "Daily",
    }

    # Merge the test-specific config with the base config
    custom_report = {**base_custom_report, **custom_report_config}

    # Create the full config with custom_reports
    full_config = {**TEST_CONFIG, **config, "custom_reports": [custom_report]}

    # Get the source and its streams
    source = get_source(full_config)
    streams = source.streams(config=full_config)

    # Find the custom report stream by checking all stream names
    custom_stream = None
    for stream in streams:
        # Custom report streams should have the expected name
        if stream.name == expected_name:
            custom_stream = stream
            break

    assert (
        custom_stream is not None
    ), f"Expected custom report stream '{expected_name}' not found. Available streams: {[s.name for s in streams]}"
    assert custom_stream.name == expected_name


REPORT_SUBMIT_URL = "https://reporting.api.bingads.microsoft.com/Reporting/v13/GenerateReport/Submit"
ACCOUNT_NOT_AUTHORIZED_MESSAGE = (
    "The authenticated Bing Ads user lacks access to at least one account in the report request "
    "(error 2003, AccountNotAuthorized). Grant that user access to the account in Microsoft Advertising."
)
# The fault body the Reporting API sends with HTTP 400: the cause is in OperationErrors[].Code.
ACCOUNT_NOT_AUTHORIZED_FAULT = {
    "OperationErrors": [
        {
            "Code": 2003,
            "ErrorCode": "AccountNotAuthorized",
            "Details": "",
            "Message": (
                "The specified report request contains at least one account which you have insufficient privileges to access. "
                "Please submit a report request for accounts that you are authorized to access."
            ),
        }
    ],
    "BatchErrors": [],
    "TrackingId": "00000000-0000-0000-0000-000000000000",
    "Type": "ApiFaultDetail",
}
REQUIRED_COLUMNS_FAULT = {
    "OperationErrors": [
        {
            "Code": 2015,
            "ErrorCode": "ReportingServiceRequiredColumnsNotSelected",
            "Details": "",
            "Message": "The list of columns to include in the report must contain all required columns.",
        }
    ],
    "BatchErrors": [],
    "TrackingId": "00000000-0000-0000-0000-000000000000",
    "Type": "ApiFaultDetail",
}


def _read_errors(requests_mock, config, stream_name, fault):
    requests_mock.post(REPORT_SUBMIT_URL, status_code=400, json=fault)
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
    output = read(get_source(config), config, catalog)
    assert output.errors, "Expected error trace messages but got none"
    return [message.trace.error for message in output.errors]


@freeze_time("2024-01-01")
def test_report_account_not_authorized_is_config_error(mock_auth_token, mock_user_query, mock_account_query, requests_mock):
    errors = _read_errors(requests_mock, TEST_CONFIG, "account_performance_report_daily", ACCOUNT_NOT_AUTHORIZED_FAULT)

    assert errors[0].failure_type == FailureType.config_error
    assert errors[0].message == ACCOUNT_NOT_AUTHORIZED_MESSAGE


@freeze_time("2024-01-01")
def test_report_other_bad_request_stays_system_error(mock_auth_token, mock_user_query, mock_account_query, requests_mock):
    errors = _read_errors(requests_mock, TEST_CONFIG, "account_performance_report_daily", REQUIRED_COLUMNS_FAULT)

    assert all(error.message != ACCOUNT_NOT_AUTHORIZED_MESSAGE for error in errors)
    assert any(error.failure_type == FailureType.system_error and "Bad request" in error.message for error in errors)


@freeze_time("2024-01-01")
@pytest.mark.parametrize(
    "fault,expected_message_start",
    [
        pytest.param(ACCOUNT_NOT_AUTHORIZED_FAULT, ACCOUNT_NOT_AUTHORIZED_MESSAGE, id="account_not_authorized"),
        pytest.param(REQUIRED_COLUMNS_FAULT, "Reporting Columns are invalid.", id="other_bad_request_keeps_invalid_columns_message"),
    ],
)
def test_custom_report_bad_request_messages(
    fault, expected_message_start, mock_auth_token, mock_user_query, mock_account_query, requests_mock
):
    custom_report = {
        "name": "custom_account_report",
        "reporting_object": "AccountPerformanceReportRequest",
        "report_columns": ["AccountId", "TimePeriod", "Impressions"],
        "report_aggregation": "Daily",
    }
    config = {**TEST_CONFIG, "custom_reports": [custom_report]}
    errors = _read_errors(requests_mock, config, custom_report["name"], fault)

    assert errors[0].failure_type == FailureType.config_error
    assert errors[0].message.startswith(expected_message_start)
