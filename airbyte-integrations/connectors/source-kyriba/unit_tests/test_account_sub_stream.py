#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

from unittest.mock import MagicMock

import pytest
import requests
from source_kyriba.source import Accounts, AccountSubStream, SourceKyriba

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read

from .test_streams import config


@pytest.fixture
def patch_base_class(mocker):
    # Mock abstract methods to enable instantiating abstract class
    mocker.patch.object(AccountSubStream, "path", "v0/example_endpoint")
    mocker.patch.object(AccountSubStream, "primary_key", "test_primary_key")
    mocker.patch.object(AccountSubStream, "__abstractmethods__", set())


def test_get_account_uuids(patch_base_class, mocker):
    stream = AccountSubStream(**config())
    account_records = [{"uuid": "first"}, {"uuid": "second"}]
    mocker.patch.object(Accounts, "read_only_records", MagicMock(return_value=account_records))
    expected = [{"account_uuid": "first"}, {"account_uuid": "second"}]
    assert stream.get_account_uuids() == expected


def test_parse_response(patch_base_class):
    stream = AccountSubStream(**config())
    resp = requests.Response()
    resp_dict = {"uuid": "uuid"}
    resp.json = MagicMock(return_value=resp_dict)
    inputs = {"response": resp}
    expected = {"uuid": "uuid"}
    assert next(stream.parse_response(**inputs)) == expected


@pytest.mark.parametrize(
    ("stream_name", "balances_path"),
    [
        ("cash_balances_eod", "cash-balances"),
        ("cash_balances_intraday", "cash-balances"),
        ("bank_balances_eod", "bank-balances"),
        ("bank_balances_intraday", "bank-balances"),
    ],
)
def test_balance_streams_read_all_account_pages_and_emit_one_state(mocker, requests_mock, stream_name, balances_path):
    mocker.patch.object(Accounts, "use_cache", False)
    gateway_url = "https://demo.kyriba.com/gateway"
    requests_mock.post(f"{gateway_url}/oauth/token", json={"access_token": "token"})
    requests_mock.get(
        f"{gateway_url}/api/v1/accounts",
        json=lambda request, context: (
            {"metadata": {"links": {}, "pageOffset": 2, "pageLimit": 2}, "results": [{"uuid": "a3"}]}
            if request.qs.get("page.offset") == ["2"]
            else {"metadata": {"links": {"next": "next"}, "pageOffset": 0, "pageLimit": 2}, "results": [{"uuid": "a1"}, {"uuid": "a2"}]}
        ),
    )
    for uuid in ("a1", "a2", "a3"):
        requests_mock.get(f"{gateway_url}/api/v1/{balances_path}/accounts/{uuid}/balances", json={"uuid": uuid})
    source_config = {
        "domain": "demo.kyriba.com",
        "username": "username",
        "password": "password",
        "start_date": "2022-01-01",
        "end_date": "2022-01-01",
    }

    output = read(SourceKyriba(), source_config, CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build())

    assert [record.record.data["uuid"] for record in output.records] == ["a1", "a2", "a3"]
    assert not output.errors
    assert len(output.state_messages) == 1
