# Zernio

[Zernio](https://zernio.com) is a social media API for publishing to and reading from Facebook, Instagram, TikTok, YouTube, LinkedIn, Pinterest, Threads, Bluesky and other networks, with analytics, an inbox and creator campaigns. This connector syncs a Zernio team's profiles and connected social accounts, the posts on those accounts with post- and account-level analytics, audience demographics, comments, logs and creator campaigns.

## Prerequisites

- A Zernio account with API access.
- An **API key** from the Zernio dashboard (**API Keys** page). One key reads every profile and connected account on the team, so no per-profile keys are needed.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | Zernio API key, sent as a Bearer token. | |
| `start_date` | `string` | Earliest date (`YYYY-MM-DD`) for post analytics, post timelines, follower stats and daily metrics. Zernio only holds what it has synced since each account was connected, so an earlier date costs a few empty requests. | 2025-01-01 |

## Streams

The connector reads the Zernio API v2 (`https://api.zernio.com/v2`). Every list pages with `cursor` and `limit=100` until `pagination.hasMore` is false.

| Stream Name | Endpoint | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|----------|-------------|------------|--------------------|----------------------|
| profiles | `GET /profiles` | id | Cursor | ✅ | ❌ |
| accounts | `GET /accounts` | id | Cursor | ✅ | ❌ |
| account_health | `GET /accounts/{id}/health` per account | id | No pagination | ✅ | ❌ |
| account_groups | `GET /accounts/groups` | id | Cursor | ✅ | ❌ |
| users | `GET /team/members` | id | Cursor | ✅ | ❌ |
| usage | `GET /usage` | | No pagination | ✅ | ❌ |
| posts | `GET /posts` | id | Cursor | ✅ | ❌ |
| external_posts | `GET /accounts/{id}/external-posts` per account | account_id, id | Cursor | ✅ | ❌ |
| post_analytics | `GET /metrics/posts` per account and calendar year | account_id, post_id | Cursor | ✅ | ❌ |
| post_timeline | `GET /metrics/posts?granularity=day` per `post_analytics` post | post_id, platform, date | Cursor | ✅ | ✅ |
| facebook_post_reactions | `GET /accounts/{id}/posts/{platformPostId}/reactions` per Facebook post | account_id, post_id | No pagination | ✅ | ❌ |
| follower_stats | `GET /metrics/accounts?metrics=followers` per account | account_id, date | Cursor | ✅ | ❌ |
| daily_metrics | `GET /metrics/accounts` per account and attribution | account_id, attribution, date | Cursor | ✅ | ❌ |
| facebook_page_insights | `GET /metrics/insights` per Facebook account | account_id, date | Cursor | ✅ | ❌ |
| instagram_account_insights | `GET /metrics/insights` per Instagram account | account_id, date | Cursor | ✅ | ❌ |
| instagram_follower_history | `GET /metrics/insights` per Instagram account | account_id, date | Cursor | ✅ | ❌ |
| instagram_daily_totals | `GET /metrics/insights?granularity=total` per Instagram account and day | account_id, day | No pagination | ✅ | ❌ |
| instagram_online_followers | `GET /metrics/insights?groupBy=hour` per Instagram account | account_id, date, dimension | Cursor | ✅ | ❌ |
| tiktok_account_insights | `GET /metrics/insights` per TikTok account | account_id, date | Cursor | ✅ | ❌ |
| youtube_channel_insights | `GET /metrics/insights` per YouTube account | account_id, date | Cursor | ✅ | ❌ |
| audience_demographics | `GET /metrics/insights?groupBy=demographic` per account | account_id, breakdown, dimension | Cursor | ✅ | ❌ |
| commented_posts | `GET /comments/posts` per account | accountId, id | Cursor | ✅ | ❌ |
| comments | `GET /comments` per post with comments | account_id, post_id, id | Cursor | ✅ | ❌ |
| logs | `GET /logs` | id | Cursor | ✅ | ✅ |
| creator_campaigns | `GET /creator-campaigns` | id | Cursor | ✅ | ❌ |
| creator_campaign_participants | `GET /creator-campaigns/{id}/participants` | id | Cursor | ✅ | ❌ |
| creator_campaign_submissions | `GET /creator-campaigns/{id}/submissions` | id | Cursor | ✅ | ❌ |

Account-scoped streams carry `account_id`, so rows join to `accounts`.

### Stream notes

- **accounts** includes over-limit profiles and the accounts creators connected to the team's creator campaigns. Every account-scoped stream is read per account.
- **posts** covers posts created through Zernio. **external_posts** covers every post Zernio synced from each connected account, including ones published natively. **post_analytics** has lifetime metrics for both under `metrics`, with the post under `post`; `post_id` is the post's `externalPostId`, or its `postId` for a post made through Zernio.
- **post_analytics** is read one calendar year at a time, and **post_timeline** in 365-day slices, because the API accepts at most 366 days per request.
- **post_timeline** is incremental on `date`. The first sync reads each post from `start_date`; later syncs re-read from the last day synced minus 7, because recent figures are still settling. Use **Incremental | Append + Deduped**.
- **facebook_post_reactions** splits each Facebook post's `likes` (the total of all reactions) by reaction type in `byType`. It is one request per Facebook post.
- **follower_stats** and **daily_metrics** read the last 365 days (92 days for `received` attribution, the API's limit). **daily_metrics** reads two attributions: `publish` puts each post's lifetime metrics on its publish day, and `received` puts engagement on the day it arrived.
- The insight streams read the last 89 days as one record per account and day, with `metrics` holding `{name: value}`. Instagram serves only `reach` and follower counts as a daily series, so **instagram_daily_totals** reads the other account metrics (views, accounts engaged, interactions, profile views and more) as single-day totals for 2, 3 and 4 days ago, allowing for Meta's reporting delay. **instagram_online_followers** has one row per day and hour (`dimension` `"0"` to `"23"`) for the last 30 days.
- The insight streams, **instagram_daily_totals**, **instagram_online_followers** and **audience_demographics** are snapshots: sync them as **Full Refresh | Append** to keep history past the API's window, and take the latest `_airbyte_extracted_at` per primary key.
- **audience_demographics** has one row per segment (`breakdown`, `dimension`): Facebook (country and city), Instagram and TikTok (age, gender, country and city) and YouTube (viewer age, gender and country). Accounts with too few followers (100) are skipped.
- **comments** has one row per top-level comment, with replies nested in `replies`, for every post whose `commentCount` is above zero. `id` is `{accountId}:{platformPostId}:{platformCommentId}`.
- **logs** covers the `publishing`, `connections`, `workflow_event` and `automation` log types. Zernio keeps 90 days of logs; incremental sync on `createdAt` keeps history beyond that.

### Error handling

- A bad, revoked or expired API key fails the sync as a configuration error.
- Billing and plan refusals fail the sync as a configuration error with Zernio's message: any HTTP 402, and 403 `insufficient_permissions` (the key's scope or the member's role) or `feature_not_available` (the plan lacks the feature). A team without analytics access fails the analytics streams (post_analytics, post_timeline, facebook_post_reactions, follower_stats, daily_metrics, the insight streams, instagram_daily_totals, instagram_online_followers and audience_demographics) this way. Deselect those streams if your plan doesn't include analytics.
- 429 and 5xx are retried, honouring `Retry-After`, then with exponential backoff. A `Retry-After` of 10 minutes or more fails the stream instead of waiting.
- YouTube analytics run on Zernio's own daily Google quota. When it's used up, the API returns 503 `temporarily_unavailable` with `Retry-After` until midnight Pacific time. Those requests are skipped instead of retried, so **youtube_channel_insights** and YouTube demographics can be empty for a sync; the next sync fills in the 89-day window.
- Per-account and per-post 400, 401, 403, 404, 409, 412, 422 and 424 responses are skipped: a network that doesn't serve the endpoint, a social account missing a scope, too few followers for demographics, an expired social token or a deleted post. Team-wide lists still fail on any 4xx.

## Limitations

- Zernio only returns data it has synced since each account was connected.
- Account insights are read for Facebook, Instagram, TikTok and YouTube. Posts, analytics and comments from other networks are included in the generic streams.
- Not included: direct messages, ads, API request logs, and derived aggregates such as best posting times, which can be computed from the synced data.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 1.0.0 | 2026-12-10 | [94355](https://github.com/airbytehq/airbyte/pull/94355) | Move to Zernio API v2; add facebook_post_reactions and instagram_online_followers; make post_timeline incremental |
| 0.1.0 | 2026-12-08 | [93007](https://github.com/airbytehq/airbyte/pull/93007) | New Source: Zernio |

</details>
