#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import json
import re
from unittest.mock import Mock

import pytest
from destination_astra.astra_client import AstraClient
from destination_astra.config import AstraIndexingModel
from pydantic.v1 import ValidationError
from urllib3.exceptions import HTTPError


ASTRA_ENDPOINT = "https://8292d414-dd1b-4c33-8431-e838bedc04f7-us-east1.apps.astra.datastax.com"


@pytest.mark.parametrize(
    ("endpoint", "valid"),
    [
        pytest.param(ASTRA_ENDPOINT, True, id="valid"),
        pytest.param(ASTRA_ENDPOINT.replace("us-east1.", "eu-west-1."), True, id="hyphenated-region"),
        pytest.param(ASTRA_ENDPOINT.replace("https://", "https://user@"), False, id="userinfo"),
        pytest.param(ASTRA_ENDPOINT.replace("us-east1.", "us-east1@other."), False, id="userinfo-in-region"),
        pytest.param(ASTRA_ENDPOINT + "/v1", False, id="path-suffix"),
        pytest.param(ASTRA_ENDPOINT + ".example.test", False, id="host-suffix"),
        pytest.param(ASTRA_ENDPOINT.removeprefix("https://"), False, id="missing-scheme"),
    ],
)
def test_astra_endpoint_validation(endpoint: str, valid: bool) -> None:
    pattern = AstraIndexingModel.schema()["properties"]["astra_db_endpoint"]["pattern"]
    assert bool(re.search(pattern, endpoint)) is valid

    fields = dict(astra_db_endpoint=endpoint, astra_db_app_token="test-token", astra_db_keyspace="keyspace", collection="test")
    if valid:
        assert AstraIndexingModel(**fields).astra_db_endpoint == endpoint
    else:
        with pytest.raises(ValidationError, match="astra_db_endpoint"):
            AstraIndexingModel(**fields)


@pytest.mark.parametrize(
    ("status_code", "exception_type", "prefix"),
    [
        (500, HTTPError, "Astra DB not available. Status code: 500, "),
        (200, Exception, "Astra DB request error - "),
    ],
    ids=["http-error", "application-error"],
)
@pytest.mark.parametrize(
    ("detail", "expected"),
    [
        ("Invalid\r\n\t response  text", "Invalid response text"),
        (" \n\t ", ""),
        ("x" * 500, "x" * 500),
        ("Invalid\r\n\t response " + "x" * 500 + "\nend", "Invalid response " + "x" * 471 + " [truncated]"),
    ],
    ids=["multiline", "blank", "at-limit", "truncated"],
)
def test_astra_error_excerpt(
    monkeypatch: pytest.MonkeyPatch, status_code: int, exception_type: type[Exception], prefix: str, detail: str, expected: str
) -> None:
    body = detail if status_code == 500 else json.dumps({"errors": detail})
    monkeypatch.setattr("destination_astra.astra_client.requests.request", Mock(return_value=Mock(status_code=status_code, text=body)))
    client = AstraClient(ASTRA_ENDPOINT, "test-token", "keyspace", 3, "cosine")

    with pytest.raises(exception_type) as error:
        client.find_collections()

    assert str(error.value) == prefix + expected
