# Tensorust Research

Use this source to monitor a public LinkedIn job search or posts from one public Instagram profile with the [Tensorust Public Research API](https://tools.tensorust.com/research-api/openapi.json). Each sync reads a bounded sample. You don't need an account or API key.

## Set up the source

1. In Airbyte, go to **Sources** and select **New source**.
2. Select **Tensorust Research** and name your source.
3. Choose one **Public sample**.
   - **LinkedIn jobs** requires job keywords and a location, each up to 100 characters. For example, enter `software engineer` and `United States`.
   - **Instagram posts** requires a public username such as `instagram`. Omit the `@` sign.
4. Select **Set up source**. When you configure the connection, select one or both streams and schedule syncs at least 15 minutes apart.

Airbyte sends the search fields or username to `tools.tensorust.com` in request URLs. These values can appear in logs and in the returned review links. Only enter public information you have permission to process.

## Streams

| Stream | Primary key | What it contains |
| --- | --- | --- |
| `research_items` | `id` | Public cards with a stable, platform-prefixed ID, URL and publication date when available. Jobs include the employer, location and any displayed salary text. Posts include the profile and any visible like and comment counts. |
| `sample_status` | `id` | One row per snapshot with the observation time, product, item count, coverage limit, warnings and review links. This stream still returns a row when a successful search has no matches. |

Join `research_items.sample_id` to `sample_status.id`. The streams can fetch separately. If the public cache refreshes between reads, IDs may differ. Leave unmatched rows unjoined until a matching snapshot is available. The `observed_at` field records when Tensorust collected the sample. Use `published_at` for the original publication time. An absent count is unknown. A visible count of zero is preserved.

## Sync behavior and limits

- Both streams support full refresh only. Choose **Full Refresh | Overwrite** for a current snapshot or **Full Refresh | Append** to build an observation history. In append mode, deduplicate by `sample_id` and `id` together for items and by `id` for status.
- Each feed returns one page without pagination or historical backfill. A job sample contains at most 10 listings. A missing item can fall outside the sample even if it's still public. Check `cap_reached` and `warnings` before interpreting a change.
- The service caches snapshots and may serve an older sample when a platform is unavailable. Check `observed_at` before treating a sync as a new observation. If the feed returns a rate limit or service error, the sync fails. Wait at least 15 minutes before trying again.
- `review_url` opens the search in a browser. When the sample reaches its limit, `upgrade_url` links to an optional web report ($4.99 for seven days without renewal). The connector never follows these links. A purchase does not affect Airbyte coverage or grant access to restricted content.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| --- | --- | --- | --- |
| 0.1.0 | 2026-12-19 | [94549](https://github.com/airbytehq/airbyte/pull/94549) | New source for Tensorust Research |

</details>
