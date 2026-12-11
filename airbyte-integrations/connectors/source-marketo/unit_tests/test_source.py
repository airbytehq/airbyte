#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import logging
import os
import tracemalloc
from functools import partial
from unittest.mock import ANY, Mock, patch

import pendulum
import pytest
import requests
from source_marketo.source import (
    Activities,
    IncrementalMarketoStream,
    Leads,
    MarketoExportCreate,
    MarketoExportStatus,
    MarketoStream,
    SourceMarketo,
)

from airbyte_cdk.models import (
    AirbyteStateBlob,
    AirbyteStateMessage,
    AirbyteStateType,
    AirbyteStream,
    AirbyteStreamState,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    FailureType,
    StreamDescriptor,
    SyncMode,
    Type,
)
from airbyte_cdk.sources.streams.call_rate import MovingWindowCallRatePolicy
from airbyte_cdk.sources.streams.concurrent.abstract_stream import AbstractStream
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.utils import AirbyteTracedException

from .conftest import START_DATE, get_stream_by_name


logger = logging.getLogger("airbyte")


def test_spec_exposes_bounded_bulk_export_window():
    spec = SourceMarketo().spec(logger).connectionSpecification

    window_property = spec["properties"]["window_in_days"]

    assert window_property["type"] == "integer"
    assert window_property["default"] == 30
    assert window_property["minimum"] == 1
    assert window_property["maximum"] == 31


@pytest.mark.parametrize(
    "window_in_days",
    [
        pytest.param(0, id="below-minimum"),
        pytest.param(32, id="above-maximum"),
        pytest.param("7", id="not-integer"),
    ],
)
def test_window_in_days_rejects_invalid_values(config, window_in_days):
    config["window_in_days"] = window_in_days

    with pytest.raises(AirbyteTracedException) as exc_info:
        Leads(config)

    assert exc_info.value.message == 'Field "window_in_days" must be an integer from 1 to 31.'
    assert "Invalid window_in_days value" in exc_info.value.internal_message


def test_create_export_job(mocker, send_email_stream, caplog):
    mocker.patch("time.sleep")
    caplog.set_level(logging.WARNING)
    slices = list(send_email_stream.stream_slices(sync_mode=SyncMode.incremental))
    assert slices == [
        {"endAt": ANY, "id": "2c09ce6d", "startAt": ANY},
        {"endAt": ANY, "id": "cd465f55", "startAt": ANY},
        {"endAt": ANY, "id": "232aafb4", "startAt": ANY},
    ]
    assert "Failed to create export job! Status is failed!" in caplog.records[-1].message


def test_should_retry_quota_exceeded(config, requests_mock):
    create_job_url = "https://602-euo-598.mktorest.com/bulk/v1/leads/export/create.json?batchSize=300"
    response_json = {
        "requestId": "d2ca#18c0b9833bf",
        "success": False,
        "errors": [{"code": "1029", "message": "Export daily quota 500MB exceeded."}],
    }
    request = requests_mock.post(create_job_url, status_code=200, json=response_json)

    with pytest.raises(AirbyteTracedException) as e:
        list(MarketoExportCreate(config, stream_name="leads").read_records(sync_mode=SyncMode.full_refresh))

    assert e.value.message == "Daily limit for job extractions has been reached (resets daily at 12:00AM CST)."
    assert e.value.failure_type == FailureType.config_error
    assert request.call_count == 1


def test_export_create_retries_rate_limit_body_and_server_error(config, requests_mock, mocker):
    mocker.patch("time.sleep")
    create = requests_mock.post(
        "/bulk/v1/leads/export/create.json",
        [
            {"json": {"success": False, "errors": [{"code": "606", "message": "Max rate limit '100' exceeded with in '20' secs"}]}},
            {"status_code": 502, "text": "Bad Gateway"},
            {"json": {"result": [{"exportId": "lead-export-id", "status": "Created"}]}},
        ],
    )

    records = list(MarketoExportCreate(config, stream_name="leads").read_records(sync_mode=SyncMode.full_refresh))

    assert records == [{"exportId": "lead-export-id", "status": "Created"}]
    assert create.call_count == 3


def test_bulk_export_status_preserves_retry_backoff(config, requests_mock, mocker):
    sleep = mocker.patch("time.sleep")
    status = requests_mock.get("/bulk/v1/leads/export/lead-export-id/status.json", status_code=503)
    export = MarketoExportStatus(config, stream_name="leads", export_id="lead-export-id")

    with pytest.raises(AirbyteTracedException, match="503"):
        list(export.read_records(sync_mode=SyncMode.full_refresh))

    assert status.call_count == 6
    assert [call.args[0] for call in sleep.call_args_list if call.args[0] > 0] == [6, 11, 21, 41, 81]


@pytest.mark.parametrize(
    "activity, expected_schema",
    (
        (
            {
                "id": 1,
                "name": "daily_meeting",
                "description": "Connect to a daily meeting",
                "primaryAttribute": {"name": "Meeting ID", "dataType": "integer"},
                "attributes": [
                    {"name": "Priority", "dataType": "number"},
                    {"name": "Speakers", "dataType": "integer"},
                    {"name": "Phone number", "dataType": "phone"},
                    {"name": "Cost per person", "dataType": "currency"},
                    {"name": "Is mandatory", "dataType": "boolean"},
                    {"name": "Participants", "dataType": "array"},
                    {"name": "Date", "dataType": "date"},
                    {"name": "Time spent per person", "dataType": "double"},
                ],
            },
            {
                "$schema": "http://json-schema.org/draft-07/schema#",
                "additionalProperties": True,
                "properties": {
                    "activityDate": {"format": "date-time", "type": ["null", "string"]},
                    "activityTypeId": {"type": ["null", "integer"]},
                    "campaignId": {"type": ["null", "integer"]},
                    "costperperson": {"type": ["number", "null"]},
                    "date": {"format": "date", "type": ["string", "null"]},
                    "ismandatory": {"type": ["boolean", "null"]},
                    "leadId": {"type": ["null", "integer"]},
                    "marketoGUID": {"type": ["null", "string"]},
                    "participants": {"items": {"type": ["integer", "number", "string", "null"]}, "type": ["array", "null"]},
                    "phonenumber": {"type": ["string", "null"]},
                    "primaryAttributeValue": {"type": ["null", "string"]},
                    "primaryAttributeValueId": {"type": ["null", "string"]},
                    "priority": {"type": ["string", "null"]},
                    "speakers": {"type": ["integer", "null"]},
                    "timespentperperson": {"type": ["string", "null"]},
                },
                "type": ["null", "object"],
            },
        ),
        (
            {
                "id": 1,
                "name": "daily_meeting",
                "description": "Connect to a daily meeting",
                "primaryAttribute": {"name": "Meeting ID", "dataType": "integer"},
            },
            {
                "$schema": "http://json-schema.org/draft-07/schema#",
                "additionalProperties": True,
                "properties": {
                    "activityDate": {"format": "date-time", "type": ["null", "string"]},
                    "activityTypeId": {"type": ["null", "integer"]},
                    "campaignId": {"type": ["null", "integer"]},
                    "leadId": {"type": ["null", "integer"]},
                    "marketoGUID": {"type": ["null", "string"]},
                    "primaryAttributeValue": {"type": ["null", "string"]},
                    "primaryAttributeValueId": {"type": ["null", "string"]},
                },
                "type": ["null", "object"],
            },
        ),
    ),
)
def test_activities_schema(activity, expected_schema, config):
    cls = type(activity["name"], (Activities,), {"activity": activity})
    assert cls(config).get_json_schema() == expected_schema


@pytest.mark.parametrize(
    "response_text, expected_records",
    (
        (
            (
                "Campaign Run ID,Choice Number,Has Predictive,Step ID,Test Variant,attributes\n"
                '1,3,true,10,15,{"spam": "true"}\n'
                '2,3,false,11,16,{"spam": "false"}'
            ),
            [
                {
                    "Campaign Run ID": "1",
                    "Choice Number": "3",
                    "Has Predictive": "true",
                    "Step ID": "10",
                    "Test Variant": "15",
                    "spam": "true",
                },
                {
                    "Campaign Run ID": "2",
                    "Choice Number": "3",
                    "Has Predictive": "false",
                    "Step ID": "11",
                    "Test Variant": "16",
                    "spam": "false",
                },
            ],
        ),
    ),
)
def test_export_parse_response(send_email_stream, response_text, expected_records):
    def iter_lines(*args, **kwargs):
        yield from response_text.split("\n")

    assert list(send_email_stream.parse_response(Mock(iter_lines=iter_lines, request=Mock(url="/send_email/1")))) == expected_records


def test_memory_usage(send_email_stream, file_generator):
    min_file_size = 5 * (1024**2)  # 5 MB
    big_file_path, records_generated = file_generator(min_size=min_file_size)
    small_file_path, _ = file_generator(min_size=1)

    def iter_lines(file_path="", **kwargs):
        with open(file_path, "r") as file:
            for line in file:
                yield line

    tracemalloc.start()
    records = 0

    for _ in send_email_stream.parse_response(
        Mock(iter_lines=partial(iter_lines, file_path=big_file_path), request=Mock(url="/send_email/1"))
    ):
        records += 1
    _, big_file_peak = tracemalloc.get_traced_memory()
    assert records == records_generated

    tracemalloc.reset_peak()
    tracemalloc.clear_traces()

    for _ in send_email_stream.parse_response(
        Mock(iter_lines=partial(iter_lines, file_path=small_file_path), request=Mock(url="/send_email/1"))
    ):
        pass
    _, small_file_peak = tracemalloc.get_traced_memory()

    os.remove(big_file_path)
    os.remove(small_file_path)
    # First we run parse_response() on a large file and track how much memory was consumed.
    # Then we do the same with a tiny file. The goal is not to load the whole file into memory when parsing the response,
    # so we assert the memory consumed was almost the same for two runs. Allowed delta is 50 KB which is 1% of a big file size.
    assert abs(big_file_peak - small_file_peak) < 50 * 1024


def test_export_request_kwargs_streams_response(send_email_stream):
    assert send_email_stream.request_kwargs(stream_state={}) == {"stream": True, "timeout": (30, 300)}


@pytest.mark.parametrize(
    "job_statuses",
    [
        pytest.param((("Created",), ("Completed",)), id="completed"),
        pytest.param((("Created",), ("Cancelled",)), id="cancelled"),
        pytest.param((("Created",), ("Failed",)), id="failed"),
    ],
)
def test_export_sleep(send_email_stream, job_statuses):
    def tuple_to_generator(tuple_):
        yield from tuple_

    job_statuses_side_effect = [tuple_to_generator(tuple_) for tuple_ in job_statuses]
    stream_slice = {"startAt": "2020-08-01", "endAt": "2020-08-02", "id": "1"}
    with patch("source_marketo.source.MarketoExportStart.read_records", return_value=iter([Mock()])) as export_start:
        with patch("source_marketo.source.MarketoExportStatus.read_records", side_effect=job_statuses_side_effect) as export_status:
            with patch("source_marketo.source.sleep") as sleep:
                terminal_status = job_statuses[-1][0]
                if terminal_status in ("Cancelled", "Failed"):
                    with pytest.raises(AirbyteTracedException) as exc_info:
                        send_email_stream.sleep_till_export_completed(stream_slice)
                    assert exc_info.value.failure_type == FailureType.transient_error
                    assert terminal_status.lower() in exc_info.value.message
                    assert "Export job 1" in exc_info.value.internal_message
                else:
                    assert send_email_stream.sleep_till_export_completed(stream_slice) is True
                export_start.assert_called()
                export_status.assert_called()
                sleep.assert_called()


@pytest.mark.parametrize("next_page_token", ({"nextPageToken": 2}, {}))
def test_next_page_token(config, next_page_token):
    stream = MarketoStream(config)
    token = stream.next_page_token(Mock(json=Mock(return_value=next_page_token)))
    assert token == (next_page_token or None)


def test_parse_response_incremental(config, requests_mock):
    config = {key: value for key, value in config.items() if key != "authenticator"}
    created_at_record_1 = START_DATE.add(days=1).strftime("%Y-%m-%dT%H:%M:%SZ")
    created_at_record_2 = START_DATE.add(days=3).strftime("%Y-%m-%dT%H:%M:%SZ")
    current_state = START_DATE.add(days=2).strftime("%Y-%m-%dT%H:%M:%SZ")
    config["end_date"] = created_at_record_2
    response = {"result": [{"id": "1", "createdAt": created_at_record_1}, {"id": "2", "createdAt": created_at_record_2}]}
    requests_mock.get("/rest/v1/campaigns.json", json=response)
    requests_mock.get("/rest/v1/activities/types.json", json={"result": []})
    requests_mock.get("/rest/v1/leads/describe.json", json={"result": []})
    export = requests_mock.post("/bulk/v1/leads/export/create.json", json={"result": [{"exportId": "lead-export-id", "status": "Created"}]})
    requests_mock.get("/bulk/v1/leads/export/lead-export-id/status.json", json={"result": [{"status": "Completed"}]})
    requests_mock.get("/bulk/v1/leads/export/lead-export-id/file.json", text=f"id,updatedAt\n3,{created_at_record_2}\n")

    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(name=name, json_schema={}, supported_sync_modes=[SyncMode.incremental]),
                sync_mode=SyncMode.incremental,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=[cursor],
            )
            for name, cursor in [("campaigns", "createdAt"), ("leads", "updatedAt")]
        ]
    )
    state = [
        AirbyteStateMessage(
            type=AirbyteStateType.STREAM,
            stream=AirbyteStreamState(
                stream_descriptor=StreamDescriptor(name=name), stream_state=AirbyteStateBlob(**{cursor: current_state})
            ),
        )
        for name, cursor in [("campaigns", "createdAt"), ("leads", "updatedAt")]
    ]
    output = read(SourceMarketo(catalog, config, state), config, catalog, state)
    assert {message.record.stream: message.record.data for message in output.records} == {
        "campaigns": {"id": "2", "createdAt": created_at_record_2},
        "leads": {"id": 3, "updatedAt": created_at_record_2},
    }
    assert len(output.records) == 2
    states = {message.state.stream.stream_descriptor.name: message.state.stream.stream_state for message in output.state_messages}
    assert states["campaigns"].createdAt == created_at_record_2
    assert states["leads"].updatedAt == created_at_record_2
    assert [call.json()["filter"] for call in export.request_history] == [
        {"updatedAt": {"startAt": current_state, "endAt": created_at_record_2}}
    ]


@pytest.mark.parametrize("activity_status", ["Completed", "Failed"])
def test_mixed_catalog_continues_bulk_reads_after_declarative_failure(config, activity, requests_mock, activity_status):
    config = {key: value for key, value in config.items() if key != "authenticator"}
    config.update(start_date="2024-01-01T00:00:00Z", end_date="2024-01-02T00:00:00Z")
    requests_mock.get("/rest/v1/campaigns.json", status_code=400)
    requests_mock.get("/rest/v1/activities/types.json", json={"result": [activity]})
    requests_mock.get("/rest/v1/leads/describe.json", json={"result": []})
    requests_mock.post("/bulk/v1/leads/export/create.json", json={"result": [{"exportId": "lead-export-id", "status": "Created"}]})
    requests_mock.get("/bulk/v1/leads/export/lead-export-id/status.json", json={"result": [{"status": "Completed"}]})
    requests_mock.get("/bulk/v1/leads/export/lead-export-id/file.json", text="id,updatedAt\n3,2024-01-02T00:00:00Z\n")
    requests_mock.post("/bulk/v1/activities/export/create.json", json={"result": [{"exportId": "activity-export-id", "status": "Created"}]})
    requests_mock.get("/bulk/v1/activities/export/activity-export-id/status.json", json={"result": [{"status": activity_status}]})
    requests_mock.get("/bulk/v1/activities/export/activity-export-id/file.json", text="marketoGUID,activityDate\n4,2024-01-02T00:00:00Z\n")
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(name=name, json_schema={}, supported_sync_modes=[SyncMode.incremental]),
                sync_mode=SyncMode.incremental,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=[cursor],
            )
            for name, cursor in [("campaigns", "createdAt"), ("activities_send_email", "activityDate"), ("leads", "updatedAt")]
        ]
    )

    messages = []
    with pytest.raises(AirbyteTracedException) as failure:
        messages.extend(SourceMarketo(catalog, config, None).read(logger, config, catalog))

    expected_healthy = {"leads", "activities_send_email"} if activity_status == "Completed" else {"leads"}
    assert {message.record.stream for message in messages if message.type == Type.RECORD} == expected_healthy
    assert expected_healthy <= {message.state.stream.stream_descriptor.name for message in messages if message.type == Type.STATE}
    assert "campaigns" in str(failure.value)
    assert ("activities_send_email" in str(failure.value)) == (activity_status == "Failed")


def test_activity_types_failure_fails_discover_and_activity_reads(config, requests_mock):
    requests_mock.get(
        "/rest/v1/activities/types.json", status_code=400, json={"errors": [{"code": "601", "message": "Access token invalid"}]}
    )
    with pytest.raises(AirbyteTracedException, match="Unable to connect to Marketo API"):
        SourceMarketo(config=config).streams(config)

    config = {key: value for key, value in config.items() if key != "authenticator"}
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(name="activities_send_email", json_schema={}, supported_sync_modes=[SyncMode.incremental]),
                sync_mode=SyncMode.incremental,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=["activityDate"],
            )
        ]
    )
    with pytest.raises(AirbyteTracedException, match="Unable to connect to Marketo API"):
        list(SourceMarketo(catalog, config, None).read(logger, config, catalog))


def test_missing_activity_stream_fails_sync_and_keeps_other_bulk_streams(config, requests_mock):
    config = {key: value for key, value in config.items() if key != "authenticator"}
    config.update(start_date="2024-01-01T00:00:00Z", end_date="2024-01-02T00:00:00Z")
    requests_mock.get("/rest/v1/activities/types.json", json={"result": []})
    requests_mock.get("/rest/v1/leads/describe.json", json={"result": []})
    requests_mock.post("/bulk/v1/leads/export/create.json", json={"result": [{"exportId": "lead-export-id", "status": "Created"}]})
    requests_mock.get("/bulk/v1/leads/export/lead-export-id/status.json", json={"result": [{"status": "Completed"}]})
    requests_mock.get("/bulk/v1/leads/export/lead-export-id/file.json", text="id,updatedAt\n3,2024-01-02T00:00:00Z\n")
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(name=name, json_schema={}, supported_sync_modes=[SyncMode.incremental]),
                sync_mode=SyncMode.incremental,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=[cursor],
            )
            for name, cursor in [("activities_renamed_type", "activityDate"), ("leads", "updatedAt")]
        ]
    )

    messages = []
    with pytest.raises(AirbyteTracedException) as failure:
        messages.extend(SourceMarketo(catalog, config, None).read(logger, config, catalog))

    assert failure.value.failure_type == FailureType.config_error
    assert "activities_renamed_type" in str(failure.value)
    assert {message.record.stream for message in messages if message.type == Type.RECORD} == {"leads"}


@pytest.mark.parametrize("stream", ["programs", "emails"])
def test_asset_record_cannot_advance_checkpoint_past_failed_slice(stream, config, requests_mock, mocker):
    mocker.patch("time.sleep")
    config = {key: value for key, value in config.items() if key != "authenticator"}
    config.update(start_date="2024-01-01T00:00:00Z", end_date="2024-01-10T00:00:00Z", window_in_days=2)
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(name=stream, json_schema={}, supported_sync_modes=[SyncMode.incremental]),
                sync_mode=SyncMode.incremental,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=["updatedAt"],
            )
        ]
    )
    future_record = {"id": 1, "createdAt": "2024-01-01T00:00:00Z", "updatedAt": "2024-01-09T00:00:00Z"}
    in_slice_record = {**future_record, "id": 2, "updatedAt": "2024-01-02T00:00:00Z"}

    def asset_page(request, context):
        start = request.qs["earliestupdatedat"][0].upper()
        if start == config["start_date"]:
            return {"result": [future_record, in_slice_record]}
        if start == "2024-01-03T00:00:00Z":
            context.status_code = 500
        return {"result": []}

    requests_mock.get(f"/rest/asset/v1/{stream}.json", json=asset_page)
    output = read(SourceMarketo(catalog, config, None), config, catalog, [])

    assert output.errors
    assert output.state_messages[-1].state.stream.stream_state.updatedAt < "2024-01-03T00:00:00Z"
    assert [message.record.data for message in output.records] == [in_slice_record]


def test_mixed_catalog_resumes_legacy_state_and_restarts(config, activity, requests_mock):
    config = {key: value for key, value in config.items() if key != "authenticator"}
    config.update(start_date="2024-01-01T00:00:00Z", end_date="2024-01-06T00:00:00Z", window_in_days=1)
    cursors = {"programs": "updatedAt", "emails": "updatedAt", "activities_send_email": "activityDate"}
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(name=name, json_schema={}, supported_sync_modes=[SyncMode.incremental]),
                sync_mode=SyncMode.incremental,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=[cursor],
            )
            for name, cursor in cursors.items()
        ]
    )
    state = [
        AirbyteStateMessage(
            type=AirbyteStateType.STREAM,
            stream=AirbyteStreamState(
                stream_descriptor=StreamDescriptor(name=name),
                stream_state=AirbyteStateBlob(**{cursor: f"2024-01-{day:02}T00:00:00Z"}),
            ),
        )
        for (name, cursor), day in zip(cursors.items(), (3, 4, 5))
    ]
    requests_mock.get("/rest/v1/activities/types.json", json={"result": [activity]})

    def asset_page(request, _context):
        upper = request.qs["latestupdatedat"][0].upper()
        return {"result": [{"id": request.qs["earliestupdatedat"][0], "createdAt": config["start_date"], "updatedAt": upper}]}

    assets = {name: requests_mock.get(f"/rest/asset/v1/{name}.json", json=asset_page) for name in ("programs", "emails")}
    export = requests_mock.post(
        "/bulk/v1/activities/export/create.json",
        json={"result": [{"exportId": "activity-export-id", "status": "Created"}]},
    )
    requests_mock.get("/bulk/v1/activities/export/activity-export-id/status.json", json={"result": [{"status": "Completed"}]})
    requests_mock.get(
        "/bulk/v1/activities/export/activity-export-id/file.json",
        [
            {"text": "marketoGUID,activityDate\nfirst,2024-01-06T00:00:00Z\n"},
            {"text": "marketoGUID,activityDate\nsecond,2024-01-07T00:00:00Z\n"},
        ],
    )

    def asset_bounds(mocked_asset):
        return sorted(
            (req.qs["earliestupdatedat"][0].upper(), req.qs["latestupdatedat"][0].upper()) for req in mocked_asset.request_history
        )

    def final_states(output):
        return {message.state.stream.stream_descriptor.name: message.state for message in output.state_messages}

    output = read(SourceMarketo(catalog, config, state), config, catalog, state)
    assert sorted(message.record.stream for message in output.records) == [
        "activities_send_email",
        "emails",
        "emails",
        "programs",
        "programs",
        "programs",
    ]
    assert asset_bounds(assets["programs"]) == [
        ("2024-01-03T00:00:00Z", "2024-01-03T23:59:59Z"),
        ("2024-01-04T00:00:00Z", "2024-01-04T23:59:59Z"),
        ("2024-01-05T00:00:00Z", "2024-01-06T00:00:00Z"),
    ]
    assert asset_bounds(assets["emails"]) == asset_bounds(assets["programs"])[1:]
    checkpoints = final_states(output)
    for name, cursor in cursors.items():
        assert getattr(checkpoints[name].stream.stream_state, cursor) == config["end_date"]
    for asset in assets.values():
        asset.reset()

    config["end_date"] = "2024-01-07T00:00:00Z"
    state = list(checkpoints.values())
    output = read(SourceMarketo(catalog, config, state), config, catalog, state)
    assert sorted(message.record.stream for message in output.records) == ["activities_send_email", "emails", "programs"]
    for asset in assets.values():
        assert asset_bounds(asset) == [("2024-01-06T00:00:00Z", "2024-01-07T00:00:00Z")]
    assert [request.json()["filter"] for request in export.request_history] == [
        {"activityTypeIds": [activity["id"]], "createdAt": {"startAt": "2024-01-05T00:00:00Z", "endAt": "2024-01-06T00:00:00Z"}},
        {"activityTypeIds": [activity["id"]], "createdAt": {"startAt": "2024-01-06T00:00:00Z", "endAt": "2024-01-07T00:00:00Z"}},
    ]
    checkpoints = final_states(output)
    for name, cursor in cursors.items():
        assert getattr(checkpoints[name].stream.stream_state, cursor) == config["end_date"]


def test_source_streams(config, activity, requests_mock):
    source = SourceMarketo(config=config)
    requests_mock.get("/rest/v1/activities/types.json", json={"result": [activity]})
    streams = source.streams(config)

    # 7 declarative streams (activity_types, segmentations, campaigns, lists, programs, emails, program_tokens),
    # 1 python stream (leads)
    # 1 dynamically created (activities_send_email)
    assert len(streams) == 9
    assert all(isinstance(stream, (MarketoStream, AbstractStream)) for stream in streams)


def test_declarative_requests_share_a_rate_limit(config, requests_mock, mocker):
    requests_mock.get("/rest/v1/campaigns.json", json={"result": []})
    requests_mock.get("/rest/v1/lists.json", json={"result": []})
    acquire = mocker.spy(MovingWindowCallRatePolicy, "try_acquire")
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(name=name, json_schema={}, supported_sync_modes=[SyncMode.incremental]),
                sync_mode=SyncMode.incremental,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=["createdAt"],
            )
            for name in ("campaigns", "lists")
        ]
    )
    config = {key: value for key, value in config.items() if key != "authenticator"}

    output = read(SourceMarketo(catalog, config, None), config, catalog, [])

    assert not output.errors, output.get_formatted_error_message()
    policies = {
        name: policy
        for call in acquire.call_args_list
        for policy, request in [call.args[:2]]
        for name in ("campaigns", "lists")
        if f"/rest/v1/{name}.json" in request.url
    }
    assert policies.keys() == {"campaigns", "lists"}
    assert policies["campaigns"] is policies["lists"]


def test_programs_normalize_datetime(config, requests_mock):
    created_at = START_DATE.add(days=1).strftime("%Y-%m-%dT%H:%M:%SZ")
    updated_at = START_DATE.add(days=2).strftime("%Y-%m-%dT%H:%M:%SZ")
    requests_mock.get(
        "/rest/asset/v1/programs.json",
        json={"result": [{"createdAt": f"{created_at}+0000", "updatedAt": f"{updated_at}+0000"}]},
    )

    stream = get_stream_by_name("programs", config)
    record = next(next(stream.generate_partitions()).read())

    assert record.data == {"createdAt": created_at, "updatedAt": updated_at}


@pytest.mark.parametrize("stream_name, path", [("programs", "programs"), ("segmentations", "segmentation")])
def test_next_offset(config, requests_mock, stream_name, path):
    page_size = 200
    records = [{"id": i} for i in range(page_size)]
    if stream_name == "programs":
        for record in records:
            record.update(createdAt=config["start_date"], updatedAt=config["start_date"])
    request = requests_mock.get(f"/rest/asset/v1/{path}.json", [{"json": {"result": records}}, {"json": {"result": []}}])
    stream = get_stream_by_name(stream_name, config)
    assert [record.data for record in next(stream.generate_partitions()).read()] == records
    assert [call.qs.get("offset") for call in request.request_history] == [None, [str(page_size)]]


today = pendulum.now()
yesterday = pendulum.now().subtract(days=1).strftime("%Y-%m-%dT%H:%M:%SZ")
today = today.strftime("%Y-%m-%dT%H:%M:%SZ")


@pytest.mark.parametrize(
    "latest_record, current_state, expected_state",
    (
        ({}, {}, "start_date"),
        ({"updatedAt": None}, {"updatedAt": None}, "start_date"),
        ({}, {"updatedAt": None}, "start_date"),
        ({"updatedAt": None}, {}, "start_date"),
        ({}, {"updatedAt": today}, {"updatedAt": today}),
        ({"updatedAt": None}, {"updatedAt": today}, {"updatedAt": today}),
        ({"updatedAt": today}, {"updatedAt": None}, {"updatedAt": today}),
        ({"updatedAt": today}, {}, {"updatedAt": today}),
        ({"updatedAt": yesterday}, {"updatedAt": today}, {"updatedAt": today}),
        ({"updatedAt": today}, {"updatedAt": yesterday}, {"updatedAt": today}),
    ),
)
def test_get_updated_state(config, latest_record, current_state, expected_state):
    stream = Leads(config)
    if expected_state == "start_date":
        expected_state = {"updatedAt": config["start_date"]}
    assert stream.get_updated_state(latest_record, current_state) == expected_state


def test_filter_null_bytes(config):
    stream = Leads(config)

    test_lines = ["Hello\x00World\n", "Name,Email\n", "John\x00Doe,john.doe@example.com\n"]
    expected_lines = ["HelloWorld\n", "Name,Email\n", "JohnDoe,john.doe@example.com\n"]
    filtered_lines = stream.filter_null_bytes(test_lines)
    for expected_line, filtered_line in zip(expected_lines, filtered_lines):
        assert expected_line == filtered_line


def test_csv_rows(config):
    stream = Leads(config)

    test_lines = ["Name,Email\n", "John Doe,john.doe@example.com\n", "Jane Doe,jane.doe@example.com\n"]
    expected_records = [{"Name": "John Doe", "Email": "john.doe@example.com"}, {"Name": "Jane Doe", "Email": "jane.doe@example.com"}]
    records = stream.csv_rows(test_lines)
    for expected_record, record in zip(expected_records, records):
        assert expected_record == record


def test_parse_response_with_unicode_line_separator(send_email_stream):
    """Verify that Unicode line separators (\u2028, \u2029) in CJK field values
    do not cause CSV column misalignment. This was the root cause of
    https://github.com/airbytehq/oncall/issues/11468.
    """
    response_text = "Campaign Run ID,Choice Number,Has Predictive,Step ID,Test Variant\n" "1,\u2028test,true,10,15\n" "2,3,false,11,16"

    def iter_lines(*args, **kwargs):
        yield from response_text.split("\n")

    records = list(send_email_stream.parse_response(Mock(iter_lines=iter_lines, request=Mock(url="/send_email/1"))))
    assert len(records) == 2
    assert records[0]["Campaign Run ID"] == "1"
    assert records[0]["Choice Number"] == "\u2028test"
    assert records[0]["Has Predictive"] == "true"
    assert records[1]["Campaign Run ID"] == "2"


def test_csv_rows_column_count_mismatch(config):
    stream = Leads(config)
    # Row has fewer columns than the header
    test_lines = ["Name,Email,Phone", "John Doe,john@example.com"]
    with pytest.raises(AirbyteTracedException) as exc_info:
        list(stream.csv_rows(test_lines))
    assert exc_info.value.message == "CSV row column count does not match header column count."
    assert "expected 3 columns, got 2" in exc_info.value.internal_message

    # Row has more columns than the header
    test_lines_extra = ["Name,Email", "John Doe,john@example.com,extra"]
    with pytest.raises(AirbyteTracedException) as exc_info:
        list(stream.csv_rows(test_lines_extra))
    assert exc_info.value.message == "CSV row column count does not match header column count."
    assert "expected 2 columns, got 3" in exc_info.value.internal_message


def test_availability_strategy(config):
    stream = Leads(config)
    assert stream.availability_strategy is None


def test_leads_bulk_export_filters_on_updated_at(config, requests_mock, mocker):
    """
    The Leads bulk export must filter on `updatedAt` (matching the stream's
    cursor field) so that updates to pre-existing leads are captured by
    incremental syncs. Marketo's Bulk Lead Extract honors only a single filter
    per export; filtering on `createdAt` silently drops any lead whose
    `createdAt` is earlier than the cursor even when its `updatedAt` moves
    into the sync window.
    """
    mocker.patch("time.sleep")

    # Avoid the describe-endpoint call affecting field selection.
    requests_mock.get(
        f"{config['domain_url'].rstrip('/')}/rest/v1/leads/describe.json",
        json={"result": []},
    )
    requests_mock.register_uri(
        "POST",
        f"{config['domain_url'].rstrip('/')}/bulk/v1/leads/export/create.json",
        json={"result": [{"exportId": "lead-export-id", "status": "Created", "format": "CSV"}]},
    )

    leads_stream = Leads(config)
    list(leads_stream.stream_slices(sync_mode=SyncMode.incremental, stream_state=None))

    create_calls = [req for req in requests_mock.request_history if req.method == "POST" and req.path.endswith("/leads/export/create.json")]
    assert create_calls, "Expected at least one Leads export/create POST"

    for call in create_calls:
        filter_ = call.json()["filter"]
        assert "updatedAt" in filter_, (
            "Leads bulk export must filter on `updatedAt` to match the cursor field; " f"got filter keys: {list(filter_.keys())}"
        )
        assert "createdAt" not in filter_, (
            "Leads bulk export must not filter on `createdAt`; Marketo honors only "
            "one filter per export and using `createdAt` silently drops lead updates."
        )


@pytest.mark.parametrize(
    "window_in_days, expected_ranges",
    [
        pytest.param(
            30,
            [("2026-05-19T22:16:10Z", "2026-06-18T22:16:10Z")],
            id="default-single-marketo-window",
        ),
        pytest.param(
            7,
            [
                ("2026-05-19T22:16:10Z", "2026-05-26T22:16:10Z"),
                ("2026-05-26T22:16:10Z", "2026-06-02T22:16:10Z"),
                ("2026-06-02T22:16:10Z", "2026-06-09T22:16:10Z"),
                ("2026-06-09T22:16:10Z", "2026-06-16T22:16:10Z"),
                ("2026-06-16T22:16:10Z", "2026-06-18T22:16:10Z"),
            ],
            id="smaller-windows-create-more-exports",
        ),
        pytest.param(
            1,
            [
                ("2026-05-19T22:16:10Z", "2026-05-20T22:16:10Z"),
                ("2026-05-20T22:16:10Z", "2026-05-21T22:16:10Z"),
                ("2026-05-21T22:16:10Z", "2026-05-22T22:16:10Z"),
            ],
            id="one-day-window",
        ),
    ],
)
def test_leads_bulk_export_window_controls_date_slices(config, mocker, window_in_days, expected_ranges):
    config["start_date"] = "2026-05-19T22:16:10Z"
    config["end_date"] = "2026-05-22T22:16:10Z" if window_in_days == 1 else "2026-06-18T22:16:10Z"
    config["window_in_days"] = window_in_days
    mocker.patch.object(Leads, "stream_fields", new_callable=lambda: property(lambda self: []))
    mocker.patch.object(Leads, "create_export", return_value={"exportId": "lead-export-id"})

    slices = Leads(config).stream_slices(
        sync_mode=SyncMode.incremental,
        stream_state={"updatedAt": "2026-05-19T22:16:10Z"},
    )

    assert [(slice_["startAt"], slice_["endAt"]) for slice_ in slices] == expected_ranges


def test_activities_bulk_export_preserves_created_at_filter(send_email_stream, requests_mock, mocker):
    """
    Activities are immutable events, so filtering their bulk export on
    `createdAt` matches vendor expectations. This test guards against
    accidentally changing the activities filter alongside the Leads fix.
    """
    mocker.patch("time.sleep")

    list(send_email_stream.stream_slices(sync_mode=SyncMode.incremental, stream_state=None))

    create_calls = [
        req for req in requests_mock.request_history if req.method == "POST" and req.path.endswith("/activities/export/create.json")
    ]
    assert create_calls, "Expected at least one activities export/create POST"

    for call in create_calls:
        filter_ = call.json()["filter"]
        assert "createdAt" in filter_
        assert "updatedAt" not in filter_


def test_path(config):
    stream = MarketoStream(config)
    assert stream.path() == "rest/v1/marketo_stream.json"


def test_get_state(config):
    stream = IncrementalMarketoStream(config)
    assert stream.state == {}


def test_set_state(config):
    stream = IncrementalMarketoStream(config)
    expected_state = {"id": 1}
    stream.state = expected_state
    assert stream._state == expected_state


def test_leads_stream_fields_returns_describe_fields(config, requests_mock):
    """stream_fields should return only fields confirmed by the describe endpoint,
    not all static schema fields — this avoids bulk export validation errors for
    fields that exist in the static schema but not in a particular Marketo instance."""
    describe_json = {
        "requestId": "abc123",
        "success": True,
        "result": [
            {
                "id": 1,
                "displayName": "Email",
                "dataType": "email",
                "rest": {"name": "email", "readOnly": False},
            },
            {
                "id": 100,
                "displayName": "Custom Score",
                "dataType": "score",
                "rest": {"name": "customScore__c", "readOnly": False},
            },
        ],
    }

    requests_mock.get(
        f"{config['domain_url'].rstrip('/')}/rest/v1/leads/describe.json",
        json=describe_json,
        request_headers={"Authorization": "Bearer token"},
    )

    leads_stream = Leads(config)
    fields = leads_stream.stream_fields

    # stream_fields should contain only describe-confirmed fields
    assert set(fields) == {"email", "customScore__c"}

    # But the full schema should still include all static fields + custom fields
    schema = leads_stream.get_json_schema()
    assert "customScore__c" in schema["properties"]
    # Static-only fields not in describe should still be in the schema
    assert "firstName" in schema["properties"]


def test_leads_stream_fields_uses_configured_json_schema(config, requests_mock):
    """When the user selects specific fields via the configured catalog,
    stream_fields should return the intersection of selected fields and
    describe-confirmed fields — this prevents requesting fields that exist
    in the static schema but not in this Marketo instance."""
    describe_json = {
        "requestId": "abc123",
        "success": True,
        "result": [
            {"id": 1, "displayName": "Email", "dataType": "email", "rest": {"name": "email", "readOnly": False}},
            {"id": 100, "displayName": "Custom Score", "dataType": "score", "rest": {"name": "customScore__c", "readOnly": False}},
        ],
    }

    requests_mock.get(
        f"{config['domain_url'].rstrip('/')}/rest/v1/leads/describe.json",
        json=describe_json,
    )

    leads_stream = Leads(config)
    # Simulate the platform passing user-selected fields via configured catalog.
    # "firstName" is a static schema field NOT in the describe endpoint for this instance.
    leads_stream.configured_json_schema = {
        "properties": {
            "email": {"type": ["string", "null"]},
            "firstName": {"type": ["string", "null"]},
        }
    }
    fields = leads_stream.stream_fields

    # Only fields that are BOTH user-selected AND describe-confirmed should be returned.
    # "firstName" is excluded because it's not in the describe endpoint.
    assert fields == ["email"]
    assert "firstName" not in fields
    assert "customScore__c" not in fields


def test_incremental_leads_export_keeps_selected_custom_field_when_describe_fails(config, requests_mock):
    config = {key: value for key, value in config.items() if key != "authenticator"}
    config.update(start_date="2024-01-01T00:00:00Z", end_date="2024-01-02T00:00:00Z")
    requests_mock.get("/rest/v1/activities/types.json", json={"result": []})
    requests_mock.get("/rest/v1/leads/describe.json", status_code=500)
    export = requests_mock.post("/bulk/v1/leads/export/create.json", json={"result": [{"exportId": "lead-export-id", "status": "Created"}]})
    requests_mock.get("/bulk/v1/leads/export/lead-export-id/status.json", json={"result": [{"status": "Completed"}]})
    fields = {"id": {"type": "integer"}, "updatedAt": {"type": "string"}, "customScore__c": {"type": "string"}}

    def export_csv(request, context):
        if "customScore__c" in export.last_request.json()["fields"]:
            return "id,updatedAt,customScore__c\n3,2024-01-02T00:00:00Z,high\n"
        return "id,updatedAt\n3,2024-01-02T00:00:00Z\n"

    requests_mock.get("/bulk/v1/leads/export/lead-export-id/file.json", text=export_csv)
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(name="leads", json_schema={"properties": fields}, supported_sync_modes=[SyncMode.incremental]),
                sync_mode=SyncMode.incremental,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=["updatedAt"],
            )
        ]
    )

    messages = list(SourceMarketo(catalog, config, None).read(logger, config, catalog))

    assert set(export.last_request.json()["fields"]) == set(fields)
    assert [message.record.data["customScore__c"] for message in messages if message.type == Type.RECORD] == ["high"]
    assert [message.state.stream.stream_state.updatedAt for message in messages if message.type == Type.STATE][-1] == config["end_date"]


def test_leads_describe_http_error_falls_back_to_static_schema(config, requests_mock, caplog):
    """If the describe endpoint returns an HTTP error, fall back to static schema gracefully."""
    requests_mock.get(
        f"{config['domain_url'].rstrip('/')}/rest/v1/leads/describe.json",
        status_code=500,
    )

    caplog.set_level("WARNING")
    leads_stream = Leads(config)
    fields = leads_stream.stream_fields

    # Should fall back to static schema field names
    assert len(fields) > 0
    assert "leads/describe.json request failed" in caplog.text

    # Schema should also fall back to static schema (no custom fields added)
    schema = leads_stream.get_json_schema()
    assert "email" in schema["properties"]


def test_leads_describe_connection_error_falls_back_to_static_schema(config, requests_mock, caplog):
    """If the describe endpoint is unreachable, fall back to static schema gracefully."""
    requests_mock.get(
        f"{config['domain_url'].rstrip('/')}/rest/v1/leads/describe.json",
        exc=requests.ConnectionError("DNS resolution failed"),
    )

    caplog.set_level("WARNING")
    leads_stream = Leads(config)
    fields = leads_stream.stream_fields

    # Should fall back to static schema field names
    assert len(fields) > 0
    assert "leads/describe.json request failed" in caplog.text


def test_leads_dynamic_schema_includes_custom_fields(config, requests_mock):
    """get_json_schema() should dynamically add custom fields from describe endpoint."""
    describe_json = {
        "requestId": "abc123",
        "success": True,
        "result": [
            {
                "id": 1,
                "displayName": "Email",
                "dataType": "email",
                "rest": {"name": "email", "readOnly": False},
            },
            {
                "id": 100,
                "displayName": "Custom Score",
                "dataType": "score",
                "rest": {"name": "customScore__c", "readOnly": False},
            },
            {
                "id": 101,
                "displayName": "Custom Date",
                "dataType": "date",
                "rest": {"name": "customDate__c", "readOnly": False},
            },
        ],
    }

    requests_mock.get(
        f"{config['domain_url'].rstrip('/')}/rest/v1/leads/describe.json",
        json=describe_json,
    )

    leads_stream = Leads(config)
    schema = leads_stream.get_json_schema()

    # Custom fields should appear in the schema
    assert "customScore__c" in schema["properties"]
    assert schema["properties"]["customScore__c"]["type"] == ["integer", "null"]
    assert "customDate__c" in schema["properties"]
    assert schema["properties"]["customDate__c"]["type"] == ["string", "null"]
    assert schema["properties"]["customDate__c"]["format"] == "date"

    # Standard fields from static schema should still be present
    assert "email" in schema["properties"]
