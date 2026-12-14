#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import enum
import os
from typing import Any, Optional

from airbyte_cdk.models import FailureType
from airbyte_cdk.utils import AirbyteTracedException, is_cloud_environment


MISSING_ACCESS_KEYS_MESSAGE = "IAM User authentication requires a non-empty Access Key Id and Secret Access Key."
MISSING_ROLE_ARN_MESSAGE = "IAM Role authentication requires a non-empty Target Role Arn."
MISSING_ASSUME_ROLE_ENVIRONMENT_MESSAGE = "IAM Role authentication is not available in this workspace. Use IAM User authentication."

ASSUME_ROLE_ACCESS_KEY_ENV = "AWS_ACCESS_KEY_ID"
ASSUME_ROLE_SECRET_KEY_ENV = "AWS_SECRET_ACCESS_KEY"
ASSUME_ROLE_EXTERNAL_ID_ENV = "AWS_ASSUME_ROLE_EXTERNAL_ID"


def _config_error(message: str) -> AirbyteTracedException:
    return AirbyteTracedException(message=message, internal_message=message, failure_type=FailureType.config_error)


def _is_non_blank_string(value: Any) -> bool:
    return isinstance(value, str) and bool(value.strip())


def _non_blank_env(name: str) -> Optional[str]:
    value = os.environ.get(name)
    return value if _is_non_blank_string(value) else None


def is_airbyte_cloud() -> bool:
    return is_cloud_environment() or os.environ.get("AIRBYTE_EDITION", "").strip().casefold() == "cloud"


class CredentialsType(enum.Enum):
    IAM_ROLE = "IAM Role"
    IAM_USER = "IAM User"

    @staticmethod
    def from_string(s: str):
        if s == "IAM Role":
            return CredentialsType.IAM_ROLE
        elif s == "IAM User":
            return CredentialsType.IAM_USER
        else:
            raise ValueError(f"Unknown auth mode: {s}")


class OutputFormat(enum.Enum):
    PARQUET = "Parquet"
    JSONL = "JSONL"

    @staticmethod
    def from_string(s: str):
        if s == "Parquet":
            return OutputFormat.PARQUET

        return OutputFormat.JSONL


class CompressionCodec(enum.Enum):
    SNAPPY = "SNAPPY"
    GZIP = "GZIP"
    ZSTD = "ZSTD"
    UNCOMPRESSED = "UNCOMPRESSED"

    @staticmethod
    def from_config(str: str):
        if str == "SNAPPY":
            return CompressionCodec.SNAPPY
        elif str == "GZIP":
            return CompressionCodec.GZIP
        elif str == "ZSTD":
            return CompressionCodec.ZSTD

        return CompressionCodec.UNCOMPRESSED


class PartitionOptions(enum.Enum):
    NONE = "NO PARTITIONING"
    DATE = "DATE"
    YEAR = "YEAR"
    MONTH = "MONTH"
    DAY = "DAY"
    YEAR_MONTH = "YEAR/MONTH"
    YEAR_MONTH_DAY = "YEAR/MONTH/DAY"

    @staticmethod
    def from_string(s: str):
        if s == "DATE":
            return PartitionOptions.DATE
        elif s == "YEAR":
            return PartitionOptions.YEAR
        elif s == "MONTH":
            return PartitionOptions.MONTH
        elif s == "DAY":
            return PartitionOptions.DAY
        elif s == "YEAR/MONTH":
            return PartitionOptions.YEAR_MONTH
        elif s == "YEAR/MONTH/DAY":
            return PartitionOptions.YEAR_MONTH_DAY

        return PartitionOptions.NONE


class ConnectorConfig:
    def __init__(
        self,
        aws_account_id: str = None,
        region: str = None,
        credentials: dict = None,
        bucket_name: str = None,
        bucket_prefix: str = None,
        lakeformation_database_name: str = None,
        lakeformation_database_default_tag_key: str = None,
        lakeformation_database_default_tag_values: str = None,
        lakeformation_governed_tables: bool = False,
        glue_catalog_float_as_decimal: bool = False,
        table_name: str = None,
        format: dict = {},
        partitioning: str = None,
    ):
        self.aws_account_id = aws_account_id
        self.credentials = credentials
        self.credentials_type = CredentialsType.from_string(credentials.get("credentials_title"))
        self.region = region
        self.bucket_name = bucket_name
        self.bucket_prefix = bucket_prefix
        self.lakeformation_database_name = lakeformation_database_name
        self.lakeformation_database_default_tag_key = lakeformation_database_default_tag_key
        self.lakeformation_database_default_tag_values = lakeformation_database_default_tag_values
        self.lakeformation_governed_tables = lakeformation_governed_tables
        self.glue_catalog_float_as_decimal = glue_catalog_float_as_decimal
        self.table_name = table_name

        self.format_type = OutputFormat.from_string(format.get("format_type", OutputFormat.PARQUET.value))
        self.compression_codec = CompressionCodec.from_config(format.get("compression_codec", CompressionCodec.UNCOMPRESSED.value))

        self.partitioning = PartitionOptions.from_string(partitioning)

        if self.credentials_type == CredentialsType.IAM_USER:
            self.aws_access_key = self.credentials.get("aws_access_key_id")
            self.aws_secret_key = self.credentials.get("aws_secret_access_key")
            # boto3 treats empty keys as absent and resolves credentials from the process environment instead.
            if not (_is_non_blank_string(self.aws_access_key) and _is_non_blank_string(self.aws_secret_key)):
                raise _config_error(MISSING_ACCESS_KEYS_MESSAGE)
        elif self.credentials_type == CredentialsType.IAM_ROLE:
            self.role_arn = self.credentials.get("role_arn")
            if not _is_non_blank_string(self.role_arn):
                raise _config_error(MISSING_ROLE_ARN_MESSAGE)
            self.assume_role_external_id = _non_blank_env(ASSUME_ROLE_EXTERNAL_ID_ENV)
            self.assume_role_access_key = None
            self.assume_role_secret_key = None
            if is_airbyte_cloud():
                # On Airbyte Cloud the role is assumed only with the keys and the external id that the platform supplies.
                self.assume_role_access_key = _non_blank_env(ASSUME_ROLE_ACCESS_KEY_ENV)
                self.assume_role_secret_key = _non_blank_env(ASSUME_ROLE_SECRET_KEY_ENV)
                if not (self.assume_role_access_key and self.assume_role_secret_key and self.assume_role_external_id):
                    raise _config_error(MISSING_ASSUME_ROLE_ENVIRONMENT_MESSAGE)
        else:
            raise Exception("Auth Mode not recognized.")

    def __str__(self):
        return f"<S3Bucket(AwsAccountId={self.aws_account_id},Region={self.region},Bucket={self.bucket_name}>"
