# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from types import SimpleNamespace

import duckdb
import pytest
from destination_duckdb.destination import DestinationDuckdb, raw_table_identifier

from airbyte_cdk.models import (
    AirbyteMessage,
    AirbyteRecordMessage,
    AirbyteStream,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    SyncMode,
    Type,
)


STREAM_NAMES = [
    "users",
    "Users",
    "my stream",
    "my-stream",
    "a.b",
    'quote"name',
    "semi;colon",
    "dash--comment",
    "t (a INT); CREATE TABLE main.extra AS SELECT 1; CREATE TABLE main.other",
    't" (a INT); CREATE TABLE main.extra AS SELECT 1; CREATE TABLE "other',
]


@pytest.fixture
def database_path(monkeypatch, tmp_path) -> str:
    path = str(tmp_path / "test.duckdb")
    monkeypatch.setattr(DestinationDuckdb, "_get_destination_path", staticmethod(lambda _: path))
    return path


def write(stream_name: str, sync_mode: DestinationSyncMode = DestinationSyncMode.append) -> None:
    stream = AirbyteStream(name=stream_name, json_schema={"type": "object"}, supported_sync_modes=[SyncMode.full_refresh])
    catalog = ConfiguredAirbyteCatalog(
        streams=[ConfiguredAirbyteStream(stream=stream, sync_mode=SyncMode.full_refresh, destination_sync_mode=sync_mode)]
    )
    record = AirbyteMessage(type=Type.RECORD, record=AirbyteRecordMessage(stream=stream_name, data={"id": 1}, emitted_at=0))
    list(DestinationDuckdb().write({"destination_path": "unused"}, catalog, iter([record])))


def tables(database_path: str) -> list:
    with duckdb.connect(database_path) as con:
        return sorted(row[0] for row in con.execute("SELECT table_name FROM information_schema.tables").fetchall())


@pytest.mark.parametrize("stream_name", STREAM_NAMES)
@pytest.mark.parametrize("sync_mode", [DestinationSyncMode.append, DestinationSyncMode.overwrite])
def test_stream_name_creates_one_table_with_its_literal_name(database_path, stream_name, sync_mode):
    write(stream_name, sync_mode)

    assert tables(database_path) == [f"_airbyte_raw_{stream_name}"]
    with duckdb.connect(database_path) as con:
        rows = con.execute(f"SELECT _airbyte_data FROM main.{raw_table_identifier(stream_name)}").fetchall()
    assert rows == [('{"id": 1}',)]


def test_existing_table_of_a_valid_stream_name_is_reused(database_path):
    with duckdb.connect(database_path) as con:
        con.execute(
            "CREATE TABLE main._airbyte_raw_users (_airbyte_ab_id TEXT PRIMARY KEY, _airbyte_emitted_at DATETIME, _airbyte_data JSON)"
        )

    write("users")

    assert tables(database_path) == ["_airbyte_raw_users"]
    with duckdb.connect(database_path) as con:
        assert con.execute("SELECT count(*) FROM main._airbyte_raw_users").fetchone() == (1,)


def test_stream_name_is_quoted_in_the_row_by_row_fallback(database_path, monkeypatch):
    def fail(*args, **kwargs):
        raise ValueError("pyarrow table could not be built")

    monkeypatch.setattr("destination_duckdb.destination.pa", SimpleNamespace(Table=SimpleNamespace(from_pydict=fail)))
    stream_name = "semi;colon"

    write(stream_name)

    assert tables(database_path) == [f"_airbyte_raw_{stream_name}"]


@pytest.mark.parametrize(
    "stream_name, expected",
    [
        ("users", '"_airbyte_raw_users"'),
        ('a"b', '"_airbyte_raw_a""b"'),
    ],
)
def test_raw_table_identifier(stream_name, expected):
    assert raw_table_identifier(stream_name) == expected
