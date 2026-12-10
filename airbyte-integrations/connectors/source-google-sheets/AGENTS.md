> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

# source-google-sheets: Unique Behaviors

## 1. Schema Derived from Row 1 with Positional Value Matching

Google Sheets has no formal schema. The connector derives each stream's schema by reading row 1 of each sheet as column headers. All subsequent rows are matched to these headers by cell position, not by any key in the data. If row 1 has headers `["Name", "Age", "City"]`, then the third cell in every data row is assumed to be "City" regardless of its actual content.

Duplicate headers are automatically deduplicated by appending the column letter (e.g., two columns named "Name" become "Name_A1" and "Name_C1"). Empty header cells terminate header parsing by default, but when `read_empty_header_columns` is enabled, empty headers get generated names like "column_C".

**Why this matters:** The schema is entirely user-controlled via spreadsheet headers and can change between syncs if someone edits row 1. A renamed or reordered column silently shifts which data maps to which field, potentially corrupting downstream data without any error being raised. The positional matching also means that a row with fewer cells than headers will simply have missing fields rather than misaligned data.

## 2. Batch Row Fetching with Per-Request Timeout Constraint

Large sheets are fetched in configurable row batches (default 1,000,000 rows per batch) via `RangePartitionRouter`. Each batch is a separate Google Sheets API request. Google enforces a 180-second per-request timeout, so wide sheets (many columns) with large batch sizes may hit this limit before all rows in the batch are returned.

**Why this matters:** A sheet with many columns may need a smaller `batch_size` to avoid 180-second timeouts, even if the total row count is modest. The default of 1M rows assumes relatively narrow sheets, and there is no automatic fallback if a batch times out.

## 3. Sheet Titles Are Written into Stream Definitions as Exact Text

Each sheet becomes a stream through an `HttpComponentsResolver` that writes values from the sheet's metadata into the stream template. Sheet titles are free text from the Google Sheets API. The CDK reads a rendered mapping value as a Python literal when it can (`2024` becomes an integer and `"Q1"` loses its quotes), and it copies each resolved `$parameters` entry onto its component as a field. So the three `sheet_id` mappings write the title as `{{ '%r' | format(components_values['properties']['title']) }}` with `value_type: string`, which reads back as exactly the title. `value_type: string` alone is not exact, and `tojson` does not help in this resolver, because the literal step strips its quotes. `row_count` and `batch_size` land on the custom `RangePartitionRouter` next to `sheet_id`, and `| int` forces them to integers.

The CDK evaluates a stream's name again as a template while it reads records. The stream name mapping therefore replaces the `{` that opens `{{`, `{%` or `{#` in a title with `_`, so a sheet named `{{` becomes the stream `{_`. Two titles that differ only by that replacement resolve to the same stream name, which the CDK refuses. The custom-name part of the mapping is left as typed on purpose: making it exact would rename existing streams, because a custom name wrapped in quotes resolves without them. Instead, `ValidateStreamNameOverrides` rejects a Custom Stream Name that contains `{{`, `{%` or `{#` before any stream is built. It checks the name as typed and the name after the literal step, so an escape sequence inside quotes can't produce an opener, and it checks every override, including one whose `source_stream_name` matches no sheet. A single `{` or a backslash is plain text to the template engine and stays allowed. Row 1 (`properties_to_match`) passes through one expression as a mapping, so header cells stay inside quoted strings.

The CDK also reads a stream's name as a Python literal for every record, so a sheet whose name doesn't print back the same (`1.50`, `2024.10`, `01.2024`, `2024_01`, `"Q1"`) would label its records with another stream's name. Such a sheet stays in the catalog, but `RangePartitionRouter` fails that stream with a config error before any request, which keeps its rows out of other streams and lets the rest of the sync finish. The router gets the stream name through `$parameters.stream_name`, which is written from the same `sheet_stream_name` definition as the name mapping. The real fix for this is in the CDK.

**Why this matters:** Never write a sheet title or a config value into a string the CDK renders again, such as a request path, never use `tojson` in this resolver, and keep `use_parent_parameters: false` and the template's placeholder `$parameters`, which carry the resolved values to their components. If a CDK release makes `value_type: string` return the rendered text without the literal step, remove the `'%r' | format(...)` wrappers in the same change that bumps the base image. `unit_tests/integration/test_sheet_names.py` fails loudly if they are left in, because stream names and ranges gain quotes.
