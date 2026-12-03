#
# Copyright (c) 2025 Airbyte, Inc., all rights reserved.
#

import math
import re
from dataclasses import dataclass
from itertools import islice
from typing import Any, Dict, Iterable, List, Mapping, MutableMapping, Optional

import requests

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.declarative.extractors.record_extractor import RecordExtractor
from airbyte_cdk.sources.declarative.transformations import RecordTransformation
from airbyte_cdk.sources.declarative.validators.validation_strategy import ValidationStrategy
from airbyte_cdk.sources.types import Config, StreamSlice, StreamState
from airbyte_cdk.utils.traced_exception import AirbyteTracedException


@dataclass
class CombinedExtractor(RecordExtractor):
    """
    Extractor that merges the output of multiple sub-extractors into a single record.
    This extractor takes a list of `RecordExtractor` instances (`extractors`), each of which
    independently extracts records from the response. For each response, the extractor:
    1. Invokes each sub-extractor to generate iterables of records.
    2. Zips the results together, so that the first record from each extractor is combined,
       the second from each, and so on.
    3. Merges each group of records into a single dictionary using `dict.update()`.
    The result is a sequence of dictionaries where each dictionary contains the merged keys
    and values from the corresponding records across all extractors.
    Example:
        keys_extractor -> yields: [{"name": "Alice", "age": 30}]
        extra_data_extractor -> yields: [{"country": "US"}]
        CombinedExtractor(extractors=[keys_extractor, extra_data_extractor]) ->
            yields: [{"name": "Alice", "age": 30, "country": "US"}]
    """

    extractors: List[RecordExtractor]

    def extract_records(self, response: requests.Response) -> Iterable[MutableMapping[Any, Any]]:
        extractors_records = [extractor.extract_records(response) for extractor in self.extractors]

        for records in zip(*extractors_records):
            merged = {}
            for record in records:
                merged.update(record)  # merge all fields
            yield merged


@dataclass
class KeyValueExtractor(RecordExtractor):
    """
    Extractor that combines keys and values from two separate extractors.

    The `keys_extractor` and `values_extractor` extract records independently
    from the response. Their outputs are zipped together to form key-value mappings.

    Each key from `keys_extractor` should correspond to a key in the resulting dictionary,
    and each value from `values_extractor` is the value for that key.

    Example:
        keys_extractor -> yields: ["name", "age"]
        values_extractor -> yields: ["Alice", 30, "Brian", 32]
        result: { "name": "Alice", "age": 30 } and { "name": "Brian", "age": 32 }

    ---
    More specifically, we:
      - Start with a list of keys, e.g. ['date', 'firstUserCampaignName', 'firstUserMedium'].
      - Receive a flat sequence of values in that same order, e.g.:
        ['20231001', 'TikTok-Conversion', 'ads', '20231001', 'TikTok-Mahta', 'ads'].
      - Because there are three keys, we split the flat list into chunks of three values each.
        Each chunk maps to the keys to form one dictionary:
          {
              "date": "20231001",
              "firstUserCampaignName": "TikTok-Conversion",
              "firstUserMedium": "ads"
          }
        and so on.

    This allows transforming a flat list of values into structured records using a predefined key schema.
    """

    keys_extractor: RecordExtractor
    values_extractor: RecordExtractor

    def extract_records(self, response: requests.Response) -> Iterable[MutableMapping[Any, Any]]:
        keys = list(self.keys_extractor.extract_records(response))
        values = self.values_extractor.extract_records(response)

        has_more_chunks = True
        while has_more_chunks:
            chunk = [next(values, None) for _ in keys]
            if any(v is None for v in chunk):
                has_more_chunks = False
            else:
                yield dict(zip(keys, chunk))


@dataclass
class DimensionFilterConfigTransformation(RecordTransformation):
    """
    Custom component that takes the incoming config and loops over each custom report and
    transforms the dimensionFilter definition into the format required by the Google Analytics
    API.

    This is not a config migration, but rather an always performed transformation and requires
    a custom component because this is the easiest way to consolidate all the transformation
    logic in one place. The alternative would be a very complex interpolation of the request body.
    """

    def transform(
        self,
        record: MutableMapping[str, Any],
        config: Optional[Mapping[str, Any]] = None,
        stream_state: Optional[StreamState] = None,
        stream_slice: Optional[StreamSlice] = None,
    ) -> None:
        for custom_report in record.get("custom_reports_array", []):
            if "dimensionFilter" in custom_report:
                custom_report["dimensionFilter"] = self.transform_dimension_filter(custom_report["dimensionFilter"])

    def transform_dimension_filter(self, dimension_filter: Mapping[str, Any]) -> Mapping[str, Any]:
        """
        Performs an in-place transformation of the incoming dimension_filter from our config
        settings into its expected shape according to Google's docs:
        https://developers.google.com/analytics/devguides/reporting/data/v1/rest/v1beta/FilterExpression
        """

        transformed_json = {}
        filter_type = dimension_filter.get("filter_type")

        if filter_type in ["andGroup", "orGroup"]:
            expressions = dimension_filter.get("expressions", [])
            transformed_expressions = [self.transform_expression(exp) for exp in expressions]
            transformed_json = {filter_type: {"expressions": transformed_expressions}} if transformed_expressions else {}

        elif filter_type == "notExpression":
            expression = dimension_filter.get("expression")
            transformed_expression = self.transform_expression(expression)
            transformed_json = {filter_type: transformed_expression}

        elif filter_type == "filter":
            transformed_json = self.transform_expression(dimension_filter)

        return transformed_json

    def transform_expression(self, expression: Mapping[str, Any]):
        """
        Performs an in-place transformation of the incoming dimension_filter from our config
        settings into its expected shape according to Google's docs:
        https://developers.google.com/analytics/devguides/reporting/data/v1/rest/v1beta/FilterExpression#filter
        """
        transformed_expression = {"fieldName": expression.get("field_name")}
        filter = expression.get("filter")
        filter_name = filter.get("filter_name")

        if filter_name == "stringFilter":
            transformed_expression.update(self.transform_string_filter(filter))
        elif filter_name == "inListFilter":
            transformed_expression.update(self.transform_in_list_filter(filter))
        elif filter_name == "numericFilter":
            transformed_expression.update(self.transform_numeric_filter(filter))
        elif filter_name == "betweenFilter":
            transformed_expression.update(self.transform_between_filter(filter))

        return {"filter": transformed_expression}

    @staticmethod
    def transform_string_filter(filter: Mapping[str, Any]) -> Mapping[str, Any]:
        string_filter = {"value": filter.get("value")}
        if "matchType" in filter:
            string_filter["matchType"] = filter.get("matchType")[0]
        if "caseSensitive" in filter:
            string_filter["caseSensitive"] = filter.get("caseSensitive")
        return {"stringFilter": string_filter}

    @staticmethod
    def transform_in_list_filter(filter: Mapping[str, Any]) -> Mapping[str, Any]:
        in_list_filter = {"values": filter.get("values")}
        if "caseSensitive" in filter:
            in_list_filter["caseSensitive"] = filter.get("caseSensitive")
        return {"inListFilter": in_list_filter}

    @staticmethod
    def transform_numeric_filter(filter: Mapping[str, Any]) -> Mapping[str, Any]:
        numeric_filter = {
            "value": {filter.get("value").get("value_type"): filter.get("value").get("value")},
        }
        if "operation" in filter:
            numeric_filter["operation"] = filter.get("operation")[0]
        return {"numericFilter": numeric_filter}

    @staticmethod
    def transform_between_filter(filter: Mapping[str, Any]) -> Mapping[str, Any]:
        from_value = filter.get("fromValue")
        to_value = filter.get("toValue")

        from_value_type = from_value.get("value_type")
        to_value_type = to_value.get("value_type")

        if from_value_type == "doubleValue" and isinstance(from_value.get("value"), str):
            from_value["value"] = float(from_value.get("value"))
        if to_value_type == "doubleValue" and isinstance(to_value.get("value"), str):
            to_value["value"] = float(to_value.get("value"))

        return {
            "betweenFilter": {
                "fromValue": {from_value_type: from_value.get("value")},
                "toValue": {to_value_type: to_value.get("value")},
            }
        }


@dataclass
class CustomReportsValidationStrategy(ValidationStrategy):
    """
    Validates the values of each entry in ``custom_reports_array`` before any stream is built.

    Config-derived values reach this connector's component mappings, which are serialized so a
    value cannot alter the structure of a resolved stream definition. Mapping output is rendered
    a second time at runtime, so this strategy additionally rejects values that carry template
    syntax into that second render. The report ``name`` is intentionally left unserialized (to
    preserve existing stream names), so it is held to a stricter rule here instead.

    Runs through ``Spec.validate_config`` in ``_prepare_for_stream_build``, before the resolver,
    so a rejected value fails ``check``, ``discover`` and ``read`` with a config error. A config
    without ``custom_reports_array`` is never passed here because ``DpathValidator`` skips a
    missing key.
    """

    # Resolved through a literal step and a YAML step that can join or decode pieces of text,
    # so a lone brace or backslash is enough to be unsafe here.
    _STRICT_FIELDS = ("name", "dimensions", "metrics")
    _STRICT_DISALLOWED = ("{", "\\")
    # Other values reach the stream unchanged and only need to be free of template syntax; a
    # filter value may legitimately contain a lone brace or backslash (for example a regex).
    _TEMPLATE_OPENERS = ("{{", "{%", "{#")
    # The components resolver stores its own values under `source_config_<index>` keys, next to the
    # report's keys, so a report may not use those names.
    _RESERVED_KEY = re.compile(r"source_config_\d+")

    def validate(self, value: Any) -> None:
        if value is None:
            return
        if not isinstance(value, list):
            self._fail("custom_reports_array")
        for index, report in enumerate(value):
            position = f"custom_reports_array[{index}]"
            if isinstance(report, Mapping):
                for key, field_value in report.items():
                    if isinstance(key, str) and self._RESERVED_KEY.fullmatch(key):
                        self._fail_reserved_key(f"{position}.{key}")
                    self._walk(field_value, f"{position}.{key}", strict=key in self._STRICT_FIELDS)
            else:
                self._walk(report, position, strict=False)

    def _walk(self, node: Any, position: str, strict: bool) -> None:
        if isinstance(node, str):
            self._check_string(node, position, strict=strict)
        elif isinstance(node, Mapping):
            for key, child in node.items():
                if isinstance(key, str):
                    self._check_string(key, f"{position}.{key}", strict=False)
                self._walk(child, f"{position}.{key}", strict=False)
        elif isinstance(node, (list, tuple)):
            for index, child in enumerate(node):
                self._walk(child, f"{position}[{index}]", strict=strict)
        elif isinstance(node, bool):
            return
        elif isinstance(node, (int, float)):
            if not math.isfinite(node):
                self._fail(position)

    def _check_string(self, value: str, position: str, strict: bool) -> None:
        disallowed = self._STRICT_DISALLOWED if strict else self._TEMPLATE_OPENERS
        if any(token in value for token in disallowed):
            self._fail(position)

    def _fail(self, position: str) -> None:
        raise AirbyteTracedException(
            message=(
                f"Invalid custom report configuration at {position}: the value contains " "characters that are not permitted in this field."
            ),
            internal_message=f"Disallowed characters in custom report field at {position}",
            failure_type=FailureType.config_error,
        )

    def _fail_reserved_key(self, position: str) -> None:
        raise AirbyteTracedException(
            message=f"Invalid custom report configuration at {position}: this key is reserved and cannot be set in a custom report.",
            internal_message=f"Reserved key in custom report at {position}",
            failure_type=FailureType.config_error,
        )


@dataclass
class PropertyIdsValidationStrategy(ValidationStrategy):
    """
    Validates ``property_ids`` before any stream is built.

    Each property ID is written into a report stream's request path and ``property_id`` record
    field, and into the stream name of every property after the first. The spec limits a property
    ID to digits; this strategy applies the same rule inside the connector.

    Runs through ``Spec.validate_config`` in ``_prepare_for_stream_build``, like
    ``CustomReportsValidationStrategy``, so a rejected value fails ``check``, ``discover`` and
    ``read`` with a config error. A config without ``property_ids`` is never passed here because
    ``DpathValidator`` skips a missing key.
    """

    # The pattern the spec declares for a `property_ids` item, matched the way JSON Schema matches
    # it (a search), so every value the spec accepts is accepted here.
    _PROPERTY_ID_PATTERN = re.compile(r"^[0-9]*$")

    def validate(self, value: Any) -> None:
        if not isinstance(value, list):
            self._fail("property_ids")
        for index, property_id in enumerate(value):
            if not isinstance(property_id, str) or not self._PROPERTY_ID_PATTERN.search(property_id):
                self._fail(f"property_ids[{index}]")

    def _fail(self, position: str) -> None:
        raise AirbyteTracedException(
            message=f"Invalid configuration at {position}: property IDs must be a list of strings that contain only digits.",
            internal_message=f"Invalid property ID at {position}",
            failure_type=FailureType.config_error,
        )


@dataclass
class BooleanFieldValidationStrategy(ValidationStrategy):
    """
    Validates a config field that the spec declares as a boolean.

    Used for ``single_stream_per_report`` and ``keep_empty_rows``, which the component mappings
    read while streams are built. The spec declares both as booleans; this strategy applies the
    same rule inside the connector. ``field_name`` is set in the manifest, next to the validator's
    ``field_path``, and names the field in the error message. A config without the field is never
    passed here because ``DpathValidator`` skips a missing key.
    """

    field_name: str

    def validate(self, value: Any) -> None:
        if not isinstance(value, bool):
            raise AirbyteTracedException(
                message=f"Invalid configuration at {self.field_name}: the value must be true or false.",
                internal_message=f"Expected a boolean at {self.field_name}",
                failure_type=FailureType.config_error,
            )


@dataclass
class DateFieldValidationStrategy(ValidationStrategy):
    """
    Validates a config field that the spec declares as a ``YYYY-MM-DD`` date.

    Used for ``date_ranges_start_date`` and ``date_ranges_end_date``, which the component mappings
    write into the request body of reports that have no date dimension. The spec limits both to a
    date pattern; this strategy applies the same rule inside the connector. ``field_name`` is set
    in the manifest, next to the validator's ``field_path``, and names the field in the error
    message. A config without the field is never passed here because ``DpathValidator`` skips a
    missing key.
    """

    field_name: str

    # The pattern the spec declares for both date fields, matched the way JSON Schema matches it
    # (a search), so every value the spec accepts is accepted here.
    _DATE_PATTERN = re.compile(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}$")

    def validate(self, value: Any) -> None:
        if not isinstance(value, str) or not self._DATE_PATTERN.search(value):
            raise AirbyteTracedException(
                message=f"Invalid configuration at {self.field_name}: the value must be a date in the format YYYY-MM-DD.",
                internal_message=f"Expected a YYYY-MM-DD date at {self.field_name}",
                failure_type=FailureType.config_error,
            )
