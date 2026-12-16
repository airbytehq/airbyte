> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

# Contributing to source-google-ads

For general guidance on contributing to Airbyte connectors, see the [Connector Development documentation](https://docs.airbyte.com/connector-development/).

## Connector type

Low-code: the streams are declared in `source_google_ads/manifest.yaml`, and `source_google_ads/components.py` holds the custom components the manifest references (requesters that build GAQL queries, the streaming decoder, `GoogleAdsRetriever`, state migrations, transformations). `source_google_ads/streams.py` still contains the older Python stream classes (`IncrementalGoogleAdsStream` and friends); they are not what the manifest runs.

## Custom query HTTP 400 errors

Custom query streams use `custom_query_error_handler` to report HTTP 400 responses as `config_error`, including Google's GoogleAdsFailure message. Its filter must match on `http_codes` only. Never add `predicate` or `error_message_contains` to filters on `searchStream` requesters: the CDK evaluates them on every response and calls `response.json()`, buffering large streamed 200 responses (#78514). Built-in streams keep `base_error_handler`, so a 400 there remains `system_error`.

Mock-server coverage is in `test_custom_query_400_fails_as_config_error_with_google_message`, `test_custom_query_400_without_details_falls_back_to_error_message`, `test_custom_query_successful_response_body_not_parsed_by_error_handler`, and `test_builtin_stream_400_remains_system_error`.

## HTTP 403 responses

`GoogleAdsErrorHandler` in `components.py` handles every HTTP 403 for `base_error_handler` and `custom_query_error_handler`. It reads Google's `authorizationError` code from the response body:

- `CUSTOMER_NOT_ENABLED` (the account did not finish signup or is deactivated) is ignored. The other accounts of a manager account (MCC) still sync (#12486).
- Every other 403 fails the stream with a `config_error` and Google's message, for example `USER_PERMISSION_DENIED` or a deleted Google Cloud project on `customers:listAccessibleCustomers`.

Do not go back to a plain `HttpResponseFilter` that ignores 403. The CDK reads an ignored response as an empty page, so a stream that could read no account ended COMPLETE with zero records, and Full Refresh Overwrite replaced its table with an empty one (#94224). Do not move the 403 check into a `predicate` or `error_message_contains` either. The CDK evaluates those conditions for every response, including large streamed 200 bodies (#68030, #78514). The handler reads the body of a 403 only.

Tests: `test_google_ads_error_handler_*` in `unit_tests/test_components.py`, and the `*_403_fails_stream`, `*_denied_*` and `*_mixed_access_mcc_*` tests in `unit_tests/mock_server`.

## Custom query mappings and validation

Custom GAQL queries become streams through the `ConfigComponentsResolver` in `custom_ga_query_stream`, which copies values from each `custom_queries_array` item into the stream template. The CDK renders each mapping value with Jinja, runs the result through `ast.literal_eval` and, unless the mapping sets `value_type: string`, parses a string result as YAML. Keep these rules when editing that block or `SourceGoogleAds.streams()`:

- **`query` is written as a Python string literal.** The two `query` mappings (`schema_loader.query` and `retriever.requester.$parameters.query`) use `{{ '%r' | format(components_values.get('query', '')) }}` with `value_type: string`, so the requester and the schema loader receive exactly the configured text. Both parts are needed: `ast.literal_eval` runs before YAML and removes the quotes that `| tojson` adds, and `value_type: string` on its own still unquotes a query that is itself a quoted literal. Do not add `| trim`. The `condition` values read the raw query only to decide true or false, so they stay as they are.
- **The stream name mappings stay as pasted text.** `name` and `retriever.requester.$parameters.stream_name` render `components_values['table_name']` with no serializer and no `value_type`, and the two must stay identical. The literal and YAML steps normalize names (text after ` #` is dropped, outer spaces and wrapping quotes are removed), and destination tables and saved state are keyed by stream name, so serializing the name would rename existing streams. `unit_tests/test_custom_query_config.py` pins today's resolved names.
- **The stream name is evaluated again.** The CDK evaluates a stream name as an interpolated string while the stream is built (`GoogleAdsRetriever.__post_init__` reads `self.name`) and again for every record. `_validate_custom_queries` refuses a `table_name` that contains `{{`, `{%` or `{#`, or a quote together with `{` or `\` (while a name resolves, only a quoted literal lets the literal and YAML steps join text or decode an escape into a new `{`), and a `query` or any other custom query key or value that contains `{{`, `{%` or `{#`. It also parses each query with `GAQL.parse` from `components.py` and reports a failure as a config error that names the position, for example `custom_queries_array[1].query`, without repeating the value.
- **Cursor values are pasted as text.** The custom query cursor mappings paste `conversion_window_days`, `start_date` and `end_date` into the cursor definition. `_validate_cursor_values` repeats the spec's rules for them (the two date patterns from `spec.json`, and a number for the conversion window), so a change to those spec patterns needs the same change there.
- **The validation runs in `SourceGoogleAds.streams()` and `SourceGoogleAds.check()`.** `streams()` runs it before `super().streams()` and reads `self._config`, because `ConcurrentDeclarativeSource.streams()` builds the streams from the source's own config, not from its `config` argument. `check()` runs the same two validators before `super().check()` and returns the config error's own message: raised while the streams are built, the error would reach the connection test wrapped in `CheckStream`'s message for a failure to discover streams. If the `streams()` override is removed, the validation must move with it so that it still runs before any custom query stream is built.

## Incremental Stream Considerations

The Google Ads API supports date-based segmentation in GAQL queries. The 19 incremental report streams share `incremental_stream_base` in the manifest (12 of them through `incremental_non_manager_stream_base`): a `DatetimeBasedCursor` on `segments.date` with `datetime_format: "%Y-%m-%d"`, `cursor_granularity: P1D` and `step: P14D` (`click_view` steps `P1D`), partitioned per customer account by a `SubstreamPartitionRouter` over `customer_client` (`customer_client_non_manager` for the non-manager base), so each customer keeps its own cursor.

## Interrupted report streams (ChunkedEncodingError)

Google Ads streams large reports, and the connection sometimes drops mid-download, which `requests` raises as a `ChunkedEncodingError` (or as a `ConnectionError` when the download stalls past the 300-second idle timeout). `GoogleAdsRetriever` in `components.py` recovers from both:

- **Incremental streams:** the error is turned into the CDK's `RequestWindowSplitRequiredException`, and the CDK's request window splitting (`SimpleRetriever._read_records_or_split_request_window`, CDK 7.33+) halves the date window with the stream's own cursor and reads each half in turn. A 14-day window reaches its first 1-day window after 3 splits (4 at most); the CDK caps the depth at 10. Only the partition (customer) whose window dropped is split; other customers are unaffected, and each customer's cursor still advances once, after all of its halves succeed.
- **At the 1-day floor, on streams without `incremental_sync`, and on the criterion streams' full refresh branch:** the same window gets 3 in-place retries (`GoogleAdsRetriever.MAX_RETRIES`), and the stream fails with a `transient_error` only if all of them fail.

The opt-in is wired in Python, not in the manifest. The CDK only builds a `request_window_splitting` block for a plain `SimpleRetriever`, so `GoogleAdsRetriever` declares `request_window_splitting = RequestWindowSplitting()` as a class default, takes the stream cursor through its `cursor` field (the factory passes `cursor=` to every retriever), and binds `request_window_splitter` to it in `__post_init__`. When editing streams:

- Every incremental stream whose requester filters on `start_time`/`end_time` must keep `cursor_granularity` on its cursor: without it the cursor can never split, so a drop only gets the 3 in-place retries. The criterion streams' full refresh branch must NOT get `cursor_granularity`: `CriterionFullRefreshRequester` ignores the window, so a split would resend the same unfiltered query once per child. `unit_tests/test_components.py::test_custom_retriever_incremental_streams_declare_cursor_granularity` checks the top-level manifest streams (it skips `StateDelegatingStream` branches and dynamic streams); `test_built_google_ads_retriever_streams_split_with_their_own_cursor` checks the wiring on the built streams, including an incremental custom GAQL stream.
- Do not put `request_window_splitting` in the manifest for this `CustomRetriever`: the factory cannot build it there (the default lives on the class).
- Records emitted before the drop are re-emitted when the window is split or retried. Destinations remove them by primary key only in deduplicated sync modes; plain Append keeps them on every stream, and `shopping_performance_view` and custom GAQL streams have no primary key at all.

The criterion streams (`ad_group_criterion`, `campaign_criterion`, `ad_listing_group_criterion`) use `CriterionRetriever` on their incremental branch, which has no `ChunkedEncodingError` handling at all; only their full refresh branch goes through `GoogleAdsRetriever`.

Tests: `unit_tests/test_components.py::TestGoogleAdsRetriever` (unit, with a real daily cursor) and `unit_tests/mock_server/test_chunked_encoding_error.py` (end to end through the CDK, including a two-customer case where only one customer's window is split).
