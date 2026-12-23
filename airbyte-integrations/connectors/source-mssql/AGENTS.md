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

## 5. Idle CDC syncs advance the saved LSN to the server's max LSN

Debezium only moves `commit_lsn` to real transactions (`cdc.lsn_time_mapping` rows with `tran_id <> 0x00`). When the captured tables have no changes, SQL Server still adds no-change rows (`tran_id = 0x00`) about every 5 minutes, and the CDC cleanup job moves each capture instance's `start_lsn` onto them. A saved LSN that never moves eventually falls below `start_lsn`. Debezium's heartbeat doesn't prevent this: it saves the current offset on quiet syncs, but that offset only reaches the last real CDC transaction in the database, so it stays put when nothing CDC-enabled in the database changes. On an idle sync, `serializeState` therefore advances the offset to the sync's upper bound (`sys.fn_cdc_get_max_lsn()` at the start of the read), but only when the LSN did not move, `change_lsn` is null (the saved transaction was fully read), and the server confirms it is safe: `cdc.lsn_time_mapping` has no real transaction in `(commit_lsn, upper bound]`, and then no configured capture instance's `start_lsn` changed (or disappeared) since the saved offset was validated. That last check catches cleanup deleting an unread transaction mid-sync, including cleanup that has only moved some capture instances. It compares against validation rather than requiring every instance to cover `commit_lsn`, because a capture instance created after `commit_lsn` (a table added later) never covers it. The check queries time out after 60 seconds; a timeout or error only skips the advance for that sync.

Every saved offset with a null `change_lsn` also gets `snapshot_completed: true` (an explicit `false`, a snapshot in progress, is kept). A null `change_lsn` means the transaction at `commit_lsn` was fully read, or is covered by the snapshot for a cold-start offset. Debezium drops the flag when it writes a heartbeat offset.

**Why this matters:** Without `snapshot_completed`, Debezium starts the next read *at* the saved LSN. That re-reads the saved transaction, and from a no-change LSN, which is past Debezium's own read target, `fn_cdc_get_all_changes` fails ("insufficient number of arguments") when `max_iteration_transactions` is 0. Removing any of the guards can skip changes. Debezium's `when_needed` snapshot check requires the saved LSN to be strictly above the oldest `start_lsn`, while the connector's own validation accepts equality.

## Reproducing bugs and testing

See [CONTRIBUTING.md](CONTRIBUTING.md#reproducing-bugs-locally) for the merged local harness, troubleshooting, and comparison-mode guidance. The harness skills are
[source-mssql-e2e-tests](.agents/skills/source-mssql-e2e-tests/SKILL.md) and
[source-mssql-e2e-cdc-tests](.agents/skills/source-mssql-e2e-cdc-tests/SKILL.md).
