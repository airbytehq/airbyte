# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import pytest

from airbyte_cdk.test.mock_http import HttpMocker, HttpResponse

from .helpers import discovered_primary_keys, mock_reservations, read_stream, request, response


RESERVATION_CHILDREN = [
    ("fees", "fees"),
    ("tags", "tags"),
    ("booking_fees", "bookingFees"),
]


# Track's 404 for a reservation that does not exist. `fees` and `tags` are skipped on the `detail` text, and `booking-fees`, whose body
# includes a `code`, on that code.
NOT_FOUND_DETAILS = {
    "fees": "Reservation was not found.",
    "tags": "Reservation was not found.",
    "booking_fees": "Reservation does not exist.",
}
NOT_FOUND_BODIES = {
    "fees": '{"status": 404, "title": "Not Found", "detail": "Reservation was not found."}',
    "tags": '{"status": 404, "title": "Not Found", "detail": "Reservation was not found."}',
    "booking_fees": '{"status": 404, "title": "Not Found", "detail": "Reservation does not exist.", "code": "RESERVATION_NOT_FOUND"}',
}


@pytest.mark.parametrize("suffix,key", RESERVATION_CHILDREN)
@pytest.mark.parametrize("scenario", ["paginated", "empty", "invalid_page", "not_found"])
def test_reservation_children(suffix: str, key: str, scenario: str) -> None:
    with HttpMocker() as http_mocker:
        mock_reservations(
            http_mocker, [{"id": 10, "updatedAt": "2024-01-01T00:00:00+0000"}, {"id": 20, "updatedAt": "2024-01-01T00:00:00+0000"}]
        )
        for reservation_id in (10, 20):
            path = f"pms/reservations/{reservation_id}/{suffix.replace('_', '-')}"
            if scenario == "paginated":
                http_mocker.get(request(path), response(key, [{"id": i, "_links": {"self": {"href": "ignored"}}} for i in range(1, 101)]))
                http_mocker.get(request(path, 2), response(key, [{"id": 101}], page=2))
            elif scenario == "empty":
                http_mocker.get(request(path), response(key, []))
            elif scenario == "not_found":
                http_mocker.get(request(path), HttpResponse(NOT_FOUND_BODIES[suffix], status_code=404))
            else:
                http_mocker.get(request(path), response(key, [{"id": i} for i in range(1, 101)]))
                http_mocker.get(request(path, 2), HttpResponse('{"status": 409, "detail": "Invalid page provided"}', status_code=409))

        output = read_stream(f"reservations_{suffix}")

        last_child = {"paginated": 101, "empty": 0, "invalid_page": 100, "not_found": 0}[scenario]
        assert {(r.record.data["reservation_id"], r.record.data["id"]) for r in output.records} == {
            (parent, child) for parent in (10, 20) for child in range(1, last_child + 1)
        }
        assert len(output.records) == 2 * last_child
        assert all("_links" not in r.record.data for r in output.records)
        for reservation_id in (10, 20):
            path = f"pms/reservations/{reservation_id}/{suffix.replace('_', '-')}"
            http_mocker.assert_number_of_calls(request(path), 1)
            if scenario not in ("empty", "not_found"):
                http_mocker.assert_number_of_calls(request(path, 2), 1)
            if scenario == "not_found":
                assert f"Skipped HTTP 404 from https://example.trackhs.com/api/{path}: {NOT_FOUND_DETAILS[suffix]}" in [
                    log.log.message for log in output.logs
                ]
        assert not output.errors


@pytest.mark.parametrize("suffix", [suffix for suffix, _ in RESERVATION_CHILDREN])
def test_reservation_children_404_without_problem_body_fails(suffix: str) -> None:
    """The 404 skip matches Track's problem+json body (`"status": 404`), so an empty-body 404, such as one from a proxy, still fails."""
    with HttpMocker() as http_mocker:
        mock_reservations(http_mocker, [{"id": 10}])
        http_mocker.get(request(f"pms/reservations/10/{suffix.replace('_', '-')}"), HttpResponse("", status_code=404))

        output = read_stream(f"reservations_{suffix}")

        assert output.errors


@pytest.mark.parametrize(
    "body",
    [
        '{"status": 404, "title": "Not Found", "detail": "Page not found."}',
        '{"status": 404, "title": "Not Found", "detail": "Reservation does not exist."}',
        '{"status": 404, "title": "Not Found", "detail": "Reservation does not exist.", "code": "SOMETHING_ELSE"}',
    ],
    ids=["route_not_found", "no_code", "other_code"],
)
def test_booking_fees_404_without_reservation_not_found_code_fails(body: str) -> None:
    """Track's removed-route 404 (`Page not found.`) has no `code`, so the sync fails instead of silently reading no fees."""
    with HttpMocker() as http_mocker:
        mock_reservations(http_mocker, [{"id": 10}])
        http_mocker.get(request("pms/reservations/10/booking-fees"), HttpResponse(body, status_code=404))

        output = read_stream("reservations_booking_fees")

        assert output.errors
        assert not output.records


@pytest.mark.parametrize("suffix", ["fees", "tags"])
@pytest.mark.parametrize(
    "body",
    [
        '{"status": 404, "title": "Not Found", "detail": "Page not found."}',
        '{"status": 404, "title": "Not Found", "detail": "Entity was not found"}',
        '{"status": 404, "title": "Not Found", "detail": "Not Found"}',
    ],
    ids=["route_not_found", "entity_not_found", "other_detail"],
)
def test_fees_and_tags_404_other_than_reservation_not_found_fails(suffix: str, body: str) -> None:
    """Only `Reservation was not found.` is skipped, so a removed route (`Page not found.`) fails the sync instead of reading nothing."""
    with HttpMocker() as http_mocker:
        mock_reservations(http_mocker, [{"id": 10}])
        http_mocker.get(request(f"pms/reservations/10/{suffix}"), HttpResponse(body, status_code=404))

        output = read_stream(f"reservations_{suffix}")

        assert output.errors
        assert not output.records


def test_booking_fees_skips_reservation_not_found_and_reads_the_rest() -> None:
    with HttpMocker() as http_mocker:
        mock_reservations(http_mocker, [{"id": 10}, {"id": 20}])
        http_mocker.get(
            request("pms/reservations/10/booking-fees"),
            HttpResponse(
                '{"status": 404, "title": "Not Found", "detail": "Reservation does not exist.", "code": "RESERVATION_NOT_FOUND"}',
                status_code=404,
            ),
        )
        http_mocker.get(request("pms/reservations/20/booking-fees"), response("bookingFees", [{"id": 1}]))

        output = read_stream("reservations_booking_fees")

        assert [(r.record.data["reservation_id"], r.record.data["id"]) for r in output.records] == [(20, 1)]
        assert "Skipped HTTP 404 from https://example.trackhs.com/api/pms/reservations/10/booking-fees: Reservation does not exist." in [
            log.log.message for log in output.logs
        ]
        assert not output.errors


def test_reservation_children_primary_key() -> None:
    primary_keys = discovered_primary_keys()
    for suffix, _ in RESERVATION_CHILDREN:
        assert primary_keys[f"reservations_{suffix}"] == [["reservation_id"], ["id"]]
