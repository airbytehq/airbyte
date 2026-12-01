# Copyright (c) 2023 Airbyte, Inc., all rights reserved.

from unittest.mock import MagicMock, patch

import pytest
import requests

from airbyte_cdk.sources.declarative.auth.oauth import DeclarativeOauth2Authenticator, DeclarativeSingleUseRefreshTokenOauth2Authenticator
from airbyte_cdk.sources.declarative.auth.token import BasicHttpAuthenticator, BearerAuthenticator


@pytest.mark.parametrize(
    "response_data, expected_records",
    [
        # Test cases for IVRMenusRecordExtractor
        (
            {
                "ivrs": [
                    {"id": "ivr_1", "menus": [{"id": "menu_1a", "name": "Menu 1A"}, {"id": "menu_1b", "name": "Menu 1B"}]},
                    {"id": "ivr_2", "menus": [{"id": "menu_2a", "name": "Menu 2A"}]},
                ]
            },
            [
                {"ivr_id": "ivr_1", "id": "menu_1a", "name": "Menu 1A"},
                {"ivr_id": "ivr_1", "id": "menu_1b", "name": "Menu 1B"},
                {"ivr_id": "ivr_2", "id": "menu_2a", "name": "Menu 2A"},
            ],
        ),
        ({"ivrs": []}, []),
        ({"ivrs": [{"id": "ivr_1", "menus": []}]}, []),
    ],
)
def test_ivr_menus_record_extractor(components_module, response_data, expected_records):
    IVRMenusRecordExtractor = components_module.IVRMenusRecordExtractor
    with patch("requests.get") as mock_get:
        mock_response = MagicMock()
        mock_response.json.return_value = response_data
        mock_get.return_value = mock_response
        response = requests.get("https://not-the-real.api/ivrs")

        extractor = IVRMenusRecordExtractor()
        records = extractor.extract_records(response)

        assert records == expected_records


@pytest.mark.parametrize(
    "response_data, expected_records",
    [
        # Test cases for IVRRoutesRecordExtractor
        (
            {
                "ivrs": [
                    {
                        "id": "ivr_1",
                        "menus": [
                            {
                                "id": "menu_1a",
                                "routes": [{"id": "route_1a1", "name": "Route 1A1"}, {"id": "route_1a2", "name": "Route 1A2"}],
                            }
                        ],
                    }
                ]
            },
            [
                {"ivr_id": "ivr_1", "ivr_menu_id": "menu_1a", "id": "route_1a1", "name": "Route 1A1"},
                {"ivr_id": "ivr_1", "ivr_menu_id": "menu_1a", "id": "route_1a2", "name": "Route 1A2"},
            ],
        ),
        ({"ivrs": [{"id": "ivr_1", "menus": [{"id": "menu_1a", "routes": []}]}]}, []),
    ],
)
def test_ivr_routes_record_extractor(components_module, response_data, expected_records):
    IVRRoutesRecordExtractor = components_module.IVRRoutesRecordExtractor
    with patch("requests.get") as mock_get:
        mock_response = MagicMock()
        mock_response.json.return_value = response_data
        mock_get.return_value = mock_response
        response = requests.get("https://not-the-real.api/ivrs")

        extractor = IVRRoutesRecordExtractor()
        records = extractor.extract_records(response)

        assert records == expected_records


@pytest.mark.parametrize(
    "config, authenticator_type",
    [
        ({"access_token": "dummy_token", "email": "dummy@example.com"}, BasicHttpAuthenticator),
        ({"credentials": {"auth_type": "api_token"}}, BasicHttpAuthenticator),
        ({"credentials": {"auth_type": "oauth2.0"}}, BearerAuthenticator),
        ({"credentials": {"auth_type": "oauth2_refresh"}}, DeclarativeSingleUseRefreshTokenOauth2Authenticator),
        ({"credentials": {"auth_type": "oauth2_client_credentials"}}, DeclarativeOauth2Authenticator),
    ],
)
def test_zendesk_talk_authenticator(components_module, config, authenticator_type):
    ZendeskTalkAuthenticator = components_module.ZendeskTalkAuthenticator
    legacy_basic_auth = MagicMock(spec=BasicHttpAuthenticator)
    basic_auth = MagicMock(spec=BasicHttpAuthenticator)
    oauth = MagicMock(spec=BearerAuthenticator)
    oauth_refresh = MagicMock(spec=DeclarativeSingleUseRefreshTokenOauth2Authenticator)
    oauth_client_credentials = MagicMock(spec=DeclarativeOauth2Authenticator)

    authenticator = ZendeskTalkAuthenticator(
        legacy_basic_auth, basic_auth, oauth, oauth_refresh, config, oauth_client_credentials=oauth_client_credentials
    )
    assert isinstance(authenticator, authenticator_type)


def test_zendesk_talk_authenticator_client_credentials_without_the_component(components_module):
    """A manifest that does not pass the client credentials authenticator must fail clearly, not return None."""
    with pytest.raises(Exception) as excinfo:
        components_module.ZendeskTalkAuthenticator(None, None, None, None, {"credentials": {"auth_type": "oauth2_client_credentials"}})
    assert "Missing valid authenticator" in str(excinfo.value)


def test_zendesk_talk_authenticator_invalid(components_module):
    ZendeskTalkAuthenticator = components_module.ZendeskTalkAuthenticator
    with pytest.raises(Exception) as excinfo:
        config = {"credentials": {"auth_type": "invalid"}}
        ZendeskTalkAuthenticator(None, None, None, None, config)
    assert "Missing valid authenticator" in str(excinfo.value)
