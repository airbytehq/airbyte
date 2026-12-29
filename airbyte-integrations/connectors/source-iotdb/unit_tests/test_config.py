# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

from typing import Any

import pytest
from source_iotdb.config import ConfigError, IoTDBConfig


def test_valid_config_defaults(connector_config: dict[str, Any]) -> None:
    config = IoTDBConfig.from_mapping(connector_config)
    assert config.node_urls == ("127.0.0.1:6667",)
    assert config.database == "iotdb_test"
    assert config.tables == ("sensor_data",)
    assert config.timestamp_precision == "ms"


def test_defaults_for_optional_values(connector_config: dict[str, Any]) -> None:
    connector_config.pop("fetch_size")
    connector_config.pop("timestamp_precision")
    config = IoTDBConfig.from_mapping(connector_config)
    assert config.fetch_size == 5000
    assert config.timestamp_precision == "auto"
    assert config.use_ssl is False


def test_empty_table_list_means_all_tables(connector_config: dict[str, Any]) -> None:
    connector_config["tables"] = []
    assert IoTDBConfig.from_mapping(connector_config).tables is None


def test_table_list_is_deduplicated_case_insensitively(connector_config: dict[str, Any]) -> None:
    connector_config["tables"] = ["SENSOR_DATA", "sensor_data", "other"]
    assert IoTDBConfig.from_mapping(connector_config).tables == ("SENSOR_DATA", "other")


def test_ipv6_node_url_is_supported(connector_config: dict[str, Any]) -> None:
    connector_config["node_urls"] = ["[2001:db8::1]:6667"]
    assert IoTDBConfig.from_mapping(connector_config).node_urls == ("[2001:db8::1]:6667",)


@pytest.mark.parametrize(
    ("key", "value", "message"),
    [
        ("node_urls", [], "node_urls"),
        ("node_urls", ["http://host:6667"], "scheme"),
        ("node_urls", ["host"], "host:port"),
        ("node_urls", ["host:0"], "port"),
        ("node_urls", ["host:not-a-port"], "port"),
        ("node_urls", ["[invalid]:6667"], "IPv6"),
        ("tables", "sensor_data", "tables"),
        ("tables", [""], "tables"),
        ("fetch_size", 0, "fetch_size"),
        ("fetch_size", True, "fetch_size"),
        ("use_ssl", "yes", "use_ssl"),
        ("timestamp_precision", "seconds", "timestamp_precision"),
        ("connection_timeout_ms", 0, "connection_timeout_ms"),
        ("ca_certificate_path", 42, "ca_certificate_path"),
    ],
)
def test_invalid_config_values(connector_config: dict[str, Any], key: str, value: Any, message: str) -> None:
    connector_config[key] = value
    with pytest.raises(ConfigError, match=message):
        IoTDBConfig.from_mapping(connector_config)


def test_tls_paths_require_ssl(connector_config: dict[str, Any]) -> None:
    connector_config["ca_certificate_path"] = "/etc/iotdb/ca.pem"
    with pytest.raises(ConfigError, match="use_ssl"):
        IoTDBConfig.from_mapping(connector_config)


def test_client_certificate_and_key_must_be_paired(connector_config: dict[str, Any]) -> None:
    connector_config["use_ssl"] = True
    connector_config["client_certificate_path"] = "/etc/iotdb/client.crt"
    with pytest.raises(ConfigError, match="client_key_path"):
        IoTDBConfig.from_mapping(connector_config)


def test_tls_configuration(connector_config: dict[str, Any]) -> None:
    connector_config.update(
        {
            "use_ssl": True,
            "ca_certificate_path": "/etc/iotdb/ca.pem",
            "client_certificate_path": "/etc/iotdb/client.crt",
            "client_key_path": "/etc/iotdb/client.key",
            "connection_timeout_ms": 15000,
        }
    )
    config = IoTDBConfig.from_mapping(connector_config)
    assert config.use_ssl is True
    assert config.client_certificate_path == "/etc/iotdb/client.crt"
    assert config.connection_timeout_ms == 15000
