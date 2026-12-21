#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import copy
import json
from typing import Any, Dict, Mapping, Set, Tuple

import pytest
from components import CustomReportsValidationStrategy
from freezegun import freeze_time

from airbyte_cdk.models import FailureType
from airbyte_cdk.utils.traced_exception import AirbyteTracedException

from .conftest import get_source


FROZEN_NOW = "2024-06-15T12:00:00Z"
# With time frozen at FROZEN_NOW: the default (913 days), PRODUCT_ITEM (91 days) and HOUR (2 days) windows.
DEFAULT_WINDOW_START = "2021-12-15"
PRODUCT_ITEM_WINDOW_START = "2024-03-16"
HOUR_WINDOW_START = "2024-06-13"

COLUMNS = ["SPEND_IN_DOLLAR", "IMPRESSION_1"]
STATUS_FIELDS = ("campaign_statuses", "ad_group_statuses", "ad_statuses")
WINDOW_DAY_FIELDS = ("click_window_days", "engagement_window_days", "view_window_days")

# Harmless delimiter and punctuation text. Each one must come out of the mappings unchanged.
PROBES = [
    pytest.param("'", id="single_quote"),
    pytest.param('"', id="double_quote"),
    pytest.param("'x'", id="single_quoted_word"),
    pytest.param('"x"', id="double_quoted_word"),
    pytest.param("[x]", id="brackets"),
    pytest.param("[1, 2]", id="bracketed_numbers"),
    pytest.param("{", id="opening_brace"),
    pytest.param("}", id="closing_brace"),
    pytest.param("{a: b}", id="braces_with_colon"),
    pytest.param("a, b", id="comma"),
    pytest.param("a #b", id="hash"),
    pytest.param("a: b", id="colon_space"),
    pytest.param("a\nb", id="newline"),
    pytest.param("- a", id="dash_space"),
    pytest.param("x ", id="trailing_space"),
    pytest.param("null", id="null_word"),
    pytest.param("1", id="digit"),
]
# Braces and backslashes are left out: the validation rejects them in a report name.
NAME_PROBES = [
    pytest.param("'", id="single_quote"),
    pytest.param('"', id="double_quote"),
    pytest.param("'x'", id="single_quoted_word"),
    pytest.param('"x"', id="double_quoted_word"),
    pytest.param("[x]", id="brackets"),
    pytest.param("[1, 2]", id="bracketed_numbers"),
    pytest.param("a, b", id="comma"),
    pytest.param("a #b", id="hash"),
    pytest.param("a: b", id="colon_space"),
    pytest.param("a\nb", id="newline"),
    pytest.param("- a", id="dash_space"),
    pytest.param("x ", id="trailing_space"),
]
TEMPLATE_OPENERS = [
    pytest.param("a {{ b", id="expression_opener"),
    pytest.param("a {% b", id="statement_opener"),
    pytest.param("a {# b", id="comment_opener"),
]


def _config(*reports: Mapping[str, Any]) -> Mapping[str, Any]:
    return {
        "client_id": "test_client_id",
        "client_secret": "test_client_secret",
        "refresh_token": "test_refresh_token",
        "start_date": "2021-05-07",
        "custom_reports": list(reports),
    }


def _report(**fields: Any) -> Mapping[str, Any]:
    report = {"name": "plain", "level": "ADVERTISER", "granularity": "DAY", "columns": list(COLUMNS)}
    report.update(fields)
    return report


_RESOLVED: Dict[str, Mapping[str, Any]] = {}


def _resolve(report: Mapping[str, Any]) -> Mapping[str, Any]:
    """Resolve one custom report to its stream definition. Builds no component and runs no validation."""
    key = json.dumps(report, sort_keys=True)
    if key not in _RESOLVED:
        with freeze_time(FROZEN_NOW):
            definitions = get_source(_config(report)).dynamic_streams
        assert len(definitions) == 1
        _RESOLVED[key] = definitions[0]
    return copy.deepcopy(_RESOLVED[key])


def _request_body(definition: Mapping[str, Any]) -> Mapping[str, Any]:
    return definition["retriever"]["creation_requester"]["request_body"]["value"]


def _status_router(definition: Mapping[str, Any]) -> Mapping[str, Any]:
    return definition["retriever"]["partition_router"][1]


def _state_migration(definition: Mapping[str, Any]) -> Mapping[str, Any]:
    return definition["state_migrations"][0]


def _status_settings(component: Mapping[str, Any]) -> Mapping[str, Any]:
    return {key: component[key] for key in (*STATUS_FIELDS, "level") if key in component}


def _changed_paths(left: Any, right: Any, path: Tuple[Any, ...] = ()) -> Set[Tuple[Any, ...]]:
    """Paths at which two resolved definitions differ, including a difference in type."""
    if isinstance(left, Mapping) and isinstance(right, Mapping):
        changed: Set[Tuple[Any, ...]] = set()
        for key in set(left) | set(right):
            if key not in left or key not in right:
                changed.add((*path, key))
            else:
                changed |= _changed_paths(left[key], right[key], (*path, key))
        return changed
    if isinstance(left, list) and isinstance(right, list) and len(left) == len(right):
        changed = set()
        for index, (left_item, right_item) in enumerate(zip(left, right)):
            changed |= _changed_paths(left_item, right_item, (*path, index))
        return changed
    return set() if type(left) is type(right) and left == right else {path}


BODY_PATH = ("retriever", "creation_requester", "request_body", "value")
ROUTER_PATH = ("retriever", "partition_router", 1)
MIGRATION_PATH = ("state_migrations", 0)
START_DATETIME_PATH = ("incremental_sync", "start_datetime")


ORDINARY_REPORTS = [
    pytest.param(
        _report(
            name="Full",
            level="PIN_PROMOTION",
            click_window_days=7,
            engagement_window_days=1,
            view_window_days=60,
            conversion_report_time="TIME_OF_CONVERSION",
            attribution_types=["HOUSEHOLD"],
            campaign_statuses=["RUNNING", "PAUSED"],
            ad_group_statuses=["ARCHIVED"],
            ad_statuses=["APPROVED", "DRAFT"],
            start_date="2024-01-01",
        ),
        {
            "name": "custom__full",
            "body": {
                "level": "PIN_PROMOTION",
                "granularity": "DAY",
                "click_window_days": 7,
                "engagement_window_days": 1,
                "view_window_days": 60,
                "conversion_report_time": "TIME_OF_CONVERSION",
                "attribution_types": ["HOUSEHOLD"],
                "columns": COLUMNS,
            },
            "router": {
                "campaign_statuses": ["RUNNING", "PAUSED"],
                "ad_group_statuses": ["ARCHIVED"],
                "ad_statuses": ["APPROVED", "DRAFT"],
                "level": "PIN_PROMOTION",
            },
            "migration": {
                "campaign_statuses": ["RUNNING", "PAUSED"],
                "ad_group_statuses": ["ARCHIVED"],
                "ad_statuses": ["APPROVED", "DRAFT"],
            },
            "start_datetime": "2024-01-01",
            "step": "P185D",
        },
        id="all_fields_set",
    ),
    pytest.param(
        _report(
            name="statuses",
            level="CAMPAIGN",
            campaign_statuses=["RUNNING"],
            ad_group_statuses=["PAUSED", "DRAFT"],
            ad_statuses=["REJECTED"],
        ),
        {
            "name": "custom_statuses",
            "body": {"level": "CAMPAIGN", "granularity": "DAY", "attribution_types": ["INDIVIDUAL", "HOUSEHOLD"], "columns": COLUMNS},
            "router": {
                "campaign_statuses": ["RUNNING"],
                "ad_group_statuses": ["PAUSED", "DRAFT"],
                "ad_statuses": ["REJECTED"],
                "level": "CAMPAIGN",
            },
            "migration": {"campaign_statuses": ["RUNNING"], "ad_group_statuses": ["PAUSED", "DRAFT"], "ad_statuses": ["REJECTED"]},
            "start_datetime": DEFAULT_WINDOW_START,
            "step": "P185D",
        },
        id="status_filters_set",
    ),
    pytest.param(
        _report(name="nulls", campaign_statuses=None, ad_group_statuses=None, ad_statuses=None, click_window_days=None),
        {
            "name": "custom_nulls",
            "body": {
                "level": "ADVERTISER",
                "granularity": "DAY",
                "click_window_days": 30,
                "attribution_types": ["INDIVIDUAL", "HOUSEHOLD"],
                "columns": COLUMNS,
            },
            "router": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": [], "level": "ADVERTISER"},
            "migration": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": []},
            "start_datetime": DEFAULT_WINDOW_START,
            "step": "P185D",
        },
        id="status_filters_null",
    ),
    pytest.param(
        _report(name="required"),
        {
            "name": "custom_required",
            "body": {"level": "ADVERTISER", "granularity": "DAY", "attribution_types": ["INDIVIDUAL", "HOUSEHOLD"], "columns": COLUMNS},
            "router": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": [], "level": "ADVERTISER"},
            "migration": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": []},
            "start_datetime": DEFAULT_WINDOW_START,
            "step": "P185D",
        },
        id="required_fields_only",
    ),
    pytest.param(
        _report(name="zero", click_window_days=0, engagement_window_days=0, view_window_days=0),
        {
            "name": "custom_zero",
            "body": {
                "level": "ADVERTISER",
                "granularity": "DAY",
                "click_window_days": 0,
                "engagement_window_days": 0,
                "view_window_days": 0,
                "attribution_types": ["INDIVIDUAL", "HOUSEHOLD"],
                "columns": COLUMNS,
            },
            "router": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": [], "level": "ADVERTISER"},
            "migration": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": []},
            "start_datetime": DEFAULT_WINDOW_START,
            "step": "P185D",
        },
        id="window_days_zero",
    ),
    pytest.param(
        _report(name="hourly", granularity="HOUR", start_date="2024-01-01"),
        {
            "name": "custom_hourly",
            "body": {"level": "ADVERTISER", "granularity": "HOUR", "attribution_types": ["INDIVIDUAL", "HOUSEHOLD"], "columns": COLUMNS},
            "router": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": [], "level": "ADVERTISER"},
            "migration": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": []},
            "start_datetime": HOUR_WINDOW_START,
            "step": "P2D",
        },
        id="hour_granularity",
    ),
    pytest.param(
        _report(name="items", level="PRODUCT_ITEM", start_date="2024-05-01"),
        {
            "name": "custom_items",
            "body": {"level": "PRODUCT_ITEM", "granularity": "DAY", "attribution_types": ["INDIVIDUAL", "HOUSEHOLD"], "columns": COLUMNS},
            "router": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": [], "level": "PRODUCT_ITEM"},
            "migration": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": []},
            "start_datetime": "2024-05-01",
            "step": "P31D",
        },
        id="product_item_level",
    ),
    pytest.param(
        _report(name="items_default", level="PRODUCT_ITEM"),
        {
            "name": "custom_items_default",
            "body": {"level": "PRODUCT_ITEM", "granularity": "DAY", "attribution_types": ["INDIVIDUAL", "HOUSEHOLD"], "columns": COLUMNS},
            "router": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": [], "level": "PRODUCT_ITEM"},
            "migration": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": []},
            "start_datetime": PRODUCT_ITEM_WINDOW_START,
            "step": "P31D",
        },
        id="product_item_level_default_start",
    ),
    pytest.param(
        _report(name="legacy", click_window_days=[30], engagement_window_days=[7], view_window_days=[1]),
        {
            "name": "custom_legacy",
            "body": {
                "level": "ADVERTISER",
                "granularity": "DAY",
                "click_window_days": 30,
                "engagement_window_days": 7,
                "view_window_days": 1,
                "attribution_types": ["INDIVIDUAL", "HOUSEHOLD"],
                "columns": COLUMNS,
            },
            "router": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": [], "level": "ADVERTISER"},
            "migration": {"campaign_statuses": [], "ad_group_statuses": [], "ad_statuses": []},
            "start_datetime": DEFAULT_WINDOW_START,
            "step": "P185D",
        },
        id="legacy_window_day_arrays",
    ),
]

# Request body keys that a mapping writes. A key missing from the expectation must resolve to None, or stay as the template's own text.
MAPPED_BODY_KEYS = ("level", "granularity", *WINDOW_DAY_FIELDS, "conversion_report_time", "attribution_types", "columns")
TEMPLATE_CONVERSION_REPORT_TIME = "{{ components_values['conversion_report_time'] }}"


@pytest.mark.parametrize("report, expected", ORDINARY_REPORTS)
def test_ordinary_report_resolves_to_expected_definition(report, expected):
    definition = _resolve(report)
    body = _request_body(definition)

    assert definition["name"] == expected["name"]
    for key in MAPPED_BODY_KEYS:
        if key in expected["body"]:
            assert body[key] == expected["body"][key]
            assert type(body[key]) is type(expected["body"][key])
        elif key == "conversion_report_time":
            assert body[key] == TEMPLATE_CONVERSION_REPORT_TIME
        else:
            assert body[key] is None
    assert _status_settings(_status_router(definition)) == expected["router"]
    assert _status_settings(_state_migration(definition)) == expected["migration"]
    assert definition["incremental_sync"]["start_datetime"] == expected["start_datetime"]
    assert definition["incremental_sync"]["step"] == expected["step"]


@pytest.mark.parametrize("probe", PROBES)
def test_level_resolves_to_the_configured_string(probe):
    baseline = _resolve(_report())
    definition = _resolve(_report(level=probe))

    assert _request_body(definition)["level"] == probe
    assert _status_router(definition)["level"] == probe
    assert _changed_paths(baseline, definition) == {(*BODY_PATH, "level"), (*ROUTER_PATH, "level")}


@pytest.mark.parametrize("probe", PROBES)
def test_granularity_resolves_to_the_configured_string(probe):
    baseline = _resolve(_report())
    definition = _resolve(_report(granularity=probe))

    assert _request_body(definition)["granularity"] == probe
    assert _changed_paths(baseline, definition) == {(*BODY_PATH, "granularity")}


@pytest.mark.parametrize("probe", PROBES)
def test_conversion_report_time_resolves_to_the_configured_string(probe):
    baseline = _resolve(_report(conversion_report_time="TIME_OF_AD_ACTION"))
    definition = _resolve(_report(conversion_report_time=probe))

    assert _request_body(definition)["conversion_report_time"] == probe
    assert _changed_paths(baseline, definition) == {(*BODY_PATH, "conversion_report_time")}


@pytest.mark.parametrize("probe", PROBES)
@pytest.mark.parametrize("field", ["attribution_types", "columns"])
def test_request_body_list_keeps_only_its_strings(field, probe):
    baseline = _resolve(_report(**{field: ["plain"]}))
    definition = _resolve(_report(**{field: [probe, 7, {"key": "value"}]}))

    assert _request_body(definition)[field] == [probe]
    expected_paths = {(*BODY_PATH, field, 0)}
    if field == "columns":
        # The status router also receives the columns, to report a custom report left with no columns.
        assert _status_router(definition)[field] == [probe]
        expected_paths.add((*ROUTER_PATH, field, 0))
    assert _changed_paths(baseline, definition) == expected_paths


@pytest.mark.parametrize("probe", PROBES)
@pytest.mark.parametrize("field", STATUS_FIELDS)
def test_status_list_keeps_only_its_strings_everywhere_it_is_written(field, probe):
    baseline = _resolve(_report(**{field: ["plain"]}))
    definition = _resolve(_report(**{field: [probe, 7, {"key": "value"}]}))

    assert _status_router(definition)[field] == [probe]
    assert _state_migration(definition)[field] == [probe]
    assert _changed_paths(baseline, definition) == {(*ROUTER_PATH, field, 0), (*MIGRATION_PATH, field, 0)}


@pytest.mark.parametrize("probe", PROBES)
@pytest.mark.parametrize("field", WINDOW_DAY_FIELDS)
def test_window_days_that_is_not_a_number_is_left_out(field, probe):
    baseline = _resolve(_report())
    definition = _resolve(_report(**{field: probe}))

    assert _request_body(definition)[field] is None
    assert _changed_paths(baseline, definition) == set()


@pytest.mark.parametrize("probe", PROBES)
@pytest.mark.parametrize(
    "report_fields, window_start",
    [
        pytest.param({}, DEFAULT_WINDOW_START, id="default_window"),
        pytest.param({"level": "PRODUCT_ITEM"}, PRODUCT_ITEM_WINDOW_START, id="product_item_window"),
        pytest.param({"granularity": "HOUR"}, HOUR_WINDOW_START, id="hour_window"),
    ],
)
def test_start_date_resolves_to_the_configured_string_or_the_window_start(report_fields, window_start, probe):
    baseline = _resolve(_report(**report_fields))
    definition = _resolve(_report(start_date=probe, **report_fields))

    start_datetime = definition["incremental_sync"]["start_datetime"]
    assert type(start_datetime) is str
    assert start_datetime in (probe, window_start)
    assert _changed_paths(baseline, definition) <= {START_DATETIME_PATH}


@pytest.mark.parametrize("probe", NAME_PROBES)
def test_name_only_changes_the_stream_name(probe):
    baseline = _resolve(_report())
    try:
        definition = _resolve(_report(name=probe))
    except ValueError:
        # The name did not resolve to a string, so no definition is returned at all.
        return

    assert type(definition["name"]) is str
    # The status router keeps the configured name as is, to name the report in its error message.
    assert _status_router(definition)["report_name"] == probe
    assert _changed_paths(baseline, definition) <= {("name",), (*ROUTER_PATH, "report_name")}


@pytest.mark.parametrize(
    "report_name, stream_name",
    [
        pytest.param("Report #1", "custom__report", id="hash"),
        pytest.param("Weekly ", "custom__weekly", id="trailing_space"),
        pytest.param("Weekly Spend", "custom__weekly _spend", id="two_words"),
        pytest.param("Café weekly", "custom__café weekly", id="accent"),
        pytest.param("2024", "custom_2024", id="digits"),
        pytest.param("Launch 🚀", "custom__launch 🚀", id="emoji"),
        pytest.param("weekly_spend", "custom_weekly_spend", id="snake_case"),
    ],
)
def test_resolved_stream_names_are_pinned(report_name, stream_name):
    assert _resolve(_report(name=report_name))["name"] == stream_name


def _assert_rejected(config: Mapping[str, Any], position: str, value: str) -> None:
    with pytest.raises(AirbyteTracedException) as error:
        get_source(config).streams(config)

    assert error.value.failure_type == FailureType.config_error
    assert position in error.value.message
    assert value not in error.value.message
    assert value not in (error.value.internal_message or "")


@pytest.mark.parametrize(
    "name",
    [
        *TEMPLATE_OPENERS,
        pytest.param("a { b", id="opening_brace"),
        pytest.param("a \\ b", id="backslash"),
    ],
)
def test_report_name_with_a_brace_or_backslash_is_rejected_before_streams_are_built(name):
    config = _config(_report(), _report(name=name))

    _assert_rejected(config, "custom_reports[1].name", name)


@pytest.mark.parametrize("value", TEMPLATE_OPENERS)
@pytest.mark.parametrize(
    "field, wrap, position",
    [
        pytest.param("level", lambda value: value, "custom_reports[0].level", id="level"),
        pytest.param("granularity", lambda value: value, "custom_reports[0].granularity", id="granularity"),
        pytest.param(
            "conversion_report_time", lambda value: value, "custom_reports[0].conversion_report_time", id="conversion_report_time"
        ),
        pytest.param("start_date", lambda value: value, "custom_reports[0].start_date", id="start_date"),
        pytest.param("click_window_days", lambda value: value, "custom_reports[0].click_window_days", id="click_window_days"),
        pytest.param(
            "engagement_window_days", lambda value: value, "custom_reports[0].engagement_window_days", id="engagement_window_days"
        ),
        pytest.param("view_window_days", lambda value: value, "custom_reports[0].view_window_days", id="view_window_days"),
        pytest.param("columns", lambda value: ["plain", value], "custom_reports[0].columns[1]", id="columns"),
        pytest.param("attribution_types", lambda value: [value], "custom_reports[0].attribution_types[0]", id="attribution_types"),
        pytest.param("campaign_statuses", lambda value: [value], "custom_reports[0].campaign_statuses[0]", id="campaign_statuses"),
        pytest.param("ad_group_statuses", lambda value: [value], "custom_reports[0].ad_group_statuses[0]", id="ad_group_statuses"),
        pytest.param("ad_statuses", lambda value: ["plain", "plain", value], "custom_reports[0].ad_statuses[2]", id="ad_statuses"),
    ],
)
def test_template_syntax_in_any_other_field_is_rejected_before_streams_are_built(field, wrap, position, value):
    config = _config(_report(**{field: wrap(value)}))

    _assert_rejected(config, position, value)


@pytest.mark.parametrize("value", TEMPLATE_OPENERS)
@pytest.mark.parametrize(
    "reports, position",
    [
        pytest.param(lambda value: [{"columns": [["plain", [value]]]}], "custom_reports[0].columns[0][1][0]", id="nested_list"),
        pytest.param(lambda value: [{"columns": {"outer": {"inner": value}}}], "custom_reports[0].columns", id="nested_mapping_value"),
        pytest.param(lambda value: [{"columns": [{"outer": [value]}]}], "custom_reports[0].columns[0][0]", id="list_in_mapping_in_list"),
        pytest.param(lambda value: [{"columns": {value: "plain"}}], "custom_reports[0].columns", id="nested_mapping_key"),
        pytest.param(lambda value: [{"name": "plain"}, {value: "plain"}], "custom_reports[1]", id="report_key"),
        pytest.param(lambda value: [{"undeclared": value}], "custom_reports[0]", id="undeclared_field"),
        pytest.param(lambda value: [{"name": [value]}], "custom_reports[0].name[0]", id="name_that_is_a_list"),
        pytest.param(lambda value: ["plain", value], "custom_reports[1]", id="report_that_is_a_string"),
        pytest.param(lambda value: [[value]], "custom_reports[0][0]", id="report_that_is_a_list"),
    ],
)
def test_strategy_rejects_template_syntax_at_any_depth(reports, position, value):
    with pytest.raises(AirbyteTracedException) as error:
        CustomReportsValidationStrategy().validate(reports(value))

    assert error.value.failure_type == FailureType.config_error
    assert error.value.message.startswith(f"Invalid custom report configuration at {position}:")
    assert value not in error.value.message
    assert value not in error.value.internal_message


@pytest.mark.parametrize("value", ["a { b", "a } b", "a \\ b", "{}", "{ {", "%}", "}}"])
@pytest.mark.parametrize(
    "reports",
    [
        pytest.param(lambda value: [{"name": "plain", "level": value}], id="string_field"),
        pytest.param(lambda value: [{"name": "plain", "columns": ["plain", value]}], id="list_item"),
        pytest.param(lambda value: [{"name": "plain", "columns": [[{"outer": [value]}]]}], id="nested_value"),
        pytest.param(lambda value: [{"name": "plain", "columns": {value: "plain"}}], id="nested_mapping_key"),
    ],
)
def test_strategy_accepts_a_lone_brace_or_backslash_outside_the_name(reports, value):
    CustomReportsValidationStrategy().validate(reports(value))


@pytest.mark.parametrize("name", ["a { b", "a \\ b", "{", "\\"])
def test_strategy_rejects_a_brace_or_backslash_in_the_name(name):
    with pytest.raises(AirbyteTracedException) as error:
        CustomReportsValidationStrategy().validate([{"name": "plain"}, {"name": "plain"}, {"name": name}])

    assert error.value.failure_type == FailureType.config_error
    assert "custom_reports[2].name" in error.value.message


@pytest.mark.parametrize(
    "value",
    [
        pytest.param(None, id="null"),
        pytest.param([], id="empty_list"),
        pytest.param([{}], id="empty_report"),
        pytest.param([{"name": "Report #1: 'weekly' (v2) [a, b] }"}], id="name_with_punctuation"),
        pytest.param([{"name": "plain", "click_window_days": 30, "campaign_statuses": None, "columns": ["A", "B"]}], id="ordinary_report"),
    ],
)
def test_strategy_accepts_ordinary_values(value):
    CustomReportsValidationStrategy().validate(value)


def test_strategy_rejects_custom_reports_that_is_not_a_list():
    with pytest.raises(AirbyteTracedException) as error:
        CustomReportsValidationStrategy().validate({"name": "plain"})

    assert error.value.failure_type == FailureType.config_error
    assert "a list of reports is expected" in error.value.message


@pytest.mark.parametrize(
    "custom_reports",
    [
        pytest.param(None, id="no_custom_reports"),
        pytest.param([], id="empty_list"),
        pytest.param(
            [_report(name="Report #1"), _report(name="Weekly Spend", level="PRODUCT_ITEM", granularity="HOUR")], id="ordinary_reports"
        ),
    ],
)
def test_ordinary_config_passes_validation_and_builds_streams(custom_reports):
    config = dict(_config())
    if custom_reports is None:
        del config["custom_reports"]
    else:
        config["custom_reports"] = custom_reports

    stream_names = [stream.name for stream in get_source(config).streams(config)]

    assert "ad_accounts" in stream_names
    assert [name for name in stream_names if name.startswith("custom_")] == (
        ["custom__report", "custom__weekly _spend"] if custom_reports else []
    )


@pytest.mark.parametrize(
    "fields",
    [
        pytest.param({"granularity": "FORTNIGHT"}, id="granularity_outside_enum"),
        pytest.param({"level": "REGION"}, id="level_outside_enum"),
        pytest.param({"conversion_report_time": "TIME_OF_REPORT"}, id="conversion_report_time_outside_enum"),
        pytest.param({"attribution_types": ["PERSON"]}, id="attribution_type_outside_enum"),
        pytest.param({"columns": ["NOT_A_COLUMN"]}, id="column_outside_enum"),
        pytest.param({"campaign_statuses": ["SLEEPING"]}, id="campaign_status_outside_enum"),
        pytest.param({"ad_group_statuses": ["SLEEPING"]}, id="ad_group_status_outside_enum"),
        pytest.param({"ad_statuses": ["SLEEPING"]}, id="ad_status_outside_enum"),
        pytest.param({"click_window_days": 31}, id="click_window_days_outside_enum"),
        pytest.param({"engagement_window_days": "30"}, id="engagement_window_days_not_an_integer"),
        pytest.param({"view_window_days": 2}, id="view_window_days_outside_enum"),
        pytest.param({"start_date": "15 June 2024"}, id="start_date_not_matching_pattern"),
        pytest.param({"name": 7}, id="name_not_a_string"),
    ],
)
def test_custom_reports_schema_is_enforced_before_streams_are_built(fields):
    config = _config(_report(**fields))

    with pytest.raises(ValueError, match="JSON schema validation error"):
        get_source(config).streams(config)


def test_report_missing_a_required_field_is_rejected_before_streams_are_built():
    report = dict(_report())
    del report["columns"]
    config = _config(report)

    with pytest.raises(ValueError, match="JSON schema validation error"):
        get_source(config).streams(config)
