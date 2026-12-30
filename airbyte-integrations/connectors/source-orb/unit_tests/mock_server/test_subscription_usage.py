# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from datetime import datetime, timedelta, timezone

import pytest
from freezegun import freeze_time

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.state_builder import StateBuilder


_BASE_URL = "https://api.billwithorb.com/v1"
_NOW = datetime(2025, 1, 2, tzinfo=timezone.utc)


def _config(start_date="2025-01-01T00:00:00Z", **extra):
    return {"api_key": "test-token", "start_date": start_date, "end_date": "2025-01-02T00:00:00Z", **extra}


def _subscription(index, created_at="2025-01-01T12:00:00Z"):
    return {
        "id": f"sub-{index}",
        "plan": {"id": f"plan-{index}"},
        "customer": {"id": f"customer-{index}", "external_customer_id": f"external-{index}"},
        "created_at": created_at,
    }


def _parent_request(path):
    # no `created_at` filter: usage has to be read for every subscription, whenever it was created
    return HttpRequest(f"{_BASE_URL}/{path}", query_params={"limit": "50"})


def _usage_request(subscription_id, window_start, window_end, **extra):
    params = {
        "granularity": "day",
        "timeframe_start": window_start.strftime("%Y-%m-%dT%H:%M:%S.%f%z"),
        "timeframe_end": window_end.strftime("%Y-%m-%dT%H:%M:%S.%f%z"),
        **extra,
    }
    return HttpRequest(f"{_BASE_URL}/subscriptions/{subscription_id}/usage", query_params=params)


def _bucket(start, quantity):
    return {"quantity": quantity, "timeframe_start": start.isoformat(), "timeframe_end": (start + timedelta(days=1)).isoformat()}


def _usage(metric_id, buckets, group=None):
    item = {"billable_metric": {"id": metric_id, "name": "API calls"}, "usage": buckets, "view_mode": "periodic"}
    if group is not None:
        item["metric_group"] = {"property_key": "region", "property_value": group}
    return item


def _response(*items):
    return HttpResponse(json.dumps({"data": list(items)}))


def _record(subscription_id, metric_id, bucket, group=""):
    return {
        **bucket,
        "subscription_id": subscription_id,
        "billable_metric_id": metric_id,
        "billable_metric_name": "API calls",
        "grouping_key": group,
    }


def _read(get_source, config, state=None, sync_mode=SyncMode.full_refresh):
    catalog = CatalogBuilder().with_stream("subscription_usage", sync_mode).build()
    return read(get_source(config, catalog, state), config, catalog, state)


def _records(output):
    return sorted((message.record.data for message in output.records), key=lambda record: json.dumps(record, sort_keys=True))


@freeze_time("2025-01-02T00:00:00Z")
@pytest.mark.parametrize("grouping_key", [None, "region"])
@pytest.mark.parametrize("plan_id", [None, "plan-1"])
@pytest.mark.parametrize("empty_usage", [False, True])
@pytest.mark.parametrize("start_date", ["2025-01-01T00:00:00Z", "2023-11-01T00:00:00Z"], ids=["one-day", "fourteen-months"])
def test_subscription_usage_read(get_source, grouping_key, plan_id, empty_usage, start_date) -> None:
    config = _config(start_date)
    if grouping_key:
        config["subscription_usage_grouping_key"] = grouping_key
    if plan_id:
        config["plan_id"] = plan_id
    start = datetime.strptime(start_date, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    # `timeframe_end` is exclusive in Orb, so each window ends exactly where the next one starts
    window_starts = [start + timedelta(days=offset) for offset in range(0, (_NOW - start).days + 1, 30)]
    windows = list(zip(window_starts, window_starts[1:] + [_NOW]))

    expected = []
    requests = [_parent_request("subscriptions")]
    with HttpMocker() as mocker:
        mocker.get(requests[0], _response(_subscription(1), _subscription(2)))
        if grouping_key:
            # `None` is a fixed-fee price, which has no billable metric to request usage for
            plans = [
                {
                    "id": f"plan-{index}",
                    "created_at": "2022-01-01T00:00:00Z",
                    "prices": [{"billable_metric": metric} for metric in (None, {"id": f"metric-{index}-1"}, {"id": f"metric-{index}-2"})],
                }
                for index in (1, 2)
            ]
            requests.append(_parent_request("plans"))
            mocker.get(requests[-1], _response(*plans))
        for index in (1, 2):
            if plan_id and plan_id != f"plan-{index}":
                continue
            for metric_id in (f"metric-{index}-1", f"metric-{index}-2") if grouping_key else (None,):
                for window_start, window_end in windows:
                    buckets = [_bucket(window_start, 5), _bucket(window_start + timedelta(days=1), 0)]
                    if grouping_key:
                        extra = {"group_by": grouping_key, "billable_metric_id": metric_id}
                        # "123" must stay a string
                        items = [_usage(metric_id, buckets, group) for group in ("west", "123")]
                        records = [_record(f"sub-{index}", metric_id, buckets[0], group) for group in ("west", "123")]
                    else:
                        extra = {}
                        items = [_usage(metric, buckets) for metric in ("metric-a", "metric-b")]
                        records = [_record(f"sub-{index}", metric, buckets[0]) for metric in ("metric-a", "metric-b")]
                    requests.append(_usage_request(f"sub-{index}", window_start, window_end, **extra))
                    mocker.get(requests[-1], _response(*([] if empty_usage else items)))
                    expected += [] if empty_usage else records

        output = _read(get_source, config)

        assert _records(output) == sorted(expected, key=lambda record: json.dumps(record, sort_keys=True))
        assert not output.errors
        for request in requests:
            mocker.assert_number_of_calls(request, 1)


@freeze_time("2025-01-02T00:00:00Z")
def test_saved_parent_state_does_not_limit_the_subscriptions_read(get_source) -> None:
    """The nested parents share their names with the top-level streams, whose saved state must not filter them."""
    config = _config(subscription_usage_grouping_key="region")
    state = (
        StateBuilder()
        .with_stream_state("subscriptions", {"created_at": "2025-01-01T12:00:00+00:00"})
        .with_stream_state("plans", {"created_at": "2025-01-01T12:00:00+00:00"})
        .build()
    )
    start = datetime(2025, 1, 1, tzinfo=timezone.utc)
    bucket = _bucket(start, 5)
    with HttpMocker() as mocker:
        # an all-digit ID must stay a string
        subscription = {**_subscription(1, created_at="2022-02-01T00:00:00Z"), "id": "1234"}
        mocker.get(_parent_request("subscriptions"), _response(subscription))
        plan = {"id": "plan-1", "created_at": "2022-01-01T00:00:00Z", "prices": [{"billable_metric": {"id": "metric-1"}}]}
        mocker.get(_parent_request("plans"), _response(plan))
        mocker.get(
            _usage_request("1234", start, _NOW, group_by="region", billable_metric_id="metric-1"),
            _response(_usage("metric-1", [bucket], "west")),
        )

        output = _read(get_source, config, state)

    assert not output.errors
    assert _records(output) == [_record("1234", "metric-1", bucket, "west")]


@freeze_time("2025-01-02T00:00:00Z")
def test_next_sync_resumes_from_the_last_day_with_usage(get_source) -> None:
    config = _config("2024-11-01T00:00:00Z")
    start = datetime(2024, 11, 1, tzinfo=timezone.utc)
    window_2, window_3 = start + timedelta(days=30), start + timedelta(days=60)
    # Orb starts each day at the local midnight of the customer
    last_day = datetime(2024, 12, 20, 8, tzinfo=timezone.utc)
    with HttpMocker() as mocker:
        mocker.get(_parent_request("subscriptions"), _response(_subscription(1)))
        mocker.get(_usage_request("sub-1", start, window_2), _response(_usage("metric-1", [_bucket(start, 1)])))
        mocker.get(_usage_request("sub-1", window_2, window_3), _response(_usage("metric-1", [_bucket(last_day, 2)])))
        mocker.get(_usage_request("sub-1", window_3, _NOW), _response(_usage("metric-1", [_bucket(window_3, 0)])))
        first = _read(get_source, config, sync_mode=SyncMode.incremental)

    assert not first.errors
    assert len(first.records) == 2
    stream_state = first.most_recent_state.stream_state
    assert stream_state.states == [
        {"partition": {"subscription_id": "sub-1"}, "cursor": {"timeframe_start": "2024-12-20T08:00:00.000000+0000"}}
    ]

    updated_bucket = _bucket(last_day, 3)
    with HttpMocker() as mocker:
        mocker.get(_parent_request("subscriptions"), _response(_subscription(1)))
        mocker.get(_usage_request("sub-1", last_day, _NOW), _response(_usage("metric-1", [updated_bucket])))
        state = StateBuilder().with_stream_state("subscription_usage", stream_state).build()
        second = _read(get_source, config, state, SyncMode.incremental)

    assert not second.errors
    assert _records(second) == [_record("sub-1", "metric-1", updated_bucket)]


@freeze_time("2025-01-02T00:00:00Z")
@pytest.mark.parametrize("end_date, expected_end", [("2024-12-10T00:00:00Z", datetime(2024, 12, 10, tzinfo=timezone.utc)), (None, _NOW)])
def test_usage_is_requested_up_to_end_date(get_source, end_date, expected_end) -> None:
    config = _config("2024-12-05T00:00:00Z", end_date=end_date)
    if end_date is None:
        del config["end_date"]
    start = datetime(2024, 12, 5, tzinfo=timezone.utc)
    bucket = _bucket(start, 5)
    with HttpMocker() as mocker:
        mocker.get(_parent_request("subscriptions"), _response(_subscription(1)))
        mocker.get(_usage_request("sub-1", start, expected_end), _response(_usage("metric-1", [bucket])))
        output = _read(get_source, config)

    assert not output.errors
    assert _records(output) == [_record("sub-1", "metric-1", bucket)]


@freeze_time("2025-01-02T00:00:00Z")
@pytest.mark.parametrize(
    "subscriptions, extra_config",
    [
        pytest.param([], {}, id="no_subscriptions"),
        pytest.param([_subscription(1)], {"plan_id": "plan-without-subscriptions"}, id="plan_id_matches_nothing"),
    ],
)
def test_no_usage_request_without_a_subscription(get_source, subscriptions, extra_config) -> None:
    config = _config(**extra_config)
    with HttpMocker() as mocker:
        # any request other than this one fails the read, because it is not mocked
        mocker.get(_parent_request("subscriptions"), _response(*subscriptions))
        output = _read(get_source, config, sync_mode=SyncMode.incremental)

    assert not output.errors
    assert not output.records
    assert output.state_messages
