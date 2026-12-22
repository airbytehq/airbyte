# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import pytest
import requests_mock as requests_mock_lib
from conftest import get_source

from airbyte_cdk.models import FailureType, Level, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read


_PAGES_URL = "https://api.instatus.com/v2/pages"
_PAGE_API = "https://api.instatus.com/v1/p1"

_REQUESTERS = [
    pytest.param("page_components", f"{_PAGE_API}/components", {}, 3, id="page_components"),
    pytest.param("incidents", f"{_PAGE_API}/incidents", {}, 3, id="incidents"),
    pytest.param(
        "incident_updates",
        f"{_PAGE_API}/incidents/i1/incident-updates/u1",
        {f"{_PAGE_API}/incidents": [{"id": "i1", "updates": [{"id": "u1"}]}]},
        3,
        id="incident_updates",
    ),
    pytest.param("incident_updates", f"{_PAGE_API}/incidents", {}, 5, id="incident_updates_parent"),
    pytest.param("maintenances", f"{_PAGE_API}/maintenances", {}, 3, id="maintenances"),
    pytest.param(
        "maintenance_updates",
        f"{_PAGE_API}/maintenances/m1/maintenance-updates/u1",
        {f"{_PAGE_API}/maintenances": [{"id": "m1", "updates": [{"id": "u1"}]}]},
        3,
        id="maintenance_updates",
    ),
    pytest.param("maintenance_updates", f"{_PAGE_API}/maintenances", {}, 5, id="maintenance_updates_parent"),
    pytest.param("templates", f"{_PAGE_API}/templates", {}, 3, id="templates"),
    pytest.param("team", f"{_PAGE_API}/team", {}, 3, id="team"),
    pytest.param("subscribers", f"{_PAGE_API}/subscribers", {}, 3, id="subscribers"),
    pytest.param("metrics", f"{_PAGE_API}/metrics", {}, 3, id="metrics"),
    pytest.param("public_data", "https://s.instatus.com/summary.json", {}, 5, id="public_data"),
]


def _read(stream_name: str) -> EntrypointOutput:
    config = {"api_key": "test-api-key"}
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
    return read(get_source(config, catalog), config, catalog)


@pytest.mark.parametrize("stream_name,url,parent_responses,max_retries", _REQUESTERS)
def test_429_waits_for_retry_after_then_fails_after_max_retries(
    requests_mock: requests_mock_lib.Mocker,
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
    stream_name: str,
    url: str,
    parent_responses: dict[str, list[dict[str, str | list[dict[str, str]]]]],
    max_retries: int,
) -> None:
    sleeps: list[float] = []
    monkeypatch.setattr("time.sleep", sleeps.append)
    requests_mock.get(_PAGES_URL, json=[{"id": "p1", "subdomain": "s"}])
    for parent_url, body in parent_responses.items():
        requests_mock.get(parent_url, json=body)
    requests_mock.get(url, status_code=429, headers={"Retry-After": "30"})

    output = _read(stream_name)

    assert sum(request.url == url for request in requests_mock.request_history) == max_retries + 1
    # The CDK sleeps for Retry-After plus one second and may also call sleep(0).
    assert [seconds for seconds in sleeps if seconds] == [31] * max_retries
    assert output.records == []
    assert output.errors[0].trace.error.failure_type == FailureType.transient_error
    assert output.errors[0].trace.error.message == "API rate limit exceeded."
    # Without the explicit RETRY filter, the CDK emits a RATE_LIMITED stream status.
    assert "RATE_LIMITED" not in capsys.readouterr().out


def test_page_components_ignores_401(requests_mock: requests_mock_lib.Mocker) -> None:
    requests_mock.get(_PAGES_URL, json=[{"id": "p1", "subdomain": "s1"}, {"id": "p2", "subdomain": "s2"}])
    denied_url = f"{_PAGE_API}/components"
    requests_mock.get(denied_url, status_code=401)
    requests_mock.get("https://api.instatus.com/v1/p2/components", json=[{"id": "c2"}])

    output = _read("page_components")

    assert [message.record.data["id"] for message in output.records] == ["c2"]
    assert output.errors == []
    assert [message.log.message for message in output.logs if message.log.level == Level.ERROR] == []
    assert sum(request.url == denied_url for request in requests_mock.request_history) == 1


def test_page_components_retries_429_with_retry_after(requests_mock: requests_mock_lib.Mocker, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr("time.sleep", lambda *_args, **_kwargs: None)
    requests_mock.get("https://api.instatus.com/v2/pages", json=[{"id": "p1", "subdomain": "s"}])
    component_url = "https://api.instatus.com/v1/p1/components"
    requests_mock.get(
        component_url,
        response_list=[
            {"status_code": 429, "headers": {"Retry-After": "1"}},
            {"status_code": 200, "json": [{"id": "c1"}]},
        ],
    )

    output = _read("page_components")

    assert output.errors == []
    assert [message.record.data["id"] for message in output.records] == ["c1"]
    assert sum(request.url == component_url for request in requests_mock.request_history) == 2
