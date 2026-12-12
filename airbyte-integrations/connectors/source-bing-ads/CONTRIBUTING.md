# Contributing to source-bing-ads

For general guidance on contributing to Airbyte connectors, see the
[Connector Development documentation](https://docs.airbyte.com/connector-development/).

## Unique behaviors (summary)

Full technical detail for each item lives in [AGENTS.md](./AGENTS.md).

1. **Duplicate Records from Predicate-Based Filtering** — An account can match multiple name filters. The connector removes the resulting duplicate account records.
2. **Bulk Report Downloads May Arrive Uncompressed Despite Gzip Content-Type** — Downloaded files can arrive uncompressed despite their advertised format. The connector handles both compressed and uncompressed content.
3. **Bulk Delta Downloads Have a 30-Day Limit** — Bulk cursors too close to or older than the 30-day limit cause full downloads, with a five-minute buffer to avoid API rejections; the reporting lookback setting does not apply to bulk entities. Inactive accounts can still need full downloads even without lookback.
4. **Campaigns and Ads Are Only Returned for Explicitly Requested Types** — The API only returns campaign and ad types that the request lists. The connector requests every documented `CampaignType` and `AdType`, so add new types to both lists when Microsoft introduces them.
5. **Custom Report Values Are Serialized and Validated** — Every config-derived value in the custom-report `components_mapping` must be written as an exact string (`'%r' | format(...)` with `value_type: string`) or a list of strings (`| map('string') | list`), because a mapping result meets `ast.literal_eval` before YAML, so `| tojson` or `value_type: string` alone is not enough. The report name mapping is left unserialized on purpose, to preserve existing stream names, and is guarded by `CustomReportsValidationStrategy`, which rejects template syntax (and `{`/`\` in the name) before any stream is built. The `report_aggregation` enum is not enforced by the spec. See AGENTS.md for the full rules.
