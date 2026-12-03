# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import pytest

from airbyte_cdk.test.mock_http import HttpMocker

from .analytics_helpers import ANALYTICS_SPECS, download_processing_date, expected_record_id, processing_date, read_analytics_stream
from .utils import latest_stream_state


_NEW_STREAMS = [name for name, spec in ANALYTICS_SPECS.items() if spec.family in ("discovery", "sessions", "downloads_detailed")]
_NEW_INCREMENTAL_STREAMS = [
    name
    for name in _NEW_STREAMS
    if not ANALYTICS_SPECS[name].historical and ANALYTICS_SPECS[name].stage in ("instance", "segment", "download")
]


@pytest.mark.parametrize("stream_name", _NEW_STREAMS)
def test_read_records_from_its_own_report(stream_name: str) -> None:
    spec = ANALYTICS_SPECS[stream_name]
    with HttpMocker() as http_mocker:
        output = read_analytics_stream(http_mocker, stream_name)

    assert not output.errors
    assert len(output.records) == 1
    record = output.records[0].record.data
    if spec.stage == "download":
        assert record["Date"] == download_processing_date()
    else:
        assert record["id"] == expected_record_id(stream_name)
    assert record["app_id"] == "app-1"
    assert record["access_type"] == ("ONE_TIME_SNAPSHOT" if spec.historical else "ONGOING")


@pytest.mark.parametrize("stream_name", _NEW_INCREMENTAL_STREAMS)
def test_incremental_sync_uses_state(stream_name: str) -> None:
    with HttpMocker() as http_mocker:
        output = read_analytics_stream(http_mocker, stream_name, incremental=True)

    expected_cursor = download_processing_date() if ANALYTICS_SPECS[stream_name].stage == "download" else processing_date()
    assert len(output.records) == 1
    assert latest_stream_state(output, "processing_date") == expected_cursor


@pytest.mark.parametrize("stream_name", _NEW_STREAMS)
def test_unavailable_resource_is_ignored(stream_name: str) -> None:
    with HttpMocker() as http_mocker:
        output = read_analytics_stream(http_mocker, stream_name, ignored_error=True)

    assert not output.records
