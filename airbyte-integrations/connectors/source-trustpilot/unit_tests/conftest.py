# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import os
from pathlib import Path
from typing import Any

import pytest

from airbyte_cdk.models import ConfiguredAirbyteCatalog
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource


pytest_plugins = ["airbyte_cdk.test.utils.manifest_only_fixtures"]

_CI_MANIFEST = Path("/airbyte/integration_code/source_declarative_manifest/manifest.yaml")
_MANIFEST_PATH = _CI_MANIFEST if _CI_MANIFEST.is_file() else Path(__file__).resolve().parents[1] / "manifest.yaml"


@pytest.fixture(autouse=True)
def request_cache_path(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    monkeypatch.setenv("REQUEST_CACHE_PATH", os.fspath(tmp_path))


def get_source(config: dict[str, Any], catalog: ConfiguredAirbyteCatalog) -> YamlDeclarativeSource:
    return YamlDeclarativeSource(path_to_yaml=str(_MANIFEST_PATH), catalog=catalog, config=config, state=[])
