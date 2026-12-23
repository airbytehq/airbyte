#
# Copyright (c) 2024 Airbyte, Inc., all rights reserved.
#


from abc import ABC
from datetime import datetime, timedelta, timezone
from json import JSONDecodeError
from typing import Any, Iterable, Mapping, MutableMapping, Optional, Union

import requests
from requests_oauthlib import OAuth1

from airbyte_cdk import AirbyteTracedException
from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.streams.http import HttpStream
from airbyte_cdk.sources.streams.http.error_handlers import BackoffStrategy
from source_netsuite.constraints import (
    CUSTOM_INCREMENTAL_CURSOR,
    INCREMENTAL_CURSOR,
    MAX_NETSUITE_AHEAD_OF_UTC_HOURS,
    MAX_NETSUITE_UTC_OFFSET_HOURS,
    META_PATH,
    NETSUITE_INPUT_DATE_FORMATS,
    NETSUITE_OUTPUT_DATETIME_FORMAT,
    RECORD_PATH,
    REFERAL_SCHEMA,
    REFERAL_SCHEMA_URL,
    RETRY_FACTOR_SECONDS,
    SCHEMA_HEADERS,
    SLICE_DATE_FORMAT,
    STATE_SAFETY_MARGIN_MINUTES,
    USLESS_SCHEMA_ELEMENTS,
)
from source_netsuite.errors import NETSUITE_ERRORS_MAPPING, DateFormatExeption


class NetsuiteBackoffStrategy(BackoffStrategy):
    def backoff_time(
        self,
        response_or_exception: Optional[Union[requests.Response, requests.RequestException]],
        attempt_count: int,
    ) -> Optional[float]:
        # The CDK adds one second to each of these delays.
        return RETRY_FACTOR_SECONDS * 2 ** (attempt_count - 1)


class NetsuiteStream(HttpStream, ABC):
    def __init__(
        self,
        auth: OAuth1,
        object_name: str,
        base_url: str,
        start_datetime: str,
        window_in_days: int,
    ):
        self.object_name = object_name
        self.base_url = base_url
        self.start_datetime = start_datetime
        self.window_in_days = window_in_days
        self.schemas = {}  # store subschemas to reduce API calls
        self._records_attempted = 0
        self._user_error_skipped = 0
        self._schema_session = requests.Session()
        self._schema_session.auth = auth
        super().__init__(authenticator=auth)

    primary_key = "id"

    # instance input date format format selector
    index_datetime_format = 0

    raise_on_http_errors = True

    # True only while `fetch_record` requests one record
    _is_record_request = False

    @property
    def is_resumable(self) -> bool:
        # CDK 7 treats every HttpStream as resumable, but it attaches a resumable full refresh
        # cursor only to streams that keep the default `read_records`. This class overrides
        # `read_records`, so a stream without a cursor field must stay a plain full refresh:
        # otherwise the read never completes and starts again after the last page.
        return self.supports_incremental

    @property
    def default_datetime_format(self) -> str:
        return NETSUITE_INPUT_DATE_FORMATS[self.index_datetime_format]

    @property
    def name(self) -> str:
        return self.object_name

    @property
    def url_base(self) -> str:
        return self.base_url

    def path(self, **kwargs) -> str:
        return RECORD_PATH + self.object_name

    @property
    def ref_schema(self) -> Mapping[str, str]:
        schema = REFERAL_SCHEMA
        schema["properties"]["links"]["items"] = self.get_schema(REFERAL_SCHEMA_URL)
        return schema

    def get_schema(self, ref: str) -> Union[Mapping[str, Any], str]:
        def get_json_response(response: requests.Response) -> dict:
            try:
                return response.json()
            except JSONDecodeError as e:
                self.logger.error(f"Cannot get schema for {self.name}, actual response: {e.response.text}")
                raise

        # try to retrieve the schema from the cache
        schema = self.schemas.get(ref)
        if not schema:
            resp = self._schema_session.get(url=self.url_base + ref, headers=SCHEMA_HEADERS)
            # some schemas, like transaction, do not exist because they refer to multiple
            # record types, e.g. sales order/invoice ... in this case we can't retrieve
            # the correct schema, so we just put the json in a string
            if resp.status_code == 404:
                schema = {"title": ref, "type": "string"}
            else:
                # check for 200 status
                resp.raise_for_status
                # handle response
                schema = get_json_response(resp)

            self.schemas[ref] = schema
        return schema

    def build_schema(self, record: Any) -> Mapping[str, Any]:
        # recursively build a schema with subschemas
        if isinstance(record, dict):
            # Netsuite schemas do not specify if fields can be null, or not
            # as Airbyte expects, so we have to allow every field to be null
            property_type = record.get("type")
            property_type_list = property_type if isinstance(property_type, list) else [property_type]
            # ensure there is a type, type is the json schema type and not a property
            # and null has not already been added
            if property_type and not isinstance(property_type, dict) and "null" not in property_type_list:
                record["type"] = ["null"] + property_type_list
            # removing non-functional elements from schema
            [record.pop(element) for element in USLESS_SCHEMA_ELEMENTS if record.get(element)]

            ref = record.get("$ref")
            if ref:
                return self.get_schema(ref) if ref == REFERAL_SCHEMA_URL else self.ref_schema
            else:
                return {k: self.build_schema(v) for k, v in record.items()}
        else:
            return record

    def get_json_schema(self, **kwargs) -> dict:
        schema = self.get_schema(META_PATH + self.name)
        return self.build_schema(schema)

    def next_page_token(self, response: requests.Response) -> Optional[Mapping[str, Any]]:
        resp = response.json()
        has_more = resp.get("hasMore")
        if has_more:
            return {"offset": resp["offset"] + resp["count"]}
        return None

    def format_date(self, last_modified_date: str) -> str:
        # the date format returned is differnet than what we need to use in the query
        lmd_datetime = datetime.strptime(last_modified_date, NETSUITE_OUTPUT_DATETIME_FORMAT)
        return lmd_datetime.strftime(self.default_datetime_format)

    def get_backoff_strategy(self) -> BackoffStrategy:
        # CDK 7 does not read `retry_factor`: its default delays are five times shorter.
        return NetsuiteBackoffStrategy()

    def request_params(self, next_page_token: Mapping[str, Any] = None, **kwargs) -> MutableMapping[str, Any]:
        params = {}
        if next_page_token:
            params.update(**next_page_token)
        return params

    def fetch_record(self, url: str, request_kwargs: Mapping[str, Any]) -> Iterable[Mapping[str, Any]]:
        raise_on_http_errors = self.raise_on_http_errors
        self._is_record_request = True
        try:
            _, response = self._http_client.send_request(
                http_method="GET",
                url=url,
                request_kwargs=request_kwargs,
                params={"expandSubResources": True},
            )
        finally:
            self._is_record_request = False
        if response.status_code == requests.codes.not_found:
            # `should_retry` accepted this response because the record no longer exists.
            # The next 404 of another kind must still fail the sync. The record is not counted,
            # because a larger total would hide the share of locked records.
            self.raise_on_http_errors = raise_on_http_errors
            return
        self._records_attempted += 1
        if response.status_code == requests.codes.ok:
            yield response.json()
        elif response.status_code == 400:
            self._track_skipped_record(response)

    def parse_response(
        self,
        response: requests.Response,
        stream_state: Mapping[str, Any],
        stream_slice: Mapping[str, Any] = None,
        next_page_token: Mapping[str, Any] = None,
        **kwargs,
    ) -> Iterable[Mapping]:
        yield from response.json().get("items") or []

    def fetch_records(
        self,
        record_urls: Iterable[str],
        stream_state: Mapping[str, Any] = None,
        stream_slice: Mapping[str, Any] = None,
    ) -> Iterable[Mapping[str, Any]]:
        request_kwargs = self.request_kwargs(stream_state=stream_state, stream_slice=stream_slice)
        for url in record_urls:
            # make sub-requests for each record listed
            yield from self.fetch_record(url, request_kwargs)

    def should_retry(self, response: requests.Response) -> bool:
        if response.status_code == requests.codes.not_found and not self._is_record_request:
            # For a list of records, NetSuite gives the code of a deleted record when the record type
            # does not exist. Accepting it would turn a missing record type into an empty stream.
            return self._default_should_retry(response)
        if response.status_code in NETSUITE_ERRORS_MAPPING.keys():
            message = response.json().get("o:errorDetails")
            if isinstance(message, list):
                error_code = message[0].get("o:errorCode")
                detail_message = message[0].get("detail")
                known_error = NETSUITE_ERRORS_MAPPING.get(response.status_code)

                if error_code in known_error.keys():
                    setattr(self, "raise_on_http_errors", False)

                    # handle data-format error
                    if "INVALID_PARAMETER" in error_code and "failed with date format" in detail_message:
                        self.logger.warn(f"Stream `{self.name}`: cannot read using date format `{self.default_datetime_format}")
                        self.index_datetime_format += 1
                        if self.index_datetime_format < len(NETSUITE_INPUT_DATE_FORMATS):
                            self.logger.warn(f"Stream `{self.name}`: retry using next date format `{self.default_datetime_format}")
                            raise DateFormatExeption
                        else:
                            self.logger.error(f"DATE FORMAT exception. Cannot read using known formats {NETSUITE_INPUT_DATE_FORMATS}")

                    # handle other known errors
                    self.logger.error(f"Stream `{self.name}`: {error_code} error occurred, full error message: {detail_message}")
                    return False
                else:
                    return self._default_should_retry(response)
        return self._default_should_retry(response)

    @staticmethod
    def _default_should_retry(response: requests.Response) -> bool:
        # Matches the default HttpStream.should_retry behavior in CDK 1.8.
        return response.status_code == 429 or 500 <= response.status_code < 600

    def _track_skipped_record(self, response: requests.Response) -> None:
        try:
            error_details = response.json().get("o:errorDetails", [])
            if isinstance(error_details, list) and error_details:
                error_code = error_details[0].get("o:errorCode", "")
                if error_code == "USER_ERROR":
                    self._user_error_skipped += 1
        except (ValueError, KeyError, IndexError):
            self.logger.debug("Could not parse error details from 400 response", exc_info=True)

    def _emit_skipped_records_summary(self) -> None:
        if self._user_error_skipped == 0:
            return

        skipped = self._user_error_skipped
        total = self._records_attempted
        self.logger.warning(
            f"Stream `{self.name}`: {skipped} of {total} records skipped due to USER_ERROR "
            f"(records locked by user-defined workflows). Consider modifying your NetSuite "
            f"workflow Lock Record action to exclude REST API contexts."
        )

        if total > 0 and (skipped / total) > 0.5:
            raise AirbyteTracedException(
                message=(
                    f"Stream `{self.name}` has incomplete data: {skipped} of {total} records inaccessible due to NetSuite workflow locks."
                ),
                internal_message=(
                    f"More than 50% of records ({skipped}/{total}) returned HTTP 400 USER_ERROR "
                    f"indicating records locked by user-defined workflows. The sync is marked as "
                    f"failed to prevent silent data loss."
                ),
                failure_type=FailureType.system_error,
            )

    def read_records(
        self, stream_slice: Mapping[str, Any] = None, stream_state: Mapping[str, Any] = None, **kwargs
    ) -> Iterable[Mapping[str, Any]]:
        skipped_before = self._user_error_skipped
        try:
            # `should_retry` advances `index_datetime_format` and raises `DateFormatExeption` when
            # NetSuite rejects the date format used for this slice's bounds. Re-read the same slice
            # under the next candidate format rather than moving on: the bounds are rendered at
            # request time, and simply swallowing the exception would drop every record in this
            # slice's window with nothing to ever re-read it.
            while True:
                try:
                    # The pages are read by offset. A record that leaves the collection between two page
                    # requests moves the following ones back, and one of them is then on no page. List all
                    # pages before the first record is fetched: fetching takes far longer than listing.
                    # Keep only the URLs, because a full refresh lists the whole record type at once.
                    listed_records = super().read_records(stream_slice=stream_slice, stream_state=stream_state, **kwargs)
                    record_urls = [record["links"][0]["href"] for record in listed_records]
                    yield from self.fetch_records(record_urls, stream_state, stream_slice)
                    return
                except DateFormatExeption:
                    if self.index_datetime_format >= len(NETSUITE_INPUT_DATE_FORMATS):
                        self.logger.error(f"Stream `{self.name}`: no known date format accepted for slice {stream_slice}, skipping it.")
                        return
        finally:
            if self._user_error_skipped > skipped_before:
                self._emit_skipped_records_summary()


class IncrementalNetsuiteStream(NetsuiteStream):
    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        self._sync_start_limit = datetime.now(timezone.utc) - timedelta(minutes=STATE_SAFETY_MARGIN_MINUTES)
        self._state_limit = self._sync_start_limit

    @property
    def cursor_field(self) -> str:
        return INCREMENTAL_CURSOR

    def filter_records_newer_than_state(
        self,
        stream_state: Mapping[str, Any] = None,
        records: Mapping[str, Any] = None,
    ) -> Iterable[Mapping[str, Any]]:
        """Parse the records with respect to `stream_state` for `incremental` sync."""
        if stream_state:
            for record in records:
                if record.get(self.cursor_field, self.start_datetime) >= stream_state.get(self.cursor_field):
                    yield record
        else:
            yield from records

    def get_state_value(self, stream_state: Mapping[str, Any] = None) -> str:
        """
        Sometimes the object has no `cursor_field` value assigned, and the ` "" ` emmited as state value,
        this causes conflicts with datetime lib to parse the `time component`,
        to avoid the errors we falling back to default start_date from input config.
        """
        state = stream_state.get(self.cursor_field) if stream_state else self.start_datetime
        if not state:
            self.logger.info(f"Stream state for `{self.name}` was not emmited, falling back to default value: {self.start_datetime}")
            return self.start_datetime
        return state

    def fetch_records(
        self,
        record_urls: Iterable[str],
        stream_state: Mapping[str, Any] = None,
        stream_slice: Mapping[str, Any] = None,
    ) -> Iterable[Mapping[str, Any]]:
        records = super().fetch_records(record_urls, stream_state, stream_slice)
        yield from self.filter_records_newer_than_state(stream_state, records)

    def get_updated_state(
        self,
        current_stream_state: MutableMapping[str, Any],
        latest_record: Mapping[str, Any],
    ) -> Mapping[str, Any]:
        latest_cursor = latest_record.get(self.cursor_field, self.start_datetime)
        current_cursor = current_stream_state.get(self.cursor_field, self.start_datetime)
        if latest_cursor > self._sync_start_limit.strftime(NETSUITE_OUTPUT_DATETIME_FORMAT):
            latest_cursor = self._state_limit.strftime(NETSUITE_OUTPUT_DATETIME_FORMAT)
        return {self.cursor_field: max(latest_cursor, current_cursor)}

    def get_state_limit(self, stream_slice: Optional[Mapping[str, Any]]) -> datetime:
        """
        Return the state to save for a record of this slice that may have changed during the sync.

        Records are listed first and fetched one by one later, so a record that is edited in between
        arrives with a cursor newer than its window. Saved as is, that cursor makes the next sync drop
        other edits made during this one, and makes a sync that resumes after a failure skip the
        windows that were not read yet. A cursor older than the start of the sync is still the one the
        record was listed with, so `get_updated_state` saves it unchanged.
        """
        if stream_slice:
            # The window ends at midnight in the timezone of the account. Ahead of UTC, that can be before
            # the start of the sync even for the last window, and records changed in between are not listed.
            slice_end = datetime.strptime(stream_slice["end"], SLICE_DATE_FORMAT).replace(tzinfo=timezone.utc)
            return min(self._sync_start_limit, slice_end - timedelta(hours=MAX_NETSUITE_AHEAD_OF_UTC_HOURS))
        return self._sync_start_limit

    def read_records(
        self, stream_slice: Mapping[str, Any] = None, stream_state: Mapping[str, Any] = None, **kwargs
    ) -> Iterable[Mapping[str, Any]]:
        self._state_limit = self.get_state_limit(stream_slice)
        yield from super().read_records(stream_slice=stream_slice, stream_state=stream_state, **kwargs)

    def format_slice_bound(self, bound: str) -> str:
        """
        Render an internal slice bound in the date format this account accepts.

        Deferring the formatting to request time is what lets a `DateFormatExeption` fallback
        re-issue the very same slice under the next candidate format.
        """
        return datetime.strptime(bound, SLICE_DATE_FORMAT).strftime(self.default_datetime_format)

    def request_params(
        self, stream_slice: Mapping[str, Any] = None, next_page_token: Mapping[str, Any] = None, **kwargs
    ) -> MutableMapping[str, Any]:
        params = {**(next_page_token or {})}
        if stream_slice:
            start = self.format_slice_bound(stream_slice["start"])
            end = self.format_slice_bound(stream_slice["end"])
            params.update(**{"q": f'{self.cursor_field} AFTER "{start}" AND {self.cursor_field} BEFORE "{end}"'})
        return params

    def stream_slices(self, stream_state: Mapping[str, Any] = None, **kwargs) -> Iterable[Optional[Mapping[str, Any]]]:
        # Netsuite cannot order records returned by the API, so we need stream slices
        # to maintain state properly https://docs.airbyte.com/connector-development/cdk-python/incremental-stream/#streamstream_slices

        state = self.get_state_value(stream_state)
        cursor = datetime.strptime(state, NETSUITE_OUTPUT_DATETIME_FORMAT)

        # The `q` filter accepts only bare dates, which NetSuite resolves in the account's own
        # timezone. Truncating the cursor to its own date would ask for records after
        # account-local midnight, which on any account behind UTC falls *after* the cursor --
        # so records modified in between are never requested, by this sync or any later one.
        # Backing the cursor off by the widest negative offset NetSuite supports keeps the
        # window opening at or before the cursor on every account. The resulting re-read
        # overlap is discarded by `filter_records_newer_than_state`, so nothing duplicates.
        start = (cursor - timedelta(hours=MAX_NETSUITE_UTC_OFFSET_HOURS)).date()
        today = datetime.now(timezone.utc).date()
        # handle abnormal state values
        if start > today:
            return
        while start <= today:
            next_day = start + timedelta(days=self.window_in_days)
            yield {"start": start.strftime(SLICE_DATE_FORMAT), "end": next_day.strftime(SLICE_DATE_FORMAT)}
            start = next_day


class CustomIncrementalNetsuiteStream(IncrementalNetsuiteStream):
    @property
    def cursor_field(self) -> str:
        return CUSTOM_INCREMENTAL_CURSOR
