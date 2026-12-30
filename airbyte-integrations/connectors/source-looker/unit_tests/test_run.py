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


def _read_content_metadata_stream(stream_name, parents, requests_mock, tmp_path, monkeypatch, capsys):
    requests_mock.post(f"{API}/login", json={"access_token": "test-token", "expires_in": 3600})
    for parent in ("dashboards", "folders", "boards", "looks"):
        ids = parents.get(parent, [])
        requests_mock.get(f"{API}/{parent}", json=[{"id": f"{parent}-{i}", "content_metadata_id": cid} for i, cid in enumerate(ids)])
    catalog = {
        "streams": [
            {
                "stream": {"name": stream_name, "json_schema": {}, "supported_sync_modes": ["full_refresh"]},
                "sync_mode": "full_refresh",
                "destination_sync_mode": "overwrite",
            }
        ]
    }
    messages = _run(["read"], tmp_path, monkeypatch, capsys, config=CONFIG, catalog=catalog)
    return [message["record"]["data"] for message in messages if message["type"] == "RECORD"]


@pytest.mark.parametrize(
    "parents, expected_ids",
    [
        pytest.param(
            {"dashboards": ["11", "12"], "folders": ["21", "22"], "boards": ["31", "32"], "looks": ["41", "42"]},
            ["11", "12", "21", "22", "31", "32", "41", "42"],
            id="all_parents_have_records",
        ),
        pytest.param({"dashboards": ["11"], "looks": ["41"]}, ["11", "41"], id="folders_and_boards_are_empty"),
        pytest.param({"folders": ["21", None]}, ["21"], id="folder_without_content_metadata_id"),
    ],
)
def test_content_metadata_streams_request_each_parent_id_once(parents, expected_ids, requests_mock, tmp_path, monkeypatch, capsys):
    content_metadata = requests_mock.get(
        re.compile(rf"{API}/content_metadata/[^/]+$"), json=lambda request, context: {"id": request.path.rsplit("/", 1)[-1]}
    )
    content_metadata_access = requests_mock.get(
        f"{API}/content_metadata_access",
        json=lambda request, context: [
            {"id": f"{cid}-{permission}", "content_metadata_id": cid, "permission_type": permission}
            for cid in request.qs["content_metadata_id"]
            for permission in ("view", "edit")
        ],
    )
    args = (parents, requests_mock, tmp_path, monkeypatch, capsys)

    metadata_records = _read_content_metadata_stream("content_metadata", *args)
    access_records = _read_content_metadata_stream("content_metadata_access", *args)

    assert sorted(request.path.rsplit("/", 1)[-1] for request in content_metadata.request_history) == expected_ids
    assert sorted(record["id"] for record in metadata_records) == expected_ids
    assert sorted(cid for request in content_metadata_access.request_history for cid in request.qs["content_metadata_id"]) == expected_ids
    assert sorted(record["id"] for record in access_records) == sorted(f"{cid}-{p}" for cid in expected_ids for p in ("view", "edit"))
