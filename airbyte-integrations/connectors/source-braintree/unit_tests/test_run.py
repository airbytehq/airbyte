# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from pathlib import Path

from source_braintree.run import _get_source


SAMPLE_CONFIG = Path("integration_tests/sample_config.json")
CUSTOMER_STATE = [
    {
        "type": "STREAM",
        "stream": {"stream_descriptor": {"name": "customer_stream"}, "stream_state": {"created_at": "2023-08-08 00:00:00"}},
    }
]


def test_get_source_builds_streams_from_the_command_config():
    # CDK 7 builds the streams from the config given to the constructor, not from the config of `streams()`.
    source = _get_source(["discover", "--config", str(SAMPLE_CONFIG)])

    assert len(source.streams(config={})) == 7


def test_get_source_reads_the_command_state(tmp_path):
    state_path = tmp_path / "state.json"
    state_path.write_text(json.dumps(CUSTOMER_STATE))
    source = _get_source(
        ["read", "--config", str(SAMPLE_CONFIG), "--catalog", "integration_tests/configured_catalog.json", "--state", str(state_path)]
    )

    customer_stream = next(stream for stream in source.streams(config={}) if stream.name == "customer_stream")

    assert customer_stream.cursor.state["created_at"] == "2023-08-08 00:00:00"


def test_get_source_emits_a_trace_message_when_the_config_cannot_be_read(tmp_path, capsys):
    assert _get_source(["check", "--config", str(tmp_path / "missing.json")]) is None

    message = json.loads(capsys.readouterr().out)
    assert message["type"] == "TRACE"
    assert message["trace"]["error"]["message"].startswith("Error starting the sync.")
