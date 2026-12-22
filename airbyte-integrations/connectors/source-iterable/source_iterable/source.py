#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import logging
from typing import Any, Iterator, List, Mapping, Optional, Tuple

from airbyte_cdk.models import AirbyteMessage, AirbyteStateMessage, ConfiguredAirbyteCatalog
from airbyte_cdk.sources import AbstractSource
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.sources.streams import Stream
from airbyte_cdk.sources.streams.http.requests_native_auth import TokenAuthenticator
from airbyte_cdk.utils import AirbyteTracedException

from .streams import (
    CampaignsMetrics,
    CustomEvent,
    EmailBounce,
    EmailClick,
    EmailComplaint,
    EmailOpen,
    EmailSend,
    EmailSendSkip,
    EmailSubscribe,
    EmailUnsubscribe,
    HostedUnsubscribeClick,
    InAppClick,
    InAppClose,
    InAppDelete,
    InAppDelivery,
    InAppOpen,
    InAppSend,
    InAppSendSkip,
    InboxMessageImpression,
    InboxSession,
    Purchase,
    PushBounce,
    PushOpen,
    PushSend,
    PushSendSkip,
    PushUninstall,
    SmsBounce,
    SmsClick,
    SmsReceived,
    SmsSend,
    SmsSendSkip,
    SmsUsageInfo,
    Templates,
    Users,
    WebPushClick,
    WebPushSend,
    WebPushSendSkip,
)


"""
This file provides the necessary constructs to interpret a provided declarative YAML configuration file into
source connector.

WARNING: Do not modify this file.
"""


class _PythonStreamsSource(AbstractSource):
    """
    Reads the Python streams with the synchronous reader of `AbstractSource`.
    The concurrent declarative reader of CDK 7 reads only the streams that the manifest declares.
    """

    def __init__(self, streams: List[Stream]):
        self._streams = streams

    def streams(self, config: Mapping[str, Any]) -> List[Stream]:
        return self._streams

    def check_connection(self, logger: logging.Logger, config: Mapping[str, Any]) -> Tuple[bool, Any]:
        raise NotImplementedError("SourceIterable runs the connection check")


# Declarative Source
class SourceIterable(YamlDeclarativeSource):
    def __init__(
        self,
        catalog: Optional[ConfiguredAirbyteCatalog] = None,
        config: Optional[Mapping[str, Any]] = None,
        state: Optional[List[AirbyteStateMessage]] = None,
        **kwargs,
    ):
        super().__init__(catalog=catalog, config=config, state=state, **{"path_to_yaml": "manifest.yaml"})

    def streams(self, config: Mapping[str, Any]) -> List[Stream]:
        return [*super().streams(config=config), *self._python_streams(config)]

    def read(
        self,
        logger: logging.Logger,
        config: Mapping[str, Any],
        catalog: ConfiguredAirbyteCatalog,
        state: Optional[List[AirbyteStateMessage]] = None,
    ) -> Iterator[AirbyteMessage]:
        python_streams = self._python_streams(config)
        python_stream_names = {stream.name for stream in python_streams}
        declarative = [stream for stream in catalog.streams if stream.stream.name not in python_stream_names]
        python = [stream for stream in catalog.streams if stream.stream.name in python_stream_names]

        declarative_error = None
        if declarative:
            try:
                yield from super().read(logger, config, ConfiguredAirbyteCatalog(streams=declarative), state)
            except AirbyteTracedException as error:
                # The failed streams already sent their error trace messages. Read the Python streams before the sync fails,
                # as the synchronous reader of the earlier CDK did.
                declarative_error = error
        if python:
            yield from _PythonStreamsSource(python_streams).read(logger, config, ConfiguredAirbyteCatalog(streams=python), state)
        if declarative_error:
            raise declarative_error

    @staticmethod
    def _python_streams(config: Mapping[str, Any]) -> List[Stream]:
        authenticator = TokenAuthenticator(token=config["api_key"], auth_header="Api-Key", auth_method="")
        # end date is provided for integration tests only
        start_date, end_date = config["start_date"], config.get("end_date")
        lookback_window = config.get("lookback_window", 5)
        date_range = {"start_date": start_date, "end_date": end_date, "lookback_window": lookback_window}
        # CampaignsMetrics extends IterableStream (not IterableExportStream) and does not accept lookback_window
        campaigns_date_range = {"start_date": start_date, "end_date": end_date}
        region = config.get("region", "US")

        # TODO: migrate streams below to low code as slicer logic will be migrated to generator based
        return [
            CampaignsMetrics(authenticator=authenticator, region=region, **campaigns_date_range),
            Templates(authenticator=authenticator, region=region, **date_range),
            Users(authenticator=authenticator, region=region, **date_range),
            EmailBounce(authenticator=authenticator, region=region, **date_range),
            EmailClick(authenticator=authenticator, region=region, **date_range),
            EmailComplaint(authenticator=authenticator, region=region, **date_range),
            EmailOpen(authenticator=authenticator, region=region, **date_range),
            EmailSend(authenticator=authenticator, region=region, **date_range),
            EmailSendSkip(authenticator=authenticator, region=region, **date_range),
            EmailSubscribe(authenticator=authenticator, region=region, **date_range),
            EmailUnsubscribe(authenticator=authenticator, region=region, **date_range),
            PushSend(authenticator=authenticator, region=region, **date_range),
            PushSendSkip(authenticator=authenticator, region=region, **date_range),
            PushOpen(authenticator=authenticator, region=region, **date_range),
            PushUninstall(authenticator=authenticator, region=region, **date_range),
            PushBounce(authenticator=authenticator, region=region, **date_range),
            WebPushSend(authenticator=authenticator, region=region, **date_range),
            WebPushClick(authenticator=authenticator, region=region, **date_range),
            WebPushSendSkip(authenticator=authenticator, region=region, **date_range),
            InAppSend(authenticator=authenticator, region=region, **date_range),
            InAppOpen(authenticator=authenticator, region=region, **date_range),
            InAppClick(authenticator=authenticator, region=region, **date_range),
            InAppClose(authenticator=authenticator, region=region, **date_range),
            InAppDelete(authenticator=authenticator, region=region, **date_range),
            InAppDelivery(authenticator=authenticator, region=region, **date_range),
            InAppSendSkip(authenticator=authenticator, region=region, **date_range),
            InboxSession(authenticator=authenticator, region=region, **date_range),
            InboxMessageImpression(authenticator=authenticator, region=region, **date_range),
            SmsSend(authenticator=authenticator, region=region, **date_range),
            SmsBounce(authenticator=authenticator, region=region, **date_range),
            SmsClick(authenticator=authenticator, region=region, **date_range),
            SmsReceived(authenticator=authenticator, region=region, **date_range),
            SmsSendSkip(authenticator=authenticator, region=region, **date_range),
            SmsUsageInfo(authenticator=authenticator, region=region, **date_range),
            Purchase(authenticator=authenticator, region=region, **date_range),
            CustomEvent(authenticator=authenticator, region=region, **date_range),
            HostedUnsubscribeClick(authenticator=authenticator, region=region, **date_range),
        ]
