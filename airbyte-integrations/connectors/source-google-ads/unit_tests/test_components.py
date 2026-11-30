#
# Copyright (c) 2025 Airbyte, Inc., all rights reserved.
#

import json
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import List, Optional
from unittest.mock import MagicMock, patch

import pytest
import requests
from google.auth import exceptions as google_auth_exceptions
from requests.exceptions import ChunkedEncodingError, StreamConsumedError
from source_google_ads.components import (
    ClickViewHttpRequester,
    CustomGAQueryHttpRequester,
    CustomGAQuerySchemaLoader,
    FlattenNestedDictsTransformation,
    GoogleAdsRetriever,
    GoogleAdsServiceAccountAuthenticator,
    GoogleAdsStreamingDecoder,
    SerializeMessageFieldsTransformation,
    TimeoutHTTPAdapter,
)

from airbyte_cdk import AirbyteTracedException
from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.declarative.extractors.dpath_extractor import DpathExtractor
from airbyte_cdk.sources.declarative.partition_routers.substream_partition_router import SubstreamPartitionRouter
from airbyte_cdk.sources.declarative.retrievers import SimpleRetriever
from airbyte_cdk.sources.declarative.retrievers.request_window_splitting import RequestWindowSplitting
from airbyte_cdk.sources.declarative.schema import InlineSchemaLoader
from airbyte_cdk.sources.streams.concurrent.cursor import ConcurrentCursor, CursorField, FinalStateCursor
from airbyte_cdk.sources.streams.concurrent.state_converters.datetime_stream_state_converter import (
    CustomFormatConcurrentStreamStateConverter,
)
from airbyte_cdk.sources.streams.http.request_window_split_exception import RequestWindowSplitRequiredException
from airbyte_cdk.sources.types import StreamSlice

from .conftest import Obj, get_source


class TestCustomGAQuerySchemaLoader:
    def test_custom_ga_query_schema_loader_returns_expected_schema(self, config_for_custom_query_tests, mocker):
        query_object = MagicMock(
            return_value={
                "campaign_budget.name": Obj(data_type=Obj(name="STRING"), is_repeated=False),
                "campaign.name": Obj(data_type=Obj(name="STRING"), is_repeated=False),
                "metrics.interaction_event_types": Obj(
                    data_type=Obj(name="ENUM"),
                    is_repeated=True,
                    enum_values=["UNSPECIFIED", "UNKNOWN", "CLICK", "ENGAGEMENT", "VIDEO_VIEW", "NONE"],
                ),
            }
        )
        mocker.patch(
            "source_google_ads.components.CustomGAQuerySchemaLoader.google_ads_client", return_value=Obj(get_fields_metadata=query_object)
        )

        config = config_for_custom_query_tests
        config["custom_queries_array"][0]["query"] = (
            "SELECT campaign_budget.name, campaign.name, metrics.interaction_event_types FROM campaign_budget"
        )

        schema_loader = CustomGAQuerySchemaLoader(
            config=config, query=config["custom_queries_array"][0]["query"], cursor_field="{{ False }}"
        )

        expected_schema = {
            "$schema": "http://json-schema.org/draft-07/schema#",
            "additionalProperties": True,
            "type": "object",
            "properties": {
                "campaign_budget.name": {"type": ["string", "null"]},
                "campaign.name": {"type": ["string", "null"]},
                "metrics.interaction_event_types": {
                    "type": ["null", "array"],
                    "items": {"type": "string", "enum": ["UNSPECIFIED", "UNKNOWN", "CLICK", "ENGAGEMENT", "VIDEO_VIEW", "NONE"]},
                },
            },
        }
        assert schema_loader.get_json_schema() == expected_schema

    def test_custom_ga_query_schema_loader_with_cursor_field_returns_expected_schema(self, config_for_custom_query_tests, mocker):
        query_object = MagicMock(
            return_value={
                "campaign_budget.name": Obj(data_type=Obj(name="STRING"), is_repeated=False),
                "campaign.name": Obj(data_type=Obj(name="STRING"), is_repeated=False),
                "metrics.interaction_event_types": Obj(
                    data_type=Obj(name="ENUM"),
                    is_repeated=True,
                    enum_values=["UNSPECIFIED", "UNKNOWN", "CLICK", "ENGAGEMENT", "VIDEO_VIEW", "NONE"],
                ),
                "segments.date": Obj(data_type=Obj(name="DATE"), is_repeated=False),
            }
        )
        mocker.patch(
            "source_google_ads.components.CustomGAQuerySchemaLoader.google_ads_client", return_value=Obj(get_fields_metadata=query_object)
        )

        schema_loader = CustomGAQuerySchemaLoader(
            config=config_for_custom_query_tests,
            query=config_for_custom_query_tests["custom_queries_array"][0]["query"],
            cursor_field="segments.date",
        )
        expected_schema = {
            "$schema": "http://json-schema.org/draft-07/schema#",
            "additionalProperties": True,
            "type": "object",
            "properties": {
                "campaign_budget.name": {"type": ["string", "null"]},
                "campaign.name": {"type": ["string", "null"]},
                "metrics.interaction_event_types": {
                    "type": ["null", "array"],
                    "items": {"type": "string", "enum": ["UNSPECIFIED", "UNKNOWN", "CLICK", "ENGAGEMENT", "VIDEO_VIEW", "NONE"]},
                },
                "segments.date": {"type": ["string", "null"], "format": "date"},
            },
        }
        assert schema_loader.get_json_schema() == expected_schema


class TestCustomGAQueryHttpRequester:
    def test_given_valid_query_returns_expected_request_body(self, config_for_custom_query_tests, requests_mock):
        config = config_for_custom_query_tests
        config["custom_queries_array"][0]["query"] = (
            "SELECT campaign_budget.name, campaign.name, metrics.interaction_event_types FROM campaign_budget"
        )
        requester = CustomGAQueryHttpRequester(
            name="test_custom_ga_query_http_requester",
            parameters={
                "query": config["custom_queries_array"][0]["query"],
                "cursor_field": "{{ False }}",
            },
            config=config,
        )
        request_body = requester.get_request_body_json(stream_slice={})
        assert request_body == {"query": "SELECT campaign_budget.name, campaign.name, metrics.interaction_event_types FROM campaign_budget"}

    def test_given_valid_query_with_cursor_field_returns_expected_request_body(self, config_for_custom_query_tests, requests_mock):
        config = config_for_custom_query_tests
        config["custom_queries_array"][0]["query"] = (
            "SELECT campaign_budget.name, campaign.name, metrics.interaction_event_types, segments.date FROM campaign_budget ORDER BY segments.date ASC"
        )
        requester = CustomGAQueryHttpRequester(
            name="test_custom_ga_query_http_requester",
            parameters={
                "query": config["custom_queries_array"][0]["query"],
                "cursor_field": "segments.date",
            },
            config=config,
        )
        request_body = requester.get_request_body_json(
            stream_slice={
                "customer_id": "customers/123",
                "parent_slice": {"customer_id": "123", "parent_slice": {}},
                "start_time": "2025-07-18",
                "end_time": "2025-07-19",
            }
        )
        assert request_body == {
            "query": "SELECT campaign_budget.name, campaign.name, metrics.interaction_event_types, segments.date FROM campaign_budget WHERE segments.date BETWEEN '2025-07-18' AND '2025-07-19' ORDER BY segments.date ASC"
        }


class TestClickViewHttpRequester:
    def test_click_view_http_requester_returns_expected_request_body(self, config):
        requester = ClickViewHttpRequester(
            name="test_click_view_http_requester",
            parameters={},
            config=config,
            schema_loader=InlineSchemaLoader(
                schema={
                    "$schema": "http://json-schema.org/draft-07/schema#",
                    "type": "object",
                    "properties": {
                        "ad_group.name": {"description": "The name of the ad group.", "type": ["null", "string"]},
                        "click_view.gclid": {
                            "description": "The Google Click Identifier for tracking purposes.",
                            "type": ["null", "string"],
                        },
                        "click_view.ad_group_ad": {
                            "description": "Details of the ad in the ad group that was clicked.",
                            "type": ["null", "string"],
                        },
                        "segments.date": {"description": "The date when the click occurred.", "type": ["null", "string"], "format": "date"},
                    },
                },
                parameters={},
            ),
        )
        request_body = requester.get_request_body_json(
            stream_slice={
                "customer_id": "customers/123",
                "parent_slice": {"customer_id": "123", "parent_slice": {}},
                "start_time": "2025-07-18",
                "end_time": "2025-07-19",
            }
        )
        assert request_body == {
            "query": "SELECT ad_group.name, click_view.gclid, click_view.ad_group_ad, segments.date FROM click_view WHERE segments.date = '2025-07-18'"
        }


CONFIGS = [
    GoogleAdsStreamingDecoder(chunk_size=5, max_direct_decode_bytes=10),  # tiny chunk, tiny threshold → force streaming
    GoogleAdsStreamingDecoder(),  # huge chunk, big threshold → fast path
]


@pytest.fixture(params=CONFIGS, ids=lambda c: str(c))
def decoder(request):
    return request.param


class TestGoogleAdsStreamingDecoder:
    @dataclass
    class _FakeResponse:
        chunks: List[bytes]
        status: int = 200

        def iter_content(self, chunk_size=1):
            # Ignore chunk_size; we already control chunking via self.chunks
            for c in self.chunks:
                yield c

        def raise_for_status(self):
            if self.status >= 400:
                raise Exception(f"HTTP {self.status}")

    @staticmethod
    def _decode_all(decoder: GoogleAdsStreamingDecoder, resp: "_FakeResponse"):
        return {"results": [row for decoder_output in decoder.decode(resp) for row in decoder_output["results"]]}

    def test_is_stream_response_true(self, decoder):
        assert decoder.is_stream_response() is True

    def test_emits_each_row_from_single_message(self, decoder):
        """One server message with two results; delivered as a single chunk."""
        msg = [
            {
                "results": [
                    {"campaign": {"id": "1", "name": "A"}},
                    {"campaign": {"id": "2", "name": "B"}},
                ],
                "fieldMask": "campaign.id,campaign.name",
            }
        ]
        raw = json.dumps(msg).encode("utf-8")

        resp = self._FakeResponse(chunks=[raw])

        out = self._decode_all(decoder, resp)
        assert out == {"results": msg[0]["results"]}

    def test_handles_chunk_boundaries_inside_item_and_between_objects(self, decoder):
        """The object is split across arbitrary byte boundaries, including within strings."""
        msg = [
            {
                "results": [
                    {"segments": {"date": "2025-10-01"}, "metrics": {"clicks": 1}},
                    {"segments": {"date": "2025-10-02"}, "metrics": {"clicks": 2}},
                ]
            }
        ]
        s = json.dumps(msg)

        # Split deliberately in awkward places (inside keys/values)
        chunks = [
            s[:27].encode(),  # '[{"results": [{"segments":'
            s[27:48].encode(),  # ' {"date": "2025-10-01"'
            s[48:73].encode(),  # '}, "metrics": {"clicks": '
            s[73:74].encode(),  # '1'
            s[74:97].encode(),  # '}}, {"segments": {"date"'
            s[97:122].encode(),  # ': "2025-10-02"}, "metric'
            s[122:].encode(),  # 's": {"clicks": 2}}]}]'
        ]

        resp = self._FakeResponse(chunks=chunks)

        out = self._decode_all(decoder, resp)
        assert out == {"results": msg[0]["results"]}

    def test_preserves_multibyte_characters_split_across_chunks(self, decoder):
        msg = [{"results": [{"text": "café"}]}]
        raw = json.dumps(msg, ensure_ascii=False).encode("utf-8")
        split = raw.index("é".encode("utf-8")) + 1

        records = list(decoder._parse_records_from_stream([raw[:split], raw[split:]]))

        assert records == msg[0]["results"]
        assert "\ufffd" not in records[0]["text"]

    def test_preserves_multibyte_character_split_byte_by_byte_across_chunks(self, decoder):
        msg = [{"results": [{"text": "smile 😀"}]}]
        raw = json.dumps(msg, ensure_ascii=False).encode("utf-8")
        emoji = "😀".encode("utf-8")
        emoji_start = raw.index(emoji)
        chunks = [
            raw[:emoji_start],
            bytes([emoji[0]]),
            bytes([emoji[1]]),
            bytes([emoji[2]]),
            bytes([emoji[3]]),
            raw[emoji_start + len(emoji) :],
        ]

        records = list(decoder._parse_records_from_stream(chunks))

        assert records == msg[0]["results"]
        assert "\ufffd" not in records[0]["text"]

    def test_braces_inside_strings_do_not_confuse_depth(self, decoder):
        """Braces and brackets inside string values must not break item boundary tracking."""
        tricky_text = "note: has braces { like this } and [also arrays]"
        msg = [
            {
                "results": [
                    {"ad": {"id": "42"}, "desc": tricky_text},
                    {"ad": {"id": "43"}, "desc": tricky_text},
                ],
                "fieldMask": "ad.id,desc",
            }
        ]
        raw = json.dumps(msg).encode("utf-8")

        # Split to ensure the string spans chunks
        resp = self._FakeResponse(chunks=[raw[:40], raw[40:120], raw[120:]])

        out = self._decode_all(decoder, resp)
        assert out == {"results": msg[0]["results"]}

    def test_nested_objects_and_arrays_within_row(self, decoder):
        """A row containing nested dicts and arrays; ensures per-item depth is tracked correctly."""
        row = {
            "campaign": {"id": "9", "labels": [{"id": 1}, {"id": 2}]},
            "metrics": {"conversions": [0.1, 0.2, 0.3]},
        }
        msg = [{"results": [row]}]
        raw = json.dumps(msg).encode("utf-8")

        # Split across array/object boundaries
        resp = self._FakeResponse(chunks=[raw[:15], raw[15:35], raw[35:60], raw[60:]])

        out = self._decode_all(decoder, resp)
        assert out == msg[0]

    def test_empty_results_array_yields_nothing(self, decoder):
        msg = [{"results": []}]
        raw = json.dumps(msg).encode("utf-8")

        resp = self._FakeResponse(chunks=[raw])

        out = self._decode_all(decoder, resp)
        assert out == msg[0]

    def test_brackets_inside_strings_are_ignored_for_item_boundaries(self, decoder):
        """
        Ensure [square] and {curly} brackets that appear inside quoted strings
        do NOT affect depth tracking and that rows are emitted correctly.
        Also covers escaped quotes and backslashes inside the same strings,
        with splits across chunk boundaries.
        """
        tricky1 = r"line with [brackets] and {braces} and escaped quote \" and backslash \\"
        tricky2 = r"second line with closing brackets ]} \} \] \" \\ and , commas"

        msg = [
            {
                "results": [
                    {"ad": {"id": "101"}, "text": tricky1},
                    {"ad": {"id": "102"}, "text": tricky2},
                ],
                "fieldMask": "ad.id,text",
            }
        ]
        raw = json.dumps(msg).encode("utf-8")

        # Split deliberately so the tricky strings are cut across chunk boundaries
        splits = [35, 70, 105, 160, 220, len(raw)]
        chunks = []
        start = 0
        for end in splits:
            chunks.append(raw[start:end])
            start = end

        resp = self._FakeResponse(chunks=chunks)

        out = self._decode_all(decoder, resp)
        assert out == {"results": msg[0]["results"]}

    def test_raises_on_unfinished_record_object(self, decoder):
        """
        Stream ends while a record object is not fully closed → must raise.
        Example: '[{"results":[{"a":1}, {"b":2'  (missing closing } ] })
        """
        truncated = b'[{"results":[{"a":1}, {"b":2'
        resp = self._FakeResponse(chunks=[truncated])

        with pytest.raises(AirbyteTracedException):
            # Force full consumption to reach EOF and trigger the strict check
            _ = list(decoder.decode(resp))

    def test_raises_on_unfinished_top_level_after_last_item_closed(self, decoder):
        """
        Even if the last item '}' closed cleanly, if the enclosing array/object
        isn't closed at EOF, we still raise.
        Example: '{"results":[{"x":1}]'  (missing final '}' )
        """
        raw = b'[{"results":[{"x":1}]'
        resp = self._FakeResponse(chunks=[raw])

        with pytest.raises(AirbyteTracedException):
            _ = list(decoder.decode(resp))

    def test_compact_json_no_spaces(self, decoder):
        msg = [{"results": [{"a": {"b": 1}}, {"a": {"b": 2}}]}]
        raw = json.dumps(msg, separators=(",", ":")).encode("utf-8")
        resp = self._FakeResponse(chunks=[raw])
        out = self._decode_all(decoder, resp)
        assert out == {"results": msg[0]["results"]}

    def test_pretty_printed_json_with_indent_and_newlines(self, decoder):
        msg = [{"results": [{"x": [1, 2, 3], "y": {"z": "ok"}}, {"x": [], "y": {"z": "still ok"}}]}]
        raw = json.dumps(msg, indent=2).encode("utf-8")
        resp = self._FakeResponse(chunks=[raw[:10], raw[10:40], raw[40:100], raw[100:]])
        out = self._decode_all(decoder, resp)
        assert out == {"results": msg[0]["results"]}

    def test_whitespace_and_tabs_between_tokens(self, decoder):
        msg = [{"results": [{"x": 1}, {"x": 2}]}]
        s = json.dumps(msg)
        noisy = s.replace("{", "{ \t\n").replace(":", " : \t").replace(",", " ,\n ").replace("}", " \n}")
        resp = self._FakeResponse(chunks=[noisy.encode("utf-8")])
        out = self._decode_all(decoder, resp)
        assert out == {"results": msg[0]["results"]}

    def test_midstream_chunked_encoding_error_propagates(self, decoder):
        """
        A network break (ChunkedEncodingError) should propagate from the decoder.
        The GoogleAdsRetriever handles retry logic at the connector level.
        """
        msg = [{"results": [{"i": 1}, {"i": 2}, {"i": 3}, {"i": 4}]}]
        raw = json.dumps(msg).encode("utf-8")
        splits = [len(raw) // 4, len(raw) // 2, 3 * len(raw) // 4, len(raw)]
        chunks = [raw[: splits[0]], raw[splits[0] : splits[1]], raw[splits[1] : splits[2]], raw[splits[2] :]]

        @dataclass
        class _ErroringResponse:
            parts: List[bytes]
            raise_after_index: int

            def iter_content(self, chunk_size=1):
                for idx, p in enumerate(self.parts):
                    yield p
                    if idx == self.raise_after_index:
                        raise ChunkedEncodingError("simulated midstream break")

            def raise_for_status(self):
                pass

        resp = _ErroringResponse(parts=chunks, raise_after_index=2)

        with pytest.raises(ChunkedEncodingError):
            _ = list(decoder.decode(resp))

    def test_stream_consumed_error_propagates_immediately(self, decoder):
        @dataclass
        class _AlreadyConsumedResponse:
            def iter_content(self, chunk_size=1):
                raise StreamConsumedError("already consumed")

            def raise_for_status(self):
                pass

        with pytest.raises(StreamConsumedError):
            _ = list(decoder.decode(_AlreadyConsumedResponse()))

    @dataclass
    class _BodyResponse:
        """Respects chunk_size by slicing the body bytes."""

        body: bytes
        status: int = 200

        def iter_content(self, chunk_size=1):
            for i in range(0, len(self.body), chunk_size):
                yield self.body[i : i + chunk_size]

        def raise_for_status(self):
            if self.status >= 400:
                raise Exception(f"HTTP {self.status}")

    def test_fast_path_under_threshold_uses_json_loads(self):
        """Body size == max_direct_decode_bytes - 1 - fast path is taken."""
        decoder = GoogleAdsStreamingDecoder()
        decoder.chunk_size = 1024
        decoder.max_direct_decode_bytes = 5 * 1024

        base = [{"results": [{"x": 1}]}]
        raw = json.dumps(base, separators=(",", ":")).encode()
        # pad to reach exactly the threshold
        pad_len = decoder.max_direct_decode_bytes - len(raw)
        base[0]["results"][0]["pad"] = "x" * (pad_len - 10)
        raw = json.dumps(base, separators=(",", ":")).encode()
        assert len(raw) == decoder.max_direct_decode_bytes - 1

        resp = self._BodyResponse(raw)
        with patch.object(decoder, "_parse_records_from_stream", wraps=decoder._parse_records_from_stream) as mock_stream:
            outputs = list(decoder.decode(resp))
            results = [row for batch in outputs for row in batch["results"]]
            assert results == base[0]["results"]
            mock_stream.assert_not_called()

    def test_exact_threshold_forces_streaming(self):
        """Body size == max_direct_decode_bytes - fast path is taken."""
        decoder = GoogleAdsStreamingDecoder(chunk_size=1024, max_direct_decode_bytes=5 * 1024)

        base = [{"results": [{"x": 1}]}]
        raw = json.dumps(base, separators=(",", ":")).encode()
        # pad to reach exactly the threshold
        pad_len = decoder.max_direct_decode_bytes - len(raw)
        base[0]["results"][0]["pad"] = "x" * (pad_len - 9)
        raw = json.dumps(base, separators=(",", ":")).encode()
        assert len(raw) == decoder.max_direct_decode_bytes

        resp = self._BodyResponse(raw)
        with patch.object(decoder, "_parse_records_from_stream", wraps=decoder._parse_records_from_stream) as mock_stream:
            outputs = list(decoder.decode(resp))
            results = [row for batch in outputs for row in batch["results"]]
            assert results == base[0]["results"]
            mock_stream.assert_called_once()


def _daily_cursor(datetime_format: str = "%Y-%m-%d", cursor_granularity: Optional[timedelta] = timedelta(days=1)) -> ConcurrentCursor:
    """By default the shape of the incremental Google Ads streams' cursor: `%Y-%m-%d` dates with `cursor_granularity: P1D`."""
    return ConcurrentCursor(
        stream_name="test_stream",
        stream_namespace=None,
        stream_state={},
        message_repository=MagicMock(),
        connector_state_manager=MagicMock(),
        connector_state_converter=CustomFormatConcurrentStreamStateConverter(datetime_format=datetime_format, is_sequential_state=True),
        cursor_field=CursorField(cursor_field_key="segments.date"),
        slice_boundary_fields=("start_time", "end_time"),
        start=datetime(2026, 1, 1, tzinfo=timezone.utc),
        end_provider=lambda: datetime(2026, 2, 1, tzinfo=timezone.utc),
        cursor_granularity=cursor_granularity,
    )


def _google_ads_retriever(cursor=None) -> GoogleAdsRetriever:
    return GoogleAdsRetriever(
        name="test_stream",
        primary_key="id",
        requester=MagicMock(),
        record_selector=MagicMock(),
        config={},
        parameters={},
        cursor=cursor,
    )


class TestGoogleAdsRetriever:
    def test_given_cursor_then_splitter_is_bound_to_it(self):
        cursor = _daily_cursor()

        retriever = _google_ads_retriever(cursor)

        assert retriever.request_window_splitter == cursor.split_request_window
        assert retriever.request_window_splitting == RequestWindowSplitting()

    def test_given_no_cursor_then_no_splitter(self):
        """Full refresh streams have no splittable cursor, so they only ever retry in place."""
        retriever = _google_ads_retriever()

        assert retriever.request_window_splitter is None

    @pytest.mark.parametrize(
        "error", [ChunkedEncodingError, requests.exceptions.ConnectionError], ids=["chunked_encoding_error", "read_timeout"]
    )
    def test_chunked_encoding_error_on_splittable_window_raises_split_required(self, error):
        """
        A 14-day window can still be halved, so the error is handed to the CDK as a split request instead of
        being retried here. The read is attempted once; the CDK then reads each half. A stream stalled past the
        idle timeout raises requests' ConnectionError from iter_content and is handled the same way.
        """
        retriever = _google_ads_retriever(_daily_cursor())
        call_count = 0

        def mock_read_pages(*args, **kwargs):
            nonlocal call_count
            call_count += 1
            raise error("simulated network error")
            yield

        stream_slice = StreamSlice(
            partition={"customer_id": "123"},
            cursor_slice={"start_time": "2026-01-01", "end_time": "2026-01-14"},
        )

        with patch.object(SimpleRetriever, "_read_pages", side_effect=mock_read_pages):
            with pytest.raises(RequestWindowSplitRequiredException) as exc_info:
                list(retriever._read_pages(MagicMock(), stream_slice))

        assert call_count == 1
        assert isinstance(exc_info.value.__cause__, error)
        assert "test_stream" in exc_info.value.internal_message

    def test_can_split_window_agrees_with_the_cursor(self):
        """The probe uses the cursor's own `split_request_window`, so it answers exactly as the CDK will."""
        cursor = _daily_cursor()
        retriever = _google_ads_retriever(cursor)
        two_weeks = StreamSlice(partition={"customer_id": "123"}, cursor_slice={"start_time": "2026-01-01", "end_time": "2026-01-14"})
        one_day = StreamSlice(partition={"customer_id": "123"}, cursor_slice={"start_time": "2026-01-01", "end_time": "2026-01-01"})

        assert retriever._can_split_window(two_weeks) is True
        assert cursor.split_request_window(two_weeks) == [
            StreamSlice(partition={"customer_id": "123"}, cursor_slice={"start_time": "2026-01-01", "end_time": "2026-01-07"}),
            StreamSlice(partition={"customer_id": "123"}, cursor_slice={"start_time": "2026-01-08", "end_time": "2026-01-14"}),
        ]
        assert retriever._can_split_window(one_day) is False
        assert cursor.split_request_window(one_day) is None

    def test_can_split_window_is_false_without_cursor(self):
        retriever = _google_ads_retriever()
        stream_slice = StreamSlice(partition={"customer_id": "123"}, cursor_slice={"start_time": "2026-01-01", "end_time": "2026-01-14"})

        assert retriever._can_split_window(stream_slice) is False

    @pytest.mark.parametrize(
        "error", [ChunkedEncodingError, requests.exceptions.ConnectionError], ids=["chunked_encoding_error", "read_timeout"]
    )
    def test_chunked_encoding_error_on_one_day_window_with_cursor_retries_in_place(self, error):
        """At the 1-day floor the cursor cannot split, so the retriever falls back to its own retries."""
        retriever = _google_ads_retriever(_daily_cursor())
        call_count = 0

        def mock_read_pages_with_error(*args, **kwargs):
            nonlocal call_count
            call_count += 1
            if call_count < 3:
                raise error("simulated network error")
            yield MagicMock()

        stream_slice = StreamSlice(
            partition={"customer_id": "123"},
            cursor_slice={"start_time": "2026-01-01", "end_time": "2026-01-01"},
        )

        with patch.object(SimpleRetriever, "_read_pages", side_effect=mock_read_pages_with_error):
            records = list(retriever._read_pages(MagicMock(), stream_slice))

        assert len(records) == 1
        assert call_count == 3

    def test_chunked_encoding_error_on_one_day_window_fails_after_exactly_three_retries(self):
        """A drop that persists at the 1-day floor is read 1 + MAX_RETRIES times, then fails as a transient error."""
        retriever = _google_ads_retriever(_daily_cursor())
        call_count = 0

        def mock_read_pages_always_fails(*args, **kwargs):
            nonlocal call_count
            call_count += 1
            raise ChunkedEncodingError("persistent network error")
            yield

        stream_slice = StreamSlice(partition={"customer_id": "123"}, cursor_slice={"start_time": "2026-01-01", "end_time": "2026-01-01"})

        with patch.object(SimpleRetriever, "_read_pages", side_effect=mock_read_pages_always_fails):
            with pytest.raises(AirbyteTracedException) as exc_info:
                list(retriever._read_pages(MagicMock(), stream_slice))

        assert call_count == 4
        assert exc_info.value.failure_type.value == "transient_error"
        assert exc_info.value.message == (
            "Response stream was interrupted. The slice is already at minimum size (1 day) and 3 retries were exhausted."
        )
        assert isinstance(exc_info.value.__cause__, ChunkedEncodingError)

    def test_criterion_full_refresh_slice_retries_instead_of_failing_to_parse_dates(self):
        """
        The criterion streams' full refresh branch carries a `%Y-%m-%d %H:%M:%S.%f` start_date..now window and a cursor
        without `cursor_granularity`, so its splitter cannot split it. It used to raise a ValueError parsing the boundaries
        as `%Y-%m-%d`; now it is retried in place and fails with the full refresh wording, not the 1-day one.
        """
        retriever = _google_ads_retriever(_daily_cursor(datetime_format="%Y-%m-%d %H:%M:%S.%f", cursor_granularity=None))
        call_count = 0

        def mock_read_pages_always_fails(*args, **kwargs):
            nonlocal call_count
            call_count += 1
            raise ChunkedEncodingError("simulated network error")
            yield

        stream_slice = StreamSlice(
            partition={"customer_id": "123"},
            cursor_slice={"start_time": "2026-01-01 00:00:00.000000", "end_time": "2026-01-14 23:59:59.999999"},
        )

        with patch.object(SimpleRetriever, "_read_pages", side_effect=mock_read_pages_always_fails):
            with pytest.raises(AirbyteTracedException) as exc_info:
                list(retriever._read_pages(MagicMock(), stream_slice))

        assert retriever.request_window_splitter is not None
        assert call_count == 4
        assert exc_info.value.message == "Response stream was interrupted. 3 retries were exhausted."

    def test_chunked_encoding_error_retries_on_minimum_slice(self):
        """
        Verify that GoogleAdsRetriever retries when error occurs on minimum slice (1 day).
        """
        retriever = GoogleAdsRetriever(
            name="test_stream",
            primary_key="id",
            requester=MagicMock(),
            record_selector=MagicMock(),
            config={},
            parameters={},
        )

        call_count = 0

        def mock_read_pages_with_error(*args, **kwargs):
            nonlocal call_count
            call_count += 1
            if call_count < 3:
                raise ChunkedEncodingError("simulated network error")
            yield MagicMock()

        stream_slice = StreamSlice(
            partition={"customer_id": "123"},
            cursor_slice={"start_time": "2026-01-01", "end_time": "2026-01-01"},
        )

        with patch.object(retriever.__class__.__bases__[0], "_read_pages", side_effect=mock_read_pages_with_error):
            records = list(retriever._read_pages(MagicMock(), stream_slice))
            assert len(records) == 1
            assert call_count == 3

    def test_chunked_encoding_error_raises_after_max_retries_on_minimum_slice(self):
        """
        Verify that GoogleAdsRetriever raises AirbyteTracedException after max retries on minimum slice.
        """
        retriever = GoogleAdsRetriever(
            name="test_stream",
            primary_key="id",
            requester=MagicMock(),
            record_selector=MagicMock(),
            config={},
            parameters={},
        )

        call_count = 0

        def mock_read_pages_always_fails(*args, **kwargs):
            nonlocal call_count
            call_count += 1
            raise ChunkedEncodingError("persistent network error")

        stream_slice = StreamSlice(
            partition={"customer_id": "123"},
            cursor_slice={"start_time": "2026-01-01", "end_time": "2026-01-01"},
        )

        with patch.object(retriever.__class__.__bases__[0], "_read_pages", side_effect=mock_read_pages_always_fails):
            with pytest.raises(AirbyteTracedException) as exc_info:
                list(retriever._read_pages(MagicMock(), stream_slice))

            assert call_count == retriever.MAX_RETRIES + 1
            assert exc_info.value.failure_type.value == "transient_error"
            assert "retries were exhausted" in exc_info.value.message

    def test_successful_request_does_not_retry(self):
        """
        Verify that GoogleAdsRetriever does not retry when the request succeeds.
        """
        retriever = GoogleAdsRetriever(
            name="test_stream",
            primary_key="id",
            requester=MagicMock(),
            record_selector=MagicMock(),
            config={},
            parameters={},
        )

        call_count = 0

        def mock_read_pages_success(*args, **kwargs):
            nonlocal call_count
            call_count += 1
            yield MagicMock()
            yield MagicMock()

        stream_slice = StreamSlice(
            partition={"customer_id": "123"},
            cursor_slice={"start_time": "2026-01-01", "end_time": "2026-01-14"},
        )

        with patch.object(retriever.__class__.__bases__[0], "_read_pages", side_effect=mock_read_pages_success):
            records = list(retriever._read_pages(MagicMock(), stream_slice))
            assert len(records) == 2
            assert call_count == 1

    def test_chunked_encoding_error_retries_on_full_refresh_slice(self):
        """
        Verify that ChunkedEncodingError on a full refresh slice (no date boundaries)
        triggers retry with appropriate log message.
        """
        retriever = GoogleAdsRetriever(
            name="test_stream",
            primary_key="id",
            requester=MagicMock(),
            record_selector=MagicMock(),
            config={},
            parameters={},
        )

        call_count = 0

        def mock_read_pages_with_error(records_generator_fn, stream_slice):
            nonlocal call_count
            call_count += 1
            if call_count < 3:
                raise ChunkedEncodingError("Connection broken")
            yield {"id": "1", "name": "record1"}

        stream_slice = StreamSlice(
            partition={"customer_id": "123"},
            cursor_slice={},  # No date boundaries - full refresh
        )

        with patch.object(SimpleRetriever, "_read_pages", side_effect=mock_read_pages_with_error):
            records = list(retriever._read_pages(lambda x: [], stream_slice))

        assert call_count == 3
        assert len(records) == 1

    def test_chunked_encoding_error_raises_after_max_retries_on_full_refresh_slice(self):
        """
        Verify that ChunkedEncodingError on a full refresh slice raises AirbyteTracedException
        after MAX_RETRIES attempts with appropriate error message.
        """
        retriever = GoogleAdsRetriever(
            name="test_stream",
            primary_key="id",
            requester=MagicMock(),
            record_selector=MagicMock(),
            config={},
            parameters={},
        )

        def mock_read_pages_always_fails(records_generator_fn, stream_slice):
            raise ChunkedEncodingError("Connection broken")
            yield  # Make this a generator

        stream_slice = StreamSlice(
            partition={"customer_id": "123"},
            cursor_slice={},  # No date boundaries - full refresh
        )

        with patch.object(SimpleRetriever, "_read_pages", side_effect=mock_read_pages_always_fails):
            with pytest.raises(AirbyteTracedException) as exc_info:
                list(retriever._read_pages(lambda x: [], stream_slice))

        assert "retries were exhausted" in str(exc_info.value.message)
        assert "full refresh slice" in str(exc_info.value.internal_message)


_GOOGLE_ADS_RETRIEVER_CLASS = "source_google_ads.components.GoogleAdsRetriever"

_DEFAULT_CONFIG = {
    "credentials": {
        "developer_token": "test_token",
        "client_id": "test_client_id",
        "client_secret": "test_client_secret",
        "refresh_token": "test_refresh_token",
    },
    "customer_id": "1234567890",
    "start_date": "2021-01-01",
    "conversion_window_days": 14,
    "custom_queries_array": [],
}

_DYNAMIC_STREAM_CONFIG = {
    **_DEFAULT_CONFIG,
    "custom_queries_array": [
        {
            "query": "SELECT campaign.name FROM campaign",
            "primary_key": None,
            "cursor_field": None,
            "table_name": "test_custom_query",
        }
    ],
}


def _get_google_ads_retriever_streams():
    source = get_source(_DEFAULT_CONFIG)
    resolved = source.resolved_manifest
    streams = []
    for stream_def in resolved.get("streams", []):
        retriever = stream_def.get("retriever", {})
        inc_sync = stream_def.get("incremental_sync")
        if retriever.get("class_name") == _GOOGLE_ADS_RETRIEVER_CLASS and inc_sync:
            streams.append((stream_def["name"], inc_sync))
    return streams


def _get_built_streams_with_google_ads_retriever(config):
    source = get_source(config)
    result = []
    for stream in source.streams(config):
        factory = stream._stream_partition_generator._partition_factory
        retriever = factory._retriever
        if isinstance(retriever, GoogleAdsRetriever):
            result.append((stream.name, retriever))
    return result


@pytest.mark.parametrize(
    "stream_name,incremental_sync",
    [pytest.param(name, inc, id=name) for name, inc in _get_google_ads_retriever_streams()],
)
def test_custom_retriever_incremental_streams_declare_cursor_granularity(stream_name, incremental_sync):
    """
    The CDK only validates `request_window_splitting` for a SimpleRetriever declared in YAML; GoogleAdsRetriever
    wires it in Python, so this is the load-time guard. Without `cursor_granularity` the cursor can never split
    and every ChunkedEncodingError would fall through to 3 retries and a failure.
    """
    assert incremental_sync.get("cursor_granularity"), f"Stream {stream_name} has no cursor_granularity, so its window could never be split"


_CRITERION_STREAMS = {"ad_group_criterion", "ad_listing_group_criterion", "campaign_criterion"}


@pytest.mark.parametrize(
    "custom_queries",
    [
        pytest.param([], id="static_streams"),
        pytest.param(
            [{"query": "SELECT campaign.id, segments.date FROM campaign", "table_name": "custom_incremental", "primary_key": None}],
            id="custom_gaql_stream",
        ),
    ],
)
def test_built_google_ads_retriever_streams_split_with_their_own_cursor(custom_queries):
    """
    The factory, not the test, hands the cursor to GoogleAdsRetriever: every built incremental stream must split with
    its own (per-partition) cursor, streams without incremental_sync (FinalStateCursor) must not, and the criterion full
    refresh branch has a cursor but no cursor_granularity, so it cannot split either. Covers the dynamic custom GAQL
    streams and StateDelegatingStream branches the YAML guard above does not see.
    """
    config = {**_DEFAULT_CONFIG, "custom_queries_array": custom_queries}
    checked = set()
    for stream in get_source(config).streams(config):
        retriever = stream._stream_partition_generator._partition_factory._retriever
        if not isinstance(retriever, GoogleAdsRetriever):
            continue
        checked.add(stream.name)
        if isinstance(stream.cursor, FinalStateCursor):
            assert retriever.request_window_splitter is None, stream.name
            continue
        assert retriever.request_window_splitter == stream.cursor.split_request_window, stream.name
        if stream.name in _CRITERION_STREAMS:
            window = {"start_time": "2024-01-01 00:00:00.000000", "end_time": "2024-01-14 23:59:59.999999"}
            assert not retriever._can_split_window(StreamSlice(partition={"customer_id": "customers/1"}, cursor_slice=window)), stream.name
        else:
            window = {"start_time": "2024-01-01", "end_time": "2024-01-14"}
            assert retriever._can_split_window(StreamSlice(partition={"customer_id": "customers/1"}, cursor_slice=window)), stream.name
    assert _CRITERION_STREAMS <= checked
    if custom_queries:
        assert "custom_incremental" in checked


@pytest.mark.parametrize(
    "stream_name,retriever",
    [pytest.param(name, ret, id=name) for name, ret in _get_built_streams_with_google_ads_retriever(_DEFAULT_CONFIG)],
)
def test_default_streams_use_streaming_decoder_in_extractor(stream_name, retriever):
    extractor = retriever.record_selector.extractor
    assert isinstance(extractor, DpathExtractor), f"Stream {stream_name}: expected DpathExtractor, got {type(extractor).__name__}"
    assert isinstance(
        extractor.decoder, GoogleAdsStreamingDecoder
    ), f"Stream {stream_name}: expected GoogleAdsStreamingDecoder on extractor, got {type(extractor.decoder).__name__}"


@pytest.mark.parametrize(
    "stream_name, retriever",
    [
        pytest.param(name, ret, id=name)
        for name, ret in _get_built_streams_with_google_ads_retriever(_DYNAMIC_STREAM_CONFIG)
        if name == "test_custom_query"
    ],
)
def test_dynamic_streams_use_streaming_decoder_in_extractor(stream_name, retriever):
    extractor = retriever.record_selector.extractor
    assert isinstance(extractor, DpathExtractor), f"Dynamic stream {stream_name}: expected DpathExtractor, got {type(extractor).__name__}"
    assert isinstance(
        extractor.decoder, GoogleAdsStreamingDecoder
    ), f"Dynamic stream {stream_name}: expected GoogleAdsStreamingDecoder on extractor, got {type(extractor.decoder).__name__}"


class TestSerializeMessageFieldsTransformation:
    """Tests for SerializeMessageFieldsTransformation.

    This transformation serializes MESSAGE-type fields to JSON strings before
    FlattenNestedDictsTransformation runs, preventing nested dict values from
    being flattened into sub-keys that don't exist in the schema (causing NULL).
    """

    def setup_method(self):
        """Reset class-level state before each test."""
        CustomGAQuerySchemaLoader._all_message_fields = set()

    def test_serializes_nested_dict_message_field_to_json_string(self):
        """MESSAGE-type dict fields are serialized to JSON strings."""
        CustomGAQuerySchemaLoader._all_message_fields = {"change_event.old_resource"}
        record = {
            "change_event": {
                "old_resource": {"campaign": {"name": "test_campaign", "id": "123"}},
                "change_date_time": "2024-01-01",
            }
        }
        transformation = SerializeMessageFieldsTransformation()
        transformation.transform(record)

        assert record["change_event"]["old_resource"] == json.dumps({"campaign": {"name": "test_campaign", "id": "123"}})
        assert record["change_event"]["change_date_time"] == "2024-01-01"

    def test_serializes_multiple_message_fields(self):
        """Multiple MESSAGE-type fields are all serialized."""
        CustomGAQuerySchemaLoader._all_message_fields = {
            "change_event.old_resource",
            "change_event.new_resource",
        }
        record = {
            "change_event": {
                "old_resource": {"campaign": {"name": "old"}},
                "new_resource": {"campaign": {"name": "new"}},
                "change_date_time": "2024-01-01",
            }
        }
        transformation = SerializeMessageFieldsTransformation()
        transformation.transform(record)

        assert record["change_event"]["old_resource"] == json.dumps({"campaign": {"name": "old"}})
        assert record["change_event"]["new_resource"] == json.dumps({"campaign": {"name": "new"}})
        assert record["change_event"]["change_date_time"] == "2024-01-01"

    def test_no_op_when_no_message_fields(self):
        """No transformation when _all_message_fields is empty."""
        CustomGAQuerySchemaLoader._all_message_fields = set()
        record = {"change_event": {"old_resource": {"campaign": {"name": "test"}}}}
        original = json.dumps(record)

        transformation = SerializeMessageFieldsTransformation()
        transformation.transform(record)

        assert json.dumps(record) == original

    def test_no_op_when_field_not_in_record(self):
        """Gracefully handles fields declared as MESSAGE but missing from record."""
        CustomGAQuerySchemaLoader._all_message_fields = {"change_event.old_resource"}
        record = {"change_event": {"change_date_time": "2024-01-01"}}

        transformation = SerializeMessageFieldsTransformation()
        transformation.transform(record)

        assert record == {"change_event": {"change_date_time": "2024-01-01"}}

    def test_no_op_when_parent_path_missing(self):
        """Gracefully handles missing parent path in nested field."""
        CustomGAQuerySchemaLoader._all_message_fields = {"change_event.old_resource"}
        record = {"other_field": "value"}

        transformation = SerializeMessageFieldsTransformation()
        transformation.transform(record)

        assert record == {"other_field": "value"}

    def test_serializes_list_of_dicts(self):
        """MESSAGE-type list fields have each dict element serialized."""
        CustomGAQuerySchemaLoader._all_message_fields = {"ad_group.targeting_setting"}
        record = {
            "ad_group": {
                "targeting_setting": [
                    {"target_restriction": {"type": "KEYWORD"}},
                    {"target_restriction": {"type": "AUDIENCE"}},
                ],
            }
        }

        transformation = SerializeMessageFieldsTransformation()
        transformation.transform(record)

        assert record["ad_group"]["targeting_setting"] == [
            json.dumps({"target_restriction": {"type": "KEYWORD"}}),
            json.dumps({"target_restriction": {"type": "AUDIENCE"}}),
        ]

    def test_skips_non_dict_values(self):
        """Non-dict values in MESSAGE fields are left unchanged."""
        CustomGAQuerySchemaLoader._all_message_fields = {"change_event.old_resource"}
        record = {"change_event": {"old_resource": "already_a_string"}}

        transformation = SerializeMessageFieldsTransformation()
        transformation.transform(record)

        assert record["change_event"]["old_resource"] == "already_a_string"

    def test_end_to_end_serialize_then_flatten_preserves_message_fields(self):
        """
        End-to-end test demonstrating the fix:
        Without SerializeMessageFieldsTransformation, FlattenNestedDictsTransformation
        would flatten change_event.old_resource into sub-keys not in the schema,
        causing the original field to be lost (NULL).

        With serialization first, the MESSAGE field becomes a JSON string that
        flattening treats as a leaf value and preserves.
        """
        CustomGAQuerySchemaLoader._all_message_fields = {
            "change_event.old_resource",
            "change_event.new_resource",
        }

        record = {
            "change_event": {
                "old_resource": {"campaign": {"name": "old_name", "id": "123"}},
                "new_resource": {"campaign": {"name": "new_name", "id": "123"}},
                "change_date_time": "2024-01-15 10:30:00",
                "resource_type": "CAMPAIGN",
            }
        }

        # Step 1: Serialize MESSAGE fields
        serialize = SerializeMessageFieldsTransformation()
        serialize.transform(record)

        # After serialization, MESSAGE fields are JSON strings
        assert isinstance(record["change_event"]["old_resource"], str)
        assert isinstance(record["change_event"]["new_resource"], str)

        # Step 2: Flatten nested dicts
        flatten = FlattenNestedDictsTransformation()
        flatten.transform(record)

        # After flattening, the serialized values are preserved as dot-separated keys
        assert record["change_event.old_resource"] == json.dumps({"campaign": {"name": "old_name", "id": "123"}})
        assert record["change_event.new_resource"] == json.dumps({"campaign": {"name": "new_name", "id": "123"}})
        assert record["change_event.change_date_time"] == "2024-01-15 10:30:00"
        assert record["change_event.resource_type"] == "CAMPAIGN"

    def test_without_serialization_flatten_destroys_message_fields(self):
        """
        Demonstrates the bug: without serialization, FlattenNestedDictsTransformation
        recursively flattens MESSAGE fields into sub-keys like
        'change_event.old_resource.campaign.name' which don't exist in the schema,
        and the original 'change_event.old_resource' key is removed.
        """
        record = {
            "change_event": {
                "old_resource": {"campaign": {"name": "old_name", "id": "123"}},
                "change_date_time": "2024-01-15 10:30:00",
            }
        }

        flatten = FlattenNestedDictsTransformation()
        flatten.transform(record)

        # Bug: original field is gone, replaced by deeply-flattened sub-keys
        assert "change_event.old_resource" not in record
        assert "change_event.old_resource.campaign.name" in record
        assert "change_event.old_resource.campaign.id" in record

    def test_schema_loader_populates_message_fields(self, config_for_custom_query_tests, mocker):
        """CustomGAQuerySchemaLoader.get_json_schema() populates _all_message_fields
        with fields that have MESSAGE data type."""
        CustomGAQuerySchemaLoader._all_message_fields = set()

        query_object = MagicMock(
            return_value={
                "change_event.old_resource": Obj(data_type=Obj(name="MESSAGE"), is_repeated=False),
                "change_event.new_resource": Obj(data_type=Obj(name="MESSAGE"), is_repeated=False),
                "change_event.change_date_time": Obj(data_type=Obj(name="STRING"), is_repeated=False),
            }
        )
        mocker.patch(
            "source_google_ads.components.CustomGAQuerySchemaLoader.google_ads_client",
            return_value=Obj(get_fields_metadata=query_object),
        )

        config = config_for_custom_query_tests
        config["custom_queries_array"][0]["query"] = (
            "SELECT change_event.old_resource, change_event.new_resource, change_event.change_date_time FROM change_event"
        )

        schema_loader = CustomGAQuerySchemaLoader(
            config=config, query=config["custom_queries_array"][0]["query"], cursor_field="{{ False }}"
        )
        schema = schema_loader.get_json_schema()

        # MESSAGE fields are tracked
        assert "change_event.old_resource" in CustomGAQuerySchemaLoader._all_message_fields
        assert "change_event.new_resource" in CustomGAQuerySchemaLoader._all_message_fields
        # Non-MESSAGE fields are not tracked
        assert "change_event.change_date_time" not in CustomGAQuerySchemaLoader._all_message_fields

        # MESSAGE fields map to "string" type in schema
        assert schema["properties"]["change_event.old_resource"] == {"type": ["string", "null"]}
        assert schema["properties"]["change_event.new_resource"] == {"type": ["string", "null"]}


def _stream_to_retriever(stream):
    """Return the underlying retriever for either a top-level concurrent stream or a parent declarative stream."""
    factory = getattr(getattr(stream, "_stream_partition_generator", None), "_partition_factory", None)
    if factory is not None and hasattr(factory, "_retriever"):
        return factory._retriever
    return getattr(stream, "retriever", None)


def _collect_retrievers(config):
    """Yield `(stream_name, retriever)` tuples for every stream the source builds, including parent streams reached via `SubstreamPartitionRouter`."""
    source = get_source(config)
    seen: set = set()
    pairs: list = []

    def visit(name, retriever):
        if retriever is None or id(retriever) in seen:
            return
        seen.add(id(retriever))
        pairs.append((name, retriever))
        partition_router = getattr(retriever, "stream_slicer", None) or getattr(retriever, "partition_router", None)
        if isinstance(partition_router, SubstreamPartitionRouter):
            for parent_config in partition_router.parent_stream_configs:
                parent_stream = parent_config.stream
                visit(parent_stream.name, _stream_to_retriever(parent_stream))

    for stream in source.streams(config):
        visit(stream.name, _stream_to_retriever(stream))

    return pairs


@pytest.mark.parametrize(
    "stream_name,retriever",
    [pytest.param(name, ret, id=name) for name, ret in _collect_retrievers(_DEFAULT_CONFIG)],
)
def test_every_stream_has_timeout_adapter_mounted(stream_name, retriever):
    """Every stream's HTTP session must mount `TimeoutHTTPAdapter` on `https://`.

    Guards against regressions of the heartbeat-timeout class of failures where a
    stream's session lacked a default socket-level idle timeout and worker threads
    hung indefinitely on unresponsive Google Ads API calls. Covers data streams,
    custom GAQL streams, criterion streams, and parent streams reached via
    `SubstreamPartitionRouter` (e.g. `customer_client`, `accessible_accounts`).
    """
    requester = retriever.requester
    session = requester._http_client._session
    adapter = session.adapters.get("https://")
    assert isinstance(
        adapter, TimeoutHTTPAdapter
    ), f"Stream {stream_name}: expected TimeoutHTTPAdapter on `https://`, got {type(adapter).__name__}"


@pytest.mark.parametrize(
    "stream_name,retriever",
    [pytest.param(name, ret, id=name) for name, ret in _collect_retrievers(_DYNAMIC_STREAM_CONFIG) if name == "test_custom_query"],
)
def test_dynamic_streams_have_timeout_adapter_mounted(stream_name, retriever):
    """Dynamic (custom GAQL) streams must also mount `TimeoutHTTPAdapter` on `https://`."""
    requester = retriever.requester
    session = requester._http_client._session
    adapter = session.adapters.get("https://")
    assert isinstance(
        adapter, TimeoutHTTPAdapter
    ), f"Dynamic stream {stream_name}: expected TimeoutHTTPAdapter on `https://`, got {type(adapter).__name__}"


_SERVICE_ACCOUNT_KEY_DICT = {
    "type": "service_account",
    "project_id": "test-project",
    "private_key_id": "key-id",
    "private_key": "-----BEGIN PRIVATE KEY-----\nfake\n-----END PRIVATE KEY-----\n",
    "client_email": "sa@test-project.iam.gserviceaccount.com",
    "client_id": "1234567890",
    "auth_uri": "https://accounts.google.com/o/oauth2/auth",
    "token_uri": "https://oauth2.googleapis.com/token",
}


@patch("source_google_ads.google_ads.service_account.Credentials")
def test_service_account_authenticator_emits_bearer_token_with_subject(mock_credentials_cls):
    delegated = MagicMock()
    delegated.valid = False
    delegated.token = "ya29.test"

    base = MagicMock()
    base.with_subject.return_value = delegated
    mock_credentials_cls.from_service_account_info.return_value = base

    authenticator = GoogleAdsServiceAccountAuthenticator(
        config={
            "credentials": {
                "auth_type": "Service",
                "developer_token": "developer_token",
                "service_account_info": json.dumps(_SERVICE_ACCOUNT_KEY_DICT),
                "impersonated_email": "user@example.com",
            }
        },
        parameters={},
    )

    assert authenticator.auth_header == "Authorization"
    assert authenticator.token == "Bearer ya29.test"
    mock_credentials_cls.from_service_account_info.assert_called_once_with(
        _SERVICE_ACCOUNT_KEY_DICT, scopes=["https://www.googleapis.com/auth/adwords"]
    )
    base.with_subject.assert_called_once_with("user@example.com")
    delegated.refresh.assert_called_once()


@patch("source_google_ads.google_ads.service_account.Credentials")
def test_service_account_authenticator_skips_subject_when_not_configured(mock_credentials_cls):
    credentials = MagicMock()
    credentials.valid = True
    credentials.token = "ya29.direct"
    mock_credentials_cls.from_service_account_info.return_value = credentials

    authenticator = GoogleAdsServiceAccountAuthenticator(
        config={
            "credentials": {
                "auth_type": "Service",
                "developer_token": "developer_token",
                "service_account_info": _SERVICE_ACCOUNT_KEY_DICT,
            }
        },
        parameters={},
    )

    assert authenticator.token == "Bearer ya29.direct"
    credentials.with_subject.assert_not_called()
    credentials.refresh.assert_not_called()


def test_service_account_authenticator_rejects_missing_info():
    authenticator = GoogleAdsServiceAccountAuthenticator(
        config={"credentials": {"auth_type": "Service", "developer_token": "x", "impersonated_email": "u@example.com"}},
        parameters={},
    )

    with pytest.raises(AirbyteTracedException) as exc_info:
        _ = authenticator.token

    assert "service_account_info" in exc_info.value.message


def test_service_account_authenticator_rejects_invalid_json():
    authenticator = GoogleAdsServiceAccountAuthenticator(
        config={
            "credentials": {
                "auth_type": "Service",
                "developer_token": "x",
                "service_account_info": "not-json",
                "impersonated_email": "u@example.com",
            }
        },
        parameters={},
    )

    with pytest.raises(AirbyteTracedException) as exc_info:
        _ = authenticator.token

    assert "service_account_info" in exc_info.value.message


def test_service_account_authenticator_rejects_non_object_json():
    authenticator = GoogleAdsServiceAccountAuthenticator(
        config={
            "credentials": {
                "auth_type": "Service",
                "developer_token": "x",
                "service_account_info": "[]",
            }
        },
        parameters={},
    )

    with pytest.raises(AirbyteTracedException) as exc_info:
        _ = authenticator.token

    assert "JSON object" in exc_info.value.message


@patch("source_google_ads.google_ads.service_account.Credentials")
def test_service_account_authenticator_reports_refresh_failure_as_config_error(mock_credentials_cls):
    """A rejected key or missing delegation is a config problem, not a system failure."""
    credentials = MagicMock()
    credentials.valid = False
    credentials.refresh.side_effect = google_auth_exceptions.RefreshError("unauthorized_client")
    mock_credentials_cls.from_service_account_info.return_value = credentials

    authenticator = GoogleAdsServiceAccountAuthenticator(
        config={
            "credentials": {
                "auth_type": "Service",
                "developer_token": "x",
                "service_account_info": _SERVICE_ACCOUNT_KEY_DICT,
            }
        },
        parameters={},
    )

    with pytest.raises(AirbyteTracedException) as exc_info:
        _ = authenticator.token

    assert exc_info.value.failure_type == FailureType.config_error


@patch("source_google_ads.google_ads.service_account.Credentials")
def test_service_account_authenticator_rejects_unusable_key_material(mock_credentials_cls):
    """`from_service_account_info` raises ValueError for an incomplete key; classify it."""
    mock_credentials_cls.from_service_account_info.side_effect = ValueError("No key could be detected.")

    authenticator = GoogleAdsServiceAccountAuthenticator(
        config={"credentials": {"auth_type": "Service", "developer_token": "x", "service_account_info": '{"type": "service_account"}'}},
        parameters={},
    )

    with pytest.raises(AirbyteTracedException) as exc_info:
        _ = authenticator.token

    assert exc_info.value.failure_type == FailureType.config_error
