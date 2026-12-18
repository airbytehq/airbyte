# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import pytest


pytest_plugins = ["airbyte_cdk.test.utils.manifest_only_fixtures"]


@pytest.fixture(autouse=True)
def _isolated_request_cache(tmp_path, monkeypatch):
    """Give every test its own HTTP response cache.

    The CDK caches parent stream reads for substreams. Without a per-test path, a parent response mocked in one
    test is served from the cache in the next one.
    """
    monkeypatch.setenv("REQUEST_CACHE_PATH", str(tmp_path / "request_cache"))
