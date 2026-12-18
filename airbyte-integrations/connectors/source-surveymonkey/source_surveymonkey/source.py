#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import logging
from typing import Any, Iterator, List, Mapping, Optional, Tuple

import pendulum
import requests

from airbyte_cdk.models import (
    AirbyteConnectionStatus,
    AirbyteMessage,
    AirbyteStateMessage,
    ConfiguredAirbyteCatalog,
    Status,
)
from airbyte_cdk.sources import AbstractSource
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.sources.streams import Stream
from airbyte_cdk.sources.streams.concurrent.abstract_stream import AbstractStream
from airbyte_cdk.sources.streams.http.requests_native_auth import TokenAuthenticator
from airbyte_cdk.utils import AirbyteTracedException

from .streams import Surveys


SURVEYS_STREAM_NAME = "surveys"

"""
This file provides the necessary constructs to interpret a provided declarative YAML configuration file into
source connector.

WARNING: Do not modify this file.
"""


class _SurveysSource(AbstractSource):
    """Reads the Python `surveys` stream with the synchronous CDK loop, apart from the concurrent declarative streams."""

    def __init__(self, stream: Surveys):
        self._stream = stream

    def streams(self, config: Mapping[str, Any]) -> List[Stream]:
        return [self._stream]

    def check_connection(self, logger: logging.Logger, config: Mapping[str, Any]) -> Tuple[bool, Any]:
        raise NotImplementedError


class SourceSurveymonkey(YamlDeclarativeSource):
    SCOPES = {"responses_read_detail", "surveys_read", "users_read"}

    def __init__(
        self,
        catalog: Optional[ConfiguredAirbyteCatalog] = None,
        config: Optional[Mapping[str, Any]] = None,
        state: Optional[List[AirbyteStateMessage]] = None,
    ):
        super().__init__(path_to_yaml="manifest.yaml", catalog=catalog, config=config, state=state)

    @classmethod
    def _check_scopes(cls, response_json):
        granted_scopes = response_json["scopes"]["granted"]
        missed_scopes = cls.SCOPES - set(granted_scopes)
        if missed_scopes:
            return False, "missed required scopes: " + ", ".join(missed_scopes)
        return True, None

    @staticmethod
    def get_authenticator(config: Mapping[str, Any]):
        token = config.get("credentials", {}).get("access_token")
        if not token:
            token = config["access_token"]
        return TokenAuthenticator(token=token)

    def check(self, logger: logging.Logger, config: Mapping[str, Any]) -> AirbyteConnectionStatus:
        # The concurrent declarative source runs the manifest `check` component, so call the scope check here.
        check_succeeded, error = self.check_connection(logger, config)
        if not check_succeeded:
            return AirbyteConnectionStatus(status=Status.FAILED, message=repr(error))
        return AirbyteConnectionStatus(status=Status.SUCCEEDED)

    def check_connection(self, logger: logging.Logger, config: Mapping[str, Any]) -> Tuple[bool, Any]:
        # Check scopes
        try:
            authenticator = self.get_authenticator(config)
            response = requests.get(url="https://api.surveymonkey.com/v3/users/me", headers=authenticator.get_auth_header())
            response.raise_for_status()
            return self._check_scopes(response.json())
        except Exception as e:
            return False, repr(e)

        return super().check_connection(logger, config)

    def streams(self, config: Mapping[str, Any]) -> List[AbstractStream | Stream]:
        return [*super().streams(config=config), self._surveys_stream(config)]

    def _surveys_stream(self, config: Mapping[str, Any]) -> Surveys:
        authenticator = self.get_authenticator(config)
        start_date = pendulum.parse(config["start_date"])
        survey_ids = config.get("survey_ids", [])
        return Surveys(authenticator=authenticator, start_date=start_date, survey_ids=survey_ids)

    def read(
        self,
        logger: logging.Logger,
        config: Mapping[str, Any],
        catalog: ConfiguredAirbyteCatalog,
        state: Optional[List[AirbyteStateMessage]] = None,
    ) -> Iterator[AirbyteMessage]:
        # The concurrent declarative source reads only concurrent streams, so the Python `surveys` stream is read apart.
        declarative = [stream for stream in catalog.streams if stream.stream.name != SURVEYS_STREAM_NAME]
        surveys = [stream for stream in catalog.streams if stream.stream.name == SURVEYS_STREAM_NAME]
        declarative_error = None
        if declarative:
            try:
                yield from super().read(logger, config, ConfiguredAirbyteCatalog(streams=declarative), state)
            except AirbyteTracedException as error:
                # Read `surveys` also when a declarative stream fails, as the synchronous source did before CDK 7.
                declarative_error = error
        if surveys:
            yield from _SurveysSource(self._surveys_stream(config)).read(logger, config, ConfiguredAirbyteCatalog(streams=surveys), state)
        if declarative_error:
            raise declarative_error
