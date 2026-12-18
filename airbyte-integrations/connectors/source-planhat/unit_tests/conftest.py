# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import os
import sys
from pathlib import Path
from typing import Any, Iterable, Iterator, List, Mapping, NamedTuple, Optional

import pytest
import yaml

from airbyte_cdk.models import AirbyteStateMessage, ConfiguredAirbyteCatalog, SyncMode
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.state_builder import StateBuilder
from unit_tests.config_builder import ConfigBuilder


pytest_plugins = ["airbyte_cdk.test.utils.manifest_only_fixtures"]

os.environ.setdefault("REQUEST_CACHE_PATH", "REQUEST_CACHE_PATH")

_CI_MANIFEST_DIR = Path("/airbyte/integration_code/source_declarative_manifest")

MANIFEST_DIR = _CI_MANIFEST_DIR if _CI_MANIFEST_DIR.exists() else Path(__file__).parent.parent
MANIFEST_PATH = MANIFEST_DIR / "manifest.yaml"

if str(MANIFEST_DIR) not in sys.path:
    sys.path.append(str(MANIFEST_DIR))

API_TOKEN = "test-token"
CONFIG = ConfigBuilder().with_api_token(API_TOKEN).build()
PLANHAT_API_URL = "https://api.planhat.com"


class StreamEndpoint(NamedTuple):
    path: str
    page_size: int


STREAM_ENDPOINTS = {
    "assets": StreamEndpoint("/assets", 2000),
    "churn": StreamEndpoint("/churn", 2000),
    "companies": StreamEndpoint("/companies", 5000),
    "conversations": StreamEndpoint("/conversations", 2000),
    "custom_fields": StreamEndpoint("/customfields", 2000),
    "deals": StreamEndpoint("/deals", 2000),
    "endusers": StreamEndpoint("/endusers", 2000),
    "invoices": StreamEndpoint("/invoices", 2000),
    "issues": StreamEndpoint("/issues", 2000),
    "licenses": StreamEndpoint("/licenses", 2000),
    "nps": StreamEndpoint("/nps", 10000),
    "objectives": StreamEndpoint("/objectives", 2000),
    "opportunities": StreamEndpoint("/opportunities", 2000),
    "sales": StreamEndpoint("/sales", 2000),
    "tasks": StreamEndpoint("/tasks", 10000),
    "tickets": StreamEndpoint("/tickets", 10000),
    "users": StreamEndpoint("/users", 10000),
    "workflows": StreamEndpoint("/workflows", 2000),
}


def load_raw_manifest() -> Mapping[str, Any]:
    return yaml.safe_load(MANIFEST_PATH.read_text())


def get_source(
    config: Mapping[str, Any],
    catalog: Optional[ConfiguredAirbyteCatalog] = None,
    state: Optional[List[AirbyteStateMessage]] = None,
) -> YamlDeclarativeSource:
    return YamlDeclarativeSource(
        path_to_yaml=str(MANIFEST_PATH),
        catalog=catalog or CatalogBuilder().build(),
        config=config,
        state=state if state is not None else StateBuilder().build(),
    )


def full_refresh_catalog(stream_names: Iterable[str]) -> ConfiguredAirbyteCatalog:
    catalog_builder = CatalogBuilder()

    for stream_name in stream_names:
        catalog_builder = catalog_builder.with_stream(stream_name, SyncMode.full_refresh)

    return catalog_builder.build()


def read_full_refresh(*stream_names: str, expecting_exception: bool = False) -> EntrypointOutput:
    catalog = full_refresh_catalog(stream_names)

    return read(get_source(CONFIG, catalog), CONFIG, catalog, expecting_exception=expecting_exception)


def list_request(stream_name: str, offset: int = 0, with_auth_header: bool = False, bearer_token: str = API_TOKEN) -> HttpRequest:
    endpoint = STREAM_ENDPOINTS[stream_name]
    query_params = {"limit": str(endpoint.page_size)}

    if offset:
        query_params["offset"] = str(offset)

    headers = {"Authorization": f"Bearer {bearer_token}"} if with_auth_header else None

    return HttpRequest(url=f"{PLANHAT_API_URL}{endpoint.path}", query_params=query_params, headers=headers)


def json_response(body: Any, status_code: int = 200) -> HttpResponse:
    return HttpResponse(body=json.dumps(body), status_code=status_code)


def records_of(output: EntrypointOutput, stream_name: str) -> List[Mapping[str, Any]]:
    return [message.record.data for message in output.records if message.record.stream == stream_name]


@pytest.fixture(autouse=True)
def recorded_backoff_seconds(monkeypatch: pytest.MonkeyPatch) -> List[float]:
    backoff_seconds: List[float] = []

    monkeypatch.setattr("time.sleep", lambda seconds: backoff_seconds.append(seconds) if seconds > 0 else None)

    return backoff_seconds


@pytest.fixture
def http_mocker() -> Iterator[HttpMocker]:
    with HttpMocker() as mocker:
        yield mocker
