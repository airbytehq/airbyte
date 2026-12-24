# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from urllib.parse import parse_qsl, urlencode, urlsplit

import freezegun
import pytest
import requests_mock

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


API = "https://api.productboard.com/v2"
CONFIG = {"access_token": "test-token", "start_date": "2024-01-01T00:00:00Z"}
ENTITY_TYPES = {
    "products": "product",
    "features": "feature",
    "subfeatures": "subfeature",
    "components": "component",
    "companies": "company",
    "users": "user",
    "release-groups": "releaseGroup",
    "releases": "release",
    "objectives": "objective",
}


def _read(manifest_path, stream_name, path, first_page_query, next_link_has_filters=False):
    """Read a stream of two pages. The API rejects a query that is not one of the two expected ones."""
    first_page_query = sorted(first_page_query)
    next_page_query = sorted([*first_page_query, ("pageCursor", "page-2")])
    # The Productboard docs show a `links.next` that has only `pageCursor`. The connector sends the filters again.
    next_url = f"{API}{path}?" + urlencode(next_page_query if next_link_has_filters else [("pageCursor", "page-2")])
    pages = {
        tuple(first_page_query): {"data": [{"id": "1", "updatedAt": "2024-01-10T10:00:00Z"}], "links": {"next": next_url}},
        tuple(next_page_query): {"data": [{"id": "2", "updatedAt": "2024-01-11T10:00:00Z"}], "links": {"next": None}},
    }
    queries = []

    def respond(request, context):
        assert request.headers["Authorization"] == "Bearer test-token"
        query = tuple(sorted(parse_qsl(urlsplit(request.url).query)))
        queries.append(query)
        if query not in pages:
            context.status_code = 400
            return {"errors": [{"code": "request.invalid"}]}
        return pages[query]

    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
    with freezegun.freeze_time("2024-01-20T00:00:00Z"), requests_mock.Mocker() as mocker:
        mocker.get(f"{API}{path}", json=respond)
        source = YamlDeclarativeSource(path_to_yaml=manifest_path, catalog=catalog, config=CONFIG, state=None)
        output = read(source, CONFIG, catalog)

    assert queries == list(pages)
    assert not output.errors
    return [message.record.data["id"] for message in output.records]


@pytest.mark.parametrize("stream_name, entity_type", ENTITY_TYPES.items())
def test_entity_stream_reads_every_page_of_its_type(manifest_path, stream_name, entity_type):
    query = [("fields[]", "all"), ("type[]", entity_type)]
    assert _read(manifest_path, stream_name, "/entities", query) == ["1", "2"]


@pytest.mark.parametrize("next_link_has_filters", [False, True])
def test_notes_reads_every_page(manifest_path, next_link_has_filters):
    query = [("fields[]", "all"), ("updatedFrom", "2024-01-01T00:00:00Z"), ("updatedTo", "2024-01-20T00:00:00Z")]
    assert _read(manifest_path, "notes", "/notes", query, next_link_has_filters) == ["1", "2"]


@pytest.mark.parametrize("stream_name", ENTITY_TYPES)
def test_source_metadata_is_in_the_schema(streams, stream_name):
    # `companies` had `sourceOrigin` and `sourceRecordId` before API v2.
    metadata = streams[stream_name].get_json_schema()["properties"]["metadata"]
    assert set(metadata["properties"]["source"]["properties"]) == {"system", "recordId", "url"}
