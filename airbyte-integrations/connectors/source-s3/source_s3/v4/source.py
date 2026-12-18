#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#
from __future__ import annotations

import logging
import sys
import traceback
from datetime import datetime
from pathlib import Path
from typing import Any, Dict, Mapping, Optional, Tuple

import orjson
from pydantic.v1.error_wrappers import ValidationError

from airbyte_cdk import (
    AirbyteEntrypoint,
    ConnectorSpecification,
    emit_configuration_as_airbyte_control_message,
    is_cloud_environment,
    launch,
)
from airbyte_cdk.models import (
    AirbyteErrorTraceMessage,
    AirbyteMessage,
    AirbyteTraceMessage,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteCatalogSerializer,
    FailureType,
    TraceType,
    Type,
)
from airbyte_cdk.sources.file_based.config.abstract_file_based_spec import AbstractFileBasedSpec
from airbyte_cdk.sources.file_based.config.file_based_stream_config import FileBasedStreamConfig
from airbyte_cdk.sources.file_based.config.validate_config_transfer_modes import (
    preserve_directory_structure,
    use_file_transfer,
)
from airbyte_cdk.sources.file_based.file_based_source import DEFAULT_CONCURRENCY, FileBasedSource
from airbyte_cdk.sources.file_based.stream.abstract_file_based_stream import (
    AbstractFileBasedStream,
)
from airbyte_cdk.sources.file_based.stream.cursor.abstract_file_based_cursor import (
    AbstractFileBasedCursor,
)
from airbyte_cdk.sources.utils.check_section import CHECK_SECTION_KEY
from airbyte_cdk.utils.traced_exception import AirbyteTracedException
from source_s3.source import SourceS3Spec
from source_s3.utils import airbyte_message_to_json
from source_s3.v4.availability_strategy import SourceS3AvailabilityStrategy
from source_s3.v4.config import SECTION_BUCKET, SECTION_FILES, Config
from source_s3.v4.cursor import Cursor
from source_s3.v4.legacy_config_transformer import LegacyConfigTransformer
from source_s3.v4.stream_reader import SourceS3StreamReader
from source_s3.v4.throttled_stream import ThrottledFileBasedStream


_V3_DEPRECATION_FIELD_MAPPING = {
    "dataset": "streams.name",
    "format": "streams.format",
    "path_pattern": "streams.globs",
    "provider": "bucket, credentials and endpoint",
    "schema": "streams.input_schema",
}


class SourceS3(FileBasedSource):
    _concurrency_level = DEFAULT_CONCURRENCY

    def check_section_connection(self, logger: logging.Logger, section: str, config: Mapping[str, Any]) -> Tuple[bool, Optional[Any]]:
        """
        Section checks for the stepped setup form, see the `sections` declared by `Config` and the CDK's
        `airbyte_cdk.sources.utils.check_section`. Each check validates the configuration collected up to its section:
        - `bucket`: the bucket exists and the credentials, endpoint and region let Airbyte list it. Nothing about
          streams is involved.
        - `files`: the streams complete the connector's part of the configuration, so this is the full check: every
          stream lists its files and parses one of them.
        - `review` is the last section, so the CDK runs the full check for it.
        """
        if section == SECTION_BUCKET:
            return self._check_bucket_section(logger, config)
        if section == SECTION_FILES:
            logger.info(f"Section '{section}' completes the connector configuration, running the full config check.")
            return self.check_connection(logger, config)
        raise AirbyteTracedException(
            message=f"Section '{section}' has no section check.",
            failure_type=FailureType.config_error,
        )

    def _check_bucket_section(self, logger: logging.Logger, config: Mapping[str, Any]) -> Tuple[bool, Optional[Any]]:
        for field in ("bucket", "credentials"):
            if not config.get(field):
                raise AirbyteTracedException(
                    message=f"The '{SECTION_BUCKET}' section check requires the '{field}' field.",
                    failure_type=FailureType.config_error,
                )
        try:
            # The streams belong to a later section; the parsed config needs the list to exist, not to be filled in.
            parsed_config = self._get_parsed_config({**config, "streams": []})
        except ValidationError as exc:
            raise AirbyteTracedException(
                message=f"Invalid configuration for the '{SECTION_BUCKET}' section: {exc}",
                internal_message=str(exc),
                failure_type=FailureType.config_error,
                exception=exc,
            )
        self.stream_reader.config = parsed_config
        self.stream_reader.check_bucket_access(logger)  # type: ignore[attr-defined]  # the reader is a SourceS3StreamReader
        return True, None

    def check_connection(self, logger: logging.Logger, config: Mapping[str, Any]) -> Tuple[bool, Optional[Any]]:
        normalized_config = dict(config)
        normalized_config["bucket"] = Config.normalize_bucket(config.get("bucket"))
        return super().check_connection(logger, normalized_config)

    def _make_default_stream(
        self,
        stream_config: FileBasedStreamConfig,
        cursor: Optional[AbstractFileBasedCursor],
        parsed_config: AbstractFileBasedSpec,
    ) -> AbstractFileBasedStream:
        """
        Return a throttled stream that limits per-slice STATE emission to once
        every 10 minutes. The unthrottled framework default emits a STATE
        message after every file; on streams with thousands of files, the
        platform/orchestrator buffer of state messages OOMs the replication
        pod before the destination ACKs them (oncall #12663). The final state
        of each sync is always force-emitted at end of stream.
        """
        return ThrottledFileBasedStream(
            config=stream_config,
            catalog_schema=self.stream_schemas.get(stream_config.name),
            stream_reader=self.stream_reader,
            availability_strategy=self.availability_strategy,
            discovery_policy=self.discovery_policy,
            parsers=self.parsers,
            validation_policy=self._validate_and_get_validation_policy(stream_config),
            errors_collector=self.errors_collector,
            cursor=cursor,
            use_file_transfer=use_file_transfer(parsed_config),
            preserve_directory_structure=preserve_directory_structure(parsed_config),
        )

    @classmethod
    def read_config(cls, config_path: str) -> Mapping[str, Any]:
        """
        Used to override the default read_config so that when the new file-based S3 connector processes a config
        in the legacy format, it can be transformed into the new config. This happens in entrypoint before we
        validate the config against the new spec.
        """
        config = super().read_config(config_path)
        if not SourceS3._is_v4_config(config):
            parsed_legacy_config = SourceS3Spec(**config)
            converted_config = LegacyConfigTransformer.convert(parsed_legacy_config)
            emit_configuration_as_airbyte_control_message(converted_config)
            return converted_config

        migrated_config = Config.migrate_legacy_credentials(config)
        if migrated_config is not None:
            emit_configuration_as_airbyte_control_message(migrated_config)
            return migrated_config
        return config

    def spec(self, *args: Any, **kwargs: Any) -> ConnectorSpecification:
        s3_spec = SourceS3Spec.schema()
        s4_spec = self.spec_class.schema()

        if s3_spec["properties"].keys() & s4_spec["properties"].keys():
            raise ValueError("Overlapping properties between V3 and V4")  # pragma: no cover

        for v3_property_key, v3_property_value in s3_spec["properties"].items():
            s4_spec["properties"][v3_property_key] = v3_property_value
            s4_spec["properties"][v3_property_key]["airbyte_hidden"] = True
            s4_spec["properties"][v3_property_key]["order"] += 100
            s4_spec["properties"][v3_property_key]["description"] = (
                SourceS3._create_description_with_deprecation_prefix(_V3_DEPRECATION_FIELD_MAPPING.get(v3_property_key, None))
                + s4_spec["properties"][v3_property_key]["description"]
            )
            self._clean_required_fields(s4_spec["properties"][v3_property_key])

        if is_cloud_environment():
            s4_spec["properties"]["endpoint"].update(
                {
                    "description": "Endpoint to an S3 compatible service. Leave empty to use AWS. "
                    "The custom endpoint must be secure, but the 'https' prefix is not required.",
                    "pattern": "^(?!http://).*$",  # ignore-https-check
                }
            )
            for credentials_option in s4_spec["properties"]["credentials"]["oneOf"]:
                if credentials_option["properties"]["auth_type"]["const"] == "default_credentials":
                    credentials_option["description"] = (
                        "Use for public buckets. Airbyte Cloud reads them with anonymous requests. "
                        "To read a private bucket, use IAM User or IAM Role."
                    )

        return ConnectorSpecification(
            documentationUrl=self.spec_class.documentation_url(),
            connectionSpecification=s4_spec,
        )

    @staticmethod
    def _is_v4_config(config: Mapping[str, Any]) -> bool:
        # A section check carries the fields collected so far only, which may not include the streams yet.
        return "streams" in config or CHECK_SECTION_KEY in config

    @staticmethod
    def _clean_required_fields(v3_field: Dict[str, Any]) -> None:
        """
        Not having V3 fields root level as part of the `required` field is not enough as the platform will create empty objects for those.
        For example, filling all non-hidden fields from the form will create a config like:
        ```
        {
          <...>
          "provider": {},
          <...>
        }
        ```

        As the field `provider` exists, the JSON validation will be applied and as `provider.bucket` is needed, the validation will fail
        with the following error:
        ```
          "errors": {
            "connectionConfiguration": {
              "provider": {
                "bucket": {
                  "message": "form.empty.error",
                  "type": "required"
                }
              }
            }
          }
        ```

        Hence, we need to make any V3 nested fields not required.
        """
        if "properties" not in v3_field:
            return

        v3_field["required"] = []
        for neste_field in v3_field["properties"]:
            SourceS3._clean_required_fields(neste_field)

    @staticmethod
    def _create_description_with_deprecation_prefix(new_fields: Optional[str]) -> str:  # pragma: no cover
        if new_fields:
            return f"Deprecated and will be removed soon. Please do not use this field anymore and use {new_fields} instead. "

        return "Deprecated and will be removed soon. Please do not use this field anymore. "

    @classmethod
    def launch(cls, args: list[str] | None = None) -> None:
        """Launch the source using the provided CLI args.

        If no args are provided, the launch args will be inferred automatically.

        In the future, we should consider moving this method to the Connector base class,
        so that all sources and destinations can launch themselves and so none of this
        code needs to live in the connector itself.
        """
        args = args or sys.argv[1:]
        catalog_path = AirbyteEntrypoint.extract_catalog(args)
        # TODO: Delete if not needed:
        # config_path = AirbyteEntrypoint.extract_config(args)
        # state_path = AirbyteEntrypoint.extract_state(args)

        source = cls.create(
            configured_catalog_path=Path(catalog_path) if catalog_path else None,
        )
        # The following function will wrap the execution in proper error handling.
        # Failures prior to here may not emit proper Airbyte TRACE or CONNECTION_STATUS messages.
        launch(
            source=source,
            args=args,
        )

    @classmethod
    def create(
        cls,
        *,
        configured_catalog_path: Path | str | None = None,
    ) -> SourceS3:
        """Create a new instance of the source.

        This is a bit of a hack because (1) the source needs the catalog early, and (2), the
        constructor asks for things that the caller won't know about, specifically: the stream
        reader class, the spec class, and the cursor class.

        We should consider refactoring the constructor so that these inputs don't need to be
        provided by the caller. This probably requires changes to the base class in the CDK.

        We prefer to fail in the `launch` method, where proper error handling is in place.
        """
        try:
            configured_catalog: ConfiguredAirbyteCatalog | None = (
                ConfiguredAirbyteCatalogSerializer.load(orjson.loads(Path(configured_catalog_path).read_text()))
                if configured_catalog_path
                else None
            )
        except Exception as ex:
            print(
                airbyte_message_to_json(
                    AirbyteMessage(
                        type=Type.TRACE,
                        trace=AirbyteTraceMessage(
                            type=TraceType.ERROR,
                            emitted_at=int(datetime.now().timestamp() * 1000),
                            error=AirbyteErrorTraceMessage(
                                message="Error starting the sync. This could be due to an invalid configuration or catalog. Please contact Support for assistance.",
                                stack_trace=traceback.format_exc(),
                                internal_message=str(ex),
                            ),
                        ),
                    ),
                    newline=True,
                )
            )
            # Ideally we'd call `raise` here, but sometimes the stack trace bleeds into
            # the Airbyte logs, which is not ideal. So we'll just exit with an error code instead.
            sys.exit(1)

        stream_reader = SourceS3StreamReader()

        return cls(
            # These are the defaults for the source. No need for a caller to change them:
            stream_reader=stream_reader,
            availability_strategy=SourceS3AvailabilityStrategy(stream_reader),
            spec_class=Config,
            cursor_cls=Cursor,
            # This is needed early. (We also will provide it again later.)
            catalog=configured_catalog,
            # These will be provided later, after we have wrapped proper error handling.
            config=None,
            state=None,
        )
