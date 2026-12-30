# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""
Guards for the 3.0.0 removal of the `agent_timeline` stream.

Zendesk ends Incremental API access for third-party integrations (rollout 2026-12-02 to
2027-01-19) and lists no alternative endpoint for `/api/v2/chat/incremental/agent_timeline`,
so the stream was removed. These tests fail if a stream on an incremental export path comes
back.
"""

import yaml
from config_builder import ConfigBuilder
from conftest import _YAML_FILE_PATH, get_source


REMOVED_STREAM = "agent_timeline"
EXPECTED_STREAMS = {
    "accounts",
    "agents",
    "bans",
    "chats",
    "departments",
    "goals",
    "roles",
    "routing_settings",
    "shortcuts",
    "skills",
    "triggers",
}
# `chats_search` is the internal parent of `chats`; it is defined but never listed in the catalog.
INTERNAL_STREAMS = {"chats_search"}


def _manifest() -> dict:
    return yaml.safe_load(_YAML_FILE_PATH.read_text())


def _request_targets(node):
    """Yield every `path`, `url` and `url_base` string below a manifest node."""
    if isinstance(node, dict):
        for key, value in node.items():
            if key in ("path", "url", "url_base") and isinstance(value, str):
                yield value
            else:
                yield from _request_targets(value)
    elif isinstance(node, list):
        for item in node:
            yield from _request_targets(item)


def test_agent_timeline_is_gone_everywhere():
    manifest = _manifest()
    assert REMOVED_STREAM not in manifest["definitions"]["streams"]
    assert REMOVED_STREAM not in manifest["schemas"]
    assert REMOVED_STREAM not in manifest["metadata"]["autoImportSchema"]
    assert REMOVED_STREAM not in manifest["metadata"]["yamlComponents"]["streams"]
    assert REMOVED_STREAM not in {ref["$ref"].rsplit("/", 1)[-1] for ref in manifest["streams"]}


def test_no_stream_reads_an_incremental_export_path():
    manifest = _manifest()
    for name, stream in manifest["definitions"]["streams"].items():
        targets = list(_request_targets(stream))
        assert targets, f"{name} declares no request path"
        for target in targets:
            assert "incremental" not in target, f"{name} reads an incremental export: {target}"


def test_stream_set_matches_the_documented_catalog():
    manifest = _manifest()
    assert {ref["$ref"].rsplit("/", 1)[-1] for ref in manifest["streams"]} == EXPECTED_STREAMS
    assert set(manifest["definitions"]["streams"]) == EXPECTED_STREAMS | INTERNAL_STREAMS
    assert set(manifest["schemas"]) == EXPECTED_STREAMS | INTERNAL_STREAMS


def test_source_exposes_only_the_documented_streams():
    config = ConfigBuilder().build()
    assert {stream.name for stream in get_source(config).streams(config)} == EXPECTED_STREAMS
