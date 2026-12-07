#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

"""
How values from the config and from HubSpot's API resolve into the dynamic stream definitions.

The manifest builds one stream per custom object returned by `GET /crm/v3/schemas`, and one stream per entry of
`association_streams` and of `custom_object_association_streams`. These tests pin the type each value resolves to,
the stream names it produces, the requests it ends up in, and which association settings are refused before any
stream is built.
"""

import logging
import re
from typing import Any, Dict, List, Mapping, Sequence
from urllib.parse import parse_qs, urlparse

import freezegun
import pytest
import yaml

from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.models.airbyte_protocol import Status as ConnectionStatus
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import discover, read
from airbyte_cdk.test.state_builder import StateBuilder
from airbyte_cdk.utils.traced_exception import AirbyteTracedException

from .conftest import get_source, read_from_stream


logger = logging.getLogger("airbyte")

SCHEMAS_URL = "https://api.hubapi.com/crm/v3/schemas"

# `dynamic_streams` names each resolved stream after the position of its resolver in the manifest.
CUSTOM_OBJECTS_RESOLVER = "dynamic_stream_0"
RESOLVER_BY_CONFIG_KEY = {
    "association_streams": "dynamic_stream_1",
    "custom_object_association_streams": "dynamic_stream_2",
}

# The objects the spec offers for `association_streams`, in spec order. Kept in sync by `test_standard_objects_match_the_spec`.
STANDARD_OBJECTS = [
    "appointments",
    "calls",
    "carts",
    "communications",
    "companies",
    "contacts",
    "courses",
    "deals",
    "discounts",
    "emails",
    "feedback_submissions",
    "fees",
    "goals",
    "invoices",
    "leads",
    "line_items",
    "listings",
    "meetings",
    "notes",
    "orders",
    "payments",
    "postal_mail",
    "projects",
    "quotes",
    "services",
    "subscriptions",
    "tasks",
    "taxes",
    "tickets",
]

# Values made only of delimiter and punctuation characters. Each is plain text, with no whitespace at either end.
# The validator refuses `{`, `\` and `#` in `from_object` and `to_object`; how those values resolve is pinned anyway.
PUNCTUATION_VALUES = {
    "colon_and_space": ".: .",
    "brackets": "[.]",
    "braces": "{.}",
    "lone_braces": ".}{.",
    "commas": ".,.",
    "hash": ". # .",
    "backslash": ".\\.",
    "newline_in_the_middle": ".\n.",
}

# Values that hold quote characters. A value that reads as a quoted literal is read without its quotes.
QUOTED_VALUES = {
    "quoted": "'.'",
    "unbalanced_quotes": ".'\"",
}

# Today's resolved stream name for each entry. The name mappings are unchanged, so these must not change either.
STREAM_NAMES = [
    ("association_streams", {"from_object": "deals", "to_object": "contacts"}, "associations_deals_contacts"),
    ("association_streams", {"from_object": "deals", "to_object": "contacts", "stream_name": "Deals to contacts"}, "Deals to contacts"),
    ("association_streams", {"from_object": "deals", "to_object": "contacts", "stream_name": "Report #1"}, "Report"),
    ("association_streams", {"from_object": "deals", "to_object": "contacts", "stream_name": " Padded name "}, "Padded name"),
    ("association_streams", {"from_object": "deals", "to_object": "contacts", "stream_name": '"Quoted name"'}, "Quoted name"),
    ("association_streams", {"from_object": "deals", "to_object": "contacts", "stream_name": "Bob's links"}, "Bob's links"),
    ("association_streams", {"from_object": "deals", "to_object": "contacts", "stream_name": "Liens Été"}, "Liens Été"),
    ("association_streams", {"from_object": "deals", "to_object": "contacts", "stream_name": "Links \U0001f4c8"}, "Links \U0001f4c8"),
    ("association_streams", {"from_object": "deals", "to_object": "contacts", "stream_name": "Budget {FY26}"}, "Budget {FY26}"),
    ("association_streams", {"from_object": "deals", "to_object": "contacts", "stream_name": "C:\\data\\q1"}, "C:\\data\\q1"),
    (
        "custom_object_association_streams",
        {"from_object": "p_my_custom_object", "to_object": "contacts"},
        "associations_p_my_custom_object_contacts",
    ),
    ("custom_object_association_streams", {"from_object": "2-12345", "to_object": "companies"}, "associations_2-12345_companies"),
    (
        "custom_object_association_streams",
        {"from_object": " p_my_custom_object ", "to_object": "contacts"},
        "associations_ p_my_custom_object _contacts",
    ),
    (
        "custom_object_association_streams",
        {"from_object": "'p_my_custom_object'", "to_object": "contacts"},
        "associations_'p_my_custom_object'_contacts",
    ),
    (
        "custom_object_association_streams",
        {"from_object": "p_my_custom_object", "to_object": "contacts", "stream_name": "links {.}"},
        "links {.}",
    ),
    # The validator refuses this entry, because its `to_object` contains `#`.
    (
        "custom_object_association_streams",
        {"from_object": "p_my_custom_object", "to_object": "contacts # cars"},
        "associations_p_my_custom_object_contacts",
    ),
]

# Settings that are refused in every field, and the end of the message that refuses them.
REFUSED_VALUES = {
    "double_brace": ("links{{}}", "must not contain `{` or `\\`."),
    "brace_percent": ("links{%%}", "must not contain `{` or `\\`."),
    "brace_hash": ("links{##}", "must not contain `{` or `\\`."),
    # A stream name may contain `{` or `\` only when it resolves to the text typed. Each of these resolves to other text.
    "braces_split_across_literals": ("'links{' '{ x }}'", "must not contain `{` or `\\`."),
    "escaped_braces": ('"links\\x7b\\x7b x }}"', "must not contain `{` or `\\`."),
    "escaped_braces_with_a_tag": ('!!str "links\\x7b\\x7b x }}"', "must not contain `{` or `\\`."),
    "quoted_brace": ('"links {.}"', "must not contain `{` or `\\`."),
    "padded_brace": (" links {.} ", "must not contain `{` or `\\`."),
    "brace_before_a_comment": ("links {.} # .", "must not contain `{` or `\\`."),
    "brace_on_a_second_line": ("links\n{.}", "must not contain `{` or `\\`."),
    "number": (5, "must be a string."),
}
# Settings that are refused in `from_object` and `to_object` only. A stream name may contain them.
REFUSED_OBJECT_VALUES = {
    "brace": ("links {.}", "must not contain `{` or `\\`."),
    "backslash": ("links \\ .", "must not contain `{` or `\\`."),
    "hash": ("contacts # cars", "must not contain `#`."),
}
NAME_FIELDS = [
    ("association_streams", "stream_name"),
    ("custom_object_association_streams", "stream_name"),
]
OBJECT_FIELDS = [
    ("custom_object_association_streams", "from_object"),
    ("custom_object_association_streams", "to_object"),
]
REFUSED_SETTINGS = [
    pytest.param(config_key, field_name, value, message_end, id=f"{config_key}.{field_name}-{value_id}")
    for fields, values in ((NAME_FIELDS + OBJECT_FIELDS, REFUSED_VALUES), (OBJECT_FIELDS, REFUSED_OBJECT_VALUES))
    for config_key, field_name in fields
    for value_id, (value, message_end) in values.items()
]

# Mocked responses for the custom object association stream between `p_my_custom_object` and `contacts`.
PARENT_SEARCH_URL = "https://api.hubapi.com/crm/v3/objects/p_my_custom_object/search"
PARENT_SEARCH_RESPONSE = {"results": [{"id": "123", "properties": {"hs_lastmodifieddate": "2024-03-01T12:00:00.000Z"}}]}
ASSOCIATIONS_URL = "https://api.hubapi.com/crm/v4/associations/p_my_custom_object/contacts/batch/read"
ASSOCIATIONS_RESPONSE = {
    "results": [
        {
            "from": {"id": "123"},
            "to": [{"toObjectId": "456", "associationTypes": [{"typeId": 1, "category": "USER_DEFINED", "label": "test"}]}],
        }
    ]
}
ASSOCIATION_RECORD = {"from_id": "123", "to_id": "456", "association_type_id": 1, "category": "USER_DEFINED", "label": "test"}

CUSTOM_OBJECT_RECORDS = {
    "results": [
        {
            "id": "1",
            "createdAt": "2024-01-01T00:00:00.000Z",
            "updatedAt": "2024-03-01T12:00:00.000Z",
            "archived": False,
            "properties": {"name": "Rex", "hs_lastmodifieddate": "2024-03-01T12:00:00.000Z"},
        }
    ]
}


def _config(**extra: Any) -> Dict[str, Any]:
    return {
        "start_date": "2021-01-10T00:00:00Z",
        "credentials": {"credentials_title": "Private App Credentials", "access_token": "test_access_token"},
        **extra,
    }


def _custom_object(name: str, fully_qualified_name: str, property_names: Sequence[str] = ("name",)) -> Dict[str, Any]:
    return {
        "name": name,
        "fullyQualifiedName": fully_qualified_name,
        "objectTypeId": "2-7232155",
        "labels": {"singular": "Pet", "plural": "Pets"},
        "properties": [{"name": property_name, "label": "Name", "type": "string", "fieldType": "text"} for property_name in property_names],
    }


def _resolve(requests_mock, config: Mapping[str, Any], custom_objects: Sequence[Mapping[str, Any]] = ()) -> List[Dict[str, Any]]:
    """Return the resolved dynamic stream definitions. This neither validates the config nor builds any component."""
    requests_mock.get(SCHEMAS_URL, json={"results": list(custom_objects)})
    return get_source(config).dynamic_streams


def _streams_of(streams: List[Dict[str, Any]], resolver: str) -> List[Dict[str, Any]]:
    return [stream for stream in streams if stream["dynamic_stream_name"] == resolver]


def _parent_config(stream: Mapping[str, Any]) -> Dict[str, Any]:
    return stream["retriever"]["partition_router"]["underlying_partition_router"]["parent_stream_configs"][0]


def _association_summary(stream: Mapping[str, Any]) -> Dict[str, Any]:
    parent_config = _parent_config(stream)
    parent_stream = parent_config["stream"]
    return {
        "name": stream["name"],
        "from_object": stream["$parameters"]["from_object"],
        "to_object": stream["$parameters"]["to_object"],
        "parent_entity": parent_config["$parameters"]["entity"],
        "cursor_filter_property_field": parent_stream["$parameters"]["cursor_filter_property_field"],
        "cursor_field": parent_stream["incremental_sync"]["cursor_field"],
        "added_cursor_field": parent_stream["transformations"][0]["fields"][0]["path"][0],
    }


def _expected_summary(name: str, from_object: str, to_object: str) -> Dict[str, Any]:
    cursor = "lastmodifieddate" if from_object == "contacts" else "hs_lastmodifieddate"
    return {
        "name": name,
        "from_object": from_object,
        "to_object": to_object,
        "parent_entity": from_object,
        "cursor_filter_property_field": cursor,
        "cursor_field": cursor,
        "added_cursor_field": cursor,
    }


def _replace_strings(node: Any, replacements: Mapping[str, Any]) -> Any:
    """Return a copy of `node` in which every string equal to a key of `replacements` is replaced by its value."""
    if isinstance(node, dict):
        return {key: _replace_strings(value, replacements) for key, value in node.items()}
    if isinstance(node, list):
        return [_replace_strings(value, replacements) for value in node]
    if isinstance(node, str) and node in replacements:
        return replacements[node]
    return node


def _components_with_object_settings(stream: Mapping[str, Any]) -> Dict[str, Mapping[str, Any]]:
    """The stream's parameters, and the custom components that receive `from_object` and `to_object` from them."""
    parent_stream = _parent_config(stream)["stream"]
    return {
        "stream parameters": stream["$parameters"],
        "stream error handler": stream["retriever"]["requester"]["error_handler"],
        "parent stream error handler": parent_stream["retriever"]["requester"]["error_handler"],
        "parent stream pagination strategy": parent_stream["retriever"]["paginator"]["pagination_strategy"],
    }


def _contains_template_delimiter(text: str) -> bool:
    return any(delimiter in text for delimiter in ("{{", "{%", "{#"))


def test_standard_objects_match_the_spec(manifest_path):
    with open(manifest_path) as manifest_file:
        manifest = yaml.safe_load(manifest_file)
    item_properties = manifest["spec"]["connection_specification"]["properties"]["association_streams"]["items"]["properties"]

    assert item_properties["from_object"]["enum"] == STANDARD_OBJECTS
    assert item_properties["to_object"]["enum"] == STANDARD_OBJECTS


def test_standard_association_settings_resolve_to_expected_values(requests_mock):
    pairs = list(zip(STANDARD_OBJECTS, STANDARD_OBJECTS[1:] + STANDARD_OBJECTS[:1]))
    config = _config(association_streams=[{"from_object": from_object, "to_object": to_object} for from_object, to_object in pairs])

    streams = _streams_of(_resolve(requests_mock, config), RESOLVER_BY_CONFIG_KEY["association_streams"])

    assert [_association_summary(stream) for stream in streams] == [
        _expected_summary(f"associations_{from_object}_{to_object}", from_object, to_object) for from_object, to_object in pairs
    ]


def test_custom_object_association_settings_resolve_to_expected_values(requests_mock):
    pairs = [("p_my_custom_object", "contacts"), ("2-12345", "p_my_custom_object"), ("contacts", "2-12345")]
    config = _config(
        custom_object_association_streams=[{"from_object": from_object, "to_object": to_object} for from_object, to_object in pairs]
    )

    streams = _streams_of(_resolve(requests_mock, config), RESOLVER_BY_CONFIG_KEY["custom_object_association_streams"])

    assert [_association_summary(stream) for stream in streams] == [
        _expected_summary(f"associations_{from_object}_{to_object}", from_object, to_object) for from_object, to_object in pairs
    ]


def test_identifiers_typed_with_quotes_resolve_without_the_quotes(requests_mock):
    config = _config(
        custom_object_association_streams=[
            {"from_object": "'p_my_custom_object'", "to_object": "contacts"},
            {"from_object": '"2-12345"', "to_object": "'companies'"},
        ]
    )

    streams = _streams_of(_resolve(requests_mock, config), RESOLVER_BY_CONFIG_KEY["custom_object_association_streams"])

    assert [_association_summary(stream) for stream in streams] == [
        _expected_summary("associations_'p_my_custom_object'_contacts", "p_my_custom_object", "contacts"),
        _expected_summary("associations_\"2-12345\"_'companies'", "2-12345", "companies"),
    ]


@freezegun.freeze_time("2024-03-02T00:00:00Z")
def test_padded_object_identifiers_are_sent_without_the_padding(requests_mock):
    config = _config(
        start_date="2024-03-01T00:00:00Z",
        custom_object_association_streams=[{"from_object": " p_my_custom_object ", "to_object": " contacts ", "stream_name": "links"}],
    )
    requests_mock.get(SCHEMAS_URL, json={"results": []})
    parent_search = requests_mock.post(PARENT_SEARCH_URL, json=PARENT_SEARCH_RESPONSE)
    associations = requests_mock.post(ASSOCIATIONS_URL, json=ASSOCIATIONS_RESPONSE)

    output = read_from_stream(config, "links", SyncMode.full_refresh)

    assert not output.errors
    assert [record.record.data for record in output.records] == [ASSOCIATION_RECORD]
    assert parent_search.call_count == 1
    assert associations.call_count == 1


@pytest.mark.parametrize(
    "config_key, entry, expected_name",
    STREAM_NAMES,
    ids=[f"{config_key}-{index}" for index, (config_key, _, _) in enumerate(STREAM_NAMES)],
)
def test_association_stream_names_are_unchanged(requests_mock, config_key, entry, expected_name):
    streams = _streams_of(_resolve(requests_mock, _config(**{config_key: [entry]})), RESOLVER_BY_CONFIG_KEY[config_key])

    assert [stream["name"] for stream in streams] == [expected_name]


@pytest.mark.parametrize("stream_name", ["links: weekly", "2024", "[links]", "yes"])
def test_stream_names_that_do_not_resolve_to_text_are_still_refused(requests_mock, stream_name):
    config = _config(association_streams=[{"from_object": "deals", "to_object": "contacts", "stream_name": stream_name}])

    with pytest.raises(ValueError, match=r"^Expected stream name .* to be a string"):
        _resolve(requests_mock, config)


@pytest.mark.parametrize("value", PUNCTUATION_VALUES.values(), ids=PUNCTUATION_VALUES.keys())
@pytest.mark.parametrize("config_key", RESOLVER_BY_CONFIG_KEY.keys())
def test_object_settings_resolve_to_the_same_text(requests_mock, config_key, value):
    config = _config(
        **{
            config_key: [
                {"from_object": "p_plain_from", "to_object": "p_plain_to", "stream_name": "plain"},
                {"from_object": value, "to_object": value, "stream_name": "links"},
            ]
        }
    )

    plain_stream, stream = _streams_of(_resolve(requests_mock, config), RESOLVER_BY_CONFIG_KEY[config_key])

    for location, component in _components_with_object_settings(stream).items():
        assert isinstance(component["from_object"], str) and component["from_object"] == value, location
        assert isinstance(component["to_object"], str) and component["to_object"] == value, location
    assert isinstance(_parent_config(stream)["$parameters"]["entity"], str)
    # Apart from the values themselves, the definition is the same as for plain values: same keys, same types.
    assert stream == _replace_strings(plain_stream, {"p_plain_from": value, "p_plain_to": value, "plain": "links"})


@pytest.mark.parametrize("value", QUOTED_VALUES.values(), ids=QUOTED_VALUES.keys())
@pytest.mark.parametrize("config_key", RESOLVER_BY_CONFIG_KEY.keys())
def test_object_settings_with_quotes_resolve_to_strings(requests_mock, config_key, value):
    config = _config(**{config_key: [{"from_object": value, "to_object": value, "stream_name": "links"}]})

    (stream,) = _streams_of(_resolve(requests_mock, config), RESOLVER_BY_CONFIG_KEY[config_key])

    for location, component in _components_with_object_settings(stream).items():
        assert isinstance(component["from_object"], str), location
        assert isinstance(component["to_object"], str), location
    assert isinstance(_parent_config(stream)["$parameters"]["entity"], str)


def test_object_settings_of_other_types_resolve_to_strings(requests_mock):
    config = _config(
        custom_object_association_streams=[
            {"from_object": 12345, "to_object": 67890, "stream_name": "numbers"},
            {"from_object": ["p_one", "p_two"], "to_object": ["p_three"], "stream_name": "lists"},
            {"from_object": True, "to_object": False, "stream_name": "booleans"},
        ]
    )

    streams = _streams_of(_resolve(requests_mock, config), RESOLVER_BY_CONFIG_KEY["custom_object_association_streams"])

    assert [stream["name"] for stream in streams] == ["numbers", "lists", "booleans"]
    for stream in streams:
        assert isinstance(stream["$parameters"]["from_object"], str), stream["name"]
        assert isinstance(stream["$parameters"]["to_object"], str), stream["name"]
        assert isinstance(_parent_config(stream)["$parameters"]["entity"], str), stream["name"]


@pytest.mark.parametrize("config_key, field_name, value, message_end", REFUSED_SETTINGS)
def test_association_setting_is_refused_before_any_request(requests_mock, config_key, field_name, value, message_end):
    entry = {"from_object": "p_my_custom_object", "to_object": "contacts", "stream_name": "links"}
    entry[field_name] = value
    config = _config(**{config_key: [{"from_object": "deals", "to_object": "contacts"}, entry]})
    schemas = requests_mock.get(SCHEMAS_URL, json={"results": []})
    source = get_source(config)

    with pytest.raises(AirbyteTracedException) as raised:
        source.streams(config)
    connection_status = source.check(logger, config)

    expected_message = f"`{config_key}[1].{field_name}` {message_end}"
    assert raised.value.failure_type == FailureType.config_error
    assert raised.value.message == expected_message
    assert connection_status.status == ConnectionStatus.FAILED
    assert f"`{config_key}[1].{field_name}`" in connection_status.message
    if isinstance(value, str):
        assert value not in raised.value.message
    assert not schemas.called
    assert requests_mock.call_count == 0


@pytest.mark.parametrize("config_key", RESOLVER_BY_CONFIG_KEY.keys())
def test_association_object_setting_with_a_brace_is_refused(requests_mock, config_key):
    config = _config(**{config_key: [{"from_object": "deals", "to_object": "p_{.}"}]})
    requests_mock.get(SCHEMAS_URL, json={"results": []})

    with pytest.raises(AirbyteTracedException, match=re.escape(f"`{config_key}[0].to_object` must not contain")):
        get_source(config).streams(config)
    assert requests_mock.call_count == 0


def test_refused_association_setting_fails_discover_and_read(requests_mock):
    config = _config(
        custom_object_association_streams=[{"from_object": "p_my_custom_object", "to_object": "contacts", "stream_name": "links{{}}"}]
    )
    requests_mock.get(SCHEMAS_URL, json={"results": []})

    discover_output = discover(get_source(config), config, expecting_exception=True)
    read_output = read_from_stream(config, "contacts", SyncMode.full_refresh, expecting_exception=True)

    for output in (discover_output, read_output):
        assert output.errors
        error = output.errors[-1].trace.error
        assert error.failure_type == FailureType.config_error
        assert error.message == "`custom_object_association_streams[0].stream_name` must not contain `{` or `\\`."
    assert requests_mock.call_count == 0


@pytest.mark.parametrize("stream_name", ["links {.}", "links \\ .", "Budget {FY26}", "C:\\data\\q1"])
def test_stream_names_with_a_brace_or_backslash_sync_under_that_name(requests_mock, mock_dynamic_schema_requests, stream_name):
    config = _config(
        start_date="2024-03-01T00:00:00Z",
        custom_object_association_streams=[{"from_object": "p_my_custom_object", "to_object": "contacts", "stream_name": stream_name}],
    )
    requests_mock.get(SCHEMAS_URL, json={"results": []})
    requests_mock.post(PARENT_SEARCH_URL, json=PARENT_SEARCH_RESPONSE)
    requests_mock.post(ASSOCIATIONS_URL, json=ASSOCIATIONS_RESPONSE)

    # `discover` runs on the real clock: with time frozen, the API budget never frees a call.
    catalog_names = [stream.name for stream in discover(get_source(config), config).catalog.catalog.streams]
    with freezegun.freeze_time("2024-03-02T00:00:00Z"):
        output = read_from_stream(config, stream_name, SyncMode.full_refresh)

    assert stream_name in catalog_names
    assert not output.errors
    assert [(record.record.stream, record.record.data) for record in output.records] == [(stream_name, ASSOCIATION_RECORD)]


def test_config_without_association_settings_is_accepted(requests_mock):
    config = _config()
    requests_mock.get(SCHEMAS_URL, json={"results": []})

    stream_names = [stream.name for stream in get_source(config).streams(config)]

    assert "contacts" in stream_names
    assert not any(name.startswith("associations_") for name in stream_names)


def test_accepted_association_settings_build_their_streams(requests_mock):
    # Every entry of STREAM_NAMES except the last, whose `to_object` contains `#`.
    accepted = STREAM_NAMES[:-1]
    config = _config(
        association_streams=[entry for config_key, entry, _ in accepted if config_key == "association_streams"],
        custom_object_association_streams=[entry for config_key, entry, _ in accepted if config_key == "custom_object_association_streams"],
    )
    requests_mock.get(SCHEMAS_URL, json={"results": []})

    stream_names = [stream.name for stream in get_source(config).streams(config)]

    assert [name for name in stream_names if name in {expected for _, _, expected in accepted}] == [expected for _, _, expected in accepted]


def test_custom_object_stream_names_and_entities(requests_mock):
    custom_objects = [
        _custom_object("animals", "p19936848_animals"),
        _custom_object("Cars", "p19936848_Cars"),
        _custom_object("my-object", "p19936848_my-object"),
        _custom_object("form_submissions", "p19936848_form_submissions"),
    ]

    default_streams = _streams_of(_resolve(requests_mock, _config(), custom_objects), CUSTOM_OBJECTS_RESOLVER)
    prefixed_streams = _streams_of(
        _resolve(requests_mock, _config(prefix_colliding_custom_objects=True), custom_objects), CUSTOM_OBJECTS_RESOLVER
    )

    def summary(stream):
        return (
            stream["name"],
            stream["full_refresh_stream"]["name"],
            stream["incremental_stream"]["name"],
            stream["$parameters"]["entity"],
        )

    assert [summary(stream) for stream in default_streams] == [
        ("animals", "animals", "animals", "p19936848_animals"),
        ("Cars", "Cars", "Cars", "p19936848_Cars"),
        ("my-object", "my-object", "my-object", "p19936848_my-object"),
        ("form_submissions", "form_submissions", "form_submissions", "p19936848_form_submissions"),
    ]
    assert [summary(stream) for stream in prefixed_streams] == [
        ("animals", "animals", "animals", "p19936848_animals"),
        ("Cars", "Cars", "Cars", "p19936848_Cars"),
        ("my-object", "my-object", "my-object", "p19936848_my-object"),
        (
            "custom_object_form_submissions",
            "custom_object_form_submissions",
            "custom_object_form_submissions",
            "p19936848_form_submissions",
        ),
    ]


def test_custom_object_entity_without_a_fully_qualified_name(requests_mock):
    streams = _streams_of(_resolve(requests_mock, _config(), [_custom_object("pets", "")]), CUSTOM_OBJECTS_RESOLVER)

    assert [stream["$parameters"]["entity"] for stream in streams] == ["p_pets"]


def test_custom_objects_named_like_python_literals_sync(requests_mock, mock_dynamic_schema_requests):
    names = ["None", "True", "False", "2024"]
    custom_objects = [_custom_object(name, f"p19936848_object_{index}") for index, name in enumerate(names)]
    config = _config()
    requests_mock.get(SCHEMAS_URL, json={"results": custom_objects})
    objects = requests_mock.get(re.compile(r"^https://api\.hubapi\.com/crm/v3/objects/p19936848_object_\d+\?"), json=CUSTOM_OBJECT_RECORDS)

    catalog_names = [stream.name for stream in discover(get_source(config), config).catalog.catalog.streams]
    catalog = CatalogBuilder()
    for name in names:
        catalog = catalog.with_stream(name, SyncMode.full_refresh)
    output = read(get_source(config), config, catalog.build())

    assert all(name in catalog_names for name in names)
    assert not output.errors
    assert sorted(record.record.stream for record in output.records) == sorted(names)
    assert objects.call_count == len(names)


def test_custom_object_names_with_punctuation_sync_under_their_catalog_name(requests_mock, mock_dynamic_schema_requests):
    expected_names = {
        "pets\"'": "pets\"'",
        "pets[]": "pets[]",
        "pets:": "pets:",
        "pets%": "pets%",
        "pets#": "pets#",
        "pets{}": "pets{}",
        "pets{{}}": "pets{_}}",
        "pets{%%}": "pets_%%}",
        "pets{##}": "pets_##}",
        "pets{{": "pets{_",
        "pets{{{": "pets{_{",
        "pets{{{{": "pets{_{_",
        "pets{{%": "pets{_%",
        "pets{#{": "pets_#{",
    }
    custom_objects = [_custom_object(name, f"p19936848_pets_{index}") for index, name in enumerate(expected_names)]
    config = _config()
    requests_mock.get(SCHEMAS_URL, json={"results": custom_objects})
    requests_mock.get(re.compile(r"^https://api\.hubapi\.com/crm/v3/objects/p19936848_pets_\d+\?"), json=CUSTOM_OBJECT_RECORDS)

    catalog_names = [stream.name for stream in discover(get_source(config), config).catalog.catalog.streams]
    custom_object_names = [name for name in catalog_names if name.startswith("pets")]
    catalog = CatalogBuilder()
    for name in custom_object_names:
        catalog = catalog.with_stream(name, SyncMode.full_refresh)
    output = read(get_source(config), config, catalog.build())

    assert custom_object_names == list(expected_names.values())
    assert not any(_contains_template_delimiter(name) for name in catalog_names)
    assert not output.errors
    assert sorted(record.record.stream for record in output.records) == sorted(custom_object_names)


@freezegun.freeze_time("2024-03-02T00:00:00Z")
def test_custom_object_search_body_lists_property_names(requests_mock):
    config = _config()
    requests_mock.get(SCHEMAS_URL, json={"results": [_custom_object("pets", "p19936848_pets", ["name", "color", "age"])]})
    search = requests_mock.post("https://api.hubapi.com/crm/v3/objects/p19936848_pets/search", json=CUSTOM_OBJECT_RECORDS)
    state = StateBuilder().with_stream_state("pets", {"updatedAt": "2024-03-01T00:00:00.000Z"}).build()

    output = read_from_stream(config, "pets", SyncMode.incremental, state)

    assert not output.errors
    assert [record.record.stream for record in output.records] == ["pets"]
    assert search.call_count == 1
    assert search.last_request.json() == {
        "sorts": [{"propertyName": "hs_object_id", "direction": "ASCENDING"}],
        "filters": [
            {"propertyName": "hs_lastmodifieddate", "operator": "GTE", "value": 1709251200000},
            {"propertyName": "hs_lastmodifieddate", "operator": "LTE", "value": 1709337600000},
            {"propertyName": "hs_object_id", "operator": "GTE", "value": 0},
        ],
        "properties": ["name", "color", "age"],
        "after": 0,
        "limit": 200,
    }


def test_custom_object_property_names_reach_requests_unchanged(requests_mock):
    property_names = ["name", "notes\"'", "notes[]:", "notes%#", "notes{{}}", "notes{%%}", "notes{##}", "2024"]
    config = _config()
    requests_mock.get(SCHEMAS_URL, json={"results": [_custom_object("pets", "p19936848_pets", property_names)]})
    search = requests_mock.post("https://api.hubapi.com/crm/v3/objects/p19936848_pets/search", json=CUSTOM_OBJECT_RECORDS)
    objects = requests_mock.get("https://api.hubapi.com/crm/v3/objects/p19936848_pets", json=CUSTOM_OBJECT_RECORDS)
    state = StateBuilder().with_stream_state("pets", {"updatedAt": "2024-03-01T00:00:00.000Z"}).build()

    incremental_output = read_from_stream(config, "pets", SyncMode.incremental, state)
    full_refresh_output = read_from_stream(config, "pets", SyncMode.full_refresh)

    assert not incremental_output.errors and not full_refresh_output.errors
    assert search.called and objects.called
    for request in search.request_history:
        assert request.json()["properties"] == property_names
    for request in objects.request_history:
        assert parse_qs(urlparse(request.url).query)["properties"] == [",".join(property_names)]
