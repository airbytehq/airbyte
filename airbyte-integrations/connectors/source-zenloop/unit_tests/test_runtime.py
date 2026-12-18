#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import json
import subprocess
import sys
from pathlib import Path

from source_zenloop.run import _get_source


CONNECTOR_ROOT = Path(__file__).resolve().parents[1]


def test_spec_entrypoint() -> None:
    result = subprocess.run([sys.executable, "main.py", "spec"], cwd=CONNECTOR_ROOT, capture_output=True, text=True, timeout=30)
    assert result.returncode == 0, result.stderr + result.stdout
    messages = [json.loads(line) for line in result.stdout.splitlines()]
    spec = next(message["spec"] for message in messages if message["type"] == "SPEC")
    # CDK 7 protocol models write the `supportsNormalization` and `supportsDBT` defaults.
    assert spec == {
        **json.loads((CONNECTOR_ROOT / "source_zenloop/spec.json").read_text()),
        "supportsNormalization": False,
        "supportsDBT": False,
    }


def test_get_source_builds_source_with_config_and_state(tmp_path: Path) -> None:
    sample_state = json.loads((CONNECTOR_ROOT / "integration_tests/sample_state.json").read_text())
    parent_id = sample_state[0]["stream"]["stream_state"]["states"][0]["partition"]["id"]
    config_path = tmp_path / "config.json"
    config_path.write_text(json.dumps({"api_token": "test-token", "survey_id": parent_id, "date_from": "2021-08-01"}))
    state_path = tmp_path / "state.json"
    state_path.write_text(json.dumps(sample_state))
    catalog_path = CONNECTOR_ROOT / "integration_tests/configured_catalog.json"

    source = _get_source(["read", "--config", str(config_path), "--catalog", str(catalog_path), "--state", str(state_path)])

    # CDK 7 sources read config and state only from the constructor, so `run.py` must pass them.
    answers = next(stream for stream in source.streams(config={}) if stream.name == "answers")
    first_slice = next(iter(answers.generate_partitions())).to_slice()
    assert first_slice.partition == {"id": parent_id, "parent_slice": {}}
    assert first_slice.cursor_slice["start_time"] == "2021-08-18T08:35:49.540000Z"


def test_get_source_emits_trace_on_unreadable_config(tmp_path: Path, capsys) -> None:
    config_path = tmp_path / "config.json"
    config_path.write_text("not json")

    assert _get_source(["check", "--config", str(config_path)]) is None

    messages = [json.loads(line) for line in capsys.readouterr().out.splitlines()]
    assert [message["trace"]["type"] for message in messages if message["type"] == "TRACE"] == ["ERROR"]
