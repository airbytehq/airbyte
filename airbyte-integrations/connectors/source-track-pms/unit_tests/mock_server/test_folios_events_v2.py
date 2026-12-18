# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import pytest

from airbyte_cdk.test.mock_http import HttpMocker, HttpResponse

from .helpers import discovered_primary_keys, read_stream, request, response


FOLIO_IDS = (10, 20)
NO_THREAD = '{"status": 404, "title": "Not Found", "detail": "Thread does not exist."}'


def mock_folios(http_mocker: HttpMocker) -> None:
    http_mocker.get(request("pms/folios"), response("folios", [{"id": folio_id, "reservationId": folio_id - 5} for folio_id in FOLIO_IDS]))


@pytest.mark.parametrize("scenario", ["paginated", "empty", "invalid_page"])
def test_folios_events_v2(scenario: str) -> None:
    """The stream reads every v2 event of every folio, with `message` in place of `notes`, `params` kept and `_links` removed."""
    with HttpMocker() as http_mocker:
        mock_folios(http_mocker)
        for folio_id in FOLIO_IDS:
            path = f"v2/pms/folios/{folio_id}/events"
            if scenario == "paginated":
                events = [
                    {
                        "id": i,
                        "type": "note" if i == 1 else "base.create",
                        "message": "hello",
                        "params": {"email": "guest@example.com"},
                        "_links": {"self": {"href": "ignored"}},
                    }
                    for i in range(1, 101)
                ]
                http_mocker.get(request(path), response("events", events))
                http_mocker.get(request(path, 2), response("events", [{"id": 101, "type": "comm.guest-message", "params": []}], page=2))
            elif scenario == "empty":
                http_mocker.get(request(path), response("events", []))
            else:
                http_mocker.get(request(path), response("events", [{"id": i} for i in range(1, 101)]))
                http_mocker.get(request(path, 2), HttpResponse('{"status": 409, "detail": "Invalid page provided"}', status_code=409))

        output = read_stream("folios_events_v2")

        last_event = {"paginated": 101, "empty": 0, "invalid_page": 100}[scenario]
        assert {(r.record.data["folio_id"], r.record.data["id"]) for r in output.records} == {
            (folio_id, event_id) for folio_id in FOLIO_IDS for event_id in range(1, last_event + 1)
        }
        assert all("_links" not in r.record.data for r in output.records)
        if scenario == "paginated":
            assert {r.record.data["type"] for r in output.records} == {"note", "base.create", "comm.guest-message"}
            assert all(r.record.data["message"] == "hello" for r in output.records if r.record.data["id"] <= 100)
            assert all(r.record.data.get("params") == {"email": "guest@example.com"} for r in output.records if r.record.data["id"] <= 100)
        assert not output.errors


def test_folios_events_v2_primary_key() -> None:
    assert discovered_primary_keys()["folios_events_v2"] == [["folio_id"], ["id"]]


def test_folios_events_v2_skips_folio_without_thread_and_reads_the_rest() -> None:
    """A folio with no events answers 404 `Thread does not exist.`; it is skipped with its URL logged and the others are read."""
    with HttpMocker() as http_mocker:
        mock_folios(http_mocker)
        http_mocker.get(request("v2/pms/folios/10/events"), HttpResponse(NO_THREAD, status_code=404))
        http_mocker.get(request("v2/pms/folios/20/events"), response("events", [{"id": 1, "message": "hello"}]))

        output = read_stream("folios_events_v2")

        assert [(r.record.data["folio_id"], r.record.data["id"]) for r in output.records] == [(20, 1)]
        assert "Skipped HTTP 404 from https://example.trackhs.com/api/v2/pms/folios/10/events: Thread does not exist." in [
            log.log.message for log in output.logs
        ]
        assert not output.errors


@pytest.mark.parametrize(
    "body",
    [
        '{"status": 404, "title": "Not Found", "detail": "Folio does not exist."}',
        '{"status": 404, "title": "Not Found", "detail": "Page not found."}',
        "",
    ],
    ids=["folio_missing", "route_not_found", "empty_body"],
)
def test_folios_events_v2_does_not_skip_other_404s(body: str) -> None:
    """Any 404 other than `Thread does not exist.` fails the sync, so a removed endpoint or a missing folio is not hidden."""
    with HttpMocker() as http_mocker:
        mock_folios(http_mocker)
        for folio_id in FOLIO_IDS:
            http_mocker.get(request(f"v2/pms/folios/{folio_id}/events"), HttpResponse(body, status_code=404))

        output = read_stream("folios_events_v2")

        assert output.errors
        assert not output.records
