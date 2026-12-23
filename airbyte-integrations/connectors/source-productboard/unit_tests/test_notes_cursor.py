# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import freezegun
import requests_mock

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.state_builder import StateBuilder


NOTES_URL = "https://api.productboard.com/v2/notes"

# A note inside a window, one in the second on which two windows meet, one with a fraction of that second,
# a month (March) without notes, and a newest note with a fraction of a second.
NOTES = [
    "2024-01-10T10:00:00Z",
    "2024-02-01T00:00:00Z",
    "2024-02-01T00:00:00.500000Z",
    "2024-02-29T10:00:00Z",
    "2024-04-15T10:00:00Z",
    "2024-05-02T10:00:00.500000Z",
]


def _sync(manifest_path, now, notes, state=None):
    """Read `notes` from an API whose `updatedFrom` and `updatedTo` bounds are inclusive, as Productboard documents."""
    windows = []

    def respond(request, _context):
        assert request.qs["fields[]"] == ["all"]
        start, end = request.qs["updatedfrom"][0].upper(), request.qs["updatedto"][0].upper()
        windows.append((start, end))
        # Timestamps compare as text once the trailing "Z" is gone: a fraction then sorts after its own second.
        matching = [updated_at for updated_at in notes if start[:-1] <= updated_at[:-1] <= end[:-1]]
        return {"data": [{"id": updated_at, "updatedAt": updated_at} for updated_at in matching], "links": {"next": None}}

    config = {"access_token": "test-token", "start_date": "2024-01-01T00:00:00Z"}
    catalog = CatalogBuilder().with_stream("notes", SyncMode.incremental).build()
    initial_state = StateBuilder().with_stream_state("notes", state).build() if state else None
    with freezegun.freeze_time(now), requests_mock.Mocker() as mocker:
        mocker.get(NOTES_URL, json=respond)
        source = YamlDeclarativeSource(path_to_yaml=manifest_path, catalog=catalog, config=config, state=initial_state)
        output = read(source, config, catalog, initial_state)

    assert not output.errors
    records = sorted(message.record.data["id"] for message in output.records)
    return sorted(windows), records, dict(output.most_recent_state.stream_state.__dict__)


def test_second_sync_starts_from_the_newest_note(manifest_path):
    windows, records, state = _sync(manifest_path, "2024-05-10T12:00:00Z", NOTES)

    assert state == {"updatedAt": "2024-05-02T10:00:00Z"}
    assert windows == [
        ("2024-01-01T00:00:00Z", "2024-02-01T00:00:00Z"),
        ("2024-02-01T00:00:00Z", "2024-03-01T00:00:00Z"),
        ("2024-03-01T00:00:00Z", "2024-04-01T00:00:00Z"),
        ("2024-04-01T00:00:00Z", "2024-05-01T00:00:00Z"),
        ("2024-05-01T00:00:00Z", "2024-05-10T12:00:00Z"),
    ]
    # Two windows share the second 2024-02-01T00:00:00, so its note arrives twice. No note is lost.
    assert records == sorted([*NOTES, "2024-02-01T00:00:00Z"])

    new_note = "2024-05-15T10:00:00Z"
    windows, records, state = _sync(manifest_path, "2024-05-20T12:00:00Z", [*NOTES, new_note], state)

    assert state == {"updatedAt": new_note}
    assert windows == [("2024-05-02T10:00:00Z", "2024-05-20T12:00:00Z")]
    assert records == ["2024-05-02T10:00:00.500000Z", new_note]


def test_date_only_state_of_older_versions_is_read(manifest_path):
    windows, records, state = _sync(manifest_path, "2024-05-10T12:00:00Z", NOTES, {"updatedAt": "2024-04-15"})

    assert state == {"updatedAt": "2024-05-02T10:00:00Z"}
    assert windows == [("2024-04-15T00:00:00Z", "2024-05-10T12:00:00Z")]
    assert records == ["2024-04-15T10:00:00Z", "2024-05-02T10:00:00.500000Z"]
