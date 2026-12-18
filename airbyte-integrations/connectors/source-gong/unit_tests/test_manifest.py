# Copyright (c) 2025 Airbyte, Inc., all rights reserved.

from pathlib import Path

import yaml


def test_manifest_configures_api_budget() -> None:
    manifest_path = Path(__file__).parent.parent / "manifest.yaml"
    manifest = yaml.safe_load(manifest_path.read_text())

    assert "response_filters" not in manifest["definitions"]

    api_budget = manifest["api_budget"]
    assert api_budget["type"] == "HTTPAPIBudget"
    policy = api_budget["policies"][0]
    assert policy["type"] == "MovingWindowCallRatePolicy"
    assert policy["rates"][0]["limit"] == 3
    assert policy["rates"][0]["interval"] == "PT1S"
    assert policy["matchers"] == []
