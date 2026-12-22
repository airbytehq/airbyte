#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

from datetime import datetime, timedelta, timezone
from email.utils import format_datetime
from urllib.parse import parse_qs, urlparse

import pytest
import requests
from source_commcare.source import CommcareStream, Form, RateLimitBackoffStrategy, SourceCommcare

from airbyte_cdk.models import (
    AirbyteMessage,
    AirbyteRecordMessage,
    AirbyteStateBlob,
    AirbyteStateMessage,
    AirbyteStateType,
    AirbyteStreamState,
    StreamDescriptor,
    SyncMode,
    Type,
)
from airbyte_cdk.sources import AbstractSource
from airbyte_cdk.sources.streams.http.requests_native_auth import TokenAuthenticator
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.state_builder import StateBuilder


BASE_URL = "https://www.commcarehq.org/a/space/api/v0.5/"
CONFIG = {
    "api_key": "k",
    "app_id": "app1",
    "project_space": "space",
    "start_date": "2022-01-01T00:00:00Z",
}
FORM_RECORD = {"id": "f1", "indexed_on": "2022-02-01T00:00:00.123456", "form": {"q1": "a"}}
CASE_RECORD = {"id": "c1", "indexed_on": "2022-02-02T00:00:00.654321", "xform_ids": ["f1"]}


@pytest.fixture(autouse=True)
def clear_form_ids():
    CommcareStream.forms.clear()
    yield
    CommcareStream.forms.clear()


def _form_args():
    return {
        "app_id": CONFIG["app_id"],
        "start_date": CONFIG["start_date"],
        "project_space": CONFIG["project_space"],
        "name": "Survey",
        "xmlns": "http://x/abcde",
        "schema": SourceCommcare().base_schema(),
        "authenticator": TokenAuthenticator(CONFIG["api_key"], auth_method="ApiKey"),
    }


def _mock_api(requests_mock):
    requests_mock.get(
        f"{BASE_URL}application/app1/",
        json={
            "modules": [
                {
                    "forms": [
                        {"xmlns": "http://x/abcde", "name": {"en": "Survey"}},
                    ]
                }
            ]
        },
    )
    requests_mock.get(f"{BASE_URL}form", json={"meta": {"next": None}, "objects": [FORM_RECORD]})
    requests_mock.get(f"{BASE_URL}case", json={"meta": {"next": None}, "objects": [CASE_RECORD]})


def _read_incremental(requests_mock, state=None):
    _mock_api(requests_mock)
    catalog = CatalogBuilder().with_stream("Survey", SyncMode.incremental).with_stream("zzz_case", SyncMode.incremental).build()
    output = read(SourceCommcare(), CONFIG, catalog, state)
    output.raise_if_errors()
    return output


def test_generate_streams_constructs_form_and_case():
    appdata = [
        {
            "modules": [
                {
                    "forms": [
                        {"xmlns": "http://x/abcde", "name": {"en": "Survey"}},
                        {"xmlns": "http://x/12345", "name": {}},
                    ]
                }
            ]
        }
    ]
    args = {"authenticator": TokenAuthenticator(CONFIG["api_key"], auth_method="ApiKey")}

    streams = SourceCommcare().generate_streams(args, CONFIG, appdata)

    assert [stream.name for stream in streams] == ["Survey", "Unnamed_12345", "zzz_case"]


def test_state_setter_ignores_empty_state():
    stream = Form(**_form_args())

    stream.state = {}

    assert stream.state == {"indexed_on": datetime(2022, 1, 1)}

    stream.state = {"indexed_on": "2022-01-15T00:00:00.500000"}

    assert stream.state == {"indexed_on": datetime(2022, 1, 15, 0, 0, 0, 500000)}


def test_incremental_read_without_state(requests_mock):
    output = _read_incremental(requests_mock)

    records = {message.record.stream: message.record.data for message in output.records}
    assert records == {
        "Survey": {
            "q1": "a",
            "streamname": "Survey",
            "xmlns": "http://x/abcde",
            "id": "f1",
            "indexed_on": "2022-02-01T00:00:00.123456Z",
        },
        "zzz_case": {
            "id": "c1",
            "indexed_on": "2022-02-02T00:00:00.654321Z",
            "streamname": "case",
            "xform_ids": "f1",
        },
    }

    state = {message.state.stream.stream_descriptor.name: message.state.stream.stream_state for message in output.state_messages}
    assert state == {
        "Survey": AirbyteStateBlob({"indexed_on": "2022-02-01T00:00:00.123456"}),
        "zzz_case": AirbyteStateBlob({"indexed_on": "2022-02-02T00:00:00.654321"}),
    }

    form_request = next(request for request in requests_mock.request_history if urlparse(request.url).path.endswith("/form"))
    assert parse_qs(urlparse(form_request.url).query) == {
        "format": ["json"],
        "app_id": ["app1"],
        "indexed_on_start": ["2022-01-01T00:00:00.000000"],
        "order_by": ["indexed_on"],
        "limit": ["1000"],
        "xmlns": ["http://x/abcde"],
    }


@pytest.mark.parametrize("path", ["application/app1/", "form", "case"])
@pytest.mark.parametrize(
    "error, expected_wait",
    [
        pytest.param({"status_code": 429, "headers": {"Retry-After": "42.5"}}, 43.5, id="rate_limit_with_wait_time"),
        pytest.param({"status_code": 429}, 61, id="rate_limit_without_wait_time"),
        pytest.param({"status_code": 429, "headers": {"Retry-After": "0"}}, 1, id="rate_limit_with_zero_wait"),
        pytest.param({"status_code": 503}, 1, id="server_error_keeps_default_wait"),
        pytest.param({"exc": requests.exceptions.ConnectionError}, 1, id="connection_error_keeps_default_wait"),
    ],
)
def test_retry_waits_for_the_rate_limit_window(requests_mock, mocker, path, error, expected_wait):
    sleep = mocker.patch("time.sleep")
    _mock_api(requests_mock)
    success = requests.get(f"{BASE_URL}{path}").json()
    requests_mock.get(f"{BASE_URL}{path}", [error, {"json": success}])
    catalog = CatalogBuilder().with_stream("Survey", SyncMode.incremental).with_stream("zzz_case", SyncMode.incremental).build()

    output = read(SourceCommcare(), CONFIG, catalog)

    output.raise_if_errors()
    assert [message.record.data["id"] for message in output.records] == ["f1", "c1"]
    assert [call.args[0] for call in sleep.call_args_list if call.args[0]] == [expected_wait]


@pytest.mark.parametrize(
    "retry_after, expected_wait",
    [
        pytest.param("1.5", 1.5, id="seconds"),
        pytest.param(lambda: format_datetime(datetime.now(timezone.utc) + timedelta(seconds=30), usegmt=True), 30, id="http_date"),
        pytest.param(
            lambda: format_datetime(datetime.now(timezone.utc) - timedelta(seconds=30), usegmt=True), 0, id="http_date_in_the_past"
        ),
        pytest.param("Thu, 17 Dec 2026 17:52:57", 60, id="date_without_time_zone_uses_default_wait"),
        pytest.param("soon", 60, id="unknown_format_uses_default_wait"),
    ],
)
def test_rate_limit_wait_reads_both_retry_after_formats(retry_after, expected_wait):
    response = requests.Response()
    response.status_code = 429
    response.headers["Retry-After"] = retry_after() if callable(retry_after) else retry_after

    assert RateLimitBackoffStrategy().backoff_time(response, attempt_count=1) == pytest.approx(expected_wait, abs=2)


def test_incremental_read_with_state(requests_mock):
    state = StateBuilder().with_stream_state("Survey", {"indexed_on": "2022-01-15T00:00:00.500000"}).build()

    output = _read_incremental(requests_mock, state)

    form_request = next(request for request in requests_mock.request_history if urlparse(request.url).path.endswith("/form"))
    assert parse_qs(urlparse(form_request.url).query)["indexed_on_start"] == ["2022-01-15T00:00:00.500000"]

    form_state = next(
        message.state.stream.stream_state for message in output.state_messages if message.state.stream.stream_descriptor.name == "Survey"
    )
    assert form_state == AirbyteStateBlob({"indexed_on": "2022-02-01T00:00:00.123456"})


def test_renamed_form_fails_sync_before_case_stream(requests_mock):
    _mock_api(requests_mock)
    catalog = CatalogBuilder().with_stream("Old Survey", SyncMode.incremental).with_stream("zzz_case", SyncMode.incremental).build()

    output = read(SourceCommcare(), CONFIG, catalog, expecting_exception=True)

    assert "Old Survey" in output.errors[0].trace.error.internal_message
    assert "Refresh the schema" in output.errors[0].trace.error.internal_message
    assert output.records == []
    assert output.state_messages == []
    assert not [request for request in requests_mock.request_history if urlparse(request.url).path.endswith("/case")]


def _state_message(stream_name):
    stream_state = AirbyteStreamState(stream_descriptor=StreamDescriptor(name=stream_name), stream_state=AirbyteStateBlob({}))
    return AirbyteMessage(type=Type.STATE, state=AirbyteStateMessage(type=AirbyteStateType.STREAM, stream=stream_state))


def _record_message(stream_name):
    return AirbyteMessage(type=Type.RECORD, record=AirbyteRecordMessage(stream=stream_name, data={}, emitted_at=0))


def _read_order(mocker, cdk_messages, catalog_streams):
    mocker.patch.object(AbstractSource, "read", return_value=iter(cdk_messages))
    builder = CatalogBuilder()
    for stream_name in catalog_streams:
        builder = builder.with_stream(stream_name, SyncMode.incremental)
    messages = SourceCommcare().read(None, CONFIG, builder.build(), None)
    return [
        (message.type, message.state.stream.stream_descriptor.name if message.state and message.state.stream else None)
        for message in messages
    ]


def test_read_keeps_form_states_back_until_case_state(mocker):
    cdk_messages = [
        _state_message("Alpha"),
        _record_message("Beta"),
        _state_message("Beta"),
        _record_message("zzz_case"),
        _state_message("zzz_case"),
        _state_message("Late"),
        _record_message("Late"),
    ]

    assert _read_order(mocker, cdk_messages, ["Alpha", "Beta", "zzz_case"]) == [
        (Type.RECORD, None),
        (Type.RECORD, None),
        (Type.STATE, "Alpha"),
        (Type.STATE, "Beta"),
        (Type.STATE, "zzz_case"),
        (Type.STATE, "Late"),
        (Type.RECORD, None),
    ]


def test_read_emits_form_states_when_case_emits_no_state(mocker):
    cdk_messages = [_state_message("Alpha"), _record_message("zzz_case")]

    assert _read_order(mocker, cdk_messages, ["Alpha", "zzz_case"]) == [(Type.RECORD, None), (Type.STATE, "Alpha")]


def test_read_does_not_keep_states_back_without_case_stream(mocker):
    cdk_messages = [_state_message("Alpha"), _record_message("Alpha")]

    assert _read_order(mocker, cdk_messages, ["Alpha"]) == [(Type.STATE, "Alpha"), (Type.RECORD, None)]


def test_read_does_not_keep_back_state_that_is_not_a_stream_state(mocker):
    global_state = AirbyteMessage(type=Type.STATE, state=AirbyteStateMessage(type=AirbyteStateType.GLOBAL))
    cdk_messages = [global_state, _record_message("Alpha")]

    assert _read_order(mocker, cdk_messages, ["Alpha", "zzz_case"]) == [(Type.STATE, None), (Type.RECORD, None)]


def _mock_two_form_app(requests_mock, beta_fails):
    alpha_forms = [
        {"id": "fA1", "indexed_on": "2022-02-01T00:00:00.100000", "form": {"q1": "a"}},
        {"id": "fA2", "indexed_on": "2022-02-03T00:00:00.100000", "form": {"q1": "b"}},
    ]
    beta_forms = [{"id": "fB1", "indexed_on": "2022-02-02T00:00:00.100000", "form": {"q1": "c"}}]
    cases = [
        {"id": "c1", "indexed_on": "2022-02-01T00:00:00.200000", "xform_ids": ["fA1"]},
        {"id": "c2", "indexed_on": "2022-02-02T00:00:00.200000", "xform_ids": ["fB1"]},
    ]

    def form_callback(request, context):
        query = parse_qs(urlparse(request.url).query)
        if query["xmlns"] == ["http://x/beta"]:
            if beta_fails:
                context.status_code = 400
                return {"error": "bad request"}
            forms = beta_forms
        else:
            forms = alpha_forms
        return {"meta": {"next": None}, "objects": [form for form in forms if form["indexed_on"] >= query["indexed_on_start"][0]]}

    requests_mock.get(
        f"{BASE_URL}application/app1/",
        json={
            "modules": [
                {"forms": [{"xmlns": "http://x/alpha", "name": {"en": "Alpha"}}, {"xmlns": "http://x/beta", "name": {"en": "Beta"}}]}
            ]
        },
    )
    requests_mock.get(f"{BASE_URL}form", json=form_callback)
    requests_mock.get(f"{BASE_URL}case", json={"meta": {"next": None}, "objects": cases})


def test_retry_after_failed_form_stream_keeps_cases_of_finished_form_stream(requests_mock):
    catalog = (
        CatalogBuilder()
        .with_stream("Alpha", SyncMode.incremental)
        .with_stream("Beta", SyncMode.incremental)
        .with_stream("zzz_case", SyncMode.incremental)
        .build()
    )

    _mock_two_form_app(requests_mock, beta_fails=True)
    failed_attempt = read(SourceCommcare(), CONFIG, catalog, expecting_exception=True)

    assert [message.record.data["id"] for message in failed_attempt.records] == ["fA1", "fA2"]
    assert failed_attempt.state_messages == []
    assert not [request for request in requests_mock.request_history if urlparse(request.url).path.endswith("/case")]

    CommcareStream.forms.clear()
    _mock_two_form_app(requests_mock, beta_fails=False)
    saved_state = [message.state for message in failed_attempt.state_messages]
    retry = read(SourceCommcare(), CONFIG, catalog, saved_state)
    retry.raise_if_errors()

    assert [message.record.data["id"] for message in retry.records if message.record.stream == "zzz_case"] == ["c1", "c2"]
    assert [message.state.stream.stream_descriptor.name for message in retry.state_messages] == ["Alpha", "Beta", "zzz_case"]
