#
# Copyright (c) 2025 Airbyte, Inc., all rights reserved.
#

"""
Tests that config-derived custom report values are stored as exact, typed data in the component
mappings, and that a report name carrying template syntax is rejected before any stream is built.

Part A (serialization/typing) is checked through ``dynamic_streams``, which resolves the stream
definitions without validating and without building components. Part B (validation) is checked
through ``streams`` and ``check``, which run ``Spec.validate_config`` first.

``value_type: string`` only skips the YAML step on CDK >= 7.2.2 (the image ships 7.49.0). The
``report_aggregation`` representation cases therefore only hold on CDK 7 and are guarded; every
other test runs on the CDK the unit-test lock pins as well.
"""

import logging

import pytest
from conftest import get_source
from packaging.version import Version

import airbyte_cdk


_LOGGER = logging.getLogger("airbyte")
_NEEDS_CDK7 = pytest.mark.skipif(
    Version(airbyte_cdk.__version__) < Version("7.2.2"),
    reason="value_type: string skips the YAML step only on CDK >= 7.2.2",
)

REPORTING_OBJECT = "AccountPerformanceReportRequest"
AGGREGATIONS = ["Summary", "Hourly", "Daily", "Weekly", "Monthly", "Yearly", "DayOfWeek", "HourOfDay"]

# Delimiter/punctuation probe with lone braces and a backslash (legal in non-name fields).
VALUE_PROBE = 'a", "b": [1], #c {x} \\ end\nnext'


def _config(**overrides):
    config = {
        "developer_token": "x",
        "tenant_id": "common",
        "client_id": "c",
        "refresh_token": "r",
        "reports_start_date": "2023-01-01",
    }
    config.update(overrides)
    return config


def _report(name="rep", aggregation="Daily", columns=None, reporting_object=REPORTING_OBJECT, no_convert=False):
    report = {
        "name": name,
        "reporting_object": reporting_object,
        "report_columns": columns if columns is not None else ["AccountName", "Clicks"],
        "report_aggregation": aggregation,
    }
    if no_convert:
        report["disable_custom_report_names_camel_to_snake_conversion"] = True
    return report


def _resolved(config, name):
    for stream in get_source(config).dynamic_streams:
        if stream.get("name") == name:
            return stream
    raise AssertionError(f"no resolved stream named {name!r}")


# --- Part A: ordinary values resolve as before (holds on both CDK versions) -------------------


@pytest.mark.parametrize("aggregation", AGGREGATIONS)
@pytest.mark.parametrize("with_time_period", [False, True])
def test_ordinary_values_resolve(aggregation, with_time_period):
    columns = ["AccountName", "TimePeriod", "Clicks"] if with_time_period else ["AccountName", "Clicks"]
    stream = _resolved(_config(custom_reports=[_report(aggregation=aggregation, columns=columns, no_convert=True)]), "rep")
    params = stream["$parameters"]
    assert params["report_aggregation"] == aggregation
    assert params["report_type"] == REPORTING_OBJECT
    assert params["report_name"] == REPORTING_OBJECT.replace("Request", "")
    # $parameters.report_columns: TimePeriod appended only when absent and not a Summary report
    request_cols = params["report_columns"]
    if with_time_period or aggregation == "Summary":
        assert request_cols.count("TimePeriod") == (1 if with_time_period else 0)
    else:
        assert request_cols[-1] == "TimePeriod"
    assert all(isinstance(c, str) for c in request_cols)
    # schema_loader.reporting_columns: the raw columns, coerced to strings, with no TimePeriod append
    assert stream["schema_loader"]["reporting_columns"] == [str(c) for c in columns]


def test_report_columns_coerced_to_list_of_strings():
    # A non-string column item still resolves to a list of strings (map('string')).
    stream = _resolved(_config(custom_reports=[_report(columns=["AccountName", 7], no_convert=True)]), "rep")
    cols = stream["schema_loader"]["reporting_columns"]
    assert isinstance(cols, list)
    assert all(isinstance(c, str) for c in cols)


# --- Part A: report_aggregation stays exact data (CDK 7 only) --------------------------------


@_NEEDS_CDK7
def test_report_aggregation_probe_stays_one_string():
    stream = _resolved(_config(custom_reports=[_report(aggregation=VALUE_PROBE, no_convert=True)]), "rep")
    assert stream["$parameters"]["report_aggregation"] == VALUE_PROBE
    assert stream["transformations"][0]["report_aggregation"] == VALUE_PROBE


@_NEEDS_CDK7
@pytest.mark.parametrize("wrapped", ['"DayOfWeek"', "'HourOfDay'", ' "Daily" '])
def test_report_aggregation_wrapped_in_quotes_resolves_to_the_plain_value(wrapped):
    # A value saved with wrapping quotes used to lose them when it was parsed; the request, the
    # transformation and the parameters must keep agreeing on the plain value.
    stream = _resolved(_config(custom_reports=[_report(aggregation=wrapped, no_convert=True)]), "rep")
    plain = wrapped.strip().strip("\"'")
    assert stream["$parameters"]["report_aggregation"] == plain
    assert stream["transformations"][0]["report_aggregation"] == plain


@_NEEDS_CDK7
@pytest.mark.parametrize("value", ['"Day Of Week"', "\"Daily'", '"', '""'])
def test_report_aggregation_keeps_other_quoted_text_as_is(value):
    stream = _resolved(_config(custom_reports=[_report(aggregation=value, no_convert=True)]), "rep")
    assert stream["$parameters"]["report_aggregation"] == value
    assert stream["transformations"][0]["report_aggregation"] == value


@_NEEDS_CDK7
def test_report_aggregation_coerced_to_string():
    stream = _resolved(_config(custom_reports=[_report(aggregation=5, no_convert=True)]), "rep")
    assert isinstance(stream["$parameters"]["report_aggregation"], str)
    assert isinstance(stream["transformations"][0]["report_aggregation"], str)


# --- Part B: a name with a brace or backslash (or non-string) is rejected ---------------------


@pytest.mark.parametrize("bad_name", ["{{ config }}", "{% x %}", "{#", "a{b", "a\\b", 5])
def test_name_rejected(bad_name):
    config = _config(custom_reports=[_report(name=bad_name)])
    with pytest.raises(Exception):
        get_source(config).streams(config=config)
    status = get_source(config).check(_LOGGER, config)
    assert str(status.status) in ("Status.FAILED", "FAILED")


@pytest.mark.parametrize("opener", ["{{", "{%", "{#"])
@pytest.mark.parametrize("field", ["report_aggregation", "reporting_object"])
def test_other_string_fields_reject_template_syntax(field, opener):
    report = _report()
    report[field] = f"X{opener} y }}"
    config = _config(custom_reports=[report])
    with pytest.raises(Exception):
        get_source(config).streams(config=config)


@pytest.mark.parametrize("opener", ["{{", "{%", "{#"])
def test_report_columns_item_rejects_template_syntax(opener):
    config = _config(custom_reports=[_report(columns=["AccountName", f"C{opener} y }}"])])
    with pytest.raises(Exception):
        get_source(config).streams(config=config)


def test_name_with_only_closing_brace_passes():
    config = _config(custom_reports=[_report(name="Report}")])
    get_source(config).streams(config=config)


def test_config_without_custom_reports_passes():
    get_source(_config()).streams(config=_config())


# --- Part B: stream names are unchanged ------------------------------------------------------


@pytest.mark.parametrize(
    "configured, resolved, no_convert",
    [
        ("Account Performance", "account _performance", False),
        ("Account Performance", "Account Performance", True),
        ("Report #1", "report", False),
        ("Report #1", "Report", True),
    ],
)
def test_stream_names_unchanged(configured, resolved, no_convert):
    names = {s.get("name") for s in get_source(_config(custom_reports=[_report(name=configured, no_convert=no_convert)])).dynamic_streams}
    assert resolved in names
