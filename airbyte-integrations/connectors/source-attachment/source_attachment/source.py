"""Run the CDK file loop over the application's token-fenced attachment queue."""

import os
from contextlib import ExitStack
from pathlib import Path

from airbyte_cdk.models import DestinationSyncMode, SyncMode
from airbyte_cdk.models.airbyte_protocol_serializers import AirbyteCatalogSerializer
from airbyte_cdk.sources.file_based.file_based_source import FileBasedSource
from airbyte_cdk.utils.traced_exception import AirbyteTracedException

from .config import require
from .cursor import AttachmentCursor
from .download import Authentication
from .errors import build_fatal_error
from .spec import SCHEMA, STREAM, AttachmentSpec, parse_attachment_spec
from .stream import AttachmentAvailability, AttachmentStream
from .stream_reader import AttachmentStreamReader


def discover():
    return {
        "type": "CATALOG",
        "catalog": {
            "streams": [
                {
                    "name": STREAM,
                    "json_schema": SCHEMA,
                    "supported_sync_modes": ["full_refresh"],
                    "source_defined_primary_key": [["attachment_row_id"]],
                    "is_file_based": True,
                }
            ]
        },
    }


def validate_catalog(catalog):
    require(len(catalog.streams) == 1, "FILE_TRANSFER_REQUIRED")
    stream = catalog.streams[0]
    require(stream.stream.name == STREAM, "FILE_TRANSFER_REQUIRED")
    require(stream.stream.namespace is None, "FILE_TRANSFER_REQUIRED")
    require(stream.sync_mode == SyncMode.full_refresh, "FILE_TRANSFER_REQUIRED")
    require(stream.include_files is True, "FILE_TRANSFER_REQUIRED")
    require(stream.destination_sync_mode == DestinationSyncMode.append, "FILE_TRANSFER_REQUIRED")


def validate_staging_directory(value):
    require(isinstance(value, str), "MISSING_STAGING_ROOT")
    require(bool(value), "MISSING_STAGING_ROOT")
    directory = Path(value)
    require(directory.is_absolute(), "MISSING_STAGING_ROOT")
    require(directory.is_dir(), "MISSING_STAGING_ROOT")
    return str(directory)


class SourceAttachment(FileBasedSource):
    def __init__(self, catalog=None, config=None, state=None, *, reader=None):
        super().__init__(
            stream_reader=reader if reader is not None else AttachmentStreamReader(),
            spec_class=AttachmentSpec,
            catalog=catalog,
            config=config,
            state=state,
            cursor_cls=AttachmentCursor,
            availability_strategy=AttachmentAvailability(),
        )

    def _get_parsed_config(self, config):
        try:
            return parse_attachment_spec(config)
        except Exception as error:
            raise build_fatal_error(error) from None

    def _make_default_stream(self, stream_config, cursor, parsed_config):
        return AttachmentStream(
            config=stream_config,
            catalog_schema=SCHEMA,
            stream_reader=self.stream_reader,
            availability_strategy=self.availability_strategy,
            discovery_policy=self.discovery_policy,
            parsers=self.parsers,
            validation_policy=self._validate_and_get_validation_policy(stream_config),
            errors_collector=self.errors_collector,
            cursor=cursor,
            use_file_transfer=True,
            preserve_directory_structure=True,
        )

    def check_connection(self, logger, config):
        try:
            parsed = self._get_parsed_config(config).attachment_config
            Authentication(parsed)
            with ExitStack() as resources:
                queue = self.stream_reader.queue_factory(parsed)
                resources.callback(queue.close)
                queue.check()
                resolver = self.stream_reader.resolver_factory(parsed, queue.conn)
                resources.callback(resolver.close)
                resolver.check()
            return True, None
        except AirbyteTracedException:
            raise
        except Exception as error:
            raise build_fatal_error(error) from None

    def discover(self, logger, config):
        self.check_connection(logger, config)
        return AirbyteCatalogSerializer.load(discover()["catalog"])

    def read(self, logger, config, catalog, state=None):
        with self.stream_reader.track_attempt(logger):
            try:
                validate_catalog(catalog)
                staging = validate_staging_directory(os.environ.get("AIRBYTE_STAGING_DIRECTORY"))
                with self.stream_reader.open_read(config, staging):
                    yield from super().read(logger, config, catalog, state)
            except AirbyteTracedException:
                raise
            except Exception as error:
                raise build_fatal_error(error) from None
