# SearchApi

[SearchApi](https://www.searchapi.io) is a real-time API for search engine results. This connector reads Google web results and Google News results for a list of queries you choose, through SearchApi's [Google Search API](https://www.searchapi.io/docs/google), so you can keep a history of what Google shows for your keywords: positions, titles, links, snippets and dates.

## Prerequisites

- A SearchApi account and its API key, from the SearchApi dashboard. Each query page the connector reads is one SearchApi request against your plan's credits.
- The queries you want to track.

## Setup guide

1. In Airbyte, create a new source and select **SearchApi**.
2. Enter your **API Key**.
3. Add one or more **Queries**.
4. Optionally set the **Pages per query**, **Country**, **Language**, **Location** and **Time period**.
5. Select **Set up source**. The connection check reads your account usage, so it fails if the key is wrong and it does not spend a search.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | Your SearchApi API key, sent as a Bearer token. | |
| `queries` | `array` | The search queries to read. Each query is one request per page, for each selected stream. | |
| `pages` | `integer` | How many result pages to read per query, 1 to 10. Google returns up to 10 results per page. | `1` |
| `gl` | `string` | Two-letter country code for Google's results, such as `us`, `br` or `de`. | `us` |
| `hl` | `string` | Google interface language, such as `en`, `pt-br` or `de`. SearchApi refuses a code it does not know (for example `en-GB` must be `en`), so keep to the list in [its documentation](https://www.searchapi.io/docs/google). | `en` |
| `location` | `string` | Optional. The place to search from, as Google names it, such as `Austin, Texas, United States`. | |
| `time_period` | `string` | Optional. One of `last_hour`, `last_day`, `last_week`, `last_month`, `last_year`. | |

## Streams

| Stream Name | Endpoint | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|----------|-------------|------------|--------------------|----------------------|
| account | `GET /api/v1/me` | | No pagination | ✅ | ❌ |
| organic_results | `GET /api/v1/search?engine=google` | query, page, position | One request per query and page | ✅ | ❌ |
| news_results | `GET /api/v1/search?engine=google_news` | query, page, position | One request per query and page | ✅ | ❌ |

Records of the two search streams are the `organic_results` rows as SearchApi returns them, plus `query` and `page`. `position` is the position on that page, starting at 1 on every page.

### Stream notes

- **account** is one row with your plan's usage (`account.remaining_credits`, `account.monthly_allowance`, `api_usage.searches_this_hour` and so on). It is also what the connection check reads.
- **organic_results** rows have `title`, `link`, `domain`, `displayed_link`, `source`, `snippet`, `snippet_highlighted_words` and, when Google shows one, `date`, plus `sitelinks` or `rich_snippet` for some results.
- **news_results** rows have `title`, `link`, `source`, `date` as Google shows it, `iso_date`, `snippet` and `link_token`.
- Some result links, often among the first, come as `https://www.google.com/goto?url=...` redirects rather than the page's address. The connector keeps the link as Google gave it; use `domain` (web results) or `source` (news results) to know which site a row is from. Opening such a link can land on a Google page rather than the publisher's.
- Google's rows carry `favicon` and `thumbnail` as inline base64 images. The connector removes both fields, so records stay small.
- Every stream is a snapshot of what Google returned at sync time. To keep history, for example a query's positions over time, sync with **Full Refresh | Append**.

### Error handling

- 401 and 403 fail the sync as a configuration error (the key was refused).
- 400 fails the sync as a configuration error with SearchApi's own message, for example an unsupported `gl` or `hl` value.
- 429 is retried, honouring `Retry-After`, and 5xx with exponential backoff, up to 5 times.
- A search that SearchApi could not complete comes back as HTTP 200 with an `error` field. That fails the sync, so a failed search never looks like an empty result. The one exception is Google having no results for a query (`Google didn't return any results.`), which is an empty stream.

## Limitations

- There is no incremental sync. Every sync reads every query and page again.
- A page beyond Google's last page for a query returns no rows but still counts as a request.
- SearchApi validates `gl`, `hl`, `location` and `time_period` and refuses values it does not know, so a wrong setting fails the sync rather than being ignored.
- SearchApi's hourly rate limit applies to your account. The connector makes at most 2 requests at a time.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.1.0 | 2026-12-26 | [94645](https://github.com/airbytehq/airbyte/pull/94645) | New Source: SearchApi |

</details>
