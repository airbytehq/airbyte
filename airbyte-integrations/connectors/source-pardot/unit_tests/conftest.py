# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import sys
import time
from datetime import timedelta
from pathlib import Path
from typing import Any, Mapping

from freezegun import freeze_time
from pytest import MonkeyPatch, fixture

from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.state_builder import StateBuilder


pytest_plugins = ["airbyte_cdk.test.utils.manifest_only_fixtures"]


def _get_manifest_path() -> Path:
    """Get path to manifest.yaml, handling both CI and local environments."""
    ci_path = Path("/airbyte/integration_code/source_declarative_manifest")
    if ci_path.exists():
        return ci_path
    return Path(__file__).parent.parent


_SOURCE_FOLDER_PATH = _get_manifest_path()
_YAML_FILE_PATH = _SOURCE_FOLDER_PATH / "manifest.yaml"
sys.path.append(str(_SOURCE_FOLDER_PATH))


def get_source(config: Mapping[str, Any], catalog=None, state=None) -> YamlDeclarativeSource:
    """Create a YamlDeclarativeSource instance with the given config."""
    catalog = catalog or CatalogBuilder().build()
    state = StateBuilder().build() if state is None else state
    return YamlDeclarativeSource(path_to_yaml=str(_YAML_FILE_PATH), catalog=catalog, config=config, state=state)


@fixture
def sleeps(monkeypatch: MonkeyPatch) -> list[float]:
    recorded: list[float] = []
    with freeze_time("2025-01-01T00:00:00Z") as frozen:

        def advance_clock(seconds: float = 0, *_args, **_kwargs) -> None:
            if seconds:
                recorded.append(seconds)
            frozen.tick(delta=timedelta(seconds=seconds))

        monkeypatch.setattr(time, "sleep", advance_clock)
        yield recorded


@fixture(autouse=True)
def in_memory_request_cache(monkeypatch):
    """Keep the CDK's HTTP request cache in memory during tests."""
    monkeypatch.delenv("REQUEST_CACHE_PATH", raising=False)
    yield
