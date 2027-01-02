# HTTP-API-based Connectors

The CDK offers base classes that greatly simplify writing HTTP API-based connectors. Some of the most useful features include helper functionality for:

- Authentication \(basic auth, Oauth2, or any custom auth method\)
- Pagination
- Handling rate limiting with static or dynamic backoff timing
- Caching

All these features have sane off-the-shelf defaults but are completely customizable depending on your use case. They can also be combined with other stream features described in the [full refresh streams](full-refresh-stream.md) and [incremental streams](incremental-stream.md) sections.

## Overview of HTTP Streams

Just like any general HTTP request, the basic `HTTPStream` requires a url to perform the request, and instructions on how to parse the resulting response.

The full request path is broken up into two parts, the base url and the path. This makes it easy for developers to create a Source-specific base `HTTPStream` class, with the base url filled in, and individual streams for each available HTTP resource. The [Stripe CDK implementation](https://github.com/airbytehq/airbyte/blob/master/airbyte-integrations/connectors/source-stripe/source_stripe/source.py) is a reification of this pattern.

The base url is set via the `url_base` property, while the path is set by implementing the abstract `path` function.

The `parse_response` function instructs the stream how to parse the API response. This returns an `Iterable`, whose elements are each later transformed into an `AirbyteRecordMessage`. API routes whose response contains a single record generally have a `parse_reponse` function that return a list of just that one response. Routes that return a list, usually have a `parse_response` function that return the received list with all elements. Pulling the data out from the response is sufficient, any deserialization is handled by the CDK.

Lastly, the `HTTPStream` must describe the schema of the records it outputs using JsonSchema. The simplest way to do this is by placing a `.json` file per stream in the `schemas` directory in the generated python module. The name of the `.json` file must match the lower snake case name of the corresponding Stream. Here are [examples](https://github.com/airbytehq/airbyte/tree/master/airbyte-integrations/connectors/source-stripe/source_stripe/schemas) from the Stripe API.

You can also dynamically set your schema. See the [schema docs](full-refresh-stream.md#defining-the-streams-schema) for more information.

These four elements - the `url_base` property, the `path` function, the `parse_response` function and the schema file - are the bare minimum required to implement the `HTTPStream`, and can be seen in the same [Stripe example](https://github.com/airbytehq/airbyte/blob/master/airbyte-integrations/connectors/source-stripe/source_stripe/source.py#L38).

This basic implementation gives us a Full-Refresh Airbyte Stream. We say Full-Refresh since the stream does not have state and will always indiscriminately read all data from the underlying API resource.

## Authentication

The CDK supports Basic and OAuth2.0 authentication via the `TokenAuthenticator` and `Oauth2Authenticator` classes respectively. Both authentication strategies are identical in that they place the api token in the `Authorization` header. The `OAuth2Authenticator` goes an additional step further and has mechanisms to, given a refresh token, refresh the current access token. Note that the `OAuth2Authenticator` currently only supports refresh tokens and not the full OAuth2.0 loop.

Using either authenticator is as simple as passing the created authenticator into the relevant `HTTPStream` constructor. Here is an [example](https://github.com/airbytehq/airbyte/blob/master/airbyte-integrations/connectors/source-stripe/source_stripe/source.py#L242) from the Stripe API.

## Pagination

Most APIs, when facing a large call, tend to return the results in pages. The CDK accommodates paging via the `next_page_token` function. This function is meant to extract the next page "token" from the latest response. The contents of a "token" are completely up to the developer: it can be an ID, a page number, a partial URL etc.. The CDK will continue making requests as long as the `next_page_token` continues returning non-`None` results. This can then be used in the `request_params` and other methods in `HttpStream` to page through API responses. Here is an [example](https://github.com/airbytehq/airbyte/blob/master/airbyte-integrations/connectors/source-stripe/source_stripe/streams.py#L34) from the Stripe API.

## Rate Limiting

The CDK, by default, will conduct exponential backoff on the HTTP code 429 and any 5XX exceptions, and fail after 5 tries.

Retries are governed by the `should_retry` and the `backoff_time` methods. Override these methods to customise retry behavior. Here is an [example](https://github.com/airbytehq/airbyte/blob/master/airbyte-integrations/connectors/source-slack/source_slack/source.py#L72) from the Slack API.

Note that Airbyte will always attempt to make as many requests as possible and only slow down if there are errors. It is not currently possible to specify a rate limit Airbyte should adhere to when making requests.

### Stream Slicing

When implementing [stream slicing](incremental-stream.md#streamstream_slices) in an `HTTPStream` each Slice is equivalent to a HTTP request; the stream will make one request per element returned by the `stream_slices` function. The current slice being read is passed into every other method in `HttpStream` e.g: `request_params`, `request_headers`, `path`, etc.. to be injected into a request. This allows you to dynamically determine the output of the `request_params`, `path`, and other functions to read the input slice and return the appropriate value.

## Nested Streams & Caching

It's possible to cache data from a stream onto a temporary file on disk.

This is especially useful when dealing with streams that depend on the results of another stream e.g: `/employees/{id}/details`. In this case, we can use caching to write the data of the parent stream to a file to use this data when the child stream synchronizes, rather than performing a full HTTP request again.

The caching mechanism works as follows: If the request is made for the first time, the returned value will be written to disk (all requests made by the `read_records` method will be written to the cache file). When the same request is made again, instead of making another HTTP request, the result will instead be read from disk. It is checked whether the required request is in the cache file, and if so, the data from this file is returned. However, if the check for the request's existence in the cache file fails, a new request will be made, and its result will be added to the cache file.

Caching can be enabled by overriding the `use_cache` property of the `HttpStream` class to return `True`.

### Parent and child streams

For child streams, the CDK provides `HttpSubStream`, a subclass of `HttpStream` that overrides `stream_slices()` to read the parent stream's records and yield one slice per parent record in the form `{"parent": parent_record}`. This is different from inheriting from `HttpStream` directly: a plain `HttpStream` has no parent awareness, so you would have to implement `stream_slices()` yourself to call the parent and track its records. `HttpSubStream` marks the stream as having multiple slices, while the child still implements the usual request methods such as `path()` and `request_params()` using `stream_slice["parent"]` to scope each request (for example, `/employees/{parent_id}/details`).

Pass the parent stream instance to the `HttpSubStream` constructor and turn on parent caching by overriding the parent's `use_cache` property:

```python
from airbyte_cdk.sources.streams.http import HttpStream, HttpSubStream


class Employees(HttpStream):
    name = "employees"
    primary_key = "id"

    @property
    def use_cache(self) -> bool:
        return True

    def path(self, **kwargs) -> str:
        return "employees"


class EmployeeDetails(HttpSubStream):
    name = "employee_details"
    primary_key = "id"

    def __init__(self, parent: Employees, **kwargs):
        super().__init__(parent=parent, **kwargs)

    def path(self, stream_slice, **kwargs) -> str:
        return f"employees/{stream_slice['parent']['id']}/details"
```

Caching the parent stream avoids repeating the same parent HTTP request when the parent is read separately or by multiple child streams that each read the parent. `HttpSubStream.stream_slices()` itself iterates the parent records once to produce the child slices for a sync, so a single child sync does not reread the parent once per slice.

### Incremental child streams

Incremental sync is configured on the child stream itself, not inherited from its parent. `HttpSubStream` only turns parent records into slices; it does **not** make the child incremental or add cursor filtering to the child endpoint. The CDK treats a stream as incremental when it has a cursor, such as `cursor_field`. To implement incremental sync, set `cursor_field` and implement state handling with `IncrementalMixin` (or the legacy `get_updated_state`), restoring state before reading and advancing it as records are emitted. See [Incremental Streams](incremental-stream.md). `supported_sync_modes` is catalog output derived by the CDK from the stream's cursor; declaring it alone does not implement checkpointing.

If the child API supports a filter (for example, an `updated_since` query parameter), read `stream_state` in `request_params()` or `path()` and pass that filter so the child fetches only records newer than the last cursor. If the child endpoint does not support incremental filtering, marking the stream incremental will not reduce the data fetched from that endpoint; the stream can still checkpoint the cursor from returned records, or it can stay a full-refresh stream. A parent stream being incremental also does not automatically make its child streams incremental.

Checkpointing with `HttpSubStream` needs care. `HttpSubStream` iterates parent records without guaranteeing that child records arrive in cursor order across parents. If a global child cursor advances while reading one parent and the sync fails before another parent's older records are read, resuming from that cursor can skip those records. Use per-parent state or defer advancing the global child checkpoint until all parent slices have completed.
