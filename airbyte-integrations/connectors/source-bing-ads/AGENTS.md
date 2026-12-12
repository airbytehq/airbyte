> NOTE: CLAUDE.md is a symlink to AGENTS.md; update AGENTS.md (not the symlink) when changing these instructions.

# source-bing-ads: Unique Behaviors

## 1. Duplicate Records from Predicate-Based Filtering

When the connector is configured with `account_names` predicates (e.g., filter accounts containing "Airbyte" AND accounts containing "Plumbing"), a single account matching multiple predicates will be returned once per matching predicate. The `DuplicatedRecordsFilter` component deduplicates these by tracking seen record IDs and only emitting each record once.

**Why this matters:** Without this filter, users with multiple account name predicates would see duplicate records in their destination. The deduplication only activates when predicates are configured, so it is invisible during testing without predicates.

## 2. Bulk Report Downloads May Arrive Uncompressed Despite Gzip Content-Type

Bing Ads bulk report streams download files from Azure Blob Storage URLs. These files are expected to be gzip-compressed CSV, but the `BingAdsGzipCsvDecoder` includes fallback logic to handle cases where the file arrives uncompressed despite the expected gzip format. The decoder attempts gzip decompression first and falls back to reading the raw content if decompression fails.

**Why this matters:** If you assume all bulk downloads are properly gzip-compressed, you will encounter intermittent failures. Azure Blob Storage does not always apply compression consistently, so the decoder must handle both compressed and uncompressed responses for the same stream.

## 3. Bulk Delta Downloads Have a 30-Day Limit

The eight bulk entity streams request `EntityData` through [DownloadCampaignsByAccountIds](https://learn.microsoft.com/en-us/advertising/bulk-service/downloadcampaignsbyaccountids?view=bingads-13). `LastSyncTimeInUTC` selects entity changes, and Microsoft rejects timestamps older than 30 days. The connector compares full UTC datetimes and omits this parameter when the slice starts before `now_utc() - P30D + PT5M`, causing a full download. The five-minute margin allows for clock skew and time between rendering and sending the request; comparing dates alone can send a timestamp almost 31 days old. The reporting `lookback_window` does not apply to these streams because rewinding entity deltas adds redundant reads and can trigger this fallback.

The connector currently saves the maximum record `Modified Time`, so inactive accounts can still fall back to full downloads. Microsoft recommends using the account record's `Sync Time` from the previous download; adopting that would require a separate cursor/state change.

**Why this matters:** Applying a report conversion window to bulk entities can turn every sync into a full download. Report streams, including budget summary and custom reports, retain lookback to re-read dated metrics that may change later.

## 4. Campaigns Are Only Returned for Explicitly Requested Campaign Types

The `campaigns` stream calls `GetCampaignsByAccountId`, which only returns campaigns whose type is listed in the `CampaignType` request field (and only `Search` campaigns when the field is omitted). The manifest therefore sends every documented [CampaignType](https://learn.microsoft.com/en-us/advertising/campaign-management-service/campaigntype?view=bingads-13) value. When Microsoft adds a new campaign type, it must be added to this list.

The `ads` stream has the same behavior: `GetAdsByAdGroupId` only returns ads whose type is listed in the required `AdTypes` request field, so the manifest sends every documented [AdType](https://learn.microsoft.com/en-us/advertising/campaign-management-service/adtype?view=bingads-13) value. Keep both lists in sync with Microsoft's value sets.

**Why this matters:** A missing type is silent data loss. Campaigns or ads of that type are never returned, there is no error or warning, and their ad groups and ads are also missing because `ad_groups` and `ads` are child streams of `campaigns`.

## 5. Custom Report Values Are Serialized in Component Mappings and Validated

The "Custom reports" `dynamic_streams` entry builds its stream definitions from `custom_reports` via `components_mapping`. A mapping result meets `ast.literal_eval` before YAML, so every config-derived value in those mappings must be written as an exact string or a list of strings — not pasted raw:

- Use `{{ '%r' | format(x) }}` with `value_type: string` for a value that is the whole mapping, and `| map('string') | list` for the two column lists. `| tojson` alone or `value_type: string` alone is **not** enough here (the literal step unquotes a bare JSON string, and `value_type: string` can still decode a quoted literal). `report_aggregation` is additionally `| trim`-med, and loses one pair of wrapping quotes around an alphanumeric value, because the previous parsing steps stripped surrounding whitespace and those quotes.
- The stream name mapping (`field_path: ["name"]`) is left as pasted text on purpose: the parse it goes through normalizes names (text after `#` dropped, surrounding whitespace and quotes removed), and those normalized names are the stream names existing connections sync, so changing it would rename streams. The stream name is also rendered again at runtime.
- The name is kept safe by `CustomReportsValidationStrategy` (in `components.py`, wired under `spec.config_normalization_rules`), which rejects a report `name` containing `{` or `\`, and any other custom-report string containing `{{`, `{%` or `{#`, before any stream is built.
- The `report_aggregation` enum is declared under `items` in the spec, which JSON Schema ignores for a string, so the spec does **not** enforce it. Do not rely on it being validated.

`unit_tests/test_custom_report_mappings.py` pins these behaviors. The `report_aggregation` representation cases only hold on CDK >= 7.2.2 (the image CDK) and are guarded.

**Why this matters:** Pasting a config value raw lets it change the structure of a stream definition, which the CDK then builds as trusted; serializing keeps it data. The validation closes the report name, which serialization intentionally leaves alone.
