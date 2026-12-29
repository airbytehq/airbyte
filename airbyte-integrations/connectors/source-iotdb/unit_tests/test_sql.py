# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

import pytest
from source_iotdb.models import TableSchema
from source_iotdb.sql import (
    build_keyset_predicate,
    build_select_query,
    build_time_floor_predicate,
    quote_identifier,
    quote_string_literal,
)


def test_quote_identifier() -> None:
    assert quote_identifier("sensor data") == '"sensor data"'
    assert quote_identifier('a"b') == '"a""b"'


def test_quote_string_literal() -> None:
    assert quote_string_literal("O'Reilly") == "'O''Reilly'"
    assert quote_string_literal("a\\b") == "'a\\b'"


def test_select_query_with_keyset() -> None:
    schema = TableSchema.from_describe_rows(
        "sensor_data",
        [
            ("time", "TIMESTAMP", "TIME"),
            ("device_id", "STRING", "TAG"),
            ("region", "STRING", "TAG"),
            ("value", "DOUBLE", "FIELD"),
        ],
    )
    predicate = build_keyset_predicate(schema, 100, ("d1", "east"))
    query = build_select_query(schema, predicate=predicate, limit=50)
    assert query.startswith('SELECT "time", "device_id", "region", "value" FROM "sensor_data" WHERE ')
    assert 'ORDER BY "time" ASC, "device_id" ASC, "region" ASC LIMIT 50' in query
    assert '"time" > 100 OR ("time" = 100 AND "device_id" > \'d1\')' in query
    assert "\"region\" > 'east'" in query


def test_keyset_predicate_without_tags() -> None:
    schema = TableSchema.from_describe_rows(
        "plain_table",
        [("time", "TIMESTAMP", "TIME"), ("value", "DOUBLE", "FIELD")],
    )
    assert build_keyset_predicate(schema, 100, ()) == '("time" > 100)'
    assert build_time_floor_predicate(schema, 100) == '"time" >= 100'


def test_keyset_predicate_value_count_is_checked() -> None:
    schema = TableSchema.from_describe_rows(
        "sensor_data",
        [("time", "TIMESTAMP", "TIME"), ("device_id", "STRING", "TAG")],
    )
    with pytest.raises(ValueError, match="tag values"):
        build_keyset_predicate(schema, 100, ())


def test_query_requires_positive_limit() -> None:
    schema = TableSchema.from_describe_rows(
        "plain_table",
        [("time", "TIMESTAMP", "TIME"), ("value", "DOUBLE", "FIELD")],
    )
    with pytest.raises(ValueError, match="limit"):
        build_select_query(schema, predicate=None, limit=0)
