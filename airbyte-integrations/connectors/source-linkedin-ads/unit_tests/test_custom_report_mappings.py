#
# Copyright (c) 2025 Airbyte, Inc., all rights reserved.
#

"""
Tests that config-derived custom report values are stored as exact data in the component
mappings, and that a report name carrying template syntax is rejected before any stream is
built.

Part A (serialization) is checked through ``dynamic_streams``, which resolves the stream
definitions without validating and without building components. Part B (validation) is checked
through ``streams`` and ``check``, which run ``Spec.validate_config`` first.
"""

import logging

import pytest
import yaml

from .conftest import _YAML_FILE_PATH, get_source


_LOGGER = logging.getLogger("airbyte")


_SPEC = yaml.safe_load(_YAML_FILE_PATH.read_text())["spec"]["connection_specification"]["properties"]
_ANALYTICS_ITEM = _SPEC["ad_analytics_reports"]["items"]["properties"]
_STATISTICS_ITEM = _SPEC["ad_statistics_reports"]["items"]["properties"]
PIVOT_BY_ENUM = _ANALYTICS_ITEM["pivot_by"]["enum"]
GRANULARITY_ENUM = _ANALYTICS_ITEM["time_granularity"]["enum"]
PIVOTS_ENUM = _STATISTICS_ITEM["pivots"]["items"]["enum"]

CREDS = {"auth_method": "oAuth2.0", "client_id": "x", "client_secret": "y", "refresh_token": "z"}

# Delimiter/punctuation probe. Contains lone braces and a backslash, which are legal in these
# (non-name) fields and must survive as one string.
VALUE_PROBE = 'a", "b": [1], #c {x} \\ end\nnext'


def _config(**overrides):
    config = {"credentials": dict(CREDS), "start_date": "2023-01-01", "account_ids": [1]}
    config.update(overrides)
    return config


def _analytics(name="R", pivot_by=None, time_granularity="DAILY"):
    return {"name": name, "pivot_by": pivot_by or PIVOT_BY_ENUM[0], "time_granularity": time_granularity}


def _statistics(name="S", pivots=None, time_granularity="DAILY"):
    return {"name": name, "pivots": pivots or [PIVOTS_ENUM[0]], "time_granularity": time_granularity}


def _resolved(config, name):
    for stream in get_source(config).dynamic_streams:
        if stream.get("name") == name:
            return stream
    raise AssertionError(f"no resolved stream named {name!r}")


def _collect_types(node):
    found = []
    if isinstance(node, dict):
        for key, value in node.items():
            if key == "type" and isinstance(value, str):
                found.append(value)
            found.extend(_collect_types(value))
    elif isinstance(node, list):
        for item in node:
            found.extend(_collect_types(item))
    return found


# --- Part A: ordinary values resolve as before -----------------------------------------------


@pytest.mark.parametrize("pivot_by", PIVOT_BY_ENUM[:3])
@pytest.mark.parametrize("granularity", GRANULARITY_ENUM)
def test_analytics_ordinary_values(pivot_by, granularity):
    stream = _resolved(_config(ad_analytics_reports=[_analytics(pivot_by=pivot_by, time_granularity=granularity)]), "custom_R")
    params = stream["retriever"]["requester"]["request_parameters"]
    assert params["pivot"] == f"(value:{pivot_by})"
    assert params["timeGranularity"] == f"(value:{granularity})"
    assert stream["transformations"][1]["fields"][0]["value"] == pivot_by


@pytest.mark.parametrize("n", [1, 2, 3])
def test_statistics_ordinary_values(n):
    pivots = PIVOTS_ENUM[:n]
    stream = _resolved(_config(ad_statistics_reports=[_statistics(pivots=pivots)]), "custom_statistics_S")
    params = stream["retriever"]["requester"]["request_parameters"]
    assert params["pivots"] == f"List({','.join(pivots)})"
    assert stream["transformations"][1]["fields"][0]["value"] == ",".join(pivots)


# --- Part A: a value survives intact as one string, changing nothing else --------------------


def test_analytics_probe_stays_one_string():
    stream = _resolved(_config(ad_analytics_reports=[_analytics(pivot_by=VALUE_PROBE)]), "custom_R")
    params = stream["retriever"]["requester"]["request_parameters"]
    # whole-value mapping (%r form) is exact
    assert stream["transformations"][1]["fields"][0]["value"] == VALUE_PROBE
    # inside fixed text: exact between prefix and suffix
    assert params["pivot"] == f"(value:{VALUE_PROBE})"
    # untouched elsewhere
    assert params["timeGranularity"] == "(value:DAILY)"
    assert "CustomRecordExtractor" not in _collect_types(params)


def test_statistics_probe_stays_one_string():
    stream = _resolved(_config(ad_statistics_reports=[_statistics(pivots=[VALUE_PROBE])]), "custom_statistics_S")
    params = stream["retriever"]["requester"]["request_parameters"]
    assert stream["transformations"][1]["fields"][0]["value"] == VALUE_PROBE
    assert params["pivots"] == f"List({VALUE_PROBE})"


def test_time_granularity_probe_stays_one_string():
    stream = _resolved(_config(ad_analytics_reports=[_analytics(time_granularity=VALUE_PROBE)]), "custom_R")
    assert stream["retriever"]["requester"]["request_parameters"]["timeGranularity"] == f"(value:{VALUE_PROBE})"


# --- Part B: a name with a brace or backslash is rejected ------------------------------------


@pytest.mark.parametrize("bad", ["{{ config }}", "{% x %}", "{#", "a{b", "a\\b"])
@pytest.mark.parametrize("which", ["analytics", "statistics"])
def test_name_with_template_chars_rejected(which, bad):
    if which == "analytics":
        config = _config(ad_analytics_reports=[_analytics(name=bad)])
    else:
        config = _config(ad_statistics_reports=[_statistics(name=bad)])
    with pytest.raises(Exception):
        get_source(config).streams(config=config)
    status = get_source(config).check(_LOGGER, config)
    assert str(status.status) in ("Status.FAILED", "FAILED")


def test_name_with_only_closing_brace_passes():
    config = _config(ad_analytics_reports=[_analytics(name="Report}")])
    get_source(config).streams(config=config)


def test_config_without_custom_reports_passes():
    get_source(_config()).streams(config=_config())


# --- Part B: enums are enforced inside the connector ----------------------------------------


@pytest.mark.parametrize(
    "report",
    [
        _analytics(pivot_by="NOT_AN_ENUM"),
        _analytics(time_granularity="HOURLY"),
    ],
)
def test_analytics_enum_enforced(report):
    config = _config(ad_analytics_reports=[report])
    with pytest.raises(Exception):
        get_source(config).streams(config=config)


@pytest.mark.parametrize(
    "pivots",
    [
        ["NOT_AN_ENUM"],
        PIVOTS_ENUM[:1] + ["NOT_AN_ENUM"],
    ],
)
def test_statistics_enum_enforced(pivots):
    config = _config(ad_statistics_reports=[_statistics(pivots=pivots)])
    with pytest.raises(Exception):
        get_source(config).streams(config=config)


# --- Part B: stream names are unchanged ------------------------------------------------------


@pytest.mark.parametrize(
    "configured, resolved",
    [
        ("Report #1", "custom_Report"),
        (" Padded ", "custom_ Padded"),
        ('"Quoted"', 'custom_"Quoted"'),
    ],
)
def test_analytics_stream_names_unchanged(configured, resolved):
    names = {s.get("name") for s in get_source(_config(ad_analytics_reports=[_analytics(name=configured)])).dynamic_streams}
    assert resolved in names


# --- check stays on stock components ---------------------------------------------------------


def test_validations_use_only_stock_components():
    manifest = yaml.safe_load(_YAML_FILE_PATH.read_text())
    rules = manifest["spec"]["config_normalization_rules"]
    validations = rules["validations"]
    assert validations, "expected config_normalization_rules.validations"
    blob = yaml.safe_dump(validations)
    assert "CustomValidationStrategy" not in blob
    assert "class_name" not in blob
    for v in validations:
        assert v["validation_strategy"]["type"] == "ValidateAdheresToSchema"
