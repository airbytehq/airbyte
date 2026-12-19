# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Exercise both public input shapes through the declarative CDK without network traffic."""

from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import pytest
import yaml

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder, ConfiguredAirbyteStreamBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


manifest_path = Path(__file__).parents[1] / "manifest.yaml"
if not manifest_path.exists():
    manifest_path = Path("/airbyte/integration_code/source_declarative_manifest/manifest.yaml")
MANIFEST = yaml.safe_load(manifest_path.read_text())
ROOT = "https://tools.tensorust.com/research-feeds/"


def _read(source_input, names=("research_items", "sample_status"), expect_error=False):
    config = {"source": source_input}
    builder = CatalogBuilder()
    for name in names:
        builder = builder.with_stream(ConfiguredAirbyteStreamBuilder().with_name(name).with_sync_mode(SyncMode.full_refresh))
    catalog = builder.build()
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=config, catalog=catalog, state=None)
    return read(source, config, catalog, expecting_exception=expect_error)


@pytest.mark.parametrize(
    "product, fields, item",
    [
        ("linkedin-jobs", {"keywords": "C++ & data", "location": "New York"}, {"id": "linkedin:123456", "salary": None}),
        ("instagram-posts", {"target": "example"}, {"id": "instagram:AbcDe", "likes": None, "comments": 0}),
    ],
)
def test_snapshots(requests_mock, product, fields, item, tmp_path, monkeypatch):
    monkeypatch.setenv("REQUEST_CACHE_PATH", str(tmp_path))
    observed = "2026-12-01T10:00:00.000Z"
    status = {
        "product": product,
        "observed_at": observed,
        "id": f"{product}:{observed}",
        "item_count": 1,
        "cap_reached": True,
        "warnings": [],
        "review_url": "https://tools.tensorust.com/" + product,
        "upgrade_url": "https://tools.tensorust.com/" + product + "#intent=expand",
    }
    row = {**item, "product": product, "observed_at": observed, "sample_id": status["id"]}
    requests_mock.get(ROOT + product, json={"items": [row], "sample_status": status})
    result = _read({"product": product, **fields})
    assert not result.errors
    assert len(result.records) == 2
    records = {message.record.stream: message.record.data for message in result.records}
    # The CDK omits null properties in protocol messages. Do not turn them into zeroes.
    assert records["sample_status"] == status
    for key, value in row.items():
        assert records["research_items"].get(key) == value
    assert "upgrade_url" not in records["research_items"]
    for request in requests_mock.request_history:
        assert request.method == "GET"
        assert "Authorization" not in request.headers
        assert parse_qs(urlsplit(request.url).query) == {
            **{key: [value] for key, value in fields.items()},
            "format": ["json"],
            "channel": ["airbyte"],
        }


def test_rollover_between_stream_reads_preserves_source_ids(requests_mock, tmp_path, monkeypatch):
    monkeypatch.setenv("REQUEST_CACHE_PATH", str(tmp_path))
    snapshots = [
        {"json": {"items": [{"id": "instagram:A", "sample_id": key}], "sample_status": {"id": key}}}
        for key in ("earlier", "later")
    ]
    requests_mock.get(ROOT + "instagram-posts", snapshots)
    result = _read({"product": "instagram-posts", "target": "rollover"})
    assert not result.errors
    records = {message.record.stream: message.record.data for message in result.records}
    assert requests_mock.call_count == 2
    assert {records["research_items"]["sample_id"], records["sample_status"]["id"]} == {"earlier", "later"}


def test_empty_sample_keeps_status(requests_mock):
    status = {"id": "empty", "item_count": 0, "cap_reached": False, "warnings": ["No matches"], "upgrade_url": None}
    requests_mock.get(ROOT + "linkedin-jobs", json={"items": [], "sample_status": status})
    output = _read({"product": "linkedin-jobs", "keywords": "example", "location": "London"})
    assert not output.errors
    assert [r.record.stream for r in output.records] == ["sample_status"]
    for key, value in status.items():
        assert output.records[0].record.data.get(key) == value


@pytest.mark.parametrize("http_status, failure", [(400, "config_error"), (429, "transient_error"), (503, "transient_error")])
def test_failed_lookups_do_not_become_empty_snapshots(requests_mock, http_status, failure):
    requests_mock.get(ROOT + "instagram-posts", status_code=http_status, json={"error": "Unavailable"})
    output = _read({"product": "instagram-posts", "target": f"example{http_status}"}, ("research_items",), True)
    assert not output.records
    assert requests_mock.call_count == 1
    assert failure in [error.trace.error.failure_type.value for error in output.errors]
