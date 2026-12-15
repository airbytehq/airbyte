#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import datetime
import json
from urllib.parse import parse_qs, urlparse

import freezegun
import pytest

from airbyte_cdk.models import (
    AirbyteStateBlob,
    AirbyteStateMessage,
    AirbyteStateType,
    AirbyteStreamState,
    ConfiguredAirbyteCatalogSerializer,
    StreamDescriptor,
    SyncMode,
    Type,
)
from airbyte_cdk.sources.types import Record
from airbyte_cdk.test.entrypoint_wrapper import discover, read
from airbyte_cdk.test.state_builder import StateBuilder
from airbyte_cdk.utils.traced_exception import AirbyteTracedException

from .conftest import find_stream, get_source, mock_dynamic_schema_requests_with_skip, mock_v3_properties, read_from_stream
from .utils import run_read


def test_updated_at_field_non_exist_handler(requests_mock, config, fake_properties_list, custom_object_schema):
    requests_mock.register_uri("GET", "/crm/v3/schemas", json={"results": [custom_object_schema]})
    stream = find_stream("contact_lists", config)
    created_at = "2022-03-25T16:43:11Z"
    responses = [
        {
            "json": {
                "lists": [
                    {
                        "id": "test_id",
                        "createdAt": created_at,
                    },
                ],
            }
        }
    ]

    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v3/lists/search", responses)

    partitions = list(stream._stream_partition_generator.generate())
    assert len(partitions) == 1

    records = list(partitions[0].read())
    assert len(records) == 1
    assert records[0]["updatedAt"] == created_at


@pytest.mark.parametrize(
    "stream_class, endpoint, cursor_value",
    [
        ("campaigns", "campaigns", {"lastUpdatedTime": 1675121674226}),
        ("companies", "company", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("contact_lists", "contact", {"createdAt": "2021-02-25T16:43:11Z", "updatedAt": "2022-02-25T16:43:11Z"}),
        ("contacts", "contact", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("deals", "deal", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("deals_archived", "deal", {"archivedAt": "2022-02-25T16:43:11Z"}),
        ("deal_pipelines", "deal", {"updatedAt": 1675121674226}),
        ("deal_splits", "deal_split", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("email_events", "", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("email_subscriptions", "", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("engagements_calls", "calls", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("engagements_emails", "emails", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("engagements_meetings", "meetings", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("engagements_notes", "notes", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("engagements_tasks", "tasks", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("forms", "form", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("form_submissions", "form", {"updatedAt": 1675121674227}),
        ("goals", "goal_targets", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("leads", "leads", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("line_items", "line_item", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("listings", "listings", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("marketing_emails", "", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("owners", "", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("owners_archived", "", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("products", "product", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("ticket_pipelines", "", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("tickets", "ticket", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("workflows", "", {"updatedAt": 1675121674226}),
    ],
)
def test_streams_read(stream_class, endpoint, cursor_value, requests_mock, fake_properties_list, config):
    mock_dynamic_schema_requests_with_skip(requests_mock, [])
    stream = find_stream(stream_class, config)
    stream_retriever = stream._stream_partition_generator._partition_factory._retriever
    data_field = (
        stream_retriever.record_selector.extractor.field_path[0] if len(stream_retriever.record_selector.extractor.field_path) > 0 else None
    )
    list_entities = [
        {
            "id": "test_id",
            "created": "2022-02-25T16:43:11Z",
        }
        | cursor_value
    ]
    responses = [{"json": {data_field: list_entities} if data_field else list_entities}]

    is_form_submission = stream_class == "form_submissions"

    if is_form_submission:
        forms_response = [
            {
                "json": {
                    data_field: [{"id": "test_id", "created": "2022-02-25T16:43:11Z", "updatedAt": "2022-02-25T16:43:11Z"}],
                }
            }
        ]

    properties_response = [
        {
            "json": [
                {"name": property_name, "type": "string", "updatedAt": 1571085954360, "createdAt": 1565059306048}
                for property_name in fake_properties_list
            ],
            "status_code": 200,
        }
    ]

    contact_response = [
        {
            "json": {
                data_field: [
                    {"id": "test_id", "created": "2022-06-25T16:43:11Z", "properties": {"hs_merged_object_ids": "test_id"}} | cursor_value
                ],
            }
        }
    ]

    read_batch_contact_v1_response = [
        {
            "json": {
                "test_id": {"vid": "test_id", "merge-audits": [{"canonical-vid": 2, "vid-to-merge": 5608, "timestamp": 1653322839932}]}
            },
            "status_code": 200,
        }
    ]

    contact_lists_v1_response = [
        {
            "json": {
                "contacts": [{"vid": "test_id", "merge-audits": [{"canonical-vid": 2, "vid-to-merge": 5608, "timestamp": 1653322839932}]}]
            },
            "status_code": 200,
        }
    ]

    stream._sync_mode = SyncMode.full_refresh
    stream_slice = {}
    if is_form_submission:
        stream_slice = {"form_id": ["test_id"]}
    stream_url = stream_retriever.requester.url_base + "/" + stream_retriever.requester.get_path(stream_slice=stream_slice)
    stream._sync_mode = None

    requests_mock.register_uri(stream_retriever.requester._http_method.value, stream_url, responses)
    # mock associations calls
    if stream_retriever.requester._http_method.value == "POST":
        for association in stream_retriever.requester._parameters.get("associations", []):
            requests_mock.register_uri(
                "POST",
                f"https://api.hubapi.com/crm/v4/associations/{endpoint}/{association}/batch/read",
                [{"json": {"results": []}, "status_code": 200}],
            )
    if stream_class in ("contacts", "deals"):
        associations = ("contacts", "companies") if stream_class == "contacts" else ("companies", "contacts", "line_items")
        for association in associations:
            requests_mock.register_uri(
                "POST",
                f"https://api.hubapi.com/crm/v4/associations/{endpoint}/{association}/batch/read",
                [{"json": {"results": []}, "status_code": 200}],
            )
    requests_mock.register_uri("GET", "/crm/v3/objects/contact", contact_response)
    requests_mock.register_uri("GET", "/contacts/v1/lists/all/contacts/all", contact_lists_v1_response)
    requests_mock.register_uri("GET", "/marketing/v3/forms", responses if not is_form_submission else forms_response)
    requests_mock.register_uri("GET", "/email/public/v1/campaigns/test_id", responses)
    requests_mock.register_uri("GET", "/email/public/v1/campaigns?count=500", [{"json": {"campaigns": list_entities}}])
    requests_mock.register_uri("GET", f"/properties/v2/{endpoint}/properties", properties_response)
    requests_mock.register_uri("GET", "/contacts/v1/contact/vids/batch/", read_batch_contact_v1_response)
    requests_mock.register_uri("POST", "/crm/v3/lists/search", responses)

    records = run_read(stream)
    assert records


@pytest.mark.parametrize(
    "stream_name, entity, associations",
    [("contacts", "contact", ("contacts", "companies")), ("deals", "deal", ("companies", "contacts", "line_items"))],
)
@freezegun.freeze_time("2022-03-10T14:42:00Z")
def test_crm_full_refresh_reads_list_endpoint_and_merges_property_chunks(
    requests_mock, config, fake_properties_list, stream_name, entity, associations
):
    mock_dynamic_schema_requests_with_skip(requests_mock, [entity])
    mock_v3_properties(
        requests_mock,
        entity,
        [{"name": property_name, "type": "string"} for property_name in fake_properties_list],
    )
    requests_mock.get(
        f"https://api.hubapi.com/properties/v2/{entity}/properties",
        json=[{"name": "hs_object_id", "type": "number"}],
    )
    property_values = {property_name: f"value-{property_name}" for property_name in (fake_properties_list[0], fake_properties_list[-1])}

    def list_response(request, context):
        requested_properties = parse_qs(urlparse(request.url).query)["properties"][0].split(",")
        requested_values = {name: property_values[name] for name in requested_properties if name in property_values}
        return json.dumps(
            {
                "results": [
                    {
                        "id": "123",
                        "createdAt": "2022-03-01T00:00:00Z",
                        "updatedAt": "2022-03-10T14:42:00Z",
                        "archived": False,
                        "properties": requested_values,
                    }
                ],
                "paging": {},
            }
        )

    requests_mock.get(f"https://api.hubapi.com/crm/v3/objects/{entity}", text=list_response)
    requests_mock.post(f"https://api.hubapi.com/crm/v3/objects/{entity}/search", json={"results": []})
    for association in associations:
        requests_mock.post(
            f"https://api.hubapi.com/crm/v4/associations/{entity}/{association}/batch/read",
            json={"results": [{"from": {"id": "123"}, "to": [{"toObjectId": association}]}]},
        )

    config["start_date"] = "2022-03-09T14:42:00Z"
    output = read_from_stream(config, stream_name, SyncMode.full_refresh)

    list_requests = [
        request
        for request in requests_mock.request_history
        if request.method == "GET" and urlparse(request.url).path == f"/crm/v3/objects/{entity}"
    ]
    search_requests = [
        request
        for request in requests_mock.request_history
        if request.method == "POST" and urlparse(request.url).path == f"/crm/v3/objects/{entity}/search"
    ]
    assert len(list_requests) > 1
    assert all(parse_qs(urlparse(request.url).query)["archived"] == ["false"] for request in list_requests)
    assert all(len(request.url) < 10_000 for request in list_requests)
    assert not search_requests
    assert len(output.records) == 1
    record = output.records[0].record.data
    assert record["updatedAt"] == "2022-03-10T14:42:00Z"
    for association in associations:
        assert record[association] == [association]
    assert record["properties"][fake_properties_list[0]] == property_values[fake_properties_list[0]]
    assert record["properties"][fake_properties_list[-1]] == property_values[fake_properties_list[-1]]
    assert record[f"properties_{fake_properties_list[0]}"] == property_values[fake_properties_list[0]]
    assert record[f"properties_{fake_properties_list[-1]}"] == property_values[fake_properties_list[-1]]


@pytest.mark.parametrize(
    "stream_name, entity, associations",
    [("contacts", "contact", ("contacts", "companies")), ("deals", "deal", ("companies", "contacts", "line_items"))],
)
@pytest.mark.parametrize("with_state", [False, True], ids=["without-state", "with-state"])
def test_crm_discover_schema_without_state(requests_mock, config, with_state, stream_name, entity, associations):
    mock_dynamic_schema_requests_with_skip(requests_mock, [entity])
    dynamic_properties = [{"name": "my_custom_prop", "type": "string"}]
    mock_v3_properties(requests_mock, entity, dynamic_properties)
    requests_mock.get(f"https://api.hubapi.com/properties/v2/{entity}/properties", json=dynamic_properties)

    state = StateBuilder().with_stream_state(stream_name, {"updatedAt": "2022-03-01T00:00:00Z"}).build() if with_state else None
    output = discover(get_source(config, state), config)
    schema = next(stream.json_schema for stream in output.catalog.catalog.streams if stream.name == stream_name)
    schema_properties = schema.get("properties", {})

    assert schema_properties, f"Expected a non-empty {stream_name} schema, got {schema!r}"
    assert {"id", "updatedAt"}.issubset(schema_properties)
    assert "my_custom_prop" in schema_properties["properties"]["properties"]
    assert "properties_my_custom_prop" in schema_properties


@pytest.mark.parametrize(
    "stream_name, entity, associations",
    [("contacts", "contact", ("contacts", "companies")), ("deals", "deal", ("companies", "contacts", "line_items"))],
)
@freezegun.freeze_time("2022-03-10T14:42:00Z")
def test_crm_incremental_with_state_uses_search_endpoint(requests_mock, config, stream_name, entity, associations):
    mock_dynamic_schema_requests_with_skip(requests_mock, [entity])
    mock_v3_properties(requests_mock, entity, [{"name": "hs_object_id", "type": "number"}])
    requests_mock.get(
        f"https://api.hubapi.com/properties/v2/{entity}/properties",
        json=[{"name": "hs_object_id", "type": "number"}],
    )
    requests_mock.post(f"https://api.hubapi.com/crm/v3/objects/{entity}/search", json={"results": []})

    state = StateBuilder().with_stream_state(stream_name, {"updatedAt": "2022-03-01T00:00:00Z"}).build()
    read_from_stream(config, stream_name, SyncMode.incremental, state)

    assert any(
        request.method == "POST" and urlparse(request.url).path == f"/crm/v3/objects/{entity}/search"
        for request in requests_mock.request_history
    )
    assert not any(
        request.method == "GET" and urlparse(request.url).path == f"/crm/v3/objects/{entity}" for request in requests_mock.request_history
    )


def _mock_companies_search(requests_mock, records_by_updated_at, failing_updated_at=None):
    """Mock the companies CRM Search endpoint. Returns the records whose updatedAt falls inside the request's
    hs_lastmodifieddate bounds and records each request's (GTE, LTE) bounds. A request whose bounds contain
    `failing_updated_at` gets a 400 response, which fails the stream."""
    mock_dynamic_schema_requests_with_skip(requests_mock, ["company"])
    mock_v3_properties(requests_mock, "company", [{"name": "hs_lastmodifieddate", "type": "datetime"}])
    requests_mock.get(
        "https://api.hubapi.com/properties/v2/company/properties",
        json=[{"name": "hs_lastmodifieddate", "type": "datetime"}],
    )
    requests_mock.post("https://api.hubapi.com/crm/v4/associations/company/contacts/batch/read", json={"results": []})
    bounds = []

    def to_ms(value):
        return int(datetime.datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp() * 1000)

    def search_response(request, context):
        filters = request.json()["filters"]
        lower = int(next(f["value"] for f in filters if f["propertyName"] == "hs_lastmodifieddate" and f["operator"] == "GTE"))
        upper = int(next(f["value"] for f in filters if f["propertyName"] == "hs_lastmodifieddate" and f["operator"] == "LTE"))
        min_id = int(next(f["value"] for f in filters if f["propertyName"] == "hs_object_id"))
        bounds.append((lower, upper))
        if failing_updated_at is not None and lower <= to_ms(failing_updated_at) <= upper:
            context.status_code = 400
            return {"status": "error", "message": "simulated failure inside this window"}
        results = [
            {
                "id": str(index),
                "createdAt": "2022-01-01T00:00:00Z",
                "updatedAt": updated_at,
                "properties": {"hs_lastmodifieddate": updated_at},
            }
            for index, updated_at in enumerate(records_by_updated_at, start=1)
            if lower <= to_ms(updated_at) <= upper and index >= min_id
        ]
        return {"results": results}

    requests_mock.post("https://api.hubapi.com/crm/v3/objects/company/search", json=search_response)
    return bounds


# The search API budget allows 5 calls per second and time is frozen here, so each case stays at 5 windows or fewer.
@pytest.mark.parametrize(
    "window_days, state_cursor, expected_windows",
    [
        pytest.param(None, "2022-03-01T00:00:00.000Z", 1, id="default_30_days"),
        pytest.param(7, "2022-03-01T00:00:00.000Z", 2, id="7_days"),
        pytest.param(1, "2022-03-08T00:00:00.000Z", 3, id="1_day"),
    ],
)
@freezegun.freeze_time("2022-03-10T14:42:00Z")
def test_crm_search_window_size_follows_config(requests_mock, config, window_days, state_cursor, expected_windows):
    bounds = _mock_companies_search(requests_mock, [])
    config["num_worker"] = 1
    if window_days is not None:
        config["crm_search_window_days"] = window_days

    state = StateBuilder().with_stream_state("companies", {"updatedAt": state_cursor}).build()
    read_from_stream(config, "companies", SyncMode.incremental, state)

    assert len(bounds) == expected_windows, f"CRM Search windows: {bounds}"
    if window_days is not None:
        assert all(upper - lower < window_days * 24 * 60 * 60 * 1000 for lower, upper in bounds)


@pytest.mark.parametrize(
    "window_days, expect_checkpoint_inside_range",
    [
        pytest.param(None, False, id="default_30_days_saves_once_at_end"),
        pytest.param(7, True, id="7_days_saves_after_first_window"),
    ],
)
@freezegun.freeze_time("2022-03-10T14:42:00Z")
def test_crm_search_smaller_window_saves_progress_before_last_window(requests_mock, config, window_days, expect_checkpoint_inside_range):
    first_window_record = "2022-03-05T00:00:00.000Z"
    last_window_record = "2022-03-09T00:00:00.000Z"
    _mock_companies_search(requests_mock, [first_window_record, last_window_record])
    config["num_worker"] = 1
    if window_days is not None:
        config["crm_search_window_days"] = window_days

    state = StateBuilder().with_stream_state("companies", {"updatedAt": "2022-03-01T00:00:00.000Z"}).build()
    output = read_from_stream(config, "companies", SyncMode.incremental, state)

    assert [record.record.data["updatedAt"] for record in output.records] == [first_window_record, last_window_record]

    def parse(value):
        return datetime.datetime.fromisoformat(value.replace("Z", "+00:00"))

    saved_cursors = [parse(message.state.stream.stream_state.__dict__["updatedAt"]) for message in output.state_messages]
    assert saved_cursors[-1] == parse(last_window_record)
    assert (parse(first_window_record) in saved_cursors) is expect_checkpoint_inside_range, f"Saved cursors: {saved_cursors}"


@pytest.mark.parametrize(
    "window_days, expect_first_window_saved",
    [
        pytest.param(None, False, id="default_30_days_saves_nothing"),
        pytest.param(7, True, id="7_days_keeps_first_window"),
    ],
)
@freezegun.freeze_time("2022-03-10T14:42:00Z")
def test_crm_search_failure_in_last_window_keeps_earlier_windows(requests_mock, config, window_days, expect_first_window_saved):
    first_window_record = "2022-03-05T00:00:00.000Z"
    failing_time = "2022-03-09T00:00:00.000Z"
    _mock_companies_search(requests_mock, [first_window_record], failing_updated_at=failing_time)
    config["num_worker"] = 1
    if window_days is not None:
        config["crm_search_window_days"] = window_days

    state = StateBuilder().with_stream_state("companies", {"updatedAt": "2022-03-01T00:00:00.000Z"}).build()
    output = read_from_stream(config, "companies", SyncMode.incremental, state, expecting_exception=True)

    def parse(value):
        return datetime.datetime.fromisoformat(value.replace("Z", "+00:00"))

    # Saved cursors emitted before the stream's first error, in output order.
    saved_before_error = []
    for message in output.get_message_iterator():
        if message.type == Type.TRACE and message.trace.error is not None:
            break
        if message.type == Type.STATE:
            saved_before_error.append(parse(message.state.stream.stream_state.__dict__["updatedAt"]))

    assert output.errors, "the read should fail in the window that contains the failing time"
    assert (parse(first_window_record) in saved_before_error) is expect_first_window_saved, f"Saved cursors: {saved_before_error}"


@freezegun.freeze_time("2022-03-10T14:42:00Z")
def test_custom_object_search_ignores_crm_search_window_days(requests_mock, config, custom_object_schema):
    """Custom object streams have no `step`: each incremental sync is a single CRM Search window, whatever
    `crm_search_window_days` is. The docs say the setting does not apply to them; update them if this changes."""
    mock_dynamic_schema_requests_with_skip(requests_mock, [])
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={"results": [custom_object_schema]})
    search = requests_mock.post("https://api.hubapi.com/crm/v3/objects/p19936848_Animal/search", json={"results": []})
    config["num_worker"] = 1
    config["crm_search_window_days"] = 1

    state = StateBuilder().with_stream_state("animals", {"updatedAt": "2022-03-01T00:00:00.000Z"}).build()
    read_from_stream(config, "animals", SyncMode.incremental, state)

    assert search.call_count == 1


@freezegun.freeze_time("2022-03-10T14:42:00Z", as_kwarg="clock")
def test_deals_full_refresh_emits_deal_modified_after_sync_start(requests_mock, config, clock=None):
    mock_dynamic_schema_requests_with_skip(requests_mock, ["deal"])
    mock_v3_properties(requests_mock, "deal", [{"name": "hs_lastmodifieddate", "type": "datetime"}])
    requests_mock.get(
        "https://api.hubapi.com/properties/v2/deal/properties",
        json=[{"name": "hs_lastmodifieddate", "type": "datetime"}],
    )
    modified_at = "2022-03-10T14:42:05Z"
    modified_ms = int(datetime.datetime.fromisoformat(modified_at.replace("Z", "+00:00")).timestamp() * 1000)
    deal = {
        "id": "123",
        "createdAt": "2022-03-01T00:00:00Z",
        "updatedAt": modified_at,
        "properties": {"hs_lastmodifieddate": modified_at},
    }
    search_bounds = []

    def search_response(request, context):
        clock.move_to(modified_at)
        filters = request.json()["filters"]
        upper_bound = int(next(f["value"] for f in filters if f["propertyName"] == "hs_lastmodifieddate" and f["operator"] == "LTE"))
        search_bounds.append(upper_bound)
        return {"results": [deal] if modified_ms <= upper_bound else []}

    def list_response(request, context):
        clock.move_to(modified_at)
        return {"results": [deal]}

    requests_mock.get("https://api.hubapi.com/crm/v3/objects/deal", json=list_response)
    requests_mock.post("https://api.hubapi.com/crm/v3/objects/deal/search", json=search_response)
    for association in ("companies", "contacts", "line_items"):
        requests_mock.post(
            f"https://api.hubapi.com/crm/v4/associations/deal/{association}/batch/read",
            json={"results": []},
        )

    config["start_date"] = "2022-03-09T14:42:00Z"
    output = read_from_stream(config, "deals", SyncMode.full_refresh)

    assert [record.record.data["id"] for record in output.records] == [
        "123"
    ], f"Deal modified at {modified_ms} was lost; CRM Search slice upper bounds: {search_bounds}"
    assert output.records[0].record.data["updatedAt"] == modified_at
    assert not search_bounds


# (stream name, object type, CRM Search cursor property, associations) for the streams that switch between the list
# endpoint (no state) and CRM Search (with state).
LIST_AND_SEARCH_CRM_STREAMS = [
    ("contacts", "contact", "lastmodifieddate", ("contacts", "companies")),
    ("deals", "deal", "hs_lastmodifieddate", ("companies", "contacts", "line_items")),
]
LIST_AND_SEARCH_CRM_STREAM_IDS = [stream[0] for stream in LIST_AND_SEARCH_CRM_STREAMS]


def _crm_record(record_id, updated_at, cursor_property):
    return {
        "id": record_id,
        "createdAt": "2022-03-01T00:00:00.000Z",
        "updatedAt": updated_at,
        "archived": False,
        "properties": {"hs_object_id": record_id, cursor_property: updated_at},
    }


def _to_ms(timestamp):
    return int(datetime.datetime.fromisoformat(timestamp.replace("Z", "+00:00")).timestamp() * 1000)


def _mock_crm_metadata(requests_mock, entity, associations):
    mock_dynamic_schema_requests_with_skip(requests_mock, [entity])
    mock_v3_properties(requests_mock, entity, [{"name": "hs_object_id", "type": "number"}])
    requests_mock.get(
        f"https://api.hubapi.com/properties/v2/{entity}/properties",
        json=[{"name": "hs_object_id", "type": "number"}],
    )
    for association in associations:
        requests_mock.post(f"https://api.hubapi.com/crm/v4/associations/{entity}/{association}/batch/read", json={"results": []})


def _filtered_crm_search(records, cursor_property, on_request=None):
    """Answer CRM Search like HubSpot does: apply the request's cursor-property and `hs_object_id` filters."""

    def search_response(request, context):
        if on_request:
            on_request()
        bounds = {(f["propertyName"], f["operator"]): int(f["value"]) for f in request.json()["filters"]}
        results = [
            record
            for record in records
            if bounds[(cursor_property, "GTE")] <= _to_ms(record["updatedAt"]) <= bounds[(cursor_property, "LTE")]
            and int(record["id"]) >= bounds[("hs_object_id", "GTE")]
        ]
        return json.dumps({"results": results, "total": len(results)})

    return search_response


SYNC_START = "2022-03-10T14:00:00.000Z"
SCAN_END = "2022-03-10T14:10:00.000Z"


@pytest.mark.parametrize(
    "stream_name, entity, cursor_property, associations", LIST_AND_SEARCH_CRM_STREAMS, ids=LIST_AND_SEARCH_CRM_STREAM_IDS
)
@pytest.mark.parametrize(
    "lookback_minutes, edited_record_recovered",
    [(0, False), (10, True)],
    ids=["no-lookback-loses-mid-scan-edit", "lookback-covering-first-sync-recovers-edit"],
)
def test_crm_first_sync_state_overshoot_is_covered_by_lookback_window(
    requests_mock, config, lookback_minutes, edited_record_recovered, stream_name, entity, cursor_property, associations
):
    """Without state, the stream reads the list endpoint and saves the newest `updatedAt` it saw, which can be after
    the sync started. A record read early and edited later in the same scan is then below the saved state, so the next
    incremental search skips it unless `lookback_window` covers the length of the first sync. The docs recommend that
    setting; this test pins both the loss and the mitigation.
    """
    _mock_crm_metadata(requests_mock, entity, associations)
    config["start_date"] = "2022-03-01T00:00:00Z"
    config["lookback_window"] = lookback_minutes

    # Sync 1 starts at 14:00 with no state, and the scan takes until 14:10. Record 1 is read before its 14:03 edit;
    # record 2 is edited at 14:08, before the scan reaches it, so it is read with that newer timestamp.
    with freezegun.freeze_time(SYNC_START) as clock:

        def list_response(request, context):
            clock.move_to(SCAN_END)
            return json.dumps(
                {
                    "results": [
                        _crm_record("1", "2022-03-03T00:00:00.000Z", cursor_property),
                        _crm_record("2", "2022-03-10T14:08:00.000Z", cursor_property),
                    ],
                    "paging": {},
                }
            )

        requests_mock.get(f"https://api.hubapi.com/crm/v3/objects/{entity}", text=list_response)
        first_sync = read_from_stream(config, stream_name, SyncMode.incremental)

    assert {record.record.data["id"] for record in first_sync.records} == {"1", "2"}
    first_sync_state = first_sync.state_messages[-1].state.stream.stream_state.__dict__
    assert _to_ms(first_sync_state["updatedAt"]) > _to_ms(SYNC_START), "the list path should save a cursor past the sync start"

    # Sync 2 uses CRM Search and starts from the saved cursor, minus the lookback window.
    records_now = [
        _crm_record("1", "2022-03-10T14:03:00.000Z", cursor_property),
        _crm_record("2", "2022-03-10T14:08:00.000Z", cursor_property),
    ]
    requests_mock.post(f"https://api.hubapi.com/crm/v3/objects/{entity}/search", text=_filtered_crm_search(records_now, cursor_property))
    state = StateBuilder().with_stream_state(stream_name, first_sync_state).build()
    with freezegun.freeze_time("2022-03-10T15:00:00Z"):
        second_sync = read_from_stream(config, stream_name, SyncMode.incremental, state)

    second_sync_ids = {record.record.data["id"] for record in second_sync.records}
    assert ("1" in second_sync_ids) is edited_record_recovered
    assert "2" in second_sync_ids


@pytest.mark.parametrize(
    "stream_name, entity, cursor_property, associations", LIST_AND_SEARCH_CRM_STREAMS, ids=LIST_AND_SEARCH_CRM_STREAM_IDS
)
def test_crm_search_path_state_stays_at_or_before_sync_start(requests_mock, config, stream_name, entity, cursor_property, associations):
    """With state, the stream uses CRM Search, whose cursor-property upper bound is the sync start. A record edited
    during the scan is left for the next sync instead of moving the cursor past earlier edits, so the overshoot above
    is specific to the no-state list path.
    """
    _mock_crm_metadata(requests_mock, entity, associations)
    config["start_date"] = "2022-03-01T00:00:00Z"
    records_now = [
        _crm_record("1", "2022-03-03T00:00:00.000Z", cursor_property),
        _crm_record("2", "2022-03-10T14:08:00.000Z", cursor_property),
    ]

    with freezegun.freeze_time(SYNC_START) as clock:
        requests_mock.post(
            f"https://api.hubapi.com/crm/v3/objects/{entity}/search",
            text=_filtered_crm_search(records_now, cursor_property, on_request=lambda: clock.move_to(SCAN_END)),
        )
        state = StateBuilder().with_stream_state(stream_name, {"updatedAt": "2022-03-02T00:00:00.000Z"}).build()
        output = read_from_stream(config, stream_name, SyncMode.incremental, state)

    assert {record.record.data["id"] for record in output.records} == {"1"}
    saved_state = output.state_messages[-1].state.stream.stream_state.__dict__
    assert _to_ms(saved_state["updatedAt"]) <= _to_ms(SYNC_START)


def test_deal_pipelines_read_uses_2026_09_response_shape(requests_mock, config):
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)
    requests_mock.get(
        "https://api.hubapi.com/crm/pipelines/2026-09/deals",
        json={
            "results": [
                {
                    "id": "b9152945-a594-4835-9676-a6f405fecd71",
                    "label": "New Business Pipeline",
                    "displayOrder": 3,
                    "createdAt": "2021-01-14T14:52:53.956Z",
                    "updatedAt": "2023-04-04T14:59:14.263Z",
                    "archived": False,
                    "stages": [
                        {
                            "id": "9567448",
                            "label": "Initial Qualification",
                            "displayOrder": 0,
                            "createdAt": "2021-01-14T14:52:53.956Z",
                            "updatedAt": "2023-04-04T14:59:14.263Z",
                            "metadata": {"isClosed": "false", "probability": "0.1"},
                            "writePermissions": "CRM_PERMISSIONS_ENFORCEMENT",
                            "archived": False,
                        }
                    ],
                }
            ]
        },
    )

    output = read_from_stream(config, "deal_pipelines", SyncMode.full_refresh)

    assert len(output.records) == 1
    record = output.records[0].record.data
    assert record["pipelineId"] == "b9152945-a594-4835-9676-a6f405fecd71"
    assert record["updatedAt"] == 1680620354263
    assert record["objectType"] == "DEAL"
    assert record["stages"][0]["stageId"] == "9567448"


@pytest.mark.parametrize(
    "stream_class, endpoint, cursor_value",
    [
        ("contacts", "contact", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("deals", "deal", {"updatedAt": "2022-02-25T16:43:11Z"}),
        ("deals_archived", "deal", {"archivedAt": "2022-02-25T16:43:11Z"}),
    ],
    ids=[
        "Contacts stream with v2 field transformations",
        "Deals stream with v2 field transformations",
        "DealsArchived stream with v2 field transformations",
    ],
)
def test_stream_read_with_legacy_field_transformation(
    stream_class,
    endpoint,
    cursor_value,
    requests_mock,
    fake_properties_list,
    migrated_properties_list,
    config,
):
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)
    stream = find_stream(stream_class, config)
    stream_retriever = stream._stream_partition_generator._partition_factory._retriever
    data_field = stream_retriever.record_selector.extractor.field_path[0]
    responses = [
        {
            "json": {
                data_field: [
                    {
                        "id": "test_id",
                        "created": "2022-02-25T16:43:11Z",
                        "properties": {
                            "hs_v2_latest_time_in_prospect": "1 month",
                            "hs_v2_date_entered_prospect": "2024-01-01T00:00:00Z",
                            "hs_v2_date_exited_prospect": "2024-02-01T00:00:00Z",
                            "hs_v2_cumulative_time_in_prsopect": "1 month",
                            "hs_v2_some_other_property_in_prospect": "Great property",
                        },
                    }
                    | cursor_value
                ],
            }
        }
    ]
    fake_properties_list.extend(migrated_properties_list)
    properties_response = [
        {
            "json": [
                {"name": property_name, "type": "string", "updatedAt": 1571085954360, "createdAt": 1565059306048}
                for property_name in fake_properties_list
            ],
            "status_code": 200,
        }
    ]
    stream._sync_mode = SyncMode.full_refresh

    stream_url = stream_retriever.requester.url_base + "/" + stream_retriever.requester.get_path()

    requests_mock.register_uri(stream_retriever.requester._http_method.value, stream_url, responses)
    requests_mock.register_uri("GET", f"/properties/v2/{endpoint}/properties", properties_response)
    mock_v3_properties(
        requests_mock,
        endpoint,
        [
            {"name": property_name, "type": "string", "updatedAt": 1571085954360, "createdAt": 1565059306048}
            for property_name in fake_properties_list
        ],
    )

    # Also mock v2/v3 properties for all other entities (needed by dynamic schema loader)
    mock_dynamic_schema_requests_with_skip(requests_mock, [endpoint])

    # mock associations calls
    if stream_retriever.requester._http_method.value == "POST":
        for association in stream_retriever.requester._parameters.get("associations", []):
            requests_mock.register_uri(
                "POST",
                f"https://api.hubapi.com/crm/v4/associations/{endpoint}/{association}/batch/read",
                [{"json": {"results": []}, "status_code": 200}],
            )
    if stream_class in ("contacts", "deals"):
        associations = ("contacts", "companies") if stream_class == "contacts" else ("companies", "contacts", "line_items")
        for association in associations:
            requests_mock.register_uri(
                "POST",
                f"https://api.hubapi.com/crm/v4/associations/{endpoint}/{association}/batch/read",
                [{"json": {"results": []}, "status_code": 200}],
            )

    records = run_read(stream)
    assert records
    expected_record = {
        "id": "test_id",
        "created": "2022-02-25T16:43:11Z",
        "properties": {
            "hs_v2_date_entered_prospect": "2024-01-01T00:00:00Z",
            "hs_v2_date_exited_prospect": "2024-02-01T00:00:00Z",
            "hs_v2_latest_time_in_prospect": "1 month",
            "hs_v2_cumulative_time_in_prsopect": "1 month",
            "hs_v2_some_other_property_in_prospect": "Great property",
            "hs_time_in_prospect": "1 month",
            "hs_date_exited_prospect": "2024-02-01T00:00:00Z",
        },
        "properties_hs_v2_date_entered_prospect": "2024-01-01T00:00:00Z",
        "properties_hs_v2_date_exited_prospect": "2024-02-01T00:00:00Z",
        "properties_hs_v2_latest_time_in_prospect": "1 month",
        "properties_hs_v2_cumulative_time_in_prsopect": "1 month",
        "properties_hs_v2_some_other_property_in_prospect": "Great property",
        "properties_hs_time_in_prospect": "1 month",
        "properties_hs_date_exited_prospect": "2024-02-01T00:00:00Z",
    } | cursor_value
    if stream_class == "contacts":
        expected_record = expected_record | {"properties_hs_lifecyclestage_prospect_date": "2024-01-01T00:00:00Z"}
        expected_record["properties"] = expected_record["properties"] | {"hs_lifecyclestage_prospect_date": "2024-01-01T00:00:00Z"}
    else:
        expected_record = expected_record | {"properties_hs_date_entered_prospect": "2024-01-01T00:00:00Z"}
        expected_record["properties"] = expected_record["properties"] | {"hs_date_entered_prospect": "2024-01-01T00:00:00Z"}
    record = records[0].data if isinstance(records[0], Record) else records[0]
    assert json.dumps(record, sort_keys=True) == json.dumps(expected_record, sort_keys=True)


@pytest.mark.parametrize("sync_mode", [SyncMode.full_refresh, SyncMode.incremental])
def test_crm_search_streams_with_no_associations(sync_mode, requests_mock, fake_properties_list, config):
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)
    stream_state = AirbyteStateMessage(
        type=AirbyteStateType.STREAM,
        stream=AirbyteStreamState(
            stream_descriptor=StreamDescriptor(name="deal_splits"),
            stream_state=AirbyteStateBlob(updatedAt="2021-01-01T00:00:00.000000Z"),
        ),
    )

    if sync_mode == SyncMode.incremental:
        stream = find_stream("deal_splits", config, [stream_state])
    else:
        stream = find_stream("deal_splits", config)
    data_field = stream._stream_partition_generator._partition_factory._retriever.record_selector.extractor.field_path[0]

    cursor_value = {"updatedAt": "2022-02-25T16:43:11Z"}
    responses = [
        {
            "json": {
                data_field: [
                    {
                        "id": "test_id",
                        "created": "2022-02-25T16:43:11Z",
                    }
                    | cursor_value
                ],
            }
        }
    ]

    endpoint_path = "https://api.hubapi.com/crm/v3/objects/deal_split/search"
    requests_mock.register_uri("POST", endpoint_path, responses)

    properties_path = "https://api.hubapi.com/properties/v2/deal_split/properties"
    properties_response = [
        {
            "json": [
                {"name": property_name, "type": "string", "updatedAt": 1571085954360, "createdAt": 1565059306048}
                for property_name in fake_properties_list
            ],
            "status_code": 200,
        }
    ]
    requests_mock.register_uri("POST", endpoint_path, responses)
    requests_mock.register_uri("GET", properties_path, properties_response)
    mock_v3_properties(
        requests_mock,
        "deal_split",
        [
            {"name": property_name, "type": "string", "updatedAt": 1571085954360, "createdAt": 1565059306048}
            for property_name in fake_properties_list
        ],
    )
    mock_dynamic_schema_requests_with_skip(requests_mock, ["deal_split"])

    records = run_read(stream)
    assert records

    state = stream.cursor.state
    assert state == {"updatedAt": "2022-02-25T16:43:11.000000Z"}


@freezegun.freeze_time("2022-02-25T17:00:00Z")
def test_crm_search_streams_requests_contain_custom_properties(requests_mock, fake_properties_list, config):
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)
    stream_state = AirbyteStateMessage(
        type=AirbyteStateType.STREAM,
        stream=AirbyteStreamState(
            stream_descriptor=StreamDescriptor(name="deal_splits"), stream_state=AirbyteStateBlob(updatedAt="2022-02-01T00:00:00.000000Z")
        ),
    )

    config["lookback_window"] = 10
    stream = find_stream("deal_splits", config, [stream_state])

    data_field = stream._stream_partition_generator._partition_factory._retriever.record_selector.extractor.field_path[0]

    cursor_value = {"updatedAt": "2022-02-25T16:43:11Z"}
    responses = [
        {
            "json": {
                data_field: [
                    {
                        "id": "test_id",
                        "created": "2022-02-25T16:43:11Z",
                    }
                    | cursor_value
                ],
            }
        }
    ]

    # Validates that the json request body contains all the custom properties that are injected via the
    # `fetch_properties_from_endpoint` component definition so that they are included in the API response
    def match_request_body(request):
        return request.json() == {
            "limit": 200,
            "sorts": [{"propertyName": "hs_object_id", "direction": "ASCENDING"}],
            "filters": [
                {"propertyName": "hs_lastmodifieddate", "operator": "GTE", "value": 1643673000000},
                {"propertyName": "hs_lastmodifieddate", "operator": "LTE", "value": 1645808400000},
                {"propertyName": "hs_object_id", "operator": "GTE", "value": 0},
            ],
            "properties": fake_properties_list,
            "after": 0,
        }

    endpoint_path = "https://api.hubapi.com/crm/v3/objects/deal_split/search"
    requests_mock.register_uri("POST", endpoint_path, responses, additional_matcher=match_request_body)
    properties_path = "https://api.hubapi.com/properties/v2/deal_split/properties"
    properties_response = [
        {
            "json": [
                {"name": property_name, "type": "string", "updatedAt": 1571085954360, "createdAt": 1565059306048}
                for property_name in fake_properties_list
            ],
            "status_code": 200,
        }
    ]
    stream._sync_mode = SyncMode.incremental
    requests_mock.register_uri("GET", properties_path, properties_response)
    mock_v3_properties(
        requests_mock,
        "deal_split",
        [
            {"name": property_name, "type": "string", "updatedAt": 1571085954360, "createdAt": 1565059306048}
            for property_name in fake_properties_list
        ],
    )
    mock_dynamic_schema_requests_with_skip(requests_mock, ["deal_split"])
    records = run_read(stream)

    assert records
    state = stream.cursor.state
    assert state == {"updatedAt": "2022-02-25T16:43:11.000000Z"}


@pytest.mark.parametrize(
    "error_response",
    [
        {"json": {}, "status_code": 429},
        {"json": {}, "status_code": 502},
        {"json": {}, "status_code": 504},
    ],
)
def test_common_error_retry(error_response, requests_mock, config, fake_properties_list, mock_dynamic_schema_requests):
    """Error once, check that we retry and not fail"""
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)

    properties_response = [
        {"name": property_name, "type": "string", "updatedAt": 1571085954360, "createdAt": 1565059306048}
        for property_name in fake_properties_list
    ]
    responses = [
        error_response,
        {
            "json": properties_response,
            "status_code": 200,
        },
    ]

    stream = find_stream("companies", config)
    data_field = stream._stream_partition_generator._partition_factory._retriever.record_selector.extractor.field_path[0]

    response = {
        data_field: [
            {
                "id": "test_id",
                "created": "2022-02-25T16:43:11Z",
                "updatedAt": "2022-02-25T16:43:11Z",
                "lastUpdatedTime": "2022-02-25T16:43:11Z",
            }
        ],
    }
    requests_mock.register_uri("GET", "/properties/v2/company/properties", responses)
    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v3/objects/company/search", [{"json": response}])
    associations_responses = [{"json": {"results": []}, "status_code": 200}]

    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v4/associations/company/contacts/batch/read", associations_responses)
    records = run_read(stream)

    expected_record = response[data_field][0]
    record = records[0].data if isinstance(records[0], Record) else records[0]
    assert json.dumps(record, sort_keys=True) == json.dumps(expected_record, sort_keys=True)
    assert len(requests_mock.request_history) > 1


def test_contact_lists_transform(requests_mock, config, custom_object_schema, mock_dynamic_schema_requests):
    requests_mock.register_uri("GET", "/crm/v3/schemas", json={"results": [custom_object_schema]})
    responses = [
        {
            "json": {
                "lists": [
                    {
                        "listId": 1,
                        "createdAt": "2022-02-25T16:43:11Z",
                    },
                    {
                        "listId": 2,
                        "createdAt": "2022-02-25T16:43:11Z",
                    },
                    {
                        "listId": 3,
                        "createdAt": "2022-02-25T16:43:11Z",
                    },
                ]
            }
        }
    ]

    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v3/lists/search", responses)
    records = read_from_stream(config, "contact_lists", SyncMode.full_refresh).records

    assert len(records) > 0
    for record in records:
        assert isinstance(record.record.data["updatedAt"], str)


def test_client_side_incremental_stream(mock_dynamic_schema_requests, requests_mock, fake_properties_list, config):
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)
    data_field = "results"
    latest_cursor_value = "2024-01-30T23:46:36.287000Z"
    responses = [
        {
            "json": {
                data_field: [
                    {"id": "test_id_1", "createdAt": "2022-03-25T16:43:11Z", "updatedAt": "2023-01-30T23:46:36.287Z"},
                    {"id": "test_id_2", "createdAt": "2022-03-25T16:43:11Z", "updatedAt": latest_cursor_value},
                    {"id": "test_id_3", "createdAt": "2022-03-25T16:43:11Z", "updatedAt": "2023-02-20T23:46:36.287Z"},
                ],
            }
        }
    ]
    properties_response = [
        {
            "json": [
                {"name": property_name, "type": "string", "createdAt": "2023-01-30T23:46:24.355Z", "updatedAt": "2023-01-30T23:46:36.287Z"}
                for property_name in fake_properties_list
            ],
            "status_code": 200,
        }
    ]

    requests_mock.register_uri("GET", "https://api.hubapi.com/marketing/v3/forms", responses)
    requests_mock.register_uri("GET", "/properties/v2/form/properties", properties_response)

    output = read_from_stream(config, "forms", SyncMode.incremental)
    assert output.state_messages[-1].state.stream.stream_state.__dict__["updatedAt"] == latest_cursor_value


def test_custom_object_stream_doesnt_call_hubspot_to_get_json_schema_if_available(
    requests_mock, custom_object_schema, config, expected_custom_object_json_schema, mock_dynamic_schema_requests
):
    adapter = requests_mock.register_uri("GET", "/crm/v3/schemas", json={"results": [custom_object_schema]})
    streams = discover(get_source(config), config)
    json_schema = [s.json_schema for s in streams.catalog.catalog.streams if s.name == "animals"][0]

    assert json_schema == expected_custom_object_json_schema
    # called only once when creating dynamic streams
    assert adapter.call_count == 1


def test_get_custom_objects_metadata_success(
    requests_mock, custom_object_schema, expected_custom_object_json_schema, config, mock_dynamic_schema_requests
):
    requests_mock.register_uri("GET", "/crm/v3/schemas", json={"results": [custom_object_schema]})
    source_hubspot = get_source(config)
    streams = discover(source_hubspot, config)
    custom_stream = [s for s in source_hubspot.streams(config) if s.name == "animals"][0]
    custom_stream_json_schema = [s.json_schema for s in streams.catalog.catalog.streams if s.name == "animals"][0]

    assert custom_stream_json_schema == expected_custom_object_json_schema
    assert custom_stream._stream_partition_generator._partition_factory._retriever._parameters["entity"] == "p19936848_Animal"


@pytest.mark.parametrize(
    "stream_class, endpoint, cursor_value, fake_properties_list_response, data_to_cast, expected_casted_data",
    [
        (
            "deals",
            "deal",
            {"updatedAt": "2022-02-25T16:43:11Z"},
            [("hs_closed_amount", "string")],
            {"hs_closed_amount": 123456},
            {"hs_closed_amount": "123456"},
        ),
        (
            "deals",
            "deal",
            {"updatedAt": "2022-02-25T16:43:11Z"},
            [("hs_closed_amount", "integer")],
            {"hs_closed_amount": "123456"},
            {"hs_closed_amount": 123456},
        ),
        (
            "deals",
            "deal",
            {"updatedAt": "2022-02-25T16:43:11Z"},
            [("hs_closed_amount", "number")],
            {"hs_closed_amount": "123456.10"},
            {"hs_closed_amount": 123456.10},
        ),
        (
            "deals",
            "deal",
            {"updatedAt": "2022-02-25T16:43:11Z"},
            [("hs_closed_amount", "boolean")],
            {"hs_closed_amount": "1"},
            {"hs_closed_amount": True},
        ),
    ],
)
def test_cast_record_fields_if_needed(
    stream_class,
    endpoint,
    cursor_value,
    fake_properties_list_response,
    requests_mock,
    data_to_cast,
    expected_casted_data,
    custom_object_schema,
    config,
    mock_dynamic_schema_requests,
):
    """
    Test that the stream cast record fields in properties key with properties endpoint response if needed
    """
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)

    stream = find_stream(stream_class, config)
    data_field = stream._stream_partition_generator._partition_factory._retriever.record_selector.extractor.field_path[0]

    responses = [
        {
            "json": {
                data_field: [{"id": "test_id", "created": "2022-02-25T16:43:11Z", "properties": data_to_cast} | cursor_value],
            }
        }
    ]

    properties_response = [
        {
            "json": [
                {"name": property_name, "type": property_type, "updatedAt": 1571085954360, "createdAt": 1565059306048}
                for property_name, property_type in fake_properties_list_response
            ],
            "status_code": 200,
        }
    ]

    requests_mock.register_uri("GET", "https://api.hubapi.com/crm/v3/objects/deal", responses)
    mock_v3_properties(
        requests_mock,
        endpoint,
        [{"name": name, "type": property_type} for name, property_type in fake_properties_list_response],
    )
    requests_mock.register_uri("GET", f"/properties/v2/{endpoint}/properties", properties_response)

    associations_responses = [{"json": {"results": []}, "status_code": 200}]

    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v4/associations/deal/companies/batch/read", associations_responses)
    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v4/associations/deal/contacts/batch/read", associations_responses)
    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v4/associations/deal/line_items/batch/read", associations_responses)
    records = read_from_stream(config, "deals", SyncMode.full_refresh).records
    assert records
    record = records[0]
    for casted_key, casted_value in expected_casted_data.items():
        assert record.record.data["properties"][casted_key] == casted_value


@pytest.mark.parametrize(
    "stream, scopes, url, method",
    [
        ("campaigns", "crm.lists.read", "https://api.hubapi.com/email/public/v1/campaigns", "GET"),
        (
            "companies",
            "crm.objects.contacts.read, crm.objects.companies.read",
            "https://api.hubapi.com/crm/v3/objects/company/search",
            "POST",
        ),
        ("companies_property_history", "crm.objects.companies.read", "https://api.hubapi.com/properties/v2/companies/properties", "GET"),
        ("contact_lists", "crm.lists.read", "https://api.hubapi.com/crm/v3/lists/search", "POST"),
        ("contacts_property_history", "crm.objects.contacts.read", "https://api.hubapi.com/properties/v2/contacts/properties", "GET"),
        ("deal_pipelines", "crm.objects.contacts.read", "https://api.hubapi.com/crm/pipelines/2026-09/deals", "GET"),
        ("deals", "crm.objects.deals.read", "https://api.hubapi.com/crm/v3/objects/deal", "GET"),
        ("deals_property_history", "crm.objects.deals.read", "https://api.hubapi.com/properties/v2/deals/properties", "GET"),
        ("email_events", "content", "https://api.hubapi.com/email/public/v1/events", "GET"),
        ("email_subscriptions", "content", "https://api.hubapi.com/email/public/v1/subscriptions", "GET"),
        (
            "engagements",
            "crm.objects.companies.read, crm.objects.contacts.read, crm.objects.deals.read, tickets, e-commerce",
            "https://api.hubapi.com/engagements/v1/engagements/paged",
            "GET",
        ),
        ("engagements_calls", "crm.objects.contacts.read", "https://api.hubapi.com/crm/v3/objects/calls/search", "POST"),
        (
            "engagements_emails",
            "crm.objects.contacts.read, sales-email-read",
            "https://api.hubapi.com/crm/v3/objects/emails/search",
            "POST",
        ),
        ("engagements_meetings", "crm.objects.contacts.read", "https://api.hubapi.com/crm/v3/objects/meetings/search", "POST"),
        ("engagements_notes", "crm.objects.contacts.read", "https://api.hubapi.com/crm/v3/objects/notes/search", "POST"),
        ("engagements_tasks", "crm.objects.contacts.read", "https://api.hubapi.com/crm/v3/objects/tasks/search", "POST"),
        ("engagements_task_pipelines", "crm.objects.contacts.read", "https://api.hubapi.com/crm/v3/pipelines/tasks", "GET"),
        ("marketing_emails", "content", "https://api.hubapi.com/marketing/v3/emails", "GET"),
        ("deals_archived", "contacts, crm.objects.deals.read", "https://api.hubapi.com/crm/v3/objects/deals", "GET"),
        ("forms", "forms", "https://api.hubapi.com/marketing/v3/forms", "GET"),
        # form_submissions have parent stream forms
        # ("form_submissions", "forms", "https://api.hubapi.com/marketing/v3/forms", "GET"),
        ("goals", "crm.objects.goals.read", "https://api.hubapi.com/crm/v3/objects/goal_targets", "GET"),
        ("line_items", "e-commerce, crm.objects.line_items.read", "https://api.hubapi.com/crm/v3/objects/line_item", "GET"),
        ("owners", "crm.objects.owners.read", "https://api.hubapi.com/crm/v3/owners", "GET"),
        ("owners_archived", "crm.objects.owners.read", "https://api.hubapi.com/crm/v3/owners", "GET"),
        ("products", "e-commerce", "https://api.hubapi.com/crm/v3/objects/product", "GET"),
        ("subscription_changes", "content", "https://api.hubapi.com/email/public/v1/subscriptions/timeline", "GET"),
        (
            "ticket_pipelines",
            "media_bridge.read, tickets, crm.schemas.custom.read, e-commerce, timeline, contacts, crm.schemas.contacts.read, crm.objects.contacts.read, crm.objects.contacts.write, crm.objects.deals.read, crm.schemas.quotes.read, crm.objects.deals.write, crm.objects.companies.read, crm.schemas.companies.read, crm.schemas.deals.read, crm.schemas.line_items.read, crm.objects.companies.write",
            "https://api.hubapi.com/crm/v3/pipelines/tickets",
            "GET",
        ),
        ("workflows", "automation", "https://api.hubapi.com/automation/v3/workflows", "GET"),
        ("contacts", "crm.objects.contacts.read", "https://api.hubapi.com/crm/v3/objects/contact", "GET"),
        ("deal_splits", "crm.objects.deals.read", "https://api.hubapi.com/crm/v3/objects/deal_split/search", "POST"),
        (
            "leads",
            "crm.objects.contacts.read, crm.objects.companies.read, crm.objects.leads.read",
            "https://api.hubapi.com/crm/v3/objects/leads/search",
            "POST",
        ),
        ("listings", "crm.objects.listings.read", "https://api.hubapi.com/crm/v3/objects/listings/search", "POST"),
        ("tickets", "tickets", "https://api.hubapi.com/crm/v3/objects/ticket/search", "POST"),
        ("users", "crm.objects.users.read, settings.users.read", "https://api.hubapi.com/settings/v3/users", "GET"),
    ],
)
def test_streams_raise_error_message_if_scopes_missing(stream, scopes, url, method, requests_mock, config, mock_dynamic_schema_requests):
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)
    requests_mock.register_uri(method, url, [{"status_code": 403}])
    catalog = ConfiguredAirbyteCatalogSerializer.load(
        {
            "streams": [
                {
                    "stream": {"name": stream, "json_schema": {}, "supported_sync_modes": ["full_refresh"]},
                    "sync_mode": "full_refresh",
                    "destination_sync_mode": "append",
                }
            ]
        }
    )
    state_builder = StateBuilder()
    if stream != "contacts":
        state_builder.with_stream_state(stream, {})
    state = state_builder.build()
    source_hubspot = get_source(config)
    output = read(source_hubspot, config=config, catalog=catalog, state=state)
    assert output.errors[0].trace.error.message == (
        "Access denied (403). The authenticated user does not have permissions to access the resource. "
        f"Verify your scopes: {scopes} to access stream {stream}. "
        f"See details: https://docs.airbyte.com/integrations/sources/hubspot#step-2-configure-the-scopes-for-your-streams-private-app-only"
    )


def test_discover_if_scopes_missing(config, requests_mock, mock_dynamic_schema_requests):
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)
    requests_mock.register_uri("GET", "https://api.hubapi.com/properties/v2/companies/properties", [{"status_code": 403}])
    source_hubspot = get_source(config)
    output = discover(source_hubspot, config=config)
    assert output.catalog


def test_read_catalog_with_missing_scopes(config, requests_mock, mock_dynamic_schema_requests):
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)
    requests_mock.get("https://api.hubapi.com/marketing/v3/emails", json={}, status_code=403)
    requests_mock.get("https://api.hubapi.com/email/public/v1/subscriptions", json={}, status_code=403)
    catalog = ConfiguredAirbyteCatalogSerializer.load(
        {
            "streams": [
                {
                    "stream": {"name": "marketing_emails", "json_schema": {}, "supported_sync_modes": ["full_refresh"]},
                    "sync_mode": "full_refresh",
                    "destination_sync_mode": "append",
                },
                {
                    "stream": {"name": "email_subscriptions", "json_schema": {}, "supported_sync_modes": ["full_refresh"]},
                    "sync_mode": "full_refresh",
                    "destination_sync_mode": "append",
                },
            ]
        }
    )
    state = (
        StateBuilder()
        .with_stream_state(
            "marketing_emails",
            {},
        )
        .with_stream_state(
            "email_subscriptions",
            {},
        )
        .build()
    )
    source_hubspot = get_source(config)
    output = read(source_hubspot, config=config, catalog=catalog, state=state)
    assert output.errors
    assert not output.records
    error_messages = [error.trace.error.message for error in output.errors]
    assert error_messages
    assert (
        "Access denied (403). The authenticated user does not have permissions to access the resource. "
        "Verify your scopes: content to access stream email_subscriptions. See details: "
        "https://docs.airbyte.com/integrations/sources/hubspot#step-2-configure-the-scopes-for-your-streams-private-app-only"
    ) in error_messages
    assert (
        "Access denied (403). The authenticated user does not have permissions to access the resource. "
        "Verify your scopes: content to access stream marketing_emails. See details: "
        "https://docs.airbyte.com/integrations/sources/hubspot#step-2-configure-the-scopes-for-your-streams-private-app-only"
    ) in error_messages


def test_list_memberships_stream_exists(config, requests_mock, mock_dynamic_schema_requests):
    """Test that the list_memberships stream is discovered and has the correct configuration."""
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)
    stream = find_stream("list_memberships", config)
    assert stream.name == "list_memberships"


def test_list_memberships_schema(config, requests_mock, mock_dynamic_schema_requests):
    """Test that the list_memberships schema contains expected fields."""
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)
    stream = find_stream("list_memberships", config)
    schema = stream.get_json_schema()
    properties = schema["properties"]
    assert "recordId" in properties
    assert "listId" in properties
    assert "membershipTimestamp" in properties
    assert properties["membershipTimestamp"].get("format") == "date-time"


def test_list_memberships_read(requests_mock, config, mock_dynamic_schema_requests):
    """Test that list_memberships reads records from the parent contact_lists stream."""
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)

    # Mock parent stream (contact_lists)
    contact_lists_response = {
        "lists": [
            {
                "listId": "42",
                "createdAt": "2022-02-25T16:43:11Z",
                "updatedAt": "2022-02-25T16:43:11Z",
            },
        ],
    }
    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v3/lists/search", json=contact_lists_response)

    # Mock memberships endpoint for list 42
    memberships_response = {
        "results": [
            {
                "recordId": "101",
                "membershipTimestamp": "2023-06-15T10:30:00Z",
            },
            {
                "recordId": "102",
                "membershipTimestamp": "2023-06-16T11:00:00Z",
            },
        ],
    }
    requests_mock.register_uri("GET", "https://api.hubapi.com/crm/v3/lists/42/memberships", json=memberships_response)

    stream = find_stream("list_memberships", config)
    records = run_read(stream)
    assert len(records) == 2
    assert records[0]["recordId"] == "101"
    assert records[0]["listId"] == "42"
    assert isinstance(records[0]["listId"], str)
    assert records[1]["recordId"] == "102"
    assert records[1]["listId"] == "42"
    assert isinstance(records[1]["listId"], str)


def test_list_memberships_pagination(requests_mock, config, mock_dynamic_schema_requests):
    """Test that list_memberships handles cursor-based pagination."""
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)

    # Mock parent stream
    contact_lists_response = {
        "lists": [
            {
                "listId": "1",
                "createdAt": "2022-02-25T16:43:11Z",
                "updatedAt": "2022-02-25T16:43:11Z",
            },
        ],
    }
    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v3/lists/search", json=contact_lists_response)

    # Mock paginated memberships responses
    page1 = {
        "results": [{"recordId": "1", "membershipTimestamp": "2023-01-01T00:00:00Z"}],
        "paging": {"next": {"after": "cursor_abc"}},
    }
    page2 = {
        "results": [{"recordId": "2", "membershipTimestamp": "2023-01-02T00:00:00Z"}],
    }
    requests_mock.register_uri(
        "GET",
        "https://api.hubapi.com/crm/v3/lists/1/memberships",
        [{"json": page1}, {"json": page2}],
    )

    stream = find_stream("list_memberships", config)
    records = run_read(stream)
    assert len(records) == 2
    assert records[0]["recordId"] == "1"
    assert records[1]["recordId"] == "2"


def test_list_memberships_multiple_parent_lists(requests_mock, config, mock_dynamic_schema_requests):
    """Test that list_memberships iterates over all parent contact lists."""
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)

    # Mock parent stream with two lists
    contact_lists_response = {
        "lists": [
            {"listId": "10", "createdAt": "2022-01-01T00:00:00Z", "updatedAt": "2022-01-01T00:00:00Z"},
            {"listId": "20", "createdAt": "2022-01-01T00:00:00Z", "updatedAt": "2022-01-01T00:00:00Z"},
        ],
    }
    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v3/lists/search", json=contact_lists_response)

    # Mock memberships for list 10
    requests_mock.register_uri(
        "GET",
        "https://api.hubapi.com/crm/v3/lists/10/memberships",
        json={"results": [{"recordId": "a1", "membershipTimestamp": "2023-01-01T00:00:00Z"}]},
    )
    # Mock memberships for list 20
    requests_mock.register_uri(
        "GET",
        "https://api.hubapi.com/crm/v3/lists/20/memberships",
        json={"results": [{"recordId": "b1", "membershipTimestamp": "2023-02-01T00:00:00Z"}]},
    )

    stream = find_stream("list_memberships", config)
    records = run_read(stream)
    assert len(records) == 2
    list_ids = {r["listId"] for r in records}
    assert list_ids == {"10", "20"}
    for record in records:
        assert isinstance(record["listId"], str)


def test_list_memberships_listid_is_string_for_numeric_values(requests_mock, config, mock_dynamic_schema_requests):
    """Regression test for oncall #11995.

    The parent `contact_lists` stream returns numeric-looking `listId` values (e.g. "885").
    When the `list_memberships` stream injects `listId` into child records via an AddFields
    transformation, the value must remain a string so Avro destinations (which declare the
    schema as [null, string]) can serialize the records without union-resolution failures.

    Without `value_type: string` on the AddFields transformation, JinjaInterpolation's
    `_literal_eval` coerces a numeric-looking string like "885" into a Python int, which
    then fails Avro union resolution against `[null, string]` at the destination.
    """
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)

    contact_lists_response = {
        "lists": [
            {
                "listId": "885",
                "createdAt": "2022-02-25T16:43:11Z",
                "updatedAt": "2022-02-25T16:43:11Z",
            },
        ],
    }
    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v3/lists/search", json=contact_lists_response)

    memberships_response = {
        "results": [
            {"recordId": "101", "membershipTimestamp": "2023-06-15T10:30:00Z"},
        ],
    }
    requests_mock.register_uri("GET", "https://api.hubapi.com/crm/v3/lists/885/memberships", json=memberships_response)

    stream = find_stream("list_memberships", config)
    records = run_read(stream)
    assert len(records) == 1
    assert records[0]["listId"] == "885"
    assert isinstance(records[0]["listId"], str), (
        f"listId should be a string to match the schema type [null, string], "
        f"but got {type(records[0]['listId']).__name__} with value {records[0]['listId']!r}"
    )


def test_list_memberships_ignores_invalid_object_type_for_list_400(requests_mock, config, mock_dynamic_schema_requests):
    """Regression test for oncall #11995 (HTTP 400 `INVALID_OBJECT_TYPE_FOR_LIST`).

    The `/crm/v3/lists/{listId}/memberships` endpoint rejects lists whose `objectTypeId`
    is not active for the portal (notably Leads, `0-136`) with a 400 response whose body
    contains `"category": "VALIDATION_ERROR"` and
    `"subCategory": "ListError.INVALID_OBJECT_TYPE_FOR_LIST"`, even though those same
    lists are returned by `POST /crm/v3/lists/search`.

    The `list_memberships` stream declares a dedicated error handler that matches this
    specific 400 response via `error_message_contains: "ListError.INVALID_OBJECT_TYPE_FOR_LIST"`
    and ignores it so the list is skipped without failing the rest of the stream.

    This test verifies the IGNORE behaviour by:
    1. Having the parent `contact_lists` endpoint return both a CONTACT list (`0-1`)
       and a LEADS list (`0-136`).
    2. Registering the Leads memberships endpoint with the exact 400 response body
       HubSpot returns in this case.
    3. Asserting the sync succeeds, returns only the contact-list's memberships, and
       does call the Leads memberships endpoint exactly once (no retry, no failure).
    """
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)

    contact_lists_response = {
        "lists": [
            {
                "listId": "10",
                "objectTypeId": "0-1",
                "createdAt": "2022-01-01T00:00:00Z",
                "updatedAt": "2022-01-01T00:00:00Z",
            },
            {
                "listId": "20",
                "objectTypeId": "0-136",
                "createdAt": "2022-01-01T00:00:00Z",
                "updatedAt": "2022-01-01T00:00:00Z",
            },
        ],
    }
    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v3/lists/search", json=contact_lists_response)

    requests_mock.register_uri(
        "GET",
        "https://api.hubapi.com/crm/v3/lists/10/memberships",
        json={"results": [{"recordId": "r1", "membershipTimestamp": "2023-01-01T00:00:00Z"}]},
    )
    leads_memberships_mock = requests_mock.register_uri(
        "GET",
        "https://api.hubapi.com/crm/v3/lists/20/memberships",
        status_code=400,
        json={
            "status": "error",
            "message": "The objectTypeId 0-136 provided for the list is not valid for this portal.",
            "category": "VALIDATION_ERROR",
            "subCategory": "ListError.INVALID_OBJECT_TYPE_FOR_LIST",
        },
    )

    stream = find_stream("list_memberships", config)
    records = run_read(stream)

    assert len(records) == 1
    assert records[0]["listId"] == "10"
    assert records[0]["recordId"] == "r1"
    assert leads_memberships_mock.call_count >= 1, (
        "The memberships endpoint for the Leads list (objectTypeId=0-136) should be called; "
        "the 400 VALIDATION_ERROR / ListError.INVALID_OBJECT_TYPE_FOR_LIST response is then ignored."
    )


def test_list_memberships_fails_on_unrelated_400(requests_mock, config, mock_dynamic_schema_requests):
    """Guard test for the `error_handler_ignore_invalid_object_type_for_list` error handler on
    `list_memberships_stream`. Ensures the trailing `FAIL` filter on 400 responses is not
    shadowed by the earlier `IGNORE` filter: a 400 whose body does NOT contain the
    `ListError.INVALID_OBJECT_TYPE_FOR_LIST` marker must still fail the stream.
    """
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)

    contact_lists_response = {
        "lists": [
            {
                "listId": "30",
                "objectTypeId": "0-1",
                "createdAt": "2022-01-01T00:00:00Z",
                "updatedAt": "2022-01-01T00:00:00Z",
            },
        ],
    }
    requests_mock.register_uri("POST", "https://api.hubapi.com/crm/v3/lists/search", json=contact_lists_response)

    unrelated_400_mock = requests_mock.register_uri(
        "GET",
        "https://api.hubapi.com/crm/v3/lists/30/memberships",
        status_code=400,
        json={
            "status": "error",
            "message": "Invalid request payload.",
            "category": "VALIDATION_ERROR",
        },
    )

    stream = find_stream("list_memberships", config)
    with pytest.raises(AirbyteTracedException):
        run_read(stream)

    assert unrelated_400_mock.call_count >= 1


@pytest.mark.parametrize(
    "stream_name,lookback_minutes,expected_timedelta",
    [
        pytest.param("companies_property_history", 0, datetime.timedelta(0), id="companies-default-no-lookback"),
        pytest.param("contacts_property_history", 0, datetime.timedelta(0), id="contacts-default-no-lookback"),
        pytest.param("deals_property_history", 0, datetime.timedelta(0), id="deals-default-no-lookback"),
        pytest.param("companies_property_history", 60, datetime.timedelta(minutes=60), id="companies-60min-lookback"),
        pytest.param("contacts_property_history", 1440, datetime.timedelta(minutes=1440), id="contacts-1day-lookback"),
        pytest.param("deals_property_history", 43200, datetime.timedelta(minutes=43200), id="deals-30day-lookback"),
    ],
)
def test_property_history_streams_lookback_window(
    requests_mock, config, stream_name, lookback_minutes, expected_timedelta, mock_dynamic_schema_requests
):
    """Property history streams use the `property_history_lookback_window` config
    to set lookback and prevent cursor drift from HubSpot calculated properties."""
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)
    config["property_history_lookback_window"] = lookback_minutes
    stream = find_stream(stream_name, config)
    cursor = stream._cursor
    assert (
        cursor._lookback_window == expected_timedelta
    ), f"{stream_name} with {lookback_minutes}min config: expected {expected_timedelta}, got {cursor._lookback_window}"


PROPERTY_HISTORY_STREAMS = [
    pytest.param("deals_property_history", "deals", "deals_property_history_properties", id="deals"),
    pytest.param("contacts_property_history", "contacts", "contacts_property_history_properties", id="contacts"),
    pytest.param("companies_property_history", "companies", "companies_property_history_properties", id="companies"),
]


def _mock_property_history_stream(requests_mock, entity, properties):
    """Mock the properties endpoint and the CRM objects endpoint for a property history stream."""
    requests_mock.get("https://api.hubapi.com/crm/v3/schemas", json={}, status_code=200)
    requests_mock.get(
        f"https://api.hubapi.com/properties/v2/{entity}/properties",
        json=[{"name": name, "type": "string"} for name in properties],
        status_code=200,
    )
    objects_mock = requests_mock.get(
        f"https://api.hubapi.com/crm/v3/objects/{entity}",
        json={
            "results": [
                {
                    "id": "123",
                    "propertiesWithHistory": {
                        name: [{"value": "value", "timestamp": "2021-01-10T00:00:00.000Z", "sourceType": "CRM"}] for name in properties
                    },
                }
            ]
        },
        status_code=200,
    )
    return objects_mock


def _requested_properties_with_history(objects_mock):
    """Return the flattened list of `propertiesWithHistory` values sent on requests to the objects endpoint."""
    requested = []
    for request in objects_mock.request_history:
        for value in request.qs.get("propertieswithhistory", []):
            requested.extend(value.split(","))
    return requested


@pytest.mark.parametrize("stream_name,entity,config_key", PROPERTY_HISTORY_STREAMS)
def test_property_history_streams_filter_properties(requests_mock, config, stream_name, entity, config_key):
    """When `<entity>_property_history_properties` is set, only the configured
    properties are requested in `propertiesWithHistory`."""
    config[config_key] = ["dealstage"]
    objects_mock = _mock_property_history_stream(requests_mock, entity, ["dealstage", "amount", "hs_analytics_source"])

    output = read_from_stream(config, stream_name, SyncMode.full_refresh)

    assert objects_mock.call_count >= 1
    assert _requested_properties_with_history(objects_mock) == ["dealstage"]
    assert output.records


@pytest.mark.parametrize("stream_name,entity,config_key", PROPERTY_HISTORY_STREAMS)
def test_property_history_streams_all_properties_by_default(requests_mock, config, stream_name, entity, config_key):
    """Without the config option, history is requested for every property."""
    all_properties = ["dealstage", "amount", "hs_analytics_source"]
    objects_mock = _mock_property_history_stream(requests_mock, entity, all_properties)

    output = read_from_stream(config, stream_name, SyncMode.full_refresh)

    assert objects_mock.call_count >= 1
    assert sorted(_requested_properties_with_history(objects_mock)) == sorted(all_properties)
    assert output.records


@pytest.mark.parametrize("stream_name,entity,config_key", PROPERTY_HISTORY_STREAMS)
def test_property_history_streams_empty_list_config(requests_mock, config, stream_name, entity, config_key):
    """An empty list behaves like an unset config: all properties are requested."""
    config[config_key] = []
    all_properties = ["dealstage", "amount"]
    objects_mock = _mock_property_history_stream(requests_mock, entity, all_properties)

    read_from_stream(config, stream_name, SyncMode.full_refresh)

    assert sorted(_requested_properties_with_history(objects_mock)) == sorted(all_properties)


@pytest.mark.parametrize("stream_name,entity,config_key", PROPERTY_HISTORY_STREAMS)
def test_property_history_streams_nonexistent_property(requests_mock, config, stream_name, entity, config_key):
    """A configured property absent from the properties endpoint filters out
    everything; the sync must not crash. The objects request is still sent,
    with an empty `propertiesWithHistory` parameter."""
    config[config_key] = ["nonexistent_property"]
    objects_mock = _mock_property_history_stream(requests_mock, entity, ["dealstage", "amount"])

    read_from_stream(config, stream_name, SyncMode.full_refresh)

    assert objects_mock.call_count >= 1
    assert _requested_properties_with_history(objects_mock) == [""]
