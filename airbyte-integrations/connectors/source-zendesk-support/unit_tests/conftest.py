# Copyright (c) 2023 Airbyte, Inc., all rights reserved.

# Monkey-patch the CDK's HttpClient to disable caching for tests
# This prevents SQLite concurrency issues with concurrent streams
import os


os.environ["REQUEST_CACHE_PATH"] = ""  # Disable file-based cache

import sys
from pathlib import Path
from types import ModuleType

# Patch HttpClient to never use caching
from unittest.mock import patch

import pytest

from airbyte_cdk.sources.streams.http.http_client import HttpClient, LimiterSession


_original_request_session = HttpClient._request_session


def _patched_request_session(self):
    """Always return a non-cached session to avoid SQLite concurrency issues in tests."""
    return LimiterSession(api_budget=self._api_budget)


HttpClient._request_session = _patched_request_session


from airbyte_cdk.models import ConfiguredAirbyteCatalog
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read
from airbyte_cdk.test.state_builder import StateBuilder


pytest_plugins = ["airbyte_cdk.test.utils.manifest_only_fixtures"]


def _get_manifest_path() -> Path:
    source_declarative_manifest_path = Path("/airbyte/integration_code/source_declarative_manifest")
    if source_declarative_manifest_path.exists():
        return source_declarative_manifest_path
    return Path(__file__).parent.parent


_SOURCE_FOLDER_PATH = _get_manifest_path()
_YAML_FILE_PATH = _SOURCE_FOLDER_PATH / "manifest.yaml"

sys.path.append(str(_SOURCE_FOLDER_PATH))  # to allow loading custom components


@pytest.fixture(scope="session", autouse=True)
def register_custom_components():
    package = ModuleType("source_declarative_manifest")
    package.__path__ = [str(_SOURCE_FOLDER_PATH)]
    with patch.dict(sys.modules, {"source_declarative_manifest": package}):
        yield


def get_source(config, state=None) -> YamlDeclarativeSource:
    catalog = CatalogBuilder().build()
    state = StateBuilder().build() if not state else state
    return YamlDeclarativeSource(path_to_yaml=str(_YAML_FILE_PATH), catalog=catalog, config=config, state=state)
