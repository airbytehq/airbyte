# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import pytest
from _helpers import json_response, read_stream, request

from airbyte_cdk.models import FailureType
from airbyte_cdk.test.mock_http import HttpMocker, HttpResponse
from airbyte_cdk.test.models import ExpectedOutcome


@pytest.fixture(autouse=True)
def no_sleep(monkeypatch):
    slept = []
    monkeypatch.setattr("time.sleep", lambda seconds=0, *_args, **_kwargs: slept.append(seconds))
    return slept


def test_teams_retries_429_then_emits_record():
    teams_request = request("teams")
    with HttpMocker() as http_mocker:
        http_mocker.get(
            teams_request,
            [
                HttpResponse(body='{"error":"rate limited"}', status_code=429),
                json_response([{"id": "team-1", "dateCreated": "2024-01-02T00:00:00.000+0000"}]),
            ],
        )

        output = read_stream("teams")

        assert not output.errors
        assert [record.record.data["id"] for record in output.records] == ["team-1"]
        http_mocker.assert_number_of_calls(teams_request, 2)


@pytest.mark.parametrize(
    "stream_name, path, last_exception",
    [
        pytest.param("teams", "teams", "Rate limits hit...Retrying", id="rate_limit_retry"),
        pytest.param(
            "team_analytics",
            "teams/team-1/analytics",
            "HTTP Status Code: 429. Error: Too many requests.",
            id="rate_limit_retry_ignore_bad_request",
        ),
    ],
)
def test_persistent_429_retries_three_times_with_exponential_backoff_then_fails(no_sleep, stream_name, path, last_exception):
    stream_request = request(path)
    with HttpMocker() as http_mocker:
        if stream_name != "teams":
            http_mocker.get(request("teams"), json_response([{"id": "team-1", "dateCreated": "2024-01-02T00:00:00.000+0000"}]))
        http_mocker.get(stream_request, HttpResponse(body='{"error":"rate limited"}', status_code=429))

        output = read_stream(stream_name, expected_outcome=ExpectedOutcome.EXPECT_EXCEPTION)

        http_mocker.assert_number_of_calls(stream_request, 4)

    assert not output.records
    error = output.errors[0].trace.error
    assert error.failure_type == FailureType.transient_error
    assert error.message == "API rate limit exceeded."
    assert error.internal_message == f"Rate limit retry budget exhausted. Last exception: {last_exception}"
    # ExponentialBackoffStrategy(factor=2) asks for 2 * 2**attempt seconds; the CDK sleeps one second longer.
    assert [seconds for seconds in no_sleep if seconds] == [5.0, 9.0, 17.0]


def test_tag_categories_ignores_bad_request():
    teams_request = request("teams")
    bad_request_team = request("teams/team-1/tagcategories")
    other_team = request("teams/team-2/tagcategories")
    with HttpMocker() as http_mocker:
        http_mocker.get(
            teams_request,
            json_response(
                [
                    {"id": "team-1", "dateCreated": "2024-01-02T00:00:00.000+0000"},
                    {"id": "team-2", "dateCreated": "2024-01-03T00:00:00.000+0000"},
                ]
            ),
        )
        http_mocker.get(bad_request_team, HttpResponse(body='{"error":"bad request"}', status_code=400))
        http_mocker.get(other_team, json_response([{"id": "category-2", "name": "Category 2"}]))

        output = read_stream("tag_categories")

        assert not output.errors
        assert [record.record.data["id"] for record in output.records] == ["category-2"]
        http_mocker.assert_number_of_calls(teams_request, 1)
        http_mocker.assert_number_of_calls(bad_request_team, 1)
        http_mocker.assert_number_of_calls(other_team, 1)


def test_teams_401_is_config_error():
    teams_request = request("teams")
    with HttpMocker() as http_mocker:
        http_mocker.get(teams_request, HttpResponse(body='{"error":"unauthorized"}', status_code=401))

        output = read_stream("teams", expected_outcome=ExpectedOutcome.EXPECT_EXCEPTION)

        assert output.errors
        assert output.errors[0].trace.error.failure_type == FailureType.config_error
        http_mocker.assert_number_of_calls(teams_request, 1)
