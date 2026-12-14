#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import json
import sys

from source_surveymonkey.run import run


def test_run_migrates_config_before_the_source_is_created(tmp_path, monkeypatch, capsys):
    config_path = tmp_path / "config.json"
    config_path.write_text(json.dumps({"access_token": "access_token", "start_date": "2021-01-01T00:00:00Z"}))
    monkeypatch.setattr(sys, "argv", ["source-surveymonkey", "discover", "--config", str(config_path)])

    run()

    messages = [json.loads(line) for line in capsys.readouterr().out.splitlines() if line.startswith("{")]
    assert [message["type"] for message in messages if message["type"] in ("CONTROL", "CATALOG")] == ["CONTROL", "CATALOG"]
    catalog = next(message["catalog"] for message in messages if message["type"] == "CATALOG")
    assert len(catalog["streams"]) == 6
    assert json.loads(config_path.read_text())["credentials"] == {"access_token": "access_token", "auth_method": "oauth2.0"}
