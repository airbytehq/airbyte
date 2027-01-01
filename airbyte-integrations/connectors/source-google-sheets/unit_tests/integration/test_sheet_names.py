#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

"""
Sheet titles, custom stream names and header cells resolve as text.

A sheet title comes from the spreadsheet and can be any text. Each test mocks only the exact ranges that a title should produce,
so a request for any other range fails the command.
"""

import json
import tempfile
from copy import deepcopy
from pathlib import Path
from typing import Any, Callable, Dict, List, Mapping, Sequence

import pytest

from airbyte_cdk.cli.source_declarative_manifest._run import handle_local_manifest_command
from airbyte_cdk.models import (
    AirbyteStream,
    AirbyteStreamStatus,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    FailureType,
    SyncMode,
)
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput
from airbyte_cdk.test.mock_http import HttpMocker, HttpResponse
from airbyte_cdk.utils import AirbyteTracedException
from unit_tests.conftest import _YAML_FILE_PATH

from .conftest import GoogleSheetsBaseTest, oauth_credentials
from .conftest.request_builder import RequestBuilder


_SPREADSHEET_ID = "a_spreadsheet_id"
_PLAIN_TITLE = "a_stream_name"
_HEADERS = ["header_1", "header_2"]
_ROWS = [["value_11", "value_12"], ["value_21", "value_22"]]
_BATCH_SIZE = 200
_DEFAULT_BATCH_SIZE = 1000000

_ORDINARY_TITLES = [
    "Sheet1",
    "2024 Q1",
    "Sales (EMEA)",
    "Jim's list",
    "R&D / Ops",
    "Budget {FY26} 50% [Draft] #4",
    "Notes: v2, final",
    "Übersicht",
    "売上",
    "\U0001f4ca",
    "007",
    "2024",
    "True",
    "None",
    "1.0",
    " padded ",
    "a\\b",
]

# Text made only of delimiter and punctuation characters.
_PUNCTUATION = ["{}", "[]", "()", "{:}", "{,}", "[:]", "[,]", "(:)", "(,)", "'", '"', "#", "%", "{{}}", "{%%}", "{##}"]

# A stream name holds no "{{", "{%" or "{#": the "{" that opens one is replaced with "_".
_TITLES_WITH_DELIMITER_PAIRS = [
    ("{{", "{_"),
    ("{{{", "{_{"),
    ("{{{{", "{_{_"),
    ("{{%", "{_%"),
    ("{#{", "_#{"),
    ("{%{#", "_%_#"),
]

# Stream names that custom names resolve to.
_CUSTOM_STREAM_NAMES = [
    ("sales_data", "sales_data"),
    ("Sales Data 2024", "Sales Data 2024"),
    ("Sales (EMEA): Q1, 50% #4 [v2]", "Sales (EMEA): Q1, 50% #4 [v2]"),
    ('"sales_data"', "sales_data"),
    ("'sales data'", "sales data"),
    ("2024", "2024"),
    ("Übersicht", "Übersicht"),
    ("sales {eu}", "sales {eu}"),
    ("a{b", "a{b"),
    ("C:\\data\\q1", "C:\\data\\q1"),
    ("%\\%", "%\\%"),
]

# The resolved values that carry the sheet title.
_SHEET_ID_PATHS = [
    ("schema_loader", "retriever", "requester", "$parameters", "sheet_id"),
    ("schema_loader", "retriever", "requester", "sheet_id"),
    ("retriever", "requester", "$parameters", "sheet_id"),
    ("retriever", "requester", "sheet_id"),
    ("retriever", "partition_router", "$parameters", "sheet_id"),
    ("retriever", "partition_router", "sheet_id"),
]

# The resolved values that carry the stream name to the partition router.
_STREAM_NAME_PATHS = [
    ("retriever", "partition_router", "$parameters", "stream_name"),
    ("retriever", "partition_router", "stream_name"),
]


def _config(**extra: Any) -> Dict[str, Any]:
    return {"spreadsheet_id": _SPREADSHEET_ID, "credentials": oauth_credentials, "batch_size": _BATCH_SIZE, **extra}


def _mock_sheets(
    http_mocker: HttpMocker, titles: Sequence[str], headers: Sequence[str] = _HEADERS, row_count: int = len(_ROWS) + 1
) -> None:
    """Mocks the token request, the list of sheets, and row 1 of each sheet, requested by its exact title."""
    GoogleSheetsBaseTest.authorize(http_mocker)
    sheets = [
        {
            "properties": {
                "sheetId": index,
                "title": title,
                "index": index,
                "sheetType": "GRID",
                "gridProperties": {"rowCount": row_count, "columnCount": len(headers)},
            }
        }
        for index, title in enumerate(titles)
    ]
    http_mocker.get(
        RequestBuilder().with_spreadsheet_id(_SPREADSHEET_ID).with_include_grid_data(False).with_alt("json").build(),
        HttpResponse(json.dumps({"spreadsheetId": _SPREADSHEET_ID, "sheets": sheets}), 200),
    )
    first_row = {"values": [{"formattedValue": header} for header in headers]}
    for title, sheet in zip(titles, sheets):
        http_mocker.get(
            RequestBuilder()
            .with_spreadsheet_id(_SPREADSHEET_ID)
            .with_include_grid_data(True)
            .with_ranges(f"{title}!1:1")
            .with_alt("json")
            .build(),
            HttpResponse(json.dumps({"spreadsheetId": _SPREADSHEET_ID, "sheets": [{**sheet, "data": [{"rowData": [first_row]}]}]}), 200),
        )


def _mock_rows(http_mocker: HttpMocker, title: str, rows: Sequence[Sequence[str]] = _ROWS, end_row: int = 2 + _BATCH_SIZE) -> None:
    """Mocks the data request of a sheet, requested by its exact title."""
    http_mocker.get(
        RequestBuilder.get_account_endpoint()
        .with_spreadsheet_id(_SPREADSHEET_ID)
        .with_ranges(f"{title}!2:{end_row}")
        .with_major_dimension("ROWS")
        .with_alt("json")
        .build(),
        HttpResponse(json.dumps({"spreadsheetId": _SPREADSHEET_ID, "valueRanges": [{"majorDimension": "ROWS", "values": rows}]}), 200),
    )


def _discover(config: Mapping[str, Any]) -> List[AirbyteStream]:
    output = GoogleSheetsBaseTest._discover(dict(config), expecting_exception=False)
    assert not output.errors
    return output.catalog.catalog.streams


def _read(config: Mapping[str, Any], streams: Sequence[AirbyteStream]) -> EntrypointOutput:
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(stream=stream, sync_mode=SyncMode.full_refresh, destination_sync_mode=DestinationSyncMode.overwrite)
            for stream in streams
        ]
    )
    output = GoogleSheetsBaseTest._read(dict(config), catalog)
    assert not output.errors
    return output


def _records_by_stream(output: EntrypointOutput) -> Dict[str, List[Mapping[str, Any]]]:
    records: Dict[str, List[Mapping[str, Any]]] = {}
    for message in output.records:
        records.setdefault(message.record.stream, []).append(message.record.data)
    return records


def _value_at(definition: Mapping[str, Any], path: Sequence[str]) -> Any:
    for key in path:
        definition = definition[key]
    return definition


def _without_title_values(definition: Mapping[str, Any]) -> Dict[str, Any]:
    stripped = deepcopy(dict(definition))
    del stripped["name"]
    for path in _SHEET_ID_PATHS + _STREAM_NAME_PATHS:
        del _value_at(stripped, path[:-1])[path[-1]]
    return stripped


@pytest.fixture
def resolve_streams(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> Callable[[Mapping[str, Any]], List[Dict[str, Any]]]:
    """Returns the resolved dynamic stream definitions, with a request cache of their own."""

    def resolve(config: Mapping[str, Any]) -> List[Dict[str, Any]]:
        monkeypatch.setenv("REQUEST_CACHE_PATH", tempfile.mkdtemp(dir=tmp_path))
        return YamlDeclarativeSource(path_to_yaml=str(_YAML_FILE_PATH), config=dict(config)).dynamic_streams

    return resolve


@pytest.mark.parametrize("title", _ORDINARY_TITLES)
def test_ordinary_title_keeps_its_stream_name_and_ranges(title: str) -> None:
    with HttpMocker() as http_mocker:
        _mock_sheets(http_mocker, [title])
        _mock_rows(http_mocker, title)
        streams = _discover(_config())
        output = _read(_config(), streams)

    assert [stream.name for stream in streams] == [title]
    assert set(streams[0].json_schema["properties"]) == set(_HEADERS)
    assert _records_by_stream(output) == {title: [dict(zip(_HEADERS, row)) for row in _ROWS]}


@pytest.mark.parametrize("custom_stream_name,stream_name", _CUSTOM_STREAM_NAMES)
def test_custom_stream_name_resolves_as_before(custom_stream_name: str, stream_name: str) -> None:
    config = _config(stream_name_overrides=[{"source_stream_name": "Sheet1", "custom_stream_name": custom_stream_name}])
    with HttpMocker() as http_mocker:
        _mock_sheets(http_mocker, ["Sheet1", "Sheet2"])
        streams = _discover(config)

    assert [stream.name for stream in streams] == [stream_name, "Sheet2"]


@pytest.mark.parametrize("title", _PUNCTUATION)
def test_punctuation_title_resolves_as_text(title: str, resolve_streams: Callable[[Mapping[str, Any]], List[Dict[str, Any]]]) -> None:
    with HttpMocker() as http_mocker:
        _mock_sheets(http_mocker, [title, _PLAIN_TITLE])
        _mock_rows(http_mocker, title)
        _mock_rows(http_mocker, _PLAIN_TITLE)
        definition, plain_definition = resolve_streams(_config())
        streams = _discover(_config())
        output = _read(_config(), streams)

    for path in _SHEET_ID_PATHS:
        value = _value_at(definition, path)
        assert type(value) is str and value == title
    assert _without_title_values(definition) == _without_title_values(plain_definition)
    stream_name = title.replace("{{", "{_").replace("{%", "_%").replace("{#", "_#")
    assert definition["name"] == stream_name
    assert [stream.name for stream in streams] == [stream_name, _PLAIN_TITLE]
    expected_records = [dict(zip(_HEADERS, row)) for row in _ROWS]
    assert _records_by_stream(output) == {stream_name: expected_records, _PLAIN_TITLE: expected_records}


@pytest.mark.parametrize("title,stream_name", _TITLES_WITH_DELIMITER_PAIRS)
def test_delimiter_pair_in_title_is_replaced_in_stream_name(
    title: str, stream_name: str, resolve_streams: Callable[[Mapping[str, Any]], List[Dict[str, Any]]]
) -> None:
    with HttpMocker() as http_mocker:
        _mock_sheets(http_mocker, [title])
        _mock_rows(http_mocker, title)
        (definition,) = resolve_streams(_config())
        streams = _discover(_config())
        output = _read(_config(), streams)

    assert not any(pair in stream_name for pair in ("{{", "{%", "{#"))
    assert definition["name"] == stream_name
    assert all(_value_at(definition, path) == title for path in _SHEET_ID_PATHS)
    assert [stream.name for stream in streams] == [stream_name]
    assert _records_by_stream(output) == {stream_name: [dict(zip(_HEADERS, row)) for row in _ROWS]}


# Each pair holds a title that the CDK reads back as other text when it names records (`1.50` as `1.5`, `"Q1"` as `Q1`),
# next to an ordinary sheet or the sheet whose title is that other text.
_TITLES_READ_AS_OTHER_TEXT = [
    ("Sheet1", "1.50"),
    ("Sheet1", "2024.10"),
    ("Sheet1", '"Q1 report"'),
    ("1.5", "1.50"),
    ("2024.1", "2024.10"),
    ("Q1", '"Q1"'),
]


@pytest.mark.parametrize("titles", _TITLES_READ_AS_OTHER_TEXT)
def test_no_sheet_reads_into_another_sheets_stream(titles: Sequence[str]) -> None:
    rows = {title: [[title, f"row {n}"] for n in (1, 2)] for title in titles}
    with HttpMocker() as http_mocker:
        _mock_sheets(http_mocker, titles)
        for title in titles:
            _mock_rows(http_mocker, title, rows=rows[title])
        streams = _discover(_config())
        catalog = ConfiguredAirbyteCatalog(
            streams=[
                ConfiguredAirbyteStream(stream=stream, sync_mode=SyncMode.full_refresh, destination_sync_mode=DestinationSyncMode.overwrite)
                for stream in streams
            ]
        )
        output = GoogleSheetsBaseTest._read(_config(), catalog, expecting_exception=True)

    records = _records_by_stream(output)
    expected = {title: [dict(zip(_HEADERS, row)) for row in rows[title]] for title in titles}
    assert records.get(titles[0]) == expected[titles[0]]
    for stream in streams:
        if records.get(stream.name) or output.get_stream_statuses(stream.name)[-1:] != [AirbyteStreamStatus.INCOMPLETE]:
            assert records.get(stream.name) == expected[stream.name]
    assert all(error.trace.error.failure_type == FailureType.config_error for error in output.errors)


_REJECTED_STREAM_NAME_OVERRIDES = [
    pytest.param([{"source_stream_name": _PLAIN_TITLE, "custom_stream_name": "#{#"}], 1, id="opener_in_first_item"),
    pytest.param([{"source_stream_name": _PLAIN_TITLE, "custom_stream_name": "'\\x7b\\x7b'"}], 1, id="escaped_opener_in_first_item"),
    pytest.param(
        [
            {"source_stream_name": "Sheet1", "custom_stream_name": "sales_data"},
            {"source_stream_name": _PLAIN_TITLE, "custom_stream_name": "#{#"},
        ],
        2,
        id="opener_in_second_item",
    ),
    pytest.param(
        [
            {"source_stream_name": "Sheet1", "custom_stream_name": "sales_data"},
            {"source_stream_name": _PLAIN_TITLE, "custom_stream_name": "'\\x7b\\x7b'"},
        ],
        2,
        id="escaped_opener_in_second_item",
    ),
]


def _assert_rejected(error: AirbyteTracedException, overrides: Sequence[Mapping[str, Any]], item: int) -> None:
    assert error.failure_type == FailureType.config_error
    assert f"the Custom Stream Name of item {item} must be text without {{{{, {{% or {{#" in error.message
    for override in overrides:
        if isinstance(override.get("custom_stream_name"), str):
            assert override["custom_stream_name"] not in error.message
            assert override["custom_stream_name"] not in error.internal_message


@pytest.mark.parametrize("overrides,item", _REJECTED_STREAM_NAME_OVERRIDES)
def test_custom_stream_name_with_template_opener_is_a_config_error(overrides: List[Dict[str, Any]], item: int, requests_mock) -> None:
    config = _config(stream_name_overrides=overrides)
    source = YamlDeclarativeSource(path_to_yaml=str(_YAML_FILE_PATH), config=config)
    with pytest.raises(AirbyteTracedException) as error:
        source.streams(config=config)

    _assert_rejected(error.value, overrides, item)
    assert requests_mock.call_count == 0


@pytest.mark.parametrize(
    "overrides",
    [
        pytest.param([{"source_stream_name": _PLAIN_TITLE, "custom_stream_name": 2024}], id="number"),
        pytest.param([{"source_stream_name": _PLAIN_TITLE}], id="missing"),
    ],
)
def test_custom_stream_name_that_is_not_text_is_a_config_error(overrides: List[Dict[str, Any]], requests_mock) -> None:
    config = _config(stream_name_overrides=overrides)
    source = YamlDeclarativeSource(path_to_yaml=str(_YAML_FILE_PATH), config=config)
    with pytest.raises(AirbyteTracedException) as error:
        source.streams(config=config)

    _assert_rejected(error.value, overrides, 1)
    assert requests_mock.call_count == 0


@pytest.mark.parametrize("command", ["check", "discover", "read"])
@pytest.mark.parametrize("overrides,item", _REJECTED_STREAM_NAME_OVERRIDES)
def test_entrypoint_rejects_custom_stream_name_before_any_request(
    command: str,
    overrides: List[Dict[str, Any]],
    item: int,
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture,
    requests_mock,
) -> None:
    config_path = tmp_path / "config.json"
    config_path.write_text(json.dumps(_config(stream_name_overrides=overrides)))
    args = [command, "--config", str(config_path)]
    if command == "read":
        catalog_path = tmp_path / "catalog.json"
        catalog_path.write_text(json.dumps({"streams": []}))
        args.extend(["--catalog", str(catalog_path)])
    monkeypatch.chdir(_YAML_FILE_PATH.parent)

    if command == "check":
        handle_local_manifest_command(args)
    else:
        with pytest.raises(AirbyteTracedException) as error:
            handle_local_manifest_command(args)
        _assert_rejected(error.value, overrides, item)

    output = capsys.readouterr().out
    if command == "check":
        messages = [json.loads(line) for line in output.splitlines() if line.startswith("{")]
        failed_status = any(message.get("connectionStatus", {}).get("status") == "FAILED" for message in messages)
        config_error = any(message.get("trace", {}).get("error", {}).get("failure_type") == "config_error" for message in messages)
        assert failed_status or config_error
        assert f"Custom Stream Name of item {item} " in output
    for override in overrides:
        assert override["custom_stream_name"] not in output
        assert json.dumps(override["custom_stream_name"])[1:-1] not in output
    assert requests_mock.call_count == 0


@pytest.mark.parametrize(
    "extra",
    [
        pytest.param({}, id="no_overrides"),
        pytest.param({"stream_name_overrides": []}, id="empty_list"),
        pytest.param(
            {"stream_name_overrides": [{"source_stream_name": "#{#", "custom_stream_name": "sales_data"}]}, id="brace_in_source_name"
        ),
    ],
)
def test_stream_name_overrides_that_pass_validation(extra: Dict[str, Any]) -> None:
    with HttpMocker() as http_mocker:
        _mock_sheets(http_mocker, ["Sheet1"])
        streams = _discover(_config(**extra))

    assert [stream.name for stream in streams] == ["Sheet1"]


@pytest.mark.parametrize(
    "headers,fields",
    [
        (["Price", "Price", "Price_A1", "Price_A1_2"], ["Price_A1_3", "Price_B1", "Price_A1", "Price_A1_2"]),
        (["Price_C1", "Price", "Price"], ["Price_C1", "Price_B1", "Price_C1_2"]),
        (["Price", "Price", "Price_A1", "Price_A1"], ["Price_A1", "Price_B1", "Price_A1_C1", "Price_A1_D1"]),
    ],
)
def test_duplicate_headers_do_not_overwrite_another_column(headers: List[str], fields: List[str]) -> None:
    rows = [["10", "20", "30", "40"][: len(headers)], ["50", "60"]]
    with HttpMocker() as http_mocker:
        _mock_sheets(http_mocker, [_PLAIN_TITLE], headers=headers)
        _mock_rows(http_mocker, _PLAIN_TITLE, rows=rows)
        streams = _discover(_config())
        output = _read(_config(), streams)

    assert sorted(streams[0].json_schema["properties"]) == sorted(fields)
    assert _records_by_stream(output) == {_PLAIN_TITLE: [dict(zip(fields, row)) for row in rows]}


def test_header_cells_resolve_as_text(resolve_streams: Callable[[Mapping[str, Any]], List[Dict[str, Any]]]) -> None:
    rows = [[f"value_{row}_{column}" for column in range(len(_PUNCTUATION))] for row in range(2)]
    with HttpMocker() as http_mocker:
        _mock_sheets(http_mocker, [_PLAIN_TITLE], headers=_PUNCTUATION, row_count=len(rows) + 1)
        _mock_rows(http_mocker, _PLAIN_TITLE, rows=rows)
        (definition,) = resolve_streams(_config())
        streams = _discover(_config())
        output = _read(_config(), streams)

    extractor = definition["retriever"]["record_selector"]["extractor"]
    expected_first_row = {"values": [{"formattedValue": header} for header in _PUNCTUATION]}
    assert extractor["$parameters"]["properties_to_match"] == expected_first_row
    assert extractor["properties_to_match"] == expected_first_row
    assert sorted(streams[0].json_schema["properties"]) == sorted(_PUNCTUATION)
    assert _records_by_stream(output) == {_PLAIN_TITLE: [dict(zip(_PUNCTUATION, row)) for row in rows]}


@pytest.mark.parametrize("title", ["2024", "True", "None"])
@pytest.mark.parametrize(
    "extra,batch_size",
    [
        pytest.param({"batch_size": None}, _DEFAULT_BATCH_SIZE, id="default_batch_size"),
        pytest.param({"batch_size": 200}, 200, id="integer_batch_size"),
        pytest.param({"batch_size": 200.0}, 200, id="float_batch_size"),
    ],
)
def test_mapped_values_have_fixed_types(
    title: str, extra: Dict[str, Any], batch_size: int, resolve_streams: Callable[[Mapping[str, Any]], List[Dict[str, Any]]]
) -> None:
    config = {key: value for key, value in _config(**extra).items() if value is not None}
    with HttpMocker() as http_mocker:
        _mock_sheets(http_mocker, [title])
        (definition,) = resolve_streams(config)

    for path in _SHEET_ID_PATHS:
        value = _value_at(definition, path)
        assert type(value) is str and value == title
    partition_router = definition["retriever"]["partition_router"]
    for values in (partition_router, partition_router["$parameters"]):
        assert type(values["row_count"]) is int and values["row_count"] == len(_ROWS) + 1
        assert type(values["batch_size"]) is int and values["batch_size"] == batch_size


def test_whole_float_batch_size_requests_integer_rows() -> None:
    config = _config(batch_size=200.0)
    with HttpMocker() as http_mocker:
        _mock_sheets(http_mocker, [_PLAIN_TITLE])
        _mock_rows(http_mocker, _PLAIN_TITLE, end_row=202)
        streams = _discover(config)
        output = _read(config, streams)

    assert _records_by_stream(output) == {_PLAIN_TITLE: [dict(zip(_HEADERS, row)) for row in _ROWS]}
