# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from datetime import datetime, timedelta, timezone

import pytest

from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpResponse
from airbyte_cdk.test.models.outcome import ExpectedOutcome
from mock_server.config import CLIENT_ID, CLIENT_SECRET, REFRESH_TOKEN, ConfigBuilder
from mock_server.request_builder import TrelloRequestBuilder, refresh_request
from mock_server.response_builder import TrelloResponseBuilder


BOARD_ID = "5f1e2d3c4b5a69788796a5b4"
STORED_ACCESS_TOKEN = "access-token-1"
UNAUTHORIZED_MESSAGE = (
    "Trello rejected the credentials (HTTP 401). If the source uses OAuth 2.0, re-authenticate with Trello in the source "
    "settings. If it uses an API key and token, generate a new token in Trello and update it in the source settings."
)
PERMISSION_DENIED_MESSAGE = (
    f"Trello denied access to https://api.trello.com/1/boards/{BOARD_ID}/lists (HTTP 401, unauthorized permission requested). "
    "Check that the Trello account in the source settings can still open this board, or remove its ID from Trello Board IDs."
)


@pytest.mark.parametrize("status_code", [429, 500])
def test_retryable_error_is_retried_after_the_constant_backoff(source_factory, sleeps, status_code):
    config = ConfigBuilder().build()
    requests = TrelloRequestBuilder(config)
    catalog = CatalogBuilder().with_stream("boards", SyncMode.full_refresh).build()

    with HttpMocker() as http_mocker:
        boards = requests.parent("boards")
        http_mocker.get(boards, [HttpResponse(body="{}", status_code=status_code), TrelloResponseBuilder.records([{"id": BOARD_ID}])])

        output = read(source_factory(config, catalog), config=config, catalog=catalog)

        assert [message.record.data["id"] for message in output.records] == [BOARD_ID]
        http_mocker.assert_number_of_calls(boards, 2)
    # ConstantBackoffStrategy waits 10 s; the CDK adds 1 s to every backoff it computes.
    assert [seconds for seconds in sleeps if seconds] == [11]


def test_rejected_api_token_is_retried_then_fails_as_a_config_error(source_factory, sleeps):
    # The 401 filter asks for a token refresh, which API key credentials don't support, so the CDK retries the
    # request with the same token until the retries run out.
    config = ConfigBuilder().with_api_key_credentials().build()
    requests = TrelloRequestBuilder(config)
    catalog = CatalogBuilder().with_stream("boards", SyncMode.full_refresh).build()

    with HttpMocker() as http_mocker:
        boards = requests.parent("boards")
        http_mocker.get(boards, HttpResponse(body="invalid token", status_code=401))

        output = read(source_factory(config, catalog), config=config, catalog=catalog, expected_outcome=ExpectedOutcome.EXPECT_EXCEPTION)

        http_mocker.assert_number_of_calls(boards, 6)
    error = output.errors[0].trace.error
    assert error.failure_type == FailureType.config_error
    assert error.message == f"Exhausted available request attempts. Please see logs for more details. Exception: {UNAUTHORIZED_MESSAGE}"
    assert [seconds for seconds in sleeps if seconds] == [11] * 5


@pytest.mark.parametrize("auth_type", ["api_key", "oauth2.0"])
def test_board_the_account_cannot_read_fails_at_once_as_a_config_error(source_factory, sleeps, auth_type):
    # Trello also answers 401 when the account can't read a board. Neither a token refresh nor a retry can fix that,
    # and a refresh would spend the single-use refresh token.
    builder = ConfigBuilder().with_board_ids([BOARD_ID])
    if auth_type == "oauth2.0":
        token_expiry_date = (datetime.now(timezone.utc) + timedelta(minutes=30)).isoformat()
        config = builder.with_oauth_credentials(access_token=STORED_ACCESS_TOKEN, token_expiry_date=token_expiry_date).build()
        authorization = f"Bearer {STORED_ACCESS_TOKEN}"
    else:
        config = builder.with_api_key_credentials().build()
        authorization = None
    catalog = CatalogBuilder().with_stream("lists", SyncMode.full_refresh).build()

    with HttpMocker() as http_mocker:
        lists = TrelloRequestBuilder(config, authorization=authorization).stream("lists", BOARD_ID)
        refresh = refresh_request(CLIENT_ID, CLIENT_SECRET, REFRESH_TOKEN)
        http_mocker.get(lists, HttpResponse(body="unauthorized permission requested", status_code=401))
        http_mocker.post(refresh, TrelloResponseBuilder.tokens("access-token-2", "refresh-token-2"))

        output = read(source_factory(config, catalog), config=config, catalog=catalog, expected_outcome=ExpectedOutcome.EXPECT_EXCEPTION)

        http_mocker.assert_number_of_calls(lists, 1)
        http_mocker.assert_number_of_calls(refresh, 0)
    error = output.errors[0].trace.error
    assert error.failure_type == FailureType.config_error
    assert error.message == PERMISSION_DENIED_MESSAGE
    assert [seconds for seconds in sleeps if seconds] == []
