# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""
Tests for the `oauth2_client_credentials` authentication option.

The connector exchanges the OAuth client's ID and secret for an access token with Zendesk's client credentials grant.
Zendesk returns no refresh token, so the connector never writes anything back to the config: a source recreated from
the same values (for example by Terraform) keeps working.
https://developer.zendesk.com/api-reference/ticketing/oauth/grant_type_tokens/#client-credentials-grant-type
"""

import copy
import logging
from datetime import timedelta
from typing import Any, Dict, List
from urllib.parse import parse_qs

import requests_mock

from airbyte_cdk.models import Status, SyncMode, Type
from airbyte_cdk.utils.datetime_helpers import ab_datetime_now

from ..conftest import get_source
from .config import ConfigBuilder
from .response_builder import (
    ArticleAttachmentsRecordBuilder,
    ArticleAttachmentsResponseBuilder,
    ArticlesRecordBuilder,
    ArticlesResponseBuilder,
    TagsRecordBuilder,
    TagsResponseBuilder,
)
from .utils import read_stream


_API = "https://d3v-airbyte.zendesk.com/api/v2"
_TOKEN_URL = "https://d3v-airbyte.zendesk.com/oauth/tokens"
_ACCESS_TOKEN = "client-credentials-access-token"
_CONFIG = (
    ConfigBuilder()
    .with_subdomain("d3v-airbyte")
    .with_start_date(ab_datetime_now().subtract(timedelta(weeks=104)))
    .with_oauth_client_credentials(client_id="client-id", client_secret="client-secret")
    .build()
)


def _mock_token(mocker: requests_mock.Mocker) -> None:
    # Zendesk's response to this grant carries no refresh token.
    mocker.post(_TOKEN_URL, json={"access_token": _ACCESS_TOKEN, "token_type": "bearer", "scope": "read", "expires_in": 7200})


def _mock_tags(mocker: requests_mock.Mocker) -> None:
    mocker.get(f"{_API}/tags", text=TagsResponseBuilder.tags_response().with_record(TagsRecordBuilder.tags_record()).build().body)


def _token_requests(mocker: requests_mock.Mocker) -> List[Any]:
    return [request for request in mocker.request_history if request.url == _TOKEN_URL]


def _data_requests(mocker: requests_mock.Mocker) -> List[Any]:
    return [request for request in mocker.request_history if request.url != _TOKEN_URL]


def test_token_request_uses_the_client_credentials_grant():
    with requests_mock.Mocker() as mocker:
        _mock_token(mocker)
        _mock_tags(mocker)
        output = read_stream("tags", SyncMode.full_refresh, copy.deepcopy(_CONFIG))

    assert len(output.records) == 1
    token_requests = _token_requests(mocker)
    assert token_requests
    for request in token_requests:
        assert request.method == "POST"
        # Zendesk names the field `scope`, not `scopes`, and the grant takes no refresh token.
        assert parse_qs(request.text) == {
            "grant_type": ["client_credentials"],
            "client_id": ["client-id"],
            "client_secret": ["client-secret"],
            "scope": ["read"],
            "expires_in": ["7200"],
        }


def test_data_requests_use_the_access_token():
    with requests_mock.Mocker() as mocker:
        _mock_token(mocker)
        _mock_tags(mocker)
        output = read_stream("tags", SyncMode.full_refresh, copy.deepcopy(_CONFIG))

    assert len(output.records) == 1
    data_requests = _data_requests(mocker)
    assert data_requests
    assert {request.headers["Authorization"] for request in data_requests} == {f"Bearer {_ACCESS_TOKEN}"}


def test_read_never_updates_the_config():
    """Nothing rotates, so a read must not emit a config update or change the config it was given."""
    config = copy.deepcopy(_CONFIG)

    with requests_mock.Mocker() as mocker:
        _mock_token(mocker)
        _mock_tags(mocker)
        output = read_stream("tags", SyncMode.full_refresh, config)

    assert len(output.records) == 1
    assert not output.get_message_by_types([Type.CONTROL])
    assert config == _CONFIG


def test_check_passes():
    config = copy.deepcopy(_CONFIG)

    with requests_mock.Mocker() as mocker:
        _mock_token(mocker)
        _mock_tags(mocker)
        status = get_source(config=config).check(logger=logging.getLogger("airbyte"), config=config)

    assert status.status == Status.SUCCEEDED, status.message
    assert _token_requests(mocker)


def test_article_attachment_download_uses_the_access_token():
    """The attachments `file_uploader` has its own SelectiveAuthenticator, which must also know the option."""
    article = ArticlesRecordBuilder.articles_record().with_id(123)
    attachment = ArticleAttachmentsRecordBuilder.article_attachments_record()
    download_url = attachment.build()["content_url"]

    with requests_mock.Mocker() as mocker:
        _mock_token(mocker)
        mocker.get(
            f"{_API}/help_center/incremental/articles",
            text=ArticlesResponseBuilder.articles_response().with_record(article).build().body,
        )
        mocker.get(
            f"{_API}/help_center/articles/123/attachments",
            text=ArticleAttachmentsResponseBuilder.article_attachments_response().with_record(attachment).build().body,
        )
        mocker.get(download_url, content=b"file content")
        output = read_stream("article_attachments", SyncMode.full_refresh, copy.deepcopy(_CONFIG))

    assert len(output.records) == 1
    downloads = [request for request in mocker.request_history if request.url == download_url]
    assert [request.headers["Authorization"] for request in downloads] == [f"Bearer {_ACCESS_TOKEN}"]
