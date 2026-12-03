#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import logging
from typing import Any, Mapping, Sequence

import pytest
from freezegun import freeze_time
from source_google_ads.source import SourceGoogleAds

from airbyte_cdk import AirbyteTracedException, FailureType
from airbyte_cdk.models import Status
from airbyte_cdk.sources.declarative.resolvers.config_components_resolver import ConfigComponentsResolver
from airbyte_cdk.sources.types import StreamSlice

from .conftest import get_source


_FULL_REFRESH_QUERY = "SELECT campaign.id, campaign.name, campaign.status FROM campaign"
_INCREMENTAL_QUERY = "SELECT campaign.id, segments.date, metrics.clicks FROM campaign"
_CLICK_VIEW_QUERY = "SELECT click_view.gclid, segments.date, campaign.id FROM click_view"
_PLAIN_QUERY = "SELECT campaign.id FROM campaign"
_PLAIN_METRICS_QUERY = "SELECT campaign.id, metrics.clicks FROM campaign"
_DOCS_EXAMPLE_QUERY = "SELECT\n    campaign.name,\n    metrics.conversions,\n    metrics.conversions_by_conversion_date\nFROM ad_group\n"
# Delimiter and punctuation characters only: quotes, a colon and a space, brackets, lone braces, commas, a hash,
# a backslash and a line break in the middle.
_DELIMITER_PROBE = "\"' : [ ] { } , # \\ \n , ' \" :"

_REQUESTER_CLASS = "source_google_ads.components.CustomGAQueryHttpRequester"
_CLICK_VIEW_REQUESTER_CLASS = "source_google_ads.components.CustomGAQueryClickViewHttpRequester"
_QUERY_PATHS = (
    ("retriever", "requester", "$parameters", "query"),
    ("retriever", "requester", "query"),
    ("schema_loader", "query"),
)
_STATIC_STREAM_COUNT = 30
_VALID_CUSTOM_QUERY = {"query": _PLAIN_QUERY, "table_name": "valid_custom_query"}


def _config(custom_queries: Any = None, **overrides: Any) -> dict:
    config = {
        "credentials": {
            "developer_token": "test_token",
            "client_id": "test_client_id",
            "client_secret": "test_client_secret",
            "refresh_token": "test_refresh_token",
        },
        "customer_id": "1234567890",
        "start_date": "2024-01-01",
        "conversion_window_days": 14,
    }
    if custom_queries is not None:
        config["custom_queries_array"] = custom_queries
    config.update(overrides)
    return config


def _resolve_custom_query_stream(query: Any, table_name: str = "custom_query", **overrides: Any) -> Mapping[str, Any]:
    """Resolve the custom query stream definition without building it and without the source's validation."""
    config = _config([{"query": query, "table_name": table_name}], **overrides)
    streams = get_source(config).dynamic_streams
    assert len(streams) == 1
    return streams[0]


def _build_streams(config: Mapping[str, Any]) -> list:
    return SourceGoogleAds(None, config, None).streams(config=config)


def _built_requester(config: Mapping[str, Any], stream_name: str) -> Any:
    stream = next(stream for stream in _build_streams(config) if stream.name == stream_name)
    return stream._stream_partition_generator._partition_factory._retriever.requester


def _get(definition: Mapping[str, Any], path: Sequence[str]) -> Any:
    value = definition
    for key in path:
        value = value[key]
    return value


def _typed_with_text_replaced(value: Any, text: str) -> Any:
    """Replace every string equal to `text` with a placeholder and pair every other leaf with its type."""
    if isinstance(value, Mapping):
        return {key: _typed_with_text_replaced(item, text) for key, item in value.items()}
    if isinstance(value, list):
        return [_typed_with_text_replaced(item, text) for item in value]
    if isinstance(value, str) and value == text:
        return ("str", "<query>")
    return (type(value).__name__, value)


@freeze_time("2026-12-01")
@pytest.mark.parametrize(
    "query, table_name, expected",
    [
        pytest.param(
            _FULL_REFRESH_QUERY,
            "full_refresh_query",
            {
                "parameters": {"stream_name": "full_refresh_query", "query": _FULL_REFRESH_QUERY},
                "requester_class": _REQUESTER_CLASS,
                "incremental_sync": None,
            },
            id="full_refresh",
        ),
        pytest.param(
            _INCREMENTAL_QUERY,
            "incremental_query",
            {
                "parameters": {"stream_name": "incremental_query", "query": _INCREMENTAL_QUERY, "cursor_field": "segments.date"},
                "requester_class": _REQUESTER_CLASS,
                "incremental_sync": {"lookback_window": "P30D", "step": "P14D", "start": "2026-10-01", "end": "2026-11-15"},
            },
            id="segments_date",
        ),
        pytest.param(
            _CLICK_VIEW_QUERY,
            "click_view_query",
            {
                "parameters": {"stream_name": "click_view_query", "query": _CLICK_VIEW_QUERY, "cursor_field": "segments.date"},
                "requester_class": _CLICK_VIEW_REQUESTER_CLASS,
                "incremental_sync": {"lookback_window": "P30D", "step": "P1D", "start": "2026-10-01", "end": "2026-11-16"},
            },
            id="click_view",
        ),
    ],
)
def test_ordinary_custom_query_resolves_to_expected_definition(query, table_name, expected):
    stream = _resolve_custom_query_stream(
        query, table_name=table_name, start_date="2026-10-01", end_date="2026-11-15", conversion_window_days=30
    )

    assert stream["name"] == table_name
    assert stream["retriever"]["requester"]["$parameters"] == expected["parameters"]
    assert stream["retriever"]["requester"]["query"] == query
    assert stream["retriever"]["requester"]["class_name"] == expected["requester_class"]
    assert stream["schema_loader"]["query"] == query
    if expected["incremental_sync"] is None:
        assert "incremental_sync" not in stream
    else:
        incremental_sync = stream["incremental_sync"]
        assert incremental_sync["lookback_window"] == expected["incremental_sync"]["lookback_window"]
        assert incremental_sync["step"] == expected["incremental_sync"]["step"]
        assert incremental_sync["start_datetime"]["datetime"] == expected["incremental_sync"]["start"]
        assert incremental_sync["end_datetime"]["datetime"] == expected["incremental_sync"]["end"]


@pytest.mark.parametrize(
    "table_name, expected_name",
    [
        pytest.param("my_custom_table", "my_custom_table", id="snake_case"),
        pytest.param("Custom Query 1", "Custom Query 1", id="spaces"),
        pytest.param("Report #1", "Report", id="hash"),
        pytest.param(" padded ", "padded", id="padded"),
        pytest.param('"quoted"', "quoted", id="double_quoted"),
        pytest.param("'single quoted'", "single quoted", id="single_quoted"),
        pytest.param("Bob's Report", "Bob's Report", id="apostrophe"),
        pytest.param("Rapport Été", "Rapport Été", id="accented"),
        pytest.param("Emoji Report \U0001f4c8", "Emoji Report \U0001f4c8", id="emoji"),
        pytest.param("campaigns_{eu}", "campaigns_{eu}", id="lone_brace"),
        pytest.param("reports\\daily", "reports\\daily", id="backslash"),
    ],
)
def test_custom_query_stream_name_resolves_as_before(table_name, expected_name):
    stream = _resolve_custom_query_stream(_FULL_REFRESH_QUERY, table_name=table_name)

    assert stream["name"] == expected_name
    assert stream["retriever"]["requester"]["$parameters"]["stream_name"] == expected_name


@pytest.mark.parametrize("table_name", [pytest.param("report: weekly", id="mapping"), pytest.param("2024", id="number")])
def test_custom_query_stream_name_that_does_not_resolve_to_text_is_refused(table_name):
    config = _config([{"query": _FULL_REFRESH_QUERY, "table_name": table_name}])

    with pytest.raises(ValueError, match="to be a string"):
        get_source(config).dynamic_streams


@pytest.mark.parametrize(
    "query",
    [
        pytest.param(_DOCS_EXAMPLE_QUERY, id="multi_line"),
        pytest.param("  SELECT campaign.id FROM campaign  ", id="padded"),
        pytest.param("SELECT\tcampaign.id,\tcampaign.name\tFROM\tcampaign", id="tabs"),
        pytest.param("SELECT campaign.id FROM campaign WHERE campaign.name = 'Promo #1'", id="hash_in_value"),
        pytest.param("SELECT campaign.id FROM campaign WHERE campaign.name = 'Brand: Search'", id="colon_in_value"),
        pytest.param('SELECT campaign.id FROM campaign WHERE campaign.name = "Spring Sale"', id="double_quoted_value"),
        pytest.param("SELECT campaign.id FROM campaign WHERE campaign.status IN ('ENABLED', 'PAUSED')", id="in_list"),
        pytest.param("SELECT campaign.id FROM campaign WHERE campaign.name REGEXP_MATCH '[a-z]{2}.*'", id="regexp_with_braces"),
        pytest.param("SELECT campaign.id FROM campaign WHERE campaign.name REGEXP_MATCH '.*\\d+.*'", id="regexp_with_backslash"),
        pytest.param("SELECT ad_group_ad.ad.id FROM ad_group_ad WHERE ad_group_ad.ad.final_urls LIKE '%{lpurl}%'", id="like_with_braces"),
        pytest.param("SELECT campaign.id FROM campaign WHERE campaign.name = 'Rapport Été'", id="accented_value"),
        pytest.param("SELECT campaign.id FROM campaign WHERE campaign.name = 'Sale \U0001f4c8'", id="emoji_value"),
        pytest.param(_DELIMITER_PROBE, id="delimiter_probe"),
    ],
)
def test_custom_query_text_reaches_the_stream_definition_unchanged(query):
    stream = _resolve_custom_query_stream(query)

    for path in _QUERY_PATHS:
        value = _get(stream, path)
        assert type(value) is str, path
        assert value == query, path

    plain_query = _PLAIN_METRICS_QUERY if "metrics" in query else _PLAIN_QUERY
    plain_stream = _resolve_custom_query_stream(plain_query)
    assert _typed_with_text_replaced(stream, query) == _typed_with_text_replaced(plain_stream, plain_query)


@pytest.mark.parametrize(
    "query, expected_request_query",
    [
        pytest.param(
            _DOCS_EXAMPLE_QUERY,
            "SELECT campaign.name, metrics.conversions, metrics.conversions_by_conversion_date FROM ad_group",
            id="multi_line",
        ),
        pytest.param(
            "  SELECT campaign.id, campaign.name  FROM campaign  ", "SELECT campaign.id, campaign.name FROM campaign", id="padded"
        ),
        pytest.param(
            "SELECT campaign.id FROM campaign WHERE campaign.name = 'Brand: Search'",
            "SELECT campaign.id FROM campaign WHERE campaign.name = 'Brand: Search'",
            id="colon_in_value",
        ),
        pytest.param(
            "SELECT campaign.id FROM campaign WHERE campaign.name = 'Promo #1'",
            "SELECT campaign.id FROM campaign WHERE campaign.name = 'Promo #1'",
            id="hash_in_value",
        ),
    ],
)
def test_built_requester_sends_the_configured_query(query, expected_request_query):
    requester = _built_requester(_config([{"query": query, "table_name": "custom_query"}]), "custom_query")

    assert str(requester.query) == expected_request_query
    stream_slice = StreamSlice(partition={"customer_id": "customers/1234567890"}, cursor_slice={})
    assert requester.get_request_body_json(stream_slice=stream_slice) == {"query": expected_request_query}


@pytest.mark.parametrize(
    "query",
    [
        pytest.param(7, id="number"),
        pytest.param(True, id="boolean"),
        pytest.param([_PLAIN_QUERY], id="list"),
        pytest.param({"key": "value"}, id="mapping_without_type"),
    ],
)
def test_custom_query_mappings_produce_text_for_any_query_value(query):
    stream = _resolve_custom_query_stream(query)

    for path in _QUERY_PATHS:
        assert type(_get(stream, path)) is str, path


_INVALID_CUSTOM_QUERIES = [
    pytest.param(
        {"query": _PLAIN_QUERY, "table_name": "probe_table_'{"},
        "custom_queries_array[1].table_name",
        "probe_table_'{",
        id="table_name_with_quote_and_brace",
    ),
    pytest.param(
        {"query": _PLAIN_QUERY, "table_name": 'probe_table_"\\'},
        "custom_queries_array[1].table_name",
        'probe_table_"\\',
        id="table_name_with_quote_and_backslash",
    ),
    pytest.param(
        {"query": _PLAIN_QUERY, "table_name": "probe_table_{{"},
        "custom_queries_array[1].table_name",
        "probe_table_{{",
        id="table_name_with_template_syntax",
    ),
    pytest.param(
        {"query": _PLAIN_QUERY, "table_name": 98765},
        "custom_queries_array[1].table_name",
        "98765",
        id="table_name_not_text",
    ),
    pytest.param(
        {"query": _PLAIN_QUERY},
        "custom_queries_array[1].table_name",
        _PLAIN_QUERY,
        id="table_name_missing",
    ),
    pytest.param(
        {"query": 98765, "table_name": "probe_table"},
        "custom_queries_array[1].query",
        "98765",
        id="query_not_text",
    ),
    pytest.param(
        {"query": "SELECT campaign.id FROM campaign WHERE campaign.name = 'probe {{ value'", "table_name": "probe_table"},
        "custom_queries_array[1].query",
        "probe {{ value",
        id="query_with_double_brace",
    ),
    pytest.param(
        {"query": "SELECT campaign.id FROM campaign WHERE campaign.name = 'probe {% value'", "table_name": "probe_table"},
        "custom_queries_array[1].query",
        "probe {% value",
        id="query_with_brace_percent",
    ),
    pytest.param(
        {"query": "SELECT campaign.id FROM campaign WHERE campaign.name = 'probe {# value'", "table_name": "probe_table"},
        "custom_queries_array[1].query",
        "probe {# value",
        id="query_with_brace_hash",
    ),
    pytest.param(
        {"query": "SELECT campaign.id FORM campaign", "table_name": "probe_table"},
        "custom_queries_array[1].query",
        "FORM campaign",
        id="query_with_typo",
    ),
    pytest.param(
        {"query": "'SELECT campaign.id FROM campaign'", "table_name": "probe_table"},
        "custom_queries_array[1].query",
        "'SELECT campaign.id FROM campaign'",
        id="query_in_single_quotes",
    ),
    pytest.param(
        {"query": '"SELECT campaign.id FROM campaign"', "table_name": "probe_table"},
        "custom_queries_array[1].query",
        '"SELECT campaign.id FROM campaign"',
        id="query_in_double_quotes",
    ),
    pytest.param(
        {"query": "SELECT campaign.id FROM campaign # probe comment", "table_name": "probe_table"},
        "custom_queries_array[1].query",
        "probe comment",
        id="query_with_trailing_comment",
    ),
    pytest.param(
        {"query": _PLAIN_QUERY, "table_name": "probe_table", "probe_{%_key": "value"},
        "custom_queries_array[1]",
        "probe_{%_key",
        id="other_key_with_template_syntax",
    ),
    pytest.param(
        {"query": _PLAIN_QUERY, "table_name": "probe_table", "primary_key": {"nested": ["probe {# value"]}},
        "custom_queries_array[1]",
        "probe {# value",
        id="nested_value_with_template_syntax",
    ),
]


@pytest.mark.parametrize("custom_query, position, value", _INVALID_CUSTOM_QUERIES)
def test_invalid_custom_query_is_a_config_error_before_streams_are_resolved(mocker, custom_query, position, value):
    resolve_components = mocker.spy(ConfigComponentsResolver, "resolve_components")
    config = _config([_VALID_CUSTOM_QUERY, custom_query])

    with pytest.raises(AirbyteTracedException) as error:
        _build_streams(config)

    assert error.value.failure_type == FailureType.config_error
    assert position in error.value.message
    assert value not in error.value.message
    assert value not in error.value.internal_message
    resolve_components.assert_not_called()


@pytest.mark.parametrize("custom_query, position, value", _INVALID_CUSTOM_QUERIES)
def test_invalid_custom_query_fails_check(mocker, custom_query, position, value):
    resolve_components = mocker.spy(ConfigComponentsResolver, "resolve_components")
    config = _config([_VALID_CUSTOM_QUERY, custom_query])

    status = SourceGoogleAds(None, config, None).check(logging.getLogger("airbyte"), config)

    assert status.status == Status.FAILED
    # The config error's own message, not wrapped in CheckStream's message for a failure to discover streams.
    assert status.message.startswith(f"Invalid configuration: {position} ")
    assert value not in status.message
    resolve_components.assert_not_called()


@pytest.mark.parametrize(
    "custom_queries, position",
    [
        pytest.param({"query": _PLAIN_QUERY, "table_name": "probe_table"}, "custom_queries_array", id="object_instead_of_list"),
        pytest.param([_PLAIN_QUERY], "custom_queries_array[0]", id="text_instead_of_object"),
    ],
)
def test_custom_queries_of_the_wrong_shape_are_a_config_error(mocker, custom_queries, position):
    resolve_components = mocker.spy(ConfigComponentsResolver, "resolve_components")
    config = _config(custom_queries)

    with pytest.raises(AirbyteTracedException) as error:
        _build_streams(config)

    assert error.value.failure_type == FailureType.config_error
    assert f"Invalid configuration: {position} " in error.value.message
    resolve_components.assert_not_called()


@pytest.mark.parametrize("custom_queries", [pytest.param(None, id="absent"), pytest.param([], id="empty")])
def test_config_without_custom_queries_builds_the_static_streams(custom_queries):
    assert len(_build_streams(_config(custom_queries))) == _STATIC_STREAM_COUNT


@pytest.mark.parametrize(
    "custom_query",
    [
        pytest.param({"query": _FULL_REFRESH_QUERY, "table_name": "full_refresh_query"}, id="full_refresh"),
        pytest.param({"query": _INCREMENTAL_QUERY, "table_name": "incremental_query"}, id="segments_date"),
        pytest.param({"query": _CLICK_VIEW_QUERY, "table_name": "click_view_query"}, id="click_view"),
        pytest.param({"query": _DOCS_EXAMPLE_QUERY, "table_name": "multi_line_query"}, id="multi_line"),
        pytest.param(
            {"query": _PLAIN_QUERY, "table_name": "legacy_keys_query", "primary_key": "campaign.id", "cursor_field": None},
            id="legacy_keys",
        ),
    ],
)
def test_valid_custom_query_builds(custom_query):
    stream_names = [stream.name for stream in _build_streams(_config([custom_query]))]

    assert len(stream_names) == _STATIC_STREAM_COUNT + 1
    assert custom_query["table_name"] in stream_names


@pytest.mark.parametrize(
    "table_name, expected_name",
    [
        pytest.param("my_custom_table", "my_custom_table", id="snake_case"),
        pytest.param("Custom Query 1", "Custom Query 1", id="spaces"),
        pytest.param("Report #1", "Report", id="hash"),
        pytest.param(" padded ", "padded", id="padded"),
        pytest.param('"quoted"', "quoted", id="double_quoted"),
        pytest.param("'single quoted'", "single quoted", id="single_quoted"),
        pytest.param("Bob's Report", "Bob's Report", id="apostrophe"),
        pytest.param("Rapport Été", "Rapport Été", id="accented"),
        pytest.param("Emoji Report \U0001f4c8", "Emoji Report \U0001f4c8", id="emoji"),
        pytest.param("campaigns_{eu}", "campaigns_{eu}", id="lone_brace"),
        pytest.param("reports\\daily", "reports\\daily", id="backslash"),
    ],
)
def test_custom_query_table_names_pass_validation(table_name, expected_name):
    stream_names = [stream.name for stream in _build_streams(_config([{"query": _FULL_REFRESH_QUERY, "table_name": table_name}]))]

    assert expected_name in stream_names


_INVALID_CURSOR_VALUES = [
    pytest.param({"start_date": "2024-01-01T00:00:00Z"}, "start_date", id="start_date_with_time"),
    pytest.param({"start_date": 20240101}, "start_date", id="start_date_number"),
    pytest.param({"start_date": ""}, "start_date", id="start_date_empty"),
    pytest.param({"end_date": "probe"}, "end_date", id="end_date_not_a_date"),
    pytest.param({"conversion_window_days": "14"}, "conversion_window_days", id="conversion_window_text"),
    pytest.param({"conversion_window_days": True}, "conversion_window_days", id="conversion_window_boolean"),
    pytest.param({"conversion_window_days": None}, "conversion_window_days", id="conversion_window_null"),
]


@pytest.mark.parametrize("overrides, field", _INVALID_CURSOR_VALUES)
def test_invalid_cursor_value_is_a_config_error(mocker, overrides, field):
    resolve_components = mocker.spy(ConfigComponentsResolver, "resolve_components")
    config = _config([{"query": _INCREMENTAL_QUERY, "table_name": "incremental_query"}], **overrides)

    with pytest.raises(AirbyteTracedException) as error:
        _build_streams(config)

    assert error.value.failure_type == FailureType.config_error
    assert f"Invalid configuration: {field} " in error.value.message
    resolve_components.assert_not_called()


@pytest.mark.parametrize("overrides, field", _INVALID_CURSOR_VALUES)
def test_invalid_cursor_value_fails_check(mocker, overrides, field):
    resolve_components = mocker.spy(ConfigComponentsResolver, "resolve_components")
    config = _config([{"query": _INCREMENTAL_QUERY, "table_name": "incremental_query"}], **overrides)

    status = SourceGoogleAds(None, config, None).check(logging.getLogger("airbyte"), config)

    assert status.status == Status.FAILED
    assert status.message.startswith(f"Invalid configuration: {field} ")
    resolve_components.assert_not_called()


@pytest.mark.parametrize(
    "overrides, removed_keys",
    [
        pytest.param({}, ("start_date", "conversion_window_days"), id="absent"),
        pytest.param({"end_date": ""}, (), id="empty_end_date"),
        pytest.param({"end_date": "2024-06-30"}, (), id="end_date"),
        pytest.param({"conversion_window_days": 0}, (), id="conversion_window_minimum"),
        pytest.param({"conversion_window_days": 1095}, (), id="conversion_window_maximum"),
        pytest.param({"conversion_window_days": 14.0}, (), id="conversion_window_float"),
    ],
)
def test_valid_cursor_values_pass_validation(overrides, removed_keys):
    config = _config([{"query": _INCREMENTAL_QUERY, "table_name": "incremental_query"}], **overrides)
    for key in removed_keys:
        config.pop(key)

    stream_names = [stream.name for stream in _build_streams(config)]

    assert "incremental_query" in stream_names
