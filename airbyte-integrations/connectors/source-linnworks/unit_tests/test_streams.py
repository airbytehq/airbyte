#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

from unittest.mock import MagicMock

import pytest
import requests
from source_linnworks.source import LinnworksAuthenticator
from source_linnworks.streams import LinnworksStream, StockItems, StockLocationDetails, StockLocations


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


AUTH_URL = "https://api.linnworks.net/api/Auth/AuthorizeByApplication"
SERVER = "https://eu-ext.linnworks.net"


@pytest.fixture
def authenticator(requests_mock):
    requests_mock.post(AUTH_URL, json={"Token": "the_token", "Server": SERVER, "TTL": 1800})
    return LinnworksAuthenticator(application_id="xxx", application_secret="yyy", token="zzz")


def test_url_base_uses_authenticator_server(authenticator):
    stream = StockLocations(authenticator=authenticator)

    assert stream.url_base == SERVER


def test_stock_locations_read_records(authenticator, requests_mock):
    requests_mock.post(f"{SERVER}/api/Inventory/GetStockLocations", json=[{"StockLocationIntId": 1}, {"StockLocationIntId": 2}])
    stream = StockLocations(authenticator=authenticator)

    records = list(stream.read_only_records())

    assert [record["StockLocationIntId"] for record in records] == [1, 2]
    assert requests_mock.request_history[-1].headers["Authorization"] == "the_token"


def test_stock_items_read_records_stops_on_bad_request(authenticator, requests_mock):
    items_url = f"{SERVER}/api/Stock/GetStockItemsFull"
    first_page = [{"StockItemIntId": n} for n in range(StockItems.page_size)]
    requests_mock.post(
        items_url,
        [
            {"json": first_page, "status_code": 200},
            {"json": {"Code": None, "Message": "Page out of range"}, "status_code": 400},
        ],
    )
    stream = StockItems(authenticator=authenticator)

    records = list(stream.read_only_records())

    assert len(records) == StockItems.page_size
    assert [r.qs["pagenumber"] for r in requests_mock.request_history if r.url.startswith(items_url)] == [["1"], ["2"]]


@pytest.mark.parametrize("error", [requests.ReadTimeout, requests.ConnectionError])
def test_read_retries_after_transport_error(authenticator, requests_mock, mocker, error):
    mocker.patch("time.sleep")
    locations = requests_mock.post(
        f"{SERVER}/api/Inventory/GetStockLocations",
        [{"exc": error}, {"json": [{"StockLocationIntId": 1}]}],
    )

    records = list(StockLocations(authenticator=authenticator).read_only_records())

    assert [record["StockLocationIntId"] for record in records] == [1]
    assert locations.call_count == 2
