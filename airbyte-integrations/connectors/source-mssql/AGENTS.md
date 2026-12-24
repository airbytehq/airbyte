> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

# source-mssql: Unique Connector Behaviors

## 1. "Exclude Today's Data" uses UTC day cutoffs

For supported temporal cursor types, the "Exclude Today's Data" option calculates the start of the current UTC day and uses a strict `< cutoff` predicate for both cursor-bound discovery and record reads.

**Why this matters:** This is a day-level exclusion rather than a moving timestamp window. Changing the timezone or predicate can include current-day rows or omit rows from earlier days.

## 2. Cursor-incremental partitions omit the upper bound for datetime2(7)

Resumable cursor-incremental partitions use a lower bound without a `MAX(cursor)` upper-bound ceiling. MSSQL `datetime2(7)` values have seven fractional digits, while cursor values can be truncated to six; a ceiling at the truncated maximum could exclude rows whose seventh digit is greater.

**Why this matters:** Reintroducing an upper bound can silently skip rows at a partition boundary. Preserve the open-ended partition behavior unless cursor precision and the query comparison are changed together.

## 3. Null legacy cursor state resets to a cold start

When migrated stream state has a cursor field but a null cursor value, the partition factory resets that stream and starts it cold rather than binding SQL `NULL` as the cursor position.

**Why this matters:** A null legacy value is not a valid resume point. Treating it as one can generate incorrect predicates or make the stream appear resumable when it is not.

## 4. CDC starts at current max LSN and validates capture instances

A cold CDC start reads `sys.fn_cdc_get_max_lsn()` as its starting point. For warm state, the connector validates the saved LSN against the selected streams' accessible capture instances; missing CDC access is a configuration error, not an invalid-history condition eligible for state reset.

**Why this matters:** The cold-start position and capture-instance checks define whether CDC can safely resume. Do not conflate missing permissions or capture instances with an expired LSN and automatically reset state.

## 5. Change Tracking has per-stream state and reads changes from the table as it is now

The `CHANGE_TRACKING` method has no global feed. Each tracked table has a state of its own with `state_type: change_tracking` and the change version to continue from. `CHANGETABLE` returns the keys of changed rows, and the connector joins them to the table: a row that is there is an upsert, a row that isn't is a delete, whatever `SYS_CHANGE_OPERATION` says. The rules that keep this from losing changes:

- The version is saved before the first row of a snapshot is sent.
- The change version is read alone, and nothing that depends on it is read for 100 ms. With `READ_COMMITTED_SNAPSHOT`, SQL Server can return a version up to 150 microseconds before the rows of its transaction can be read.
- The changes have no upper bound. The emitted cursor is capped at the version which the sync saves.
- An expired version raises no error in SQL Server, so the connector compares versions before and after each read.

**Why this matters:** Each of these prevents a silent loss which tests with a quiet database don't show. Don't use snapshot isolation or `SYS_CHANGE_OPERATION` as a replacement for them.

## Reproducing bugs and testing

See [CONTRIBUTING.md](CONTRIBUTING.md#reproducing-bugs-locally) for the merged local harness, troubleshooting, and comparison-mode guidance. The harness skills are
[source-mssql-e2e-tests](.agents/skills/source-mssql-e2e-tests/SKILL.md) and
[source-mssql-e2e-cdc-tests](.agents/skills/source-mssql-e2e-cdc-tests/SKILL.md).
