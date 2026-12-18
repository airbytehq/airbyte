# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Unit tests for the contact-group streams on `source-front`.

Front deprecated the `contact_groups` endpoints on 2025-09-01 in favour of the
drop-in `contact_lists` endpoints. These tests verify that the `contact_groups`,
`teammates_contact_groups` and `teams_contact_groups` streams request the
`contact_lists` paths and emit the records from the `_results` envelope.
"""

import pytest
import requests_mock
from conftest import get_source

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


_CONFIG = {"api_key": "test-token", "start_date": "2024-01-01T00:00:00Z", "page_limit": "50"}
_BASE_URL = "https://api2.frontapp.com"


def _read_stream(stream_name: str):
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
    return read(get_source(_CONFIG), _CONFIG, catalog)


def _contact_list(list_id: str) -> dict:
    return {
        "_links": {"self": f"{_BASE_URL}/contact_lists/{list_id}"},
        "id": list_id,
        "name": f"List {list_id}",
        "is_private": False,
    }


def _page(items: list, next_url: str | None = None) -> dict:
    page = {"_results": items}
    if next_url:
        page["_pagination"] = {"next": next_url}
    return page


@pytest.mark.parametrize(
    "stream_name,parent_path,parent_id,expected_path",
    [
        pytest.param("contact_groups", None, None, "/contact_lists", id="contact_groups"),
        pytest.param("teammates_contact_groups", "/teammates", "tea_1", "/teammates/tea_1/contact_lists", id="teammates_contact_groups"),
        pytest.param("teams_contact_groups", "/teams", "tim_1", "/teams/tim_1/contact_lists", id="teams_contact_groups"),
    ],
)
def test_contact_group_streams_read_from_contact_lists_endpoints(stream_name, parent_path, parent_id, expected_path):
    contact_lists_url = f"{_BASE_URL}{expected_path}"
    next_page_url = f"{contact_lists_url}?page_token=2"
    with requests_mock.Mocker() as mocker:
        if parent_path:
            mocker.get(f"{_BASE_URL}{parent_path}", json=_page([{"id": parent_id}]))
        mocker.get(
            contact_lists_url,
            [
                {"json": _page([_contact_list("grp_1")], next_url=next_page_url)},
                {"json": _page([_contact_list("grp_2")])},
            ],
        )
        output = _read_stream(stream_name)

        requested_urls = [request.url for request in mocker.request_history]

    assert output.errors == []
    assert [url for url in requested_urls if url.startswith(contact_lists_url)] == [contact_lists_url, next_page_url]
    assert not any("contact_groups" in url for url in requested_urls)
    assert [record.record.data["id"] for record in output.records] == ["grp_1", "grp_2"]
