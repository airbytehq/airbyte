#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import csv
import json
import logging
import re
from abc import ABC
from time import sleep
from typing import Any, Iterable, Iterator, List, Mapping, MutableMapping, Optional, Tuple

import pendulum
import requests

from airbyte_cdk.models import AirbyteMessage, AirbyteStateMessage, ConfiguredAirbyteCatalog, FailureType, SyncMode
from airbyte_cdk.sources import AbstractSource
from airbyte_cdk.sources.declarative.exceptions import ReadException
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.sources.streams import Stream
from airbyte_cdk.sources.streams.availability_strategy import AvailabilityStrategy
from airbyte_cdk.sources.streams.concurrent.abstract_stream import AbstractStream
from airbyte_cdk.sources.streams.http import HttpStream
from airbyte_cdk.sources.streams.http.error_handlers import BackoffStrategy, ErrorResolution, HttpStatusErrorHandler, ResponseAction
from airbyte_cdk.sources.streams.http.requests_native_auth import Oauth2Authenticator
from airbyte_cdk.utils import AirbyteTracedException

from .utils import STRING_TYPES, clean_string, format_value, to_datetime_str


class MarketoBackoffStrategy(BackoffStrategy):
    """Use the Marketo bulk export retry schedule: 5, 10, 20, 40 and 80 seconds."""

    def backoff_time(
        self,
        response_or_exception: requests.Response | requests.RequestException | None,
        attempt_count: int,
    ) -> float:
        return 5 * 2 ** (attempt_count - 1)


class MarketoStream(HttpStream, ABC):
    primary_key = "id"
    data_field = "result"
    page_size = 300

    def __init__(
        self,
        config: Mapping[str, Any],
        stream_name: str = None,
        param: Mapping[str, Any] = None,
        export_id: int = None,
    ):
        super().__init__(authenticator=config["authenticator"])
        self.config = config
        self.start_date = config["start_date"]
        self.end_date = config.get("end_date")
        self.window_in_days = self._validate_window_in_days(config.get("window_in_days", 30))
        self._url_base = config["domain_url"].rstrip("/") + "/"
        self.stream_name = stream_name
        self.param = param
        self.export_id = export_id

    @property
    def url_base(self) -> str:
        return self._url_base

    def get_backoff_strategy(self) -> BackoffStrategy:
        return MarketoBackoffStrategy()

    @property
    def availability_strategy(self) -> Optional["AvailabilityStrategy"]:
        return None

    @staticmethod
    def _validate_window_in_days(window_in_days: int) -> int:
        if not isinstance(window_in_days, int) or not 1 <= window_in_days <= 31:
            raise AirbyteTracedException(
                message='Field "window_in_days" must be an integer from 1 to 31.',
                internal_message=f"Invalid window_in_days value: {window_in_days!r}.",
                failure_type=FailureType.config_error,
            )
        return window_in_days

    def path(self, **kwargs) -> str:
        return f"rest/v1/{self.name}.json"

    def next_page_token(self, response: requests.Response) -> Optional[Mapping[str, Any]]:
        next_page = response.json().get("nextPageToken")

        if next_page:
            return {"nextPageToken": next_page}

    def request_params(self, next_page_token: Mapping[str, Any] = None, **kwargs) -> MutableMapping[str, Any]:
        params = {"batchSize": self.page_size}
        if next_page_token:
            params.update(**next_page_token)
        return params

    def request_kwargs(self, **kwargs) -> Mapping[str, Any]:
        return {"stream": True, "timeout": (30, 300)}

    def parse_response(self, response: requests.Response, stream_state: Mapping[str, Any], **kwargs) -> Iterable[Mapping]:
        data = response.json().get(self.data_field, [])

        for record in data:
            yield record


class IncrementalMarketoStream(MarketoStream):
    cursor_field = "createdAt"

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self._state = {}

    def filter_by_state(self, stream_state: Mapping[str, Any] = None, record: Mapping[str, Any] = None) -> Iterable:
        """
        Endpoint does not provide query filtering params, but they provide us
        cursor field in most cases, so we used that as incremental filtering
        during the parsing.
        """

        if record[self.cursor_field] >= (stream_state or {}).get(self.cursor_field, self.start_date):
            yield record

    def parse_response(self, response: requests.Response, stream_state: Mapping[str, Any], **kwargs) -> Iterable[MutableMapping]:
        json_response = response.json().get(self.data_field) or []

        for record in json_response:
            yield from self.filter_by_state(stream_state=stream_state, record=record)

    @property
    def state(self):
        return self._state

    @state.setter
    def state(self, value):
        self._state = value

    def get_updated_state(
        self,
        current_stream_state: MutableMapping[str, Any],
        latest_record: Mapping[str, Any],
    ) -> Mapping[str, Any]:
        latest_cursor_value = latest_record.get(self.cursor_field, self.start_date) or self.start_date
        current_cursor_value = current_stream_state.get(self.cursor_field, self.start_date) or self.start_date
        self._state = {self.cursor_field: max(latest_cursor_value, current_cursor_value)}
        return self._state

    def stream_slices(self, sync_mode, stream_state: Mapping[str, Any] = None, **kwargs) -> Iterable[Optional[MutableMapping[str, any]]]:
        """
        Override default stream_slices CDK method to provide date_slices as page chunks for data fetch.
        Returns list of dict, example: [{
            "startDate": "2020-01-01T0:0:0Z",
            "endDate": "2021-01-02T0:0:0Z"
            },
            {
            "startDate": "2020-01-03T0:0:0Z",
            "endDate": "2021-01-04T0:0:0Z"
            },
            ...]
        """

        start_date = pendulum.parse(self.start_date)

        # Determine stream_state, if no stream_state we use start_date
        if stream_state:
            start_date = pendulum.parse(stream_state.get(self.cursor_field))

        # use the lowest date between start_date and self.end_date, otherwise API fails if start_date is in future
        start_date = min(start_date, pendulum.now())
        date_slices = []

        end_date = pendulum.parse(self.end_date) if self.end_date else pendulum.now()
        while start_date < end_date:
            # the amount of days for each data-chunk beginning from start_date
            end_date_slice = min(start_date.add(days=self.window_in_days), end_date)

            date_slice = {
                "startAt": to_datetime_str(start_date),
                "endAt": to_datetime_str(end_date_slice),
            }

            date_slices.append(date_slice)
            start_date = end_date_slice

        return date_slices


class MarketoExportBase(IncrementalMarketoStream):
    """
    Base class for all the streams which support bulk extract.
    """

    # Polling Job Status - https://developers.marketo.com/rest-api/bulk-extract/bulk-lead-extract/
    # The status is only updated once every 60 seconds
    poll_interval = 60

    # Marketo's Bulk Extract API honors only a single date-range filter per export
    # job. Subclasses set `filter_field` to the Marketo field that matches their
    # `cursor_field`, so incremental slices are bounded by the same field used to
    # advance the cursor.
    filter_field = "createdAt"

    def next_page_token(self, response: requests.Response) -> Optional[Mapping[str, Any]]:
        return None

    @property
    def stream_fields(self):
        return {}

    @property
    def stream_filter(self):
        return {}

    def create_export(self, param):
        return next(
            MarketoExportCreate(self.config, stream_name=self.stream_name, param=param).read_records(sync_mode=None),
            {},
        )

    def start_export(self, stream_slice):
        return next(
            MarketoExportStart(self.config, stream_name=self.stream_name, export_id=stream_slice["id"]).read_records(sync_mode=None)
        )

    def get_export_status(self, stream_slice):
        return next(
            MarketoExportStatus(self.config, stream_name=self.stream_name, export_id=stream_slice["id"]).read_records(sync_mode=None)
        )

    def path(self, stream_slice: Mapping[str, Any] = None, **kwargs) -> str:
        return f"bulk/v1/{self.stream_name}/export/{stream_slice['id']}/file.json"

    def request_kwargs(
        self,
        stream_state: Mapping[str, Any],
        stream_slice: Mapping[str, Any] = None,
        next_page_token: Mapping[str, Any] = None,
    ) -> Mapping[str, Any]:
        return {"stream": True, "timeout": (30, 300)}

    def stream_slices(
        self, sync_mode, stream_state: MutableMapping[str, Any] = None, **kwargs
    ) -> Iterable[Optional[MutableMapping[str, any]]]:
        date_slices = super().stream_slices(sync_mode, stream_state, **kwargs)

        for date_slice in date_slices:
            param = {"fields": [], "filter": {self.filter_field: date_slice}}
            param["fields"].extend(self.stream_fields)
            param["filter"].update(self.stream_filter)

            export = self.create_export(param)

            date_slice["id"] = export["exportId"]
        return date_slices

    def sleep_till_export_completed(self, stream_slice: Mapping[str, Any]) -> bool:
        while True:
            status = self.get_export_status(stream_slice)
            self.logger.info(f"Export {self.name} from {stream_slice['startAt']} to {stream_slice['endAt']} status is {status}")

            if status == "Created":
                # If the status is created, the export has been made but
                # not started, so enqueue the export.
                self.start_export(stream_slice)

            elif status in ["Cancelled", "Failed"]:
                raise AirbyteTracedException(
                    message=f'Marketo bulk export job for stream "{self.name}" {status.lower()}.',
                    internal_message=(
                        f'Export job {stream_slice.get("id")} for stream "{self.name}" '
                        f"(date range {stream_slice.get('startAt')} to {stream_slice.get('endAt')}) "
                        f"entered terminal status: {status}."
                    ),
                    failure_type=FailureType.transient_error,
                )

            elif status == "Completed":
                return True

            sleep(self.poll_interval)

    def parse_response(self, response: requests.Response, **kwargs) -> Iterable[Mapping]:
        """
        response.text example:

        firstName,lastName,email,cookies
        Russell,Wilson,null,_mch-localhost-1536605780000-12105

        :return an iterable containing each record in the response
        """

        default_prop = {"type": ["null", "string"]}
        schema = self.get_json_schema()["properties"]
        response.encoding = "utf-8"

        # Use delimiter="\n" to avoid str.splitlines() which splits on Unicode
        # line separators (\u2028, \u2029) that may appear in CJK text fields,
        # causing CSV column misalignment. See: https://github.com/airbytehq/airbyte/pull/3327
        response_lines = response.iter_lines(chunk_size=1024, decode_unicode=True, delimiter="\n")
        stripped_lines = (line.rstrip("\r") for line in response_lines if line)
        filtered_response_lines = self.filter_null_bytes(stripped_lines)
        reader = self.csv_rows(filtered_response_lines)

        for record in reader:
            new_record = {**record}
            attributes = json.loads(new_record.pop("attributes", "{}"))
            for key, value in attributes.items():
                key = clean_string(key)
                new_record[key] = value

            for key, value in new_record.items():
                if key not in schema:
                    self.logger.warning("Field '%s' not found in stream '%s' spec", key, self.name)
                prop = schema.get(key, default_prop)
                value = format_value(value, prop)
                new_record[key] = value
            yield new_record

    def read_records(
        self,
        sync_mode: SyncMode,
        cursor_field: List[str] = None,
        stream_slice: Mapping[str, Any] = None,
        stream_state: Mapping[str, Any] = None,
    ) -> Iterable[Mapping[str, Any]]:
        self.sleep_till_export_completed(stream_slice)
        return super().read_records(sync_mode, cursor_field, stream_slice, stream_state)

    def filter_null_bytes(self, response_lines: Iterable[str]) -> Iterable[str]:
        for line in response_lines:
            res = line.replace("\x00", "")
            if len(res) < len(line):
                self.logger.warning(
                    "Filter 'null' bytes from string, size reduced %d -> %d chars",
                    len(line),
                    len(res),
                )
            yield res

    @staticmethod
    def csv_rows(lines: Iterable[str]) -> Iterable[Mapping]:
        reader = csv.reader(lines)
        headers = None
        for row in reader:
            if headers is None:
                headers = row
            else:
                if len(row) != len(headers):
                    raise AirbyteTracedException(
                        message="CSV row column count does not match header column count.",
                        internal_message=f"CSV parse error at row {reader.line_num}: expected {len(headers)} columns, got {len(row)}.",
                        failure_type=FailureType.system_error,
                    )
                yield dict(zip(headers, row))


class MarketoExportCreateErrorHandler(HttpStatusErrorHandler):
    def interpret_response(self, response_or_exception: requests.Response | Exception | None = None) -> ErrorResolution:
        if not isinstance(response_or_exception, requests.Response):
            return super().interpret_response(response_or_exception)

        response = response_or_exception
        retry = ErrorResolution(ResponseAction.RETRY, FailureType.transient_error)
        if response.status_code == 429 or 500 <= response.status_code < 600:
            return retry
        payload = response.json()
        if errors := payload.get("errors"):
            if errors[0].get("code") == "1029" and re.match(r"Export daily quota \d+MB exceeded", errors[0].get("message")):
                return ErrorResolution(
                    ResponseAction.FAIL,
                    FailureType.config_error,
                    "Daily limit for job extractions has been reached (resets daily at 12:00AM CST).",
                )
        result = payload.get("result")
        if not result:
            self._logger.warning(
                "No 'result' in export create response, retrying. Response: %s",
                response.text[:500],
            )
            return retry
        status, export_id = result[0].get("status", "").lower(), result[0].get("exportId")
        if status != "created" or not export_id:
            self._logger.warning(f"Failed to create export job! Status is {status}!")
            return retry
        return super().interpret_response(response)


class MarketoExportCreate(MarketoStream):
    """
     Provides functionality to create Marketo export.
     Return list with dict, example:
    [
         {
             "exportId": "141bas21-146c-4a43-8c72-280sder596c34",
             "format": "CSV",
             "status": "Created",
             "createdAt": "2021-09-01T10:09:39Z"
         }
     ]
    """

    http_method = "POST"

    def path(self, **kwargs) -> str:
        return f"bulk/v1/{self.stream_name}/export/create.json"

    def get_error_handler(self) -> HttpStatusErrorHandler:
        return MarketoExportCreateErrorHandler(self.logger)

    def request_body_json(self, **kwargs) -> Optional[Mapping]:
        params = {"format": "CSV"}
        if self.param:
            params.update(self.param)

        return params


class MarketoExportStart(MarketoStream):
    """
     Provides functionality to start Marketo export.
     Return list with dict, example:
    [
         {
             "exportId": "1689f995-1397-48b2-b88a-5eed1397299b",
             "format": "CSV",
             "status": "Queued",
             "createdAt": "2021-09-01T10:00:50Z",
             "queuedAt": "2021-09-01T10:01:07Z"
         }
     ]
    """

    http_method = "POST"

    def path(self, **kwargs) -> str:
        return f"bulk/v1/{self.stream_name}/export/{self.export_id}/enqueue.json"


class MarketoExportStatus(MarketoStream):
    """
    Provides functionality to get status of Marketo export.
    Return string with dict, example: "Completed"
    """

    def path(self, **kwargs) -> str:
        return f"bulk/v1/{self.stream_name}/export/{self.export_id}/status.json"

    def parse_response(self, response: requests.Response, **kwargs) -> List[str]:
        result = response.json().get(self.data_field)
        if not result:
            raise Exception(
                f"Unexpected response from export status endpoint: '{self.data_field}' key missing. Response: {response.text[:500]}"
            )
        return [result[0]["status"]]


class Leads(MarketoExportBase):
    """
    Return list of all leads with dynamic schema including custom fields.
    API Docs: https://developers.marketo.com/rest-api/bulk-extract/bulk-lead-extract/
    """

    cursor_field = "updatedAt"
    # Filter leads by `updatedAt` so that updates to pre-existing leads are
    # captured by incremental syncs. Marketo's Bulk Lead Extract honors only a
    # single filter per export, so the filter field must match the cursor.
    filter_field = "updatedAt"

    def __init__(self, config: Mapping[str, Any]):
        super().__init__(config, self.name)
        self._available_fields: Optional[Mapping[str, str]] = None
        self._schema = None

    def _get_available_fields(self) -> Mapping[str, str]:
        """Return a mapping of field_name -> marketo_data_type from the describe endpoint.

        Results are cached to avoid redundant API calls.  Returns an empty dict
        on request failures (HTTP errors, network issues, malformed responses)
        so that callers can fall back to the static schema gracefully.
        """
        if self._available_fields is None:
            try:
                resp = requests.get(
                    f"{self._url_base}rest/v1/leads/describe.json",
                    auth=self.config["authenticator"],
                )
                resp.raise_for_status()
                fields = {}
                for record in resp.json().get("result", []):
                    rest = record.get("rest")
                    if rest and "name" in rest:
                        fields[rest["name"]] = record.get("dataType", "string")
                self._available_fields = fields
            except (requests.RequestException, ValueError):
                self.logger.warning("leads/describe.json request failed, falling back to static schema")
                self._available_fields = {}
        return self._available_fields

    def _filter_schema_invalid_properties(self, configured_catalog_json_schema: dict[str, Any]) -> dict[str, Any]:
        if not self._get_available_fields():
            return configured_catalog_json_schema
        return super()._filter_schema_invalid_properties(configured_catalog_json_schema)

    @property
    def stream_fields(self):
        """Return the list of fields for bulk export requests.

        Only fields confirmed by the describe endpoint are safe to request in
        the bulk export — Marketo rejects fields that exist in the static
        schema but not in a particular instance (API error 1003).

        When the user has selected specific fields via the configured catalog,
        those selections are intersected with describe-confirmed fields so
        that only valid, user-requested fields are exported.
        """
        available = self._get_available_fields()

        if self.configured_json_schema and self.configured_json_schema.get("properties"):
            configured_fields = list(self.configured_json_schema["properties"].keys())
            if available:
                # Intersect: only request fields the user selected AND that
                # actually exist in this Marketo instance.
                available_set = set(available.keys())
                return [f for f in configured_fields if f in available_set]
            return configured_fields

        if available:
            return list(available.keys())

        # Fallback to static schema field names if describe endpoint is unavailable
        return list(super().get_json_schema()["properties"].keys())

    def get_json_schema(self) -> Mapping[str, Any]:
        if self._schema is not None:
            return self._schema

        # Start with the full static schema — all standard fields are always
        # present in the schema so downstream consumers see a consistent shape.
        static_schema = super().get_json_schema()
        properties = dict(static_schema.get("properties", {}))

        available = self._get_available_fields()
        if not available:
            # Describe endpoint failed; fall back to the static schema so the
            # connector can still run (with standard fields only).
            self._schema = static_schema
            return self._schema

        # Append custom fields discovered from the describe endpoint.
        # Static schema properties are kept as-is; only new fields are added.
        for field_name, data_type in available.items():
            if field_name not in properties:
                properties[field_name] = self._map_marketo_type(data_type)

        self._schema = {
            "$schema": "http://json-schema.org/draft-07/schema#",
            "type": ["null", "object"],
            "additionalProperties": True,
            "properties": properties,
        }
        return self._schema

    @staticmethod
    def _map_marketo_type(data_type: str) -> Mapping[str, Any]:
        """Map a Marketo field data type to a JSON Schema type definition."""
        if data_type == "date":
            field_schema = {"type": "string", "format": "date"}
        elif data_type == "datetime":
            field_schema = {"type": "string", "format": "date-time"}
        elif data_type in ("integer", "percent", "score"):
            field_schema = {"type": "integer"}
        elif data_type in ("float", "currency"):
            field_schema = {"type": "number"}
        elif data_type == "boolean":
            field_schema = {"type": "boolean"}
        elif data_type in STRING_TYPES:
            field_schema = {"type": "string"}
        elif data_type == "array":
            field_schema = {
                "type": "array",
                "items": {"type": ["integer", "number", "string", "null"]},
            }
        else:
            field_schema = {"type": "string"}

        # Make all fields nullable
        if isinstance(field_schema.get("type"), str):
            field_schema["type"] = [field_schema["type"], "null"]

        return field_schema


class Activities(MarketoExportBase):
    """
    Base class for all the activities streams,
    provides functionality for dynamically created classes as streams of data.
    API Docs: https://developers.marketo.com/rest-api/bulk-extract/bulk-activity-extract/
    """

    primary_key = "marketoGUID"
    cursor_field = "activityDate"

    def __init__(self, config: Mapping[str, Any]):
        super().__init__(config, "activities")

    @property
    def stream_filter(self):
        return {"activityTypeIds": [self.activity["id"]]}

    def get_json_schema(self) -> Mapping[str, Any]:
        properties = {
            "marketoGUID": {"type": ["null", "string"]},
            "leadId": {"type": ["null", "integer"]},
            "activityDate": {"type": ["null", "string"], "format": "date-time"},
            "activityTypeId": {"type": ["null", "integer"]},
            "campaignId": {"type": ["null", "integer"]},
            "primaryAttributeValueId": {"type": ["null", "string"]},
            "primaryAttributeValue": {"type": ["null", "string"]},
        }

        if "attributes" in self.activity:
            for attr in self.activity["attributes"]:
                attr_name = clean_string(attr["name"])

                if attr["dataType"] == "date":
                    field_schema = {"type": "string", "format": "date"}
                elif attr["dataType"] == "datetime":
                    field_schema = {"type": "string", "format": "date-time"}
                elif attr["dataType"] in ["integer", "percent", "score"]:
                    field_schema = {"type": "integer"}
                elif attr["dataType"] in ["float", "currency"]:
                    field_schema = {"type": "number"}
                elif attr["dataType"] == "boolean":
                    field_schema = {"type": "boolean"}
                elif attr["dataType"] in STRING_TYPES:
                    field_schema = {"type": "string"}
                elif attr["dataType"] in ["array"]:
                    field_schema = {
                        "type": "array",
                        "items": {"type": ["integer", "number", "string", "null"]},
                    }
                else:
                    field_schema = {"type": "string"}

                field_schema["type"] = [field_schema["type"], "null"]

                properties[attr_name] = field_schema

        schema = {
            "$schema": "http://json-schema.org/draft-07/schema#",
            "type": ["null", "object"],
            "additionalProperties": True,
            "properties": properties,
        }

        return schema


class MarketoAuthenticator(Oauth2Authenticator):
    def __init__(self, config):
        super().__init__(
            token_refresh_endpoint=f"{config['domain_url']}/identity/oauth/token",
            client_id=config["client_id"],
            client_secret=config["client_secret"],
            refresh_token=None,
        )

    def get_refresh_request_params(self) -> Mapping[str, Any]:
        payload: MutableMapping[str, Any] = {
            "grant_type": "client_credentials",
            "client_id": self.get_client_id(),
            "client_secret": self.get_client_secret(),
        }

        return payload

    def refresh_access_token(self) -> Tuple[str, int]:
        """
        Returns a tuple of (access_token, token_lifespan_in_seconds)
        """
        try:
            response = requests.request(
                method="GET",
                url=self.get_token_refresh_endpoint(),
                params=self.get_refresh_request_params(),
            )
            response.raise_for_status()
            response_json = response.json()
            return response_json["access_token"], response_json["expires_in"]
        except Exception as e:
            raise Exception(f"Error while refreshing access token: {e}") from e


class _BulkSource(AbstractSource):
    def __init__(self, streams: List[Stream]):
        self._streams = streams

    def streams(self, config: Mapping[str, Any]) -> List[Stream]:
        return self._streams

    @property
    def raise_exception_on_missing_stream(self) -> bool:
        return True

    def check_connection(self, logger: logging.Logger, config: Mapping[str, Any]) -> tuple[bool, Any]:
        raise NotImplementedError


class SourceMarketo(YamlDeclarativeSource):
    """
    Source Marketo fetch data of personalized multichannel programs and campaigns to prospects and customers.
    """

    def __init__(
        self,
        catalog: Optional[ConfiguredAirbyteCatalog] = None,
        config: Optional[Mapping[str, Any]] = None,
        state: Optional[List[AirbyteStateMessage]] = None,
    ) -> None:
        super().__init__(path_to_yaml="manifest.yaml", catalog=catalog, config=config, state=state)

    def streams(self, config: Mapping[str, Any]) -> List[AbstractStream | Stream]:
        declarative = super().streams(config)
        return [*declarative, *self._bulk_streams(config, declarative)]

    def _bulk_streams(self, config: Mapping[str, Any], declarative: List[AbstractStream]) -> List[Stream]:
        config = {**config, "authenticator": MarketoAuthenticator(config)}

        streams: List[Stream] = [Leads(config)]
        activity_types_stream = next(stream for stream in declarative if stream.name == "activity_types")

        # dynamically create activities by activity type id
        try:
            for partition in activity_types_stream.generate_partitions():
                for record in partition.read():
                    activity = record.data
                    stream_name = f"activities_{clean_string(activity['name'])}"
                    stream_class = type(stream_name, (Activities,), {"activity": activity})
                    streams.append(stream_class(config))
        except ReadException as e:
            self.logger.warning(f"An error occurred while creating activity streams: {repr(e)}")

        return streams

    def read(
        self,
        logger: logging.Logger,
        config: Mapping[str, Any],
        catalog: ConfiguredAirbyteCatalog,
        state: Optional[List[AirbyteStateMessage]] = None,
    ) -> Iterator[AirbyteMessage]:
        if not catalog.streams:
            return

        declarative = super().streams(config)
        declarative_catalog = ConfiguredAirbyteCatalog(
            streams=[stream for stream in catalog.streams if not self._is_bulk_stream(stream.stream.name)]
        )
        bulk_catalog = ConfiguredAirbyteCatalog(streams=[stream for stream in catalog.streams if self._is_bulk_stream(stream.stream.name)])

        selected = self._select_streams(declarative, declarative_catalog)
        failures = []
        if selected:
            try:
                yield from self._concurrent_source.read(selected)
            except AirbyteTracedException as exc:
                failures.append(exc)
        if bulk_catalog.streams:
            try:
                yield from _BulkSource(self._bulk_streams(config, declarative)).read(logger, config, bulk_catalog, state)
            except AirbyteTracedException as exc:
                failures.append(exc)

        if len(failures) == 1:
            raise failures[0]
        if failures:
            raise AirbyteTracedException(message="\n".join(map(str, failures)), failure_type=FailureType.config_error)

    @staticmethod
    def _is_bulk_stream(name: str) -> bool:
        return name == "leads" or name.startswith("activities_")
