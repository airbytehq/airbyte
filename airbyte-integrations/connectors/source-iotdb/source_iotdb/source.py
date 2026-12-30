# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

import logging
from typing import Any, List, Mapping, Tuple

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources import AbstractSource
from airbyte_cdk.sources.streams import Stream
from airbyte_cdk.utils.traced_exception import AirbyteTracedException
from source_iotdb.config import ConfigError, IoTDBConfig
from source_iotdb.connection import IoTDBConnection
from source_iotdb.streams import TableStream


class SourceIotdb(AbstractSource):
    @property
    def name(self) -> str:
        return "Apache IoTDB"

    def check_connection(self, logger: logging.Logger, config: Mapping[str, Any]) -> Tuple[bool, Any]:
        try:
            parsed_config = IoTDBConfig.from_mapping(config)
            connection = IoTDBConnection(parsed_config)
            try:
                connection.timestamp_precision()
                _select_tables(parsed_config, connection.list_tables())
            finally:
                connection.close()
        except ConfigError as exc:
            return False, str(exc)
        except Exception as exc:
            return False, f"Unable to connect to Apache IoTDB: {exc}"
        logger.info("Successfully connected to Apache IoTDB.")
        return True, None

    def streams(self, config: Mapping[str, Any]) -> List[Stream]:
        try:
            parsed_config = IoTDBConfig.from_mapping(config)
        except ConfigError as exc:
            raise _config_error(str(exc)) from exc

        connection = IoTDBConnection(parsed_config)
        try:
            precision = connection.timestamp_precision()
            table_names = _select_tables(parsed_config, connection.list_tables())
            schemas = [connection.describe_table(table_name) for table_name in table_names]
        except ConfigError as exc:
            raise _config_error(str(exc)) from exc
        except ValueError as exc:
            raise _config_error(str(exc)) from exc
        finally:
            connection.close()

        return [
            TableStream(
                schema=schema,
                config=parsed_config,
                timestamp_precision=precision,
                connection_factory=lambda: IoTDBConnection(parsed_config),
            )
            for schema in schemas
        ]


def _select_tables(config: IoTDBConfig, available: list[str]) -> list[str]:
    if config.tables is None:
        return sorted(available, key=str.casefold)
    by_name = {table.casefold(): table for table in available}
    selected: list[str] = []
    missing: list[str] = []
    for requested in config.tables:
        actual = by_name.get(requested.casefold())
        if actual is None:
            missing.append(requested)
        elif actual not in selected:
            selected.append(actual)
    if missing:
        raise ConfigError(f"Table(s) {', '.join(repr(table) for table in missing)} were not found in database {config.database!r}.")
    return selected


def _config_error(message: str) -> AirbyteTracedException:
    return AirbyteTracedException(message=message, failure_type=FailureType.config_error)
