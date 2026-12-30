# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Iterable, Mapping, Sequence


TIME_CATEGORY = "TIME"
TAG_CATEGORY = "TAG"
ATTRIBUTE_CATEGORY = "ATTRIBUTE"
FIELD_CATEGORY = "FIELD"
VALID_CATEGORIES = {TIME_CATEGORY, TAG_CATEGORY, ATTRIBUTE_CATEGORY, FIELD_CATEGORY}
SUPPORTED_DATA_TYPES = {
    "BOOLEAN",
    "INT32",
    "INT64",
    "FLOAT",
    "DOUBLE",
    "TEXT",
    "STRING",
    "TIMESTAMP",
    "DATE",
    "BLOB",
}


@dataclass(frozen=True)
class Column:
    name: str
    data_type: str
    category: str

    def __post_init__(self) -> None:
        if not self.name or not self.name.strip():
            raise ValueError("IoTDB column names must not be empty.")
        category = self.category.upper()
        data_type = self.data_type.upper()
        if category not in VALID_CATEGORIES:
            raise ValueError(f"Unsupported IoTDB column category {category!r} for column {self.name!r}.")
        if data_type not in SUPPORTED_DATA_TYPES:
            raise ValueError(f"Unsupported IoTDB data type {data_type!r} for column {self.name!r}.")
        if category == TIME_CATEGORY and data_type != "TIMESTAMP":
            raise ValueError(f"IoTDB TIME column {self.name!r} must have data type TIMESTAMP.")
        if category in (TAG_CATEGORY, ATTRIBUTE_CATEGORY) and data_type != "STRING":
            raise ValueError(f"IoTDB {category} column {self.name!r} must have data type STRING, got {data_type}.")
        object.__setattr__(self, "category", category)
        object.__setattr__(self, "data_type", data_type)


@dataclass(frozen=True)
class TableSchema:
    table_name: str
    columns: tuple[Column, ...]

    def __post_init__(self) -> None:
        if not self.table_name:
            raise ValueError("IoTDB table names must not be empty.")
        if not self.columns:
            raise ValueError(f"IoTDB table {self.table_name!r} does not have columns.")
        names = [column.name for column in self.columns]
        folded = [name.casefold() for name in names]
        if len(set(folded)) != len(folded):
            raise ValueError(f"IoTDB table {self.table_name!r} has duplicate column names.")
        time_columns = [column for column in self.columns if column.category == TIME_CATEGORY]
        if len(time_columns) != 1:
            raise ValueError(f"IoTDB table {self.table_name!r} must have exactly one TIME column.")

    @classmethod
    def from_describe_rows(cls, table_name: str, rows: Iterable[Sequence[str]]) -> TableSchema:
        columns = [Column(name=row[0], data_type=row[1], category=row[2]) for row in rows]
        return cls(table_name=table_name, columns=tuple(columns))

    @property
    def time_column(self) -> Column:
        return next(column for column in self.columns if column.category == TIME_CATEGORY)

    @property
    def time_column_name(self) -> str:
        return self.time_column.name

    @property
    def tag_columns(self) -> tuple[Column, ...]:
        return tuple(column for column in self.columns if column.category == TAG_CATEGORY)

    @property
    def tag_names(self) -> tuple[str, ...]:
        return tuple(column.name for column in self.tag_columns)

    @property
    def primary_key(self) -> list[str]:
        return [self.time_column_name, *self.tag_names]

    @property
    def time_index(self) -> int:
        return self.columns.index(self.time_column)

    def column_index(self, name: str) -> int:
        return next(index for index, column in enumerate(self.columns) if column.name == name)


@dataclass(frozen=True)
class SourceRow:
    record: dict[str, Any]
    time_raw: int
    tag_values: tuple[str | None, ...]


def describe_rows_to_columns(rows: Iterable[Mapping[str, Any]]) -> list[Column]:
    """Convert DESC rows keyed by ColumnName/DataType/Category into columns."""
    columns: list[Column] = []
    for row in rows:
        columns.append(
            Column(
                name=str(row["ColumnName"]),
                data_type=str(row["DataType"]),
                category=str(row["Category"]),
            )
        )
    return columns
