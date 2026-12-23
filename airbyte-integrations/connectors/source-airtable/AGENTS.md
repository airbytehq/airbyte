> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

# source-airtable: Unique Behaviors

## 1. Single-Use Rotating Refresh Tokens

Airtable's OAuth implementation issues single-use refresh tokens. Every time an access token is refreshed, the old refresh token is invalidated and a new one is returned. The connector uses `refresh_token_updater` to persist the new refresh token back to the connection configuration after each token exchange.

**Why this matters:** If a token refresh succeeds but the new refresh token fails to persist (e.g., due to a crash or network issue between the exchange and the config update), the connection becomes permanently broken and requires re-authentication. Standard OAuth connectors can retry with the same refresh token, but Airtable cannot.

## 2. Short-Lived Access Tokens (60-Minute Expiry)

In addition to the single-use refresh tokens above, Airtable access tokens expire **60 minutes after they are issued** ([Airtable token expiry docs](https://airtable.com/developers/web/api/oauth-reference#token-expiry-refresh-tokens)). This means tokens are refreshed frequently, and the single-use rotation in section 1 happens on every refresh.

If Airtable returns HTTP 401 before the stored expiry time, `REFRESH_TOKEN_THEN_RETRY` lets the CDK refresh the OAuth token and retry the request. Concurrent requests that used the old token can reuse the rotated token instead of refreshing again. If the request that refreshed the token receives another 401, or if the token endpoint returns `invalid_grant`, the CDK reports a configuration error. `AirtableErrorHandler` keeps personal access token (PAT) 401s terminal because the CDK's refresh action would retry them without changing the token.

**Why this matters:** During long syncs or extended local testing sessions, expect a token refresh (and refresh-token rotation) roughly every hour. This makes the persistence concern in section 1 more likely to surface than for connectors whose access tokens live for days.

## 3. Incremental Sync via filterByFormula

Dynamic table streams use the synthetic `_airtable_extracted_at` cursor, stamped with the end time of the sync window because Airtable records do not include a last-modified timestamp. Incremental requests compare `LAST_MODIFIED_TIME()` with the cursor, falling back to `CREATED_TIME()` when Airtable leaves last-modified blank for never-edited records. The filter is omitted for full refreshes and the first incremental sync. This approach does not capture changes only to computed fields (formula, rollup, lookup, or count) or deleted records.

## 4. Static `base_collaborators` Stream

`base_collaborators` is the only static stream; every other stream is generated per table by `dynamic_streams`. It reads `GET meta/bases/{baseId}?include[]=collaborators` for each base from the `bases` parent and emits `individualCollaborators.baseCollaborators`, with `base_id` and `base_name` added from the partition so the primary key `[base_id, userId]` is unique across bases. Airtable leaves the collaborator keys out unless `include[]=collaborators` is sent, so dropping the parameter makes the stream read zero records without an error. Workspace and group collaborators are not emitted; add them as separate streams, because changing this stream's key or record shape is a breaking change.

## 5. Base and Table Names Are Plain Text

Base and table names are free text returned by the Airtable API, and the `dynamic_streams` resolver builds each table stream from them. The CDK renders some strings of a stream definition again at runtime (the `value` of an added field, the stream name, the request path), and it reads a rendered mapping value as a Python literal when it can. The manifest keeps names as plain text in three ways:

- The table name reaches `_airtable_table_name` through `$parameters.table_name`. The transformation's `value` is a fixed expression that reads the parameter; the name is never the text of `value`. The mapping addresses the first field of the first transformation by index, and `dpath` only updates paths that exist, so keep that field first and keep `$parameters.table_name` declared in the stream template.
- The stream name mapping builds the name in one expression and replaces the `{` that opens `{{`, `{%` or `{#` with `_`. A single `{`, `}`, `%` or `#` is kept. The `.replace(' ', '_').lower().strip()` part must not change, because existing stream names depend on it.
- Every `components_mapping` value is one expression written as `{{ '%r' | format(...) }}` together with `value_type: string`. With both, the resolved value is exactly the input text. Without them, a table named `None`, `2026` or `1.50` resolves to a non-string or a different string.

**Why this matters:** Never write a name from the API into a string that the CDK renders again, and do not use `tojson` in this resolver (the literal step removes its quotes and does not restore its escapes for characters outside the Basic Multilingual Plane). If a later CDK version makes `value_type: string` return the rendered text unchanged, remove the `'%r' | format(...)` wrappers in the same change that bumps the base image; `unit_tests/test_table_stream_names.py` fails if they are left in.
