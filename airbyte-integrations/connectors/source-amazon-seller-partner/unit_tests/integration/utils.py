#
# Copyright (c) 2024 Airbyte, Inc., all rights reserved.
#


import json
from contextlib import contextmanager
from http import HTTPStatus
from pathlib import Path
from typing import Any, Iterator, List, Mapping, Optional
from unittest.mock import Mock

from airbyte_cdk.models import AirbyteStateMessage, ConfiguredAirbyteCatalog, Level, SyncMode
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.sources.streams import Stream
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest
from airbyte_cdk.test.state_builder import StateBuilder
from airbyte_cdk.test.utils.data import get_unit_test_folder

from ..conftest import get_source
from .config import ACCESS_TOKEN, ConfigBuilder
from .request_builder import RequestBuilder
from .response_builder import build_response


_YAML_FILE_PATH = Path(__file__).parent.parent.parent / "manifest.yaml"


def config() -> ConfigBuilder:
    return ConfigBuilder()


def catalog(stream_name: str, sync_mode: SyncMode) -> ConfiguredAirbyteCatalog:
    return CatalogBuilder().with_stream(stream_name, sync_mode).build()


def source(
    catalog: ConfiguredAirbyteCatalog,
    config: Mapping[str, Any],
    state: Optional[List[AirbyteStateMessage]] = None,
) -> YamlDeclarativeSource:
    return YamlDeclarativeSource(path_to_yaml=str(_YAML_FILE_PATH), catalog=catalog, config=config, state=state or StateBuilder().build())


def read_output(
    config_builder: ConfigBuilder,
    stream_name: str,
    sync_mode: SyncMode,
    state: Optional[List[AirbyteStateMessage]] = None,
    expecting_exception: Optional[bool] = False,
) -> EntrypointOutput:
    _catalog = catalog(stream_name, sync_mode)
    _config = config_builder.build()
    _source = source(catalog=_catalog, config=_config, state=state)
    _source.write_config = Mock()
    # This ensures the transformed config is used
    _config = _source.configure(config=_config, temp_dir="/fake/path/config.json")
    return read(_source, _config, _catalog, state, expecting_exception, debug=True)


def get_stream_by_name(stream_name: str, config_: Mapping[str, Any]) -> Stream:
    source = get_source(config_, config_path=None)
    streams = [stream for stream in source.streams(source._config) if stream.name == stream_name]
    if not streams:
        raise ValueError("Please provide a valid stream name")
    return streams[0]


def find_template(resource: str, execution_folder: str, template_format: Optional[str] = "csv") -> str:
    response_template_filepath = str(
        get_unit_test_folder(execution_folder) / "resource" / "http" / "response" / f"{resource}.{template_format}"
    )
    with open(response_template_filepath, "r") as template_file:
        if template_file == "json":
            return json.load(template_file)
        else:
            return template_file.read()


@contextmanager
def assert_only_mocked_requests(http_mocker: HttpMocker) -> Iterator[None]:
    """Check every request during a read or check, including token requests.

    clear_all_matchers() drops the CDK matchers but the adapter keeps its history and responses. The adapter
    records each attempt and stops at the first match. A request with no response or a response from a previous
    case adds a history entry without incrementing any current matcher. Counting matches also avoids parsing the
    form-encoded token request as a JSON report body.
    """
    history = http_mocker._mocker.request_history
    start = len(history)
    matchers = list(http_mocker._get_matchers())
    before = sum(matcher.actual_number_of_matches for matcher in matchers)
    yield
    sent = history[start:]
    matched = sum(matcher.actual_number_of_matches for matcher in matchers) - before
    assert matched == len(sent), f"Matched {matched} of {len(sent)} requests in this case: {[(r.method, r.url) for r in sent]}"


def mock_auth(http_mocker: HttpMocker) -> None:
    response_body = {"access_token": ACCESS_TOKEN, "expires_in": 3600, "token_type": "bearer"}
    http_mocker.post(RequestBuilder.auth_endpoint().build(), build_response(response_body, status_code=HTTPStatus.OK))


def mock_orders(
    http_mocker: HttpMocker, marketplace_ids: List[str], *, orders_per_marketplace: int = 1, check_window: Optional[tuple[str, str]] = None
) -> HttpRequest:
    """Register only the expected marketplace filter and return the request for call-count assertions."""
    if check_window is None:
        endpoint = RequestBuilder.orders_endpoint(marketplace_ids)
    else:
        endpoint = RequestBuilder.orders_endpoint(marketplace_ids, *check_window).without_amz_date()
    request = endpoint.build()
    orders = [
        {
            "AmazonOrderId": f"order-{marketplace_id}" + (f"-{number}" if number else ""),
            "MarketplaceId": marketplace_id,
            "LastUpdateDate": "2023-01-15T00:00:00Z",
        }
        for marketplace_id in marketplace_ids
        for number in range(orders_per_marketplace)
    ]
    http_mocker.get(request, build_response({"payload": {"Orders": orders}}, status_code=HTTPStatus.OK))
    return request


def mock_order_items(
    http_mocker: HttpMocker, order_id: str, *, order_item_id: Optional[str] = None, items_per_order: int = 1
) -> HttpRequest:
    """The item response deliberately omits MarketplaceId, which comes from the parent order."""
    request = RequestBuilder.order_items_endpoint(order_id).build()
    items = [
        {"OrderItemId": order_item_id or f"item-of-{order_id}" + (f"-{number}" if number else ""), "SellerSKU": f"sku-{number}"}
        for number in range(items_per_order)
    ]
    body = {"payload": {"AmazonOrderId": order_id, "OrderItems": items}}
    http_mocker.get(request, build_response(body, status_code=HTTPStatus.OK))
    return request


def assert_message_in_log_output(message: str, entrypoint_output: EntrypointOutput, log_level: Optional[Level] = Level.WARN) -> None:
    assert any(
        message in airbyte_message.log.message for airbyte_message in entrypoint_output.logs if airbyte_message.log.level == log_level
    )
