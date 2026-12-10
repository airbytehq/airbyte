#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import logging
from collections import Counter
from datetime import datetime, timedelta, timezone
from typing import Any
from urllib.parse import parse_qs, urlencode, urlsplit

import pytest
import requests_mock
from source_posthog import SourcePosthog

from airbyte_cdk.models import ConfiguredAirbyteCatalog, ConfiguredAirbyteStream, DestinationSyncMode, SyncMode, Type


BASE_URL = "https://app.posthog.com"
PROJECT_ID = 2331
EVENTS_URL = f"{BASE_URL}/api/projects/{PROJECT_ID}/events/"
PAGE_SIZE = 1000
FULL_PAGES = 2
LAST_PAGE_RECORDS = 500
ORDER_BY = '["timestamp"]'
LOGGER = logging.getLogger("airbyte")


@pytest.mark.parametrize("include_order_by", [True, False])
def test_events_pagination_preserves_each_slice(requests_mock: requests_mock.Mocker, include_order_by: bool) -> None:
    start = datetime.now(timezone.utc).replace(microsecond=0) - timedelta(hours=36)
    boundary = start + timedelta(days=1)
    one_tick = timedelta(microseconds=1)
    config = {"api_key": "test_api_key", "base_url": BASE_URL, "start_date": start.isoformat(), "events_time_step": 1}

    first_slice_count = FULL_PAGES * PAGE_SIZE + LAST_PAGE_RECORDS
    timestamps = [start + timedelta(seconds=i) for i in range(1, first_slice_count)]
    timestamps.extend([boundary - one_tick, boundary, boundary + one_tick])
    events = [
        {"id": str(i), "timestamp": timestamp.isoformat(timespec="microseconds"), "event": "test_event"}
        for i, timestamp in enumerate(timestamps)
    ]

    next_links: list[str] = []

    def get_events(request: Any, context: Any) -> dict[str, Any]:
        params = parse_qs(urlsplit(request.url).query)
        assert set(params) == {"after", "before", "limit", "orderBy"}
        assert all(len(values) == 1 for values in params.values())
        assert params["limit"] == [str(PAGE_SIZE)]
        assert params["orderBy"] == [ORDER_BY]
        assert request.headers["Authorization"] == "Bearer test_api_key"
        after, before = (datetime.fromisoformat(params[key][0]) for key in ("after", "before"))
        matching = [event for event, timestamp in zip(events, timestamps) if after < timestamp < before]
        results = matching[:PAGE_SIZE]
        if len(matching) > PAGE_SIZE:
            query = {"after": results[-1]["timestamp"], "before": params["before"][0], "limit": str(PAGE_SIZE)}
            if include_order_by:
                query["orderBy"] = ORDER_BY
            next_url = f"{EVENTS_URL}?{urlencode(query)}"
            next_links.append(next_url)
            return {"results": results, "next": next_url}
        return {"results": results, "next": None} if include_order_by else {"results": results}

    requests_mock.get(f"{BASE_URL}/api/projects", json={"results": [{"id": PROJECT_ID}], "next": None})
    events_mock = requests_mock.get(EVENTS_URL, json=get_events)
    source = SourcePosthog(config=config)
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=stream,
                sync_mode=SyncMode.incremental,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=["timestamp"],
            )
            for stream in source.discover(LOGGER, config).streams
            if stream.name == "events"
        ]
    )
    messages = list(SourcePosthog(catalog=catalog, config=config).read(LOGGER, config, catalog, None))
    record_ids = [message.record.data["id"] for message in messages if message.type == Type.RECORD]
    assert Counter(record_ids) == Counter(event["id"] for event in events)
    assert [record_id for record_id in record_ids if int(record_id) < first_slice_count] == [
        event["id"] for event in events[:first_slice_count]
    ]
    assert [record_id for record_id in record_ids if int(record_id) >= first_slice_count] == [
        event["id"] for event in events[first_slice_count:]
    ]

    assert events_mock.call_count == FULL_PAGES + 2
    assert len(next_links) == FULL_PAGES
    requests = [request.url for request in events_mock.request_history]
    for next_url in next_links:
        expected_url = next_url if include_order_by else f"{next_url}&{urlencode({'orderBy': ORDER_BY})}"
        assert expected_url in requests
