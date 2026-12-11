# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import logging
from urllib.parse import parse_qs, urlsplit

import pytest
import requests
import yaml
from conftest import _YAML_FILE_PATH

from airbyte_cdk.models import ConfiguredAirbyteCatalog, ConfiguredAirbyteStream, DestinationSyncMode, SyncMode, TraceType, Type
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource, TestLimits


CONFIG = {"api_key": "test-api-key", "start_date": "2026-01-01T00:00:00Z"}
LOGGER = logging.getLogger(__name__)


@pytest.fixture(scope="module")
def manifest():
    return yaml.safe_load(_YAML_FILE_PATH.read_text())


@pytest.fixture(scope="module")
def streams(manifest, tmp_path_factory):
    with pytest.MonkeyPatch.context() as patch:
        patch.chdir(tmp_path_factory.mktemp("rootly-discovery"))
        source = ConcurrentDeclarativeSource(source_config=manifest, config=CONFIG)
        return {stream.name: stream for stream in source.discover(LOGGER, CONFIG).streams}


@pytest.fixture
def read_stream(monkeypatch, manifest, streams, tmp_path):
    monkeypatch.chdir(tmp_path)

    def read(name, handler, *, sync_mode=SyncMode.full_refresh, config=None):
        def send(adapter, request, **kwargs):
            url = urlsplit(request.url)
            assert request.method == "GET"
            assert url.hostname == "api.rootly.com"
            assert request.headers["Authorization"] == "Bearer test-api-key"
            response = requests.Response()
            response.request = request
            response.url = request.url
            response.status_code = 200
            response.headers["Content-Type"] = "application/json"
            response._content = json.dumps(handler(url.path, parse_qs(url.query))).encode()
            return response

        source_config = {**CONFIG, **(config or {})}
        catalog = ConfiguredAirbyteCatalog(
            streams=[
                ConfiguredAirbyteStream(
                    stream=streams[name],
                    sync_mode=sync_mode,
                    destination_sync_mode=DestinationSyncMode.append,
                    cursor_field=streams[name].default_cursor_field,
                )
            ]
        )
        monkeypatch.setattr(requests.adapters.HTTPAdapter, "send", send)
        source = ConcurrentDeclarativeSource(source_config=manifest, config=source_config, catalog=catalog, limits=TestLimits())
        messages = list(source.read(LOGGER, source_config, catalog, state=[]))
        assert not [message.trace for message in messages if message.type == Type.TRACE and message.trace.type == TraceType.ERROR]
        return [message.record.data for message in messages if message.type == Type.RECORD]

    return read


def test_discovery_exposes_new_streams(streams):
    assert len(streams) == 114
    assert streams["alerts"].supported_sync_modes == [SyncMode.full_refresh, SyncMode.incremental]
    assert streams["alerts"].default_cursor_field == ["updated_at"]
    assert streams["alert_events"].supported_sync_modes == [SyncMode.full_refresh]
    assert streams["incidents_alerts"].source_defined_primary_key == [["incident_id"], ["id"]]
    assert streams["incidents_form_field_selections"].json_schema["properties"]["attributes"]["properties"]["form_field_id"]


def test_alerts_filters_updated_at_and_exports_the_cursor(read_stream):
    timestamps = ["2026-02-01T01:02:03Z", "2026-02-01T01:02:03.123456Z"]

    def handler(path, query):
        assert path == "/v1/alerts"
        assert query["page[number]"] == ["1"]
        assert query["filter[updated_at][gte]"][0].startswith("2026-01-01T00:00:00")
        assert "filter[updated_at][lte]" in query
        return {"data": [{"id": str(i), "attributes": {"updated_at": ts}} for i, ts in enumerate(timestamps)]}

    records = read_stream("alerts", handler, sync_mode=SyncMode.incremental)
    assert [record["updated_at"] for record in records] == timestamps


def test_alert_event_pagination_follows_the_next_cursor_after_a_short_page(read_stream):
    cursors = []

    def handler(path, query):
        assert path == "/v1/alert_events"
        assert query["sort"] == ["created_at"]
        assert query["page[size]"] == ["50"]
        cursor = query.get("page[after]", [None])[0]
        cursors.append(cursor)
        if cursor is None:
            return {"data": [{"id": "event1"}], "meta": {"next_cursor": "next+/="}}
        assert cursor == "next+/="
        return {"data": [{"id": "event2"}], "meta": {"next_cursor": None}}

    assert [record["id"] for record in read_stream("alert_events", handler)] == ["event1", "event2"]
    assert cursors == [None, "next+/="]


def test_incident_alerts_keep_both_rows_when_an_alert_links_to_two_incidents(read_stream):
    def handler(path, query):
        if path == "/v1/incidents":
            return {
                "data": [
                    {"id": incident_id, "attributes": {"updated_at": "2026-02-01T00:00:00.000000Z"}}
                    for incident_id in ("incident1", "incident2")
                ]
            }
        assert path in {"/v1/incidents/incident1/alerts", "/v1/incidents/incident2/alerts"}
        return {"data": [{"id": "shared-alert", "attributes": {}}]}

    records = read_stream("incidents_alerts", handler)
    assert {(record["incident_id"], record["id"]) for record in records} == {("incident1", "shared-alert"), ("incident2", "shared-alert")}


@pytest.mark.parametrize(
    ("stream", "protected"),
    [
        ("alert_sources", ("secret", "webhook_endpoint", "email", "sourceable_attributes")),
        ("heartbeats", ("secret", "ping_url", "email_address")),
    ],
)
def test_ingestion_credentials_are_removed_from_the_record(read_stream, stream, protected):
    def handler(path, query):
        assert path == f"/v1/{stream}"
        return {"data": [{"id": "example", "attributes": {"name": "Example", **dict.fromkeys(protected, "sensitive")}}]}

    assert read_stream(stream, handler) == [{"id": "example", "attributes": {"name": "Example"}}]


@pytest.mark.parametrize(("stream", "start_param", "end_param"), [("shifts", "from", "to"), ("oncalls", "since", "until")])
def test_schedule_streams_support_a_bounded_window(read_stream, stream, start_param, end_param):
    start = "2026-02-01T00:00:00Z"
    end = "2026-02-28T00:00:00Z"

    def handler(path, query):
        assert path == f"/v1/{stream}"
        assert query[start_param] == [start]
        assert query[end_param] == [end]
        return {"data": [{"id": "schedule-record", "attributes": {}}]}

    assert read_stream(stream, handler, config={"schedule_from": start, "schedule_to": end})[0]["id"] == "schedule-record"


def test_organization_action_items_get_all_numbered_pages(read_stream):
    pages = []

    def handler(path, query):
        assert path == "/v1/action_items"
        page = int(query["page[number]"][0])
        pages.append(page)
        assert query["page[size]"] == ["50"]
        if page == 1:
            return {"data": [{"id": str(i)} for i in range(50)]}
        assert page == 2
        return {"data": [{"id": "50"}]}

    assert len(read_stream("action_items", handler)) == 51
    assert pages == [1, 2]
