#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import json
import re
import sys

import pytest
from source_looker.run import run


CONFIG = {"domain": "example.looker.com", "client_id": "test-client-id", "client_secret": "test-client-secret"}
API = "https://example.looker.com/api/4.0"


def _run(args, tmp_path, monkeypatch, capsys, **files):
    for name, payload in files.items():
        path = tmp_path / f"{name}.json"
        path.write_text(json.dumps(payload))
        args += [f"--{name}", str(path)]
    monkeypatch.setattr(sys, "argv", ["source-looker", *args])
    monkeypatch.setattr(sys, "excepthook", sys.excepthook)
    run()
    return [json.loads(line) for line in capsys.readouterr().out.splitlines() if line.startswith("{")]


@pytest.mark.parametrize(
    "config, run_looks_listed",
    [
        pytest.param({**CONFIG, "run_look_ids": ["1"]}, True, id="with_run_look_ids"),
        pytest.param(CONFIG, False, id="without_run_look_ids"),
    ],
)
def test_discover_lists_run_looks_only_when_config_has_look_ids(config, run_looks_listed, tmp_path, monkeypatch, capsys):
    messages = _run(["discover"], tmp_path, monkeypatch, capsys, config=config)

    stream_names = [stream["name"] for message in messages if message["type"] == "CATALOG" for stream in message["catalog"]["streams"]]
    assert "color_collections" in stream_names
    assert ("run_looks" in stream_names) is run_looks_listed


def test_read_uses_config_from_cli_arguments(requests_mock, tmp_path, monkeypatch, capsys):
    login = requests_mock.post(f"{API}/login", json={"access_token": "test-token", "expires_in": 3600})
    color_collections = requests_mock.get(f"{API}/color_collections", json=[{"id": "1", "label": "Default"}])
    catalog = {
        "streams": [
            {
                "stream": {"name": "color_collections", "json_schema": {}, "supported_sync_modes": ["full_refresh"]},
                "sync_mode": "full_refresh",
                "destination_sync_mode": "overwrite",
            }
        ]
    }

    messages = _run(["read"], tmp_path, monkeypatch, capsys, config=CONFIG, catalog=catalog)

    assert login.call_count == 1
    assert color_collections.call_count == 1
    assert color_collections.last_request.headers["Authorization"] == "token test-token"
    records = [message["record"] for message in messages if message["type"] == "RECORD"]
    assert [(record["stream"], record["data"]) for record in records] == [("color_collections", {"id": "1", "label": "Default"})]


def test_content_metadata_reads_each_dashboard_once(requests_mock, tmp_path, monkeypatch, capsys):
    requests_mock.post(f"{API}/login", json={"access_token": "test-token", "expires_in": 3600})
    for parent, ids in {"dashboards": ["11", "12"], "folders": ["21", "22"], "boards": ["31", "32"], "looks": ["41", "42"]}.items():
        requests_mock.get(f"{API}/{parent}", json=[{"id": cid, "content_metadata_id": cid} for cid in ids])
    content_metadata = requests_mock.get(
        re.compile(rf"{API}/content_metadata/\d+$"), json=lambda request, context: {"id": request.path.rsplit("/", 1)[-1]}
    )
    catalog = {
        "streams": [
            {
                "stream": {"name": "content_metadata", "json_schema": {}, "supported_sync_modes": ["full_refresh"]},
                "sync_mode": "full_refresh",
                "destination_sync_mode": "overwrite",
            }
        ]
    }

    messages = _run(["read"], tmp_path, monkeypatch, capsys, config=CONFIG, catalog=catalog)

    assert sorted(request.path.rsplit("/", 1)[-1] for request in content_metadata.request_history) == ["11", "12"]
    records = [message["record"]["data"] for message in messages if message["type"] == "RECORD"]
    assert sorted(record["id"] for record in records) == ["11", "12"]
