#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

from unittest.mock import MagicMock

import pytest
import requests
from source_linnworks.streams import LinnworksStream, StockItemCompositions, StockItems, StockLocationDetails, StockLocations


@pytest.fixture
def patch_base_class(mocker):
    mocker.patch.object(LinnworksStream, "path", "v0/example_endpoint")
    mocker.patch.object(LinnworksStream, "primary_key", "test_primary_key")
    mocker.patch.object(LinnworksStream, "__abstractmethods__", set())


def test_request_params(patch_base_class):
    stream = LinnworksStream()
    inputs = {"stream_slice": None, "stream_state": None, "next_page_token": None}
    expected_params = {}
    assert stream.request_params(**inputs) == expected_params


def test_next_page_token(patch_base_class):
    stream = LinnworksStream()
    inputs = {"response": MagicMock()}
    expected_token = None
    assert stream.next_page_token(**inputs) == expected_token


def test_parse_response(patch_base_class, requests_mock):
    stream = LinnworksStream()
    requests_mock.get(
        "https://dummy",
        json={
            "Foo": "foo",
            "Bar": {
                "Baz": "baz",
            },
        },
    )
    resp = requests.get("https://dummy")
    inputs = {"response": resp}
    expected_parsed_object = {"Bar": {"Baz": "baz"}, "Foo": "foo"}
    assert next(stream.parse_response(**inputs)) == expected_parsed_object


def test_http_method(patch_base_class):
    stream = LinnworksStream()
    expected_method = "POST"
    assert stream.http_method == expected_method


@pytest.mark.parametrize(
    ("header_name", "header_value", "expected"),
    [
        ("Retry-After", "123", 123),
        ("Retry-After", "-123", -123),
    ],
)
def test_backoff_time(patch_base_class, requests_mock, header_name, header_value, expected):
    stream = LinnworksStream()
    requests_mock.get("https://dummy", headers={header_name: header_value}, status_code=429)
    result = stream.backoff_time(requests.get("https://dummy"))
    assert result == expected


def test_stock_locations_details_init(mocker):
    stock_locations = MagicMock(return_value=None)
    mocker.patch.object(StockLocations, "__init__", stock_locations)
    kwargs = {"foo": "foo", "bar": "bar"}

    StockLocationDetails(**kwargs)

    stock_locations.assert_called_with(**kwargs)


@pytest.mark.parametrize(
    ("stream_slice", "expected"),
    [
        (None, "'NoneType' object is not subscriptable"),
        ({"parent": {"StockLocationId": 42}}, {"pkStockLocationId ": 42}),
    ],
)
def test_stock_locations_details_request_params(mocker, stream_slice, expected):
    source = StockLocationDetails()

    if stream_slice:
        params = source.request_params(None, stream_slice)
        assert params == expected
    else:
        with pytest.raises(TypeError, match=expected):
            source.request_params(None, stream_slice)


@pytest.mark.parametrize(
    ("query", "item_count", "expected"),
    [
        ("", 0, None),
        ("?entriesPerPage=100&pageNumber=1", 100, {"entriesPerPage": 100, "pageNumber": 2}),
        ("?entriesPerPage=200&pageNumber=2", 100, None),
    ],
)
def test_stock_items_next_page_token(mocker, requests_mock, query, item_count, expected):
    url = f"http://dummy{query}"
    requests_mock.get(url, json=[None] * item_count)
    response = requests.get(url)

    source = StockItems()
    next_page_token = source.next_page_token(response)

    assert next_page_token == expected


@pytest.mark.parametrize(
    ("status_code", "expected"),
    [
        (200, ["the_response"]),
        (400, []),
        (500, []),
    ],
)
def test_stock_items_parse_response(mocker, requests_mock, status_code, expected):
    requests_mock.get("https://dummy", json="the_response", status_code=status_code)
    response = requests.get("https://dummy")

    source = StockItems()
    parsed_response = source.parse_response(response)

    if status_code not in [200, 400]:
        with pytest.raises(requests.exceptions.HTTPError):
            list(parsed_response)
    else:
        assert list(parsed_response) == expected


@pytest.mark.parametrize(
    ("next_page_token", "expected"),
    [
        (None, False),
        ({"NextPageTokenKey": "NextPageTokenValue"}, True),
    ],
)
def test_stock_items_request_params(mocker, requests_mock, next_page_token, expected):
    source = StockItems()
    params = source.request_params(None, None, next_page_token)

    assert ("NextPageTokenKey" in params) == expected
    if next_page_token:
        assert next_page_token.items() <= params.items()


def test_stock_item_compositions_parent():
    stream = StockItemCompositions()

    assert isinstance(stream.parent, StockItems)
    assert stream.primary_key == ["StockItemId", "LinkedStockItemId"]
    assert stream.path() == "/api/Inventory/GetInventoryItemsCompositionByIds"


@pytest.mark.parametrize(
    ("count", "expected"),
    [
        (0, []),
        (1, [1]),
        (100, [100]),
        (101, [100, 1]),
        (250, [100, 100, 50]),
    ],
)
def test_stock_item_compositions_stream_slices(mocker, count, expected):
    parent_slices = [{"parent": {"StockItemId": f"id-{i}"}} for i in range(count)]
    mocker.patch("source_linnworks.streams.HttpSubStream.stream_slices", return_value=iter(parent_slices))

    stream = StockItemCompositions()
    slices = list(stream.stream_slices(sync_mode=None))

    assert [len(s["InventoryItemIds"]) for s in slices] == expected
    assert [i for s in slices for i in s["InventoryItemIds"]] == [p["parent"]["StockItemId"] for p in parent_slices]


def test_stock_item_compositions_request_body_data():
    stream = StockItemCompositions()
    body = stream.request_body_data(None, {"InventoryItemIds": ["a", "b"]})

    assert body == {"request": '{"InventoryItemIds":["a","b"]}'}


@pytest.mark.parametrize(
    ("payload", "expected"),
    [
        ({"InventoryItemsCompositionByIds": {}}, []),
        ({"InventoryItemsCompositionByIds": None}, []),
        ({"InventoryItemsCompositionByIds": {"p1": []}}, []),
        (
            {
                "InventoryItemsCompositionByIds": {
                    "p1": [
                        {"StockItemId": "p1", "LinkedStockItemId": "c1", "Quantity": 2},
                        {"StockItemId": "p1", "LinkedStockItemId": "c2", "Quantity": 1},
                    ],
                    "p2": [{"StockItemId": "p2", "LinkedStockItemId": "c1", "Quantity": 6}],
                }
            },
            [
                {"StockItemId": "p1", "LinkedStockItemId": "c1", "Quantity": 2},
                {"StockItemId": "p1", "LinkedStockItemId": "c2", "Quantity": 1},
                {"StockItemId": "p2", "LinkedStockItemId": "c1", "Quantity": 6},
            ],
        ),
    ],
)
def test_stock_item_compositions_parse_response(requests_mock, payload, expected):
    requests_mock.post("https://dummy", json=payload)
    response = requests.post("https://dummy")

    stream = StockItemCompositions()

    assert list(stream.parse_response(response)) == expected
