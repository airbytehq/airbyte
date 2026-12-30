#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import logging

import pytest
from source_google_directory.source import SourceGoogleDirectory

from airbyte_cdk.models import (
    AirbyteStream,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    Status,
    SyncMode,
    Type,
)


CONFIG = {"credentials": {"credentials_json": "{}", "email": "admin@example.com"}}
PAGES = {
    ("users", None): {"users": [{"id": "u1"}], "nextPageToken": "next"},
    ("users", "next"): {"users": [{"id": "u2"}]},
    ("groups", None): {"groups": [{"id": "g1", "email": "group@example.com"}]},
    ("members", None): {"members": [{"id": "m1"}]},
}


@pytest.fixture
def api_get(mocker):
    def get(name, params=None):
        return PAGES[(name, (params or {}).get("pageToken"))]

    return mocker.patch("source_google_directory.api.API.get", side_effect=get)


def _catalog(*names):
    return ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(name=name, json_schema={}, supported_sync_modes=[SyncMode.full_refresh]),
                sync_mode=SyncMode.full_refresh,
                destination_sync_mode=DestinationSyncMode.overwrite,
            )
            for name in names
        ]
    )


def test_discover_returns_full_refresh_streams_with_id_primary_key():
    catalog = SourceGoogleDirectory().discover(logging.getLogger("test"), CONFIG)

    assert [stream.name for stream in catalog.streams] == ["users", "groups", "group_members"]
    for stream in catalog.streams:
        assert stream.supported_sync_modes == [SyncMode.full_refresh]
        assert stream.source_defined_primary_key == [["id"]]
        assert stream.json_schema["properties"]


def test_check_succeeds_when_users_request_succeeds(api_get):
    status = SourceGoogleDirectory().check(logging.getLogger("test"), CONFIG)

    assert status.status == Status.SUCCEEDED
    api_get.assert_called_once_with(name="users", params={"customer": "my_customer"})


def test_read_emits_records_of_each_configured_stream(api_get):
    messages = list(SourceGoogleDirectory().read(logging.getLogger("test"), CONFIG, _catalog("users", "group_members")))

    assert all(message.type == Type.RECORD for message in messages)
    assert [(message.record.stream, message.record.data) for message in messages] == [
        ("users", {"id": "u1"}),
        ("users", {"id": "u2"}),
        ("group_members", {"id": "m1", "group_email": "group@example.com", "group_id": "g1"}),
    ]


def test_read_fails_for_unknown_stream(api_get):
    with pytest.raises(ValueError, match="Client does not know how to read stream `unknown`"):
        list(SourceGoogleDirectory().read(logging.getLogger("test"), CONFIG, _catalog("unknown")))
