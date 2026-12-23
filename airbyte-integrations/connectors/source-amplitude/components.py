#
# Copyright (c) 2025 Airbyte, Inc., all rights reserved.
#

import logging
from datetime import datetime
from typing import Any, Dict, List, Optional
from urllib.parse import parse_qs, urlsplit

import requests

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.declarative.extractors.record_extractor import RecordExtractor
from airbyte_cdk.sources.declarative.transformations import RecordTransformation
from airbyte_cdk.sources.declarative.types import Record
from airbyte_cdk.sources.streams.http.error_handlers import ErrorHandler
from airbyte_cdk.sources.streams.http.error_handlers.response_models import ErrorResolution, ResponseAction
from airbyte_cdk.sources.types import Config, StreamSlice, StreamState
from airbyte_cdk.utils import AirbyteTracedException
from airbyte_cdk.utils.datetime_helpers import ab_datetime_parse


logger = logging.getLogger("airbyte")


class DateRestrictedErrorHandler(ErrorHandler):
    max_retries = None
    max_time = None

    def interpret_response(self, response: requests.Response | Exception | None) -> ErrorResolution:
        fallthrough = ErrorResolution(ResponseAction.FAIL)
        if not isinstance(response, requests.Response) or response.status_code != 403 or response.request is None:
            return fallthrough

        try:
            body = response.json()
            error = body.get("error", body) if isinstance(body, dict) else None
            if not isinstance(error, dict) or error.get("type") != "date restricted":
                return fallthrough
            metadata = error.get("metadata")
            if not isinstance(metadata, dict):
                return fallthrough

            cutoff = datetime.strptime(metadata["cutoff_date"], "%Y-%m-%d").date()
            window = parse_qs(urlsplit(response.request.url).query)
            start = datetime.strptime(window["start"][0], "%Y%m%d").date()
            end = datetime.strptime(window["end"][0], "%Y%m%d").date()
        except (KeyError, TypeError, ValueError):
            return fallthrough

        if start > end or start >= cutoff:
            return fallthrough
        if end < cutoff:
            logger.warning(
                f"Skipped Amplitude Dashboard data from {start} through {end}: the retention cutoff is {cutoff}. "
                f"Set Start Date to {cutoff} or later to avoid this warning."
            )
            return ErrorResolution(ResponseAction.IGNORE)
        return ErrorResolution(ResponseAction.SPLIT_REQUEST_WINDOW)


class AverageSessionLengthRecordExtractor(RecordExtractor):
    """
    Create records from complex response structure
    Issue: https://github.com/airbytehq/airbyte/issues/23145
    """

    def extract_records(self, response: requests.Response) -> List[Record]:
        response_data = response.json().get("data", [])
        if response_data:
            # From the Amplitude documentation it follows that "series" is an array with one element which is itself
            # an array that contains the average session length for each day.
            # https://developers.amplitude.com/docs/dashboard-rest-api#returns-2
            series = response_data.get("series", [])
            if len(series) > 0:
                series = series[0]  # get the nested list
                return [{"date": date, "length": length} for date, length in zip(response_data["xValues"], series)]
        return []


class ActiveUsersRecordExtractor(RecordExtractor):
    """
    Create records from complex response structure
    Issue: https://github.com/airbytehq/airbyte/issues/23145
    """

    def extract_records(self, response: requests.Response) -> List[Record]:
        response_data = response.json().get("data", [])
        if response_data:
            series = list(zip(*response_data["series"]))
            if series:
                return [
                    {"date": date, "statistics": dict(zip(response_data["seriesLabels"], users))}
                    for date, users in zip(response_data["xValues"], series)
                ]
        return []


class TransformDatetimesToRFC3339(RecordTransformation):
    def __init__(self):
        self.name = "events"
        self.date_time_fields = [
            "event_time",
            "server_upload_time",
            "processed_time",
            "server_received_time",
            "user_creation_time",
            "client_upload_time",
            "client_event_time",
        ]

    def transform(
        self,
        record: Dict[str, Any],
        config: Optional[Config] = None,
        stream_state: Optional[StreamState] = None,
        stream_slice: Optional[StreamSlice] = None,
    ) -> None:
        """
        Transform 'date-time' items to RFC3339 format
        """
        for item in record:
            if item in self.date_time_fields and record[item]:
                try:
                    record[item] = ab_datetime_parse(record[item]).to_datetime().isoformat()
                except Exception as e:
                    logger.error(f"Error converting {item} to RFC3339 format: {e}")
                    raise AirbyteTracedException(
                        message=f"Error converting {item} to RFC3339 format. See logs for more infromation",
                        internal_message=f"Error converting {item} to RFC3339 format: {e}",
                        failure_type=FailureType.system_error,
                    ) from e
        return record
