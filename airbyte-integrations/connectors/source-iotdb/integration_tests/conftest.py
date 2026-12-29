# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any, Iterator, Mapping

import pytest
from iotdb.table_session import TableSession, TableSessionConfig
from source_iotdb.config import IoTDBConfig


@pytest.fixture(scope="session")
def base_config() -> Mapping[str, Any]:
    config_path = Path(os.environ.get("IOTDB_TEST_CONFIG", "secrets/config.json"))
    if not config_path.exists():
        pytest.skip("secrets/config.json is required to run Apache IoTDB integration tests")
    with config_path.open(encoding="utf-8") as file:
        return json.load(file)


@pytest.fixture
def table_session(base_config: Mapping[str, Any]) -> Iterator[TableSession]:
    config = IoTDBConfig.from_mapping(base_config)
    session = TableSession(
        TableSessionConfig(
            node_urls=list(config.node_urls),
            username=config.username,
            password=config.password,
            database=config.database,
            fetch_size=config.fetch_size,
            use_ssl=config.use_ssl,
            ca_certs=config.ca_certificate_path,
            connection_timeout_in_ms=config.connection_timeout_ms,
            client_cert=config.client_certificate_path,
            client_key=config.client_key_path,
        )
    )
    try:
        yield session
    finally:
        session.close()
