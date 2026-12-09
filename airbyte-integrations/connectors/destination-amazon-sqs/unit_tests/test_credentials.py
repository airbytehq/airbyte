#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import logging
from unittest.mock import patch

import pytest
from destination_amazon_sqs import DestinationAmazonSqs

from airbyte_cdk.models import ConfiguredAirbyteCatalog, FailureType, Status
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


@pytest.mark.parametrize("deployment_mode", ["CLOUD", "OSS"])
@pytest.mark.parametrize("field", ["access_key", "secret_key"])
@pytest.mark.parametrize("invalid_value", [None, "", " \t"])
def test_check_and_write_require_explicit_credentials(monkeypatch, deployment_mode, field, invalid_value):
    monkeypatch.setenv("DEPLOYMENT_MODE", deployment_mode)
    config = {
        "queue_url": "https://sqs.example.com/queue",
        "region": "eu-west-1",
        "access_key": "access-key",
        "secret_key": "secret-key",
    }
    if invalid_value is None:
        del config[field]
    else:
        config[field] = invalid_value

    destination = DestinationAmazonSqs()
    with patch("destination_amazon_sqs.destination.boto3.Session") as session:
        status = destination.check(logging.getLogger("airbyte"), config)
        assert status.status == Status.FAILED
        assert status.message == "Amazon SQS requires AWS credentials. Enter both an AWS IAM Access Key ID and an AWS IAM Secret Key."

        with pytest.raises(AirbyteTracedException) as error:
            list(destination.write(config, ConfiguredAirbyteCatalog(streams=[]), []))
        assert error.value.failure_type == FailureType.config_error
        session.assert_not_called()
