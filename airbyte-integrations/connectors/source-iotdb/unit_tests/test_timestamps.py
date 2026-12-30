# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

from datetime import datetime, timezone

import pytest
from source_iotdb.timestamps import TimestampCodec, detect_timestamp_precision


@pytest.mark.parametrize(
    ("precision", "raw", "expected"),
    [
        ("ms", 1_700_000_000_123, "2023-11-14T22:13:20.123Z"),
        ("us", 1_700_000_000_123_456, "2023-11-14T22:13:20.123456Z"),
        ("ns", 1_700_000_000_123_456_789, "2023-11-14T22:13:20.123456789Z"),
        ("ms", -1, "1969-12-31T23:59:59.999Z"),
    ],
)
def test_format_timestamp(precision: str, raw: int, expected: str) -> None:
    codec = TimestampCodec(precision)
    assert codec.format(raw) == expected
    assert codec.parse(expected) == raw


def test_parse_with_timezone_offset() -> None:
    codec = TimestampCodec("ms")
    expected = int(datetime(2026, 12, 29, 12, 0, 0, 123000, tzinfo=timezone.utc).timestamp() * 1000)
    assert codec.parse("2026-12-29T20:00:00.123+08:00") == expected


@pytest.mark.parametrize(
    ("value", "expected"),
    [
        ("2026-12-29T12:17:56.529+08:00", "ms"),
        ("2026-12-29T12:17:56.529000+08:00", "us"),
        ("2026-12-29T12:17:56.529000000+08:00", "ns"),
    ],
)
def test_detect_timestamp_precision(value: str, expected: str) -> None:
    assert detect_timestamp_precision(value) == expected


@pytest.mark.parametrize(
    "value",
    [
        "not-a-timestamp",
        "2026-12-29T12:17:56",
        "2026-12-29T12:17:56.1234567890Z",
    ],
)
def test_invalid_timestamp(value: str) -> None:
    with pytest.raises(ValueError):
        TimestampCodec("ms").parse(value)


def test_invalid_precision() -> None:
    with pytest.raises(ValueError):
        TimestampCodec("seconds")
