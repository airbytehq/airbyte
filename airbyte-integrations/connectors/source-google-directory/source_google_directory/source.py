#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#


import logging
from datetime import datetime
from typing import Any, Iterable, List, Mapping

from airbyte_cdk.models import (
    AirbyteCatalog,
    AirbyteConnectionStatus,
    AirbyteMessage,
    AirbyteRecordMessage,
    AirbyteStateMessage,
    ConfiguredAirbyteCatalog,
    Status,
)
from airbyte_cdk.models import Type as MessageType
from airbyte_cdk.sources import Source

from .client import Client


class SourceGoogleDirectory(Source):
    """Full refresh source for Google Directory.

    The CDK removed `airbyte_cdk.sources.deprecated.base_source.BaseSource`, so this class keeps its
    `check`, `discover` and `read` behaviour. No stream supports incremental sync, so `read` ignores the state.
    """

    client_class = Client

    def _get_client(self, config: Mapping[str, Any]) -> Client:
        return self.client_class(**config)

    def check(self, logger: logging.Logger, config: Mapping[str, Any]) -> AirbyteConnectionStatus:
        alive, error = self._get_client(config).health_check()
        if not alive:
            return AirbyteConnectionStatus(status=Status.FAILED, message=str(error))
        return AirbyteConnectionStatus(status=Status.SUCCEEDED)

    def discover(self, logger: logging.Logger, config: Mapping[str, Any]) -> AirbyteCatalog:
        return AirbyteCatalog(streams=list(self._get_client(config).streams))

    def read(
        self,
        logger: logging.Logger,
        config: Mapping[str, Any],
        catalog: ConfiguredAirbyteCatalog,
        state: List[AirbyteStateMessage] = None,
    ) -> Iterable[AirbyteMessage]:
        client = self._get_client(config)

        logger.info(f"Starting syncing {self.name}")
        for configured_stream in catalog.streams:
            stream_name = configured_stream.stream.name
            try:
                logger.info(f"Syncing {stream_name} stream")
                for record in client.read_stream(configured_stream.stream):
                    now = int(datetime.now().timestamp()) * 1000
                    yield AirbyteMessage(
                        type=MessageType.RECORD, record=AirbyteRecordMessage(stream=stream_name, data=record, emitted_at=now)
                    )
            except Exception:
                logger.exception(f"Encountered an exception while reading stream {self.name}")
                raise
        logger.info(f"Finished syncing {self.name}")
