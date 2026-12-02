# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Tests for the Survicate Data Export API v2 pagination declared in `manifest.yaml`."""

import json

import pytest
from conftest import get_source

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse


CONFIG = {"api_key": "test_api_key", "start_date": "2024-01-01T00:00:00Z"}
BASE_URL = "https://data-api.survicate.com/v2"


def _page(records: list, next_url: str = None) -> HttpResponse:
    return HttpResponse(
        body=json.dumps({"data": records, "pagination_data": {"has_more": next_url is not None, "next_url": next_url}}),
        status_code=200,
    )


def _surveys_request(**query_params) -> HttpRequest:
    return HttpRequest(url=f"{BASE_URL}/surveys", query_params=query_params or None)


def test_surveys_follows_next_url_relative_to_api_version() -> None:
    catalog = CatalogBuilder().with_stream("surveys", SyncMode.full_refresh).build()

    with HttpMocker() as http_mocker:
        http_mocker.get(
            _surveys_request(),
            _page([{"id": "s1", "created_at": "2024-02-01T00:00:00.000000Z"}], next_url="/surveys?start=s2"),
        )
        http_mocker.get(
            _surveys_request(start="s2"),
            _page([{"id": "s2", "created_at": "2024-02-02T00:00:00.000000Z"}]),
        )
        output = read(get_source(CONFIG), CONFIG, catalog)

    assert [record.record.data["id"] for record in output.records] == ["s1", "s2"]


@pytest.mark.parametrize(
    "stream_name, endpoint, primary_key",
    [
        pytest.param("surveys_questions", "questions", "id", id="surveys_questions"),
        pytest.param("surveys_responses", "responses", "uuid", id="surveys_responses"),
    ],
)
def test_survey_substreams_paginate_and_keep_survey_id(stream_name: str, endpoint: str, primary_key: str) -> None:
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()

    with HttpMocker() as http_mocker:
        http_mocker.get(
            _surveys_request(),
            _page([{"id": "s1", "created_at": "2024-02-01T00:00:00.000000Z"}]),
        )
        http_mocker.get(
            HttpRequest(url=f"{BASE_URL}/surveys/s1/{endpoint}"),
            _page([{primary_key: 1}], next_url=f"/surveys/s1/{endpoint}?start=2"),
        )
        http_mocker.get(
            HttpRequest(url=f"{BASE_URL}/surveys/s1/{endpoint}", query_params={"start": "2"}),
            _page([{primary_key: 2}]),
        )
        output = read(get_source(CONFIG), CONFIG, catalog)

    assert [(record.record.data[primary_key], record.record.data["survey_id"]) for record in output.records] == [
        (1, "s1"),
        (2, "s1"),
    ]
