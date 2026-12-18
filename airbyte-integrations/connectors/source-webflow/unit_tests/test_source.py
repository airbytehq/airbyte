#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import logging

import pytest
from source_webflow.source import SourceWebflow

from airbyte_cdk.models import SyncMode, Type
from airbyte_cdk.test.catalog_builder import CatalogBuilder


CONFIG = {"site_id": "s1", "api_key": "test-token"}
COLLECTIONS_URL = "https://api.webflow.com/v2/sites/s1/collections"
COLLECTIONS = {
    "collections": [
        {"id": "c1", "displayName": "Blog Posts", "singularName": "Blog Post", "slug": "post"},
        {"id": "c2", "displayName": "Authors", "singularName": "Author", "slug": "author"},
    ]
}


@pytest.mark.parametrize(
    "config",
    [
        pytest.param(CONFIG, id="new_config"),
        pytest.param({**CONFIG, "accept_version": "1.0.0"}, id="config_saved_before_1_0_0"),
    ],
)
def test_check_connection_reads_collections_from_v2(requests_mock, config):
    requests_mock.get(COLLECTIONS_URL, json=COLLECTIONS)

    assert SourceWebflow().check_connection(logging.getLogger("airbyte"), config) == (True, None)

    request = requests_mock.last_request
    assert request.headers["Authorization"] == "Bearer test-token"
    assert "accept-version" not in request.headers


@pytest.mark.parametrize("status_code", [401, 403, 404])
def test_check_connection_fails_when_webflow_rejects_the_request(requests_mock, status_code):
    requests_mock.get(COLLECTIONS_URL, status_code=status_code, json={"message": "rejected"})

    is_connected, error = SourceWebflow().check_connection(logging.getLogger("airbyte"), CONFIG)

    assert is_connected is False
    assert error


def test_check_connection_fails_without_api_key():
    is_connected, error = SourceWebflow().check_connection(logging.getLogger("airbyte"), {"site_id": "s1"})

    assert is_connected is False
    assert "api_key" in str(error)


def test_streams_creates_one_stream_per_collection(requests_mock):
    requests_mock.get(COLLECTIONS_URL, json=COLLECTIONS)

    streams = list(SourceWebflow().streams(CONFIG))

    assert [(stream.name, stream.path(), stream.primary_key) for stream in streams] == [
        ("Blog Posts", "collections/c1/items", "id"),
        ("Authors", "collections/c2/items", "id"),
    ]


def test_read_requests_the_collection_schema_once(requests_mock):
    requests_mock.get(COLLECTIONS_URL, json=COLLECTIONS)
    schema = requests_mock.get("https://api.webflow.com/v2/collections/c1", json={"fields": [{"slug": "name", "type": "PlainText"}]})
    items = [{"id": str(number), "fieldData": {"name": f"Item {number}"}} for number in range(3)]
    requests_mock.get(
        "https://api.webflow.com/v2/collections/c1/items",
        json={"items": items, "pagination": {"limit": 100, "offset": 0, "total": 3}},
    )
    catalog = CatalogBuilder().with_stream("Blog Posts", SyncMode.full_refresh).build()

    messages = list(SourceWebflow().read(logging.getLogger("airbyte"), CONFIG, catalog))

    assert [message.record.data for message in messages if message.type == Type.RECORD] == items
    assert schema.call_count == 1
