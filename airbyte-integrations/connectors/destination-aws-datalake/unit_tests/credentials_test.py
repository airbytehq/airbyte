#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

from datetime import datetime, timedelta, timezone
from typing import Any, Dict, Mapping
from unittest import mock

import botocore.session
import pytest
from destination_aws_datalake import DestinationAwsDatalake
from destination_aws_datalake.aws import AwsHandler
from destination_aws_datalake.config_reader import (
    MISSING_ACCESS_KEYS_MESSAGE,
    MISSING_ASSUME_ROLE_ENVIRONMENT_MESSAGE,
    MISSING_ROLE_ARN_MESSAGE,
    ConnectorConfig,
)

from airbyte_cdk.models import FailureType, Status
from airbyte_cdk.utils import AirbyteTracedException


ROLE_ARN = "arn:aws:iam::111111111111:role/example"
PLATFORM_ENV = {
    "AWS_ACCESS_KEY_ID": "platform-access-key",
    "AWS_SECRET_ACCESS_KEY": "platform-secret-key",
    "AWS_ASSUME_ROLE_EXTERNAL_ID": "workspace-external-id",
}


def _config(credentials: Mapping[str, Any]) -> Dict[str, Any]:
    return {
        "aws_account_id": "111111111111",
        "credentials": dict(credentials),
        "region": "us-east-1",
        "bucket_name": "datalake-bucket",
        "lakeformation_database_name": "test",
    }


def _user_config(**keys: Any) -> Dict[str, Any]:
    return _config({"credentials_title": "IAM User", **keys})


def _role_config() -> Dict[str, Any]:
    return _config({"credentials_title": "IAM Role", "role_arn": ROLE_ARN})


@pytest.fixture(autouse=True)
def isolated_aws_environment(monkeypatch: pytest.MonkeyPatch) -> None:
    for name in (*PLATFORM_ENV, "AWS_SESSION_TOKEN", "AWS_PROFILE", "DEPLOYMENT_MODE", "AIRBYTE_EDITION"):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setenv("AWS_EC2_METADATA_DISABLED", "true")
    monkeypatch.setenv("AWS_SHARED_CREDENTIALS_FILE", "/nonexistent")
    monkeypatch.setenv("AWS_CONFIG_FILE", "/nonexistent")


@pytest.fixture
def sts_client() -> mock.MagicMock:
    client = mock.MagicMock()
    client.assume_role.return_value = {
        "Credentials": {
            "AccessKeyId": "assumed-access-key",
            "SecretAccessKey": "assumed-secret-key",
            "SessionToken": "assumed-session-token",
            "Expiration": datetime.now(timezone.utc) + timedelta(hours=1),
        }
    }
    return client


def _assume_role(config: Mapping[str, Any], sts_client: mock.MagicMock) -> mock.MagicMock:
    """Builds the handler, resolves the role credentials and returns the mock that recorded every client creation."""
    with (
        mock.patch.object(botocore.session.Session, "create_client", return_value=sts_client) as create_client,
        mock.patch("destination_aws_datalake.aws.JSONFileCache", return_value={}),
    ):
        handler = AwsHandler(ConnectorConfig(**config), DestinationAwsDatalake())
        handler._session.get_credentials().get_frozen_credentials()
    return create_client


def _sts_client_keys(create_client: mock.MagicMock) -> Dict[str, Any]:
    sts_calls = [call for call in create_client.call_args_list if call.args[:1] == ("sts",)]
    assert len(sts_calls) == 1
    return {name: sts_calls[0].kwargs[name] for name in ("aws_access_key_id", "aws_secret_access_key")}


@pytest.mark.parametrize(
    "keys",
    [
        pytest.param({"aws_access_key_id": "", "aws_secret_access_key": ""}, id="both-empty"),
        pytest.param({"aws_access_key_id": "key-id", "aws_secret_access_key": ""}, id="empty-secret"),
        pytest.param({"aws_access_key_id": "", "aws_secret_access_key": "secret"}, id="empty-key-id"),
        pytest.param({"aws_access_key_id": "   ", "aws_secret_access_key": "\t\n"}, id="blank"),
        pytest.param({}, id="both-missing"),
        pytest.param({"aws_access_key_id": "key-id"}, id="missing-secret"),
        pytest.param({"aws_access_key_id": None, "aws_secret_access_key": None}, id="null"),
        pytest.param({"aws_access_key_id": 12345, "aws_secret_access_key": ["secret"]}, id="not-strings"),
    ],
)
@pytest.mark.parametrize("deployment_mode", ["OSS", "CLOUD"])
def test_user_mode_refuses_unusable_keys(monkeypatch: pytest.MonkeyPatch, keys: Mapping[str, Any], deployment_mode: str):
    monkeypatch.setenv("DEPLOYMENT_MODE", deployment_mode)

    with mock.patch("boto3.Session") as boto3_session, pytest.raises(AirbyteTracedException) as error:
        ConnectorConfig(**_user_config(**keys))

    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == MISSING_ACCESS_KEYS_MESSAGE
    boto3_session.assert_not_called()


def test_check_reports_unusable_keys_without_building_a_session():
    with mock.patch("destination_aws_datalake.destination.AwsHandler") as handler:
        status = DestinationAwsDatalake().check(mock.MagicMock(), _user_config(aws_access_key_id="", aws_secret_access_key=""))

    assert status.status == Status.FAILED
    assert status.message == MISSING_ACCESS_KEYS_MESSAGE
    handler.assert_not_called()


def test_user_mode_passes_the_configured_keys_to_the_session():
    config = ConnectorConfig(**_user_config(aws_access_key_id="key-id", aws_secret_access_key="secret"))

    with mock.patch("destination_aws_datalake.aws.boto3.Session") as boto3_session:
        AwsHandler(config, DestinationAwsDatalake())

    boto3_session.assert_called_once_with(aws_access_key_id="key-id", aws_secret_access_key="secret", region_name="us-east-1")


def test_role_mode_on_cloud_uses_the_platform_keys_and_external_id(monkeypatch: pytest.MonkeyPatch, sts_client: mock.MagicMock):
    monkeypatch.setenv("DEPLOYMENT_MODE", "CLOUD")
    for name, value in PLATFORM_ENV.items():
        monkeypatch.setenv(name, value)

    create_client = _assume_role(_role_config(), sts_client)

    assert _sts_client_keys(create_client) == {
        "aws_access_key_id": "platform-access-key",
        "aws_secret_access_key": "platform-secret-key",
    }
    sts_client.assume_role.assert_called_once_with(
        RoleArn=ROLE_ARN,
        RoleSessionName="airbyte-destination-aws-datalake",
        DurationSeconds=3600,
        ExternalId="workspace-external-id",
    )


@pytest.mark.parametrize("deployment_mode", ["cloud", "Cloud", "CLOUD"])
@pytest.mark.parametrize("cloud_env", ["DEPLOYMENT_MODE", "AIRBYTE_EDITION"])
@pytest.mark.parametrize("absent", [*PLATFORM_ENV, None])
@pytest.mark.parametrize("absent_value", [None, "", "  "])
def test_role_mode_on_cloud_requires_the_platform_environment(
    monkeypatch: pytest.MonkeyPatch, deployment_mode: str, cloud_env: str, absent: str, absent_value: str
):
    monkeypatch.setenv(cloud_env, deployment_mode)
    for name, value in PLATFORM_ENV.items():
        if absent is not None and name != absent:
            monkeypatch.setenv(name, value)
        elif absent_value is not None:
            monkeypatch.setenv(name, absent_value)

    with (
        mock.patch.object(botocore.session.Session, "create_client") as create_client,
        mock.patch("boto3.Session") as boto3_session,
        pytest.raises(AirbyteTracedException) as error,
    ):
        ConnectorConfig(**_role_config())

    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == MISSING_ASSUME_ROLE_ENVIRONMENT_MESSAGE
    create_client.assert_not_called()
    boto3_session.assert_not_called()


@pytest.mark.parametrize("deployment_mode", ["OSS", "CLOUD"])
@pytest.mark.parametrize(
    "credentials",
    [
        pytest.param({}, id="missing"),
        pytest.param({"role_arn": ""}, id="empty"),
        pytest.param({"role_arn": " \t"}, id="blank"),
        pytest.param({"role_arn": None}, id="null"),
        pytest.param({"role_arn": ["arn"]}, id="not-a-string"),
    ],
)
def test_role_mode_refuses_an_unusable_role_arn(monkeypatch: pytest.MonkeyPatch, credentials: Mapping[str, Any], deployment_mode: str):
    monkeypatch.setenv("DEPLOYMENT_MODE", deployment_mode)
    for name, value in PLATFORM_ENV.items():
        monkeypatch.setenv(name, value)

    with (
        mock.patch.object(botocore.session.Session, "create_client") as create_client,
        mock.patch("boto3.Session") as boto3_session,
        pytest.raises(AirbyteTracedException) as error,
    ):
        ConnectorConfig(**_config({"credentials_title": "IAM Role", **credentials}))

    assert error.value.failure_type == FailureType.config_error
    assert error.value.message == MISSING_ROLE_ARN_MESSAGE
    create_client.assert_not_called()
    boto3_session.assert_not_called()


def test_check_reports_missing_platform_environment_without_building_a_session(monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setenv("DEPLOYMENT_MODE", "CLOUD")

    with mock.patch("destination_aws_datalake.destination.AwsHandler") as handler:
        status = DestinationAwsDatalake().check(mock.MagicMock(), _role_config())

    assert status.status == Status.FAILED
    assert status.message == MISSING_ASSUME_ROLE_ENVIRONMENT_MESSAGE
    handler.assert_not_called()


@pytest.mark.parametrize("deployment_mode", [None, "OSS"])
def test_role_mode_outside_cloud_keeps_the_default_credential_chain(
    monkeypatch: pytest.MonkeyPatch, sts_client: mock.MagicMock, deployment_mode: str
):
    if deployment_mode:
        monkeypatch.setenv("DEPLOYMENT_MODE", deployment_mode)
    monkeypatch.setenv("AWS_ACCESS_KEY_ID", "host-access-key")
    monkeypatch.setenv("AWS_SECRET_ACCESS_KEY", "host-secret-key")

    create_client = _assume_role(_role_config(), sts_client)

    assert _sts_client_keys(create_client) == {"aws_access_key_id": "host-access-key", "aws_secret_access_key": "host-secret-key"}
    sts_client.assume_role.assert_called_once_with(
        RoleArn=ROLE_ARN, RoleSessionName="airbyte-destination-aws-datalake", DurationSeconds=3600
    )


def test_role_mode_outside_cloud_sends_the_external_id_when_it_is_set(monkeypatch: pytest.MonkeyPatch, sts_client: mock.MagicMock):
    for name, value in PLATFORM_ENV.items():
        monkeypatch.setenv(name, value)

    _assume_role(_role_config(), sts_client)

    assert sts_client.assume_role.call_args.kwargs["ExternalId"] == "workspace-external-id"
