#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import logging
from collections import Counter
from datetime import datetime, timedelta, timezone
from time import time
from typing import Any
from urllib.parse import parse_qs, urlencode, urlsplit

import pytest
import requests_mock
from pytest_mock import MockerFixture
from source_posthog import SourcePosthog

from airbyte_cdk.models import (
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    FailureType,
    SyncMode,
    TraceType,
    Type,
)
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


BASE_URL = "https://pagination.posthog.test"
PROJECT_ID = 2331
EVENTS_URL = f"{BASE_URL}/api/projects/{PROJECT_ID}/events/"
PAGE_SIZE = 1000
FULL_PAGES = 2
LAST_PAGE_RECORDS = 500
ORDER_BY = '["timestamp"]'
LOGGER = logging.getLogger("airbyte")


@pytest.mark.parametrize(
    ("include_order_by", "full_page_tie", "retry_headers", "expected_wait", "event_timezone"),
    [
        (True, False, None, None, timezone.utc),
        (False, False, None, None, timezone.utc),
        (True, True, None, None, timezone.utc),
        (True, False, {"Retry-After": "93"}, 94, timezone.utc),
        (True, False, {}, 3601, timezone.utc),
        pytest.param(True, False, None, None, timezone(timedelta(hours=5)), id="positive-event-offset"),
    ],
)
def test_events_pagination_preserves_each_slice(
    requests_mock: requests_mock.Mocker,
    mocker: MockerFixture,
    include_order_by: bool,
    full_page_tie: bool,
    retry_headers: dict[str, str] | None,
    expected_wait: int | None,
    event_timezone: timezone,
) -> None:
    start = datetime.now(timezone.utc).replace(microsecond=0) - timedelta(hours=36)
    boundary = start + timedelta(days=1)
    one_tick = timedelta(microseconds=1)
    config = {"api_key": "test_api_key", "base_url": BASE_URL, "start_date": start.isoformat(), "events_time_step": 1}

    first_slice_count = FULL_PAGES * PAGE_SIZE + LAST_PAGE_RECORDS
    timestamps = [start + timedelta(seconds=i) for i in range(1, first_slice_count)]
    timestamps[PAGE_SIZE] = timestamps[PAGE_SIZE - 1]
    timestamps[2 * PAGE_SIZE - 1] = timestamps[2 * PAGE_SIZE - 2]
    if full_page_tie:
        timestamps[:PAGE_SIZE] = [timestamps[PAGE_SIZE - 1]] * PAGE_SIZE
    timestamps.extend([boundary - one_tick, boundary, boundary + one_tick])
    events = [
        {"id": str(i), "timestamp": timestamp.astimezone(event_timezone).isoformat(timespec="microseconds"), "event": "test_event"}
        for i, timestamp in enumerate(timestamps)
    ]

    expected_page_requests: list[dict[str, list[str]]] = []
    rate_limited_url = None
    elapsed_seconds = 0.0

    def advance_clock(seconds: float) -> None:
        nonlocal elapsed_seconds
        elapsed_seconds += seconds

    retry_sleep = mocker.patch("airbyte_cdk.sources.streams.http.rate_limiting.time").sleep
    retry_sleep.side_effect = advance_clock
    mocker.patch("pyrate_limiter.clocks.TimeClock.now", side_effect=lambda: int((time() + elapsed_seconds) * 1000))

    def get_events(request: Any, context: Any) -> dict[str, Any]:
        nonlocal rate_limited_url
        params = parse_qs(urlsplit(request.url).query)
        assert set(params) == {"after", "before", "limit", "orderBy"}
        assert all(len(values) == 1 for values in params.values())
        assert params["limit"] == [str(PAGE_SIZE)]
        assert params["orderBy"] == [ORDER_BY]
        assert request.headers["Authorization"] == "Bearer test_api_key"
        if retry_headers is not None and rate_limited_url is None and params in expected_page_requests:
            rate_limited_url = request.url
            context.status_code = 429
            context.headers.update(retry_headers)
            return {"detail": "Request was throttled."}
        after, before = (datetime.fromisoformat(params[key][0]) for key in ("after", "before"))
        if event_timezone != timezone.utc:
            # Older self-hosted PostHog can ignore the offset in `after`.
            after = after.replace(tzinfo=timezone.utc)
        matching = [event for event, timestamp in zip(events, timestamps) if after < timestamp < before]
        results = matching[:PAGE_SIZE]
        if len(matching) > PAGE_SIZE:
            query = {"after": results[-1]["timestamp"], "before": params["before"][0], "limit": str(PAGE_SIZE)}
            if include_order_by:
                query["orderBy"] = ORDER_BY
            next_url = f"{EVENTS_URL}?{urlencode(query)}"
            expected_page_requests.append(
                {
                    **params,
                    "after": [
                        (datetime.fromisoformat(results[-1]["timestamp"]).astimezone(timezone.utc) - one_tick).isoformat(
                            timespec="microseconds"
                        )
                    ],
                }
            )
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
    read = SourcePosthog(catalog=catalog, config=config).read(LOGGER, config, catalog, None)
    if full_page_tie:
        errors = []
        with pytest.raises(AirbyteTracedException, match="timestamp boundary cannot advance safely"):
            for message in read:
                if message.type == Type.TRACE and message.trace.type == TraceType.ERROR:
                    errors.append(message.trace.error)
        assert len(errors) == 1
        assert errors[0].failure_type == FailureType.config_error
        assert "full page shares one timestamp" in errors[0].message
        assert "Use PostHog batch exports" in errors[0].message
        assert not any(parse_qs(urlsplit(request.url).query) in expected_page_requests for request in events_mock.request_history)
        return

    messages = list(read)
    record_ids = [message.record.data["id"] for message in messages if message.type == Type.RECORD]
    assert Counter(record_ids) == Counter(event["id"] for event in events)
    assert [record_id for record_id in record_ids if int(record_id) < first_slice_count] == [
        event["id"] for event in events[:first_slice_count]
    ]
    assert [record_id for record_id in record_ids if int(record_id) >= first_slice_count] == [
        event["id"] for event in events[first_slice_count:]
    ]

    assert events_mock.call_count == FULL_PAGES + 2 + (retry_headers is not None)
    if retry_headers is not None:
        assert rate_limited_url is not None
        assert sum(request.url == rate_limited_url for request in events_mock.request_history) == 2
        retry_sleep.assert_called_once_with(expected_wait)
    assert len(expected_page_requests) == FULL_PAGES
    requests = [parse_qs(urlsplit(request.url).query) for request in events_mock.request_history]
    for query in expected_page_requests:
        assert query in requests
