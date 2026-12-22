#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

from http import HTTPStatus

import pytest
import requests
from jsonschema import Draft7Validator
from source_webflow.source import CollectionContents

from airbyte_cdk.sources.streams.http.error_handlers import ResponseAction
from airbyte_cdk.sources.streams.http.requests_native_auth import TokenAuthenticator


COLLECTION_URL = "https://api.webflow.com/v2/collections/c1"
ITEMS_URL = f"{COLLECTION_URL}/items"

ASSET = {"fileId": "f1", "url": "https://example.com/a.png", "alt": "A"}

# One value for each field type, in the format of https://developers.webflow.com/data/reference/field-types-item-values
FIELD_VALUES = {
    "Color": ("#FFFF00", ["null", "string"]),
    "DateTime": ("2024-01-02T03:04:05.000Z", ["null", "string"]),
    "Email": ("hello@example.com", ["null", "string"]),
    "File": (ASSET, ["null", "object"]),
    "Image": (ASSET, ["null", "object"]),
    "Link": ("https://example.com", ["null", "string"]),
    "MultiImage": ([ASSET], ["null", "array"]),
    "MultiReference": (["i2", "i3"], ["null", "array"]),
    "Number": (4.2, ["null", "number"]),
    "Option": ("o1", ["null", "string"]),
    "Phone": ("2025550111", ["null", "string"]),
    "PlainText": ("text", ["null", "string"]),
    "Reference": ("i2", ["null", "string"]),
    "RichText": ("<p>text</p>", ["null", "string"]),
    "Switch": (True, ["null", "boolean"]),
    "VideoLink": ("https://example.com/v", ["null", "string"]),
}


@pytest.fixture
def stream():
    return CollectionContents(
        authenticator=TokenAuthenticator(token="test-token"),
        site_id="s1",
        collection_id="c1",
        collection_name="Blog Posts",
    )


def _item(item_id, **field_data):
    return {
        "id": item_id,
        "cmsLocaleId": "l1",
        "lastPublished": None,
        "lastUpdated": "2024-01-02T03:04:05.000Z",
        "createdOn": "2024-01-01T03:04:05.000Z",
        "isArchived": False,
        "isDraft": True,
        "fieldData": {"name": f"Item {item_id}", "slug": f"item-{item_id}", **field_data},
    }


def _page(item_ids, offset, total):
    return {"items": [_item(item_id) for item_id in item_ids], "pagination": {"limit": 100, "offset": offset, "total": total}}


def _mock_fields(requests_mock, fields):
    requests_mock.get(COLLECTION_URL, json={"id": "c1", "fields": [{"slug": slug, "type": type_} for slug, type_ in fields.items()]})


@pytest.mark.parametrize(
    ("pages", "expected_offsets"),
    [
        pytest.param([_page([], 0, 0)], [None], id="empty_collection"),
        pytest.param([_page(["1", "2"], 0, 2)], [None], id="one_page"),
        pytest.param([_page(["1", "2"], 0, 4), _page(["3", "4"], 2, 4)], [None, "2"], id="last_page_is_full"),
        pytest.param([_page(["1", "2"], 0, 5), _page(["3", "4"], 2, 5), _page(["5"], 4, 5)], [None, "2", "4"], id="last_page_is_partial"),
        pytest.param([_page(["1", "2"], 0, 3), _page([], 2, 3)], [None, "2"], id="items_deleted_during_the_read"),
    ],
)
def test_read_requests_all_pages(requests_mock, stream, pages, expected_offsets):
    _mock_fields(requests_mock, {"name": "PlainText"})
    items = requests_mock.get(ITEMS_URL, [{"json": page} for page in pages])

    records = list(stream.read_only_records())

    assert records == [item for page in pages for item in page["items"]]
    assert [request.qs.get("offset", [None])[0] for request in items.request_history] == expected_offsets
    assert all(request.qs["limit"] == ["100"] for request in items.request_history)


def test_json_schema_declares_every_field_of_a_record(requests_mock, stream):
    _mock_fields(requests_mock, {"name": "PlainText", "slug": "PlainText", **{f"field-{type_.lower()}": type_ for type_ in FIELD_VALUES}})

    schema = stream.get_json_schema()

    record = _item("1", **{f"field-{type_.lower()}": value for type_, (value, _) in FIELD_VALUES.items()})
    field_data_schema = schema["properties"]["fieldData"]["properties"]
    assert schema["properties"].keys() == record.keys()
    assert field_data_schema.keys() == record["fieldData"].keys()
    Draft7Validator(schema).validate(record)
    for type_, (_, json_types) in FIELD_VALUES.items():
        assert field_data_schema[f"field-{type_.lower()}"]["type"] == json_types
    timestamps = [schema["properties"][name] for name in ("createdOn", "lastUpdated", "lastPublished")] + [
        field_data_schema["field-datetime"]
    ]
    assert all(timestamp["format"] == "date-time" for timestamp in timestamps)
    assert requests_mock.last_request.headers["Authorization"] == "Bearer test-token"


def test_json_schema_skips_unknown_field_type(requests_mock, stream, caplog):
    _mock_fields(requests_mock, {"name": "PlainText", "attachment": "ExtFileRef", "views": "Number"})

    schema = stream.get_json_schema()

    assert list(schema["properties"]["fieldData"]["properties"]) == ["name", "views"]
    assert schema["properties"]["fieldData"]["additionalProperties"] is True
    assert "attachment" in caplog.text and "ExtFileRef" in caplog.text


@pytest.mark.parametrize(
    ("http_status", "response_action"),
    [
        (HTTPStatus.OK, ResponseAction.SUCCESS),
        (HTTPStatus.BAD_REQUEST, ResponseAction.FAIL),
        (HTTPStatus.TOO_MANY_REQUESTS, ResponseAction.RATE_LIMITED),
        (HTTPStatus.INTERNAL_SERVER_ERROR, ResponseAction.RETRY),
    ],
)
def test_default_error_handler_action(stream, http_status, response_action):
    response = requests.Response()
    response.status_code = http_status
    resolution = stream._http_client._error_handler.interpret_response(response)
    assert resolution.response_action == response_action


@pytest.mark.parametrize(
    ("first_answer", "expected_wait"),
    [
        pytest.param({"status_code": 429, "headers": {"Retry-After": "42"}}, 42, id="429_with_retry_after"),
        pytest.param({"status_code": 429}, 60, id="429_without_retry_after"),
        pytest.param({"status_code": 500}, None, id="server_error_uses_default_backoff"),
        pytest.param({"exc": requests.ReadTimeout}, None, id="timeout_uses_default_backoff"),
    ],
)
def test_read_retries_after_failed_request(requests_mock, mocker, stream, first_answer, expected_wait):
    sleep = mocker.patch("time.sleep")
    _mock_fields(requests_mock, {"name": "PlainText"})
    items = requests_mock.get(ITEMS_URL, [first_answer, {"json": _page(["1"], 0, 1)}])

    records = list(stream.read_only_records())

    waited = sum(call.args[0] for call in sleep.call_args_list)
    assert [record["id"] for record in records] == ["1"]
    assert items.call_count == 2
    if expected_wait is None:
        assert waited < 10
    else:
        assert expected_wait <= waited <= expected_wait + 1
