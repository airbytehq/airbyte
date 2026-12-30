#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import json
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional
from unittest.mock import patch

import pytest
import requests
from conftest import get_source
from integration.config import ConfigBuilder

from airbyte_cdk.entrypoint import AirbyteEntrypoint
from airbyte_cdk.sources.concurrent_source.concurrent_source import ConcurrentSource
from airbyte_cdk.sources.streams.http.http_client import HttpClient
from airbyte_cdk.sources.streams.http.tcp_keepalive import TcpKeepaliveHTTPAdapter
from airbyte_cdk.test.state_builder import StateBuilder


def _walk_http_requesters(node: Any) -> List[Dict[str, Any]]:
    requesters: List[Dict[str, Any]] = []
    if isinstance(node, dict):
        if node.get("type") == "HttpRequester":
            requesters.append(node)
        for value in node.values():
            requesters.extend(_walk_http_requesters(value))
    elif isinstance(node, (list, tuple)):
        for value in node:
            requesters.extend(_walk_http_requesters(value))
    return requesters


def test_every_http_requester_opts_in() -> None:
    source = get_source(ConfigBuilder().build())
    requesters = _walk_http_requesters(source.resolved_manifest)
    assert requesters
    for requester in requesters:
        assert requester["use_tcp_keepalive"] is True
        assert requester["connect_timeout_in_seconds"] == 30
        assert requester["read_timeout_in_seconds"] == 80


def test_spec_without_client_secret() -> None:
    entrypoint = AirbyteEntrypoint(get_source({}))
    messages = [json.loads(message) for message in entrypoint.run(entrypoint.parse_args(["spec"]))]
    spec = next(message["spec"] for message in messages if message["type"] == "SPEC")
    assert "client_secret" in spec["connectionSpecification"]["required"]


def _build_streams_with_client_spy(config: Dict[str, Any], state=None):
    clients: List[HttpClient] = []
    original_init = HttpClient.__init__

    def spy_init(self, *args, **kwargs):
        clients.append(self)
        original_init(self, *args, **kwargs)

    with patch.object(HttpClient, "__init__", spy_init):
        streams = {stream.name: stream for stream in get_source(config, state=state).streams(config)}
    return streams, clients


@pytest.mark.parametrize(
    ("key_prefix", "overrides", "expected_workers", "expected_rate"),
    [
        ("sk_test_", {}, 4, 25),
        ("rk_test_", {}, 4, 25),
        ("sk_live_", {}, 10, 100),
        ("rk_live_", {}, 10, 100),
        ("rk_test_", {"num_workers": 3, "call_rate_limit": 12}, 3, 12),
    ],
)
def test_request_limits_by_key_mode(key_prefix: str, overrides: dict[str, int], expected_workers: int, expected_rate: int) -> None:
    config = ConfigBuilder().with_client_secret(f"{key_prefix}example").build()
    config.update(overrides)

    with patch.object(ConcurrentSource, "create", wraps=ConcurrentSource.create) as create:
        _, clients = _build_streams_with_client_spy(config)

    assert create.call_args.kwargs["num_workers"] == expected_workers
    request = requests.Request("GET", "https://api.stripe.com/v1/customers").prepare()
    policy = clients[0]._api_budget.get_matching_policy(request)
    assert policy is not None
    policy.try_acquire(request, weight=expected_rate)
    with pytest.raises(ValueError, match="Weight can not exceed"):
        policy.try_acquire(request, weight=expected_rate + 1)


def test_built_http_clients_use_settings() -> None:
    config = ConfigBuilder().build()

    streams, clients = _build_streams_with_client_spy(config)
    assert clients
    for client in clients:
        assert client._request_timeout == (30, 80)
        assert isinstance(client._session.get_adapter("https://api.stripe.com"), TcpKeepaliveHTTPAdapter)

    recent_cursor = int(datetime.now(tz=timezone.utc).timestamp()) - 3600
    state = (
        StateBuilder()
        .with_stream_state("customers", {"updated": recent_cursor})
        .with_stream_state("invoices", {"updated": recent_cursor})
        .build()
    )
    stateful_streams, stateful_clients = _build_streams_with_client_spy(config, state=state)
    assert stateful_clients

    customers_retriever = stateful_streams["customers"]._stream_partition_generator._partition_factory._retriever
    assert str(customers_retriever.requester.path) == "events"
    events_path_client = customers_retriever.requester._http_client
    assert events_path_client in stateful_clients
    assert events_path_client._request_timeout == (30, 80)
    assert isinstance(events_path_client._session.get_adapter("https://api.stripe.com"), TcpKeepaliveHTTPAdapter)


def test_hydrated_http_clients_use_settings() -> None:
    config = ConfigBuilder().with_event_based_incremental_sync_mode("hydrated_events").build()
    recent_cursor = int(datetime.now(tz=timezone.utc).timestamp()) - 3600
    state = StateBuilder().with_stream_state("customers", {"updated": recent_cursor}).build()

    streams, clients = _build_streams_with_client_spy(config, state=state)

    requester = streams["customers"]._stream_partition_generator._partition_factory._retriever.requester
    assert str(requester.path) == "customers/{{ stream_partition.object_id[0] }}"
    hydration_client = requester._http_client
    assert hydration_client in clients
    assert hydration_client._request_timeout == (30, 80)
    assert isinstance(hydration_client._session.get_adapter("https://api.stripe.com"), TcpKeepaliveHTTPAdapter)
