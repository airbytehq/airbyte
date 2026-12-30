#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import json
from pathlib import Path
from urllib.parse import parse_qs, urlparse

import pytest
import requests
from source_surveymonkey.source import SourceSurveymonkey
from source_surveymonkey.streams import Surveys

from airbyte_cdk.models import Status, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder, ConfiguredAirbyteStreamBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.state_builder import StateBuilder


FIXTURES = Path(__file__).parent / "test_streams"
SURVEY_ID = "307785415"
SURVEYS_URL = "https://api.surveymonkey.com/v3/surveys"
DETAILS_URL = f"https://api.surveymonkey.com/v3/surveys/{SURVEY_ID}/details"
RESPONSES_URL = f"https://api.surveymonkey.com/v3/surveys/{SURVEY_ID}/responses/bulk"


def _fixture(name):
    return json.loads((FIXTURES / name).read_text())


def _config(survey_ids=None):
    config = {
        "credentials": {"auth_method": "oauth2.0", "access_token": "access_token"},
        "start_date": "2000-01-01T00:00:00Z",
    }
    if survey_ids is not None:
        config["survey_ids"] = survey_ids
    return config


def _catalog(*streams):
    builder = CatalogBuilder()
    for name, sync_mode in streams:
        builder.with_stream(ConfiguredAirbyteStreamBuilder().with_name(name).with_sync_mode(sync_mode))
    return builder.build()


def _read(config, catalog, state=None):
    return read(SourceSurveymonkey(catalog=catalog, config=config, state=state), config, catalog, state)


def _records(output, stream_name):
    return [message.record.data for message in output.records if message.record.stream == stream_name]


def _query(request):
    return {key: values[0] for key, values in parse_qs(urlparse(request.url).query).items()}


def test_check_fails_on_missing_scopes(requests_mock):
    requests_mock.get("https://api.surveymonkey.com/v3/users/me", json={"scopes": {"granted": ["surveys_read", "users_read"]}})
    status = SourceSurveymonkey(config=_config()).check(logger=None, config=_config())
    assert status.status == Status.FAILED
    assert status.message == repr("missed required scopes: responses_read_detail")


def test_check_succeeds_with_all_scopes(requests_mock):
    requests_mock.get(
        "https://api.surveymonkey.com/v3/users/me",
        json={"scopes": {"granted": ["responses_read_detail", "surveys_read", "users_read"]}},
    )
    status = SourceSurveymonkey(config=_config()).check(logger=None, config=_config())
    assert status.status == Status.SUCCEEDED


def test_read_mixed_catalog_reads_declarative_and_python_streams(requests_mock):
    requests_mock.get(DETAILS_URL, json=_fixture("response_survey_details.json"))
    catalog = _catalog(("surveys", SyncMode.full_refresh), ("survey_pages", SyncMode.full_refresh))

    output = _read(_config([SURVEY_ID]), catalog)

    assert not output.errors
    assert _records(output, "surveys") == _fixture("records_surveys.json")
    assert _records(output, "survey_pages") == _fixture("records_survey_pages.json")


def test_read_python_stream_after_declarative_stream_fails(requests_mock):
    requests_mock.get(DETAILS_URL, json=_fixture("response_survey_details.json"))
    requests_mock.get(f"https://api.surveymonkey.com/v3/surveys/{SURVEY_ID}/collectors", status_code=401, json={"error": {}})
    catalog = _catalog(("survey_collectors", SyncMode.full_refresh), ("surveys", SyncMode.full_refresh))

    output = _read(_config([SURVEY_ID]), catalog)

    assert _records(output, "surveys") == _fixture("records_surveys.json")
    # The read still ends with the error of the declarative stream.
    assert any("did not sync successfully" in error.trace.error.message for error in output.errors)


def test_surveys_ignores_missing_survey(requests_mock):
    requests_mock.get(DETAILS_URL, status_code=404, json={"error": {"id": "1020", "message": "Resource not found"}})
    catalog = _catalog(("surveys", SyncMode.full_refresh))

    output = _read(_config([SURVEY_ID]), catalog)

    assert not output.errors
    assert _records(output, "surveys") == []


def test_backoff_time_uses_default_backoff_for_exceptions():
    stream = Surveys(authenticator=None, start_date=None, survey_ids=[])
    assert stream.backoff_time(requests.ConnectionError()) is None


@pytest.mark.parametrize(
    "stream_state",
    [
        pytest.param({SURVEY_ID: {"date_modified": "2021-06-10T11:00:19+00:00"}}, id="legacy_per_survey_state"),
        pytest.param(
            {"states": [{"partition": {"survey_id": SURVEY_ID}, "cursor": {"date_modified": "2021-06-10T11:00:19"}}]},
            id="per_partition_state",
        ),
        pytest.param(
            {"states": [{"partition": {"survey_id": SURVEY_ID}, "cursor": {"date_modified": "2021-06-10T11:00:19+00:00"}}]},
            id="per_partition_state_with_offset_from_cdk_2",
        ),
    ],
)
def test_survey_responses_reads_saved_state(requests_mock, stream_state):
    responses = requests_mock.get(RESPONSES_URL, json={"data": [{"id": "1", "date_modified": "2021-06-11T08:00:00+00:00"}], "links": {}})
    catalog = _catalog(("survey_responses", SyncMode.incremental))
    state = StateBuilder().with_stream_state("survey_responses", stream_state).build()

    output = _read(_config([SURVEY_ID]), catalog, state)

    assert not output.errors
    assert _query(responses.last_request)["start_modified_at"] == "2021-06-10T11:00:19"
    assert len(_records(output, "survey_responses")) == 1
    final_state = output.most_recent_state.stream_state.__dict__
    assert {"partition": {"survey_id": SURVEY_ID}, "cursor": {"date_modified": "2021-06-11T08:00:00"}} in final_state["states"]


def test_surveys_reads_saved_state(requests_mock):
    survey_ids = requests_mock.get(SURVEYS_URL, json=_fixture("response_survey_ids.json"))
    requests_mock.get(DETAILS_URL, json=_fixture("response_survey_details.json"))
    requests_mock.get("https://api.surveymonkey.com/v3/surveys/307785388/details", status_code=404, json={"error": {}})
    catalog = _catalog(("surveys", SyncMode.incremental))
    state = StateBuilder().with_stream_state("surveys", {"date_modified": "2021-06-01T00:00:00"}).build()

    output = _read(_config(), catalog, state)

    assert not output.errors
    assert _query(survey_ids.last_request)["start_modified_at"] == "2021-06-01T00:00:00"
    assert survey_ids.last_request.headers["Authorization"] == "Bearer access_token"
    assert output.most_recent_state.stream_state.__dict__ == {"date_modified": "2021-06-10T11:07:00"}
