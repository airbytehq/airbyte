# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Create the deterministic table used by the connector acceptance tests.

This script targets the dedicated test database configured in secrets/config.json.
It drops and recreates the ``sensor_reading`` table before inserting the fixture rows.
"""

from __future__ import annotations

import json
from datetime import date
from pathlib import Path

from iotdb.table_session import TableSession, TableSessionConfig
from iotdb.utils.IoTDBConstants import TSDataType
from iotdb.utils.Tablet import ColumnType, Tablet
from source_iotdb.config import IoTDBConfig
from source_iotdb.connection import IoTDBConnection
from source_iotdb.sql import quote_identifier


TABLE_NAME = "sensor_reading"
BASE_MS = 1_700_000_000_000


def main() -> None:
    with Path("secrets/config.json").open(encoding="utf-8") as file:
        raw_config = json.load(file)
    config = IoTDBConfig.from_mapping(raw_config)
    connection = IoTDBConnection(config)
    try:
        precision = connection.timestamp_precision()
    finally:
        connection.close()
    factor = {"ms": 1, "us": 1_000, "ns": 1_000_000}[precision]
    base = BASE_MS * factor

    session = TableSession(
        TableSessionConfig(
            node_urls=list(config.node_urls),
            username=config.username,
            password=config.password,
            database=config.database,
            use_ssl=config.use_ssl,
            ca_certs=config.ca_certificate_path,
            connection_timeout_in_ms=config.connection_timeout_ms,
            client_cert=config.client_certificate_path,
            client_key=config.client_key_path,
        )
    )
    try:
        session.execute_non_query_statement(f"DROP TABLE IF EXISTS {quote_identifier(TABLE_NAME)}")
        session.execute_non_query_statement(
            f"CREATE TABLE {quote_identifier(TABLE_NAME)} ("
            "device_id STRING TAG, region STRING TAG, model STRING ATTRIBUTE, "
            "temperature FLOAT FIELD, humidity DOUBLE FIELD, active BOOLEAN FIELD, "
            "note TEXT FIELD, received_at TIMESTAMP FIELD, reading_date DATE FIELD, payload BLOB FIELD)"
        )
        session.insert(
            Tablet(
                TABLE_NAME,
                [
                    "device_id",
                    "region",
                    "model",
                    "temperature",
                    "humidity",
                    "active",
                    "note",
                    "received_at",
                    "reading_date",
                    "payload",
                ],
                [
                    TSDataType.STRING,
                    TSDataType.STRING,
                    TSDataType.STRING,
                    TSDataType.FLOAT,
                    TSDataType.DOUBLE,
                    TSDataType.BOOLEAN,
                    TSDataType.TEXT,
                    TSDataType.TIMESTAMP,
                    TSDataType.DATE,
                    TSDataType.BLOB,
                ],
                [
                    [
                        "d1",
                        "east",
                        "m1",
                        21.5,
                        40.25,
                        True,
                        "alpha",
                        base + 500 * factor,
                        date(2024, 1, 2),
                        b"\x00\x01abc",
                    ],
                    ["d1", "west", "m1", -1.5, None, False, None, None, None, None],
                    ["d2", "east", None, 0.0, 0.0, True, "", 0, date(2024, 1, 3), b""],
                    [None, None, None, 1.5, None, None, None, None, None, None],
                ],
                [base, base, base + 1_000 * factor, base + 1_500 * factor],
                [
                    ColumnType.TAG,
                    ColumnType.TAG,
                    ColumnType.ATTRIBUTE,
                    ColumnType.FIELD,
                    ColumnType.FIELD,
                    ColumnType.FIELD,
                    ColumnType.FIELD,
                    ColumnType.FIELD,
                    ColumnType.FIELD,
                    ColumnType.FIELD,
                ],
            )
        )
    finally:
        session.close()
    print(f"Created acceptance fixture table {TABLE_NAME!r} with timestamp precision {precision}.")


if __name__ == "__main__":
    main()
