# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import time
from types import SimpleNamespace

import pytest
import requests
import requests_mock

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.streams.http import rate_limiting
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


_BASE_URL = "https://api.billwithorb.com/v1"
_CONFIG = {"api_key": "test-token", "start_date": "2025-01-01T00:00:00Z", "end_date": "2025-01-02T00:00:00Z"}


def _source(get_source, stream="credits_ledger_entries"):
    catalog = CatalogBuilder().with_stream(stream, SyncMode.full_refresh).build()
    return get_source(_CONFIG, catalog), catalog


@pytest.fixture
def policy_for(get_source):
    source, _ = _source(get_source)
    source.streams(_CONFIG)  # the source loads the budget when it creates the streams
    budget = source._constructor._api_budget
    return lambda path: budget.get_matching_policy(requests.Request("GET", f"{_BASE_URL}/{path}"))


def test_ledger_and_usage_have_separate_policies(policy_for) -> None:
    ledger, usage = policy_for("customers/customer-1/credits/ledger"), policy_for("subscriptions/sub-1/usage")
    assert ledger is not None
    assert usage is not None
    assert ledger is not usage


@pytest.mark.parametrize(
    "path",
    [
        "customers",
        "customers/customer-1",
        "customers/customer-1/credits",
        "customers/customer-1/credits/ledger/entry-1",
        "subscriptions",
        "subscriptions/sub-1",
        "subscriptions/sub-1/usage/1",
        "invoices",
        "plans",
    ],
)
def test_other_paths_have_no_policy(policy_for, path) -> None:
    """Orb allows 100 requests per second on these endpoints."""
    assert policy_for(path) is None


@pytest.mark.parametrize(
    "stream, parent_path, child_path",
    [
        ("credits_ledger_entries", "customers", "customers/{}/credits/ledger"),
        ("subscription_usage", "subscriptions", "subscriptions/{}/usage"),
    ],
)
def test_tenth_request_waits_for_the_next_second(get_source, stream, parent_path, child_path) -> None:
    source, catalog = _source(get_source, stream)
    parents = [
        {"id": f"id-{index}", "plan": {"id": "plan-1"}, "customer": {"id": "customer-1"}, "created_at": "2025-01-01T12:00:00Z"}
        for index in range(10)
    ]
    sent_at = []

    def empty_page(request, context):
        sent_at.append(time.monotonic())
        return {"data": []}

    with requests_mock.Mocker() as mocker:
        mocker.get(f"{_BASE_URL}/{parent_path}", json={"data": parents})
        for parent in parents:
            mocker.get(f"{_BASE_URL}/{child_path.format(parent['id'])}", json=empty_page)
        output = read(source, _CONFIG, catalog)

    assert not output.errors
    assert len(sent_at) == 10
    # nine requests fit in the first second, so the tenth waits for the window
    assert sent_at[8] - sent_at[0] < 0.9
    assert 0.9 <= sent_at[9] - sent_at[0] < 1.9


@pytest.mark.parametrize(
    "stream, parent_path, child_path",
    [
        ("credits_ledger_entries", "customers", "customers/id-1/credits/ledger"),
        ("subscription_usage", "subscriptions", "subscriptions/id-1/usage"),
    ],
)
def test_request_succeeds_after_ten_rate_limit_answers(get_source, monkeypatch, stream, parent_path, child_path) -> None:
    waits = []
    monkeypatch.setattr(rate_limiting, "time", SimpleNamespace(sleep=waits.append))
    monkeypatch.setattr("backoff._sync.time", SimpleNamespace(sleep=lambda seconds: None))
    source, catalog = _source(get_source, stream)
    parent = {"id": "id-1", "plan": {"id": "plan-1"}, "customer": {"id": "customer-1"}, "created_at": "2025-01-01T12:00:00Z"}
    rejected = {"status_code": 429, "headers": {"Retry-After": "7"}, "json": {"title": "Too many requests"}}

    with requests_mock.Mocker() as mocker:
        mocker.get(f"{_BASE_URL}/{parent_path}", json={"data": [parent]})
        child = mocker.get(f"{_BASE_URL}/{child_path}", [rejected] * 10 + [{"json": {"data": []}}])
        output = read(source, _CONFIG, catalog)

    assert not output.errors
    assert child.call_count == 11
    # the CDK adds one second to the wait that the header gives
    assert waits == [8] * 10


def test_source_starts_three_workers(get_source) -> None:
    source, _ = _source(get_source)
    assert source._concurrent_source._threadpool._threadpool._max_workers == 3
