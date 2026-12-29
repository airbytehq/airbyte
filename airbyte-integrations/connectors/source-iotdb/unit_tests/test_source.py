# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

import logging
from typing import Any

import pytest
from source_iotdb import SourceIotdb
from source_iotdb.models import TableSchema

from airbyte_cdk.utils.traced_exception import AirbyteTracedException


class FakeConnection:
    available_tables = ["sensor_data", "other_table"]
    precision = "ms"
    fail_on_init = False

    def __init__(self, config: Any) -> None:
        if self.fail_on_init:
            raise RuntimeError("connection refused")
        self.config = config
        self.closed = False

    def timestamp_precision(self) -> str:
        return self.precision

    def list_tables(self) -> list[str]:
        return list(self.available_tables)

    def describe_table(self, table_name: str) -> TableSchema:
        if table_name == "sensor_data":
            return TableSchema.from_describe_rows(
                table_name,
                [
                    ("time", "TIMESTAMP", "TIME"),
                    ("device_id", "STRING", "TAG"),
                    ("value", "DOUBLE", "FIELD"),
                ],
            )
        if table_name == "other_table":
            return TableSchema.from_describe_rows(
                table_name,
                [("time", "TIMESTAMP", "TIME"), ("value", "DOUBLE", "FIELD")],
            )
        raise AssertionError(f"unexpected table {table_name}")

    def close(self) -> None:
        self.closed = True


@pytest.fixture(autouse=True)
def _patch_connection(monkeypatch: pytest.MonkeyPatch) -> None:
    FakeConnection.fail_on_init = False
    monkeypatch.setattr("source_iotdb.source.IoTDBConnection", FakeConnection)


def test_check_connection(connector_config: dict[str, Any]) -> None:
    ok, error = SourceIotdb().check_connection(logging.getLogger("test"), connector_config)
    assert (ok, error) == (True, None)


def test_check_connection_missing_table(connector_config: dict[str, Any]) -> None:
    connector_config["tables"] = ["missing"]
    ok, error = SourceIotdb().check_connection(logging.getLogger("test"), connector_config)
    assert ok is False
    assert "missing" in error


def test_check_connection_invalid_config(connector_config: dict[str, Any]) -> None:
    connector_config.pop("database")
    ok, error = SourceIotdb().check_connection(logging.getLogger("test"), connector_config)
    assert ok is False
    assert "database" in error


def test_check_connection_failure(connector_config: dict[str, Any]) -> None:
    FakeConnection.fail_on_init = True
    ok, error = SourceIotdb().check_connection(logging.getLogger("test"), connector_config)
    assert ok is False
    assert "Unable to connect" in error


def test_discovery_with_table_filter(connector_config: dict[str, Any]) -> None:
    catalog = SourceIotdb().discover(logging.getLogger("test"), connector_config)
    assert [stream.name for stream in catalog.streams] == ["sensor_data"]
    stream = catalog.streams[0]
    assert stream.source_defined_primary_key == [["time"], ["device_id"]]
    assert stream.default_cursor_field == ["time"]


def test_discovery_all_tables_sorted(connector_config: dict[str, Any]) -> None:
    connector_config.pop("tables")
    catalog = SourceIotdb().discover(logging.getLogger("test"), connector_config)
    assert [stream.name for stream in catalog.streams] == ["other_table", "sensor_data"]


def test_discovery_missing_table_is_config_error(connector_config: dict[str, Any]) -> None:
    connector_config["tables"] = ["missing"]
    with pytest.raises(AirbyteTracedException) as exception:
        SourceIotdb().discover(logging.getLogger("test"), connector_config)
    assert exception.value.failure_type.value == "config_error"
