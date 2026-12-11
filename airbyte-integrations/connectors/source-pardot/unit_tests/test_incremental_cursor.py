# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from datetime import datetime, timedelta, timezone
from urllib.parse import parse_qs, urlsplit

import pytest
import requests_mock
import yaml
from conftest import _YAML_FILE_PATH, get_source
from freezegun import freeze_time

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.state_builder import StateBuilder


_CONFIG = {
    "client_id": "client_id",
    "client_secret": "client_secret",
    "refresh_token": "refresh_token",
    "pardot_business_unit_id": "business_unit_id",
    "start_date": "2024-01-01T00:00:00Z",
    "is_sandbox": False,
}


def test_v5_incremental_streams_format_cursor_with_its_timezone() -> None:
    manifest = yaml.safe_load(_YAML_FILE_PATH.read_text())
    v5_incremental_streams = {
        name: stream
        for name, stream in manifest["definitions"]["streams"].items()
        if stream.get("incremental_sync") and stream["retriever"]["requester"]["path"].startswith("v5/")
    }

    assert len(v5_incremental_streams) == 21
    assert all(stream["incremental_sync"]["datetime_format"] == "%Y-%m-%dT%H:%M:%S%z" for stream in v5_incremental_streams.values())


@pytest.mark.parametrize(
    ("cursor_state", "record_time", "expected_cursor"),
    [
        (
            None,
            datetime(2024, 1, 1, 1, tzinfo=timezone.utc),
            datetime(2024, 1, 1, tzinfo=timezone.utc),
        ),
        (
            "2024-02-01T12:00:00-05:00",
            datetime(2024, 2, 1, 18, tzinfo=timezone.utc),
            datetime(2024, 2, 1, 12, tzinfo=timezone(timedelta(hours=-5))),
        ),
    ],
)
@freeze_time("2024-02-03T00:00:00Z")
def test_incremental_request_does_not_skip_record_after_cursor(
    cursor_state: str | None, record_time: datetime, expected_cursor: datetime
) -> None:
    state_builder = StateBuilder()
    if cursor_state:
        state_builder.with_stream_state("campaigns", {"updatedAt": cursor_state})
    state = state_builder.build()
    catalog = CatalogBuilder().with_stream("campaigns", SyncMode.incremental).build()
    source = get_source(_CONFIG, catalog, state)
    requested_cursors: list[datetime] = []

    def respond_to_campaigns(request, _context):
        cursor = parse_qs(urlsplit(request.url).query)["updatedAtAfter"][0]
        requested_cursors.append(datetime.strptime(cursor, "%Y-%m-%dT%H:%M:%S%z"))
        records = [{"id": 1, "updatedAt": record_time.isoformat()}] if requested_cursors[-1] < record_time else []
        return {"values": records, "nextPageUrl": None}

    with requests_mock.Mocker() as mocker:
        mocker.post("https://login.salesforce.com/services/oauth2/token", json={"access_token": "token"})
        mocker.get("https://pi.pardot.com/api/v5/objects/campaigns", json=respond_to_campaigns)
        output = read(source, _CONFIG, catalog, state)

    assert not output.errors
    assert requested_cursors == [expected_cursor]
    assert len(output.records) == 1
