# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import logging

import jsonschema
import pytest

from .conftest import get_source


@pytest.fixture(scope="module")
def consent_subdomain_schema():
    spec = get_source({}).spec(logging.getLogger("airbyte"))
    input_schema = spec.advanced_auth.oauth_config_specification.oauth_user_input_from_connector_config_specification
    return input_schema["properties"]["subdomain"]


@pytest.mark.parametrize(
    "subdomain, accepted",
    [
        ("acme", True),
        ("Acme-123", True),
        ("12345", True),
        ("a", True),
        ("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", True),
        ("a--b", True),
        ("a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a-a", True),
        ("", False),
        ("acme/path", False),
        ("acme#fragment", False),
        ("acme.example", False),
        ("acme.zendesk.com", False),
        ("https://acme.zendesk.com", False),
        ("acme?query", False),
        ("acme@host", False),
        ("acme:443", False),
        (" acme", False),
        ("acme ", False),
        ("acme name", False),
        ("acme\n", False),
        ("acme\r\n", False),
        ("acme\t", False),
        ("acme\xa0", False),
        ("-acme", False),
        ("acme-", False),
        ("acme_1", False),
        ("acmé", False),
        ("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", False),
    ],
)
def test_consent_subdomain_schema_accepts_only_tenant_labels(consent_subdomain_schema, subdomain, accepted):
    validator = jsonschema.Draft7Validator(consent_subdomain_schema)
    assert validator.is_valid(subdomain) == accepted
