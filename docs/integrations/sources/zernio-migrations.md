# Zernio Migration Guide

## Upgrading to 1.0.0

Version 1.0.0 moves every stream from the Zernio API v1 (`https://zernio.com/api/v1`) to the Zernio API v2 (`https://api.zernio.com/v2`). Zernio calls v1 legacy: it is supported until March 7, 2027, and new features ship in v2 only. The same API key works for both.

The stream names stay the same, but every stream's records change shape and most primary keys change. Refresh the source schema and clear every stream after upgrading.

Your destination may drop columns that the new schema no longer declares, and the data in them with it. If you need the rows synced by 0.1.0, copy those tables before you upgrade.

### What changed

- `_id` became `id` in every stream.
- **post_analytics**: one row per post, keyed by `account_id, post_id`. `post_id` is v1's `_id` (`externalPostId`), or the `postId` of a post made through Zernio. Metrics moved from `analytics` to `metrics`, and the post itself is under `post`.
- **post_timeline**: the metrics are under `metrics`. The stream is now incremental on `date`: use **Incremental | Append + Deduped**.
- **external_posts**: read from `GET /accounts/{id}/external-posts`, keyed by `account_id, id`.
- **account_health**: keyed by `id` instead of `accountId`.
- **follower_stats** and **daily_metrics**: read from `GET /metrics/accounts`, with values under `metrics`.
- **facebook_page_insights**, **instagram_account_insights**, **instagram_follower_history**, **tiktok_account_insights** and **youtube_channel_insights**: one row per account and day, keyed by `account_id, date`, with `metrics` holding `{name: value}`. In 0.1.0 these had one row per account with `{name: {total, values: [{date, value}]}}`.
- **audience_demographics**: one row per segment, keyed by `account_id, breakdown, dimension`, instead of one row per account.
- **comments**: `id` is `{accountId}:{platformPostId}:{platformCommentId}`. v1's comment id is now `platformCommentId`.
- **logs**: rows have an `id`, which is the primary key. The cursor field is `createdAt` instead of `created_at`. The log types are `publishing`, `connections`, `workflow_event` and `automation`; v2 has no `token_refresh` or `comment_automation` types.
- **users**: read from `GET /team/members`. **usage**: read from `GET /usage`. **account_groups**: read from `GET /accounts/groups`.

### New streams

- **facebook_post_reactions**: each Facebook post's reactions by type.
- **instagram_online_followers**: Instagram online followers per day and hour.

### Steps

1. Copy any destination tables whose history you want to keep.
2. Upgrade the connector to 1.0.0.
3. In each connection, refresh the source schema, review the new primary keys and set **post_timeline** to **Incremental | Append + Deduped**.
4. Clear every stream and sync.
