> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

# source-jira: Unique Behaviors

## 1. Global Silent 400 Error Ignoring

The base error handler for source-jira silently ignores ALL HTTP 400 (Bad Request) responses across every stream except `board_issues`, `issue_changelogs` and `issue_worklogs`. This means any malformed request, invalid JQL query, unsupported field, or missing parameter will produce zero records for that request rather than raising an error.

Many individual streams add additional IGNORE rules for 403 and 404, meaning permission errors and missing resources are also silently skipped.

`board_issues` replaces the base filters: HTTP 400 fails the sync and 5xx responses are retried. It skips only boards that Jira reports as having "no columns with a mapped status" (matched in `errorMessages`, on any status code).

`issue_changelogs` sends one `POST /changelog/bulkfetch` request per 1000 issues and replaces the base error handler: HTTP 400 fails the sync, because one ignored request would drop the changelogs of up to 1000 issues. `maxResults` counts the rows in `items`, so a full page can split one entry between two pages. `IssueChangelogsExtractor` holds each page until it gets the next one, and joins the parts. It fails the sync when it has no held page for a `nextPageToken`.

`issue_worklogs` reads the IDs of updated worklogs from `GET /worklog/updated` (a hidden parent stream, `updated_worklog_ids`) and sends one `POST /worklog/list` request per 1000 IDs. Both requests replace the base error handler: HTTP 400 fails the sync, because one ignored request would drop up to 1000 worklogs. When the config has `projects`, a record filter sends one `POST /issue/bulkfetch` request per page to read the project of each issue; that request also fails on HTTP 400. The filter also fails the sync (transient error) when the response has entries in `issueErrors`, because the cursor would move past the worklogs of those issues. `UpdatedWorklogsPaginationStrategy` fails the sync when a page of `worklog/updated` is not the last page and its `until` is not after its `since` (1000 or more worklogs with one `updatedTime`), because the next request would be the same request again.

**Why this matters:** If a Jira instance changes its configuration (e.g., disabling a feature or changing field availability), affected streams will silently return fewer or zero records instead of alerting the user. Debugging missing data requires checking API responses directly, as the connector intentionally suppresses these errors to handle the wide variation in Jira instance configurations.

## Incremental Stream Considerations

The Jira REST API supports `updatedDate` JQL filtering for issues and related entities. The connector uses Python custom components referenced from the manifest. PR airbytehq/airbyte#76840 (in flight) addresses inert-flag cleanup. The four child streams (`issue_remote_links`, `issue_transitions`, `issue_votes`, `issue_watchers`) lack record-level `updated` fields.

**Connector type:** Python custom components (hybrid manifest + Python)

**Analysis status:** Streams are Python-defined via custom components. PR airbytehq/airbyte#76840 is in flight for inert-flag cleanup. Full stream-by-stream analysis requires Python code review.

### Future incremental stream candidates

- **All streams deferred for Python code review:** This connector defines its streams in Python code rather than declarative manifest YAML. A full stream-by-stream incremental analysis table (per the standard CONTRIBUTING.md schema) should be added by a future agent after reviewing the Python stream definitions, their `cursor_field` properties, and the API endpoints they call.
