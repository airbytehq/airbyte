# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import copy
import os
import tempfile
from pathlib import Path
from urllib.parse import unquote, urlparse

import pytest
import requests_mock
import yaml

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import discover, read


def _get_manifest_path() -> Path:
    ci_path = Path("/airbyte/integration_code/source_declarative_manifest")
    if ci_path.exists():
        return ci_path
    return Path(__file__).parent.parent


_MANIFEST_PATH = _get_manifest_path() / "manifest.yaml"
_BASE_URL = "https://api.airtable.com/v0"
_BASE_ID = "app1"
_TABLE_ID = "tbl1"
_STATIC_STREAM = "base_collaborators"
_TABLE_NAME_FIELD = "_airtable_table_name"
_TEMPLATE_OPENERS = ("{{", "{%", "{#")
_EXPECTED_PATHS = {"/v0/meta/bases", f"/v0/meta/bases/{_BASE_ID}/tables", f"/v0/{_BASE_ID}/{_TABLE_ID}"}

# (base name, table name, stream name, stream name with add_base_id_to_stream_name)
_ORDINARY_NAMES = [
    pytest.param("Base", "Table", "base/table/tbl1", "base/app1/table/tbl1", id="plain_words"),
    pytest.param(
        "Sales Base",
        "Mixed Case Table",
        "sales_base/mixed_case_table/tbl1",
        "sales_base/app1/mixed_case_table/tbl1",
        id="spaces_mixed_case",
    ),
    pytest.param("2026 Plans", "Q4 42", "2026_plans/q4_42/tbl1", "2026_plans/app1/q4_42/tbl1", id="digits"),
    pytest.param("a { b", "c } d", "a_{_b/c_}_d/tbl1", "a_{_b/app1/c_}_d/tbl1", id="single_braces"),
    pytest.param("100% done", "Item #1", "100%_done/item_#1/tbl1", "100%_done/app1/item_#1/tbl1", id="percent_and_hash"),
    pytest.param(
        'The "Main" base', "Bob's table", 'the_"main"_base/bob\'s_table/tbl1', 'the_"main"_base/app1/bob\'s_table/tbl1', id="inner_quotes"
    ),
    pytest.param("Team: Ops", "Notes: weekly", "team:_ops/notes:_weekly/tbl1", "team:_ops/app1/notes:_weekly/tbl1", id="colon"),
    pytest.param("A/B", "In/Out", "a/b/in/out/tbl1", "a/b/app1/in/out/tbl1", id="slash"),
    pytest.param("Données café", "表格", "données_café/表格/tbl1", "données_café/app1/表格/tbl1", id="non_ascii"),
    pytest.param("Base", "\U0001f600 table", "base/\U0001f600_table/tbl1", "base/app1/\U0001f600_table/tbl1", id="outside_bmp"),
]

# Delimiter and punctuation characters only.
_PUNCTUATION_NAMES = [
    pytest.param("'", id="single_quote"),
    pytest.param('"', id="double_quote"),
    pytest.param("'\"", id="both_quotes"),
    pytest.param("[]", id="square_brackets"),
    pytest.param("()", id="round_brackets"),
    pytest.param("{}", id="curly_brackets"),
    pytest.param(":", id="colon"),
    pytest.param(",", id="comma"),
    pytest.param("#", id="hash"),
    pytest.param("%", id="percent"),
    pytest.param("{{}}", id="double_curly_pair"),
    pytest.param("{%%}", id="curly_percent_pair"),
    pytest.param("{##}", id="curly_hash_pair"),
    pytest.param("'\"[]{}:,#%", id="mixed_punctuation"),
]

_LITERAL_LIKE_TABLE_NAMES = [
    pytest.param("2026", id="integer"),
    pytest.param("True", id="boolean"),
    pytest.param("None", id="none"),
    pytest.param("1.50", id="decimal"),
    pytest.param('"Quoted"', id="double_quoted"),
    pytest.param("'Quoted'", id="single_quoted"),
    pytest.param("[1, 2]", id="list"),
    pytest.param("Café", id="accented"),
    pytest.param("\U0001f600", id="emoji"),
]

_OPENER_RUNS = [
    pytest.param("{{", id="two_braces"),
    pytest.param("{{{", id="three_braces"),
    pytest.param("{{{{", id="four_braces"),
    pytest.param("{{%", id="braces_percent"),
    pytest.param("{#{", id="brace_hash_brace"),
]


@pytest.fixture(autouse=True)
def _request_cache_root(monkeypatch, tmp_path):
    monkeypatch.setenv("REQUEST_CACHE_PATH", str(tmp_path))
    monkeypatch.setattr(tempfile, "tempdir", str(tmp_path))


def _use_empty_request_cache():
    # The components resolver caches its responses on disk, keyed by URL, and these tests mock the same URLs with different names.
    os.environ["REQUEST_CACHE_PATH"] = tempfile.mkdtemp()


def _config(add_base_id):
    return {"credentials": {"auth_method": "api_key", "api_key": "key"}, "add_base_id_to_stream_name": add_base_id}


def _get_source(config):
    manifest = yaml.safe_load(_MANIFEST_PATH.read_text())
    return ConcurrentDeclarativeSource(source_config=manifest, config=config, catalog=None, state=None)


def _mock_api(mocker, base_name, table_name):
    mocker.get(f"{_BASE_URL}/meta/bases", json={"bases": [{"id": _BASE_ID, "name": base_name, "permissionLevel": "create"}]})
    mocker.get(
        f"{_BASE_URL}/meta/bases/{_BASE_ID}/tables",
        json={"tables": [{"id": _TABLE_ID, "name": table_name, "fields": [{"name": "Name", "type": "singleLineText"}]}]},
    )
    mocker.get(
        f"{_BASE_URL}/{_BASE_ID}/{_TABLE_ID}",
        json={
            "records": [
                {"id": "rec1", "createdTime": "2024-05-01T00:00:00.000Z", "fields": {"Name": "one"}},
                {"id": "rec2", "createdTime": "2024-05-02T00:00:00.000Z", "fields": {"Name": "two"}},
            ]
        },
    )


def _resolve(base_name, table_name, add_base_id=False):
    _use_empty_request_cache()
    with requests_mock.Mocker() as mocker:
        _mock_api(mocker, base_name, table_name)
        definitions = _get_source(_config(add_base_id)).dynamic_streams
    assert len(definitions) == 1
    return definitions[0]


def _discover_and_read(base_name, table_name, add_base_id=False):
    """Returns the discovered table stream names, the records read from them and the requested URL paths."""
    config = _config(add_base_id)
    _use_empty_request_cache()
    with requests_mock.Mocker() as mocker:
        _mock_api(mocker, base_name, table_name)
        discovered = discover(_get_source(config), config)
        assert not discovered.errors
        stream_names = [stream.name for stream in discovered.catalog.catalog.streams if stream.name != _STATIC_STREAM]

        builder = CatalogBuilder()
        for stream_name in stream_names:
            builder.with_stream(stream_name, SyncMode.full_refresh)
        output = read(_get_source(config), config, builder.build())
        assert not output.errors
        paths = {unquote(urlparse(request.url).path) for request in mocker.request_history}
    return stream_names, [message.record for message in output.records], paths


def _without_names(definition):
    """The resolved stream definition without the three entries that carry a base or table name."""
    definition = copy.deepcopy(definition)
    assert isinstance(definition.pop("name"), str)
    table_name_field = definition["transformations"][0]["fields"][0]
    assert table_name_field["path"] == [_TABLE_NAME_FIELD]
    assert isinstance(table_name_field.pop("table_name"), str)
    assert isinstance(table_name_field["$parameters"].pop("table_name"), str)
    return definition


def _assert_names_are_plain_text(base_name, table_name, add_base_id):
    stream_names, records, paths = _discover_and_read(base_name, table_name, add_base_id)

    assert len(stream_names) == 1
    stream_name = stream_names[0]
    assert isinstance(stream_name, str)
    assert not any(opener in stream_name for opener in _TEMPLATE_OPENERS)
    assert stream_name.endswith(f"/{_TABLE_ID}")
    assert paths == _EXPECTED_PATHS
    assert len(records) == 2
    assert all(record.stream == stream_name for record in records)
    assert all(record.data[_TABLE_NAME_FIELD] == table_name for record in records)
    assert {record.data["_airtable_id"] for record in records} == {"rec1", "rec2"}

    definition = _resolve(base_name, table_name, add_base_id)
    assert definition["name"] == stream_name
    assert _without_names(definition) == _without_names(_resolve("Base", "Table", add_base_id))


@pytest.mark.parametrize("add_base_id", [False, True], ids=["without_base_id", "with_base_id"])
@pytest.mark.parametrize("base_name, table_name, expected_name, expected_name_with_base_id", _ORDINARY_NAMES)
def test_ordinary_names_resolve_to_the_same_stream_names_and_paths(
    base_name, table_name, expected_name, expected_name_with_base_id, add_base_id
):
    expected = expected_name_with_base_id if add_base_id else expected_name

    definition = _resolve(base_name, table_name, add_base_id)
    assert definition["name"] == expected
    assert definition["retriever"]["requester"]["path"] == f"{_BASE_ID}/{_TABLE_ID}"
    assert definition["schema_loader"]["retriever"]["requester"]["path"] == f"meta/bases/{_BASE_ID}/tables"
    assert definition["schema_loader"]["retriever"]["record_selector"]["record_filter"]["$parameters"]["table_id"] == _TABLE_ID
    assert definition["transformations"][0]["fields"][0]["$parameters"] == {"table_name": table_name}

    stream_names, records, paths = _discover_and_read(base_name, table_name, add_base_id)
    assert stream_names == [expected]
    assert paths == _EXPECTED_PATHS
    assert len(records) == 2
    assert all(record.stream == expected for record in records)
    assert all(record.data[_TABLE_NAME_FIELD] == table_name for record in records)


@pytest.mark.parametrize("add_base_id", [False, True], ids=["without_base_id", "with_base_id"])
@pytest.mark.parametrize("base_name", _PUNCTUATION_NAMES)
def test_punctuation_base_name_is_synced_as_data(base_name, add_base_id):
    _assert_names_are_plain_text(base_name, "Table", add_base_id)


@pytest.mark.parametrize("add_base_id", [False, True], ids=["without_base_id", "with_base_id"])
@pytest.mark.parametrize("table_name", _PUNCTUATION_NAMES)
def test_punctuation_table_name_is_synced_as_data(table_name, add_base_id):
    _assert_names_are_plain_text("Base", table_name, add_base_id)


@pytest.mark.parametrize("name", _PUNCTUATION_NAMES)
def test_punctuation_base_and_table_names_are_synced_as_data(name):
    _assert_names_are_plain_text(name, name, False)


@pytest.mark.parametrize("table_name", _LITERAL_LIKE_TABLE_NAMES)
def test_table_name_field_is_the_exact_table_name(table_name):
    stream_names, records, _ = _discover_and_read("Base", table_name)

    assert stream_names == [f"base/{table_name.replace(' ', '_').lower()}/{_TABLE_ID}"]
    assert len(records) == 2
    for record in records:
        assert isinstance(record.data[_TABLE_NAME_FIELD], str)
        assert record.data[_TABLE_NAME_FIELD] == table_name


@pytest.mark.parametrize("name", _OPENER_RUNS)
def test_stream_name_has_no_template_opener_for_runs_of_braces(name):
    for base_name, table_name in ((name, "Table"), ("Base", name), (name, name)):
        stream_names, records, _ = _discover_and_read(base_name, table_name)

        assert len(stream_names) == 1
        assert not any(opener in stream_names[0] for opener in _TEMPLATE_OPENERS)
        assert len(records) == 2
        assert all(record.stream == stream_names[0] for record in records)
        assert all(record.data[_TABLE_NAME_FIELD] == table_name for record in records)


def test_stream_name_replaces_only_the_brace_that_opens_a_template_delimiter():
    assert _resolve("{{}}", "Table")["name"] == "{_}}/table/tbl1"
    assert _resolve("Base", "{%%}")["name"] == "base/_%%}/tbl1"
    assert _resolve("Base", "{##}")["name"] == "base/_##}/tbl1"
    assert _resolve("{ }", "% # }")["name"] == "{_}/%_#_}/tbl1"


def test_every_mapping_value_is_a_single_typed_string_expression():
    manifest = yaml.safe_load(_MANIFEST_PATH.read_text())
    mappings = manifest["dynamic_streams"][0]["components_resolver"]["components_mapping"]

    assert len(mappings) == 6
    for mapping in mappings:
        assert mapping["value_type"] == "string"
        assert mapping["value"].endswith(") }}")
        assert "{{ '%r' | format(" in mapping["value"]
        assert mapping["value"].count("{{ ") == 1
    assert ["transformations", "0", "fields", "0", "$parameters", "table_name"] in [mapping["field_path"] for mapping in mappings]
