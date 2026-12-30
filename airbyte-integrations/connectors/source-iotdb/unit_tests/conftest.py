# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

from typing import Any, Mapping

import pytest
from source_iotdb.config import IoTDBConfig
from source_iotdb.models import TableSchema


@pytest.fixture
def connector_config() -> Mapping[str, Any]:
    return {
        "node_urls": ["127.0.0.1:6667"],
        "username": "root",
        "password": "root",
        "database": "iotdb_test",
        "tables": ["sensor_data"],
        "fetch_size": 2,
        "use_ssl": False,
        "timestamp_precision": "ms",
    }


@pytest.fixture
def parsed_config(connector_config: Mapping[str, Any]) -> IoTDBConfig:
    return IoTDBConfig.from_mapping(connector_config)


@pytest.fixture
def sensor_schema() -> TableSchema:
    return TableSchema.from_describe_rows(
        "sensor_data",
        [
            ("time", "TIMESTAMP", "TIME"),
            ("device_id", "STRING", "TAG"),
            ("region", "STRING", "TAG"),
            ("model", "STRING", "ATTRIBUTE"),
            ("temperature", "FLOAT", "FIELD"),
            ("humidity", "DOUBLE", "FIELD"),
            ("active", "BOOLEAN", "FIELD"),
            ("count", "INT32", "FIELD"),
            ("total", "INT64", "FIELD"),
            ("note", "TEXT", "FIELD"),
            ("received_at", "TIMESTAMP", "FIELD"),
            ("reading_date", "DATE", "FIELD"),
            ("payload", "BLOB", "FIELD"),
        ],
    )
