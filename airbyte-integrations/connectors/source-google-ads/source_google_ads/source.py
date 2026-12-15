#
# Copyright (c) 2025 Airbyte, Inc., all rights reserved.
#


import logging
import re
from typing import Any, Iterator, List, Mapping, Optional

from airbyte_cdk import AirbyteTracedException, FailureType
from airbyte_cdk.models import (
    AirbyteConnectionStatus,
    AirbyteMessage,
    AirbyteStateMessage,
    AirbyteStreamStatus,
    ConfiguredAirbyteCatalog,
    Status,
    StreamDescriptor,
    TraceType,
    Type,
)
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.sources.source import TState
from airbyte_cdk.sources.streams import Stream

from .components import GAQL, REPORT_REQUEST_OUTCOMES
from .google_ads import GoogleAds
from .models import CustomerModel
from .streams import (
    CustomerClient,
)


_TEMPLATE_OPENERS = ("{{", "{%", "{#")
# While a table name resolves, only a quoted literal lets the CDK's literal and YAML steps join text or decode an escape
# into a new `{`. So a table name may contain `{` or `\`, but not together with a quote.
_QUOTE_CHARACTERS = ("'", '"')
_CHARACTERS_REFUSED_WITH_A_QUOTE = ("{", "\\")
# The patterns from spec.json, applied the way JSON Schema applies them (a search).
_START_DATE_PATTERN = re.compile(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
_END_DATE_PATTERN = re.compile(r"^$|^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
_QUERY_VALIDATOR_URL = "https://developers.google.com/google-ads/api/fields/v23/query_validator"


def _config_error(position: str, problem: str) -> AirbyteTracedException:
    # The message names the position only, never the configured value.
    message = f"Invalid configuration: {position} {problem}"
    return AirbyteTracedException(message=message, internal_message=message, failure_type=FailureType.config_error)


def _has_template_opener(value: Any) -> bool:
    if isinstance(value, str):
        return any(opener in value for opener in _TEMPLATE_OPENERS)
    if isinstance(value, Mapping):
        return any(_has_template_opener(key) or _has_template_opener(item) for key, item in value.items())
    if isinstance(value, (list, tuple)):
        return any(_has_template_opener(item) for item in value)
    return False


class SourceGoogleAds(YamlDeclarativeSource):
    def __init__(self, catalog: Optional[ConfiguredAirbyteCatalog], config: Optional[Mapping[str, Any]], state: TState, **kwargs):
        super().__init__(catalog=catalog, config=config, state=state, **{"path_to_yaml": "manifest.yaml"})

    # Raise exceptions on missing streams
    raise_exception_on_missing_stream = True

    @staticmethod
    def _validate_and_transform(config: Mapping[str, Any]):
        if config.get("end_date") == "":
            config.pop("end_date")
        if "customer_id" in config:
            config["customer_ids"] = config["customer_id"].split(",")
            config.pop("customer_id")

        return config

    @staticmethod
    def _validate_custom_queries(config: Mapping[str, Any]) -> None:
        """
        Check each custom query before the custom query streams are built from it.

        The table name is used as the stream name, which the CDK evaluates as an interpolated string, so it must not
        contain template syntax, or a quote together with `{` or `\\`. The query must be GAQL that the connector can
        parse, and no key or value in a custom query may contain template syntax.
        """
        custom_queries = config.get("custom_queries_array")
        if custom_queries is None:
            return
        if not isinstance(custom_queries, list):
            raise _config_error("custom_queries_array", "must be a list.")

        for index, custom_query in enumerate(custom_queries):
            position = f"custom_queries_array[{index}]"
            if not isinstance(custom_query, Mapping):
                raise _config_error(position, "must be an object.")

            table_name = custom_query.get("table_name")
            if not isinstance(table_name, str):
                raise _config_error(f"{position}.table_name", "must be a string.")
            if _has_template_opener(table_name) or (
                any(quote in table_name for quote in _QUOTE_CHARACTERS)
                and any(character in table_name for character in _CHARACTERS_REFUSED_WITH_A_QUOTE)
            ):
                raise _config_error(
                    f"{position}.table_name",
                    "must not contain '{{', '{%' or '{#', or a quote together with '{' or a backslash.",
                )

            query = custom_query.get("query")
            if not isinstance(query, str):
                raise _config_error(f"{position}.query", "must be a string.")
            if _has_template_opener(query):
                raise _config_error(f"{position}.query", "must not contain '{{', '{%' or '{#'.")
            try:
                GAQL.parse(query)
            except ValueError:
                raise _config_error(
                    f"{position}.query",
                    "is not a valid GAQL query. Enter the query as plain GAQL that starts with SELECT, without wrapping quotes "
                    f"or comments, and check it with the Google Ads query validator: {_QUERY_VALIDATOR_URL}",
                ) from None

            other_values = {key: value for key, value in custom_query.items() if key not in ("table_name", "query")}
            if _has_template_opener(other_values):
                raise _config_error(position, "has a key or value that contains '{{', '{%' or '{#'.")

    @staticmethod
    def _validate_cursor_values(config: Mapping[str, Any]) -> None:
        """
        Repeat the spec's rules for the values that the custom query cursor definition is built from.
        """
        for key, pattern in (("start_date", _START_DATE_PATTERN), ("end_date", _END_DATE_PATTERN)):
            if key in config and not (isinstance(config[key], str) and pattern.search(config[key])):
                raise _config_error(key, "must be a date in the format YYYY-MM-DD.")
        conversion_window_days = config.get("conversion_window_days", 14)
        if isinstance(conversion_window_days, bool) or not isinstance(conversion_window_days, (int, float)):
            raise _config_error("conversion_window_days", "must be a number.")

    def check(self, logger: logging.Logger, config: Mapping[str, Any]) -> AirbyteConnectionStatus:
        # Validate first, so the connection test shows the config error as it is. Raised while streams are built, it would
        # reach the user wrapped in CheckStream's message for a failure to discover streams.
        try:
            self._validate_custom_queries(self._config)
            self._validate_cursor_values(self._config)
        except AirbyteTracedException as error:
            return AirbyteConnectionStatus(status=Status.FAILED, message=error.message)
        return super().check(logger, config)

    def streams(self, config: Mapping[str, Any]) -> List[Stream]:
        config = self._validate_and_transform(config)
        # The streams are built from the source's own config, not from the `config` argument, so validate that one.
        self._validate_custom_queries(self._config)
        self._validate_cursor_values(self._config)
        streams = super().streams(config=config)
        return streams

    def read(
        self,
        logger: logging.Logger,
        config: Mapping[str, Any],
        catalog: ConfiguredAirbyteCatalog,
        state: Optional[List[AirbyteStateMessage]] = None,
    ) -> Iterator[AirbyteMessage]:
        """
        Fail a stream when Google Ads denied every one of its report requests with HTTP 403 (#94224).

        `ignore_forbidden_filter` ignores a 403 so that inaccessible child accounts of a manager account are skipped while
        the accessible ones still sync, and the CDK then completes the stream with whatever was read. When nothing was
        readable, that hid a permission problem behind a successful sync with zero records. The CDK emits a stream's
        COMPLETE status once all of its partitions are done, so at that point the counts in `REPORT_REQUEST_OUTCOMES` are
        final: a stream with at least one denied request and no successful one gets an error trace and INCOMPLETE instead,
        and the read fails once every stream has finished. A stream that made no report requests, or that read at least
        one customer account, keeps its COMPLETE status.
        """
        REPORT_REQUEST_OUTCOMES.reset()
        denied_streams: List[str] = []
        # The CDK closes ignored 403 partitions and emits STREAM checkpoints before COMPLETE.
        # Keep only the latest checkpoint until a report succeeds or a request-free stream completes.
        pending_states: dict[str, AirbyteMessage] = {}
        for message in super().read(logger, config, catalog, state):
            if message.type == Type.STATE and message.state and message.state.stream:
                name = message.state.stream.stream_descriptor.name
                if not REPORT_REQUEST_OUTCOMES.has_success(name):
                    pending_states[name] = message
                    continue
                pending_states.pop(name, None)  # This checkpoint supersedes any deferred one.

            stream_name = _completed_stream_name(message)
            if stream_name is None:
                yield message
                continue

            pending = pending_states.pop(stream_name, None)
            outcome = REPORT_REQUEST_OUTCOMES.all_denied(stream_name)
            if outcome is None:
                if pending is not None:
                    yield pending
                yield message
                continue

            denied_streams.append(stream_name)
            yield _permission_denied_error(stream_name, *outcome).as_sanitized_airbyte_message()
            message.trace.stream_status.status = AirbyteStreamStatus.INCOMPLETE
            yield message
        if denied_streams:
            raise AirbyteTracedException(
                message=f"Google Ads denied access (HTTP 403) to every report request for the following streams: {', '.join(denied_streams)}.",
                internal_message="All report requests denied with HTTP 403",
                failure_type=FailureType.config_error,
            )


def _completed_stream_name(message: AirbyteMessage) -> Optional[str]:
    if message.type != Type.TRACE or message.trace is None or message.trace.type != TraceType.STREAM_STATUS:
        return None
    stream_status = message.trace.stream_status
    if stream_status is None or stream_status.status != AirbyteStreamStatus.COMPLETE:
        return None
    return stream_status.stream_descriptor.name


_MAX_LISTED_CUSTOMERS = 10


def _permission_denied_error(stream_name: str, denied_requests: int, customer_ids: List[str]) -> AirbyteTracedException:
    customers = ", ".join(customer_ids[:_MAX_LISTED_CUSTOMERS])
    if len(customer_ids) > _MAX_LISTED_CUSTOMERS:
        customers += f" and {len(customer_ids) - _MAX_LISTED_CUSTOMERS} more"
    accounts = f" for customer account(s) {customers}" if customers else ""
    return AirbyteTracedException(
        message=(
            f"Google Ads denied permission (HTTP 403) to all {denied_requests} report request(s) for stream '{stream_name}'{accounts}, "
            "so no data could be read. Make sure the authenticated user can access these customer accounts, directly or "
            "through the manager account, and that the accounts are enabled."
        ),
        internal_message=f"Every report request for stream '{stream_name}' returned HTTP 403 ({denied_requests} request(s)).",
        failure_type=FailureType.config_error,
        stream_descriptor=StreamDescriptor(name=stream_name),
    )
