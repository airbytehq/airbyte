#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import json

import pendulum
import pytest
from source_surveymonkey.source import SourceSurveymonkey


@pytest.fixture(autouse=True)
def isolate_request_cache(monkeypatch, tmp_path):
    # The declarative parent streams use the CDK request cache; keep it per test.
    monkeypatch.setenv("REQUEST_CACHE_PATH", str(tmp_path))


@pytest.fixture(name="read_json")
def read_json_fixture(request):
    def read_json(file_name, skip_folder=False):
        if not skip_folder:
            folder_name = request.node.fspath.basename.split(".")[0]
        with open("unit_tests/" + folder_name + "/" + file_name) as f:
            return json.load(f)

    return read_json


@pytest.fixture(name="read_records")
def read_records_fixture(config):
    def read_records(stream_name):
        # The `config` survey_ids give one partition, {"survey_id": "307785415"}.
        stream = next(filter(lambda x: x.name == stream_name, SourceSurveymonkey(config=config).streams(config=config)))
        return [record.data for partition in stream.generate_partitions() for record in partition.read()]

    return read_records


@pytest.fixture
def args_mock():
    return {"authenticator": None, "start_date": pendulum.parse("2000-01-01"), "survey_ids": []}


@pytest.fixture
def config(args_mock):
    return {
        **args_mock,
        "survey_ids": ["307785415"],
        "credentials": {"auth_method": "oauth2.0", "access_token": "access_token"},
        "start_date": args_mock["start_date"].to_iso8601_string(),
    }
