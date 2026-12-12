# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import logging
from pathlib import Path

import pytest
import requests
from _helpers import get_source
from requests_mock import Mocker

from airbyte_cdk.models import FailureType, Status
from airbyte_cdk.sources.declarative.models import DefaultErrorHandler as DefaultErrorHandlerModel
from airbyte_cdk.sources.declarative.parsers.model_to_component_factory import ModelToComponentFactory
from airbyte_cdk.sources.declarative.requesters.error_handlers.backoff_strategies.exponential_backoff_strategy import (
    ExponentialBackoffStrategy,
)
from airbyte_cdk.sources.declarative.requesters.error_handlers.default_error_handler import DefaultErrorHandler
from airbyte_cdk.sources.streams.http.error_handlers.response_models import ResponseAction
from airbyte_cdk.utils import AirbyteTracedException


_CONFIG = {
    "username": "test_user",
    "password": "test_password",
    "domain_name": "test",
    "start_date": "2024-01-01T00:00:00Z",
}
_LOGGER = logging.getLogger("airbyte")
_INVALID_DOMAIN_MESSAGE = (
    "Configuration field 'domain_name' does not match the required format. "
    "Enter only the TestRail subdomain in Domain name, using letters, digits, and internal hyphens. Omit https:// and .testrail.io."
)


@pytest.mark.parametrize("domain_name", ["a/b", "a?b", "a#b", "a@b", "https://x.testrail.io", "x.testrail.io"])
def test_invalid_domain_name_is_rejected_without_http(domain_name: str, requests_mock: Mocker) -> None:
    config = {**_CONFIG, "domain_name": domain_name}
    source = get_source(config)
    result = source.check(_LOGGER, config)

    assert result.status == Status.FAILED
    assert result.message is not None and _INVALID_DOMAIN_MESSAGE in result.message

    with pytest.raises(AirbyteTracedException) as error:
        source.discover(_LOGGER, config)

    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == _INVALID_DOMAIN_MESSAGE
    assert requests_mock.call_count == 0


@pytest.mark.parametrize("domain_name", ["test", "Team-123", "a", "a" * 63])
def test_check_accepts_valid_domain_name(domain_name: str, requests_mock: Mocker, monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    monkeypatch.setenv("REQUEST_CACHE_PATH", str(tmp_path))
    config = {**_CONFIG, "domain_name": domain_name}
    projects = requests_mock.get(
        f"https://{domain_name.lower()}.testrail.io/index.php?/api/v2/get_projects&limit=50&offset=0",
        complete_qs=True,
        json={"projects": [{"id": 1}]},
    )

    result = get_source(config).check(_LOGGER, config)

    assert result.status == Status.SUCCEEDED, result.message
    assert projects.call_count == 1


def _error_handlers(node):
    if isinstance(node, dict):
        for key, value in node.items():
            if key == "error_handler":
                yield value
            yield from _error_handlers(value)
    elif isinstance(node, list):
        for item in node:
            yield from _error_handlers(item)


def test_every_stream_uses_a_single_default_error_handler():
    resolved_manifest = get_source(_CONFIG).resolved_manifest

    error_handler_types = {error_handler["type"] for error_handler in _error_handlers(resolved_manifest)}
    assert error_handler_types == {"DefaultErrorHandler"}
    assert len(resolved_manifest["streams"]) == 18

    factory = ModelToComponentFactory()
    response = requests.Response()
    response.status_code = 429
    response._content = b"{}"

    for stream in resolved_manifest["streams"]:
        error_handler = stream["retriever"]["requester"]["error_handler"]
        assert error_handler["type"] == "DefaultErrorHandler", stream["name"]
        assert "error_handlers" not in error_handler, stream["name"]
        assert error_handler["max_retries"] == 3, stream["name"]
        assert error_handler["backoff_strategies"] == [{"type": "ExponentialBackoffStrategy", "factor": 2}], stream["name"]
        assert error_handler["response_filters"] == [
            {"type": "HttpResponseFilter", "action": "RATE_LIMITED", "http_codes": [429], "error_message": "Rate limits hit"}
        ], stream["name"]

        handler = factory.create_component(DefaultErrorHandlerModel, error_handler, _CONFIG)
        assert isinstance(handler, DefaultErrorHandler), stream["name"]
        assert handler.max_retries == 3, stream["name"]
        assert len(handler.backoff_strategies) == 1, stream["name"]
        strategy = handler.backoff_strategies[0]
        assert isinstance(strategy, ExponentialBackoffStrategy), stream["name"]
        assert strategy.backoff_time(response, attempt_count=3) == 16, stream["name"]
        assert handler.interpret_response(response).response_action == ResponseAction.RATE_LIMITED, stream["name"]
