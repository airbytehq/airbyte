#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import json
import subprocess
import sys
from pathlib import Path

from source_marketo.run import run

from airbyte_cdk.models import (
    AirbyteStateBlob,
    AirbyteStateMessage,
    AirbyteStateMessageSerializer,
    AirbyteStateType,
    AirbyteStream,
    AirbyteStreamState,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteCatalogSerializer,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    StreamDescriptor,
    SyncMode,
)


def test_run_resumes_declarative_stream_from_cli_state(config, requests_mock, tmp_path, monkeypatch, capsys):
    config = {key: value for key, value in config.items() if key != "authenticator"}
    config.update(start_date="2024-01-01T00:00:00Z", end_date="2024-01-06T00:00:00Z")
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(name="programs", json_schema={}, supported_sync_modes=[SyncMode.incremental]),
                sync_mode=SyncMode.incremental,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=["updatedAt"],
            )
        ]
    )
    state = AirbyteStateMessage(
        type=AirbyteStateType.STREAM,
        stream=AirbyteStreamState(
            stream_descriptor=StreamDescriptor(name="programs"),
            stream_state=AirbyteStateBlob(updatedAt="2024-01-04T00:00:00Z"),
        ),
    )
    args = []
    for name, payload in {
        "config": config,
        "catalog": ConfiguredAirbyteCatalogSerializer.dump(catalog),
        "state": [AirbyteStateMessageSerializer.dump(state)],
    }.items():
        path = tmp_path / f"{name}.json"
        path.write_text(json.dumps(payload))
        args += [f"--{name}", str(path)]
    record = {"id": 1, "createdAt": "2024-01-02T00:00:00Z", "updatedAt": "2024-01-05T00:00:00Z"}
    programs = requests_mock.get("/rest/asset/v1/programs.json", json={"result": [record]})
    monkeypatch.setattr(sys, "argv", ["source-marketo", "read", *args])
    monkeypatch.setattr(sys, "excepthook", sys.excepthook)

    run()

    assert [(r.qs["earliestupdatedat"][0].upper(), r.qs["latestupdatedat"][0].upper()) for r in programs.request_history] == [
        ("2024-01-04T00:00:00Z", "2024-01-06T00:00:00Z")
    ]
    messages = [json.loads(line) for line in capsys.readouterr().out.splitlines() if line.startswith("{")]
    assert [message["record"]["data"] for message in messages if message["type"] == "RECORD"] == [record]
    states = [message["state"]["stream"]["stream_state"] for message in messages if message["type"] == "STATE"]
    assert states[-1] == {"updatedAt": "2024-01-05T00:00:00Z"}


def test_run_emits_error_trace_if_state_cannot_be_loaded(tmp_path):
    state = tmp_path / "state.json"
    state.write_text('[{"type": "STREAM"}]')
    config = tmp_path / "config.json"
    config.write_text("{}")
    catalog = tmp_path / "catalog.json"
    catalog.write_text('{"streams": []}')
    entrypoint = Path(__file__).resolve().parents[1] / "main.py"

    result = subprocess.run(
        [sys.executable, str(entrypoint), "read", "--config", str(config), "--catalog", str(catalog), "--state", str(state)],
        capture_output=True,
        text=True,
        timeout=20,
    )

    assert result.returncode == 1, result.stderr
    messages = [json.loads(line) for line in result.stdout.splitlines() if line.startswith("{")]
    traces = [message["trace"] for message in messages if message["type"] == "TRACE"]
    assert [trace["type"] for trace in traces] == ["ERROR"], result.stderr
    assert traces[0]["error"]["failure_type"] == "system_error"
