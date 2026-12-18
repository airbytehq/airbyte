# TikTok Marketing

<HideInUI>

This page contains the setup guide and reference information for the [TikTok Marketing](https://business-api.tiktok.com/portal/docs) source connector.

</HideInUI>

## Prerequisites

Version 5.5.0 and later support production accounts only. Sandbox access tokens cannot authorize production advertisers. Use production **OAuth2.0** credentials as described in the setup guide below.

<!-- env:cloud -->

**For Airbyte Cloud:**

- A TikTok Ads Business account with permission to access data from the accounts you want to sync
<!-- /env:cloud -->

<!-- env:oss -->

**For Airbyte Open Source:**

For production authentication (OAuth2.0):

- Access token
- Secret
- App ID

<!-- /env:oss -->

## Setup guide

### Step 1: Set up TikTok Marketing

1. [Create a TikTok For Business account](https://business-api.tiktok.com/portal/docs?rid=fgvgaumno25&id=1738855099573250). <!-- env:oss -->
2. [Create a developer application](https://business-api.tiktok.com/portal/docs?rid=fgvgaumno25&id=1738855242728450).
<!-- /env:oss -->

### Step 2: Set up the source connector in Airbyte

<!-- env:cloud -->

#### For Airbyte Cloud:

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. Click Sources and then click + New source.
3. On the Set up the source page, select TikTok Marketing from the Source type dropdown.
4. Enter a name for the TikTok Marketing connector.
5. Select `OAuth2.0` as the authorization method, then click `Authenticate your account`.
6. Log in and authorize the TikTok account.
7. Choose a **Start date**. Any data before this date is not replicated.
8. Optionally, set an **End date** to limit how far forward the connector replicates data. If not set, the connector syncs data up to the current date.
9. Optionally, adjust the **Attribution window** (default: 3 days, range: 0–364 days). This controls how far back the connector looks to update metrics for incremental report streams. A higher value helps capture delayed attribution data.
10. Optionally, adjust the **Daily Reports Date Step** (default: 30 days, range: 1–30). This controls how many days of data each daily report API request covers. Use the default of 30 for most accounts. If your account often hits TikTok error 40067 ("query too large"), a smaller value such as 7 can make syncs faster. See [Query size limits for daily reports](#query-size-limits-for-daily-reports).
11. Optionally, enable **Include deleted data** to sync deleted ads, ad groups, and campaigns in report streams.
12. Click **Set up source**.
<!-- /env:cloud -->

<!-- env:oss -->

#### For Airbyte Open Source:

1. Navigate to the Airbyte Open Source dashboard.
2. In the left navigation bar, click **Sources**. In the top-right corner, click **+ new source**.
3. On the Set up the source page, enter the name for the connector and select **Tiktok Marketing** from the Source type dropdown.
4. Select `OAuth2.0` as the authorization method, then enter the credentials from step 1. The **Advertiser ID** is optional. Leave it empty to sync every advertiser the access token can reach, or set it to sync a single advertiser.
5. Choose a **Start date**. Any data before this date is not replicated.
6. Optionally, set an **End date** to limit how far forward the connector replicates data. If not set, the connector syncs data up to the current date.
7. Optionally, adjust the **Attribution window** (default: 3 days, range: 0–364 days). This controls how far back the connector looks to update metrics for incremental report streams. A higher value helps capture delayed attribution data.
8. Optionally, adjust the **Daily Reports Date Step** (default: 30 days, range: 1–30). This controls how many days of data each daily report API request covers. Use the default of 30 for most accounts. If your account often hits TikTok error 40067 ("query too large"), a smaller value such as 7 can make syncs faster. See [Query size limits for daily reports](#query-size-limits-for-daily-reports).
9. Optionally, enable **Include deleted data** to sync deleted ads, ad groups, and campaigns in report streams.
10. Click `Set up source`.
<!-- /env:oss -->

## Supported sync modes

The TikTok Marketing source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts/#connection):

- Full Refresh
- Incremental

## Supported Streams

| Stream                                    | Environment  | Key                                        | Incremental |
|:------------------------------------------|:-------------|:-------------------------------------------|:------------|
| Advertisers                               | Prod         | advertiser_id                              | No          |
| AdGroups                                  | Prod         | adgroup_id                                 | Yes         |
| Ads                                       | Prod         | ad_id                                      | Yes         |
| Campaigns                                 | Prod         | campaign_id                                | Yes         |
| AdsReportsHourly                          | Prod         | ad_id, stat_time_hour                      | Yes         |
| AdsReportsDaily                           | Prod         | ad_id, stat_time_day                       | Yes         |
| AdsReportsLifetime                        | Prod         | ad_id                                      | No          |
| AdvertisersReportsHourly                  | Prod         | advertiser_id, stat_time_hour              | Yes         |
| AdvertisersReportsDaily                   | Prod         | advertiser_id, stat_time_day               | Yes         |
| AdvertisersReportsLifetime                | Prod         | advertiser_id                              | No          |
| AdGroupsReportsHourly                     | Prod         | adgroup_id, stat_time_hour                 | Yes         |
| AdGroupsReportsDaily                      | Prod         | adgroup_id, stat_time_day                  | Yes         |
| AdGroupsReportsLifetime                   | Prod         | adgroup_id                                 | No          |
| Audiences                                 | Prod         | audience_id                                | No          |
| CampaignsReportsHourly                    | Prod         | campaign_id, stat_time_hour                | Yes         |
| CampaignsReportsDaily                     | Prod         | campaign_id, stat_time_day                 | Yes         |
| CampaignsReportsLifetime                  | Prod         | campaign_id                                | No          |
| CreativeAssetsImages                      | Prod         | image_id                                   | Yes         |
| CreativeAssetsMusic                       | Prod         | music_id                                   | No          |
| CreativeAssetsPortfolios                  | Prod         | creative_portfolio_id                      | No          |
| CreativeAssetsVideos                      | Prod         | video_id                                   | Yes         |
| AdvertiserIds                             | Prod         | advertiser_id                              | No          |
| AdvertisersAudienceReportsDaily           | Prod         | advertiser_id, stat_time_day, gender, age  | Yes         |
| AdvertisersAudienceReportsByCountryDaily  | Prod         | advertiser_id, stat_time_day, country_code | Yes         |
| AdvertisersAudienceReportsByPlatformDaily | Prod         | advertiser_id, stat_time_day, platform     | Yes         |
| AdvertisersAudienceReportsLifetime        | Prod         | advertiser_id, gender, age                 | No          |
| AdGroupAudienceReportsDaily               | Prod         | adgroup_id, stat_time_day, gender, age     | Yes         |
| AdGroupAudienceReportsByCountryDaily      | Prod         | adgroup_id, stat_time_day, country_code    | Yes         |
| AdGroupAudienceReportsByPlatformDaily     | Prod         | adgroup_id, stat_time_day, platform        | Yes         |
| AdsAudienceReportsDaily                   | Prod         | ad_id, stat_time_day, gender, age          | Yes         |
| AdsAudienceReportsByCountryDaily          | Prod         | ad_id, stat_time_day, country_code         | Yes         |
| AdsAudienceReportsByPlatformDaily         | Prod         | ad_id, stat_time_day, platform             | Yes         |
| AdsAudienceReportsByProvinceDaily         | Prod         | ad_id, stat_time_day, province_id          | Yes         |
| CampaignsAudienceReportsDaily             | Prod         | campaign_id, stat_time_day, gender, age    | Yes         |
| CampaignsAudienceReportsByCountryDaily    | Prod         | campaign_id, stat_time_day, country_code   | Yes         |
| CampaignsAudienceReportsByPlatformDaily   | Prod         | campaign_id, stat_time_day, platform       | Yes         |
| SparkAds                                  | Prod         | spark_ads_post_id                          | No          |
| Pixels                                    | Prod         | pixel_id                                   | No          |
| PixelInstantPageEvents                    | Prod         | -                                          | No          |
| PixelEventsStatistics                     | Prod         | -                                          | No          |
| AdsReportsByCountryDaily                  | Prod         | ad_id, stat_time_day, country_code         | Yes         |
| AdsReportsByCountryHourly                 | Prod         | ad_id, stat_time_hour, country_code        | Yes         |
| AdGroupsReportsByCountryDaily              | Prod         | adgroup_id, stat_time_day, country_code    | Yes         |
| AdGroupsReportsByCountryHourly             | Prod         | adgroup_id, stat_time_hour, country_code   | Yes         |

The Campaigns stream retrieves campaigns of all buying types: Auction, TopView (Reservation), and Reach & Frequency (Reservation). The connector makes a separate API call per buying type because the TikTok API does not support combining TopView with other buying types in a single request.

### Smart+ ad coverage

The `ads` stream uses `modify_time` as its incremental cursor and skips records where TikTok doesn't return this field. TikTok can omit `modify_time` from Smart+ ad records, so those records don't appear in the stream.

### Report aggregation

Report streams aggregate performance data hourly, daily, or over the lifetime of the object. For example, a daily report contains one row per day for each object, with that day's metrics.

:::info

The TikTok Reporting API has [data latency](https://ads.tiktok.com/marketing_api/docs?id=1738864894606337) of approximately 11 hours. To ensure that the connector captures updated metrics in existing records, use an attribution window of at least 3 days for incremental syncs.

:::

### Conversion metrics in daily report streams

The `ads_reports_daily`, `ad_groups_reports_daily`, and `campaigns_reports_daily` streams include conversion metrics for three channels: your website (from the TikTok Pixel), your app, and TikTok Shop. TikTok reports each channel as a separate metric. To get a total across channels, add the metrics for each channel together.

| Event        | Website                    | App                           | TikTok Shop            |
|:-------------|:---------------------------|:------------------------------|:-----------------------|
| Add to cart  | `web_event_add_to_cart`    | `total_app_event_add_to_cart` | `onsite_on_web_cart`   |
| Content view | `page_content_view_events` | `total_view_content`          | `onsite_on_web_detail` |

These streams also include website Place an Order metrics, reported by the TikTok Pixel. The **Ads Manager** column shows the name TikTok uses for each metric in Ads Manager.

| Field                      | Ads Manager                        |
|:---------------------------|:-----------------------------------|
| `on_web_order`             | Orders placed (website)            |
| `total_on_web_order_value` | Orders placed value (website)      |
| `cost_per_on_web_order`    | Cost per order placed (website)    |
| `value_per_on_web_order`   | Value per order placed (website)   |
| `on_web_order_rate`        | Unique order placed rate (website) |

## Performance considerations

The connector is restricted by the TikTok Marketing API [rate limits](https://business-api.tiktok.com/portal/docs?rid=fgvgaumno25&id=1740029171730433). This connector should not run into TikTok Marketing API limitations under normal usage. TikTok enforces rate limits per developer application (errors 40016 and 40100) and per advertiser (error 40133). The connector backs off and retries when TikTok throttles a request. If throttling keeps failing a sync, check that only one Airbyte connection is running with the same TikTok credentials at a time. [Create an issue](https://github.com/airbytehq/airbyte/issues) if you see any rate limit issues that are not automatically retried successfully.

TikTok returns most errors with an HTTP 200 status and an error code in the response body. The connector automatically retries the following transient TikTok API errors, retrying a failed request up to 9 times with a 60-second wait before each retry:

- 60001: service maintenance. If the sync still fails after all retries, wait for the maintenance period to end and run the sync again.
- 50000, 51002, 51004, 51041: transient server-side errors.
- 51001, 51043: internal service timeouts.

If a resource is inaccessible or no longer exists (error 40002), the connector skips that resource and continues syncing.

If TikTok returns a permission error (error 40001), the connector fails the sync with a configuration error rather than retrying. This means the access token can't call an endpoint that a selected stream needs. Check that the developer application's permissions include the data you're syncing, re-authorize the connector, and run the sync again. The `PixelEventsStatistics` stream is the exception: if an advertiser has no permission to read a pixel, the connector skips that advertiser and continues.

If TikTok returns any other error code, the connector fails the sync. The error message includes TikTok's error code and message, for example `TikTok Marketing API returned an error (code 40105): Access token is incorrect or has been revoked.` To find the cause of a code, see the **Return codes** appendix in the [TikTok API for Business documentation](https://business-api.tiktok.com/portal/docs).

### Query size limits for daily reports

TikTok rejects a daily report request that is too large with error 40067 ("query too large"). This typically affects accounts with many ads or ad groups. When this happens, the connector splits that advertiser's date range in half and requests each half separately, repeating down to a single day if needed. Other advertisers aren't affected, and you don't need to change any settings.

Each new date range starts at the full **Daily Reports Date Step**, so a range that's too large is rejected at least once before the connector splits it. If your account often hits this error, lowering the date step (for example, to 7) avoids those rejected requests and makes syncs faster.

If TikTok rejects even a single day as too large, the sync fails with a transient error and is retried automatically. If it keeps failing, find the affected advertiser and date in the sync logs, then deselect the affected stream or use a coarser report, for example ad group or campaign reports instead of ad reports. Turning off **Include deleted data** can also reduce the request size.

## Upgrading

For information on breaking changes and migration steps, see the [TikTok Marketing Migration Guide](./tiktok-marketing-migrations.md).

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| :----------- | :----------- | :---------------------------------------------------------- | :----------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 5.6.0 | 2026-12-18 | [*PR_NUMBER_PLACEHOLDER*](https://github.com/airbytehq/airbyte/pull/*PR_NUMBER_PLACEHOLDER*) | Add the optional `industry_id` field to the `advertisers` stream. TikTok retires the legacy `industry` API field on February 1, 2027; the connector keeps it in the schema for compatibility. |
| 5.5.0 | 2026-11-13 | [92576](https://github.com/airbytehq/airbyte/pull/92576) | Remove Sandbox Access Token authentication following TikTok's sandbox retirement. Use a production advertiser; existing production sources require no changes. |
| 5.4.1 | 2026-11-17 | [93058](https://github.com/airbytehq/airbyte/pull/93058) | Promoted release candidate to GA |
| 5.4.1-rc.1 | 2026-11-16 | [84320](https://github.com/airbytehq/airbyte/pull/84320) | Clarify retry error messages and classify transient API errors as transient errors. |
| 5.4.0 | 2026-11-10 | [90968](https://github.com/airbytehq/airbyte/pull/90968) | Add website Place an Order metrics (`on_web_order`, `total_on_web_order_value`, `cost_per_on_web_order`, `value_per_on_web_order`, `on_web_order_rate`) to the ad, ad group and campaign daily report streams |
| 5.3.4 | 2026-10-21 | [89016](https://github.com/airbytehq/airbyte/pull/89016) | Include the TikTok Marketing API error code in the message of sync failures caused by unhandled TikTok API errors |
| 5.3.3 | 2026-10-20 | [89410](https://github.com/airbytehq/airbyte/pull/89410) | Update dependencies |
| 5.3.2 | 2026-10-19 | [89015](https://github.com/airbytehq/airbyte/pull/89015) | Retry TikTok `internal service timeout` errors (codes 51001 and 51043) instead of failing the sync |
| 5.3.1 | 2026-10-13 | [88840](https://github.com/airbytehq/airbyte/pull/88840) | Update dependencies |
| 5.3.0 | 2026-10-05 | [87641](https://github.com/airbytehq/airbyte/pull/87641) | Split a daily report date range in half and retry when TikTok rejects it as too large (error 40067), instead of failing and asking to lower the `Daily Reports Date Step`; back off on throttling errors 40016 and 40133 |
| 5.2.0 | 2026-09-29 | [85820](https://github.com/airbytehq/airbyte/pull/85820) | Add Website, App and Shop conversion metrics to the daily report streams |
| 5.1.19 | 2026-09-29 | [87372](https://github.com/airbytehq/airbyte/pull/87372) | Update dependencies |
| 5.1.18 | 2026-09-22 | [86854](https://github.com/airbytehq/airbyte/pull/86854) | Update dependencies |
| 5.1.17 | 2026-09-21 | [79183](https://github.com/airbytehq/airbyte/pull/79183) | Classify TikTok API error code 40001 (PERMISSION_ERROR) as config_error instead of system_error |
| 5.1.16 | 2026-09-15 | [86277](https://github.com/airbytehq/airbyte/pull/86277) | Update dependencies |
| 5.1.15 | 2026-09-11 | [85796](https://github.com/airbytehq/airbyte/pull/85796) | Stop enabling production-only streams for legacy configs with an empty `secret` |
| 5.1.14 | 2026-09-09 | [85187](https://github.com/airbytehq/airbyte/pull/85187) | Retry transient TikTok API error 51002 |
| 5.1.13 | 2026-09-08 | [85704](https://github.com/airbytehq/airbyte/pull/85704) | Update dependencies |
| 5.1.12 | 2026-08-18 | [84765](https://github.com/airbytehq/airbyte/pull/84765) | Update dependencies |
| 5.1.11 | 2026-08-12 | [84290](https://github.com/airbytehq/airbyte/pull/84290) | Widen retry budget and retry transient TikTok API errors 51041 and 51004 |
| 5.1.10 | 2026-08-11 | [84199](https://github.com/airbytehq/airbyte/pull/84199) | Retry transient TikTok API error 50000 |
| 5.1.9 | 2026-08-11 | [84132](https://github.com/airbytehq/airbyte/pull/84132) | Update dependencies |
| 5.1.8 | 2026-07-28 | [83194](https://github.com/airbytehq/airbyte/pull/83194) | Update to CDK 7.23.8 (fixes AirbyteCustomCodeNotPermittedError for bundled custom components) and remove the temporary Cloud version override |
| 5.1.7 | 2026-07-28 | [1082](https://github.com/airbytehq/airbyte-python-cdk/issues/1082) | Roll Cloud back to 5.1.5 — 5.1.6 is built on SDM 7.23.7, which breaks bundled custom components |
| 5.1.6 | 2026-07-28 | [83151](https://github.com/airbytehq/airbyte/pull/83151) | Update dependencies |
| 5.1.5 | 2026-07-21 | [82620](https://github.com/airbytehq/airbyte/pull/82620) | Update dependencies |
| 5.1.4 | 2026-07-14 | [81448](https://github.com/airbytehq/airbyte/pull/81448) | Add `smart_plus_ad_id` field to `ads` stream |
| 5.1.3 | 2026-07-14 | [82045](https://github.com/airbytehq/airbyte/pull/82045) | Update dependencies |
| 5.1.2 | 2026-06-30 | [81267](https://github.com/airbytehq/airbyte/pull/81267) | Update dependencies |
| 5.1.1 | 2026-06-23 | [80705](https://github.com/airbytehq/airbyte/pull/80705) | Update dependencies |
| 5.1.0 | 2026-06-18 | [80061](https://github.com/airbytehq/airbyte/pull/80061) | Add configurable `report_granularity` setting (default 30 days) to control daily report date step size; surfaces error 40067 as a config error with actionable guidance on daily report streams |
| 5.0.11 | 2026-06-16 | [80094](https://github.com/airbytehq/airbyte/pull/80094) | Update dependencies |
| 5.0.10 | 2026-06-09 | [79549](https://github.com/airbytehq/airbyte/pull/79549) | Update dependencies |
| 5.0.9 | 2026-06-02 | [78999](https://github.com/airbytehq/airbyte/pull/78999) | Update dependencies |
| 5.0.8 | 2026-04-29 | [76062](https://github.com/airbytehq/airbyte/pull/76062) | Add support for TopView and Reach & Frequency campaigns by including all buying types in campaigns stream |
| 5.0.7 | 2026-04-28 | [77465](https://github.com/airbytehq/airbyte/pull/77465) | Update dependencies |
| 5.0.6 | 2026-04-21 | [76807](https://github.com/airbytehq/airbyte/pull/76807) | Update dependencies |
| 5.0.5 | 2026-03-31 | [75063](https://github.com/airbytehq/airbyte/pull/75063) | Update dependencies |
| 5.0.4 | 2026-03-24 | [74376](https://github.com/airbytehq/airbyte/pull/74376) | Handle TikTok API error 60001 (service maintenance) as retryable instead of fatal; ignore error 40002 (resource not accessible or does not exist) |
| 5.0.3 | 2026-03-12 | [74762](https://github.com/airbytehq/airbyte/pull/74762) | Promoting release candidate 5.0.3-rc.1 to a main version. |
| 5.0.3-rc.1 | 2026-03-05 | [74085](https://github.com/airbytehq/airbyte/pull/74085) | Add missing video engagement metrics to audience report streams |
| 5.0.2 | 2026-03-03 | [73111](https://github.com/airbytehq/airbyte/pull/73111) | Update dependencies |
| 5.0.1 | 2026-02-24 | [73633](https://github.com/airbytehq/airbyte/pull/73633) | Fix UTC timezone mismatch causing data loss for ahead-of-UTC accounts |
| 5.0.0 | 2026-02-17 | [73357](https://github.com/airbytehq/airbyte/pull/73357) | Fix `currency` field type from `boolean` to `string` in pixels events schema |
| 4.8.14 | 2026-02-16 | [73314](https://github.com/airbytehq/airbyte/pull/73314) | Fix pixel_instant_page_events stream failing on unsupported objective/optimization combinations (error 40002) by ignoring invalid parameter combos |
| 4.8.13 | 2026-01-20 | [64958](https://github.com/airbytehq/airbyte/pull/64958) | Update dependencies |
| 4.8.12 | 2026-01-15 | [70241](https://github.com/airbytehq/airbyte/pull/70241) | Fix `pixel_events_statistics` stream: `pixel_ids` format, `date_range` calculation, and add error handler to skip advertisers without pixel permissions |
| 4.8.11 | 2026-01-15 | [71773](https://github.com/airbytehq/airbyte/pull/71773) | Finalize progressive rollout for version 4.8.11 |
| 4.8.11-rc.1 | 2025-11-14 | [65623](https://github.com/airbytehq/airbyte/pull/65623) | Fix missing deleted data on some streams |
| 4.8.10 | 2025-11-04 | [69170](https://github.com/airbytehq/airbyte/pull/69170) | Revert api budget and concurrency back to a safe number |
| 4.8.9 | 2025-10-30 | [69101](https://github.com/airbytehq/airbyte/pull/69101) | Revert aggressive rate limiting |
| 4.8.8 | 2025-10-29 | [69082](https://github.com/airbytehq/airbyte/pull/69082) | Aggressively fail on rate limiting issues |
| 4.8.7 | 2025-10-29 | [69081](https://github.com/airbytehq/airbyte/pull/69081) | Reduce concurrency |
| 4.8.6 | 2025-10-29 | [69075](https://github.com/airbytehq/airbyte/pull/69075) | Add API Budget |
| 4.8.5 | 2025-10-29 | [69074](https://github.com/airbytehq/airbyte/pull/69074) | Improving on rate limiting issue. |
| 4.8.4 | 2025-10-08 | [67432](https://github.com/airbytehq/airbyte/pull/67432) | Promoting release candidate 4.8.4 to a main version. |
| 4.8.4-rc.1 | 2025-09-30 | [66823](https://github.com/airbytehq/airbyte/pull/66823) | Up CDK version to 7. |
| 4.8.3 | 2025-09-23 | [66584](https://github.com/airbytehq/airbyte/pull/66584) | Promoting release candidate 4.8.3-rc.1 to a main version. |
| 4.8.3-rc.1 | 2025-09-16 | [62058](https://github.com/airbytehq/airbyte/pull/62058) | Add new video metrics in `ads_reports` streams |
| 4.8.2 | 2025-09-16 | [66233](https://github.com/airbytehq/airbyte/pull/66233) | Promoting release candidate 4.8.2-rc.1 to a main version. |
| 4.8.2-rc.1 | 2025-09-11 | [65527](https://github.com/airbytehq/airbyte/pull/65527) | Fix missing records for hourly streams: remove record filter |
| 4.8.1 | 2025-09-11 | [66161](https://github.com/airbytehq/airbyte/pull/66161) | Promoting release candidate 4.8.1-rc.1 to a main version. |
| 4.8.1-rc.1 | 2025-09-05 | [65602](https://github.com/airbytehq/airbyte/pull/65602) | Add record filter to `ads` stream to filter records without `modify_time`. |
| 4.8.0 | 2025-06-24 | [62048](https://github.com/airbytehq/airbyte/pull/62048) | Promoting release candidate 4.8.0-rc.1 to a main version. |
| 4.8.0-rc.1 | 2025-06-16 | [61580](https://github.com/airbytehq/airbyte/pull/61580) | Convert to manifest-only format |
| 4.7.0 | 2025-03-10 | [55681](https://github.com/airbytehq/airbyte/pull/55681) | Ads / AdGroups report by country streams |
| 4.6.2 | 2024-10-30 | [48003](https://github.com/airbytehq/airbyte/pull/48003) | Add new metrics to ads_reports_daily stream |
| 4.6.1 | 2025-03-22 | [51959](https://github.com/airbytehq/airbyte/pull/51959) | Update dependencies |
| 4.6.0 | 2025-03-09 | [55669](https://github.com/airbytehq/airbyte/pull/55669) | Add `Pixels`, `PixelInstantPageEvents`, `PixelEventsStatistics` streams |
| 4.5.0 | 2025-03-07 | [45081](https://github.com/airbytehq/airbyte/pull/45081) | Add SparkAds stream |
| 4.4.0 | 2025-03-07 | [55242](https://github.com/airbytehq/airbyte/pull/55242) | Promoting release candidate 4.4.0-rc3 to a main version. |
| 4.4.0-rc3  | 2025-03-04 | [55194](https://github.com/airbytehq/airbyte/pull/55194)  | Resolve state format issue                                                                                                                                             |
| 4.4.0-rc2  | 2025-02-20 | [53645](https://github.com/airbytehq/airbyte/pull/53645) | Remove stream_state interpolation and custom cursors                                                                                                                   |
| 4.4.0-rc1  | 2025-01-29 | [51584](https://github.com/airbytehq/airbyte/pull/51584)  | Update to concurrent CDK                                                                                                                                               |
| 4.3.7      | 2025-01-11 | [47118](https://github.com/airbytehq/airbyte/pull/47118)  | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 4.3.6      | 2024-10-12 | [46855](https://github.com/airbytehq/airbyte/pull/46855)  | Update dependencies                                                                                                                                                    |
| 4.3.5      | 2024-10-09 | [46676](https://github.com/airbytehq/airbyte/pull/46676)  | Fix error handling for codes 40100 and 50002                                                                                                                           |
| 4.3.4      | 2024-10-05 | [46164](https://github.com/airbytehq/airbyte/pull/46164)  | Update dependencies                                                                                                                                                    |
| 4.3.3      | 2024-09-21 | [45790](https://github.com/airbytehq/airbyte/pull/45790)  | Update dependencies                                                                                                                                                    |
| 4.3.2      | 2024-09-14 | [45488](https://github.com/airbytehq/airbyte/pull/45488)  | Update dependencies                                                                                                                                                    |
| 4.3.1      | 2024-09-07 | [45270](https://github.com/airbytehq/airbyte/pull/45270)  | Update dependencies                                                                                                                                                    |
| 4.3.0      | 2024-09-03 | [44910](https://github.com/airbytehq/airbyte/pull/44910)  | Migrate to CDK v4                                                                                                                                                      |
| 4.2.5      | 2024-08-31 | [44954](https://github.com/airbytehq/airbyte/pull/44954)  | Update dependencies                                                                                                                                                    |
| 4.2.4      | 2024-08-24 | [43783](https://github.com/airbytehq/airbyte/pull/43783)  | Update dependencies                                                                                                                                                    |
| 4.2.3      | 2024-08-19 | [44048](https://github.com/airbytehq/airbyte/pull/44048)  | Fix include_deleted toggle                                                                                                                                             |
| 4.2.2      | 2024-08-03 | [42822](https://github.com/airbytehq/airbyte/pull/42822)  | Update dependencies                                                                                                                                                    |
| 4.2.1      | 2024-07-20 | [42375](https://github.com/airbytehq/airbyte/pull/42375)  | Update dependencies                                                                                                                                                    |
| 4.2.0      | 2024-07-17 | [42005](https://github.com/airbytehq/airbyte/pull/42005)  | Migrate to CDK v3.5.3                                                                                                                                                  |
| 4.1.0      | 2024-07-17 | [42004](https://github.com/airbytehq/airbyte/pull/42004)  | Migrate to CDK v2.4.0                                                                                                                                                  |
| 4.0.4      | 2024-07-13 | [41695](https://github.com/airbytehq/airbyte/pull/41695)  | Update dependencies                                                                                                                                                    |
| 4.0.3      | 2024-07-10 | [41370](https://github.com/airbytehq/airbyte/pull/41370)  | Update dependencies                                                                                                                                                    |
| 4.0.2      | 2024-07-09 | [41153](https://github.com/airbytehq/airbyte/pull/41153)  | Update dependencies                                                                                                                                                    |
| 4.0.1      | 2024-07-06 | [40915](https://github.com/airbytehq/airbyte/pull/40915)  | Update dependencies                                                                                                                                                    |
| 4.0.0      | 2024-07-01 | [38316](https://github.com/airbytehq/airbyte/pull/38316)  | Migration to low-code CDK; Support include deleted statuses for Ads, Ad Groups and Campaign streams.                                                                   |
| 3.9.10     | 2024-06-25 | [40373](https://github.com/airbytehq/airbyte/pull/40373)  | Update dependencies                                                                                                                                                    |
| 3.9.9      | 2024-06-22 | [40133](https://github.com/airbytehq/airbyte/pull/40133)  | Update dependencies                                                                                                                                                    |
| 3.9.8      | 2024-06-06 | [39253](https://github.com/airbytehq/airbyte/pull/39253)  | [autopull] Upgrade base image to v1.2.2                                                                                                                                |
| 3.9.7      | 2024-05-15 | [38250](https://github.com/airbytehq/airbyte/pull/38250)  | Replace AirbyteLogger with logging.Logger and upgrade to latest base image                                                                                             |
| 3.9.6      | 2024-04-19 | [36665](https://github.com/airbytehq/airbyte/pull/36665)  | Updating to 0.80.0 CDK                                                                                                                                                 |
| 3.9.5      | 2024-04-12 | [36665](https://github.com/airbytehq/airbyte/pull/36665)  | Schema descriptions                                                                                                                                                    |
| 3.9.4      | 2024-03-20 | [36302](https://github.com/airbytehq/airbyte/pull/36302)  | Don't extract state from the latest record if stream doesn't have a cursor_field                                                                                       |
| 3.9.3      | 2024-02-12 | [35161](https://github.com/airbytehq/airbyte/pull/35161)  | Manage dependencies with Poetry.                                                                                                                                       |
| 3.9.2      | 2023-11-02 | [32091](https://github.com/airbytehq/airbyte/pull/32091)  | Fix incremental syncs; update docs; fix field type of `preview_url_expire_time` to `date-time`.                                                                        |
| 3.9.1      | 2023-10-25 | [31812](https://github.com/airbytehq/airbyte/pull/31812)  | Update `support level` in `metadata`, removed duplicated `tracking_pixel_id` field from `Ads` stream schema                                                            |
| 3.9.0      | 2023-10-23 | [31623](https://github.com/airbytehq/airbyte/pull/31623)  | Add AdsAudienceReportsByProvince stream and expand base report metrics                                                                                                 |
| 3.8.0      | 2023-10-19 | [31610](https://github.com/airbytehq/airbyte/pull/31610)  | Add Creative Assets and Audiences streams                                                                                                                              |
| 3.7.1      | 2023-10-19 | [31599](https://github.com/airbytehq/airbyte/pull/31599)  | Base image migration: remove Dockerfile and use the python-connector-base image                                                                                        |
| 3.7.0      | 2023-10-19 | [31493](https://github.com/airbytehq/airbyte/pull/31493)  | Add fields to Ads stream                                                                                                                                               |
| 3.6.0      | 2023-10-18 | [31537](https://github.com/airbytehq/airbyte/pull/31537)  | Use default availability strategy                                                                                                                                      |
| 3.5.0      | 2023-10-16 | [31445](https://github.com/airbytehq/airbyte/pull/31445)  | Apply minimum date restrictions                                                                                                                                        |
| 3.4.1      | 2023-08-04 | [29083](https://github.com/airbytehq/airbyte/pull/29083)  | Added new `is_smart_performance_campaign` property to `ad groups` stream schema                                                                                        |
| 3.4.0      | 2023-07-13 | [27910](https://github.com/airbytehq/airbyte/pull/27910)  | Added `include_deleted` config param - include deleted `ad_groups`, `ad`, `campaigns` to reports                                                                       |
| 3.3.1      | 2023-07-06 | [25423](https://github.com/airbytehq/airbyte/pull/25423)  | Add new fields to ad reports streams                                                                                                                                   |
| 3.3.0      | 2023-07-05 | [27988](https://github.com/airbytehq/airbyte/pull/27988)  | Add `category_exclusion_ids` field to `ad_groups` schema.                                                                                                              |
| 3.2.1      | 2023-05-26 | [26569](https://github.com/airbytehq/airbyte/pull/26569)  | Fixed syncs with `advertiser_id` provided in input configuration                                                                                                       |
| 3.2.0      | 2023-05-25 | [26565](https://github.com/airbytehq/airbyte/pull/26565)  | Change default value for `attribution window` to 3 days; add min/max validation                                                                                        |
| 3.1.0      | 2023-05-12 | [26024](https://github.com/airbytehq/airbyte/pull/26024)  | Updated the `Ads` stream schema                                                                                                                                        |
| 3.0.1      | 2023-04-07 | [24712](https://github.com/airbytehq/airbyte/pull/24712)  | Added `attribution window` for \*-reports streams                                                                                                                      |
| 3.0.0      | 2023-03-29 | [24630](https://github.com/airbytehq/airbyte/pull/24630)  | Migrate to v1.3 API                                                                                                                                                    |
| 2.0.6      | 2023-03-30 | [22134](https://github.com/airbytehq/airbyte/pull/22134)  | Add `country_code` and `platform` audience reports.                                                                                                                    |
| 2.0.5      | 2023-03-29 | [22863](https://github.com/airbytehq/airbyte/pull/22863)  | Specified date formatting in specification                                                                                                                             |
| 2.0.4      | 2023-02-23 | [22309](https://github.com/airbytehq/airbyte/pull/22309)  | Add Advertiser ID to filter reports and streams                                                                                                                        |
| 2.0.3      | 2023-02-15 | [23091](https://github.com/airbytehq/airbyte/pull/23091)  | Add more clear log message for 504 error                                                                                                                               |
| 2.0.2      | 2023-02-02 | [22309](https://github.com/airbytehq/airbyte/pull/22309)  | Chunk Advertiser IDs                                                                                                                                                   |
| 2.0.1      | 2023-01-27 | [22044](https://github.com/airbytehq/airbyte/pull/22044)  | Set `AvailabilityStrategy` for streams explicitly to `None`                                                                                                            |
| 2.0.0      | 2022-12-20 | [20415](https://github.com/airbytehq/airbyte/pull/20415)  | Update schema types for `AudienceReports` and `BasicReports` streams.                                                                                                  |
| 1.0.1      | 2022-12-16 | [20598](https://github.com/airbytehq/airbyte/pull/20598)  | Remove Audience Reports with Hourly granularity due to deprecated dimension.                                                                                           |
| 1.0.0      | 2022-12-05 | [19758](https://github.com/airbytehq/airbyte/pull/19758)  | Convert `mobile_app_id` from integer to string in AudienceReport streams.                                                                                              |
| 0.1.17     | 2022-10-04 | [17557](https://github.com/airbytehq/airbyte/pull/17557)  | Retry error 50002                                                                                                                                                      |
| 0.1.16     | 2022-09-28 | [17326](https://github.com/airbytehq/airbyte/pull/17326)  | Migrate to per-stream state                                                                                                                                            |
| 0.1.15     | 2022-08-30 | [16137](https://github.com/airbytehq/airbyte/pull/16137)  | Fixed bug with normalization caused by unsupported nested cursor field                                                                                                 |
| 0.1.14     | 2022-06-29 | [13890](https://github.com/airbytehq/airbyte/pull/13890)  | Removed granularity config option                                                                                                                                      |
| 0.1.13     | 2022-06-28 | [13650](https://github.com/airbytehq/airbyte/pull/13650)  | Added video metrics to report streams                                                                                                                                  |
| 0.1.12     | 2022-05-24 | [13127](https://github.com/airbytehq/airbyte/pull/13127)  | Fixed integration test                                                                                                                                                 |
| 0.1.11     | 2022-04-27 | [12838](https://github.com/airbytehq/airbyte/pull/12838)  | Added end date configuration for tiktok                                                                                                                                |
| 0.1.10     | 2022-05-07 | [12545](https://github.com/airbytehq/airbyte/pull/12545)  | Removed odd production authenication method                                                                                                                            |
| 0.1.9      | 2022-04-30 | [12500](https://github.com/airbytehq/airbyte/pull/12500)  | Improve input configuration copy                                                                                                                                       |
| 0.1.8      | 2022-04-28 | [12435](https://github.com/airbytehq/airbyte/pull/12435)  | Updated spec descriptions                                                                                                                                              |
| 0.1.7      | 2022-04-27 | [12380](https://github.com/airbytehq/airbyte/pull/12380)  | Fixed spec descriptions and documentation                                                                                                                              |
| 0.1.6      | 2022-04-19 | [11378](https://github.com/airbytehq/airbyte/pull/11378)  | Updated logic for stream initializations, fixed errors in schemas, updated SAT and unit tests                                                                          |
| 0.1.5      | 2022-02-17 | [10398](https://github.com/airbytehq/airbyte/pull/10398)  | Add Audience reports                                                                                                                                                   |
| 0.1.4      | 2021-12-30 | [7636](https://github.com/airbytehq/airbyte/pull/7636)    | Add OAuth support                                                                                                                                                      |
| 0.1.3      | 2021-12-10 | [8425](https://github.com/airbytehq/airbyte/pull/8425)    | Update title, description fields in spec                                                                                                                               |
| 0.1.2      | 2021-12-02 | [8292](https://github.com/airbytehq/airbyte/pull/8292)    | Support reports                                                                                                                                                        |
| 0.1.1      | 2021-11-08 | [7499](https://github.com/airbytehq/airbyte/pull/7499)    | Remove base-python dependencies                                                                                                                                        |
| 0.1.0      | 2021-09-18 | [5887](https://github.com/airbytehq/airbyte/pull/5887)    | Release TikTok Marketing CDK Connector                                                                                                                                 |
</details>
