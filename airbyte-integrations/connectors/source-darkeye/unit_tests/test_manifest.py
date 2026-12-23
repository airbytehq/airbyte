# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Behaviour tests for manifest.yaml against mocked DarkEye responses.

Response shapes follow the public API docs of HaveIBeenRansom
(https://haveibeenransom.com/howapi) and Breach House (https://breach.house/docs).
"""

import logging
from pathlib import Path

import yaml

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder, ConfiguredAirbyteStreamBuilder
from airbyte_cdk.test.entrypoint_wrapper import discover, read


MANIFEST = yaml.safe_load((Path(__file__).parents[1] / "manifest.yaml").read_text())
HIBR = "https://haveibeenransom.com/api/metadata/domain"
BREACH_HOUSE = "https://breach.house/api/v1/search"
BOTH = {"domains": ["example.com", "example.org"], "hibr_api_key": "hibr-key", "breach_house_api_key": "bh-key"}


def _read(stream, config, expecting_exception=False):
    catalog = CatalogBuilder().with_stream(ConfiguredAirbyteStreamBuilder().with_name(stream).with_sync_mode(SyncMode.full_refresh)).build()
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=config, catalog=catalog, state=None)
    return read(source, config, catalog, expecting_exception=expecting_exception)


def _records(output):
    return [r.record.data for r in output.records]


def _hibr_page(ids, page, has_next):
    return {
        "success": True,
        "results": [{"id": i, "group_name": "akira", "post_title": f"Victim {i}", "website": "example.com"} for i in ids],
        "pagination": {"current_page": page, "total_pages": 2, "has_next": has_next, "has_previous": page > 1},
    }


def _breach_house(**sections):
    body = {name: {"total": 0, "results": []} for name in ["ransomware", "breaches", "leads", "stealers"]}
    for name, ids in sections.items():
        body[name] = {"total": len(ids), "results": [{"id": i, "post_title": f"Item {i}"} for i in ids]}
    return body


def test_hibr_pages_until_has_next_is_false_per_domain(requests_mock):
    for domain in BOTH["domains"]:
        requests_mock.get(f"{HIBR}/{domain}/1", json=_hibr_page([f"{domain}-1"], 1, True))
        requests_mock.get(f"{HIBR}/{domain}/2", json=_hibr_page([f"{domain}-2"], 2, False))
    output = _read("hibr_ransomware", BOTH)

    records = _records(output)
    assert sorted(r["id"] for r in records) == ["example.com-1", "example.com-2", "example.org-1", "example.org-2"]
    assert {(r["product"], r["category"]) for r in records} == {("HaveIBeenRansom", "ransomware")}
    assert {r["domain"] for r in records if r["id"].startswith("example.org")} == {"example.org"}
    calls = requests_mock.request_history
    assert len(calls) == 4
    assert all(c.headers["Authorization"] == "Bearer hibr-key" and c.qs["dataset"] == ["ransomware"] for c in calls)


def test_hibr_breaches_use_the_breach_dataset(requests_mock):
    requests_mock.get(f"{HIBR}/example.com/1", json=_hibr_page(["b1"], 1, False))
    output = _read("hibr_breaches", {"domains": ["example.com"], "hibr_api_key": "hibr-key"})

    assert [(r["id"], r["category"]) for r in _records(output)] == [("b1", "breach")]
    assert requests_mock.request_history[0].qs["dataset"] == ["breach"]


def test_breach_house_sections_become_streams(requests_mock):
    requests_mock.get(BREACH_HOUSE, json=_breach_house(ransomware=["r1", "r2"], breaches=["b1"], leads=["l1"], stealers=["s1"]))
    config = {"domains": ["example.com"], "breach_house_api_key": "bh-key", "breach_house_limit": 50}
    expected = {
        "breach_house_ransomware": (["r1", "r2"], "ransomware"),
        "breach_house_breaches": (["b1"], "breach"),
        "breach_house_leads": (["l1"], "lead"),
        "breach_house_stealers": (["s1"], "stealer"),
    }
    for stream, (ids, category) in expected.items():
        records = _records(_read(stream, config))
        assert [r["id"] for r in records] == ids, stream
        assert {(r["product"], r["category"], r["domain"]) for r in records} == {("Breach House", category, "example.com")}, stream

    call = requests_mock.request_history[0]
    assert call.headers["Authorization"] == "Bearer bh-key"
    assert call.qs == {"q": ["example.com"], "limit": ["50"]}


def _streams(config):
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=config, catalog=None, state=None)
    return [s.name for s in discover(source, config).catalog.catalog.streams]


def test_a_product_without_a_key_is_left_out(requests_mock):
    hibr = ["hibr_ransomware", "hibr_breaches"]
    breach_house = ["breach_house_ransomware", "breach_house_breaches", "breach_house_leads", "breach_house_stealers"]
    assert _streams(BOTH) == hibr + breach_house
    assert _streams({"domains": ["example.com"], "hibr_api_key": "hibr-key"}) == hibr
    assert _streams({"domains": ["example.com"], "breach_house_api_key": "bh-key"}) == breach_house
    assert not requests_mock.request_history


def _check(config):
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=config, catalog=None, state=None)
    return source.check(logging.getLogger("test"), config)


def test_check_calls_only_the_products_with_a_key(requests_mock):
    requests_mock.get(BREACH_HOUSE, json=_breach_house(ransomware=["r1"]))
    status = _check({"domains": ["example.com"], "breach_house_api_key": "bh-key"})

    assert status.status.value == "SUCCEEDED"
    assert {c.url.split("?")[0] for c in requests_mock.request_history} == {BREACH_HOUSE}


def test_check_fails_on_a_bad_key_or_without_keys(requests_mock):
    requests_mock.get(f"{HIBR}/example.com/1", status_code=401, json={"error": "Unauthorized"})
    assert _check({"domains": ["example.com"], "hibr_api_key": "wrong"}).status.value == "FAILED"
    assert _check({"domains": ["example.com"]}).status.value == "FAILED"


def test_bad_key_fails_the_sync_as_config_error(requests_mock):
    requests_mock.get(f"{HIBR}/example.com/1", status_code=401, json={"error": "Unauthorized"})
    requests_mock.get(BREACH_HOUSE, status_code=403, json={"error": "Forbidden"})
    for stream in ["hibr_ransomware", "breach_house_breaches"]:
        output = _read(stream, BOTH | {"domains": ["example.com"]}, expecting_exception=True)
        assert not _records(output), stream
        assert output.errors and output.errors[-1].trace.error.failure_type.value == "config_error", stream


def test_hibr_daily_quota_fails_without_retrying(requests_mock):
    requests_mock.get(f"{HIBR}/example.com/1", status_code=429, json={"error": "Daily limit exceeded Upgrade your plan"})
    output = _read("hibr_ransomware", {"domains": ["example.com"], "hibr_api_key": "hibr-key"}, expecting_exception=True)

    assert not _records(output) and output.errors
    assert len(requests_mock.request_history) == 1


def test_hibr_success_false_fails(requests_mock):
    requests_mock.get(f"{HIBR}/example.com/1", json={"success": False, "message": "error"})
    output = _read("hibr_ransomware", {"domains": ["example.com"], "hibr_api_key": "hibr-key"}, expecting_exception=True)

    assert not _records(output) and output.errors
