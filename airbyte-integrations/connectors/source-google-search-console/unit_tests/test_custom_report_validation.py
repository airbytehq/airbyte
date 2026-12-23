#
# Copyright (c) 2025 Airbyte, Inc., all rights reserved.
#

"""
Tests for how custom report names and dimensions are validated and resolved into stream definitions.

``dynamic_streams`` resolves the stream definitions without validating the config and without
building components. ``streams`` and ``check`` validate the config first.
"""

import json
from copy import deepcopy
from unittest.mock import MagicMock

import pytest

from airbyte_cdk.models import Status

from .conftest import get_source


_VALIDATION_ERROR = "JSON schema validation error"
_PLAIN_NAME = "plain_report"
_PLAIN_DIMENSIONS = ["date", "country", "device"]
_ARRAY_FORM = "custom_reports_array"
_STRING_FORM = "custom_reports"
_CONFIG_FORMS = [_ARRAY_FORM, _STRING_FORM]


def _report(name=_PLAIN_NAME, dimensions=None):
    return {"name": name, "dimensions": _PLAIN_DIMENSIONS if dimensions is None else dimensions}


def _config(config_gen, reports, form=_ARRAY_FORM):
    if form == _ARRAY_FORM:
        return config_gen(custom_reports_array=reports, custom_reports=...)
    return config_gen(custom_reports_array=..., custom_reports=json.dumps(reports))


def _source_and_runtime_config(config_gen, reports, form, tmp_path):
    """
    Returns the source and the config that the entrypoint would pass to `streams` and `check`.
    For the deprecated string form that is the config after the config migration has run.
    """
    config = _config(config_gen, reports, form)
    source = get_source(config)
    if form == _STRING_FORM:
        config = source.configure(config, str(tmp_path))
    return source, config


def _resolved(config_gen, reports, form=_ARRAY_FORM):
    return get_source(_config(config_gen, reports, form)).dynamic_streams


def _without_name(stream_definition):
    definition = deepcopy(stream_definition)
    definition.pop("name")
    return definition


@pytest.mark.parametrize(
    "dimensions, expected_primary_key, expected_dimensions",
    [
        pytest.param(
            ["date", "country", "device"],
            ["date", "country", "device", "site_url", "search_type"],
            ["date", "country", "device"],
            id="date_first",
        ),
        pytest.param(
            ["country", "query"],
            ["country", "query", "date", "site_url", "search_type"],
            ["country", "query", "date"],
            id="date_appended",
        ),
        pytest.param([], ["date", "site_url", "search_type"], ["date"], id="no_dimensions"),
    ],
)
def test_ordinary_custom_report_resolves_to_expected_definition(config_gen, dimensions, expected_primary_key, expected_dimensions):
    reports = [_report(dimensions=dimensions)]

    resolved = _resolved(config_gen, reports)

    assert len(resolved) == 1
    stream = resolved[0]
    assert stream["name"] == _PLAIN_NAME
    assert stream["primary_key"] == expected_primary_key
    assert stream["retriever"]["requester"]["request_body_json"]["dimensions"] == expected_dimensions
    assert stream["transformations"][1]["dimensions"] == expected_dimensions
    assert stream["schema_loader"]["dimensions"] == expected_dimensions
    assert _resolved(config_gen, reports, _STRING_FORM) == resolved


@pytest.mark.parametrize(
    "name, expected_name",
    [
        pytest.param('double "quoted" name', 'double "quoted" name', id="double_quotes"),
        pytest.param("single 'quoted' name", "single 'quoted' name", id="single_quotes"),
        pytest.param("square [bracket] name", "square [bracket] name", id="square_brackets"),
        pytest.param("round (bracket) name", "round (bracket) name", id="parentheses"),
        pytest.param("comma, separated, name", "comma, separated, name", id="commas"),
        pytest.param("hash #name", "hash", id="hash"),
        pytest.param("percent % name", "percent % name", id="percent"),
        pytest.param("closing } brace", "closing } brace", id="closing_brace"),
        pytest.param("colon:name", "colon:name", id="colon_without_space"),
        pytest.param("new\nline", "new line", id="newline"),
    ],
)
def test_custom_report_name_with_punctuation_only_changes_stream_name(config_gen, name, expected_name):
    baseline = _resolved(config_gen, [_report()])[0]

    resolved = _resolved(config_gen, [_report(name=name)])

    assert len(resolved) == 1
    stream = resolved[0]
    assert isinstance(stream["name"], str)
    assert "{" not in stream["name"]
    assert stream["name"] == expected_name
    assert _without_name(stream) == _without_name(baseline)


@pytest.mark.parametrize(
    "name, expected_type",
    [
        pytest.param("colon: name", "dict", id="colon_and_space"),
        pytest.param("[bracketed]", "list", id="whole_name_in_square_brackets"),
    ],
)
def test_custom_report_name_that_does_not_resolve_to_a_string_is_refused(config_gen, name, expected_type):
    with pytest.raises(ValueError) as exc_info:
        _resolved(config_gen, [_report(name=name)])

    assert "Expected stream name" in str(exc_info.value)
    assert f"to be a string, got <class '{expected_type}'>" in str(exc_info.value)


@pytest.mark.parametrize("name", ['double "quoted" name', "square [bracket] name", "percent % name", "closing } brace", "é ü"])
def test_custom_report_name_with_allowed_characters_passes_validation(config_gen, name):
    config = _config(config_gen, [_report(name=name)])

    assert len(get_source(config).streams(config=config)) == 15


@pytest.mark.parametrize(
    "dimension",
    [
        pytest.param('double "quoted" value', id="double_quotes"),
        pytest.param("single 'quoted' value", id="single_quotes"),
        pytest.param("colon: value", id="colon_and_space"),
        pytest.param("square [bracket] value", id="square_brackets"),
        pytest.param("round (bracket) value", id="parentheses"),
        pytest.param("comma, separated, value", id="commas"),
        pytest.param("hash #value", id="hash"),
        pytest.param("percent % value", id="percent"),
        pytest.param("closing } brace", id="closing_brace"),
        pytest.param("new\nline", id="newline"),
    ],
)
def test_dimension_with_punctuation_fails_validation(config_gen, dimension):
    config = _config(config_gen, [_report(dimensions=["date", dimension])])

    with pytest.raises(ValueError) as exc_info:
        get_source(config).streams(config=config)

    assert _VALIDATION_ERROR in str(exc_info.value)


@pytest.mark.parametrize("form", _CONFIG_FORMS)
@pytest.mark.parametrize(
    "name",
    [
        pytest.param("double {{ brace", id="double_opening_brace"),
        pytest.param("brace {% percent", id="opening_brace_and_percent"),
        pytest.param("brace {# hash", id="opening_brace_and_hash"),
        pytest.param("single { brace", id="single_opening_brace"),
        pytest.param("back \\ slash", id="backslash"),
    ],
)
def test_custom_report_name_with_opening_brace_or_backslash_fails_validation(config_gen, tmp_path, name, form):
    source, config = _source_and_runtime_config(config_gen, [_report(name=name)], form, tmp_path)

    with pytest.raises(ValueError) as exc_info:
        source.streams(config=config)

    assert _VALIDATION_ERROR in str(exc_info.value)
    assert "does not match" in str(exc_info.value)
    assert source.check(logger=MagicMock(), config=config).status is Status.FAILED


def test_config_without_custom_reports_passes_validation(config_gen):
    config = config_gen(custom_reports_array=..., custom_reports=...)

    assert len(get_source(config).streams(config=config)) == 14


@pytest.mark.parametrize("form", _CONFIG_FORMS)
@pytest.mark.parametrize(
    "dimensions, expected_error",
    [
        pytest.param(["impressions"], "'impressions' is not one of", id="value_outside_enum"),
        pytest.param(["date", "impressions"], "'impressions' is not one of", id="value_outside_enum_after_valid_value"),
        pytest.param("date", "'date' is not of type 'array'", id="dimensions_not_a_list"),
        pytest.param({"date": "country"}, "is not of type 'array'", id="dimensions_is_an_object"),
        pytest.param([1], "1 is not of type 'string'", id="item_not_a_string"),
        pytest.param([["date"]], "['date'] is not of type 'string'", id="item_is_a_list"),
    ],
)
def test_dimensions_outside_allowed_values_fail_validation(config_gen, tmp_path, dimensions, expected_error, form):
    source, config = _source_and_runtime_config(config_gen, [_report(dimensions=dimensions)], form, tmp_path)

    with pytest.raises(ValueError) as exc_info:
        source.streams(config=config)

    assert _VALIDATION_ERROR in str(exc_info.value)
    assert expected_error in str(exc_info.value)
    assert source.check(logger=MagicMock(), config=config).status is Status.FAILED
