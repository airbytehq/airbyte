# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import pytest

from airbyte_cdk.test.entrypoint_wrapper import discover
from airbyte_cdk.test.mock_http import HttpMocker, HttpResponse

from .helpers import CONFIG, _source, discovered_primary_keys, read_stream, request, response


FOLIO_IDS = (10, 20)


def mock_folios(http_mocker: HttpMocker) -> None:
    http_mocker.get(request("pms/folios"), response("folios", [{"id": folio_id, "reservationId": folio_id - 5} for folio_id in FOLIO_IDS]))


@pytest.mark.parametrize("scenario", ["paginated", "empty", "invalid_page"])
def test_folios_events(scenario: str) -> None:
    """The stream reads every event of every folio, with no `type` filter, so notes and logs come from one pull."""
    with HttpMocker() as http_mocker:
        mock_folios(http_mocker)
        for folio_id in FOLIO_IDS:
            path = f"pms/folios/{folio_id}/events"
            if scenario == "paginated":
                events = [
                    {
                        "id": i,
                        "type": "note" if i == 1 else "base.create",
                        "params": {"email": "guest@example.com"},
                        "_links": {"self": {"href": "ignored"}},
                    }
                    for i in range(1, 101)
                ]
                http_mocker.get(request(path), response("events", events))
                http_mocker.get(request(path, 2), response("events", [{"id": 101, "type": "comm.guest-message"}], page=2))
            elif scenario == "empty":
                http_mocker.get(request(path), response("events", []))
            else:
                http_mocker.get(request(path), response("events", [{"id": i} for i in range(1, 101)]))
                http_mocker.get(request(path, 2), HttpResponse('{"status": 409, "detail": "Invalid page provided"}', status_code=409))

        output = read_stream("folios_events")

        last_event = {"paginated": 101, "empty": 0, "invalid_page": 100}[scenario]
        assert {(r.record.data["folio_id"], r.record.data["id"]) for r in output.records} == {
            (folio_id, event_id) for folio_id in FOLIO_IDS for event_id in range(1, last_event + 1)
        }
        assert all("_links" not in r.record.data for r in output.records)
        if scenario == "paginated":
            assert {r.record.data["type"] for r in output.records} == {"note", "base.create", "comm.guest-message"}
            assert all(r.record.data.get("params") == {"email": "guest@example.com"} for r in output.records if r.record.data["id"] <= 100)
        for folio_id in FOLIO_IDS:
            path = f"pms/folios/{folio_id}/events"
            http_mocker.assert_number_of_calls(request(path), 1)
            if scenario != "empty":
                http_mocker.assert_number_of_calls(request(path, 2), 1)
        assert not output.errors


def test_folios_events_does_not_skip_404() -> None:
    """Folio ids come from the `folios` stream, so a 404 is a real failure and is not skipped."""
    with HttpMocker() as http_mocker:
        mock_folios(http_mocker)
        for folio_id in FOLIO_IDS:
            http_mocker.get(
                request(f"pms/folios/{folio_id}/events"), HttpResponse('{"status": 404, "detail": "Folio was not found"}', status_code=404)
            )

        assert read_stream("folios_events").errors


def test_folios_events_primary_key() -> None:
    assert discovered_primary_keys()["folios_events"] == [["folio_id"], ["id"]]


def test_folios_logs_keeps_params() -> None:
    with HttpMocker() as http_mocker:
        mock_folios(http_mocker)
        for folio_id in FOLIO_IDS:
            http_mocker.get(
                request(f"pms/folios/{folio_id}/logs"), response("logs", [{"id": 1, "message": "m", "params": {"id": 5}, "_links": {}}])
            )

        output = read_stream("folios_logs")

        assert [r.record.data["params"] for r in output.records] == [{"id": 5}, {"id": 5}]
        assert not output.errors


def test_folios_logs_declares_params() -> None:
    streams = discover(_source(), CONFIG).catalog.catalog.streams
    assert "params" in next(s for s in streams if s.name == "folios_logs").json_schema["properties"]
