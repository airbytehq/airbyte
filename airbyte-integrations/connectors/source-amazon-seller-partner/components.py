#
# Copyright (c) 2024 Airbyte, Inc., all rights reserved.
#

import csv
import gzip
import json
import logging
import threading
import time
from dataclasses import InitVar, dataclass
from datetime import datetime as dt
from io import StringIO
from typing import Any, Callable, Dict, Generator, Iterable, List, Mapping, MutableMapping, Optional, Tuple, Union

import backoff
import dateparser
import requests
import xmltodict

from airbyte_cdk import InterpolatedString
from airbyte_cdk.models import DestinationSyncMode, FailureType
from airbyte_cdk.sources.declarative.auth import DeclarativeOauth2Authenticator
from airbyte_cdk.sources.declarative.decoders.decoder import Decoder
from airbyte_cdk.sources.declarative.extractors.record_filter import RecordFilter
from airbyte_cdk.sources.declarative.migrations.state_migration import StateMigration
from airbyte_cdk.sources.declarative.partition_routers.list_partition_router import ListPartitionRouter
from airbyte_cdk.sources.declarative.partition_routers.partition_router import PartitionRouter
from airbyte_cdk.sources.declarative.partition_routers.single_partition_router import SinglePartitionRouter
from airbyte_cdk.sources.declarative.requesters.error_handlers.backoff_strategies.wait_time_from_header_backoff_strategy import (
    WaitTimeFromHeaderBackoffStrategy,
)
from airbyte_cdk.sources.declarative.requesters.error_handlers.default_error_handler import DefaultErrorHandler
from airbyte_cdk.sources.declarative.requesters.http_requester import HttpRequester
from airbyte_cdk.sources.declarative.requesters.query_properties.property_selector.json_schema_property_selector import (
    JsonSchemaPropertySelector,
)
from airbyte_cdk.sources.declarative.requesters.request_options import InterpolatedRequestOptionsProvider
from airbyte_cdk.sources.declarative.transformations import RecordTransformation
from airbyte_cdk.sources.declarative.transformations.config_transformations.config_transformation import ConfigTransformation
from airbyte_cdk.sources.declarative.validators.validation_strategy import ValidationStrategy
from airbyte_cdk.sources.streams.http import HttpClient
from airbyte_cdk.sources.streams.http.error_handlers.response_models import ErrorResolution, ResponseAction
from airbyte_cdk.sources.streams.http.exceptions import DefaultBackoffException
from airbyte_cdk.sources.types import Config, StreamSlice
from airbyte_cdk.sources.utils.transform import TransformConfig, TypeTransformer
from airbyte_cdk.utils.airbyte_secrets_utils import add_to_secrets
from airbyte_cdk.utils.datetime_helpers import AirbyteDateTime, ab_datetime_now, ab_datetime_parse
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


logger = logging.getLogger("airbyte")

# Module-level references to authenticator instances for token invalidation on 403 errors
_authenticator_instances: List["AmazonSPOauthAuthenticator"] = []

# Expiry threshold for Restricted Data Tokens (in seconds). RDTs are valid for 1 hour;
# we refresh proactively at 50 minutes to avoid using an expired token.
_RDT_REFRESH_THRESHOLD_SECONDS = 50 * 60

# Error message that indicates the access token has expired (returned by Amazon SP API)
TOKEN_EXPIRED_ERROR_MESSAGE = "The access token you provided has expired."

# Marketplaces by the country code used in the `region` and `additional_marketplaces` config options, as
# (marketplace id, Selling Partner API region). An authorization and an endpoint host are valid for the marketplaces of
# one Selling Partner API region only, so a source cannot mix marketplaces of different regions.
# Keep in sync with the `endpoint` and `marketplace_id` maps in manifest.yaml.
# https://developer-docs.amazon.com/sp-api/docs/marketplace-ids
MARKETPLACES: Mapping[str, Tuple[str, str]] = {
    "AE": ("A2VIGQ35RCS4UG", "eu"),
    "AU": ("A39IBJ37TRP1C6", "fe"),
    "BE": ("AMEN7PMS3EDWL", "eu"),
    "BR": ("A2Q3Y263D00KWC", "na"),
    "CA": ("A2EUQ1WTGCTBG2", "na"),
    "DE": ("A1PA6795UKMFR9", "eu"),
    "EG": ("ARBP9OOSHTCHU", "eu"),
    "ES": ("A1RKKUPIHCS9HS", "eu"),
    "FR": ("A13V1IB3VIYZZH", "eu"),
    "GB": ("A1F83G8C2ARO7P", "eu"),
    "IE": ("A28R8C7NBKEWEA", "eu"),
    "IN": ("A21TJRUUN4KGV", "eu"),
    "IT": ("APJ6JRA9NG5V4", "eu"),
    "JP": ("A1VC38T7YXB528", "fe"),
    "MX": ("A1AM78C64UM0Y8", "na"),
    "NL": ("A1805IZSGTT6HS", "eu"),
    "PL": ("A1C3SOZRARQ6R3", "eu"),
    "SA": ("A17E79C6D8DWNP", "eu"),
    "SE": ("A2NODRKZP88ZB9", "eu"),
    "SG": ("A19VAU5U5O7RUS", "fe"),
    "TR": ("A33AVAJ2PDY3EV", "eu"),
    "UK": ("A1F83G8C2ARO7P", "eu"),
    "US": ("ATVPDKIKX0DER", "na"),
}

_SP_API_REGION_NAMES: Mapping[str, str] = {"na": "North America", "eu": "Europe", "fe": "Far East"}

# Record field holding the marketplace a record was requested for: in the report streams, which are requested per
# marketplace, and in the Fulfillment Inbound streams, which are always requested for the marketplace of `region`.
# Orders have Amazon's own `MarketplaceId` field instead, which OrderItems takes over from its order.
MARKETPLACE_ID_FIELD = "marketplaceId"


def _marketplace_ids(values: Any, config: Mapping[str, Any]) -> List[Any]:
    """
    The marketplaces a stream is requested for, given as a list or, like `ListPartitionRouter.values`, as a string that
    interpolates to a list from the config. Anything that is not a list counts as no marketplaces.
    """
    if isinstance(values, str):
        values = InterpolatedString.create(values, parameters={}).eval(config)
    return values if isinstance(values, list) else []


@dataclass
class AmazonSPOauthAuthenticator(DeclarativeOauth2Authenticator):
    """
    This class extends the DeclarativeOauth2Authenticator functionality
    and allows to pass custom headers to the refresh access token requests.

    It also supports reactive token refresh when the Amazon SP API returns a 403 error
    indicating the access token has expired.
    """

    host: Union[InterpolatedString, str] = None

    def __post_init__(self, parameters: Mapping[str, Any]) -> None:
        super().__post_init__(parameters)
        self._host = InterpolatedString.create(self.host, parameters=parameters)
        # Register this instance for token invalidation by the backoff strategy
        global _authenticator_instances
        _authenticator_instances.append(self)

    def get_auth_header(self) -> Mapping[str, Any]:
        return {
            "host": self._host.eval(self.config),
            "user-agent": "python-requests",
            "x-amz-access-token": self.get_access_token(),
            "x-amz-date": ab_datetime_now().strftime("%Y%m%dT%H%M%SZ"),
        }

    def get_refresh_request_headers(self) -> Mapping[str, Any]:
        return {"Content-Type": "application/x-www-form-urlencoded"}

    def invalidate_token(self) -> None:
        """
        Force the token to appear expired so that the next call to get_access_token()
        will trigger a refresh. This is called when the Amazon SP API returns a 403 error
        with a message indicating the access token has expired.
        """
        # Set the token expiry date to the past to force a refresh
        self.set_token_expiry_date(ab_datetime_parse("1970-01-01T00:00:00Z"))
        logger.info("Access token invalidated due to 403 'token expired' response from Amazon SP API")


@dataclass
class AmazonSPRdtAuthenticator(AmazonSPOauthAuthenticator):
    """
    Extends AmazonSPOauthAuthenticator to support Restricted Data Tokens (RDT) for
    accessing PII fields (BuyerInfo, ShippingAddress) on Orders-related endpoints.

    When the ``include_pii`` config flag is ``True``, this authenticator:
      1. Requests an RDT scoped to the configured ``restricted_resource_paths``.
      2. Caches the RDT and proactively refreshes it before the 50-minute threshold.
      3. Falls back to the standard LWA token on HTTP 403 (missing Restricted Role).
      4. Raises a config error for any other RDT request failure.
    """

    restricted_resource_paths: Optional[List[str]] = None
    _RDT_API_VERSION: str = "2021-03-01"
    _rdt_lock: threading.Lock = threading.Lock()

    def __post_init__(self, parameters: Mapping[str, Any]) -> None:
        super().__post_init__(parameters)
        self._rdt_token: Optional[str] = None
        self._rdt_fetch_time: Optional[float] = None
        self._rdt_fallback_to_lwa: bool = False

    def get_auth_header(self) -> Mapping[str, Any]:
        include_pii = self.config.get("include_pii", False)

        if include_pii and not self._rdt_fallback_to_lwa:
            rdt_token = self._get_rdt_token()
            if rdt_token:
                return {
                    "host": self._host.eval(self.config),
                    "user-agent": "python-requests",
                    "x-amz-access-token": rdt_token,
                    "x-amz-date": ab_datetime_now().strftime("%Y%m%dT%H%M%SZ"),
                }

        # Fall back to standard LWA token (non-PII mode)
        return super().get_auth_header()

    # ------------------------------------------------------------------
    # RDT lifecycle helpers
    # ------------------------------------------------------------------

    def _get_rdt_token(self) -> Optional[str]:
        """Return a cached RDT if still fresh, otherwise fetch a new one.

        Uses double-checked locking to prevent multiple threads from
        refreshing the token simultaneously (see airbyte-python-cdk#883).
        """
        current_time = time.monotonic()
        if self._rdt_token and self._rdt_fetch_time is not None:
            if current_time - self._rdt_fetch_time <= _RDT_REFRESH_THRESHOLD_SECONDS:
                return self._rdt_token

        with self._rdt_lock:
            # Re-check after acquiring the lock; another thread may have refreshed already.
            current_time = time.monotonic()
            if self._rdt_token and self._rdt_fetch_time is not None:
                if current_time - self._rdt_fetch_time <= _RDT_REFRESH_THRESHOLD_SECONDS:
                    return self._rdt_token
            return self._fetch_rdt_token()

    @backoff.on_exception(
        backoff.expo,
        DefaultBackoffException,
        on_backoff=lambda details: logger.info(
            f"RDT request: retryable error after {details['tries']} tries. Waiting {details['wait']:.1f}s then retrying..."
        ),
        max_time=300,
    )
    def _fetch_rdt_token(self) -> Optional[str]:
        """Request a new RDT from the Amazon Tokens API."""

        endpoint = self.config.get("endpoint", "")
        tokens_url = f"{endpoint}/tokens/{self._RDT_API_VERSION}/restrictedDataToken"

        restricted_resources = [
            {
                "method": "GET",
                "path": path,
                "dataElements": ["buyerInfo", "shippingAddress"],
            }
            for path in self.restricted_resource_paths or []
        ]

        lwa_token = self.get_access_token()
        headers = {
            "content-type": "application/json",
            "x-amz-access-token": lwa_token,
            "x-amz-date": ab_datetime_now().strftime("%Y%m%dT%H%M%SZ"),
            "host": self._host.eval(self.config),
            "user-agent": "python-requests",
        }

        try:
            response = requests.post(
                tokens_url,
                json={"restrictedResources": restricted_resources},
                headers=headers,
            )

            if response.status_code == 403:
                logger.warning("RDT request returned HTTP 403 (PII access is not available). Falling back to standard LWA token.")
                self._rdt_fallback_to_lwa = True
                return None

            if not response.ok:
                response.raise_for_status()

            data = response.json()
            self._rdt_token = data["restrictedDataToken"]
            add_to_secrets(self._rdt_token)
            self._rdt_fetch_time = time.monotonic()
            logger.info("Successfully obtained a RDT for PII access.")
            return self._rdt_token

        except requests.exceptions.RequestException as exc:
            if exc.response is not None and (exc.response.status_code == 429 or exc.response.status_code >= 500):
                raise DefaultBackoffException(
                    request=exc.response.request,
                    response=exc.response,
                    failure_type=FailureType.transient_error,
                )
            raise AirbyteTracedException(
                message=(f"Failed to request a RDT from Amazon SP-API: {exc}."),
                failure_type=FailureType.config_error,
            ) from exc


@dataclass
class AmazonSellerPartnerWaitTimeFromHeaderBackoffStrategy(WaitTimeFromHeaderBackoffStrategy):
    """
    This strategy is designed for scenarios where the server communicates retry-after durations
    through HTTP headers. The wait time is derived by taking the reciprocal of the value extracted
    from the header. If the header does not provide a valid time, a default backoff time is used.

    Additionally, this strategy detects when the Amazon SP API returns a 403 error with a message
    indicating the access token has expired, and invalidates the token so that the next retry
    will use a fresh token.
    """

    default_backoff_time: Optional[float] = 10

    def backoff_time(
        self,
        response_or_exception: Optional[Union[requests.Response, requests.RequestException]],
        attempt_count: int,
    ) -> Optional[float]:
        # Check if this is a token expiration error and invalidate the token if so
        self._check_and_invalidate_expired_token(response_or_exception)

        time_from_header = super().backoff_time(response_or_exception, attempt_count)
        if time_from_header:
            return 1 / float(time_from_header)
        else:
            return self.default_backoff_time

    @staticmethod
    def _check_and_invalidate_expired_token(
        response_or_exception: Optional[Union[requests.Response, requests.RequestException]],
    ) -> None:
        """
        Check if the response contains the specific "access token expired" error message
        from Amazon SP API and invalidate the token if so.

        The error message can appear in either the 'message' or 'details' field of the
        error response, so we check both fields.
        """
        if not isinstance(response_or_exception, requests.Response):
            return

        if response_or_exception.status_code != 403:
            return

        try:
            response_json = response_or_exception.json()
            errors = response_json.get("errors", [])
            for error in errors:
                # Check both 'message' and 'details' fields as Amazon SP API may return
                # the token expiration error in either field
                message = error.get("message", "")
                details = error.get("details", "")
                if TOKEN_EXPIRED_ERROR_MESSAGE in message or TOKEN_EXPIRED_ERROR_MESSAGE in details:
                    for instance in _authenticator_instances:
                        instance.invalidate_token()
                    return
        except (json.JSONDecodeError, AttributeError, TypeError):
            # If we can't parse the response, don't invalidate
            pass


@dataclass
class RateLimitRetryBudgetErrorHandler(DefaultErrorHandler):
    """
    Gives 429 (rate limited) responses a larger retry budget than every other retryable error.

    `HttpClient` reads one `max_retries` / `max_time` from the error handler per request and applies it to every
    retryable error, and a `CompositeErrorHandler` cannot split it either: it takes `max_retries` from its first
    handler and the largest `max_time` of all of them. So this handler hands `HttpClient` the 429 budget through
    `max_retries` / `max_time`, and cuts every other retryable error (403, 5xx, connection errors) short itself:
    once a request has had `other_errors_max_retries` such retries, or `other_errors_max_time` seconds have passed
    since its first such error, the next one is resolved as FAIL instead of RETRY. 429s and other errors together
    still cannot exceed `max_retries` / `max_time`.

    The request being retried is tracked per thread: `HttpClient` runs a request's whole retry loop synchronously on
    one thread, so the thread's current request is the one being retried. It is identified by method and URL rather
    than by the `PreparedRequest` object, because HTTP mocking libraries hand back a different request object on
    each attempt. The tracking is cleared by any response that is not retried.

    Waiting for the shared API budget happens inside the retried request, so that wait counts toward both time limits.
    """

    other_errors_max_retries: int = 5
    other_errors_max_time: int = 60 * 10

    _RETRY_ACTIONS = (ResponseAction.RETRY, ResponseAction.RATE_LIMITED, ResponseAction.REFRESH_TOKEN_THEN_RETRY)

    def __post_init__(self, parameters: Mapping[str, Any]) -> None:
        super().__post_init__(parameters)
        self._current_request = threading.local()

    def interpret_response(self, response_or_exception: Optional[Union[requests.Response, Exception]]) -> ErrorResolution:
        resolution = super().interpret_response(response_or_exception)
        if resolution.response_action not in self._RETRY_ACTIONS:
            self._current_request.tracked = None
            return resolution

        request_key = self._request_key(response_or_exception)
        tracked = getattr(self._current_request, "tracked", None)
        if tracked is not None and tracked[0] != request_key:
            tracked = None

        if self._is_rate_limited(response_or_exception):
            self._current_request.tracked = tracked
            return resolution

        now = time.monotonic()
        retries, first_error_at = (tracked[1] + 1, tracked[2]) if tracked else (1, now)
        self._current_request.tracked = (request_key, retries, first_error_at)
        elapsed = now - first_error_at
        if retries <= self.other_errors_max_retries and elapsed <= self.other_errors_max_time:
            return resolution

        self._current_request.tracked = None
        return ErrorResolution(
            response_action=ResponseAction.FAIL,
            failure_type=resolution.failure_type or FailureType.system_error,
            error_message=(
                f"Exhausted available request attempts after {retries} errors over {elapsed:.0f}s "
                f"(limit {self.other_errors_max_retries} retries / {self.other_errors_max_time}s for errors other than 429). "
                f"Last error: {resolution.error_message or 'see logs for details'}"
            ),
        )

    @staticmethod
    def _is_rate_limited(response_or_exception: Optional[Union[requests.Response, Exception]]) -> bool:
        return (
            isinstance(response_or_exception, requests.Response) and response_or_exception.status_code == requests.codes.too_many_requests
        )

    @staticmethod
    def _request_key(response_or_exception: Optional[Union[requests.Response, Exception]]) -> Optional[Tuple[str, str]]:
        request = getattr(response_or_exception, "request", None)
        if request is None:
            return None
        return (str(request.method), str(request.url))


@dataclass
class GzipCsvDecoder(Decoder):
    """
    Decoder strategy that returns the json-encoded content of a response, if any.
    """

    parameters: InitVar[Mapping[str, Any]]

    def is_stream_response(self) -> bool:
        return False

    def decode(self, response: requests.Response) -> Generator[MutableMapping[str, Any], None, None]:
        try:
            document = gzip.decompress(response.content).decode("iso-8859-1")
        except gzip.BadGzipFile:
            document = response.content.decode("iso-8859-1")

        yield from csv.DictReader(StringIO(document), delimiter="\t")


def _requested_marketplace_and_period(stream_slice: Optional[Any]) -> Tuple[Optional[str], Optional[str], Optional[str]]:
    """The marketplace and the period a report was requested for, as far as its slice has them."""
    if not isinstance(stream_slice, Mapping):
        return None, None, None
    return stream_slice.get("marketplace_id"), stream_slice.get("start_time"), stream_slice.get("end_time")


@dataclass
class ReportColumnRequirement(RecordTransformation):
    """
    Refuses a report whose rows do not have the column the primary key of the stream is built from.

    The decoders map a flat file report by the names in its header. If Amazon returns a report with other column names,
    its rows have no value for the key. The streams that use this class ask for English column headers with the
    `preferredReportDocumentLocale` report option, and Amazon documents that a request within its cache period can
    still return the headers in another locale. With several marketplaces a destination that deduplicates would then
    merge the rows of that marketplace, and the cursor of the marketplace would move past rows that were never loaded
    with a key. So the first row of such a report fails the read of its marketplace: no row of the report is emitted, and
    the period is requested again by the next sync. A report without rows is not checked, and a row whose value for
    the column is empty is emitted as it is: Amazon has sent it for that marketplace. `RowsWithoutKeyWarning` counts
    such rows.

    The manifest uses it only for the streams of a source with several marketplaces. A source with a single
    marketplace emits what it emitted before `additional_marketplaces` existed.
    """

    column: str
    stream_name: str
    parameters: InitVar[Optional[Mapping[str, Any]]] = None

    def transform(
        self,
        record: Dict[str, Any],
        config: Optional[Config] = None,
        stream_state: Optional[Mapping[str, Any]] = None,
        stream_slice: Optional[StreamSlice] = None,
    ) -> None:
        if self.column in record:
            return
        marketplace_id = _requested_marketplace_and_period(stream_slice)[0] or "unknown"
        columns = ", ".join(str(name) for name in record) or "none"
        if marketplace_id == (config or {}).get("marketplace_id"):
            what_to_do = "deselect this stream: it is the marketplace selected in Marketplace, which cannot be removed."
        else:
            what_to_do = "remove this marketplace from Additional Marketplaces or deselect this stream."
        raise AirbyteTracedException(
            failure_type=FailureType.config_error,
            message=(
                f"The report {self.stream_name} of the marketplace {marketplace_id} has no {self.column} column, so its rows have "
                f"no primary key. The columns of the report are: {columns}. No row of this report was loaded, and the cursor of "
                "this marketplace was not moved. The connector asked Amazon for English column headers. Amazon does not cache "
                "reports by locale, so within its cache period of one to six hours it can return the headers in another locale. "
                f"The next sync requests the report again. If this keeps happening, {what_to_do}"
            ),
            internal_message=f"{self.stream_name}: no {self.column} column in the report of the marketplace {marketplace_id}: {columns}",
        )


@dataclass
class RowsWithoutKeyWarning(RecordFilter):
    """
    Logs one warning for a report that has rows without a usable value in the column the primary key is built from.

    A report can have the column and still have rows without a value in it: the cell is empty or has only whitespace,
    or the row is shorter than the header, so that the decoder has no value for the column at all. Such rows are
    emitted as they are, see `ReportColumnRequirement`. Rows with the same value in the column, for example two empty
    ones, share a primary key within their marketplace, so a destination that deduplicates keeps one row for each
    distinct value. The warning says how many rows of the report that concerns, by the two cases.

    No record is filtered out. The rows are counted while the records of one report pass through: the CDK calls
    `filter_records` once for the records of a slice, and a slice of a report stream is one report of one marketplace.
    So the count is kept in that call, per report and per marketplace, also when the marketplaces are read at the same
    time. A report that `ReportColumnRequirement` refuses ends at its first row and gets no warning.

    The manifest uses it only for the streams of a source with several marketplaces.
    """

    column: str = ""
    stream_name: str = ""

    def filter_records(
        self,
        records: Iterable[Mapping[str, Any]],
        stream_state: Optional[Mapping[str, Any]],
        stream_slice: Optional[StreamSlice] = None,
        next_page_token: Optional[Mapping[str, Any]] = None,
    ) -> Iterable[Mapping[str, Any]]:
        rows_with_an_empty_value = 0
        rows_without_the_cell = 0
        for record in records:
            if self.column in record:
                value = record[self.column]
                if value is None:
                    rows_without_the_cell += 1
                elif not str(value).strip():
                    rows_with_an_empty_value += 1
            yield record
        if not rows_with_an_empty_value and not rows_without_the_cell:
            return
        marketplace_id, start, end = _requested_marketplace_and_period(stream_slice)
        logger.warning(
            f"The report {self.stream_name} of the marketplace {marketplace_id or 'unknown'} for the period {start or 'unknown'} to "
            f"{end or 'unknown'} has {rows_with_an_empty_value + rows_without_the_cell} rows without a usable {self.column}: "
            f"{rows_with_an_empty_value} with an empty value, and {rows_without_the_cell} that are shorter than the header and have no "
            f"value for the column. These rows were loaded. Rows with the same value in the column, for example two empty ones, share a "
            "primary key within this marketplace, so a destination that deduplicates keeps one row for each distinct value. A sync "
            "mode that appends keeps them all."
        )


@dataclass
class GzipXmlDecoder(Decoder):
    """
    Decoder strategy that returns the json-encoded content of a response, if any.
    """

    parameters: InitVar[Mapping[str, Any]]

    def is_stream_response(self) -> bool:
        return False

    def decode(self, response: requests.Response) -> Generator[MutableMapping[str, Any], None, None]:
        try:
            document = gzip.decompress(response.content).decode("iso-8859-1")
        except gzip.BadGzipFile:
            document = response.content.decode("iso-8859-1")

        try:
            parsed = xmltodict.parse(document, attr_prefix="", cdata_key="value", force_list={"Message"})
        except Exception as e:
            logger.warning(f"Unable to parse the report for the stream, error: {str(e)}")
            raise

        reports = parsed.get("AmazonEnvelope", {}).get("Message", {})
        for report in reports:
            yield report.get("OrderReport", {})


@dataclass
class GzipJsonDecoder(Decoder):
    """
    Decoder strategy that attempts to decompress a response using GZIP first and then parses the resulting
    document as JSON. Also as a backup, this works for uncompressed responses that are already in JSON format
    """

    parameters: InitVar[Mapping[str, Any]]

    def is_stream_response(self) -> bool:
        return False

    def decode(self, response: requests.Response) -> Generator[MutableMapping[str, Any], None, None]:
        try:
            document = gzip.decompress(response.content).decode("iso-8859-1")
        except gzip.BadGzipFile:
            document = response.content.decode("iso-8859-1")

        try:
            body_json = json.loads(document)
            yield from self.parse_body_json(body_json)
        except requests.exceptions.JSONDecodeError:
            logger.warning(f"Response cannot be parsed into json: {response.status_code=}, {response.text=}")
            yield {}

    @staticmethod
    def parse_body_json(
        body_json: MutableMapping[str, Any] | List[MutableMapping[str, Any]],
    ) -> Generator[MutableMapping[str, Any], None, None]:
        if not isinstance(body_json, list):
            body_json = [body_json]
        if len(body_json) == 0:
            yield {}
        else:
            yield from body_json


@dataclass
class SellerFeedbackReportsGzipCsvDecoder(Decoder):
    parameters: InitVar[Mapping[str, Any]]
    NORMALIZED_FIELD_NAMES = ["date", "rating", "comments", "response", "order_id", "rater_email"]

    def is_stream_response(self) -> bool:
        return False

    def decode(self, response: requests.Response) -> Generator[MutableMapping[str, Any], None, None]:
        # csv header field names for this report differ per marketplace (are localized to marketplace language)
        # but columns come in the same order, so we set fieldnames to our custom ones
        # and raise error if original and custom header field count does not match
        try:
            document = gzip.decompress(response.content).decode("iso-8859-1")
        except gzip.BadGzipFile:
            document = response.content.decode("iso-8859-1")

        reader = csv.DictReader(StringIO(document), delimiter="\t", fieldnames=self.NORMALIZED_FIELD_NAMES)
        original_fieldnames = next(reader)
        if len(original_fieldnames) != len(self.NORMALIZED_FIELD_NAMES):
            raise ValueError("Original and normalized header field count does not match")

        yield from reader


@dataclass
class GetXmlBrowseTreeDataDecoder(Decoder):
    parameters: InitVar[Mapping[str, Any]]
    NORMALIZED_FIELD_NAMES = ["date", "rating", "comments", "response", "order_id", "rater_email"]

    def is_stream_response(self) -> bool:
        return False

    def decode(self, response: requests.Response) -> Generator[MutableMapping[str, Any], None, None]:
        # csv header field names for this report differ per marketplace (are localized to marketplace language)
        # but columns come in the same order, so we set fieldnames to our custom ones
        # and raise error if original and custom header field count does not match
        try:
            document = gzip.decompress(response.content).decode("iso-8859-1")
        except gzip.BadGzipFile:
            document = response.content.decode("iso-8859-1")

        try:
            parsed = xmltodict.parse(
                document,
                dict_constructor=dict,
                attr_prefix="",
                cdata_key="text",
                force_list={"attribute", "id", "refinementField"},
            )
        except Exception as e:
            logger.warning(f"Unable to parse the report for the stream, error: {str(e)}")
            parsed = {}

        yield from parsed.get("Result", {}).get("Node", [])


class LedgerDetailedViewReportsTypeTransformer(TypeTransformer):
    def __init__(self, *args, **kwargs):
        config = TransformConfig.DefaultSchemaNormalization | TransformConfig.CustomSchemaNormalization
        super().__init__(config)
        self.registerCustomTransform(self.get_transform_function())

    @staticmethod
    def get_transform_function():
        def transform_function(original_value: str, field_schema: Dict[str, Any]) -> str:
            if original_value and field_schema.get("format") == "date":
                date_format = "%m/%Y" if len(original_value) <= 7 else "%m/%d/%Y"
                try:
                    transformed_value = dt.strptime(original_value, date_format).strftime("%Y-%m-%d")
                    return transformed_value
                except ValueError:
                    pass
            return original_value

        return transform_function


class MerchantListingsFypReportTypeTransformer(TypeTransformer):
    def __init__(self, *args, **kwargs):
        config = TransformConfig.DefaultSchemaNormalization | TransformConfig.CustomSchemaNormalization
        super().__init__(config)
        self.registerCustomTransform(self.get_transform_function())

    @staticmethod
    def get_transform_function():
        def transform_function(original_value: Any, field_schema: Dict[str, Any]) -> Any:
            if original_value and field_schema.get("format") == "date":
                try:
                    transformed_value = ab_datetime_parse(original_value).strftime("%Y-%m-%d")
                    return transformed_value
                except ValueError:
                    pass
            return original_value

        return transform_function


class MerchantReportsTypeTransformer(TypeTransformer):
    def __init__(self, *args, **kwargs):
        config = TransformConfig.DefaultSchemaNormalization | TransformConfig.CustomSchemaNormalization
        super().__init__(config)
        self.registerCustomTransform(self.get_transform_function())

    @staticmethod
    def get_transform_function():
        def transform_function(original_value: Any, field_schema: Dict[str, Any]) -> Any:
            if original_value and field_schema.get("format") == "date-time":
                # `dateparser` is used here because AirbyteDatetime/
                # Datetime cannot easily parse timezone abbrvs
                transformed_value = dateparser.parse(original_value).isoformat()
                return transformed_value
            return original_value

        return transform_function


class SellerFeedbackReportsTypeTransformer(TypeTransformer):
    config: Dict[str, Any] = None

    MARKETPLACE_DATE_FORMAT_MAP = dict(
        # eu
        A2VIGQ35RCS4UG="%d/%m/%y",  # AE
        A1PA6795UKMFR9="%d.%m.%y",  # DE
        A1C3SOZRARQ6R3="%d/%m/%y",  # PL
        ARBP9OOSHTCHU="%d/%m/%y",  # EG
        A1RKKUPIHCS9HS="%d/%m/%y",  # ES
        A13V1IB3VIYZZH="%d/%m/%y",  # FR
        A21TJRUUN4KGV="%d/%m/%y",  # IN
        APJ6JRA9NG5V4="%d/%m/%y",  # IT
        A1805IZSGTT6HS="%d/%m/%y",  # NL
        A17E79C6D8DWNP="%d/%m/%y",  # SA
        A2NODRKZP88ZB9="%Y-%m-%d",  # SE
        A33AVAJ2PDY3EV="%d/%m/%y",  # TR
        A1F83G8C2ARO7P="%d/%m/%y",  # UK
        A28R8C7NBKEWEA="%d/%m/%y",  # IE
        AMEN7PMS3EDWL="%d/%m/%y",  # BE
        # fe
        A39IBJ37TRP1C6="%d/%m/%y",  # AU
        A1VC38T7YXB528="%y/%m/%d",  # JP
        A19VAU5U5O7RUS="%d/%m/%y",  # SG
        # na
        ATVPDKIKX0DER="%m/%d/%y",  # US
        A2Q3Y263D00KWC="%d/%m/%y",  # BR
        A2EUQ1WTGCTBG2="%d/%m/%y",  # CA
        A1AM78C64UM0Y8="%d/%m/%y",  # MX
    )

    def __init__(self, *args, config, **kwargs):
        self.marketplace_id = config.get("marketplace_id")
        # Marketplace of the record being transformed. Kept per thread because the partitions of a stream are read concurrently.
        self._current_record = threading.local()
        config = TransformConfig.DefaultSchemaNormalization | TransformConfig.CustomSchemaNormalization
        super().__init__(config)
        self.registerCustomTransform(self.get_transform_function())

    def transform(self, record: Dict[str, Any], schema: Mapping[str, Any]) -> None:
        # A record carries the marketplace its report was requested for, and Amazon writes its dates in that marketplace's
        # format. A record without it comes from the marketplace of the `region` option.
        self._current_record.marketplace_id = record.get(MARKETPLACE_ID_FIELD) or self.marketplace_id
        super().transform(record, schema)

    def get_transform_function(self):
        def transform_function(original_value: Any, field_schema: Dict[str, Any]) -> Any:
            if original_value and field_schema.get("format") == "date":
                marketplace_id = getattr(self._current_record, "marketplace_id", self.marketplace_id)
                date_format = self.MARKETPLACE_DATE_FORMAT_MAP.get(marketplace_id)
                # Checks if the date is already in the target format -- this will be the case for dataEndTime field
                try:
                    dt.strptime(original_value, "%Y-%m-%d")
                    return original_value
                except ValueError:
                    pass
                if not date_format:
                    raise KeyError(f"Date format not found for Marketplace ID: {marketplace_id}")
                for supported_format in (date_format, date_format.replace("%y", "%Y")):
                    try:
                        return dt.strptime(original_value, supported_format).strftime("%Y-%m-%d")
                    except ValueError:
                        pass
                raise AirbyteTracedException(
                    message=(
                        f"Could not parse the 'date' value '{original_value}' in the GET_SELLER_FEEDBACK_DATA report "
                        f"for marketplace {marketplace_id}. The date format returned by Amazon is not supported by the connector."
                    ),
                    failure_type=FailureType.system_error,
                )

            return original_value

        return transform_function


class FlatFileSettlementV2ReportsTypeTransformer(TypeTransformer):
    """
    The V2 settlement report writes timestamps as `2026-09-14 22:51:31 UTC`; they are converted to
    ISO 8601 (`2026-09-14T22:51:31+00:00`), the format the V1 report used. Empty dates become null.
    """

    UTC_DATETIME_FORMAT = "%Y-%m-%d %H:%M:%S UTC"

    def __init__(self, *args, **kwargs):
        config = TransformConfig.DefaultSchemaNormalization | TransformConfig.CustomSchemaNormalization
        super().__init__(config)
        self.registerCustomTransform(self.get_transform_function())

    @classmethod
    def get_transform_function(cls):
        def transform_function(original_value: Any, field_schema: Dict[str, Any]) -> Any:
            value_format = field_schema.get("format")
            if original_value == "" and value_format in ("date", "date-time"):
                return None
            if isinstance(original_value, str) and value_format == "date-time":
                try:
                    return dt.strptime(original_value, cls.UTC_DATETIME_FORMAT).strftime("%Y-%m-%dT%H:%M:%S+00:00")
                except ValueError:
                    pass
            return original_value

        return transform_function


class RateLimitConfigErrorHttpClient(HttpClient):
    """Custom HttpClient that surfaces rate limit exhaustion as a config error with troubleshooting guidance."""

    _TROUBLESHOOTING_DOCS_URL = "https://docs.airbyte.com/integrations/sources/amazon-seller-partner#rate-limit-issue-for-report-streams"

    def _send_with_retry(
        self,
        request: requests.PreparedRequest,
        request_kwargs: Mapping[str, Any],
        log_formatter: Optional[Callable[[requests.Response], Any]] = None,
        exit_on_rate_limit: Optional[bool] = False,
    ) -> requests.Response:
        try:
            return super()._send_with_retry(request, request_kwargs, log_formatter, exit_on_rate_limit)
        except AirbyteTracedException as e:
            if e.failure_type == FailureType.transient_error and "Rate limit retry budget exhausted" in (e.internal_message or ""):
                raise AirbyteTracedException(
                    internal_message=e.internal_message,
                    message=(
                        f"Rate limit retry budget exhausted. "
                        f"Adjust your connector configuration to reduce API request volume. "
                        f"See troubleshooting steps at {self._TROUBLESHOOTING_DOCS_URL}"
                    ),
                    failure_type=FailureType.config_error,
                    exception=e._exception,
                    stream_descriptor=e._stream_descriptor,
                ) from e
            raise


@dataclass
class ReportCreationRequester(HttpRequester):
    """
    Custom HttpRequester for Amazon SP-API report creation that checks for existing reports
    before creating new ones. This avoids hitting Amazon's strict per-report-type rate limits
    (undocumented ~30-minute cooldown) by reusing reports that are already in progress or completed.

    Flow:
    1. Before creating a new report via POST, call GET /reports to check for existing reports
       of the same reportType, matching date range, and marketplaceIds.
    2. If matching reports are found, select the most recently created one (by createdTime).
       DONE reports older than `max_done_report_age_hours` (from config, default 0) are skipped
       since their data snapshot may be stale and the report document may have expired. When the
       config value is 0 (default), DONE reports are never reused. Status filtering (e.g.
       CANCELLED, FATAL) is done here to prevent reuse of reports that should not be reused.
       The manifest's status_mapping remains the single source of truth for which statuses
       are retryable, skippable, or terminal once a report is being polled.
    3. If no suitable report is found, fall through to super().send_request() to create a new one.

    A source with several marketplaces reuses a report only if it was created for exactly the requested
    marketplace (see `_marketplaces_match`), and never for a request that has or can have report options
    (see `_must_create_report`).
    """

    request_body_json: Optional[Dict[str, Any]] = None

    # Report types that one stream requests without report options and another stream with them:
    # GET_SALES_AND_TRAFFIC_REPORT_BY_DATE sends none, GET_SALES_AND_TRAFFIC_REPORT and
    # GET_SALES_AND_TRAFFIC_REPORT_BY_MONTH send the granularity. See `_must_create_report`.
    _REPORT_TYPES_ANOTHER_STREAM_REQUESTS_WITH_REPORT_OPTIONS = frozenset({"GET_SALES_AND_TRAFFIC_REPORT"})

    def __post_init__(self, parameters: Mapping[str, Any]) -> None:
        super().__post_init__(parameters)
        if self.config.get("stop_sync_on_rate_limit", False):
            self._http_client = RateLimitConfigErrorHttpClient(
                name=self.name,
                logger=self.logger,
                error_handler=self.error_handler,
                api_budget=self.api_budget,
                authenticator=self._authenticator,
                use_cache=self.use_cache,
                backoff_strategy=getattr(self.error_handler, "backoff_strategies", None),
                disable_retries=self.disable_retries,
                message_repository=self.message_repository,
            )
        if self.request_options_provider is None:
            self._request_options_provider = InterpolatedRequestOptionsProvider(
                config=self.config, parameters=parameters, request_body_json=self.request_body_json
            )
        elif isinstance(self.request_options_provider, dict):
            self._request_options_provider = InterpolatedRequestOptionsProvider(config=self.config, **self.request_options_provider)
        else:
            self._request_options_provider = self.request_options_provider

    def send_request(
        self,
        stream_state: Optional[Mapping[str, Any]] = None,
        stream_slice: Optional[Any] = None,
        next_page_token: Optional[Mapping[str, Any]] = None,
        path: Optional[str] = None,
        request_headers: Optional[Mapping[str, Any]] = None,
        request_params: Optional[Mapping[str, Any]] = None,
        request_body_data: Optional[Union[Mapping[str, Any], str]] = None,
        request_body_json: Optional[Mapping[str, Any]] = None,
        log_formatter: Optional[Callable[[requests.Response], Any]] = None,
    ) -> Optional[requests.Response]:
        # Extract reportType and date range from the request body JSON that would be sent to createReport
        body_json = self._request_body_json(stream_state, stream_slice, next_page_token, request_body_json)
        report_type = body_json.get("reportType", "") if body_json else ""
        requested_start = body_json.get("dataStartTime", "") if body_json else ""
        requested_end = body_json.get("dataEndTime", "") if body_json else ""
        requested_marketplace_ids = body_json.get("marketplaceIds", []) if body_json else []

        if report_type and not self._must_create_report(body_json):
            existing_report = self._find_existing_report(
                stream_state=stream_state,
                stream_slice=stream_slice,
                report_type=report_type,
                requested_start=requested_start,
                requested_end=requested_end,
                requested_marketplace_ids=requested_marketplace_ids,
            )
            if existing_report is not None:
                return existing_report

        # No existing report found — create a new one via the normal POST flow
        return super().send_request(
            stream_state=stream_state,
            stream_slice=stream_slice,
            next_page_token=next_page_token,
            path=path,
            request_headers=request_headers,
            request_params=request_params,
            request_body_data=request_body_data,
            request_body_json=request_body_json,
            log_formatter=log_formatter,
        )

    def _must_create_report(self, body_json: Mapping[str, Any]) -> bool:
        """
        For a source with several marketplaces, whether a report has to be created because no existing report can be
        told to be the same one.

        GET /reports does not return the report options a report was created with. So a request with report options
        would reuse a report of the same type, period and marketplace that was created with other options or with
        none: the daily and the monthly Sales and Traffic reports have the same report type, and the browse tree
        report selects its marketplace with the `MarketplaceId` option. The same holds for a request that sends no
        options but belongs to a stream whose request defines `reportOptions`, or whose report type another stream
        requests with options, because the existing report can be one that was created with options. Such a request
        is not looked up and always creates its report.

        A source with a single marketplace reuses the reports it reused before `additional_marketplaces` existed.
        """
        if len(self.config.get("marketplace_ids") or []) < 2:
            return False
        return (
            bool(body_json.get("reportOptions"))
            or self._request_defines_report_options()
            or body_json.get("reportType") in self._REPORT_TYPES_ANOTHER_STREAM_REQUESTS_WITH_REPORT_OPTIONS
        )

    def _request_defines_report_options(self) -> bool:
        """Whether the request of the stream has a `reportOptions` entry, whatever it evaluates to for a sync."""
        return isinstance(self.request_body_json, Mapping) and "reportOptions" in self.request_body_json

    def _fetch_reports(
        self,
        stream_state: Optional[Mapping[str, Any]],
        stream_slice: Optional[Any],
        report_type: str,
        marketplace_ids: List[str],
    ) -> Tuple[List[Dict[str, Any]], Optional[requests.Response]]:
        """
        Query GET /reports to retrieve the list of existing reports for the given reportType
        and marketplaceIds. Results are sorted by createdTime descending (newest first) by the API.
        Uses pageSize=100 (max) to get the most complete first page.
        Returns a tuple of (reports_list, original_response). Returns ([], None) on any error.
        """
        try:
            url_base = self.get_url_base(stream_state=stream_state, stream_slice=stream_slice)
            get_url = self._join_url(url_base, "reports/2021-06-30/reports")
            headers = self._request_headers(stream_state, stream_slice, None, {"content-type": "application/json"})
            params: Dict[str, Any] = {
                "reportTypes": report_type,
                "pageSize": 100,
            }
            if marketplace_ids:
                params["marketplaceIds"] = ",".join(marketplace_ids)
            _, get_response = self._http_client.send_request(
                http_method="GET",
                url=get_url,
                request_kwargs={"stream": False},
                headers=headers,
                params=params,
            )
        except Exception:
            logger.warning(
                f"Failed to query existing reports for {report_type}. Will create a new report.",
                exc_info=True,
            )
            return [], None

        if not get_response or not get_response.ok:
            return [], None

        try:
            data = get_response.json()
        except (json.JSONDecodeError, ValueError):
            return [], None

        return data.get("reports", []), get_response

    def _find_existing_report(
        self,
        stream_state: Optional[Mapping[str, Any]],
        stream_slice: Optional[Any],
        report_type: str,
        requested_start: str,
        requested_end: str,
        requested_marketplace_ids: List[str],
    ) -> Optional[requests.Response]:
        """
        Find an existing report matching the given reportType, date range, and marketplaceIds.
        Returns a synthetic Response wrapping the first matching report if found, or None.

        The marketplaceIds filter of the API is not exact, so for a source with several marketplaces
        the marketplaces of each report are compared with the requested ones as well (see
        `_marketplaces_match`).

        The API returns reports sorted by createdTime descending (newest first), and we
        filter by reportType and marketplaceIds in the query params, so the first match
        in the iteration is the most recently created matching report.

        CANCELLED reports are skipped so that a new report is always created for them.
        This acts as a retry mechanism: if the data is now available, the new report will
        succeed; if still no data, the new report will also be CANCELLED and the CDK's
        SKIPPED status mapping will handle it silently.

        FATAL reports are also skipped because they represent permanently failed report
        processing by Amazon. Reusing a FATAL report would cause the CDK's status_mapping
        (which maps FATAL to `failed`) to trigger a retry, which would find the same
        FATAL report again, creating an infinite loop.
        """
        reports, get_response = self._fetch_reports(stream_state, stream_slice, report_type, requested_marketplace_ids)
        if not reports:
            return None

        for report in reports:
            if not self._date_ranges_match(requested_start, requested_end, report):
                continue

            if not self._marketplaces_match(requested_marketplace_ids, report):
                continue

            if not self._is_report_fresh(report, report_type):
                continue

            report_status = report.get("processingStatus", "")
            if report_status == "CANCELLED":
                logger.info(
                    f"Skipping CANCELLED report {report.get('reportId', '')} for {report_type}. "
                    f"A new report will be created to retry in case data is now available."
                )
                continue

            if report_status == "FATAL":
                logger.info(
                    f"Skipping FATAL report {report.get('reportId', '')} for {report_type}. "
                    f"A new report will be created instead of reusing a permanently failed one."
                )
                continue

            # First matching report is the most recently created (API sorts by createdTime desc)
            report_id = report.get("reportId", "")
            report_start = report.get("dataStartTime", "")
            report_end = report.get("dataEndTime", "")
            logger.info(
                f"Found existing report {report_id} (status={report_status}) "
                f"for {report_type} [{report_start} - {report_end}]. Reusing instead of creating a new one."
            )
            return self._build_synthetic_response(report, get_response)

        return None

    def _marketplaces_match(self, requested_marketplace_ids: List[str], report: Dict[str, Any]) -> bool:
        """
        For a source with several marketplaces, check that an existing report was created for exactly the requested
        marketplaces.

        GET /reports returns every report that matches at least one of the marketplaces in the filter, so a report
        created for more marketplaces than requested is returned as well. Depending on the report type, its document
        has the rows of the other marketplaces too or only those of the first one. Either way its rows cannot be
        attributed to the requested marketplace. A report that does not list its marketplaces
        cannot be checked, and is not accepted either: the lookup would return it for each marketplace of the source,
        and its rows would be loaded once per marketplace.

        A source with a single marketplace does not compare the marketplaces: it reuses the reports it reused before
        `additional_marketplaces` existed, so its requests stay what they were.
        """
        if len(self.config.get("marketplace_ids") or []) < 2:
            return True
        report_marketplace_ids = report.get("marketplaceIds")
        if not report_marketplace_ids:
            return False
        return set(report_marketplace_ids) == set(requested_marketplace_ids)

    def _is_report_fresh(
        self,
        report: Dict[str, Any],
        report_type: str,
    ) -> bool:
        """
        Check whether a DONE report is fresh enough to reuse.

        Reads max_done_report_age_hours from config (default 0).
        When max_done_report_age_hours is 0 (default), DONE reports are never reused —
        only IN_QUEUE / IN_PROGRESS reports pass through.
        When max_done_report_age_hours > 0, DONE reports older than that threshold are skipped.
        Non-DONE reports (IN_QUEUE, IN_PROGRESS, etc.) are always considered fresh.
        """
        report_status = report.get("processingStatus", "")
        if report_status != "DONE":
            return True

        max_done_report_age_hours = self.config.get("max_done_report_age_hours", 0)
        report_id = report.get("reportId", "")
        if max_done_report_age_hours == 0:
            logger.info(
                f"Skipping DONE report {report_id} for {report_type} because max_done_report_age_hours is 0 (always create new reports)."
            )
            return False

        created_time_str = report.get("createdTime", "")
        if created_time_str:
            try:
                created_time = ab_datetime_parse(created_time_str)
                age_hours = (ab_datetime_now() - created_time).total_seconds() / 3600
                if age_hours > max_done_report_age_hours:
                    logger.info(
                        f"Skipping stale DONE report {report_id} (created {age_hours:.1f}h ago) "
                        f"for {report_type}. Will look for a newer one."
                    )
                    return False
            except (ValueError, TypeError):
                pass  # If we can't parse createdTime, don't skip — still usable

        return True

    @staticmethod
    def _date_ranges_match(
        requested_start: str,
        requested_end: str,
        report: Dict[str, Any],
    ) -> bool:
        """
        Compare requested date range with a report's date range.
        Extracts dataStartTime/dataEndTime from the report.
        Both sides use ISO 8601 format from the Amazon SP-API.
        We compare full datetime values (including hours, minutes, seconds)
        to ensure exact match of the requested time range.
        """
        report_start = report.get("dataStartTime", "")
        report_end = report.get("dataEndTime", "")
        if not report_start or not report_end:
            return False
        try:
            req_start_dt = ab_datetime_parse(requested_start) if requested_start else None
            req_end_dt = ab_datetime_parse(requested_end) if requested_end else None
            rep_start_dt = ab_datetime_parse(report_start)
            rep_end_dt = ab_datetime_parse(report_end)

            if req_start_dt is None or req_end_dt is None:
                return False

            return req_start_dt == rep_start_dt and req_end_dt == rep_end_dt
        except (ValueError, TypeError):
            return False

    @staticmethod
    def _build_synthetic_response(report: Dict[str, Any], original_response: requests.Response) -> requests.Response:
        """
        Build a synthetic requests.Response that looks like a createReport response,
        containing the reportId from the existing report. The polling_requester uses
        creation_response['reportId'] to poll the report status.
        """
        synthetic = requests.Response()
        synthetic.status_code = 200
        synthetic.headers.update(original_response.headers)
        # The createReport response normally returns {"reportId": "..."}.
        # We return the same structure so the polling_requester can use creation_response['reportId'].
        synthetic._content = json.dumps({"reportId": report["reportId"]}).encode("utf-8")
        return synthetic


# Report options Amazon documents as required for a given report type. Used only to make the
# error message actionable when Amazon rejects a report - the connector never fills these in
# on the user's behalf, so a report that Amazon accepts today keeps being requested unchanged.
# https://developer-docs.amazon.com/sp-api/docs/report-type-values-analytics
REQUIRED_REPORT_OPTIONS: Mapping[str, Tuple[str, ...]] = {
    "GET_VENDOR_SALES_REPORT": ("reportPeriod", "distributorView", "sellingProgram"),
    "GET_VENDOR_INVENTORY_REPORT": ("reportPeriod", "distributorView", "sellingProgram"),
    "GET_VENDOR_TRAFFIC_REPORT": ("reportPeriod",),
    "GET_VENDOR_NET_PURE_PRODUCT_MARGIN_REPORT": ("reportPeriod",),
}

# Report types whose createReport body carries the user's Report Options. Only these can fix a
# report-options FATAL from the source settings; every other stream keeps the retry path.
_REPORT_TYPES_SENDING_USER_REPORT_OPTIONS = frozenset(
    {*REQUIRED_REPORT_OPTIONS, "GET_LEDGER_DETAIL_VIEW_DATA", "GET_LEDGER_SUMMARY_VIEW_DATA"}
)

# Lower-cased substrings in Amazon's FATAL error document that identify a reportOptions problem.
# Amazon's wording is not stable, so this is a best-effort match: a miss only means the sync fails
# with Amazon's message logged rather than as a config error.
# "reportoption" is singular on purpose: Amazon's observed wording is "requires the <names>
# reportOption to be specified", and the singular form also matches the plural spelling. Matching
# only the option names would miss this sentence for any option not listed in
# REQUIRED_REPORT_OPTIONS.
_REPORT_OPTIONS_ERROR_MARKERS = (
    "reportoption",
    "report options",
    "reportperiod",
    "distributorview",
    "sellingprogram",
    "invalid report option",
    "missing required option",
)

# Lower-cased substrings that mean Amazon wants an option the request did not send, as opposed to one
# that was sent with a value Amazon rejected. Deliberately narrower than _REPORT_OPTIONS_ERROR_MARKERS:
# a bare "requires" would also match value errors such as a WEEK period whose dates are not
# Sunday-aligned, and telling that user to add options they already set would be wrong.
_MISSING_REPORT_OPTION_MARKERS = (
    "to be specified",
    "must be specified",
    "is missing",
    "missing required",
    "required reportoption",
)

# Amazon's error text still refers users to amzn/selling-partner-api-docs, archived in June 2024.
_REPORT_OPTIONS_DOC_URL = "https://developer-docs.amazon.com/sp-api/docs/report-type-values-analytics"

# Cap on how much of Amazon's error document is echoed into logs and error messages.
_MAX_FAILURE_REASON_CHARS = 500


@dataclass
class ReportPollingRequester(HttpRequester):
    """
    Polling requester for Amazon SP-API reports that surfaces why a report failed.

    When `getReport` returns `processingStatus: FATAL`, Amazon accepted the `createReport` call but
    could not produce the report, and the reason lives in a separate error document referenced by
    `reportDocumentId`. The CDK never fetches that document: it just retries and eventually fails the
    sync with "Async job failed after exhausting all retry attempts." and `failure_type=system_error`,
    which tells the user nothing and looks like an Airbyte bug.

    This requester fetches the error document on FATAL and:
      - always logs Amazon's reason at ERROR, so it appears in the sync logs; and
      - raises a `config_error` when the reason points at reportOptions, naming the options Amazon
        documents as required for that report type. This only applies to report types that send
        the user's Report Options (`_REPORT_TYPES_SENDING_USER_REPORT_OPTIONS`); on every other
        stream the options are hardcoded or absent, so a report-options FATAL is a connector bug
        and keeps the retry path. `AsyncJobOrchestrator._is_breaking_exception`
        treats a `config_error` as breaking, so the sync aborts immediately with that message
        instead of burning through `failed_retry_wait_time_in_seconds` (default 1800s) retries.

    Anything else - a missing document, a fetch failure, an unrecognised payload - leaves the
    response untouched so the existing retry and status-mapping behaviour is unchanged. This is a
    diagnostic path only: it never turns a report Amazon accepted into a failure.

    For a source with several marketplaces it also logs a warning when Amazon cancels a report of
    `GET_FBA_ESTIMATED_FBA_FEES_TXT_DATA`. Amazon accepts one new request for this report per seller
    per day, across all marketplaces, and cancels the others. The CDK logs a cancelled report at INFO
    as a report without data, so a marketplace that never gets its report would look like an empty
    one. The report is skipped and the state stays as it is, as for any cancelled report.
    """

    _REPORT_TYPE_WITH_A_DAILY_LIMIT_PER_SELLER = "GET_FBA_ESTIMATED_FBA_FEES_TXT_DATA"

    # HttpRequester has no request_headers field: for a CustomRequester the factory does not build a
    # request_options_provider from the manifest, so the field must be declared and the provider built
    # here or the manifest's content-type header is silently dropped from every polling request.
    # Same workaround ReportCreationRequester applies for request_body_json.
    request_headers: Optional[Dict[str, Any]] = None

    def __post_init__(self, parameters: Mapping[str, Any]) -> None:
        super().__post_init__(parameters)
        if self.request_options_provider is None:
            self._request_options_provider = InterpolatedRequestOptionsProvider(
                config=self.config, parameters=parameters, request_headers=self.request_headers
            )
        elif isinstance(self.request_options_provider, dict):
            self._request_options_provider = InterpolatedRequestOptionsProvider(config=self.config, **self.request_options_provider)
        else:
            self._request_options_provider = self.request_options_provider

    def send_request(
        self,
        stream_state: Optional[Mapping[str, Any]] = None,
        stream_slice: Optional[Any] = None,
        next_page_token: Optional[Mapping[str, Any]] = None,
        path: Optional[str] = None,
        request_headers: Optional[Mapping[str, Any]] = None,
        request_params: Optional[Mapping[str, Any]] = None,
        request_body_data: Optional[Union[Mapping[str, Any], str]] = None,
        request_body_json: Optional[Mapping[str, Any]] = None,
        log_formatter: Optional[Callable[[requests.Response], Any]] = None,
    ) -> Optional[requests.Response]:
        response = super().send_request(
            stream_state=stream_state,
            stream_slice=stream_slice,
            next_page_token=next_page_token,
            path=path,
            request_headers=request_headers,
            request_params=request_params,
            request_body_data=request_body_data,
            request_body_json=request_body_json,
            log_formatter=log_formatter,
        )
        if response is None:
            return response

        try:
            body = response.json()
        except (json.JSONDecodeError, ValueError):
            return response
        if isinstance(body, dict) and body.get("processingStatus") == "CANCELLED":
            self._warn_about_cancelled_report_with_a_daily_limit(body, stream_slice)
        if not isinstance(body, dict) or body.get("processingStatus") != "FATAL":
            return response

        report_type = body.get("reportType") or "report"
        report_id = body.get("reportId") or "unknown"
        document_id = body.get("reportDocumentId")

        reason = None
        if document_id:
            reason = self._fetch_failure_reason(stream_state, stream_slice, document_id)

        if not reason:
            logger.error(
                f"Amazon returned processingStatus FATAL for {report_type} (reportId {report_id}) without an error document explaining why."
            )
            return response

        logger.error(f"Amazon returned processingStatus FATAL for {report_type} (reportId {report_id}): {reason}")

        if self._is_actionable_report_options_error(report_type, reason):
            raise AirbyteTracedException(
                internal_message=f"FATAL report {report_id} ({report_type}): {reason}",
                message=self._report_options_error_message(report_type, reason),
                failure_type=FailureType.config_error,
            )
        return response

    def _warn_about_cancelled_report_with_a_daily_limit(self, body: Mapping[str, Any], stream_slice: Optional[Any]) -> None:
        if len(self.config.get("marketplace_ids") or []) < 2 or body.get("reportType") != self._REPORT_TYPE_WITH_A_DAILY_LIMIT_PER_SELLER:
            return
        # What was requested is in the slice. Amazon does not have to return the marketplaces and the period of a report,
        # and it can list more marketplaces than the one that was requested. The response is used for what the slice lacks.
        marketplace_id, start, end = _requested_marketplace_and_period(stream_slice)
        marketplace = marketplace_id or ", ".join(body.get("marketplaceIds") or []) or "unknown"
        logger.warning(
            f"Amazon cancelled the report {body.get('reportType')} of the marketplace {marketplace} "
            f"for the period {start or body.get('dataStartTime') or 'unknown'} to {end or body.get('dataEndTime') or 'unknown'}. "
            "No rows were loaded for this period. Amazon accepts one new request for this report per seller per day, across all "
            "marketplaces, which is one possible cause."
        )

    def _fetch_failure_reason(
        self,
        stream_state: Optional[Mapping[str, Any]],
        stream_slice: Optional[Any],
        document_id: str,
    ) -> Optional[str]:
        """
        Resolve `reportDocumentId` to a download URL via the documents endpoint, download the error
        document, and pull Amazon's message out of it. Returns None if anything goes wrong: this is
        best-effort diagnostics and must never be the reason a sync fails.
        """
        try:
            url_base = self.get_url_base(stream_state=stream_state, stream_slice=stream_slice)
            document_url = self._join_url(url_base, f"reports/2021-06-30/documents/{document_id}")
            # No extra headers here: the manifest already supplies content-type through the
            # request options provider, and combine_mappings rejects a duplicate key.
            headers = self._request_headers(stream_state, stream_slice, None)
            _, document_response = self._http_client.send_request(
                http_method="GET",
                url=document_url,
                request_kwargs={"stream": False},
                headers=headers,
            )
            if not document_response or not document_response.ok:
                return None
            document = document_response.json()
            download_url = document.get("url")
            if not download_url:
                return None

            # The download URL is pre-signed; sending SP-API auth headers with it is rejected,
            # which is why the manifest's download_requester uses NoAuth. Use a bare request here.
            download_response = requests.get(download_url, timeout=60)
            if not download_response.ok:
                return None
            payload = self._decode_document(download_response, document.get("compressionAlgorithm"))
        except Exception:
            logger.warning(f"Could not retrieve the error document for FATAL report document {document_id}.", exc_info=True)
            return None

        return self._extract_message(payload)

    @staticmethod
    def _decode_document(response: requests.Response, compression_algorithm: Optional[str]) -> str:
        """
        Decode the error document. When compressionAlgorithm says GZIP but the payload is not gzip, fall
        back to plain text. A gzip payload without a declared compressionAlgorithm is not detected: it
        decodes to unreadable text, matches no marker, and so falls through to the existing retry path.
        """
        if (compression_algorithm or "").upper() == "GZIP":
            try:
                return gzip.decompress(response.content).decode("utf-8", errors="replace")
            except (OSError, EOFError, gzip.BadGzipFile):
                pass
        return response.text

    @staticmethod
    def _extract_message(payload: Optional[str]) -> Optional[str]:
        """
        Pull a human-readable message out of an Amazon error document. The payload may be a JSON
        object, a JSON error envelope, or plain text, so fall back to the raw text when in doubt.
        """
        if not payload or not payload.strip():
            return None
        text = payload.strip()

        try:
            document = json.loads(text)
        except (json.JSONDecodeError, ValueError):
            first_line = next((line.strip() for line in text.splitlines() if line.strip()), None)
            return first_line[:_MAX_FAILURE_REASON_CHARS] if first_line else None

        if isinstance(document, dict):
            for key in ("errorDetails", "errorMessage", "message", "reason"):
                value = document.get(key)
                if isinstance(value, str) and value.strip():
                    return value.strip()[:_MAX_FAILURE_REASON_CHARS]
            errors = document.get("errors")
            if isinstance(errors, list):
                messages = [
                    error["message"].strip()
                    for error in errors
                    if isinstance(error, dict) and isinstance(error.get("message"), str) and error["message"].strip()
                ]
                if messages:
                    return "; ".join(messages)[:_MAX_FAILURE_REASON_CHARS]
        return text[:_MAX_FAILURE_REASON_CHARS]

    @staticmethod
    def _is_report_options_error(reason: str) -> bool:
        lowered = reason.lower()
        return any(marker in lowered for marker in _REPORT_OPTIONS_ERROR_MARKERS)

    @staticmethod
    def _is_actionable_report_options_error(report_type: str, reason: str) -> bool:
        return report_type in _REPORT_TYPES_SENDING_USER_REPORT_OPTIONS and ReportPollingRequester._is_report_options_error(reason)

    @staticmethod
    def _is_missing_report_option_error(reason: str) -> bool:
        lowered = reason.lower()
        return any(marker in lowered for marker in _MISSING_REPORT_OPTION_MARKERS)

    @staticmethod
    def _report_options_error_message(report_type: str, reason: str) -> str:
        """
        Quote Amazon once, then say what to do once. Amazon's reason normally names the options it
        wants, so REQUIRED_REPORT_OPTIONS is only a fallback for when it does not: restating a
        hardcoded list alongside Amazon's own would contradict the quote the moment the two diverge.

        Advice to add options is only given when Amazon says one is missing. A reason that merely
        mentions an option, such as a rejected value, means the user already set it, so point them
        at the values instead.
        """
        lowered = reason.lower()
        # Amazon's own text may point at its retired GitHub docs, so correct that where it appears.
        doc_reference = "Amazon's GitHub docs were archived in 2024; see " if "github" in lowered else "See "
        quote = f'Amazon rejected the {report_type} report request. Amazon\'s reason: "{reason}" '

        if not ReportPollingRequester._is_missing_report_option_error(reason):
            return (
                f"{quote}"
                f"Check the values set for {report_type} under Report Options in the source settings. "
                f"Names and values are case-sensitive. {doc_reference}{_REPORT_OPTIONS_DOC_URL}"
            )

        documented = REQUIRED_REPORT_OPTIONS.get(report_type, ())
        if documented and not any(option.lower() in lowered for option in documented):
            which = f"Amazon documents {', '.join(documented)} as required for this report. "
        else:
            which = ""
        return (
            f"{quote}"
            f"{which}"
            f"Add the options under Report Options in the source settings: set Report Name and "
            f"Stream Name to {report_type}, then one Name/Value pair per option. Names and values "
            f"are case-sensitive. {doc_reference}{_REPORT_OPTIONS_DOC_URL}"
        )


@dataclass
class PresignedUrlDownloadRequester(HttpRequester):
    """
    Downloads a report document from its pre-signed S3 URL, minting a fresh URL when the current one is rejected.

    Amazon signs report document URLs with `X-Amz-Expires=300`. Once that window has passed, S3 answers
    `403 Request has expired`, and retrying the same URL can never succeed. The CDK resolves the URL once
    per job and has no hook to resolve it again when the download fails, so this requester does it: on a
    403 it calls `download_target_requester` (`getReportDocument`) for a new URL and downloads that one,
    up to `max_url_refreshes` times.

    The manifest must map 403 to IGNORE on this requester so the response reaches this code instead of
    failing the request.
    """

    download_target_requester: Optional[HttpRequester] = None
    max_url_refreshes: int = 2

    def send_request(
        self,
        stream_state: Optional[Mapping[str, Any]] = None,
        stream_slice: Optional[StreamSlice] = None,
        next_page_token: Optional[Mapping[str, Any]] = None,
        path: Optional[str] = None,
        request_headers: Optional[Mapping[str, Any]] = None,
        request_params: Optional[Mapping[str, Any]] = None,
        request_body_data: Optional[Union[Mapping[str, Any], str]] = None,
        request_body_json: Optional[Mapping[str, Any]] = None,
        log_formatter: Optional[Callable[[requests.Response], Any]] = None,
    ) -> Optional[requests.Response]:
        def download(current_slice: Optional[StreamSlice]) -> Optional[requests.Response]:
            return super(PresignedUrlDownloadRequester, self).send_request(
                stream_state=stream_state,
                stream_slice=current_slice,
                next_page_token=next_page_token,
                path=path,
                request_headers=request_headers,
                request_params=request_params,
                request_body_data=request_body_data,
                request_body_json=request_body_json,
                log_formatter=log_formatter,
            )

        response = download(stream_slice)
        for _ in range(self.max_url_refreshes):
            if response is None or response.status_code != requests.codes.forbidden:
                return response
            logger.info(f"Report document download for {self.name} was rejected with 403; requesting a fresh pre-signed URL.")
            stream_slice = self._with_fresh_download_target(stream_state, stream_slice)
            response = download(stream_slice)

        if response is not None and response.status_code == requests.codes.forbidden:
            raise AirbyteTracedException(
                message="Failed to download a report document from Amazon: the pre-signed URL was rejected even after being refreshed.",
                internal_message=f"Download for {self.name} returned 403 after {self.max_url_refreshes} URL refreshes: {response.text[:500]}",
                failure_type=FailureType.system_error,
            )
        return response

    def _with_fresh_download_target(
        self, stream_state: Optional[Mapping[str, Any]], stream_slice: Optional[StreamSlice]
    ) -> Optional[StreamSlice]:
        if self.download_target_requester is None or stream_slice is None:
            return stream_slice
        document_response = self.download_target_requester.send_request(stream_state=stream_state, stream_slice=stream_slice)
        if document_response is None:
            return stream_slice
        return StreamSlice(
            partition=stream_slice.partition,
            cursor_slice=stream_slice.cursor_slice,
            extra_fields={**stream_slice.extra_fields, "download_target": document_response.json()["url"]},
        )


@dataclass
class ValidateReportOptionsListStreamNameUniqueness(ValidationStrategy):
    """
    Validate that stream names are unique across all report options in `report_options_list`.
    """

    def validate(self, value: Any) -> None:
        report_options_list = value
        if not isinstance(report_options_list, list) or len(report_options_list) == 0:
            return
        stream_names = []
        for report_option in report_options_list:
            if report_option["stream_name"] in stream_names:
                raise ValueError(
                    f"Stream names (`stream_name`) should be unique across all report options in `report_options_list`. Duplicate value: {report_option['stream_name']}"
                )
            stream_names.append(report_option["stream_name"])


@dataclass
class ValidateReportOptionsListOptionNameUniqueness(ValidationStrategy):
    """
    Validate that option names are unique across all options within a report option's `options_list`.
    """

    def validate(self, value: Any) -> None:
        report_options_list = value
        if isinstance(report_options_list, list) and len(report_options_list) > 0 and isinstance(report_options_list[0], dict):
            for report_options in report_options_list:
                option_names = []
                for option in report_options["options_list"]:
                    if option["option_name"] in option_names:
                        raise ValueError(
                            f"Option names (`option_name`) should be unique across all options in `options_list`. Duplicate value: {option['option_name']}"
                        )
                    option_names.append(option["option_name"])


class AddMarketplaceIds(ConfigTransformation):
    """
    Adds `marketplace_ids` to the config: the marketplace of the `region` option followed by the marketplaces of the
    `additional_marketplaces` option, without duplicates.

    It runs after `region` is resolved to `marketplace_id`, which stays the first entry. Without additional marketplaces
    the list holds `marketplace_id` only, so every request is the same as before the option existed. A value that is not
    a known country code is kept as is, for `ValidateMarketplacesShareEndpoint` to reject.
    """

    def transform(self, config: MutableMapping[str, Any]) -> None:
        marketplace_ids = [config["marketplace_id"]] if config.get("marketplace_id") else []
        # The config is transformed before it is checked against the spec, so the option is not guaranteed to be a list of strings.
        additional_marketplaces = config.get("additional_marketplaces")
        for country_code in map(str, additional_marketplaces if isinstance(additional_marketplaces, list) else []):
            marketplace_id = MARKETPLACES[country_code][0] if country_code in MARKETPLACES else country_code
            if marketplace_id not in marketplace_ids:
                marketplace_ids.append(marketplace_id)
        config["marketplace_ids"] = marketplace_ids


@dataclass
class ValidateMarketplacesShareEndpoint(ValidationStrategy):
    """
    Validate that the marketplaces of `additional_marketplaces` are served by the same Selling Partner API endpoint as the
    marketplace of `region`.

    The value is `marketplace_ids`, which `AddMarketplaceIds` builds with the marketplace of `region` first. The source
    sends every request to the endpoint of `region`, so a marketplace of another Selling Partner API region can never be
    synced by it. A single marketplace is always valid.
    """

    def validate(self, value: Any) -> None:
        marketplace_ids = value
        if not isinstance(marketplace_ids, list) or len(marketplace_ids) < 2:
            return

        sp_api_regions = dict(MARKETPLACES.values())
        unknown_marketplaces = [marketplace_id for marketplace_id in marketplace_ids if marketplace_id not in sp_api_regions]
        if unknown_marketplaces:
            raise AirbyteTracedException(
                message=(
                    f"Unsupported marketplace in the source configuration: {', '.join(map(str, unknown_marketplaces))}. "
                    f"Marketplace and Additional Marketplaces accept these values: {', '.join(MARKETPLACES)}."
                ),
                failure_type=FailureType.config_error,
            )

        primary_marketplace_id, *additional_marketplace_ids = marketplace_ids
        primary_sp_api_region = sp_api_regions[primary_marketplace_id]
        mismatches = [
            f"{self._describe(marketplace_id)} is served by the {_SP_API_REGION_NAMES[sp_api_regions[marketplace_id]]} endpoint"
            for marketplace_id in additional_marketplace_ids
            if sp_api_regions[marketplace_id] != primary_sp_api_region
        ]
        if mismatches:
            raise AirbyteTracedException(
                message=(
                    "Additional Marketplaces must be served by the same Selling Partner API endpoint as the one selected "
                    f"in Marketplace. {self._describe(primary_marketplace_id)} is served by the "
                    f"{_SP_API_REGION_NAMES[primary_sp_api_region]} endpoint, but {', '.join(mismatches)}. "
                    "Remove these marketplaces from Additional Marketplaces and set up a separate source for each endpoint."
                ),
                failure_type=FailureType.config_error,
            )

    @staticmethod
    def _describe(marketplace_id: str) -> str:
        country_codes = [country_code for country_code, (known_id, _) in MARKETPLACES.items() if known_id == marketplace_id]
        return f"{'/'.join(country_codes)} ({marketplace_id})"


@dataclass
class MarketplacePartitionRouter(ListPartitionRouter):
    """
    Requests a stream once per marketplace when the source syncs more than one marketplace. `values` are the
    marketplaces of the stream.

    The CDK keeps one cursor per partition for every partition router except `SinglePartitionRouter`, and the state of
    that per-partition cursor has another format than the state of a stream without partitions. A source with a single
    marketplace must keep its slices, requests and state exactly as they were before `additional_marketplaces` existed,
    so for a single marketplace this class builds the `SinglePartitionRouter` the CDK itself uses for a stream that
    declares no partition router.

    With several marketplaces, `listing-id` and `browseNodeId` no longer identify a row, and the streams that have one
    of them as their primary key get `marketplaceId` in it. A connection keeps the key it was set up with until its
    schema is refreshed, and a sync that runs before that would let a destination that deduplicates overwrite the rows
    of one marketplace with the rows of another. So the router refuses to read a stream for a destination that
    deduplicates by such a key alone. `catalog_selector` is there for this only: a `JsonSchemaPropertySelector` is the
    component through which the CDK hands the configured stream of the catalog to a custom component. It has none for
    a check or a discover, and then nothing is refused.
    """

    catalog_selector: Optional[JsonSchemaPropertySelector] = None

    # The primary keys that identify a row within one marketplace only.
    _KEYS_OF_ONE_MARKETPLACE = ([["listing-id"]], [["browseNodeId"]])

    def __new__(cls, *args: Any, **kwargs: Any) -> PartitionRouter:
        # `values` and `config` are the first and the third field of `ListPartitionRouter`.
        values_given = "values" in kwargs or len(args) > 0
        if values_given:
            values = kwargs["values"] if "values" in kwargs else args[0]
            config = kwargs["config"] if "config" in kwargs else (args[2] if len(args) > 2 else None)
            if len(_marketplace_ids(values, config or {})) < 2:
                return SinglePartitionRouter(parameters={})
        # Without `values` the object is not being built from the manifest but copied or unpickled, and it keeps its class.
        return super().__new__(cls)

    def __post_init__(self, parameters: Optional[Mapping[str, Any]]) -> None:
        super().__post_init__(parameters or {})
        # Reached with several marketplaces only: for a single one `__new__` has built another router.
        self._refuse_key_of_one_marketplace()

    def _refuse_key_of_one_marketplace(self) -> None:
        configured_stream = self.catalog_selector.configured_stream if self.catalog_selector else None
        if configured_stream is None or configured_stream.primary_key not in self._KEYS_OF_ONE_MARKETPLACE:
            return
        # Appending and overwriting destinations do not use the primary key.
        if configured_stream.destination_sync_mode in (DestinationSyncMode.append, DestinationSyncMode.overwrite):
            return
        stream_name = configured_stream.stream.name
        key = configured_stream.primary_key[0][0]
        raise AirbyteTracedException(
            message=(
                f"The primary key of the stream {stream_name} has changed. With Additional Marketplaces it is {key} and "
                f"marketplaceId, but this connection still deduplicates by {key} alone, so the rows of one marketplace would "
                "overwrite the rows of another. Select Refresh source schema on the connection, review the changed primary "
                "key, and sync again."
            ),
            internal_message=(
                f"The configured primary key of {stream_name} is {configured_stream.primary_key} with destination sync mode "
                f"{configured_stream.destination_sync_mode.value}, and the source syncs several marketplaces."
            ),
            failure_type=FailureType.config_error,
        )


@dataclass
class MarketplaceStateMigration(StateMigration):
    """
    Fits the state of a stream that is requested per marketplace to the marketplaces the source syncs now. A stream
    requested per marketplace keeps one cursor per marketplace, in the per-partition state format of the CDK.

    A source with a single marketplace: the cursor of a stream without partitions does not read that format and would
    start again from the start date. The migration turns such a state back into the plain format, so that the stream
    continues where it stopped: it keeps the cursor of that marketplace or, when the marketplace has none, the cursor
    the per-partition state shares between partitions. A plain cursor can sit next to the per-marketplace keys: a
    connector version without this option keeps the keys it does not know and adds its own cursor to them. That cursor
    was written after the per-marketplace ones, so it wins.

    A source with several marketplaces: the per-partition cursor reads a plain state as the starting point of every
    marketplace, so the cursors are not migrated in this direction. But it starts a marketplace that has no cursor yet
    at the shared cursor minus `lookback_window`, which the CDK sets to the number of seconds the previous sync ran. A
    marketplace added to the source would so start some minutes before the shared cursor, and its first report would
    reach into the period before it. The migration sets `lookback_window` to zero, so that an added marketplace starts
    exactly at the shared cursor. The CDK does not apply the window to a marketplace that has a cursor of its own.
    """

    # The keys of the per-partition state format of the CDK. Any other key is the cursor of a stream without partitions.
    _PER_PARTITION_STATE_KEYS = frozenset({"states", "state", "use_global_cursor", "lookback_window", "parent_state"})

    config: Config

    def _has_several_marketplaces(self) -> bool:
        return len(self.config.get("marketplace_ids") or []) > 1

    def should_migrate(self, stream_state: Mapping[str, Any]) -> bool:
        if not stream_state:
            return False
        if self._has_several_marketplaces():
            return bool(stream_state.get("lookback_window"))
        return "states" in stream_state or "state" in stream_state

    def migrate(self, stream_state: Mapping[str, Any]) -> Mapping[str, Any]:
        if self._has_several_marketplaces():
            return {**stream_state, "lookback_window": 0}
        plain_state = {key: value for key, value in stream_state.items() if key not in self._PER_PARTITION_STATE_KEYS}
        if plain_state:
            return plain_state
        marketplace_id = self.config.get("marketplace_id")
        for partition_state in stream_state.get("states") or []:
            if (partition_state.get("partition") or {}).get("marketplace_id") == marketplace_id:
                return partition_state.get("cursor") or {}
        return stream_state.get("state") or {}
