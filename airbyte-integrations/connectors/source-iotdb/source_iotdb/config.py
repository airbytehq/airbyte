# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

import ipaddress
from dataclasses import dataclass
from typing import Any, Mapping, Sequence


TIMESTAMP_PRECISIONS = ("auto", "ms", "us", "ns")


class ConfigError(ValueError):
    """Raised when the connector configuration is invalid."""


@dataclass(frozen=True)
class IoTDBConfig:
    node_urls: tuple[str, ...]
    username: str
    password: str
    database: str
    tables: tuple[str, ...] | None
    fetch_size: int
    use_ssl: bool
    ca_certificate_path: str | None
    client_certificate_path: str | None
    client_key_path: str | None
    timestamp_precision: str
    connection_timeout_ms: int | None

    @classmethod
    def from_mapping(cls, config: Mapping[str, Any]) -> IoTDBConfig:
        if not isinstance(config, Mapping):
            raise ConfigError("Connector configuration must be an object.")

        node_urls = _parse_node_urls(config.get("node_urls"))
        username = _required_string(config, "username", strip=True)
        password = _required_string(config, "password", strip=False)
        database = _required_string(config, "database", strip=True)
        tables = _parse_tables(config.get("tables"))
        fetch_size = _parse_fetch_size(config.get("fetch_size", 5000))
        use_ssl = _parse_bool(config.get("use_ssl", False), "use_ssl")
        ca_certificate_path = _optional_string(config.get("ca_certificate_path"), "ca_certificate_path")
        client_certificate_path = _optional_string(config.get("client_certificate_path"), "client_certificate_path")
        client_key_path = _optional_string(config.get("client_key_path"), "client_key_path")
        timestamp_precision = _parse_timestamp_precision(config.get("timestamp_precision", "auto"))
        connection_timeout_ms = _optional_positive_int(config.get("connection_timeout_ms"), "connection_timeout_ms")

        if not use_ssl and any((ca_certificate_path, client_certificate_path, client_key_path)):
            raise ConfigError("TLS certificate paths require use_ssl to be enabled.")
        if (client_certificate_path is None) != (client_key_path is None):
            raise ConfigError("client_certificate_path and client_key_path must be provided together.")

        return cls(
            node_urls=node_urls,
            username=username,
            password=password,
            database=database,
            tables=tables,
            fetch_size=fetch_size,
            use_ssl=use_ssl,
            ca_certificate_path=ca_certificate_path,
            client_certificate_path=client_certificate_path,
            client_key_path=client_key_path,
            timestamp_precision=timestamp_precision,
            connection_timeout_ms=connection_timeout_ms,
        )


def _required_string(config: Mapping[str, Any], key: str, *, strip: bool) -> str:
    value = config.get(key)
    if not isinstance(value, str) or not value.strip():
        raise ConfigError(f"{key} must be a non-empty string.")
    return value.strip() if strip else value


def _optional_string(value: Any, key: str) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str):
        raise ConfigError(f"{key} must be a string when provided.")
    value = value.strip()
    return value or None


def _parse_tables(value: Any) -> tuple[str, ...] | None:
    if value is None:
        return None
    if not isinstance(value, Sequence) or isinstance(value, (str, bytes)):
        raise ConfigError("tables must be an array of table names.")
    tables: list[str] = []
    seen: set[str] = set()
    for item in value:
        if not isinstance(item, str) or not item.strip():
            raise ConfigError("Every entry in tables must be a non-empty string.")
        table = item.strip()
        key = table.casefold()
        if key not in seen:
            seen.add(key)
            tables.append(table)
    return tuple(tables) or None


def _parse_node_urls(value: Any) -> tuple[str, ...]:
    if not isinstance(value, Sequence) or isinstance(value, (str, bytes)) or not value:
        raise ConfigError("node_urls must be a non-empty array of host:port entries.")
    nodes: list[str] = []
    for item in value:
        if not isinstance(item, str) or not item.strip():
            raise ConfigError("Every node_urls entry must be a non-empty host:port string.")
        node = item.strip()
        if "://" in node:
            raise ConfigError(f"node_urls entries must not include a URL scheme: {node!r}.")
        host, separator, port_text = node.rpartition(":")
        if not separator or not host or not port_text:
            raise ConfigError(f"node_urls entry {node!r} must be in host:port form.")
        if not port_text.isdigit() or not 1 <= int(port_text) <= 65535:
            raise ConfigError(f"node_urls entry {node!r} has an invalid port.")
        if host.startswith("[") and host.endswith("]"):
            ipv6_host = host[1:-1]
            try:
                ipaddress.IPv6Address(ipv6_host)
            except ValueError as exc:
                raise ConfigError(f"node_urls entry {node!r} has an invalid IPv6 host.") from exc
        elif ":" in host:
            raise ConfigError(f"node_urls entry {node!r} has an invalid host.")
        nodes.append(node)
    return tuple(nodes)


def _parse_fetch_size(value: Any) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise ConfigError("fetch_size must be an integer.")
    if not 1 <= value <= 100000:
        raise ConfigError("fetch_size must be between 1 and 100000.")
    return value


def _optional_positive_int(value: Any, key: str) -> int | None:
    if value is None:
        return None
    if isinstance(value, bool) or not isinstance(value, int) or value <= 0:
        raise ConfigError(f"{key} must be a positive integer.")
    return value


def _parse_bool(value: Any, key: str) -> bool:
    if not isinstance(value, bool):
        raise ConfigError(f"{key} must be a boolean.")
    return value


def _parse_timestamp_precision(value: Any) -> str:
    if not isinstance(value, str) or value.strip().lower() not in TIMESTAMP_PRECISIONS:
        raise ConfigError(f"timestamp_precision must be one of {', '.join(TIMESTAMP_PRECISIONS)}.")
    return value.strip().lower()
