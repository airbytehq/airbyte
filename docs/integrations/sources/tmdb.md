# TMDb

This page contains the setup guide and reference information for the [Tmdb](https://developers.themoviedb.org/3/getting-started/introduction.) source connector.

## Prerequisites

Api key and movie ID is mandate for this connector to work, It could be generated using a free account at TMDb. Visit: https://www.themoviedb.org/settings/api
Just pass the generated API key and Movie ID for establishing the connection.

## Setup guide

### Step 1: Set up TMDb connection

- Generate an API key (Example: 12345)
- Give a Movie ID, Query, Language (Target Movie, Query for search, Language filter)

## Step 2: Set up the TMDb connector in Airbyte

### For Airbyte Cloud:

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. In the left navigation bar, click **Sources**. In the top-right corner, click **+new source**.
3. On the Set up the source page, enter the name for the Google-webfonts connector and select **TMDb** from the Source type dropdown.
4. Enter your `api_key`.
5. Enter params `movie_id, query, language` (if needed).
6. Click **Set up source**.

### For Airbyte OSS:

1. Navigate to the Airbyte Open Source dashboard.
2. Set the name for your source.
3. Enter your `api_key`.
4. Enter params `movie_id, query, language` (if needed).
5. Click **Set up source**.

## Supported sync modes

The Google-webfonts source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

| Feature                       | Supported? |
| :---------------------------- | :--------- |
| Full Refresh Sync             | Yes        |
| Incremental Sync              | No         |
| Replicate Incremental Deletes | No         |
| SSL connection                | Yes        |
| Namespaces                    | No         |

## Supported Streams

- Certification_movie
- Certification_tv
- Changes_movie
- Changes_tv
- Changes_person
- Movies_alternative_titles
- Movies_changes
- Movies_credits
- Movies_details
- Movies_external_ids
- Movies_images
- Movies_keywords
- Movies_latest
- Movies_lists
- Movies_now_playing
- Movies_popular
- Movies_recommentations
- Movies_releases_dates
- Movies_reviews
- Movies_similar_movies
- Movies_top_rated
- Movies_translations
- Movies_upcoming
- Movies_videos
- Movies_watch_providers
- Trending
- Search_collections
- Search_companies
- Search_keywords
- Search_movies
- Search_multi
- Search_people
- Search_tv_shows

## API method example

GET https://api.themoviedb.org/3/movie/{movie_id}/alternative_titles?api_key={api_key}

## Performance considerations

TMDb's [API reference](https://developers.themoviedb.org/3/getting-started/introduction) has v3 at present and v4 is at development. The connector as default uses v3.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject        |
| :------ | :--------- | :------------------------------------------------------- | :------------- |
| 1.1.66 | 2026-11-17 | [93405](https://github.com/airbytehq/airbyte/pull/93405) | Update dependencies |
| 1.1.65 | 2026-11-10 | [91753](https://github.com/airbytehq/airbyte/pull/91753) | Update dependencies |
| 1.1.64 | 2026-11-03 | [90754](https://github.com/airbytehq/airbyte/pull/90754) | Update dependencies |
| 1.1.63 | 2026-10-20 | [89431](https://github.com/airbytehq/airbyte/pull/89431) | Update dependencies |
| 1.1.62 | 2026-10-13 | [88824](https://github.com/airbytehq/airbyte/pull/88824) | Update dependencies |
| 1.1.61 | 2026-10-07 | [88180](https://github.com/airbytehq/airbyte/pull/88180) | Fix `trending` stream failing with 401 by sending `api_key` like every other stream |
| 1.1.60 | 2026-10-06 | [88079](https://github.com/airbytehq/airbyte/pull/88079) | Update dependencies |
| 1.1.59 | 2026-09-29 | [87397](https://github.com/airbytehq/airbyte/pull/87397) | Update dependencies |
| 1.1.58 | 2026-09-22 | [86255](https://github.com/airbytehq/airbyte/pull/86255) | Update dependencies |
| 1.1.57 | 2026-09-08 | [85674](https://github.com/airbytehq/airbyte/pull/85674) | Update dependencies |
| 1.1.56 | 2026-08-18 | [84773](https://github.com/airbytehq/airbyte/pull/84773) | Update dependencies |
| 1.1.55 | 2026-08-11 | [84165](https://github.com/airbytehq/airbyte/pull/84165) | Update dependencies |
| 1.1.54 | 2026-08-04 | [83664](https://github.com/airbytehq/airbyte/pull/83664) | Update dependencies |
| 1.1.53 | 2026-07-28 | [83125](https://github.com/airbytehq/airbyte/pull/83125) | Update dependencies |
| 1.1.52 | 2026-07-21 | [82637](https://github.com/airbytehq/airbyte/pull/82637) | Update dependencies |
| 1.1.51 | 2026-07-14 | [82041](https://github.com/airbytehq/airbyte/pull/82041) | Update dependencies |
| 1.1.50 | 2026-06-30 | [81289](https://github.com/airbytehq/airbyte/pull/81289) | Update dependencies |
| 1.1.49 | 2026-06-23 | [80690](https://github.com/airbytehq/airbyte/pull/80690) | Update dependencies |
| 1.1.48 | 2026-06-16 | [80097](https://github.com/airbytehq/airbyte/pull/80097) | Update dependencies |
| 1.1.47 | 2026-06-09 | [79550](https://github.com/airbytehq/airbyte/pull/79550) | Update dependencies |
| 1.1.46 | 2026-06-02 | [79048](https://github.com/airbytehq/airbyte/pull/79048) | Update dependencies |
| 1.1.45 | 2026-04-28 | [77431](https://github.com/airbytehq/airbyte/pull/77431) | Update dependencies |
| 1.1.44 | 2026-04-21 | [76797](https://github.com/airbytehq/airbyte/pull/76797) | Update dependencies |
| 1.1.43 | 2026-03-24 | [75357](https://github.com/airbytehq/airbyte/pull/75357) | Update dependencies |
| 1.1.42 | 2026-03-03 | [74187](https://github.com/airbytehq/airbyte/pull/74187) | Update dependencies |
| 1.1.41 | 2026-02-17 | [73514](https://github.com/airbytehq/airbyte/pull/73514) | Update dependencies |
| 1.1.40 | 2026-02-10 | [73105](https://github.com/airbytehq/airbyte/pull/73105) | Update dependencies |
| 1.1.39 | 2026-02-03 | [72771](https://github.com/airbytehq/airbyte/pull/72771) | Update dependencies |
| 1.1.38 | 2026-01-20 | [72008](https://github.com/airbytehq/airbyte/pull/72008) | Update dependencies |
| 1.1.37 | 2026-01-14 | [71379](https://github.com/airbytehq/airbyte/pull/71379) | Update dependencies |
| 1.1.36 | 2025-12-18 | [70778](https://github.com/airbytehq/airbyte/pull/70778) | Update dependencies |
| 1.1.35 | 2025-11-25 | [69893](https://github.com/airbytehq/airbyte/pull/69893) | Update dependencies |
| 1.1.34 | 2025-11-18 | [69704](https://github.com/airbytehq/airbyte/pull/69704) | Update dependencies |
| 1.1.33 | 2025-10-29 | [68901](https://github.com/airbytehq/airbyte/pull/68901) | Update dependencies |
| 1.1.32 | 2025-10-21 | [68538](https://github.com/airbytehq/airbyte/pull/68538) | Update dependencies |
| 1.1.31 | 2025-10-14 | [67891](https://github.com/airbytehq/airbyte/pull/67891) | Update dependencies |
| 1.1.30 | 2025-10-07 | [67507](https://github.com/airbytehq/airbyte/pull/67507) | Update dependencies |
| 1.1.29 | 2025-09-30 | [66831](https://github.com/airbytehq/airbyte/pull/66831) | Update dependencies |
| 1.1.28 | 2025-09-24 | [66600](https://github.com/airbytehq/airbyte/pull/66600) | Update dependencies |
| 1.1.27 | 2025-09-09 | [65704](https://github.com/airbytehq/airbyte/pull/65704) | Update dependencies |
| 1.1.26 | 2025-08-24 | [65486](https://github.com/airbytehq/airbyte/pull/65486) | Update dependencies |
| 1.1.25 | 2025-08-10 | [64858](https://github.com/airbytehq/airbyte/pull/64858) | Update dependencies |
| 1.1.24 | 2025-07-19 | [61464](https://github.com/airbytehq/airbyte/pull/61464) | Update dependencies |
| 1.1.23 | 2025-05-24 | [60579](https://github.com/airbytehq/airbyte/pull/60579) | Update dependencies |
| 1.1.22 | 2025-05-11 | [60211](https://github.com/airbytehq/airbyte/pull/60211) | Update dependencies |
| 1.1.21 | 2025-05-04 | [59608](https://github.com/airbytehq/airbyte/pull/59608) | Update dependencies |
| 1.1.20 | 2025-04-27 | [58990](https://github.com/airbytehq/airbyte/pull/58990) | Update dependencies |
| 1.1.19 | 2025-04-19 | [58423](https://github.com/airbytehq/airbyte/pull/58423) | Update dependencies |
| 1.1.18 | 2025-04-12 | [57931](https://github.com/airbytehq/airbyte/pull/57931) | Update dependencies |
| 1.1.17 | 2025-04-05 | [57474](https://github.com/airbytehq/airbyte/pull/57474) | Update dependencies |
| 1.1.16 | 2025-03-29 | [56852](https://github.com/airbytehq/airbyte/pull/56852) | Update dependencies |
| 1.1.15 | 2025-03-22 | [56308](https://github.com/airbytehq/airbyte/pull/56308) | Update dependencies |
| 1.1.14 | 2025-03-08 | [55620](https://github.com/airbytehq/airbyte/pull/55620) | Update dependencies |
| 1.1.13 | 2025-03-01 | [54475](https://github.com/airbytehq/airbyte/pull/54475) | Update dependencies |
| 1.1.12 | 2025-02-15 | [54032](https://github.com/airbytehq/airbyte/pull/54032) | Update dependencies |
| 1.1.11 | 2025-02-08 | [53550](https://github.com/airbytehq/airbyte/pull/53550) | Update dependencies |
| 1.1.10 | 2025-02-01 | [53097](https://github.com/airbytehq/airbyte/pull/53097) | Update dependencies |
| 1.1.9 | 2025-01-25 | [52460](https://github.com/airbytehq/airbyte/pull/52460) | Update dependencies |
| 1.1.8 | 2025-01-18 | [51982](https://github.com/airbytehq/airbyte/pull/51982) | Update dependencies |
| 1.1.7 | 2025-01-11 | [51419](https://github.com/airbytehq/airbyte/pull/51419) | Update dependencies |
| 1.1.6 | 2024-12-28 | [50778](https://github.com/airbytehq/airbyte/pull/50778) | Update dependencies |
| 1.1.5 | 2024-12-21 | [50323](https://github.com/airbytehq/airbyte/pull/50323) | Update dependencies |
| 1.1.4 | 2024-12-14 | [49800](https://github.com/airbytehq/airbyte/pull/49800) | Update dependencies |
| 1.1.3 | 2024-12-12 | [47938](https://github.com/airbytehq/airbyte/pull/47938) | Update dependencies |
| 1.1.2 | 2024-10-28 | [47676](https://github.com/airbytehq/airbyte/pull/47676) | Update dependencies |
| 1.1.1 | 2024-08-16 | [44196](https://github.com/airbytehq/airbyte/pull/44196) | Bump source-declarative-manifest version |
| 1.1.0 | 2024-08-14 | [44057](https://github.com/airbytehq/airbyte/pull/44057) | Refactor connector to manifest-only format |
| 1.0.5 | 2024-08-12 | [43816](https://github.com/airbytehq/airbyte/pull/43816) | Update dependencies |
| 1.0.4 | 2024-08-10 | [43650](https://github.com/airbytehq/airbyte/pull/43650) | Update dependencies |
| 1.0.3 | 2024-08-03 | [43259](https://github.com/airbytehq/airbyte/pull/43259) | Update dependencies |
| 1.0.2 | 2024-07-27 | [42811](https://github.com/airbytehq/airbyte/pull/42811) | Update dependencies |
| 1.0.1 | 2024-07-20 | [42257](https://github.com/airbytehq/airbyte/pull/42257) | Update dependencies |
| 1.0.0 | 2024-07-15 | [39109](https://github.com/airbytehq/airbyte/pull/39109) | Make compatible with builder, fix schema |
| 0.1.7 | 2024-07-13 | [41511](https://github.com/airbytehq/airbyte/pull/41511) | Update dependencies |
| 0.1.6 | 2024-07-09 | [41181](https://github.com/airbytehq/airbyte/pull/41181) | Update dependencies |
| 0.1.5 | 2024-07-06 | [40959](https://github.com/airbytehq/airbyte/pull/40959) | Update dependencies |
| 0.1.4 | 2024-06-26 | [40273](https://github.com/airbytehq/airbyte/pull/40273) | Update dependencies |
| 0.1.3 | 2024-06-22 | [40095](https://github.com/airbytehq/airbyte/pull/40095) | Update dependencies |
| 0.1.2 | 2024-06-06 | [39305](https://github.com/airbytehq/airbyte/pull/39305) | [autopull] Upgrade base image to v1.2.2 |
| 0.1.1 | 2024-05-21 | [38496](https://github.com/airbytehq/airbyte/pull/38496) | [autopull] base image + poetry + up_to_date |
|  0.1.0  | 2022-10-27 | [Init](https://github.com/airbytehq/airbyte/pull/18561)  | Initial commit |

</details>
