#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import json
import logging
import subprocess
import sys
from pathlib import Path
from typing import Optional
from unittest.mock import patch

import pytest
from destination_amazon_sqs import DestinationAmazonSqs

from airbyte_cdk.models import ConfiguredAirbyteCatalog, FailureType, Status
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


@pytest.mark.parametrize("deployment_mode", ["CLOUD", "OSS"])
@pytest.mark.parametrize("field", ["access_key", "secret_key"])
@pytest.mark.parametrize(
    ("missing", "invalid_value"),
    [pytest.param(True, None, id="missing"), pytest.param(False, None, id="null"), (False, ""), (False, " \t")],
)
def test_check_and_write_reject_partial_credentials(monkeypatch, deployment_mode, field, missing, invalid_value):
    monkeypatch.setenv("DEPLOYMENT_MODE", deployment_mode)
    config = {
        "queue_url": "https://sqs.example.com/queue",
        "region": "eu-west-1",
        "access_key": "access-key",
        "secret_key": "secret-key",
    }
    if missing:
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


@pytest.mark.parametrize(
    ("edition_env", "use_defaults"),
    [
        ({"AIRBYTE_EDITION": "cLoUd"}, False),
        ({"DEPLOYMENT_MODE": "cLoUd"}, False),
        ({"DEPLOYMENT_MODE": "OSS"}, True),
        ({}, True),
    ],
)
@pytest.mark.parametrize(
    "keys",
    [
        {},
        {"access_key": None, "secret_key": None},
        {"access_key": "", "secret_key": " \t"},
    ],
)
def test_check_and_write_with_no_credentials(monkeypatch, edition_env, use_defaults, keys):
    for name in ("AIRBYTE_EDITION", "DEPLOYMENT_MODE"):
        monkeypatch.delenv(name, raising=False)
    for name, value in edition_env.items():
        monkeypatch.setenv(name, value)

    config = {"queue_url": "https://sqs.example.com/queue", "region": "eu-west-1", **keys}
    destination = DestinationAmazonSqs()
    with patch("destination_amazon_sqs.destination.boto3.Session") as session:
        status = destination.check(logging.getLogger("airbyte"), config)
        if use_defaults:
            assert status.status == Status.SUCCEEDED
            session.assert_called_once_with(region_name="eu-west-1")
            session.reset_mock()
            list(destination.write(config, ConfiguredAirbyteCatalog(streams=[]), []))
            session.assert_called_once_with(region_name="eu-west-1")
        else:
            assert status.status == Status.FAILED
            with pytest.raises(AirbyteTracedException) as error:
                list(destination.write(config, ConfiguredAirbyteCatalog(streams=[]), []))
            assert error.value.failure_type == FailureType.config_error
            session.assert_not_called()


@pytest.mark.parametrize("field", ["access_key", "secret_key"])
@pytest.mark.parametrize("value", [pytest.param(None, id="missing"), pytest.param("", id="empty")])
def test_cli_check_emits_failed_connection_status(tmp_path: Path, field: str, value: Optional[str]) -> None:
    config = {
        "queue_url": "https://sqs.example.com/queue",
        "region": "eu-west-1",
        "access_key": "access-key",
        "secret_key": "secret-key",
    }
    if value is None:
        del config[field]
    else:
        config[field] = value
    config_path = tmp_path / "config.json"
    config_path.write_text(json.dumps(config))

    result = subprocess.run(
        [sys.executable, str(Path(__file__).resolve().parents[1] / "main.py"), "check", "--config", str(config_path)],
        capture_output=True,
        check=True,
        text=True,
    )

    messages = [json.loads(line) for line in result.stdout.splitlines()]
    assert [message["connectionStatus"]["status"] for message in messages if message["type"] == "CONNECTION_STATUS"] == ["FAILED"]
