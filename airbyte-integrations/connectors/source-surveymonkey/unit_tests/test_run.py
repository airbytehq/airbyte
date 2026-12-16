#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import json
import sys
from urllib.parse import parse_qs, urlparse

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


def test_run_gives_the_saved_state_to_the_source(tmp_path, monkeypatch, capsys, requests_mock):
    survey_id = "307785415"
    responses = requests_mock.get(
        f"https://api.surveymonkey.com/v3/surveys/{survey_id}/responses/bulk",
        json={"data": [{"id": "1", "date_modified": "2021-06-11T08:00:00+00:00"}], "links": {}},
    )
    config_path = tmp_path / "config.json"
    config_path.write_text(
        json.dumps(
            {
                "credentials": {"auth_method": "oauth2.0", "access_token": "access_token"},
                "start_date": "2021-01-01T00:00:00Z",
                "survey_ids": [survey_id],
            }
        )
    )
    catalog_path = tmp_path / "catalog.json"
    catalog_path.write_text(
        json.dumps(
            {
                "streams": [
                    {
                        "stream": {"name": "survey_responses", "json_schema": {}, "supported_sync_modes": ["full_refresh", "incremental"]},
                        "sync_mode": "incremental",
                        "destination_sync_mode": "append",
                    }
                ]
            }
        )
    )
    state_path = tmp_path / "state.json"
    state_path.write_text(
        json.dumps(
            [
                {
                    "type": "STREAM",
                    "stream": {
                        "stream_descriptor": {"name": "survey_responses"},
                        "stream_state": {
                            "states": [{"partition": {"survey_id": survey_id}, "cursor": {"date_modified": "2021-06-10T11:00:19"}}]
                        },
                    },
                }
            ]
        )
    )
    monkeypatch.setattr(
        sys,
        "argv",
        ["source-surveymonkey", "read", "--config", str(config_path), "--catalog", str(catalog_path), "--state", str(state_path)],
    )

    run()

    assert responses.call_count == 1
    assert parse_qs(urlparse(responses.last_request.url).query)["start_modified_at"] == ["2021-06-10T11:00:19"]
    messages = [json.loads(line) for line in capsys.readouterr().out.splitlines() if line.startswith("{")]
    assert [message["record"]["data"]["id"] for message in messages if message["type"] == "RECORD"] == ["1"]
