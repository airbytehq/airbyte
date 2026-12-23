# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import hashlib
import json
import re

from airbyte_cdk.test.entrypoint_wrapper import discover
from airbyte_cdk.test.mock_http import HttpMocker

from .helpers import CONFIG, _source, read_stream, request, response


def test_every_stream_declares_record_md5() -> None:
    streams = discover(_source(), CONFIG).catalog.catalog.streams
    assert len(streams) > 1
    assert [s.name for s in streams if s.json_schema["properties"].get("_airbyte_record_md5") != {"type": "string"}] == []


def test_record_md5_is_the_last_transformation_of_every_stream() -> None:
    """The hash must run after every other transformation, so it never covers `_links` or the raw values that the `*_pii_redacted` streams hash."""
    streams = _source().resolved_manifest["streams"]
    assert len(streams) > 1
    assert [
        s["name"] for s in streams if s.get("transformations", [{}])[-1].get("fields", [{}])[0].get("path") != ["_airbyte_record_md5"]
    ] == []


def test_record_md5_reflects_record_content_and_ignores_links() -> None:
    path = "pms/housekeeping/zones"
    links = {"_links": {"self": {"href": "ignored"}}}
    with HttpMocker() as http_mocker:
        http_mocker.get(
            request(path),
            response(
                "zones",
                [
                    {"id": 294832, "name": "Zone", **links},
                    {"id": 2, "name": "Zone", **links},
                    {"name": "Zone", "id": 294832, "_links": {"self": {"href": "changed"}}},
                ],
            ),
        )

        output = read_stream("housekeeping_zones")

        md5s = [r.record.data["_airbyte_record_md5"] for r in output.records]
        assert all(re.fullmatch(r"[0-9a-f]{32}", value) for value in md5s)
        # An all-digit hash: without `value_type: string` it is emitted as an integer.
        assert md5s[0] == hashlib.md5(json.dumps({"id": 294832, "name": "Zone"}, sort_keys=True).encode()).hexdigest()
        assert md5s[0] != md5s[1]
        # Same content with other `_links` and another key order.
        assert md5s[0] == md5s[2]


def test_quotes_drop_links_before_the_hash() -> None:
    with HttpMocker() as http_mocker:
        http_mocker.get(request("v2/pms/quotes"), response("quotes", [{"id": 1, "_links": {"self": {"href": "ignored"}}}]))

        output = read_stream("quotes")

        assert [r.record.data for r in output.records] == [
            {"id": 1, "_airbyte_record_md5": hashlib.md5(json.dumps({"id": 1}, sort_keys=True).encode()).hexdigest()}
        ]
