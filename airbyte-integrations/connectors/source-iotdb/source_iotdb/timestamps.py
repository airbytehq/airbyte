# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

import re
from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone
from typing import Mapping

from source_iotdb.config import ConfigError


_EPOCH_DATE = date(1970, 1, 1)
_EPOCH = datetime(1970, 1, 1, tzinfo=timezone.utc)
_UNITS_PER_SECOND: Mapping[str, int] = {"ms": 1_000, "us": 1_000_000, "ns": 1_000_000_000}
_DIGITS_PER_PRECISION: Mapping[str, int] = {"ms": 3, "us": 6, "ns": 9}
_TIMESTAMP_RE = re.compile(
    r"^(?P<year>\d{4})-(?P<month>\d{2})-(?P<day>\d{2})"
    r"T(?P<hour>\d{2}):(?P<minute>\d{2}):(?P<second>\d{2})"
    r"(?:\.(?P<fraction>\d{1,9}))?"
    r"(?P<zone>Z|[+-]\d{2}:\d{2})$"
)
_FRACTION_RE = re.compile(r"\.(\d+)(?=Z|[+-]\d{2}:\d{2}$)")


@dataclass(frozen=True)
class TimestampCodec:
    """Convert between IoTDB's integer timestamps and RFC 3339 strings."""

    precision: str

    def __post_init__(self) -> None:
        if self.precision not in _UNITS_PER_SECOND:
            raise ConfigError(f"Unsupported IoTDB timestamp precision: {self.precision!r}.")

    @property
    def units_per_second(self) -> int:
        return _UNITS_PER_SECOND[self.precision]

    @property
    def fraction_digits(self) -> int:
        return _DIGITS_PER_PRECISION[self.precision]

    def format(self, raw_timestamp: int) -> str:
        seconds, fraction = divmod(raw_timestamp, self.units_per_second)
        moment = _EPOCH + timedelta(seconds=seconds)
        return (
            f"{moment.year:04d}-{moment.month:02d}-{moment.day:02d}"
            f"T{moment.hour:02d}:{moment.minute:02d}:{moment.second:02d}"
            f".{fraction:0{self.fraction_digits}d}Z"
        )

    def parse(self, value: str) -> int:
        match = _TIMESTAMP_RE.match(value)
        if match is None:
            raise ValueError(f"Invalid RFC 3339 timestamp: {value!r}.")
        fields = {name: match.group(name) for name in ("year", "month", "day", "hour", "minute", "second")}
        year, month, day, hour, minute, second = (int(fields[name]) for name in ("year", "month", "day", "hour", "minute", "second"))
        # Validate the calendar fields before doing integer date arithmetic.
        datetime(year, month, day, hour, minute, second)
        fraction = match.group("fraction") or ""
        nanoseconds = int((fraction + "000000000")[:9])
        offset_seconds = _offset_seconds(match.group("zone"))
        seconds_since_epoch = (date(year, month, day) - _EPOCH_DATE).days * 86400 + hour * 3600 + minute * 60 + second
        total_nanoseconds = (seconds_since_epoch - offset_seconds) * 1_000_000_000 + nanoseconds
        nanoseconds_per_unit = 1_000_000_000 // self.units_per_second
        return total_nanoseconds // nanoseconds_per_unit


def detect_timestamp_precision(value: str) -> str:
    """Infer ms/us/ns precision from a timestamp string with fractional seconds."""
    match = _FRACTION_RE.search(value)
    if match is None:
        raise ValueError(f"Unable to infer timestamp precision from {value!r}.")
    digits = len(match.group(1))
    precision = {3: "ms", 6: "us", 9: "ns"}.get(digits)
    if precision is None:
        raise ValueError(f"Unable to infer timestamp precision from {value!r}.")
    return precision


def _offset_seconds(zone: str) -> int:
    if zone == "Z":
        return 0
    sign = 1 if zone[0] == "+" else -1
    hours, minutes = (int(part) for part in zone[1:].split(":"))
    if hours > 23 or minutes > 59:
        raise ValueError(f"Invalid time zone offset: {zone!r}.")
    return sign * (hours * 3600 + minutes * 60)
