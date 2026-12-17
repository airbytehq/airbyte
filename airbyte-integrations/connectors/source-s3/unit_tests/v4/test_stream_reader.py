#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#


import io
import logging
from datetime import datetime, timedelta
from itertools import product
from typing import Any, Dict, List, Optional, Set
from unittest.mock import ANY, MagicMock, Mock, PropertyMock, call, patch

import boto3
import pytest
from botocore import UNSIGNED
from botocore.awsrequest import AWSResponse
from botocore.exceptions import ClientError, EndpointConnectionError
from botocore.stub import Stubber
from moto import mock_sts
from pydantic.v1 import AnyUrl
from source_s3.v4.config import Config
from source_s3.v4.stream_reader import SourceS3StreamReader

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.file_based.config.abstract_file_based_spec import AbstractFileBasedSpec
from airbyte_cdk.sources.file_based.exceptions import CustomFileBasedException, ErrorListingFiles, FileBasedSourceError
from airbyte_cdk.sources.file_based.file_based_stream_reader import FileReadMode
from airbyte_cdk.sources.file_based.remote_file import RemoteFile
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


logger = logging.Logger("")


def _iam_user_credentials():
    return {"auth_type": "iam_user", "aws_access_key_id": "test", "aws_secret_access_key": "test"}


endpoint_values = ["https://fake.com", None]
_get_matching_files_cases = [
    pytest.param([], [], False, set(), id="no-files-match-if-no-globs"),
    pytest.param(
        ["**"],
        [
            {"Key": "file1.csv", "LastModified": datetime.now()},
            {"Key": "a/file2.csv", "LastModified": datetime.now()},
            {"Key": "a/b/file3.csv", "LastModified": datetime.now()},
            {"Key": "a/b/c/file4.csv", "LastModified": datetime.now()},
        ],
        False,
        {"file1.csv", "a/file2.csv", "a/b/file3.csv", "a/b/c/file4.csv"},
        id="all-files-match-single-page",
    ),
    pytest.param(
        ["**"],
        [
            {"Key": "file1.csv", "LastModified": datetime.now()},
            {"Key": "a/file2.csv", "LastModified": datetime.now()},
            {"Key": "a/b/file3.csv", "LastModified": datetime.now()},
            {"Key": "a/b/c/file4.csv", "LastModified": datetime.now()},
        ],
        True,
        {"file1.csv", "a/file2.csv", "a/b/file3.csv", "a/b/c/file4.csv"},
        id="all-files-match-multiple-pages",
    ),
    pytest.param(
        ["**/*.csv"],
        [
            {"Key": "file1.csv", "LastModified": datetime.now()},
            {"Key": "a/file2.csv", "LastModified": datetime.now()},
            {"Key": "a/b/file3.jsonl", "LastModified": datetime.now()},
            {"Key": "a/b/c/file4.jsonl", "LastModified": datetime.now()},
        ],
        True,
        {"file1.csv", "a/file2.csv"},
        id="nonmatching-files-are-filtered",
    ),
    pytest.param(
        ["a/*.csv", "a/*.jsonl"],
        [
            {"Key": "file1.csv", "LastModified": datetime.now()},
            {"Key": "file2.jsonl", "LastModified": datetime.now()},
            {"Key": "a/file3.csv", "LastModified": datetime.now()},
            {"Key": "a/file4.jsonl", "LastModified": datetime.now()},
        ],
        True,
        {"a/file3.csv", "a/file4.jsonl"},
        id="nonmatching-files-are-filtered-multiple-prefixes",
    ),
    pytest.param(
        ["**", "a/*.jsonl"],
        [
            {"Key": "file1.csv", "LastModified": datetime.now()},
            {"Key": "file2.jsonl", "LastModified": datetime.now()},
            {"Key": "a/file3.csv", "LastModified": datetime.now()},
            {"Key": "a/file4.jsonl", "LastModified": datetime.now()},
        ],
        True,
        {"file1.csv", "file2.jsonl", "a/file3.csv", "a/file4.jsonl"},
        id="files-matching-multiple-prefixes-only-listed-once",
    ),
    pytest.param(
        ["**"],
        [
            {"Key": "file1.csv", "LastModified": datetime.now()},
            {"Key": "file2.jsonl", "LastModified": datetime.now()},
            {"Key": "file3.csv", "LastModified": datetime.now()},
            {"Key": "file3.csv", "LastModified": datetime.now()},
        ],
        True,
        {"file1.csv", "file2.jsonl", "file3.csv"},
        id="duplicate-files-only-listed-once",
    ),
]

get_matching_files_cases = []
for original_case, endpoint_value in product(_get_matching_files_cases, endpoint_values):
    params = list(original_case.values) + [endpoint_value]
    test_case = pytest.param(*params, id=original_case.id + f"-endpoint-{endpoint_value}")
    get_matching_files_cases.append(test_case)


@pytest.mark.parametrize("globs,mocked_response,multiple_pages,expected_uris,endpoint", get_matching_files_cases)
def test_get_matching_files(
    globs: List[str], mocked_response: List[Dict[str, Any]], multiple_pages: bool, expected_uris: Set[str], endpoint: Optional[str]
):
    reader = SourceS3StreamReader()
    try:
        aws_access_key_id = aws_secret_access_key = None if endpoint else "test"
        reader.config = Config(
            bucket="test",
            credentials=(
                {"auth_type": "default_credentials"}
                if endpoint
                else {
                    "auth_type": "iam_user",
                    "aws_access_key_id": aws_access_key_id,
                    "aws_secret_access_key": aws_secret_access_key,
                }
            ),
            streams=[],
            endpoint=endpoint,
        )
    except Exception as exc:
        raise exc

    with patch.object(SourceS3StreamReader, "s3_client", new_callable=MagicMock) as mock_s3_client:
        _setup_mock_s3_client(mock_s3_client, mocked_response, multiple_pages)
        files = list(reader.get_matching_files(globs, None, logger))
        assert set(f.uri for f in files) == expected_uris


def _setup_mock_s3_client(mock_s3_client, mocked_response, multiple_pages):
    responses = []
    if multiple_pages and len(mocked_response) > 1:
        # Split the mocked_response for pagination simulation
        first_half = mocked_response[: len(mocked_response) // 2]
        second_half = mocked_response[len(mocked_response) // 2 :]

        responses.append(
            {
                "IsTruncated": True,
                "Contents": first_half,
                "KeyCount": len(first_half),
                "NextContinuationToken": "token",
            }
        )

        responses.append(
            {
                "IsTruncated": False,
                "Contents": second_half,
                "KeyCount": len(second_half),
            }
        )
    else:
        responses.append(
            {
                "IsTruncated": False,
                "Contents": mocked_response,
                "KeyCount": len(mocked_response),
            }
        )

    def list_objects_v2_side_effect(Bucket, Prefix=None, ContinuationToken=None, **kwargs):
        if ContinuationToken == "token":
            return responses[1]
        return responses[0]

    mock_s3_client.list_objects_v2 = MagicMock(side_effect=list_objects_v2_side_effect)


def _split_mocked_response(mocked_response, multiple_pages):
    if not multiple_pages:
        return mocked_response, []
    split_index = len(mocked_response) // 2
    return mocked_response[:split_index], mocked_response[split_index:]


@patch("boto3.client")
def test_given_multiple_pages_when_get_matching_files_then_pass_continuation_token(boto3_client_mock) -> None:
    boto3_client_mock.return_value.list_objects_v2.side_effect = [
        {
            "Contents": [{"Key": "1", "LastModified": datetime.now()}, {"Key": "2", "LastModified": datetime.now()}],
            "KeyCount": 2,
            "NextContinuationToken": "a key",
        },
        {"Contents": [{"Key": "1", "LastModified": datetime.now()}, {"Key": "2", "LastModified": datetime.now()}], "KeyCount": 2},
    ]
    reader = SourceS3StreamReader()
    reader.config = Config(
        bucket="test",
        credentials={
            "auth_type": "iam_user",
            "aws_access_key_id": "aws_access_key_id",
            "aws_secret_access_key": "aws_secret_access_key",
        },
        streams=[],
        endpoint=None,
    )
    list(reader.get_matching_files(["**"], None, logger))
    assert boto3_client_mock.return_value.list_objects_v2.call_count == 2
    assert "ContinuationToken" in boto3_client_mock.return_value.list_objects_v2.call_args_list[1].kwargs


def test_get_matching_files_exception():
    reader = SourceS3StreamReader()
    reader.config = Config(bucket="test", credentials=_iam_user_credentials(), streams=[])
    stub = Stubber(reader.s3_client)
    stub.add_client_error("list_objects_v2")
    stub.activate()
    with pytest.raises(ErrorListingFiles) as exc:
        list(reader.get_matching_files(["*"], None, logger))
    stub.deactivate()
    assert FileBasedSourceError.ERROR_LISTING_FILES.value in exc.value.args[0]


def test_get_matching_files_without_config_raises_exception():
    with pytest.raises(ValueError):
        next(SourceS3StreamReader().get_matching_files([], None, logger))


def test_open_file_without_config_raises_exception():
    with pytest.raises(ValueError):
        with SourceS3StreamReader().open_file(RemoteFile(uri="", last_modified=datetime.now()), FileReadMode.READ, None, logger) as fp:
            fp.read()


@patch("smart_open.open")
def test_open_file_calls_any_open_with_the_right_encoding(smart_open_mock):
    smart_open_mock.return_value = io.BytesIO()
    reader = SourceS3StreamReader()
    reader.config = Config(bucket="test", credentials=_iam_user_credentials(), streams=[])
    try:
        reader.config = Config(
            bucket="test",
            credentials=_iam_user_credentials(),
            streams=[],
            endpoint=None,
        )
    except Exception as exc:
        raise exc

    encoding = "utf8"
    with reader.open_file(RemoteFile(uri="", last_modified=datetime.now()), FileReadMode.READ, encoding, logger) as fp:
        fp.read()

    assert smart_open_mock.call_args.args == ("s3://test/",)
    assert smart_open_mock.call_args.kwargs["mode"] == FileReadMode.READ.value
    assert smart_open_mock.call_args.kwargs["encoding"] == encoding


@patch("source_s3.v4.stream_reader.SourceS3StreamReader.file_size")
@patch("boto3.client")
def test_upload(mock_boto_client, s3_reader_file_size_mock):
    s3_reader_file_size_mock.return_value = 100

    mock_s3_client_instance = Mock()
    mock_boto_client.return_value = mock_s3_client_instance
    mock_s3_client_instance.download_file.return_value = None

    reader = SourceS3StreamReader()
    bucket_name = "test"
    reader.config = Config(
        bucket=bucket_name,
        credentials=_iam_user_credentials(),
        streams=[],
        endpoint=None,
        delivery_method={"delivery_type": "use_file_transfer"},
    )
    file_folder = "directory"
    file_name = "file.txt"
    test_file_path = f"{file_folder}/{file_name}"
    file_record_data, file_reference = reader.upload(RemoteFile(uri=test_file_path, last_modified=datetime.now()), test_file_path, logger)

    assert file_record_data.bytes == 100
    assert file_record_data.folder == file_folder
    assert file_record_data.file_name == file_name
    assert file_record_data.source_uri == f"s3://{bucket_name}/{test_file_path}"

    assert file_reference.file_size_bytes == 100
    assert file_reference.source_file_relative_path == ANY
    assert file_reference.staging_file_url.endswith(test_file_path)


def test_get_s3_client_without_config_raises_exception():
    with pytest.raises(ValueError):
        SourceS3StreamReader().s3_client


def test_cannot_set_wrong_config_type():
    stream_reader = SourceS3StreamReader()

    class OtherConfig(AbstractFileBasedSpec):
        def documentation_url(cls) -> AnyUrl:
            return AnyUrl("https://fake.com", scheme="https")

    other_config = OtherConfig(streams=[])
    with pytest.raises(AssertionError):
        stream_reader.config = other_config


@mock_sts
@patch("source_s3.v4.stream_reader.boto3.client")
def test_get_iam_s3_client(boto3_client_mock):
    # Mock the STS client assume_role method
    boto3_client_mock.return_value.assume_role.return_value = {
        "Credentials": {
            "AccessKeyId": "assumed_access_key_id",
            "SecretAccessKey": "assumed_secret_access_key",
            "SessionToken": "assumed_session_token",
            "Expiration": datetime.now(),
        }
    }

    # Instantiate your stream reader and set the config
    reader = SourceS3StreamReader()
    reader.config = Config(
        bucket="test",
        credentials={"auth_type": "iam_role", "role_arn": "arn:aws:iam::123456789012:role/my-role"},
        streams=[],
        endpoint=None,
    )

    # Call _get_iam_s3_client
    s3_client = reader._get_iam_s3_client({})

    # Assertions to validate the s3 client
    assert s3_client is not None


@pytest.fixture
def role_reader(monkeypatch):
    for name in ("AIRBYTE_EDITION", "DEPLOYMENT_MODE", "AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_ASSUME_ROLE_EXTERNAL_ID"):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.delenv("AWS_SESSION_TOKEN", raising=False)
    reader = SourceS3StreamReader()
    reader.config = Config(
        bucket="test",
        credentials={"auth_type": "iam_role", "role_arn": "arn:aws:iam::123456789012:role/my-role"},
        streams=[],
    )
    return reader


@pytest.mark.parametrize("cloud_signal", ["AIRBYTE_EDITION", "DEPLOYMENT_MODE"])
@pytest.mark.parametrize("missing_value", [None, "", " \t"])
@pytest.mark.parametrize("missing_name", ["AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_ASSUME_ROLE_EXTERNAL_ID"])
def test_cloud_iam_role_rejects_incomplete_bootstrap_before_creating_clients(
    role_reader, monkeypatch, cloud_signal, missing_name, missing_value
):
    monkeypatch.setenv(cloud_signal, "cLoUd")
    for name in ("AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_ASSUME_ROLE_EXTERNAL_ID"):
        if name != missing_name:
            monkeypatch.setenv(name, "configured")
        elif missing_value is not None:
            monkeypatch.setenv(name, missing_value)

    with patch.object(boto3, "client") as client, patch.object(boto3, "Session") as session:
        with pytest.raises(AirbyteTracedException, match="S3 IAM Role authentication is unavailable") as raised:
            _ = role_reader.s3_client
        client.assert_not_called()
        session.assert_not_called()

    assert raised.value.failure_type == FailureType.config_error
    assert raised.value.message == (
        "S3 IAM Role authentication is unavailable because role assumption is not enabled for this Airbyte Cloud workspace. "
        "Contact Airbyte support to enable it, or use IAM User authentication."
    )


@pytest.mark.parametrize(
    "cloud_signal, external_id",
    [
        ("AIRBYTE_EDITION", "workspace-id"),
        ("DEPLOYMENT_MODE", "workspace-id"),
        (None, "custom-external-id"),
        (None, None),
        (None, " \t"),
    ],
)
@pytest.mark.parametrize("session_token", [None, " \t", "bootstrap-token"], ids=["without-token", "blank-token", "with-token"])
def test_iam_role_bootstrap_credentials_are_used_for_initial_assumption_and_refresh(
    role_reader, monkeypatch, cloud_signal, external_id, session_token
):
    if external_id:
        monkeypatch.setenv("AWS_ASSUME_ROLE_EXTERNAL_ID", external_id)
    if session_token is not None:
        monkeypatch.setenv("AWS_SESSION_TOKEN", session_token)
    if cloud_signal:
        monkeypatch.setenv(cloud_signal, "CLOUD")
        monkeypatch.setenv("AWS_ACCESS_KEY_ID", "bootstrap-key")
        monkeypatch.setenv("AWS_SECRET_ACCESS_KEY", "bootstrap-secret")

    with (
        patch.object(boto3, "client") as client,
        patch.object(boto3, "Session") as session,
        patch("source_s3.v4.stream_reader.RefreshableCredentials.create_from_metadata") as create_credentials,
    ):
        client.return_value.assume_role.return_value = {
            "Credentials": {
                "AccessKeyId": "assumed-key",
                "SecretAccessKey": "assumed-secret",
                "SessionToken": "assumed-token",
                "Expiration": datetime.now(),
            }
        }
        assert role_reader.s3_client is session.return_value.client.return_value
        refresh = create_credentials.call_args.kwargs["refresh_using"]
        assert refresh() == create_credentials.call_args.kwargs["metadata"]

    bootstrap_keys = {"aws_access_key_id": "bootstrap-key", "aws_secret_access_key": "bootstrap-secret"} if cloud_signal else {}
    if cloud_signal and session_token and session_token.strip():
        bootstrap_keys["aws_session_token"] = session_token
    assert client.call_args_list == [call("sts", **bootstrap_keys)] * 2
    normalized_external_id = (external_id or "").strip()
    assume_role = call(
        RoleArn="arn:aws:iam::123456789012:role/my-role",
        RoleSessionName="airbyte-source-s3",
        **({"ExternalId": normalized_external_id} if normalized_external_id else {}),
    )
    assert client.return_value.assume_role.call_args_list == [assume_role] * 2


@pytest.mark.parametrize(
    "credentials, expected_kwargs",
    [
        pytest.param({"auth_type": "default_credentials"}, {}, id="default-credentials"),
        pytest.param(
            {
                "auth_type": "iam_user",
                "aws_access_key_id": "access",
                "aws_secret_access_key": "secret",
            },
            {"aws_access_key_id": "access", "aws_secret_access_key": "secret"},
            id="iam-user",
        ),
    ],
)
@patch("source_s3.v4.stream_reader.boto3.client")
def test_s3_client_uses_selected_non_role_credentials(boto3_client_mock, credentials, expected_kwargs):
    reader = SourceS3StreamReader()
    reader.config = Config(bucket="test", credentials=credentials, streams=[])

    reader.s3_client

    boto3_client_mock.assert_called_once_with("s3", **expected_kwargs)


@pytest.mark.parametrize(
    "endpoint, expected_addressing_style",
    [
        pytest.param(None, None, id="aws"),
        pytest.param("https://s3.example.com", "auto", id="custom-endpoint"),
    ],
)
@patch("source_s3.v4.stream_reader.is_cloud_environment", return_value=True)
@patch("source_s3.v4.stream_reader.boto3.client")
def test_s3_client_is_unsigned_for_default_credentials_on_cloud(boto3_client_mock, _, endpoint, expected_addressing_style):
    reader = SourceS3StreamReader()
    reader.config = Config(bucket="test", credentials={"auth_type": "default_credentials"}, streams=[], endpoint=endpoint)

    reader.s3_client

    boto3_client_mock.assert_called_once()
    client_config = boto3_client_mock.call_args.kwargs["config"]
    assert client_config.signature_version is UNSIGNED
    assert (client_config.s3 or {}).get("addressing_style") == expected_addressing_style
    assert boto3_client_mock.call_args.kwargs.get("endpoint_url") == endpoint


@patch("source_s3.v4.stream_reader.is_cloud_environment", return_value=True)
@patch("source_s3.v4.stream_reader.boto3.client")
def test_s3_client_keeps_the_configured_keys_for_iam_user_on_cloud(boto3_client_mock, _):
    reader = SourceS3StreamReader()
    reader.config = Config(bucket="test", credentials=_iam_user_credentials(), streams=[])

    reader.s3_client

    boto3_client_mock.assert_called_once_with("s3", aws_access_key_id="test", aws_secret_access_key="test")


def test_s3_client_rejects_an_unknown_credentials_type():
    reader = SourceS3StreamReader()
    reader.config = Config(bucket="test", credentials=_iam_user_credentials(), streams=[])
    reader.config.credentials = object()

    with pytest.raises(ValueError, match="Unsupported credentials type"):
        reader.s3_client


class _EmptyListingBody:
    def stream(self, *args, **kwargs):
        return iter(
            [
                b'<?xml version="1.0"?><ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">'
                b"<Name>test</Name><KeyCount>0</KeyCount><IsTruncated>false</IsTruncated></ListBucketResult>"
            ]
        )


@pytest.mark.parametrize(
    "is_cloud, expect_signed_with_environment_keys",
    [
        pytest.param(True, False, id="cloud-sends-anonymous-requests"),
        pytest.param(False, True, id="self-managed-uses-the-default-credential-chain"),
    ],
)
def test_default_credentials_request_signing_with_keys_in_the_environment(monkeypatch, is_cloud, expect_signed_with_environment_keys):
    monkeypatch.setenv("AWS_ACCESS_KEY_ID", "AKIAENVIRONMENTKEY00")
    monkeypatch.setenv("AWS_SECRET_ACCESS_KEY", "environment-secret")
    monkeypatch.delenv("AWS_SESSION_TOKEN", raising=False)
    monkeypatch.delenv("AWS_PROFILE", raising=False)
    # boto3.client() reuses a module-level session that caches the credentials it resolved first.
    monkeypatch.setattr(boto3, "DEFAULT_SESSION", None)
    sent_requests = []

    def answer_without_network(request, **kwargs):
        sent_requests.append(request)
        return AWSResponse(request.url, 200, {"content-type": "application/xml"}, _EmptyListingBody())

    reader = SourceS3StreamReader()
    reader.config = Config(bucket="test", region_name="us-east-1", credentials={"auth_type": "default_credentials"}, streams=[])

    with patch("source_s3.v4.stream_reader.is_cloud_environment", return_value=is_cloud):
        reader.s3_client.meta.events.register("before-send.s3.*", answer_without_network)
        reader.check_bucket_access(logger)

    assert len(sent_requests) == 1
    authorization = sent_requests[0].headers.get("Authorization")
    if expect_signed_with_environment_keys:
        assert b"AKIAENVIRONMENTKEY00" in authorization
    else:
        assert authorization is None


def test_s3_client_uses_assume_role_for_iam_role(mocker):
    reader = SourceS3StreamReader()
    reader.config = Config(
        bucket="test",
        credentials={"auth_type": "iam_role", "role_arn": "arn:aws:iam::123456789012:role/my-role"},
        streams=[],
    )
    get_iam_s3_client = mocker.patch.object(reader, "_get_iam_s3_client", return_value=Mock())

    client = reader.s3_client

    assert client is get_iam_s3_client.return_value
    get_iam_s3_client.assert_called_once_with({})


@pytest.mark.parametrize(
    "start_date, last_modified_date, expected_result",
    (
        # True when file is new or modified after given start_date
        (datetime.now() - timedelta(days=180), datetime.now(), True),
        (
            datetime.strptime("2024-01-01T00:00:00Z", "%Y-%m-%dT%H:%M:%SZ"),
            datetime.strptime("2024-01-01T00:00:00Z", "%Y-%m-%dT%H:%M:%SZ"),
            True,
        ),
        # False when file is older than given start_date
        (datetime.now(), datetime.now() - timedelta(days=180), False),
    ),
)
def test_filter_file_by_start_date(start_date: datetime, last_modified_date: datetime, expected_result: bool) -> None:
    reader = SourceS3StreamReader()

    reader.config = Config(
        bucket="test",
        credentials=_iam_user_credentials(),
        streams=[],
        start_date=start_date.strftime("%Y-%m-%dT%H:%M:%SZ"),
    )

    assert expected_result == reader.is_modified_after_start_date(last_modified_date)


def _reader_for_bucket_check() -> SourceS3StreamReader:
    reader = SourceS3StreamReader()
    reader.config = Config(bucket="acme-exports", credentials={"auth_type": "default_credentials"}, streams=[])
    return reader


def test_check_bucket_access_lists_one_object():
    reader = _reader_for_bucket_check()
    with patch.object(SourceS3StreamReader, "s3_client", new_callable=MagicMock) as s3_client:
        s3_client.list_objects_v2 = MagicMock(return_value={"KeyCount": 0})

        reader.check_bucket_access(logger)

    s3_client.list_objects_v2.assert_called_once_with(Bucket="acme-exports", MaxKeys=1)


@pytest.mark.parametrize(
    "error, expected_message",
    [
        pytest.param(
            ClientError({"Error": {"Code": "NoSuchBucket", "Message": "The specified bucket does not exist"}}, "ListObjectsV2"),
            "The bucket acme-exports does not exist.",
            id="no-such-bucket",
        ),
        pytest.param(
            ClientError({"Error": {"Code": "AccessDenied", "Message": "Access Denied"}}, "ListObjectsV2"),
            "Airbyte cannot list the bucket 'acme-exports' with the configured credentials: AccessDenied Access Denied",
            id="access-denied",
        ),
        pytest.param(
            ClientError({"Error": {"Code": "InvalidAccessKeyId"}}, "ListObjectsV2"),
            "Airbyte cannot list the bucket 'acme-exports' with the configured credentials: InvalidAccessKeyId",
            id="invalid-key-without-message",
        ),
        pytest.param(
            EndpointConnectionError(endpoint_url="https://my-s3-endpoint.com"),
            "Airbyte could not reach the bucket 'acme-exports': Could not connect to the endpoint URL: \"https://my-s3-endpoint.com\"",
            id="unreachable-endpoint",
        ),
    ],
)
def test_check_bucket_access_raises_a_config_error(error, expected_message):
    reader = _reader_for_bucket_check()
    with patch.object(SourceS3StreamReader, "s3_client", new_callable=MagicMock) as s3_client:
        s3_client.list_objects_v2 = MagicMock(side_effect=error)

        with pytest.raises(CustomFileBasedException) as exc_info:
            reader.check_bucket_access(logger)

    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.message == expected_message


def test_check_bucket_access_reports_a_client_creation_failure():
    reader = _reader_for_bucket_check()
    with patch.object(SourceS3StreamReader, "s3_client", new_callable=PropertyMock, side_effect=RuntimeError("STS says no")):
        with pytest.raises(CustomFileBasedException) as exc_info:
            reader.check_bucket_access(logger)

    assert exc_info.value.failure_type == FailureType.config_error
    assert exc_info.value.message == "Airbyte could not reach the bucket 'acme-exports': STS says no"
