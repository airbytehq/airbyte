# Bing Ads

<HideInUI>

This page contains the setup guide and reference information for the [Bing Ads](https://learn.microsoft.com/en-us/advertising/guides/?view=bingads-13) source connector.

</HideInUI>

## Prerequisites

- Microsoft Advertising account
- Microsoft Developer Token

## Setup guide

<!-- env:oss -->

For Airbyte Open Source, set up your application to get a **Client ID**, **Client Secret**, and **Refresh Token**:

1. [Register your application](https://learn.microsoft.com/en-us/advertising/guides/authentication-oauth-register?view=bingads-13) in the Azure portal.
2. [Request user consent](https://learn.microsoft.com/en-us/advertising/guides/authentication-oauth-consent?view=bingads-13) to get the authorization code.
3. Use the authorization code to [get a refresh token](https://learn.microsoft.com/en-us/advertising/guides/authentication-oauth-get-tokens?view=bingads-13).

:::note

Microsoft refresh tokens are valid for 90 days and rotate each time they're used. Airbyte saves the rotated refresh token whenever it refreshes the access token, so a connection that syncs at least once every 90 days usually stays authenticated without re-authorizing. If a connection doesn't sync for more than 90 days, the refresh token expires and you must repeat the authorization process to get a new one. Your organization's Microsoft Entra policies can also invalidate the token sooner. See [Re-authentication errors](#re-authentication-errors). The full authentication process is described [here](https://learn.microsoft.com/en-us/advertising/guides/get-started?view=bingads-13#access-token). Authenticate with the email address (personal or work) that you used to sign in to the Microsoft Advertising platform.

:::

<!-- /env:oss -->

### Step 1: Set up Bing Ads

1. Get your [Microsoft developer token](https://ads.microsoft.com/cc/Settings/DevSettings). To use Bing Ads APIs, you must have a developer token and valid user credentials. See [Microsoft Advertising docs](https://learn.microsoft.com/en-us/advertising/guides/get-started?view=bingads-13#get-developer-token) for more info.

   1. Sign in with [Super Admin](https://learn.microsoft.com/en-us/advertising/guides/account-hierarchy-permissions?view=bingads-13#user-roles-permissions) credentials at the [Microsoft Advertising Developer Portal](https://developers.ads.microsoft.com/Account) account tab.
   2. Choose the user that you want associated with the developer token. Typically an application only needs one universal token regardless how many users will be supported.
   3. Click on the Request Token button.

2. If your OAuth app has a custom tenant, and you cannot use Microsoft’s recommended common tenant, use the custom tenant in the **Tenant ID** field when you set up the connector.

:::info

The tenant is used in the authentication URL, for example: `https://login.microsoftonline.com/<tenant>/oauth2/v2.0/authorize`

:::

### Step 2: Set up the source connector in Airbyte

<!-- env:cloud -->

#### For Airbyte Cloud:

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. Click Sources and then click + New source.
3. On the Set up the source page, select Bing Ads from the Source type dropdown.
4. Enter a name for the Bing Ads connector.
5. For **Tenant ID**, enter the custom tenant or use the common tenant.
6. Add the developer token from [Step 1](#step-1-set-up-bing-ads).
7. For **Account Names Predicates**, see [predicates](https://learn.microsoft.com/en-us/advertising/customer-management-service/predicate?view=bingads-13) in the Bing Ads docs. This filters your accounts by a specified operator and account name. You can use multiple predicate pairs. The **Operator** is one of Contains or Equals. The **Account Name** is a value to compare the Account Name field in rows by the specified operator. For example, for operator=Contains and name=Dev, all accounts where the name contains "Dev" will be replicated. For operator=Equals and name=Airbyte, all accounts where the name equals "Airbyte" will be replicated. Account Name values are not case-sensitive.
8. For **Reports Replication Start Date**, enter the date in YYYY-MM-DD format. The data added on and after this date will be replicated. If this field is blank, Airbyte will replicate all data from previous and current calendar years.
9. For **Lookback window**, enter the number of days before the saved report cursor to re-read for late conversions or corrected metrics. Round conversion windows measured in hours or minutes up to whole days. This applies to all report streams in incremental mode, including budget summary and custom reports, whether or not **Reports Replication Start Date** is set. That start date remains the earliest date to read. Bulk entity streams ignore this setting. If you're not using incremental report streams, leave it at the default value of 0.
10. (Optional) For **Number of concurrent workers**, enter the number of worker threads to use during a sync, from 1 to 20. The default of 10 works for most accounts. Increase it to speed up syncs for accounts with many reports.
11. For _Custom Reports_, see the [custom reports](#custom-reports) section.
12. For _Report Name_, enter the name that you want for your custom report. The name cannot contain `{` or `\`.
13. For _Reporting Data Object_, add the Bing Ads Reporting Object that you want to sync in the custom report.
14. For _Columns_, add the columns of the Reporting Data Object that you want to see in the custom report.
15. For _Aggregation_, add the time aggregation. See the [report aggregation](#report-aggregation) section.
16. (Optional) For _Disable Custom Report Names Camel to Snake Case Conversion_, enable this option if you want to use the exact report name without automatic conversion from camelCase to snake_case. See [custom report name conversion](#custom-report-name-conversion) for details.
17. Click **Authenticate your Bing Ads account**.
18. Log in and authorize the Bing Ads account.
19. Click **Set up source**.
<!-- /env:cloud -->

<!-- env:oss -->

#### For Airbyte Open Source:

1. Navigate to the Airbyte Open Source dashboard.
2. Click Sources and then click + New source.
3. On the Set up the source page, select Bing Ads from the Source type dropdown.
4. Enter a name for the Bing Ads connector.
5. For **Tenant ID**, enter the custom tenant or use the common tenant.
6. Enter the **Client ID**, **Client Secret**, **Refresh Token**, and **Developer Token** from [Step 1](#step-1-set-up-bing-ads).
7. For **Account Names Predicates**, see [predicates](https://learn.microsoft.com/en-us/advertising/customer-management-service/predicate?view=bingads-13) in the Bing Ads docs. This filters your accounts by a specified operator and account name. You can use multiple predicate pairs. The **Operator** is one of Contains or Equals. The **Account Name** is a value to compare the Account Name field in rows by the specified operator. For example, for operator=Contains and name=Dev, all accounts where the name contains "Dev" will be replicated. For operator=Equals and name=Airbyte, all accounts where the name equals "Airbyte" will be replicated. Account Name values are not case-sensitive.
8. For **Reports Replication Start Date**, enter the date in YYYY-MM-DD format. The data added on and after this date will be replicated. If this field is blank, Airbyte will replicate all data from previous and current calendar years.
9. For **Lookback window**, enter the number of days before the saved report cursor to re-read for late conversions or corrected metrics. Round conversion windows measured in hours or minutes up to whole days. This applies to all report streams in incremental mode, including budget summary and custom reports, whether or not **Reports Replication Start Date** is set. That start date remains the earliest date to read. Bulk entity streams ignore this setting. If you're not using incremental report streams, leave it at the default value of 0.
10. (Optional) For **Number of concurrent workers**, enter the number of worker threads to use during a sync, from 1 to 20. The default of 10 works for most accounts. Increase it to speed up syncs for accounts with many reports.
11. For _Custom Reports_, see the [custom reports](#custom-reports) section.
12. For _Report Name_, enter the name that you want for your custom report. The name cannot contain `{` or `\`.
13. For _Reporting Data Object_, add the Bing Ads Reporting Object that you want to sync in the custom report.
14. For _Columns_, add the columns of the Reporting Data Object that you want to see in the custom report.
15. For _Aggregation_, select the time aggregation. See the [report aggregation](#report-aggregation) section.
16. (Optional) For _Disable Custom Report Names Camel to Snake Case Conversion_, enable this option if you want to use the exact report name without automatic conversion from camelCase to snake_case. See [custom report name conversion](#custom-report-name-conversion) for details.
17. Click **Set up source**.
<!-- /env:oss -->

<HideInUI>

## Supported sync modes

The Bing Ads source connector supports the following [sync modes](https://docs.airbyte.com/cloud/core-concepts/#connection-sync-modes):

- [Full Refresh - Overwrite](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-overwrite/)
- [Full Refresh - Append](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-append)
- [Incremental - Append](https://docs.airbyte.com/understanding-airbyte/connections/incremental-append)
- [Incremental - Append + Deduped](https://docs.airbyte.com/understanding-airbyte/connections/incremental-append-deduped)

## Supported Streams

The Bing Ads source connector supports the following streams. For more information, see the [Bing Ads API](https://learn.microsoft.com/en-us/advertising/guides/?view=bingads-13).

### Basic streams

- [Accounts](https://learn.microsoft.com/en-us/advertising/customer-management-service/searchaccounts?view=bingads-13) (Full Refresh)
- [Ad Groups](https://learn.microsoft.com/en-us/advertising/campaign-management-service/getadgroupsbycampaignid?view=bingads-13) (Full Refresh)
- [Ad Group Labels](https://learn.microsoft.com/en-us/advertising/bulk-service/ad-group-label?view=bingads-13) (Incremental)
- [Ads](https://learn.microsoft.com/en-us/advertising/campaign-management-service/getadsbyadgroupid?view=bingads-13) (Full Refresh)
- [App Install Ads](https://learn.microsoft.com/en-us/advertising/bulk-service/app-install-ad?view=bingads-13) (Incremental)
- [App Install Ad Labels](https://learn.microsoft.com/en-us/advertising/bulk-service/app-install-ad-label?view=bingads-13) (Incremental)
- [Budget](https://learn.microsoft.com/en-us/advertising/bulk-service/budget?view=bingads-13) (Incremental)
- [Campaigns](https://learn.microsoft.com/en-us/advertising/campaign-management-service/getcampaignsbyaccountid?view=bingads-13) (Full Refresh)
- [Campaign Labels](https://learn.microsoft.com/en-us/advertising/bulk-service/campaign-label?view=bingads-13) (Incremental)
- [Keywords](https://learn.microsoft.com/en-us/advertising/bulk-service/keyword?view=bingads-13) (Incremental)
- [Keyword Labels](https://learn.microsoft.com/en-us/advertising/bulk-service/keyword-label?view=bingads-13) (Incremental)
- [Labels](https://learn.microsoft.com/en-us/advertising/bulk-service/label?view=bingads-13) (Incremental)

### Report Streams

:::warning

Removing fields in the replication settings does not change the API request for the report. Reports are always generated with all fields in the stream schema. This means report results may be inaccurate due to invisible grouping by the removed fields. If you need a report with fewer fields, use a [custom report](#custom-reports) instead.

:::

- [Account Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/accountperformancereportrequest?view=bingads-13)
- [Account Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/accountperformancereportrequest?view=bingads-13)
- [Account Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/accountperformancereportrequest?view=bingads-13)
- [Account Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/accountperformancereportrequest?view=bingads-13)
- [Account Impression Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/accountperformancereportrequest?view=bingads-13)
- [Account Impression Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/accountperformancereportrequest?view=bingads-13)
- [Account Impression Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/accountperformancereportrequest?view=bingads-13)
- [Account Impression Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/accountperformancereportrequest?view=bingads-13)
- [Ad Group Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/adgroupperformancereportrequest?view=bingads-13)
- [Ad Group Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/adgroupperformancereportrequest?view=bingads-13)
- [Ad Group Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/adgroupperformancereportrequest?view=bingads-13)
- [Ad Group Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/adgroupperformancereportrequest?view=bingads-13)
- [Ad Group Impression Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/adgroupperformancereportrequest?view=bingads-13)
- [Ad Group Impression Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/adgroupperformancereportrequest?view=bingads-13)
- [Ad Group Impression Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/adgroupperformancereportrequest?view=bingads-13)
- [Ad Group Impression Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/adgroupperformancereportrequest?view=bingads-13)
- [Ad Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/adperformancereportrequest?view=bingads-13)
- [Ad Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/adperformancereportrequest?view=bingads-13)
- [Ad Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/adperformancereportrequest?view=bingads-13)
- [Ad Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/adperformancereportrequest?view=bingads-13)
- [Age Gender Audience Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/agegenderaudiencereportrequest?view=bingads-13)
- [Age Gender Audience Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/agegenderaudiencereportrequest?view=bingads-13)
- [Age Gender Audience Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/agegenderaudiencereportrequest?view=bingads-13)
- [Age Gender Audience Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/agegenderaudiencereportrequest?view=bingads-13)
- [Audience Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/audienceperformancereportrequest?view=bingads-13)
- [Audience Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/audienceperformancereportrequest?view=bingads-13)
- [Audience Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/audienceperformancereportrequest?view=bingads-13)
- [Audience Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/audienceperformancereportrequest?view=bingads-13)
- [Geographic Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/geographicperformancereportrequest?view=bingads-13)
- [Geographic Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/geographicperformancereportrequest?view=bingads-13)
- [Geographic Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/geographicperformancereportrequest?view=bingads-13)
- [Geographic Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/geographicperformancereportrequest?view=bingads-13)
- [Goals And Funnels Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/goalsandfunnelsreportrequest?view=bingads-13)
- [Goals And Funnels Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/goalsandfunnelsreportrequest?view=bingads-13)
- [Goals And Funnels Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/goalsandfunnelsreportrequest?view=bingads-13)
- [Goals And Funnels Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/goalsandfunnelsreportrequest?view=bingads-13)
- [Budget Summary Report](https://learn.microsoft.com/en-us/advertising/reporting-service/budgetsummaryreportrequest?view=bingads-13)
- [Campaign Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/campaignperformancereportrequest?view=bingads-13)
- [Campaign Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/campaignperformancereportrequest?view=bingads-13)
- [Campaign Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/campaignperformancereportrequest?view=bingads-13)
- [Campaign Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/campaignperformancereportrequest?view=bingads-13)
- [Campaign Impression Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/campaignperformancereportrequest?view=bingads-13)
- [Campaign Impression Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/campaignperformancereportrequest?view=bingads-13)
- [Campaign Impression Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/campaignperformancereportrequest?view=bingads-13)
- [Campaign Impression Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/campaignperformancereportrequest?view=bingads-13)
- [Keyword Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/keywordperformancereportrequest?view=bingads-13)
- [Keyword Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/keywordperformancereportrequest?view=bingads-13)
- [Keyword Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/keywordperformancereportrequest?view=bingads-13)
- [Keyword Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/keywordperformancereportrequest?view=bingads-13)
- [User Location Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/userlocationperformancereportrequest?view=bingads-13)
- [User Location Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/userlocationperformancereportrequest?view=bingads-13)
- [User Location Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/userlocationperformancereportrequest?view=bingads-13)
- [User Location Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/userlocationperformancereportrequest?view=bingads-13)
- [Product Dimension Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/productdimensionperformancereportrequest?view=bingads-13)
- [Product Dimension Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/productdimensionperformancereportrequest?view=bingads-13)
- [Product Dimension Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/productdimensionperformancereportrequest?view=bingads-13)
- [Product Dimension Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/productdimensionperformancereportrequest?view=bingads-13)
- [Product Search Query Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/productsearchqueryperformancereportrequest?view=bingads-13)
- [Product Search Query Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/productsearchqueryperformancereportrequest?view=bingads-13)
- [Product Search Query Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/productsearchqueryperformancereportrequest?view=bingads-13)
- [Product Search Query Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/productsearchqueryperformancereportrequest?view=bingads-13)
- [Search Query Performance Report Hourly](https://learn.microsoft.com/en-us/advertising/reporting-service/searchqueryperformancereportrequest?view=bingads-13)
- [Search Query Performance Report Daily](https://learn.microsoft.com/en-us/advertising/reporting-service/searchqueryperformancereportrequest?view=bingads-13)
- [Search Query Performance Report Weekly](https://learn.microsoft.com/en-us/advertising/reporting-service/searchqueryperformancereportrequest?view=bingads-13)
- [Search Query Performance Report Monthly](https://learn.microsoft.com/en-us/advertising/reporting-service/searchqueryperformancereportrequest?view=bingads-13)

:::info

The following report streams have a user-defined primary key. You can define your own primary key on the **Replication** tab of your connection:

- **Ad Group Impression Performance Report** — example: `[AdGroupId, Status, TimePeriod, AccountId]`
- **Geographic Performance Report** — example: `[AdGroupId, Country, State, MetroArea, City]`
- **Account Impression Performance Report** — example: `[AccountName, AccountNumber, AccountId, TimePeriod]`

These are examples only. Choose a primary key that fits your data. See [user-defined primary key](https://docs.airbyte.com/understanding-airbyte/connections/incremental-append-deduped#user-defined-primary-key) for details.

:::

### Entity-Relationship Diagram (ERD)
<EntityRelationshipDiagram></EntityRelationshipDiagram>

### Custom Reports

You can build your own report by providing:

- _Report Name_ - name of the stream
- _Reporting Data Object_ - Bing Ads reporting data object that you can find [here](https://learn.microsoft.com/en-us/advertising/reporting-service/reporting-data-objects?view=bingads-13). Any data object ending in `ReportRequest` can be used as the data object in custom reports.
- _Columns_ - The reporting object columns that you want to sync. Find available columns on the `ReportRequest` data object page by following the `...ReportColumn` link in the [Bing Ads docs](https://learn.microsoft.com/en-us/advertising/reporting-service/reporting-value-sets?view=bingads-13). The report must include all required columns at a minimum. As a general rule, each report must include at least one attribute column and at least one non-impression-share performance statistics column. You cannot add columns not listed in the Bing Ads docs, and not all columns can be omitted.
- _Aggregation_ - Hourly, Daily, Weekly, Monthly, DayOfWeek, HourOfDay, WeeklyStartingMonday, Summary. See [report aggregation](#report-aggregation).

#### Custom Report Name Conversion

**By default, custom report names are automatically converted from camelCase to snake_case.** For example:
- `MyCustomReport` becomes `my_custom_report`
- `CampaignPerformanceDaily` becomes `campaign_performance_daily`
- `keywordAnalysisReport` becomes `keyword_analysis_report`

This conversion ensures consistency with Airbyte's naming conventions and compatibility with most data destinations.

#### Disabling Name Conversion

If you prefer to use your exact custom report names without automatic conversion, you can disable this feature on a **per-report basis** by setting the **Disable Custom Report Names Camel to Snake Case Conversion** option to `true` for each individual custom report.

When disabled for a specific report:
- That report's name will be used exactly as specified
- No camelCase to snake_case conversion will be applied to that report
- You have full control over the resulting stream name for that specific report
- Other custom reports without this setting will still use the default conversion

:::warning Breaking Change Warning

**Changing this setting for an existing custom report will create a new stream and remove the old one.** This is a breaking change that may affect your data pipelines and downstream processes.

For example, if you have an existing custom report named `MyCustomReport` (which creates a stream called `my_custom_report`) and you later enable the disable conversion setting, it will create a new stream called `MyCustomReport` and the old `my_custom_report` stream will no longer be available.

**Be careful when modifying this setting for existing custom reports in production environments.**

:::

**Example configuration:**
```json
{
  "custom_reports": [
    {
      "name": "MyExactReportName",
      "reporting_object": "CampaignPerformanceReportRequest",
      "report_columns": ["CampaignName", "Impressions", "Clicks"],
      "report_aggregation": "Daily",
      "disable_custom_report_names_camel_to_snake_conversion": true
    },
    {
      "name": "AnotherReport",
      "reporting_object": "AccountPerformanceReportRequest",
      "report_columns": ["AccountName", "Impressions", "Clicks"],
      "report_aggregation": "Daily"
    }
  ]
}
```

In this example:
- The first report will be named exactly `MyExactReportName` (conversion disabled)
- The second report will be named `another_report` (default conversion applied)

### Report aggregation

All reports synced by this connector can be [aggregated](https://learn.microsoft.com/en-us/advertising/reporting-service/reportaggregation?view=bingads-13) using hourly, daily, weekly, or monthly time windows.

For example, if you select a report with daily aggregation, the report will contain a row for each day for the duration of the report. Each row will indicate the number of impressions recorded on that day.

A report's aggregation window is indicated in its name. For example, `account_performance_report_hourly` is the Account Performance Report aggregated using an hourly window.

## Upgrading

For information on breaking changes and migration steps, see the [Bing Ads Migration Guide](./bing-ads-migrations.md).

## Limitations and troubleshooting

<details>
<summary>
Expand to see details about Bing Ads connector limitations and troubleshooting.
</summary>

### Connector limitations

#### Rate limiting

The Bing Ads API limits the number of requests for all Microsoft Advertising clients. You can find detailed info [here](https://learn.microsoft.com/en-us/advertising/guides/services-protocol?view=bingads-13#throttling). Microsoft does not publish specific rate limits for the Bing Ads API. If you exceed the service call limit, the API returns error code 117 (`CallRateExceeded`). The connector retries automatically, but persistent throttling may slow down syncs for large accounts.

#### Bulk stream incremental behavior

Bulk streams (Ad Group Labels, App Install Ads, App Install Ad Labels, Campaign Labels, Keywords, Keyword Labels, Labels, Budget) use the Microsoft [Bulk API](https://learn.microsoft.com/en-us/advertising/bulk-service/downloadcampaignsbyaccountids?view=bingads-13). In incremental mode, the connector sends the saved cursor as `LastSyncTimeInUTC` so Microsoft returns only entities that changed since then. Microsoft rejects a `LastSyncTimeInUTC` value older than 30 days. If the saved cursor is more than 30 days old, or within five minutes of that limit, the connector omits `LastSyncTimeInUTC` and downloads all entities for that account. Before version 3.0.24, the connector compared only the date, so cursors close to 31 days old could still be sent and Microsoft could fail the sync with error `CampaignServiceLastSyncTimeTooOld` (3209).

The cursor for these streams is the most recent `Modified Time` among synced records, not the time of the last sync. If none of an account's entities change for more than 30 days, the next incremental sync performs a full download even if the connection syncs regularly. The **Lookback window** setting doesn't apply to bulk streams.

#### Campaign and ad type coverage

The Microsoft Campaign Management API only returns campaigns and ads of the types the connector explicitly requests. The Campaigns stream requests these [campaign types](https://learn.microsoft.com/en-us/advertising/campaign-management-service/campaigntype?view=bingads-13): App, Audience, DynamicSearchAds, Hotel, ObjectiveBased, PerformanceMax, Search, and Shopping. The Ads stream requests these [ad types](https://learn.microsoft.com/en-us/advertising/campaign-management-service/adtype?view=bingads-13): AppInstall, DynamicSearch, ExpandedText, Hotel, Image, Product, ResponsiveAd, ResponsiveSearch, and Text.

Ad Groups and Ads are child streams of Campaigns, so ad groups and ads in a campaign of an unrequested type aren't synced either. Before version 3.0.20, the connector didn't request App, Hotel, or ObjectiveBased campaigns or Hotel ads, so those records and their ad groups and ads were missing. Run a sync after upgrading to pick them up.

### Troubleshooting

#### Re-authentication errors

The connector authenticates with a refresh token issued by [Microsoft Entra ID](https://learn.microsoft.com/en-us/entra/identity-platform/refresh-tokens). Entra can invalidate this token before its 90-day lifetime ends. When the connector can't refresh its access token for one of the following reasons, the sync fails with a message that names the cause.

| Entra error code | Cause | How to avoid a recurrence |
| :--------------- | :---- | :------------------------ |
| `AADSTS50078` | The tenant's multi-factor authentication (MFA) policy requires a new MFA sign-in. | This can recur on a fixed schedule set by the tenant's MFA session settings, such as **remember multi-factor authentication on trusted devices**. Ask your Entra administrator about these settings. |
| `AADSTS70043` | A Conditional Access sign-in frequency policy expired the refresh token. | Your Entra administrator sets how often users must sign in again. |
| `AADSTS700082` | The refresh token expired after a period of inactivity. | Keep the connection syncing regularly. |
| `AADSTS50173` | Entra revoked the grant, typically because the authorizing user's password was changed or reset. | None. Re-authenticate after each password change or reset. |

To restore syncs, re-authenticate the source:

<!-- env:cloud -->
- **Airbyte Cloud**: Open the source's settings, click **Re-authenticate**, sign in, and save the source.
<!-- /env:cloud -->
<!-- env:oss -->
- **Airbyte Open Source**: [Get a new refresh token](https://learn.microsoft.com/en-us/advertising/guides/authentication-oauth-get-tokens?view=bingads-13), enter it in the source's **Refresh Token** field, and save the source.
<!-- /env:oss -->

#### Account authorization errors

If the Microsoft Advertising user you authenticated with can't access an account in a report request, Microsoft returns error code `2003` ([`AccountNotAuthorized`](https://learn.microsoft.com/en-us/advertising/guides/operation-error-codes?view=bingads-13)). Starting with version 3.0.25, report streams, including custom reports, fail immediately with a configuration error that names this cause. Earlier versions retried the request and then failed with a generic `One or more async jobs failed after exhausting all retry attempts` error.

To fix this error, either give the authenticating user access to the account in Microsoft Advertising, or use **Account Names Predicates** to exclude accounts that user can't access.

#### Other issues

- Check out common troubleshooting issues for the Bing Ads source connector on the [Airbyte Forum](https://github.com/airbytehq/airbyte/discussions).

</details>

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| :------------ | :----------- | :--------------------------------------------------------------------------------------------------------------------------------- | :----------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 3.0.27 | 2026-12-07 | [PRNUMBER](https://github.com/airbytehq/airbyte/pull/PRNUMBER) | Serialize custom report values in component mappings and validate custom report fields |
| 3.0.26 | 2026-11-17 | [93079](https://github.com/airbytehq/airbyte/pull/93079) | Update dependencies |
| 3.0.25 | 2026-11-16 | [79187](https://github.com/airbytehq/airbyte/pull/79187) | Fail report streams with a clear config error when the authenticated user lacks access to an account (Bing Ads error 2003), instead of a generic async job failure |
| 3.0.24 | 2026-11-16 | [92762](https://github.com/airbytehq/airbyte/pull/92762) | Prevent bulk sync failures when saved timestamps approach the 30-day limit. |
| 3.0.23 | 2026-11-11 | [91310](https://github.com/airbytehq/airbyte/pull/91310) | Declare the refreshed `access_token` and `token_expiry_date` as hidden spec fields so the access token is masked |
| 3.0.22 | 2026-11-10 | [91361](https://github.com/airbytehq/airbyte/pull/91361) | Update dependencies |
| 3.0.21 | 2026-11-03 | [88968](https://github.com/airbytehq/airbyte/pull/88968) | Add actionable messages for Microsoft Entra refresh token errors |
| 3.0.20 | 2026-11-03 | [89720](https://github.com/airbytehq/airbyte/pull/89720) | Sync App, Hotel and Objective-based campaigns (and their ad groups and ads), which were previously skipped |
| 3.0.19 | 2026-11-03 | [90478](https://github.com/airbytehq/airbyte/pull/90478) | Update dependencies |
| 3.0.18 | 2026-11-03 | [89620](https://github.com/airbytehq/airbyte/pull/89620) | Apply lookback only to report streams to avoid unnecessary full downloads of bulk entities |
| 3.0.17 | 2026-10-27 | [89793](https://github.com/airbytehq/airbyte/pull/89793) | Update dependencies |
| 3.0.16 | 2026-10-22 | [89609](https://github.com/airbytehq/airbyte/pull/89609) | Classify expired file download URL errors as transient with a clearer error message |
| 3.0.15 | 2026-10-20 | [89107](https://github.com/airbytehq/airbyte/pull/89107) | Update dependencies |
| 3.0.14 | 2026-10-13 | [88521](https://github.com/airbytehq/airbyte/pull/88521) | Update dependencies |
| 3.0.13 | 2026-10-06 | [87771](https://github.com/airbytehq/airbyte/pull/87771) | Update dependencies |
| 3.0.12 | 2026-09-29 | [87061](https://github.com/airbytehq/airbyte/pull/87061) | Update dependencies |
| 3.0.11 | 2026-09-22 | [86541](https://github.com/airbytehq/airbyte/pull/86541) | Update dependencies |
| 3.0.10 | 2026-09-15 | [85943](https://github.com/airbytehq/airbyte/pull/85943) | Update dependencies |
| 3.0.9 | 2026-09-08 | [85411](https://github.com/airbytehq/airbyte/pull/85411) | Update dependencies |
| 3.0.8 | 2026-08-18 | [84507](https://github.com/airbytehq/airbyte/pull/84507) | Update dependencies |
| 3.0.7 | 2026-08-11 | [83859](https://github.com/airbytehq/airbyte/pull/83859) | Update dependencies |
| 3.0.6 | 2026-07-28 | [83194](https://github.com/airbytehq/airbyte/pull/83194) | Update to CDK 7.23.8 (fixes AirbyteCustomCodeNotPermittedError for bundled custom components) and remove the temporary Cloud version override |
| 3.0.5 | 2026-07-28 | [1082](https://github.com/airbytehq/airbyte-python-cdk/issues/1082) | Roll Cloud back to 3.0.3 — 3.0.4 is built on SDM 7.23.7, which breaks bundled custom components |
| 3.0.4 | 2026-07-28 | [82806](https://github.com/airbytehq/airbyte/pull/82806) | Update dependencies |
| 3.0.3 | 2026-07-21 | [82339](https://github.com/airbytehq/airbyte/pull/82339) | Update dependencies |
| 3.0.2 | 2026-07-14 | [77143](https://github.com/airbytehq/airbyte/pull/77143) | Update dependencies |
| 3.0.1 | 2026-07-08 | [79625](https://github.com/airbytehq/airbyte/pull/79625) | Add refresh_token_updater to persist rotated Microsoft OAuth refresh tokens; remove non-standard OAuth refresh params |
| 3.0.0 | 2026-06-17 | [78031](https://github.com/airbytehq/airbyte/pull/78031) | Breaking: include every attribute (dimension) column in the primary keys of all report streams to prevent silent row collapse at the destination during incremental append+dedup. A stream reset is required for the affected report streams after upgrading. |
| 2.23.17 | 2026-05-29 | [78518](https://github.com/airbytehq/airbyte/pull/78518) | Add num_workers config for user-adjustable concurrency |
| 2.23.17-rc.2 | 2026-05-26 | [78438](https://github.com/airbytehq/airbyte/pull/78438) | Revert concurrency to 10, add num_workers config and HTTP API budget |
| 2.23.17-rc.1 | 2026-05-26 | [78438](https://github.com/airbytehq/airbyte/pull/78438) | Enable progressive rollout for concurrency tuning |
| 2.23.16 | 2026-04-21 | [76515](https://github.com/airbytehq/airbyte/pull/76515) | Update dependencies |
| 2.23.15 | 2026-04-08 | [76165](https://github.com/airbytehq/airbyte/pull/76165) | Promote 2.23.15-rc.3 to GA — fixes SAS token expiry during report downloads |
| 2.23.15-rc.3 | 2026-04-07 | [76053](https://github.com/airbytehq/airbyte/pull/76053) | Fix SAS token expiry during report downloads by re-polling for fresh URL before each download |
| 2.23.15-rc.2 | 2026-03-30 | [74885](https://github.com/airbytehq/airbyte/pull/74885) | Fix OOM on large report downloads by using streaming ZIP decoder and reducing concurrency |
| 2.23.15-rc.1 | 2026-03-12 | [74745](https://github.com/airbytehq/airbyte/pull/74745) | Increase default concurrency from 2 to 40 to test rate limit behavior |
| 2.23.14 | 2026-03-10 | [74483](https://github.com/airbytehq/airbyte/pull/74483) | Update dependencies |
| 2.23.13 | 2026-03-03 | [73654](https://github.com/airbytehq/airbyte/pull/73654) | Use streaming decompression in BingAdsGzipCsvDecoder to prevent OOM on large accounts |
| 2.23.12 | 2026-03-03 | [73829](https://github.com/airbytehq/airbyte/pull/73829) | Update dependencies |
| 2.23.11 | 2026-02-17 | [69578](https://github.com/airbytehq/airbyte/pull/69578) | Update dependencies |
| 2.23.10 | 2026-02-05 | [72264](https://github.com/airbytehq/airbyte/pull/72264) | Update CDK version from 7.4.1 to 7.6.5 |
| 2.23.9 | 2025-10-29 | [68883](https://github.com/airbytehq/airbyte/pull/68883) | Update dependencies |
| 2.23.8 | 2025-10-21 | [68406](https://github.com/airbytehq/airbyte/pull/68406) | Update dependencies |
| 2.23.7 | 2025-10-14 | [68008](https://github.com/airbytehq/airbyte/pull/68008) | Update dependencies |
| 2.23.6 | 2025-10-07 | [67170](https://github.com/airbytehq/airbyte/pull/67170) | Update dependencies |
| 2.23.5 | 2025-09-30 | [66038](https://github.com/airbytehq/airbyte/pull/66038) | Update dependencies |
| 2.23.4 | 2025-09-16 | [66234](https://github.com/airbytehq/airbyte/pull/66234) | Promoting release candidate 2.23.4-rc.1 to a main version. |
| 2.23.4-rc.1 | 2025-09-10 | [65894](https://github.com/airbytehq/airbyte/pull/65894) | Fix Custom Report Names - Add Option to Disable camel_case_to_snake_case |
| 2.23.3 | 2025-09-10 | [65995](https://github.com/airbytehq/airbyte/pull/65995) | Update to CDK v7 |
| 2.23.2 | 2025-08-16 | [64952](https://github.com/airbytehq/airbyte/pull/64952) | Always decompress bulk download response |
| 2.23.1 | 2025-07-26 | [60669](https://github.com/airbytehq/airbyte/pull/60669) | Update dependencies |
| 2.23.0 | 2025-07-09 | [62872](https://github.com/airbytehq/airbyte/pull/62872) | Promoting release candidate 2.23.0-rc.1 to a main version. |
| 2.23.0-rc.1 | 2025-07-07 | [62520](https://github.com/airbytehq/airbyte/pull/62520) | Migrate Source Bing Ads to manifest-only |
| 2.22.0 | 2025-07-02 | [62087](https://github.com/airbytehq/airbyte/pull/62087) | Migrate custom report streams to manifest |
| 2.21.0 | 2025-06-26 | [62079](https://github.com/airbytehq/airbyte/pull/62079) | Migrate `search_query_performance_report` and `product_search_query_performance_report` streams to manifest |
| 2.20.0 | 2025-06-26 | [62060](https://github.com/airbytehq/airbyte/pull/62060) | Migrate `budget_summary_report` stream to manifest, refactor `ad_performance_report` and `account_performance_report` to use dynamic definition |
| 2.19.0 | 2025-06-25 | [62073](https://github.com/airbytehq/airbyte/pull/62073) | Migrate `audience_peformance_report`, `goals_and_funnels_report`, `account_impression_performance_report` and `user_location_performance_report` streams to manifest |
| 2.18.0 | 2025-06-25 | [62013](https://github.com/airbytehq/airbyte/pull/62013) | Migrate `product_dimension_performance_report`, `ad_group_impression_performance_report` and `campaign_impression_performance_report` streams to manifest |
| 2.17.0 | 2025-06-25 | [61719](https://github.com/airbytehq/airbyte/pull/61719) | Migrate `keywords`, `keyword_labels`, `campaign_labels` and `budget` streams to manifest |
| 2.16.0 | 2025-06-24 | [61725](https://github.com/airbytehq/airbyte/pull/61725) | Migrate `keyword_performance_report` and `geographic_performance_report` streams to manifest |
| 2.15.0 | 2025-06-23 | [61675](https://github.com/airbytehq/airbyte/pull/61675) | Migrate `ad_group_performance_report` streams to manifest |
| 2.14.0 | 2025-06-18 | [61693](https://github.com/airbytehq/airbyte/pull/61693) | Migrate `ad_group_labels`, `app_install_ad_labels`, and `app_install_ads` streams to manifest |
| 2.13.0 | 2025-06-16 | [61495](https://github.com/airbytehq/airbyte/pull/61495) | Migrate `campaign_performance_report` and `age_gender_audience_report` streams to manifest |
| 2.12.0 | 2025-06-12 | [61578](https://github.com/airbytehq/airbyte/pull/61578) | Promoting release candidate 2.12.0-rc.1 to a main version. |
| 2.12.0-rc.1 | 2025-06-12 | [60947](https://github.com/airbytehq/airbyte/pull/60947) | Migrate `ads` and `ad_groups` streams to manifest |
| 2.11.0 | 2025-06-10 | [61517](https://github.com/airbytehq/airbyte/pull/61517) | Promoting release candidate 2.11.0-rc.1 to a main version. |
| 2.11.0-rc.1 | 2025-06-09 | [61325](https://github.com/airbytehq/airbyte/pull/61325) | Migrate `account_performance_report` streams and `labels` stream to manifest |
| 2.10.0 | 2025-06-02 | [61329](https://github.com/airbytehq/airbyte/pull/61329) | Promoting release candidate 2.10.0-rc.1 to a main version. |
| 2.10.0-rc.1 | 2025-06-01 | [59750](https://github.com/airbytehq/airbyte/pull/59750) | Migrate `ad_performance_reports` and `campaigns` streams to manifest |
| 2.9.4 | 2025-05-29 | [60909](https://github.com/airbytehq/airbyte/pull/60909) | Remove account records if duplicated caused by predicate |
| 2.9.3 | 2025-05-28 | [60929](https://github.com/airbytehq/airbyte/pull/60929) | Fix duplicated slices/jobs when reports_start_date is not set |
| 2.9.2 | 2025-05-22 | [60832](https://github.com/airbytehq/airbyte/pull/60832) | Fix handling of account_names predicate in declarative stream |
| 2.9.1 | 2025-05-10 | [54233](https://github.com/airbytehq/airbyte/pull/54233) | Update dependencies |
| 2.9.0 | 2025-05-07 | [59719](https://github.com/airbytehq/airbyte/pull/59719) | Promoting release candidate 2.9.0-rc.1 to a main version. |
| 2.9.0-rc.1 | 2025-05-06 | [59136](https://github.com/airbytehq/airbyte/pull/59136) | Bump CDK v6 and migrate Accounts stream to low-code |
| 2.8.13 | 2025-02-15 | [53882](https://github.com/airbytehq/airbyte/pull/53882) | Update dependencies |
| 2.8.12 | 2025-02-01 | [52930](https://github.com/airbytehq/airbyte/pull/52930) | Update dependencies |
| 2.8.11 | 2025-01-25 | [52198](https://github.com/airbytehq/airbyte/pull/52198) | Update dependencies |
| 2.8.10 | 2025-01-18 | [51735](https://github.com/airbytehq/airbyte/pull/51735) | Update dependencies |
| 2.8.9 | 2025-01-11 | [51230](https://github.com/airbytehq/airbyte/pull/51230) | Update dependencies |
| 2.8.8 | 2025-01-04 | [50905](https://github.com/airbytehq/airbyte/pull/50905) | Update dependencies |
| 2.8.7 | 2024-12-28 | [50443](https://github.com/airbytehq/airbyte/pull/50443) | Update dependencies |
| 2.8.6 | 2024-12-21 | [50181](https://github.com/airbytehq/airbyte/pull/50181) | Update dependencies |
| 2.8.5 | 2024-12-14 | [49283](https://github.com/airbytehq/airbyte/pull/49283) | Update dependencies |
| 2.8.4 | 2024-11-25 | [48650](https://github.com/airbytehq/airbyte/pull/48650) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 2.8.3 | 2024-11-04 | [48169](https://github.com/airbytehq/airbyte/pull/48169) | Update dependencies |
| 2.8.2 | 2024-10-29 | [47850](https://github.com/airbytehq/airbyte/pull/47850) | Update dependencies |
| 2.8.1 | 2024-10-28 | [47093](https://github.com/airbytehq/airbyte/pull/47093) | Update dependencies |
| 2.8.0 | 2024-10-21 | [46991](https://github.com/airbytehq/airbyte/pull/46991) | Update CDK to v5 |
| 2.7.9 | 2024-10-12 | [46847](https://github.com/airbytehq/airbyte/pull/46847) | Update dependencies |
| 2.7.8 | 2024-10-05 | [46504](https://github.com/airbytehq/airbyte/pull/46504) | Update dependencies |
| 2.7.7 | 2024-09-28 | [46151](https://github.com/airbytehq/airbyte/pull/46151) | Update dependencies |
| 2.7.6 | 2024-09-21 | [45512](https://github.com/airbytehq/airbyte/pull/45512) | Update dependencies |
| 2.7.5 | 2024-09-07 | [45246](https://github.com/airbytehq/airbyte/pull/45246) | Update dependencies |
| 2.7.4 | 2024-08-31 | [44276](https://github.com/airbytehq/airbyte/pull/44276) | Update dependencies |
| 2.7.3 | 2024-08-12 | [43742](https://github.com/airbytehq/airbyte/pull/43742) | Update dependencies |
| 2.7.2 | 2024-08-10 | [43591](https://github.com/airbytehq/airbyte/pull/43591) | Update dependencies |
| 2.7.1 | 2024-08-03 | [43245](https://github.com/airbytehq/airbyte/pull/43245) | Update dependencies |
| 2.7.0 | 2024-07-31 | [42548](https://github.com/airbytehq/airbyte/pull/42548) | Migrate to CDK v4.1.0 |
| 2.6.12 | 2024-07-27 | [42812](https://github.com/airbytehq/airbyte/pull/42812) | Update dependencies |
| 2.6.11 | 2024-07-20 | [42360](https://github.com/airbytehq/airbyte/pull/42360) | Update dependencies |
| 2.6.10 | 2024-07-13 | [41875](https://github.com/airbytehq/airbyte/pull/41875) | Update dependencies |
| 2.6.9 | 2024-07-10 | [41383](https://github.com/airbytehq/airbyte/pull/41383) | Update dependencies |
| 2.6.8 | 2024-07-09 | [41314](https://github.com/airbytehq/airbyte/pull/41314) | Update dependencies |
| 2.6.7 | 2024-07-06 | [40906](https://github.com/airbytehq/airbyte/pull/40906) | Update dependencies |
| 2.6.6 | 2024-07-05 | [34966](https://github.com/airbytehq/airbyte/pull/34966) | Add support for Performance Max campaigns. |
| 2.6.5 | 2024-06-27 | [40585](https://github.com/airbytehq/airbyte/pull/40585) | Replaced deprecated AirbyteLogger with logging.Logger |
| 2.6.4 | 2024-06-25 | [40457](https://github.com/airbytehq/airbyte/pull/40457) | Update dependencies |
| 2.6.3 | 2024-06-22 | [40006](https://github.com/airbytehq/airbyte/pull/40006) | Update dependencies |
| 2.6.2 | 2024-06-06 | [39177](https://github.com/airbytehq/airbyte/pull/39177) | [autopull] Upgrade base image to v1.2.2 |
| 2.6.1 | 2024-05-02 | [36632](https://github.com/airbytehq/airbyte/pull/36632) | Schema descriptions |
| 2.6.0 | 2024-04-25 | [35878](https://github.com/airbytehq/airbyte/pull/35878) | Add missing fields in keyword_performance_report |
| 2.5.0 | 2024-03-21 | [35891](https://github.com/airbytehq/airbyte/pull/35891) | Accounts stream: add TaxCertificate field to schema |
| 2.4.0 | 2024-03-19 | [36267](https://github.com/airbytehq/airbyte/pull/36267) | Pin airbyte-cdk version to `^0` |
| 2.3.0 | 2024-03-05 | [35812](https://github.com/airbytehq/airbyte/pull/35812) | New streams: Audience Performance Report, Goals And Funnels Report, Product Dimension Performance Report. |
| 2.2.0 | 2024-02-13 | [35201](https://github.com/airbytehq/airbyte/pull/35201) | New streams: Budget and Product Dimension Performance. |
| 2.1.4 | 2024-02-12 | [35179](https://github.com/airbytehq/airbyte/pull/35179) | Manage dependencies with Poetry |
| 2.1.3 | 2024-01-31 | [34712](https://github.com/airbytehq/airbyte/pull/34712) | Fix duplicated records for report-based streams |
| 2.1.2 | 2024-01-09 | [34045](https://github.com/airbytehq/airbyte/pull/34045) | Speed up record transformation |
| 2.1.1 | 2023-12-15 | [33500](https://github.com/airbytehq/airbyte/pull/33500) | Fix state setter when state was provided |
| 2.1.0 | 2023-12-05 | [33095](https://github.com/airbytehq/airbyte/pull/33095) | Add account filtering |
| 2.0.1 | 2023-11-16 | [32597](https://github.com/airbytehq/airbyte/pull/32597) | Fix start date parsing from stream state |
| 2.0.0 | 2023-11-07 | [31995](https://github.com/airbytehq/airbyte/pull/31995) | Schema update for Accounts, Campaigns and Search Query Performance Report streams. Convert `date` and `date-time` fields to standard `RFC3339` |
| 1.13.0 | 2023-11-13 | [32306](https://github.com/airbytehq/airbyte/pull/32306) | Add Custom reports and decrease backoff max tries number |
| 1.12.1 | 2023-11-10 | [32422](https://github.com/airbytehq/airbyte/pull/32422) | Normalize numeric values in reports |
| 1.12.0 | 2023-11-09 | [32340](https://github.com/airbytehq/airbyte/pull/32340) | Remove default start date in favor of Time Period - Last Year and This Year, if start date is not provided |
| 1.11.0 | 2023-11-06 | [32201](https://github.com/airbytehq/airbyte/pull/32201) | Skip broken CSV report files |
| 1.10.0 | 2023-11-06 | [32148](https://github.com/airbytehq/airbyte/pull/32148) | Add new fields to stream Ads: "BusinessName", "CallToAction", "Headline", "Images", "Videos", "Text" |
| 1.9.0 | 2023-11-03 | [32131](https://github.com/airbytehq/airbyte/pull/32131) | Add "CampaignId", "AccountId", "CustomerId" fields to Ad Groups, Ads and Campaigns streams. |
| 1.8.0 | 2023-11-02 | [32059](https://github.com/airbytehq/airbyte/pull/32059) | Add new streams `CampaignImpressionPerformanceReport` (daily, hourly, weekly, monthly) |
| 1.7.1 | 2023-11-02 | [32088](https://github.com/airbytehq/airbyte/pull/32088) | Raise config error when user does not have accounts |
| 1.7.0 | 2023-11-01 | [32027](https://github.com/airbytehq/airbyte/pull/32027) | Add new streams `AdGroupImpressionPerformanceReport` |
| 1.6.0 | 2023-10-31 | [32008](https://github.com/airbytehq/airbyte/pull/32008) | Add new streams `Keywords` |
| 1.5.0 | 2023-10-30 | [31952](https://github.com/airbytehq/airbyte/pull/31952) | Add new streams `Labels`, `App install ads`, `Keyword Labels`, `Campaign Labels`, `App Install Ad Labels`, `Ad Group Labels` |
| 1.4.0 | 2023-10-27 | [31885](https://github.com/airbytehq/airbyte/pull/31885) | Add new stream: `AccountImpressionPerformanceReport` (daily, hourly, weekly, monthly) |
| 1.3.0 | 2023-10-26 | [31837](https://github.com/airbytehq/airbyte/pull/31837) | Add new stream: `UserLocationPerformanceReport` (daily, hourly, weekly, monthly) |
| 1.2.0 | 2023-10-24 | [31783](https://github.com/airbytehq/airbyte/pull/31783) | Add new stream: `SearchQueryPerformanceReport` (daily, hourly, weekly, monthly) |
| 1.1.0 | 2023-10-24 | [31712](https://github.com/airbytehq/airbyte/pull/31712) | Add new stream: `AgeGenderAudienceReport` (daily, hourly, weekly, monthly) |
| 1.0.2 | 2023-10-19 | [31599](https://github.com/airbytehq/airbyte/pull/31599) | Base image migration: remove Dockerfile and use the python-connector-base image |
| 1.0.1 | 2023-10-16 | [31432](https://github.com/airbytehq/airbyte/pull/31432) | Remove primary keys from the geographic performance reports - complete what was missed in version 1.0.0 |
| 1.0.0 | 2023-10-11 | [31277](https://github.com/airbytehq/airbyte/pull/31277) | Remove primary keys from the geographic performance reports |
| 0.2.3 | 2023-09-28 | [30834](https://github.com/airbytehq/airbyte/pull/30834) | Wrap auth error with the config error |
| 0.2.2 | 2023-09-27 | [30791](https://github.com/airbytehq/airbyte/pull/30791) | Fix missing fields for geographic performance reports |
| 0.2.1 | 2023-09-04 | [30128](https://github.com/airbytehq/airbyte/pull/30128) | Add increasing download timeout if ReportingDownloadException occurs |
| 0.2.0 | 2023-08-17 | [27619](https://github.com/airbytehq/airbyte/pull/27619) | Add Geographic Performance Report |
| 0.1.24 | 2023-06-22 | [27619](https://github.com/airbytehq/airbyte/pull/27619) | Retry request after facing temporary name resolution error |
| 0.1.23 | 2023-05-11 | [25996](https://github.com/airbytehq/airbyte/pull/25996) | Implement a retry logic if SSL certificate validation fails |
| 0.1.22 | 2023-05-08 | [24223](https://github.com/airbytehq/airbyte/pull/24223) | Add CampaignLabels report column in campaign performance report |
| 0.1.21 | 2023-04-28 | [25668](https://github.com/airbytehq/airbyte/pull/25668) | Add undeclared fields to accounts, campaigns, campaign_performance_report, keyword_performance_report and account_performance_report streams |
| 0.1.20 | 2023-03-09 | [23663](https://github.com/airbytehq/airbyte/pull/23663) | Add lookback window for performance reports in incremental mode |
| 0.1.19 | 2023-03-08 | [23868](https://github.com/airbytehq/airbyte/pull/23868) | Add dimensional-type columns for reports |
| 0.1.18 | 2023-01-30 | [22073](https://github.com/airbytehq/airbyte/pull/22073) | Fix null values in the `Keyword` column of `keyword_performance_report` streams |
| 0.1.17 | 2022-12-10 | [20005](https://github.com/airbytehq/airbyte/pull/20005) | Add `Keyword` to `keyword_performance_report` stream |
| 0.1.16 | 2022-10-12 | [17873](https://github.com/airbytehq/airbyte/pull/17873) | Fix: added missing campaign types in (Audience, Shopping and DynamicSearchAds) in campaigns stream |
| 0.1.15 | 2022-10-03 | [17505](https://github.com/airbytehq/airbyte/pull/17505) | Fix: limit cache size for ServiceClient instances |
| 0.1.14 | 2022-09-29 | [17403](https://github.com/airbytehq/airbyte/pull/17403) | Fix: limit cache size for ReportingServiceManager instances |
| 0.1.13 | 2022-09-29 | [17386](https://github.com/airbytehq/airbyte/pull/17386) | Migrate to per-stream states |
| 0.1.12 | 2022-09-05 | [16335](https://github.com/airbytehq/airbyte/pull/16335) | Added backoff for socket.timeout |
| 0.1.11      | 2022-08-25 | [15684](https://github.com/airbytehq/airbyte/pull/15684) (published in [15987](https://github.com/airbytehq/airbyte/pull/15987)) | Fixed log messages being unreadable                                                                                                                                    |
| 0.1.10      | 2022-08-12 | [15602](https://github.com/airbytehq/airbyte/pull/15602)                                                                         | Fixed bug caused Hourly Reports to crash due to invalid fields set                                                                                                     |
| 0.1.9       | 2022-08-02 | [14862](https://github.com/airbytehq/airbyte/pull/14862)                                                                         | Added missing columns                                                                                                                                                  |
| 0.1.8       | 2022-06-15 | [13801](https://github.com/airbytehq/airbyte/pull/13801)                                                                         | All reports `hourly/daily/weekly/monthly` will be generated by default, these options are removed from input configuration                                             |
| 0.1.7       | 2022-05-17 | [12937](https://github.com/airbytehq/airbyte/pull/12937)                                                                         | Added OAuth2.0 authentication method, removed `redirect_uri` from input configuration                                                                                  |
| 0.1.6       | 2022-04-30 | [12500](https://github.com/airbytehq/airbyte/pull/12500)                                                                         | Improve input configuration copy                                                                                                                                       |
| 0.1.5       | 2022-01-01 | [11652](https://github.com/airbytehq/airbyte/pull/11652)                                                                         | Rebump attempt after DockerHub failure at registring the 0.1.4                                                                                                         |
| 0.1.4       | 2022-03-22 | [11311](https://github.com/airbytehq/airbyte/pull/11311)                                                                         | Added optional Redirect URI & Tenant ID to spec                                                                                                                        |
| 0.1.3       | 2022-01-14 | [9510](https://github.com/airbytehq/airbyte/pull/9510)                                                                           | Fixed broken dependency that blocked connector's operations                                                                                                            |
| 0.1.2       | 2021-12-14 | [8429](https://github.com/airbytehq/airbyte/pull/8429)                                                                           | Update titles and descriptions                                                                                                                                         |
| 0.1.1       | 2021-08-31 | [5750](https://github.com/airbytehq/airbyte/pull/5750)                                                                           | Added reporting streams                                                                                                                                                |
| 0.1.0       | 2021-07-22 | [4911](https://github.com/airbytehq/airbyte/pull/4911)                                                                           | Initial release supported core streams \(Accounts, Campaigns, Ads, AdGroups\)                                                                                          |

</details>

</HideInUI>
