#
# Copyright (c) 2025 Airbyte, Inc., all rights reserved.
#

"""
Tests that config-derived custom report values are treated as data in the component
mappings, and that values carrying template syntax are rejected before any stream is built.

Part A (serialization) is exercised through ``dynamic_streams``, which resolves the stream
definitions without running config validation, so it shows that a value cannot change the
structure of a definition even when validation would not catch it. Part B (validation) is
exercised through ``streams``, which runs ``Spec.validate_config`` first.

The last two sections cover the names a custom report may not use as keys, and the validation
of ``property_ids``. The entrypoint checks ``property_ids`` against the spec before the connector
runs, so those tests call ``streams`` directly to reach the connector's own validation.
"""

import json

import pytest
import requests_mock

from airbyte_cdk.models import FailureType, Status, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import _run_command, discover, read
from airbyte_cdk.utils.traced_exception import AirbyteTracedException
from unit_tests.conftest import get_source


BASE_CONFIG = {
    "credentials": {"auth_type": "Service", "credentials_json": "{}"},
    "property_ids": ["111"],
}

# Delimiter probe: every character that matters to YAML, plus a newline, but no brace or
# backslash, so it is NOT caught by validation - only serialization keeps it inert.
STRUCTURAL_PROBE = 'x ]\n      value: "y"\n- type: CustomSchemaTransformation\n  class_name: a.b.Thing'


def _config(**overrides):
    config = {**BASE_CONFIG}
    config["credentials"] = dict(BASE_CONFIG["credentials"])
    config.update(overrides)
    return config


def _report(**overrides):
    report = {"name": "R", "dimensions": ["date"], "metrics": ["sessions"]}
    report.update(overrides)
    return report


def _stream(config, name="R"):
    streams = get_source(config).dynamic_streams
    matches = [s for s in streams if s.get("name") == name]
    assert matches, f"no resolved stream named {name!r}"
    return matches[0]


def _collect_types(node):
    """Every value of a 'type' key anywhere in the resolved stream definition."""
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


# --- Part A: a config value cannot change the structure of the definition --------------------


def test_structural_probe_adds_no_component():
    """A dimension made of YAML delimiters must not inject a component node."""
    stream = _stream(_config(custom_reports_array=[_report(dimensions=[STRUCTURAL_PROBE])]))
    # The injected marker never appears; the only transformation types are the ones the manifest writes.
    assert "CustomSchemaTransformation" not in _collect_types(stream)
    # The probe survives as one intact dimension string in the request body.
    dimension_names = [d["name"] for d in stream["retriever"]["requester"]["request_body_json"]["dimensions"]]
    assert dimension_names == [STRUCTURAL_PROBE]


@pytest.mark.parametrize("field", ["dimensions", "metrics"])
def test_delimiter_probe_stays_one_string(field):
    probe = 'a", "b": [1], #c'
    stream = _stream(_config(custom_reports_array=[_report(**{field: [probe]})]))
    key = "dimensions" if field == "dimensions" else "metrics"
    names = [entry["name"] for entry in stream["retriever"]["requester"]["request_body_json"][key]]
    assert names == [probe]


def test_ordinary_values_resolve_as_expected():
    stream = _stream(_config(custom_reports_array=[_report(dimensions=["date", "country"], metrics=["sessions", "activeUsers"])]))
    body = stream["retriever"]["requester"]["request_body_json"]
    assert [d["name"] for d in body["dimensions"]] == ["date", "country"]
    assert [m["name"] for m in body["metrics"]] == ["sessions", "activeUsers"]
    assert stream["primary_key"] == ["property_id", "date", "country"]


# --- Part B: template syntax is rejected before streams are built ----------------------------


@pytest.mark.parametrize("opener", ["{{", "{%", "{#"])
@pytest.mark.parametrize(
    "mutate",
    [
        lambda op: _report(dimensions=[f"date{op} config }}"]),
        lambda op: _report(metrics=[f"sessions{op} config }}"]),
        lambda op: _report(name=f"R{op} config }}"),
        lambda op: _report(
            dimensionFilter={
                "filter_type": "filter",
                "field_name": "country",
                "filter": {"filter_name": "stringFilter", "value": f"US{op} config['credentials'] }}"},
            }
        ),
    ],
    ids=["dimension", "metric", "name", "filter_value"],
)
def test_template_syntax_rejected(opener, mutate):
    config = _config(custom_reports_array=[mutate(opener)])
    with pytest.raises(AirbyteTracedException):
        get_source(config).streams(config=config)


@pytest.mark.parametrize("bad", ["{", "\\"])
@pytest.mark.parametrize("field", ["name", "dimensions", "metrics"])
def test_strict_fields_reject_brace_and_backslash(field, bad):
    value = f"value{bad}here"
    report = _report(**({field: value} if field == "name" else {field: [value]}))
    config = _config(custom_reports_array=[report])
    with pytest.raises(AirbyteTracedException):
        get_source(config).streams(config=config)


def test_filter_value_allows_regex_braces():
    """A lone brace/backslash is legal in a non-strict field (e.g. a regex filter value)."""
    config = _config(
        custom_reports_array=[
            _report(
                dimensionFilter={
                    "filter_type": "filter",
                    "field_name": "country",
                    "filter": {"filter_name": "stringFilter", "value": r"\d{3}"},
                }
            )
        ]
    )
    # Must not raise.
    get_source(config).streams(config=config)


def test_config_without_custom_reports_passes():
    get_source(_config()).streams(config=_config())


# --- Stream names resolve exactly as they do today -------------------------------------------


@pytest.mark.parametrize(
    "name, resolved",
    [
        ("Report #1", "Report"),
        ("  spaced  ", "spaced"),
        ('"quoted"', "quoted"),
    ],
)
def test_stream_names_unchanged(name, resolved):
    streams = get_source(_config(custom_reports_array=[_report(name=name)])).dynamic_streams
    names = {s.get("name") for s in streams}
    assert resolved in names


# --- Non-ASCII round trip --------------------------------------------------------------------


def test_non_ascii_filter_value_roundtrip():
    probe = "café \U0001f600 déjà"
    stream = _stream(
        _config(
            custom_reports_array=[
                _report(
                    dimensionFilter={
                        "filter_type": "filter",
                        "field_name": "country",
                        "filter": {"filter_name": "stringFilter", "value": probe},
                    }
                )
            ]
        )
    )
    filter_value = stream["retriever"]["requester"]["request_body_json"]["dimensionFilter"]["filter"]["stringFilter"]["value"]
    assert filter_value == probe


# --- Reserved report keys --------------------------------------------------------------------


def _reserved_key_message(index, key):
    return f"Invalid custom report configuration at custom_reports_array[{index}].{key}: this key is reserved and cannot be set in a custom report."


def _property_ids_message(position):
    return f"Invalid configuration at {position}: property IDs must be a list of strings that contain only digits."


def _custom_report_stream_names(config):
    """Names of the streams built for the custom report ``R`` (default reports left out)."""
    return sorted(stream.name for stream in get_source(config).streams(config=config) if stream.name.startswith("R"))


@pytest.mark.parametrize("value", [[1, "x"], [0, "x"], "x", None], ids=["second_position", "first_position", "string", "null"])
@pytest.mark.parametrize("key", ["source_config_0", "source_config_1", "source_config_2"])
def test_reserved_report_key_rejected_whatever_its_value(key, value):
    config = _config(custom_reports_array=[_report(**{key: value})])
    with pytest.raises(AirbyteTracedException) as exc_info:
        get_source(config).streams(config=config)
    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.message == _reserved_key_message(0, key)


@pytest.mark.parametrize("command", ["check", "discover", "read"])
def test_reserved_report_key_fails_every_command_before_any_request(command, tmp_path):
    config = _config(custom_reports_array=[_report(), _report(name="S", source_config_1=[1, "marker-value"])])
    expected_message = _reserved_key_message(1, "source_config_1")
    with requests_mock.Mocker() as http_mocker:
        if command == "check":
            config_path = tmp_path / "config.json"
            config_path.write_text(json.dumps(config))
            output = _run_command(get_source(config), ["check", "--config", str(config_path)], expecting_exception=True)
        elif command == "discover":
            output = discover(get_source(config), config, expecting_exception=True)
        else:
            catalog = CatalogBuilder().with_stream("R", SyncMode.full_refresh).build()
            output = read(get_source(config), config, catalog, expecting_exception=True)
        requests_sent = http_mocker.call_count

    errors = [message.trace.error for message in output.errors]
    assert [(error.failure_type, error.message) for error in errors] == [(FailureType.config_error, expected_message)]
    assert "marker-value" not in errors[0].internal_message
    if command == "check":
        statuses = [message.connectionStatus for message in output.connection_status_messages]
        assert [(status.status, status.message) for status in statuses] == [(Status.FAILED, expected_message)]
    assert requests_sent == 0


@pytest.mark.parametrize("key", ["source_config_", "source_config_1a", "my_source_config_1"])
def test_report_key_outside_the_reserved_names_is_accepted(key):
    config = _config(custom_reports_array=[_report(**{key: [1, "x"]})])
    assert _custom_report_stream_names(config) == ["R"]


# --- Property IDs ----------------------------------------------------------------------------


@pytest.mark.parametrize(
    "property_ids, position",
    [
        (["12a"], "property_ids[0]"),
        (["1 2"], "property_ids[0]"),
        ([1234], "property_ids[0]"),
        (["1234", "56-78"], "property_ids[1]"),
        ("1234", "property_ids"),
    ],
    ids=["letter", "space", "number", "second_item", "not_a_list"],
)
def test_invalid_property_ids_rejected(property_ids, position):
    config = _config(property_ids=property_ids, custom_reports_array=[_report()])
    with pytest.raises(AirbyteTracedException) as exc_info:
        get_source(config).streams(config=config)
    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.message == _property_ids_message(position)


@pytest.mark.parametrize(
    "property_ids, stream_names",
    [
        (["1234"], ["R"]),
        (["1234", "5678"], ["R", "RProperty5678"]),
        ([""], ["R"]),
    ],
    ids=["one_id", "two_ids", "empty_string"],
)
def test_valid_property_ids_accepted(property_ids, stream_names):
    config = _config(property_ids=property_ids, custom_reports_array=[_report()])
    assert _custom_report_stream_names(config) == stream_names
