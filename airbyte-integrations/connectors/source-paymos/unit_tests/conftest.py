# Copyright (c) 2026 Paymos Labs. Licensed under the Elastic License 2.0 (ELv2).

import importlib.util
import sys
import types
from pathlib import Path

import pytest

_CI_MANIFEST_DIR = Path("/airbyte/integration_code/source_declarative_manifest")
_CONNECTOR_ROOT = (
    _CI_MANIFEST_DIR if _CI_MANIFEST_DIR.exists() else Path(__file__).resolve().parent.parent
)
_UNIT_TESTS_DIR = Path(__file__).resolve().parent

for p in (str(_CONNECTOR_ROOT), str(_UNIT_TESTS_DIR)):
    if p not in sys.path:
        sys.path.insert(0, p)

# Mirror Airbyte's `source-declarative-manifest` container package layout locally so
# `source_declarative_manifest.components.PaymosHmacAuthenticator` resolves identically
# both locally and inside Docker/CI.
if "source_declarative_manifest.components" not in sys.modules:
    components_path = _CONNECTOR_ROOT / "components.py"
    spec = importlib.util.spec_from_file_location(
        "source_declarative_manifest.components",
        components_path,
    )
    assert spec is not None and spec.loader is not None
    comp_mod = importlib.util.module_from_spec(spec)
    pkg = sys.modules.get("source_declarative_manifest")
    if pkg is None:
        pkg = types.ModuleType("source_declarative_manifest")
        pkg.__path__ = [str(_CONNECTOR_ROOT)]
        sys.modules["source_declarative_manifest"] = pkg
    sys.modules["source_declarative_manifest.components"] = comp_mod
    setattr(pkg, "components", comp_mod)
    spec.loader.exec_module(comp_mod)


@pytest.fixture(autouse=True)
def _isolated_request_cache(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    """Isolate Airbyte CDK HTTP cache per test."""
    monkeypatch.setenv("REQUEST_CACHE_PATH", str(tmp_path / "request_cache"))
