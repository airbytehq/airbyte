#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import logging
from typing import Dict

import pytest
from destination_aws_datalake import DestinationAwsDatalake
from jsonschema import Draft7Validator


@pytest.mark.parametrize(
    ("credentials", "field"),
    [
        ({"credentials_title": "IAM User", "aws_access_key_id": "key-id", "aws_secret_access_key": "secret"}, "aws_access_key_id"),
        ({"credentials_title": "IAM User", "aws_access_key_id": "key-id", "aws_secret_access_key": "secret"}, "aws_secret_access_key"),
        ({"credentials_title": "IAM Role", "role_arn": "arn:aws:iam::111111111111:role/example"}, "role_arn"),
    ],
)
@pytest.mark.parametrize("deployment_mode", ["CLOUD", "OSS"])
def test_spec_credential_constraints(
    monkeypatch: pytest.MonkeyPatch, credentials: Dict[str, str], field: str, deployment_mode: str
) -> None:
    monkeypatch.setenv("DEPLOYMENT_MODE", deployment_mode)
    spec = DestinationAwsDatalake().spec(logging.getLogger(__name__))
    validator = Draft7Validator(spec.connectionSpecification["properties"]["credentials"])

    assert validator.is_valid(credentials)
    assert not validator.is_valid({key: value for key, value in credentials.items() if key != field})
    for blank in ("", " \t\n"):
        assert validator.is_valid({**credentials, field: blank}) == (deployment_mode == "OSS")
