# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import datetime
import json
import logging
from typing import Any
from unittest import TestCase, mock

import pytest
from jsonschema import validate

from airbyte_cdk.models import FailureType, Status, SyncMode
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from unit_tests.conftest import get_source, now_is, read_stream, saved_state, state_of, stream_errors
from unit_tests.mock_server.config import ConfigBuilder
from unit_tests.mock_server.request_builder import DatadogRequestBuilder
from unit_tests.mock_server.response_builder import UNEXPECTED_ERROR_BODIES, datadog_error


_STREAM = "metric_timeseries_jobs"
_JOBS = "sum:jobs.finished{env:prod} by {team}.as_count().rollup(sum, 3600)"
_CPU = "avg:system.cpu.user{env:prod} by {host}.rollup(avg, 3600)"
_NOW = datetime.datetime(2026, 1, 4, 9, 30, tzinfo=datetime.timezone.utc)
_TO_DATE = int(_NOW.replace(hour=0, minute=0).timestamp()) * 1000  # Datadog's `to_date` in the answer for 2026-01-03.


def _epoch(moment: str) -> int:
    return int(datetime.datetime.fromisoformat(moment).replace(tzinfo=datetime.timezone.utc).timestamp())


def _day(day: str, query: str = _JOBS) -> HttpRequest:
    start = _epoch(day)
    return (
        DatadogRequestBuilder.metric_timeseries_endpoint()
        .with_query_param("query", query)
        .with_query_param("from", start)
        .with_query_param("to", start + 86400)
        .build()
    )


def _series(tag: str, points: list[tuple[str, float | None]], metric: str = "jobs.finished") -> dict[str, Any]:
    return {
        "metric": metric,
        "display_name": metric,
        "expression": f"sum:{metric}{{env:prod,{tag}}}.as_count().rollup(sum, 3600)",
        "scope": f"env:prod,{tag}",
        "tag_set": [tag],
        "aggr": "sum",
        "interval": 3600,
        "unit": None,
        "query_index": 0,
        "pointlist": [[_epoch(moment) * 1000.0, value] for moment, value in points],
    }


def _answer(*series: dict[str, Any], **fields: Any) -> HttpResponse:
    body = {"status": "ok", "res_type": "time_series", "series": list(series), **fields}
    return HttpResponse(body=json.dumps(body), status_code=200)


def _config(*queries: tuple[str, str], start_date: str = "2026-01-02T00:00:00Z") -> dict[str, Any]:
    config = ConfigBuilder().with_start_date(start_date)
    for name, query in queries or [("jobs", _JOBS)]:
        config = config.with_metric_query(name, query)
    return config.build()


def _rows(output: Any) -> list[tuple[str, str, float]]:
    return sorted((r.record.data["scope"], r.record.data["timestamp"], r.record.data["value"]) for r in output.records)


class TestMetricTimeseriesStream(TestCase):
    @HttpMocker()
    def test_emits_one_record_for_each_point_of_each_series(self, http_mocker: HttpMocker) -> None:
        http_mocker.get(
            _day("2026-01-02"),
            _answer(
                _series("team:a", [("2026-01-02T00:00", 3.0), ("2026-01-02T23:00", 0.0)]), _series("team:b", [("2026-01-02T05:00", 1.5)])
            ),
        )
        http_mocker.get(_day("2026-01-03"), _answer())

        with now_is(_NOW):
            output = read_stream(_STREAM, config=_config())

        assert output.errors == []
        assert _rows(output) == [
            ("env:prod,team:a", "2026-01-02T00:00:00Z", 3.0),
            ("env:prod,team:a", "2026-01-02T23:00:00Z", 0.0),
            ("env:prod,team:b", "2026-01-02T05:00:00Z", 1.5),
        ]
        first = next(r.record.data for r in output.records if r.record.data["scope"] == "env:prod,team:b")
        assert first == {
            "query": _JOBS,
            "query_index": 0,
            "metric": "jobs.finished",
            "display_name": "jobs.finished",
            "expression": "sum:jobs.finished{env:prod,team:b}.as_count().rollup(sum, 3600)",
            "scope": "env:prod,team:b",
            "tag_set": ["team:b"],
            "aggr": "sum",
            "interval": 3600,
            "timestamp": "2026-01-02T05:00:00Z",
            "value": 1.5,
        }

    @HttpMocker()
    def test_values_stay_numbers(self, http_mocker: HttpMocker) -> None:
        points = [("2026-01-02T00:00", 7), ("2026-01-02T01:00", 1e-09), ("2026-01-02T02:00", 1e22), ("2026-01-02T03:00", -4.25)]
        http_mocker.get(_day("2026-01-02"), _answer(_series("team:a", points)))
        http_mocker.get(_day("2026-01-03"), _answer())

        with now_is(_NOW):
            output = read_stream(_STREAM, config=_config())

        values = [record.record.data["value"] for record in output.records]
        assert sorted(values) == sorted(value for _, value in points)
        assert all(isinstance(value, int | float) for value in values)

    @HttpMocker()
    def test_series_have_their_own_keys_and_fit_the_declared_schema(self, http_mocker: HttpMocker) -> None:
        config = _config(start_date="2026-01-03T00:00:00Z")
        unit = [{"family": "percentage", "id": 17, "name": "percent", "plural": "percent", "scale_factor": 1.0, "short_name": "%"}, None]
        series = {**_series("team:a", [("2026-01-03T04:00", 1.5), ("2026-01-03T05:00", 2.5)]), "unit": unit}
        http_mocker.get(_day("2026-01-03"), _answer(series, {**series, "query_index": 1}, {**series, "scope": "env:prod,team:b"}))

        with now_is(_NOW):
            records = [message.record.data for message in read_stream(_STREAM, config=config).records]

        catalog = get_source(config).discover(logging.getLogger("airbyte"), config)
        stream = next(stream for stream in catalog.streams if stream.name == _STREAM)
        keys = {tuple(record[field] for [field] in stream.source_defined_primary_key) for record in records}
        assert len(keys) == len(records) == 6
        assert unit[0].keys() <= stream.json_schema["properties"]["unit"]["items"]["properties"].keys()
        for record in records:
            assert record["unit"] == unit
            assert record.keys() <= stream.json_schema["properties"].keys()
            validate(record, stream.json_schema)

    @HttpMocker()
    def test_drops_empty_points_and_points_outside_the_day(self, http_mocker: HttpMocker) -> None:
        # A rollup bucket that starts outside the requested day is only partly covered by it.
        points = [("2026-01-01T23:00", 9.0), ("2026-01-02T00:00", 1.0), ("2026-01-02T01:00", None), ("2026-01-03T00:00", 9.0)]
        http_mocker.get(_day("2026-01-02"), _answer(_series("team:a", points)))
        http_mocker.get(_day("2026-01-03"), _answer(_series("team:a", [("2026-01-03T00:00", 2.0)])))

        with now_is(_NOW):
            output = read_stream(_STREAM, config=_config())

        assert _rows(output) == [
            ("env:prod,team:a", "2026-01-02T00:00:00Z", 1.0),
            ("env:prod,team:a", "2026-01-03T00:00:00Z", 2.0),
        ]

    @HttpMocker()
    def test_reads_whole_days_only(self, http_mocker: HttpMocker) -> None:
        # The start date is in the middle of January 1 and the sync runs on January 4: only January 2 and 3 are whole.
        days = [_day("2026-01-02"), _day("2026-01-03")]
        for request in days:
            http_mocker.get(request, _answer())

        with now_is(_NOW):
            output = read_stream(_STREAM, config=_config(start_date="2026-01-01T05:00:00Z"))

        assert output.errors == []
        for request in days:
            http_mocker.assert_number_of_calls(request, 1)

    @HttpMocker()
    def test_future_end_date_does_not_read_today(self, http_mocker: HttpMocker) -> None:
        yesterday = _day("2026-01-03")
        http_mocker.get(yesterday, _answer(_series("team:a", [("2026-01-03T04:00", 1.0)])))
        config = {**_config(start_date="2026-01-03T00:00:00Z"), "end_date": "2026-01-05T00:00:00Z"}

        with now_is(_NOW):
            output = read_stream(_STREAM, config=config)

        assert output.errors == []
        assert _rows(output) == [("env:prod,team:a", "2026-01-03T04:00:00Z", 1.0)]
        http_mocker.assert_number_of_calls(yesterday, 1)

    @HttpMocker()
    def test_a_sync_in_the_last_second_of_a_day_does_not_read_that_day(self, http_mocker: HttpMocker) -> None:
        # The second that the cursor adds to the end reaches midnight here, and `max_datetime` takes it back.
        yesterday = _day("2026-01-03")
        http_mocker.get(yesterday, _answer())

        with now_is(datetime.datetime(2026, 1, 4, 23, 59, 59, tzinfo=datetime.timezone.utc)):
            output = read_stream(_STREAM, config=_config(start_date="2026-01-03T00:00:00Z"))

        assert output.errors == []
        http_mocker.assert_number_of_calls(yesterday, 1)

    @HttpMocker()
    def test_end_date_reads_through_the_last_whole_day(self, http_mocker: HttpMocker) -> None:
        # January 2 is the last whole UTC day that each of these end dates covers.
        end_dates = ("2026-01-02T23:59:59Z", "2026-01-03T00:00:00Z", "2026-01-03T12:00:00Z")
        last_day = _day("2026-01-02")
        http_mocker.get(last_day, _answer(_series("team:a", [("2026-01-02T23:00", 1.0)])))

        for end_date in end_dates:
            with now_is(_NOW):
                output = read_stream(_STREAM, config={**_config(), "end_date": end_date})

            assert output.errors == []
            assert _rows(output) == [("env:prod,team:a", "2026-01-02T23:00:00Z", 1.0)]
        http_mocker.assert_number_of_calls(last_day, len(end_dates))

    @HttpMocker()
    def test_a_far_future_end_date_does_not_overflow(self, http_mocker: HttpMocker) -> None:
        yesterday = _day("2026-01-03")
        http_mocker.get(yesterday, _answer())
        config = {**_config(start_date="2026-01-03T00:00:00Z"), "end_date": "9999-12-31T23:59:59Z"}

        with now_is(_NOW):
            output = read_stream(_STREAM, config=config)

        assert output.errors == []
        http_mocker.assert_number_of_calls(yesterday, 1)

    @HttpMocker()
    def test_saves_the_newest_point(self, http_mocker: HttpMocker) -> None:
        http_mocker.get(_day("2026-01-02"), _answer(_series("team:a", [("2026-01-02T04:00", 1.0)])))
        http_mocker.get(_day("2026-01-03"), _answer(_series("team:a", [("2026-01-03T04:00", 2.0)])))

        with now_is(_NOW):
            output = read_stream(_STREAM, SyncMode.incremental, config=_config())

        assert saved_state(output) == {"timestamp": "2026-01-03T04:00:00Z"}

    @HttpMocker()
    def test_saves_the_newest_point_when_the_start_is_not_midnight(self, http_mocker: HttpMocker) -> None:
        # With no start date the stream starts 30 days before the sync, at 09:30 on December 5.
        without_start_date = ConfigBuilder().with_metric_query("jobs", _JOBS).build()
        for offset in range(28):
            http_mocker.get(_day(str(datetime.date(2025, 12, 6) + datetime.timedelta(days=offset))), _answer())
        http_mocker.get(_day("2026-01-03"), _answer(_series("team:a", [("2026-01-03T04:00", 2.0)])))

        for config in (without_start_date, _config(start_date="2026-01-01T05:00:00Z")):
            with now_is(_NOW):
                output = read_stream(_STREAM, SyncMode.incremental, config=config)

            assert output.errors == []
            assert saved_state(output) == {"timestamp": "2026-01-03T04:00:00Z"}

    @HttpMocker()
    def test_the_next_sync_reads_the_last_two_days_again(self, http_mocker: HttpMocker) -> None:
        days = [_day("2026-01-02"), _day("2026-01-03"), _day("2026-01-04")]
        for request in days:
            http_mocker.get(request, _answer())

        for saved in ("2026-01-03T00:00:00Z", "2026-01-03T23:00:00Z"):
            first = days if saved.endswith("T23:00:00Z") else [_day("2026-01-01"), *days]
            if first is not days:
                http_mocker.get(first[0], _answer())
            with now_is(_NOW + datetime.timedelta(days=1)):
                output = read_stream(
                    _STREAM,
                    SyncMode.incremental,
                    config=_config(start_date="2025-12-01T00:00:00Z"),
                    state=state_of(_STREAM, {"timestamp": saved}),
                )
            assert output.errors == []

        for request in days:
            http_mocker.assert_number_of_calls(request, 2)

    @HttpMocker()
    def test_each_query_is_a_stream_with_its_own_cursor(self, http_mocker: HttpMocker) -> None:
        # The other query was read up to January 3 before this one was added. This one still starts at the start date.
        config = _config(("jobs", _JOBS), ("cpu", _CPU), start_date="2026-01-01T00:00:00Z")
        days = [_day(day, _CPU) for day in ("2026-01-01", "2026-01-02", "2026-01-03")]
        http_mocker.get(days[0], _answer(_series("host:x", [("2026-01-01T04:00", 50.5)], "system.cpu.user")))
        http_mocker.get(days[1], _answer())
        http_mocker.get(days[2], _answer())

        with now_is(_NOW):
            output = read_stream(
                "metric_timeseries_cpu",
                SyncMode.incremental,
                config=config,
                state=state_of(_STREAM, {"timestamp": "2026-01-03T23:00:00Z"}),
            )

        assert output.errors == []
        assert _rows(output) == [("env:prod,host:x", "2026-01-01T04:00:00Z", 50.5)]
        assert output.records[0].record.data["query"] == _CPU

    @HttpMocker()
    def test_the_query_is_sent_and_stored_as_typed(self, http_mocker: HttpMocker) -> None:
        for query in ("avg:x{*} {{ 1 + 1 }}", "sum:app.stream_state.count{*}"):
            http_mocker.get(_day("2026-01-03", query), _answer(_series("team:a", [("2026-01-03T04:00", 1.0)])))

            with now_is(_NOW):
                output = read_stream(_STREAM, config=_config(("jobs", query), start_date="2026-01-03T00:00:00Z"))

            assert output.errors == []
            assert [record.record.data["query"] for record in output.records] == [query]

    @HttpMocker()
    def test_a_point_keeps_its_key_when_the_query_is_edited(self, http_mocker: HttpMocker) -> None:
        # A deduping sync then keeps one row for the point, and the length of a query cannot break a key column.
        keys = []
        for query in (_JOBS, f"default_zero({_JOBS})"):
            config = _config(("jobs", query), start_date="2026-01-03T00:00:00Z")
            http_mocker.get(_day("2026-01-03", query), _answer(_series("team:a", [("2026-01-03T04:00", 1.0)])))

            with now_is(_NOW):
                [record] = read_stream(_STREAM, config=config).records

            catalog = get_source(config).discover(logging.getLogger("airbyte"), config)
            stream = next(stream for stream in catalog.streams if stream.name == _STREAM)
            keys.append(tuple(record.record.data[field] for [field] in stream.source_defined_primary_key))
            assert record.record.data["query"] == query

        assert keys[0] == keys[1]

    def test_there_is_no_stream_without_queries(self) -> None:
        for config in (ConfigBuilder().build(), {**ConfigBuilder().build(), "metric_queries": []}):
            names = [stream.name for stream in get_source(config).streams(config)]
            assert not [name for name in names if name.startswith("metric_timeseries")]

    @HttpMocker()
    def test_a_rejected_query_names_the_field(self, http_mocker: HttpMocker) -> None:
        config = _config(start_date="2026-01-03T00:00:00Z")
        http_mocker.get(_day("2026-01-03"), datadog_error(400, ["Error parsing query: unable to parse"]))

        with now_is(_NOW):
            output = read_stream(_STREAM, config=config, expecting_error=True)

        assert [(error.failure_type, error.message) for error in stream_errors(output, _STREAM)] == [
            (
                FailureType.config_error,
                "Datadog rejected a metric query: Error parsing query: unable to parse. Check the Metric queries field.",
            )
        ]

    @HttpMocker()
    def test_an_invalid_query_in_a_200_answer_names_the_field(self, http_mocker: HttpMocker) -> None:
        http_mocker.get(_day("2026-01-03"), _answer(status="error", error="Invalid query input: unsupported mode for moving_rollup"))

        with now_is(_NOW):
            output = read_stream(_STREAM, config=_config(start_date="2026-01-03T00:00:00Z"), expecting_error=True)

        assert [(error.failure_type, error.message) for error in stream_errors(output, _STREAM)] == [
            (
                FailureType.config_error,
                "Datadog rejected a metric query: Invalid query input: unsupported mode for moving_rollup. Check the Metric queries field.",
            )
        ]

    @HttpMocker()
    def test_an_error_in_a_200_answer_fails_the_stream(self, http_mocker: HttpMocker) -> None:
        http_mocker.get(_day("2026-01-03"), _answer(status="error", error="query timed out"))

        with now_is(_NOW):
            output = read_stream(_STREAM, config=_config(start_date="2026-01-03T00:00:00Z"), expecting_error=True)

        assert [(error.failure_type, error.message) for error in stream_errors(output, _STREAM)] == [
            (FailureType.system_error, "Datadog could not run a metric query: query timed out")
        ]

    @HttpMocker()
    def test_retries_an_error_answer_that_also_has_a_status(self, http_mocker: HttpMocker) -> None:
        # Datadog sends 429s in this shape too. A 503 takes the same path without the wait of the API budget.
        request = _day("2026-01-03")
        error = {"status": "error", "code": 503, "errors": ["Service Unavailable"]}
        points = [("2026-01-03T04:00", 1.0)]
        http_mocker.get(request, [HttpResponse(json.dumps(error), 503), _answer(_series("team:a", points))])

        with now_is(_NOW), mock.patch("time.sleep"):
            output = read_stream(_STREAM, config=_config(start_date="2026-01-03T00:00:00Z"))

        assert output.errors == []
        assert _rows(output) == [("env:prod,team:a", "2026-01-03T04:00:00Z", 1.0)]
        http_mocker.assert_number_of_calls(request, 2)

    @HttpMocker()
    def test_an_error_in_a_200_answer_with_an_empty_errors_list_fails_the_stream(self, http_mocker: HttpMocker) -> None:
        # Skipping this answer would move the saved state past a day that was not read.
        http_mocker.get(_day("2026-01-03"), _answer(status="error", error="query timed out", errors=[]))

        with now_is(_NOW):
            output = read_stream(_STREAM, config=_config(start_date="2026-01-03T00:00:00Z"), expecting_error=True)

        assert [(error.failure_type, error.message) for error in stream_errors(output, _STREAM)] == [
            (FailureType.system_error, "Datadog could not run a metric query: query timed out")
        ]

    @HttpMocker()
    def test_a_rejected_key_keeps_its_message_when_the_answer_has_a_status(self, http_mocker: HttpMocker) -> None:
        error = {"status": "error", "code": 403, "errors": ["Forbidden"]}
        http_mocker.get(_day("2026-01-03"), HttpResponse(json.dumps(error), 403))

        with now_is(_NOW):
            output = read_stream(_STREAM, config=_config(start_date="2026-01-03T00:00:00Z"), expecting_error=True)

        assert [(error.failure_type, error.message) for error in stream_errors(output, _STREAM)] == [
            (
                FailureType.config_error,
                "Datadog rejected the API Key or the Application Key: Forbidden. "
                "Check that both keys are complete and valid and belong to the selected Site.",
            )
        ]

    @HttpMocker()
    def test_a_weekly_rollup_names_the_field(self, http_mocker: HttpMocker) -> None:
        # Datadog answers a weekly rollup on the Sunday the week starts, with one point that holds the week so far.
        query = "sum:jobs.finished{env:prod} by {team}.as_count().rollup(sum, weekly)"
        week = {**_series("team:a", [("2026-01-04T00:00", 7.0)]), "interval": 604800, "end": _epoch("2026-01-11") * 1000 - 1000}
        http_mocker.get(_day("2026-01-04", query), _answer(week, to_date=_epoch("2026-01-05") * 1000))

        with now_is(_NOW + datetime.timedelta(days=1)):
            output = read_stream(_STREAM, config=_config(("jobs", query), start_date="2026-01-04T00:00:00Z"), expecting_error=True)

        assert output.records == []
        [error] = stream_errors(output, _STREAM)
        assert error.failure_type == FailureType.config_error
        assert "does not fit into a UTC day" in error.message

    @HttpMocker()
    def test_a_series_that_does_not_end_before_to_date_names_the_field(self, http_mocker: HttpMocker) -> None:
        # The check of `end` is a second guard: it does not need a usable `interval`.
        late = {**_series("team:a", [("2026-01-03T23:00", 1.0)]), "interval": None, "end": _TO_DATE}
        http_mocker.get(_day("2026-01-03"), _answer(late, to_date=_TO_DATE))

        with now_is(_NOW):
            output = read_stream(_STREAM, config=_config(start_date="2026-01-03T00:00:00Z"), expecting_error=True)

        assert output.records == []
        [error] = stream_errors(output, _STREAM)
        assert error.failure_type == FailureType.config_error
        assert "does not fit into a UTC day" in error.message

    @HttpMocker()
    def test_a_rollup_that_ends_at_midnight_is_read(self, http_mocker: HttpMocker) -> None:
        # For a rollup in seconds that divides a day, Datadog reports `end` as one second before `to_date`.
        hour = {**_series("team:a", [("2026-01-03T23:00", 1.0)]), "end": _TO_DATE - 1000}
        http_mocker.get(_day("2026-01-03"), _answer(hour, to_date=_TO_DATE))

        with now_is(_NOW):
            output = read_stream(_STREAM, config=_config(start_date="2026-01-03T00:00:00Z"))

        assert _rows(output) == [("env:prod,team:a", "2026-01-03T23:00:00Z", 1.0)]

    @HttpMocker()
    def test_a_daily_rollup_with_a_time_zone_is_read(self, http_mocker: HttpMocker) -> None:
        # Datadog stamps the point of a day in Los Angeles at its midnight, 08:00 UTC. `interval` and `end` are those of a UTC day.
        query = "sum:jobs.finished{env:prod} by {team}.as_count().rollup(sum, daily, 'America/Los_Angeles')"
        day = {**_series("team:a", [("2026-01-03T08:00", 24.0)]), "interval": 86400, "end": _TO_DATE - 1000}
        http_mocker.get(_day("2026-01-03", query), _answer(day, to_date=_TO_DATE))

        with now_is(_NOW):
            output = read_stream(_STREAM, config=_config(("jobs", query), start_date="2026-01-03T00:00:00Z"))

        assert output.errors == []
        assert _rows(output) == [("env:prod,team:a", "2026-01-03T08:00:00Z", 24.0)]

    @HttpMocker()
    def test_a_missing_permission_is_named(self, http_mocker: HttpMocker) -> None:
        http_mocker.get(_day("2026-01-03"), datadog_error(403, ["Forbidden", "Failed permission authorization checks"]))

        with now_is(_NOW):
            output = read_stream(_STREAM, config=_config(start_date="2026-01-03T00:00:00Z"), expecting_error=True)

        assert "lacks the timeseries_query permission" in stream_errors(output, _STREAM)[0].message

    @HttpMocker()
    def test_the_connection_check_reads_dashboards_only_without_queries(self, http_mocker: HttpMocker) -> None:
        config = ConfigBuilder().build()
        dashboards = DatadogRequestBuilder.dashboards_endpoint().with_any_query_params().build()
        http_mocker.get(dashboards, HttpResponse("{}"))

        status = get_source(config).check(logging.getLogger("airbyte"), config)

        assert status.status == Status.SUCCEEDED
        http_mocker.assert_number_of_calls(dashboards, 1)

    @HttpMocker()
    def test_the_connection_check_reads_one_day_of_each_query(self, http_mocker: HttpMocker) -> None:
        config = _config(("jobs", _JOBS), ("cpu", _CPU))
        http_mocker.get(DatadogRequestBuilder.dashboards_endpoint().with_any_query_params().build(), HttpResponse("{}"))
        days = [_day("2025-12-06"), _day("2025-12-06", _CPU)]
        for request in days:
            http_mocker.get(request, _answer())

        with now_is(_NOW):
            status = get_source(config).check(logging.getLogger("airbyte"), config)

        assert status.status == Status.SUCCEEDED
        for request in days:
            http_mocker.assert_number_of_calls(request, 1)

    @HttpMocker()
    def test_the_connection_check_refuses_a_name_used_twice(self, http_mocker: HttpMocker) -> None:
        config = _config(("jobs", _JOBS), ("jobs", _CPU))

        status = get_source(config).check(logging.getLogger("airbyte"), config)

        assert status.status == Status.FAILED
        assert "duplicate name: metric_timeseries_jobs" in status.message

    @HttpMocker()
    def test_the_connection_check_reads_each_query_whatever_the_start_date(self, http_mocker: HttpMocker) -> None:
        # This start date leaves no whole day to sync yet, so the check reads a day of the last 30 instead.
        config = _config(("jobs", _JOBS), ("cpu", _CPU), start_date="2026-01-04T00:00:00Z")
        http_mocker.get(DatadogRequestBuilder.dashboards_endpoint().with_any_query_params().build(), HttpResponse("{}"))
        http_mocker.get(_day("2025-12-06"), _answer())
        http_mocker.get(_day("2025-12-06", _CPU), datadog_error(400, ["Error parsing query: unable to parse"]))

        with now_is(_NOW):
            status = get_source(config).check(logging.getLogger("airbyte"), config)

        assert status.status == Status.FAILED
        assert "metric_timeseries_cpu is not available: Datadog rejected a metric query" in status.message


@pytest.mark.parametrize("name", ["", "cpu usage", "cpu-usage", "{{ cpu }}"])
def test_a_name_with_other_characters_is_refused_before_any_request(name: str) -> None:
    with HttpMocker():  # It answers nothing, so a request would end in another error.
        output = read_stream(f"metric_timeseries_{name}", config=_config((name, _JOBS)), expecting_error=True)

    [error] = [message.trace.error for message in output.errors]
    assert error.failure_type == FailureType.config_error
    assert error.message.startswith(f"Config validation error: {name!r} does not match")


@pytest.mark.parametrize("entry", [{"query": _JOBS}, {"name": "jobs"}], ids=["no-name", "no-query"])
def test_an_entry_without_a_name_or_a_query_is_refused_before_any_request(entry: dict[str, str]) -> None:
    config = {**ConfigBuilder().build(), "metric_queries": [entry]}
    with HttpMocker():  # It answers nothing, so a request would end in another error.
        output = read_stream(_STREAM, config=config, expecting_error=True)

    [error] = [message.trace.error for message in output.errors]
    assert error.failure_type == FailureType.config_error
    assert error.message.startswith("Config validation error: ")
    assert error.message.endswith("is a required property")


@pytest.mark.parametrize("body", UNEXPECTED_ERROR_BODIES.values(), ids=UNEXPECTED_ERROR_BODIES.keys())
def test_rejected_query_message_survives_an_unexpected_body(body: str) -> None:
    with HttpMocker() as http_mocker, now_is(_NOW):
        http_mocker.get(_day("2026-01-03"), HttpResponse(body, 400))

        output = read_stream(_STREAM, config=_config(start_date="2026-01-03T00:00:00Z"), expecting_error=True)

    assert [error.message for error in stream_errors(output, _STREAM)] == [
        "Datadog rejected a metric query. Check the Metric queries field."
    ]


@pytest.mark.parametrize(("interval", "first", "end"), [(25200, 21600, -10801000), (7000, 4800, -2401000)], ids=["25200", "7000"])
def test_a_rollup_in_seconds_that_does_not_divide_a_day_names_the_field(interval: int, first: int, end: int) -> None:
    # Its buckets are not aligned to the day, and Datadog can report an `end` before `to_date` for it, so only `interval` shows it.
    query = f"sum:jobs.finished{{env:prod}} by {{team}}.as_count().rollup(sum, {interval})"
    midnight = datetime.datetime(2026, 1, 3)
    points = [((midnight + datetime.timedelta(seconds=offset)).isoformat(), 1.0) for offset in range(first, 86400, interval)]
    series = {**_series("team:a", points), "interval": interval, "end": _TO_DATE + end}
    with HttpMocker() as http_mocker, now_is(_NOW):
        http_mocker.get(_day("2026-01-03", query), _answer(series, to_date=_TO_DATE))

        output = read_stream(_STREAM, config=_config(("jobs", query), start_date="2026-01-03T00:00:00Z"), expecting_error=True)

    assert output.records == []
    [error] = stream_errors(output, _STREAM)
    assert error.failure_type == FailureType.config_error
    assert "does not fit into a UTC day" in error.message


@pytest.mark.parametrize(
    ("rollup", "to_date"),
    [
        pytest.param({"end": _TO_DATE - 1000}, _TO_DATE, id="no interval"),
        pytest.param({"interval": 0, "end": _TO_DATE - 1000}, _TO_DATE, id="interval 0"),
        pytest.param({"interval": None, "end": _TO_DATE - 1000}, _TO_DATE, id="interval null"),
        pytest.param({"interval": 3600, "end": None}, _TO_DATE, id="end null"),
        pytest.param({"interval": 3600, "end": _TO_DATE - 1000}, None, id="to_date null"),
    ],
)
def test_a_rollup_field_that_is_not_a_usable_number_does_not_fail_the_stream(rollup: dict[str, Any], to_date: int | None) -> None:
    series = _series("team:a", [("2026-01-03T23:00", 1.0)])
    del series["interval"]
    with HttpMocker() as http_mocker, now_is(_NOW):
        http_mocker.get(_day("2026-01-03"), _answer({**series, **rollup}, to_date=to_date))

        output = read_stream(_STREAM, config=_config(start_date="2026-01-03T00:00:00Z"))

    assert output.errors == []
    assert _rows(output) == [("env:prod,team:a", "2026-01-03T23:00:00Z", 1.0)]


def test_the_messages_that_point_to_the_field_use_its_title() -> None:
    title = get_source().spec(logging.getLogger("airbyte")).connectionSpecification["properties"]["metric_queries"]["title"]
    uneven = {**_series("team:a", [("2026-01-03T06:00", 1.0)]), "interval": 25200}
    answers = [datadog_error(400, ["Error parsing query: unable to parse"]), _answer(uneven)]

    for answer in answers:
        with HttpMocker() as http_mocker, now_is(_NOW):
            http_mocker.get(_day("2026-01-03"), answer)

            output = read_stream(_STREAM, config=_config(start_date="2026-01-03T00:00:00Z"), expecting_error=True)

        [error] = stream_errors(output, _STREAM)
        assert f"the {title} field" in error.message
