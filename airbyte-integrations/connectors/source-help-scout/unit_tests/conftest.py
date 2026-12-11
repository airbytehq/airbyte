# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from pathlib import Path

import pytest


@pytest.fixture
def manifest_path() -> Path:
    return Path(__file__).resolve().parents[1] / "manifest.yaml"
