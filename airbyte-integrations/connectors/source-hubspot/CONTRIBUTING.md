# Contributing to source-hubspot

For general guidance on contributing to Airbyte connectors, see the
[Connector Development documentation](https://docs.airbyte.com/connector-development/).

## Unique behaviors (summary)

Full technical detail for each item lives in [AGENTS.md](./AGENTS.md).

1. **HubspotAssociationsExtractor: Hidden API Calls Inside Record Extraction** -- CRM search streams make extra batch requests to fetch the associations of every page of results. Each association type added to a stream adds one request per page to every sync.
2. **EngagementsHttpRequester: Dual-Endpoint Selection at Runtime** -- The `engagements` stream picks one of two HubSpot endpoints at the start of each sync, depending on how recent the start date is and how many records there are. The choice holds for the whole sync, so the stream must keep a single time slice.
3. **HubspotCRMSearchPaginationStrategy: 10,000-Result Limit Workaround** -- CRM search streams page by record ID instead of by offset. This keeps every query under HubSpot's 10,000-result limit and avoids skipping records that change during a sync.
4. **StateDelegatingStream for Contacts, Deals, and Custom Objects** -- Contacts, deals and custom objects read from a list endpoint without state and from CRM Search with state, through two separate stream implementations, so a fix to one path does not reach the other. An opt-in setting prefixes custom objects that share a name with a built-in stream.
5. **Property Chunking with Character-Based Limits** -- List endpoints split long property lists into chunks of at most 8,000 characters per request, so one page of records can take many requests on accounts with many custom properties.
6. **Per-Record API Enrichment (Campaigns, Marketing Emails and Flows)** -- `campaigns`, `marketing_emails` and `flows` make one extra request per record to fetch details, which makes them the most expensive streams on large accounts.
7. **Mixed Datetime Formats Across Streams** -- Older HubSpot endpoints return millisecond timestamps and newer ones return ISO 8601 strings in several precisions, and older connector versions saved state in other formats. A stream configured with the wrong format silently skips or re-reads records.
8. **Authentication: 401 Retry** -- The connector retries 401 responses so that OAuth access tokens that expire during long syncs are refreshed, and it treats HubSpot's non-standard 530 response as a credentials error.
9. **API Rate Budget: Differentiated Rate Limits** -- CRM Search requests have a stricter rate limit than other endpoints, and the connector tracks the two separately. On a 429 response it waits for the `Retry-After` header, then falls back to exponential backoff.
10. **Dynamic Stream Mappings: Config and API Values Stay Text** -- Custom object names, property names and association stream settings are written into stream definitions as plain text, and a custom object whose name contains `{{`, `{%` or `{#` gets `_` in place of the opening `{` in its stream name. Association object identifiers that contain `{`, `\` or `#`, and association stream names that could resolve to a template, are rejected with a configuration error.
11. **CRM Search Windows: Progress Is Saved Only Per Window** -- CRM Search streams read in date windows (30 days by default) and save state only when a whole window is finished, so a sync that fails inside a large window loses that window's progress. The optional `crm_search_window_days` setting makes windows smaller (down to 1 day) at the cost of more search requests. Custom object streams (one window per sync) and association streams (fixed 30-day windows) don't use it.

## Incremental Stream Considerations

The HubSpot API supports incremental data access via the CRM Search API with `lastmodifieddate` filtering and dedicated incremental endpoints. The connector uses Python custom components referenced from the manifest. The connector already supports incremental sync for most high-volume CRM streams (contacts, companies, deals, tickets, etc.).

**Connector type:** Python custom components (hybrid manifest + Python)

**Analysis status:** Streams are Python-defined via custom components. The connector is mature with extensive incremental support already in place.

### Future incremental stream candidates

- **All streams deferred for Python code review:** This connector defines its streams in Python code rather than declarative manifest YAML. A full stream-by-stream incremental analysis table (per the standard CONTRIBUTING.md schema) should be added by a future agent after reviewing the Python stream definitions, their `cursor_field` properties, and the API endpoints they call.
