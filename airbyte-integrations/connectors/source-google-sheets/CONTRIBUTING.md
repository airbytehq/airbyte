# Contributing to source-google-sheets

For general guidance on contributing to Airbyte connectors, see the
[Connector Development documentation](https://docs.airbyte.com/connector-development/).

## Unique behaviors (summary)

Full technical detail for each item lives in [AGENTS.md](./AGENTS.md).

1. **Schema Derived from Row 1 with Positional Value Matching** -- Each sheet's schema comes from the header cells in row 1, and every later row is matched to those headers by position. Renaming or reordering a column in the spreadsheet silently shifts which values land in which field.
2. **Batch Row Fetching with Per-Request Timeout Constraint** -- Rows are fetched in batches of `batch_size` rows, and Google limits each request to 180 seconds. Wide sheets may need a smaller batch size, because a batch that times out is not retried in smaller pieces.
3. **Sheet Titles Are Written into Stream Definitions as Exact Text** -- Sheet titles can hold any text, so the connector writes them into each stream as exact strings, and a stream name never contains `{{`, `{%` or `{#`. Custom stream names that contain `{{`, `{%` or `{#` are rejected, and a sheet whose name reads as a number that prints differently, or as quoted text, fails with a configuration error that asks for a rename or a Custom Stream Name.
