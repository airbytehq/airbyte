#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import gzip
import hashlib
import json
from urllib.parse import urlparse

import pytest
import requests
from requests_mock import ANY
from source_kyve.source import SourceKyve
from source_kyve.stream import KYVEStream, storage_provider_gateways

from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.utils import AirbyteTracedException

from . import config, pool_data


BUNDLES_URL = f"{config['url_base']}/kyve/v1/bundles/0"
ARWEAVE_GATEWAYS = [f"https://{endpoint}" for endpoint in storage_provider_gateways["1"]]
PAGE_SIZE = 2


@pytest.fixture(autouse=True)
def no_sleep(mocker):
    return mocker.patch("time.sleep")


def _content(bundle_id, records=1):
    return gzip.compress(json.dumps([{"key": str(bundle_id), "value": {}}] * records).encode(), mtime=0)


def _bundle(bundle_id, storage_provider_id="1", records=1):
    return {
        "id": str(bundle_id),
        "storage_id": f"storage-{bundle_id}",
        "storage_provider_id": storage_provider_id,
        "data_hash": hashlib.sha256(_content(bundle_id, records)).hexdigest(),
    }


def _mock_pool(requests_mock, total, storage_provider_id="1", records=1):
    """Serve a pool of `total` bundles. Like the KYVE API, `pagination.offset` is the id of the first bundle of the page."""

    def page(request, _context):
        offset, limit = int(request.qs["pagination.offset"][0]), int(request.qs["pagination.limit"][0])
        assert len([r for r in requests_mock.request_history if r.path.startswith("/kyve")]) < 20, "the read does not end"
        ids = range(offset, min(offset + limit, total))
        return {
            "finalized_bundles": [_bundle(i, storage_provider_id, records) for i in ids],
            "pagination": {"next_key": "next" if offset + limit < total else None},
        }

    requests_mock.get(BUNDLES_URL, json=page)
    for endpoint in ARWEAVE_GATEWAYS:
        for i in range(total):
            requests_mock.get(f"{endpoint}storage-{i}", content=_content(i, records))


def _stream(**overrides):
    return KYVEStream({**config, "start_ids": 0, "page_size": PAGE_SIZE, **overrides}, pool_data)


def _read(stream, sync_mode=SyncMode.incremental):
    return stream.read_records(sync_mode=sync_mode, cursor_field=["offset"], stream_slice={}, stream_state=stream.state)


def _keys(records):
    return [record["key"] for record in records]


def _requested_offsets(requests_mock):
    return [int(r.qs["pagination.offset"][0]) for r in requests_mock.request_history if r.path.startswith("/kyve")]


def _gateway_requests(requests_mock, storage_id):
    return [r.url for r in requests_mock.request_history if r.path == f"/{storage_id}"]


def _all_downloads(requests_mock):
    return [r.url for r in requests_mock.request_history if not r.path.startswith("/kyve")]


BAD_ANSWERS = [
    pytest.param({"status_code": 500, "text": "error"}, id="http_500"),
    pytest.param({"status_code": 404, "text": "not found"}, id="http_404"),
    pytest.param({"status_code": 500, "content": _content("wrong")}, id="http_500_with_gzip_body"),
    pytest.param({"exc": requests.exceptions.ConnectionError}, id="connection_error"),
    pytest.param({"exc": requests.exceptions.ReadTimeout}, id="timeout"),
    pytest.param({"status_code": 200, "text": "<html></html>"}, id="http_200_not_gzip"),
    pytest.param({"status_code": 200, "content": _content(1)[:-10]}, id="http_200_truncated_gzip"),
    pytest.param({"status_code": 200, "content": _content(1)[:10] + b"\xff" * 20}, id="http_200_corrupt_gzip"),
    pytest.param({"status_code": 200, "content": b""}, id="http_200_empty_body"),
    pytest.param({"status_code": 204, "content": b""}, id="http_204_empty_body"),
]


@pytest.mark.parametrize("bad_answer", BAD_ANSWERS)
def test_next_gateway_is_used_when_a_gateway_does_not_give_the_bundle(requests_mock, no_sleep, bad_answer):
    _mock_pool(requests_mock, total=3)
    requests_mock.get(f"{ARWEAVE_GATEWAYS[0]}storage-1", **bad_answer)
    stream = _stream()

    assert _keys(_read(stream)) == ["0", "1", "2"]
    assert stream.state == {"offset": "2"}
    assert _gateway_requests(requests_mock, "storage-1") == [f"{gateway}storage-1" for gateway in ARWEAVE_GATEWAYS[:2]]
    no_sleep.assert_not_called()


@pytest.mark.parametrize("bad_answer", BAD_ANSWERS)
@pytest.mark.parametrize("sync_mode", [SyncMode.incremental, SyncMode.full_refresh])
def test_stream_fails_when_no_gateway_gives_the_bundle(requests_mock, sync_mode, bad_answer):
    _mock_pool(requests_mock, total=4)
    for endpoint in ARWEAVE_GATEWAYS:
        requests_mock.get(f"{endpoint}storage-1", **bad_answer)
    stream = _stream()

    records = []
    with pytest.raises(AirbyteTracedException, match="storage-1") as error:
        for record in _read(stream, sync_mode):
            records.append(record)

    assert error.value.failure_type == FailureType.transient_error
    assert _keys(records) == ["0"]
    # Bundle 1 was not read, so the state stays on bundle 0.
    assert stream.state == {"offset": "0"}


def test_all_gateways_are_tried_again_after_a_temporary_failure(requests_mock, no_sleep):
    _mock_pool(requests_mock, total=1)
    for endpoint in ARWEAVE_GATEWAYS:
        requests_mock.get(f"{endpoint}storage-0", [{"status_code": 503}, {"content": _content(0)}])

    assert _keys(_read(_stream())) == ["0"]
    assert len(_gateway_requests(requests_mock, "storage-0")) == len(ARWEAVE_GATEWAYS) + 1
    assert no_sleep.call_count == 1


def test_gateway_requests_have_a_timeout(requests_mock):
    _mock_pool(requests_mock, total=1)
    list(_read(_stream()))

    assert requests_mock.last_request.path == "/storage-0"
    assert requests_mock.last_request.timeout == 60


def test_unsupported_storage_provider_fails(requests_mock):
    _mock_pool(requests_mock, total=1, storage_provider_id="99")

    with pytest.raises(Exception, match="unsupported storage provider"):
        list(_read(_stream()))


def test_number_of_gateway_requests_is_limited(requests_mock, no_sleep):
    _mock_pool(requests_mock, total=1)
    for endpoint in ARWEAVE_GATEWAYS:
        requests_mock.get(f"{endpoint}storage-0", status_code=503)

    with pytest.raises(AirbyteTracedException):
        list(_read(_stream()))

    assert len(_gateway_requests(requests_mock, "storage-0")) == 3 * len(ARWEAVE_GATEWAYS)
    assert [call.args[0] for call in no_sleep.call_args_list] == [5, 10]


def test_state_does_not_pass_a_bundle_while_its_records_are_read(requests_mock):
    _mock_pool(requests_mock, total=3)
    stream = _stream()
    states = [(record["key"], stream.state["offset"]) for record in _read(stream)]

    assert states == [("0", 0), ("1", "0"), ("2", "1")]
    assert stream.state == {"offset": "2"}


def test_hash_mismatch_fails_and_does_not_move_the_state(requests_mock):
    _mock_pool(requests_mock, total=2)
    requests_mock.get(f"{ARWEAVE_GATEWAYS[0]}storage-1", content=_content("other"))
    stream = _stream()

    with pytest.raises(Exception, match="HASHES DO NOT MATCH"):
        list(_read(stream))
    assert stream.state == {"offset": "0"}


@pytest.mark.parametrize("saved_offset", [3, "3"])
def test_saved_offset_moves_forward_page_by_page(requests_mock, saved_offset):
    _mock_pool(requests_mock, total=8)
    stream = _stream()
    stream.state = {"offset": saved_offset}

    assert _keys(_read(stream)) == ["3", "4", "5", "6", "7"]
    assert _requested_offsets(requests_mock) == [3, 5, 7]
    assert stream.state == {"offset": "7"}


def test_saved_offset_after_the_last_bundle_is_kept(requests_mock):
    _mock_pool(requests_mock, total=2)
    stream = _stream()
    stream.state = {"offset": "9"}

    assert list(_read(stream)) == []
    assert _requested_offsets(requests_mock) == [9]
    assert stream.state == {"offset": "9"}


@pytest.mark.parametrize(
    "start_id, saved_offset, expected_offsets",
    [
        pytest.param(0, None, [0, 2], id="start_at_zero"),
        pytest.param(4, None, [4, 6], id="start_id"),
        pytest.param(0, "5", [5, 7], id="saved_offset"),
    ],
)
def test_max_pages_counts_pages_of_this_read(requests_mock, start_id, saved_offset, expected_offsets):
    _mock_pool(requests_mock, total=20)
    stream = _stream(start_ids=start_id, max_pages=2)
    stream.state = {"offset": saved_offset} if saved_offset else {}

    list(_read(stream))

    assert _requested_offsets(requests_mock) == expected_offsets


def test_kyve_storage_provider_bundle_is_read(requests_mock):
    _mock_pool(requests_mock, total=1, storage_provider_id="3")
    requests_mock.get("https://storage.kyve.network/storage-0", content=_content(0))

    assert _keys(_read(_stream())) == ["0"]


def test_turbo_bundle_is_read(requests_mock):
    """Storage provider 4 is Turbo. Its bundles are on the Arweave gateways."""
    _mock_pool(requests_mock, total=1, storage_provider_id="4")

    assert _keys(_read(_stream())) == ["0"]
    assert _all_downloads(requests_mock) == ["https://arweave.net/storage-0"]


@pytest.mark.parametrize(
    "provider_id, position", [(p, i) for p, gateways in storage_provider_gateways.items() for i in range(len(gateways))]
)
def test_gateway_url_has_one_scheme(requests_mock, provider_id, position):
    """The download from each gateway goes to `https://<host>/<storage_id>`."""
    _mock_pool(requests_mock, total=1, storage_provider_id=provider_id)
    requests_mock.get(ANY, status_code=503)
    requests_mock.get(BUNDLES_URL, json={"finalized_bundles": [_bundle(0, provider_id)], "pagination": {}})

    with pytest.raises(AirbyteTracedException):
        list(_read(_stream()))

    url = urlparse(_all_downloads(requests_mock)[position])
    assert url.scheme == "https"
    assert "." in url.netloc
    assert url.path == "/storage-0"


def test_failed_sync_emits_the_state_of_the_bundles_read_before_the_failure(requests_mock):
    records_per_bundle = 1000
    _mock_pool(requests_mock, total=5, records=records_per_bundle)
    for endpoint in ARWEAVE_GATEWAYS:
        requests_mock.get(f"{endpoint}storage-3", status_code=500)
    source_config = {**config, "page_size": PAGE_SIZE}
    requests_mock.get(f"{config['url_base']}/kyve/query/v1beta1/pool/0", json={"pool": {"data": pool_data}})
    catalog = CatalogBuilder().with_stream("pool_0", SyncMode.incremental).build()

    output = read(SourceKyve(), source_config, catalog, expecting_exception=True)

    assert len(output.records) == 3 * records_per_bundle
    assert any("storage-3" in error.trace.error.message for error in output.errors)
    # A state message comes after each 1000 records. The state is one bundle behind while the records of a
    # bundle are read, so the last state before the failure is bundle 1.
    assert [state.state.stream.stream_state.offset for state in output.state_messages] == [0, "0", "1"]
