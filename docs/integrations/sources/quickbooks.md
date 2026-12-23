# QuickBooks

This page contains the setup guide and reference information for the QuickBooks Source connector.

## Prerequisites

- An [Intuit QuickBooks Online account](https://quickbooks.intuit.com/global/). You need [administrator permissions](https://help.developer.intuit.com/s/article/Common-Authentication-and-Authorization-OAuth2-0-errors) for the company to authorize an app.
- **Start Date** (optional): the initial lower bound for incremental streams, as a UTC timestamp in the form `YYYY-MM-DDTHH:MM:SSZ`, such as `2026-01-01T00:00:00Z`. Offsets and fractional seconds aren't accepted. The connector filters on the record's last updated time, not its transaction date. This setting doesn't filter `company_info` or `preferences`. If you leave it empty, the connector sets it to 1 year before its first run and saves that date to the configuration.

The connector offers two authentication options:

- **Use the Airbyte OAuth App** (Airbyte Cloud): sign in to QuickBooks and authorize Airbyte's app. Airbyte supplies the app credentials and captures the refresh token and Realm ID for you. This option supports production companies only.
- **Use your own Intuit app**: use this option on Airbyte Open Source, or to replicate a sandbox company. It requires:
  - An [Intuit Developer account](https://developer.intuit.com/app/developer/qbo/docs/get-started) with an app created.
  - **Client ID** and **Client Secret**: the credentials that identify your app. Obtain them from **Keys & OAuth** on the app profile under **My Apps** on the developer site. There are separate development and production versions of these keys.
  - **Refresh Token**: the OAuth 2.0 token the connector exchanges for access tokens. Generate one with Intuit's [OAuth 2.0 playground](https://developer.intuit.com/app/developer/qbo/docs/develop/authentication-and-authorization/oauth-2.0-playground). Select the `com.intuit.quickbooks.accounting` scope when you authorize. The connector obtains the access token from the refresh token and maintains it for you.
  - **Realm ID**: the [Company ID](https://developer.intuit.com/app/developer/qbo/docs/learn/learn-basic-field-definitions#realm-id) of the company you want to replicate. The OAuth 2.0 playground shows it after you authorize.
  - **Sandbox** (required, off by default): turn this on only to replicate a sandbox (test) company from your Intuit Developer account with your app's development keys. Leave it off for a production company, which uses your app's production keys.

## Setup guide

### Step 1: Set up QuickBooks for your own Intuit app

For **Use the Airbyte OAuth App** on Airbyte Cloud, skip this step.

1. Create an [Intuit Developer account](https://developer.intuit.com/app/developer/qbo/docs/get-started)
2. Create an application
3. Obtain credentials. The easiest way to get these credentials is by using Intuit's [OAuth 2.0 playground](https://developer.intuit.com/app/developer/qbo/docs/develop/authentication-and-authorization/oauth-2.0-playground). The playground also shows the **Realm ID** of the company you authorize.

:::caution Refresh tokens rotate
Intuit issues a new refresh token roughly every 24 hours, and only the latest one keeps working. The connector stores each new token in the source configuration automatically, so don't share the same refresh token with another tool or a second Airbyte source. If you do, one of them stops working within a day and reports a rejected refresh token. Refresh tokens also expire after 100 days without use.
:::

### Step 2: Set up the QuickBooks connector in Airbyte

<!-- env:cloud -->

**For Airbyte Cloud:**

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. In the left navigation bar, click **Sources**. In the top-right corner, click **+ new source**.
3. On the source setup page, select **QuickBooks** from the Source type dropdown and enter a name for this connector.
4. Under **Authentication**, choose one of the options:
   - **Use the Airbyte OAuth App** — click **Authenticate your QuickBooks account** (production companies only).
   - **Use your own Intuit app** — enter the **Client ID**, **Client Secret**, **Refresh Token**, and **Realm ID** from your app. Leave **Sandbox** off unless you're syncing a sandbox company.
5. **Start date** (optional) - The earliest last-updated time to replicate. If empty, the connector uses 1 year before its first run.
6. **Page Size** (optional) - Records requested per query page (Intuit's `MAXRESULTS`). Accepts 1 to 1,000 and defaults to 1,000. Lower it only if large responses time out.
7. Click **Set up source**.

:::note
To sync a sandbox company, choose **Use your own Intuit app**, enter your app's development keys, and turn on **Sandbox** under that option. The Airbyte app can only access production companies.
:::

<!-- /env:cloud -->

<!-- env:oss -->

**For Airbyte Open Source:**

Under **Authentication**, choose **Use your own Intuit app**.

1. **Client ID** - The OAuth2.0 application ID
2. **Client Secret** - The OAuth2.0 application secret
3. **Refresh Token** - Refresh token used to get new access token every time the current one is expired
4. **Realm ID** - The Labeled [Company ID](https://developer.intuit.com/app/developer/qbo/docs/learn/learn-basic-field-definitions#realm-id) you'd like to replicate data for streams.
5. **Start date** (optional) - The earliest last-updated time to replicate. If empty, the connector uses 1 year before its first run.
6. **Sandbox** (required, off by default) - Turn on only to sync a sandbox company with your app's development keys. Leave it off for a production company.
7. **Page Size** (optional) - Records requested per query page (Intuit's `MAXRESULTS`). Accepts 1 to 1,000 and defaults to 1,000. Lower it only if large responses time out.
<!-- /env:oss -->

:::note
As of version 5.1.0, the connector changes a **Page Size** of exactly 200, the default before 5.1.0, to 1,000 at the start of every sync. To use a smaller page size, choose a value other than 200, such as 199.
:::

## Supported sync modes

The Quickbooks Source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

- [Full Refresh - Overwrite](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-overwrite/)
- [Full Refresh - Append](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-append)
- [Incremental - Append](https://docs.airbyte.com/understanding-airbyte/connections/incremental-append)
- [Incremental - Append + Deduped](https://docs.airbyte.com/understanding-airbyte/connections/incremental-append-deduped)

The `company_info` and `preferences` streams are single-row entities and support Full Refresh only; all other streams support Incremental sync.

Incremental streams use the record's `MetaData.LastUpdatedTime` as the cursor. The connector copies that value into a top-level `airbyte_cursor` field on each record.

Query windows depend on the stream:

- **Reference streams** (`accounts`, `classes`, `departments`, `employees`, `payment_methods`, `tax_agencies`, `tax_codes`, `tax_rates`, and `terms`) query from **Start Date**, or the saved cursor, to now in one window.
- **All other incremental streams** query in 365-day windows, including when resuming from saved state.

Each window is paginated using **Page Size**. The connector saves a stream's state only when a window finishes. If a sync fails partway through a window, the next sync reads that whole window again, which for the 365-day streams can mean re-reading up to a year of records. The `exchange_rates` stream returns one row per currency pair per day and can be very large if multi-currency is enabled.

## Supported Streams

This Source is capable of syncing the following [Streams](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/most-commonly-used/account):

- [Accounts](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/account)
- [Attachables](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/attachable)
- [BillPayments](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/billpayment)
- [Budgets](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/budget)
- [Bills](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/bill)
- [Classes](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/class)
- [CompanyInfo](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/companyinfo)
- [CreditCardPayments](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/creditcardpaymenttxn)
- [CreditMemos](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/creditmemo)
- [Customers](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/customer)
- [Departments](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/department)
- [Deposits](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/deposit)
- [Employees](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/employee)
- [Estimates](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/estimate)
- [ExchangeRates](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/exchangerate)
- [Invoices](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/invoice)
- [Items](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/item)
- [JournalEntries](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/journalentry)
- [Payments](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/payment)
- [PaymentMethods](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/paymentmethod)
- [Purchases](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/purchase)
- [Preferences](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/preferences)
- [PurchaseOrders](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/purchaseorder)
- [RefundReceipts](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/refundreceipt)
- [ReimburseCharges](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/reimbursecharge)
- [SalesReceipts](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/salesreceipt)
- [TaxAgencies](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/taxagency)
- [TaxCodes](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/taxcode)
- [TaxRates](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/taxrate)
- [Terms](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/term)
- [TimeActivities](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/timeactivity)
- [Transfers](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/transfer)
- [VendorCredits](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/vendorcredit)
- [Vendors](https://developer.intuit.com/app/developer/qbo/docs/api/accounting/all-entities/vendor)

## Data type map

| Integration Type | Airbyte Type | Notes |
| :--------------- | :----------- | :---- |
| `string`         | `string`     |       |
| `number`         | `number`     |       |
| `array`          | `array`      |       |
| `object`         | `object`     |       |

## Errors and troubleshooting

| What you see | What it means | What to do |
| :----------- | :------------ | :--------- |
| `Refresh token was rejected by the OAuth provider...` or `The QuickBooks OAuth grant is expired or revoked...` | Intuit invalidated the refresh token. The first message comes from Intuit's token endpoint (`invalid_grant`), the second from an API call answered with HTTP 401. Refresh tokens expire after 100 days of disuse, and are revoked if the app is disconnected in Intuit's **My Apps**. | For **Use the Airbyte OAuth App**, click **Authenticate your QuickBooks account** again in the source settings. For **Use your own Intuit app**, replace the refresh token. |
| `QuickBooks rejected the app credentials...` (fault code `3200`) | Wrong **Client ID**/**Client Secret**, or development keys used against production (or the reverse). | With **Use your own Intuit app**, re-copy both keys from the matching environment on the app's **Keys & OAuth** tab, and make sure **Sandbox** matches the keys. |
| `The QuickBooks user has not authorized this app for the configured company.` (fault code `3201`) | The company was never authorized for this app, or authorization was revoked. | Re-run the authorization flow for that company. |
| `The QuickBooks OAuth grant lacks the accounting scope...` (HTTP 403) | The grant is missing `com.intuit.quickbooks.accounting`. | Re-authorize with the accounting scope selected. |
| `QuickBooks does not recognize the configured Realm ID.` (HTTP 404) | The **Realm ID** does not exist in the environment being called, for example a sandbox realm used against production. | Correct the **Realm ID**. For a sandbox company, choose **Use your own Intuit app** with your app's development keys and turn on **Sandbox**. |
| Sync retries then fails with a throttling error | Intuit throttles requests per company (realm). The connector limits its own requests to 10 per second and 500 per minute, but other sources and tools can also consume the company's allowance. | Reduce concurrent syncs against the same company; the connector already retries with exponential backoff. |

**Deleted records.** The connector includes inactive records (`Active: false`) for `accounts`, `budgets`, `classes`, `customers`, `departments`, `employees`, `items`, `payment_methods`, `tax_codes`, `tax_rates`, `terms`, and `vendors`, using `Active IN (true, false)` in those queries. It doesn't replicate permanent deletions: it doesn't read Intuit's [change data capture endpoint](https://developer.intuit.com/app/developer/qbo/docs/learn/explore-the-quickbooks-online-api/change-data-capture). Permanently deleted records remain in the destination.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

> **Note:** Version 5.0.0 moved the authentication fields into the **Authentication** (`credentials`) section and removed the automatic config migration added in 4.2.0. Existing sources fail until you reconfigure them. See the [QuickBooks migration guide](/integrations/sources/quickbooks-migrations#upgrading-to-500).

<details>
  <summary>Expand to review</summary>

| Version       | Date         | Pull Request                                               | Subject                                                                                                                                                                                                                                                                                                                                                                                                  |
| ------------- | ------------ | ---------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 5.4.0 | 2026-11-04 | [91003](https://github.com/airbytehq/airbyte/pull/91003) | **Sandbox** is required for the own-app option (existing configs default to off); **Access Token** and **Token Expiry Date** are hidden because the connector maintains them; clarify when to turn on **Sandbox** |
| 5.3.0 | 2026-11-03 | [90869](https://github.com/airbytehq/airbyte/pull/90869) | Transaction and other non-reference incremental streams query in 365-day windows instead of 30-day windows, so syncs send far fewer requests |
| 5.2.0 | 2026-11-03 | [90868](https://github.com/airbytehq/airbyte/pull/90868) | Start Date is optional; if left empty, it's set to 1 year before the connector's first run and saved to the configuration |
| 5.1.2 | 2026-10-30 | [90260](https://github.com/airbytehq/airbyte/pull/90260) | Revert the 5.1.2-rc.1 change that read incremental streams in one query window once they had saved state; those streams use 30-day windows again. Reference streams (accounts, classes, departments, employees, payment methods, tax agencies, tax codes, tax rates, terms) still read their whole date range in one query window |
| 5.1.2-rc.1 | 2026-10-30 | [90226](https://github.com/airbytehq/airbyte/pull/90226) | Reference streams read their whole date range in one query window, and the other incremental streams use 30-day windows only on a first sync or in full-refresh mode, so syncs send far fewer requests |
| 5.1.1 | 2026-10-27 | [89393](https://github.com/airbytehq/airbyte/pull/89393) | Update dependencies |
| 5.1.0 | 2026-10-26 | [89764](https://github.com/airbytehq/airbyte/pull/89764) | Page Size now defaults to 1,000 and sources still set to the old default of 200 are migrated to 1,000; incremental streams no longer send an extra empty request after the last page of each window |
| 5.0.0 | 2026-10-14 | [88914](https://github.com/airbytehq/airbyte/pull/88914) | Breaking: authentication fields moved under `credentials`; existing sources fail until reconfigured — choose **Use the Airbyte OAuth App** and click Authenticate (production only), or **Use your own Intuit app** and re-enter credentials (required for sandbox) |
| 4.2.2 | 2026-10-13 | [88915](https://github.com/airbytehq/airbyte/pull/88915) | Pin Airbyte Cloud to 4.0.4 and disable progressive rollout while the 4.2.x OAuth credential override is fixed |
| 4.2.1 | 2026-10-13 | [78925](https://github.com/airbytehq/airbyte/pull/78925) | Update dependencies |
| 4.2.0 | 2026-09-24 | [85216](https://github.com/airbytehq/airbyte/pull/85216) | Certification: actionable error handling for Intuit fault codes and rejected refresh tokens, SDM 7.30.0 bump, rate-limit budget and stream concurrency, automatic migration of pre-4.0.0 nested credentials configs, Cloud OAuth via advanced_auth, a configurable Page Size, and six new streams (company_info, preferences, exchange_rates, reimburse_charges, attachables, credit_card_payments; first two full refresh) |
| 4.1.8 | 2025-05-24 | [60468](https://github.com/airbytehq/airbyte/pull/60468) | Update dependencies |
| 4.1.7 | 2025-05-10 | [60170](https://github.com/airbytehq/airbyte/pull/60170) | Update dependencies |
| 4.1.6 | 2025-05-03 | [59500](https://github.com/airbytehq/airbyte/pull/59500) | Update dependencies |
| 4.1.5 | 2025-04-27 | [58481](https://github.com/airbytehq/airbyte/pull/58481) | Update dependencies |
| 4.1.4 | 2025-04-12 | [57880](https://github.com/airbytehq/airbyte/pull/57880) | Update dependencies |
| 4.1.3 | 2025-04-05 | [57355](https://github.com/airbytehq/airbyte/pull/57355) | Update dependencies |
| 4.1.2 | 2025-03-29 | [56800](https://github.com/airbytehq/airbyte/pull/56800) | Update dependencies |
| 4.1.1 | 2025-03-22 | [56202](https://github.com/airbytehq/airbyte/pull/56202) | Update dependencies |
| 4.1.0 | 2025-03-14 | [55776](https://github.com/airbytehq/airbyte/pull/55776) | Promoting release candidate 4.1.0-rc.1 to a main version. |
| 4.1.0-rc.1 | 2025-03-10 | [55263](https://github.com/airbytehq/airbyte/pull/55263) | Migrate to manifest-only |
| 4.0.4 | 2025-03-08 | [55527](https://github.com/airbytehq/airbyte/pull/55527) | Update dependencies |
| 4.0.3 | 2025-03-01 | [55075](https://github.com/airbytehq/airbyte/pull/55075) | Update dependencies |
| 4.0.2 | 2025-02-23 | [54573](https://github.com/airbytehq/airbyte/pull/54573) | Update dependencies |
| 4.0.1 | 2025-02-15 | [46789](https://github.com/airbytehq/airbyte/pull/46789) | Update dependencies |
| 4.0.0 | 2025-01-18 | [51615](https://github.com/airbytehq/airbyte/pull/51615) | Remove nested credentials object from config to enable overwriting of new refresh token in config |
| 3.0.26 | 2024-11-01 | [48089](https://github.com/airbytehq/airbyte/pull/48089) | Promoting release candidate 3.0.26-rc.1 to a main version. |
| 3.0.26-rc.1 | 2024-09-10 | [44560](https://github.com/airbytehq/airbyte/pull/44560) | Replace Custom Components with Airbyte CDK features |
| 3.0.25 | 2024-10-05 | [46424](https://github.com/airbytehq/airbyte/pull/46424) | Update dependencies |
| 3.0.24 | 2024-09-28 | [46142](https://github.com/airbytehq/airbyte/pull/46142) | Update dependencies |
| 3.0.23 | 2024-09-21 | [45727](https://github.com/airbytehq/airbyte/pull/45727) | Update dependencies |
| 3.0.22 | 2024-09-14 | [45517](https://github.com/airbytehq/airbyte/pull/45517) | Update dependencies |
| 3.0.21 | 2024-09-07 | [45231](https://github.com/airbytehq/airbyte/pull/45231) | Update dependencies |
| 3.0.20 | 2024-08-31 | [44961](https://github.com/airbytehq/airbyte/pull/44961) | Update dependencies |
| 3.0.19 | 2024-08-24 | [44713](https://github.com/airbytehq/airbyte/pull/44713) | Update dependencies |
| 3.0.18 | 2024-08-17 | [44282](https://github.com/airbytehq/airbyte/pull/44282) | Update dependencies |
| 3.0.17 | 2024-08-12 | [43829](https://github.com/airbytehq/airbyte/pull/43829) | Update dependencies |
| 3.0.16 | 2024-08-10 | [43563](https://github.com/airbytehq/airbyte/pull/43563) | Update dependencies |
| 3.0.15 | 2024-08-03 | [43052](https://github.com/airbytehq/airbyte/pull/43052) | Update dependencies |
| 3.0.14 | 2024-07-27 | [42666](https://github.com/airbytehq/airbyte/pull/42666) | Update dependencies |
| 3.0.13 | 2024-07-20 | [42358](https://github.com/airbytehq/airbyte/pull/42358) | Update dependencies |
| 3.0.12 | 2024-07-13 | [41745](https://github.com/airbytehq/airbyte/pull/41745) | Update dependencies |
| 3.0.11 | 2024-07-10 | [41414](https://github.com/airbytehq/airbyte/pull/41414) | Update dependencies |
| 3.0.10 | 2024-07-10 | [41325](https://github.com/airbytehq/airbyte/pull/41325) | Update dependencies |
| 3.0.9 | 2024-07-09 | [40660](https://github.com/airbytehq/airbyte/pull/40660) | Fix configured catalog, inline schemas |
| 3.0.8 | 2024-07-06 | [40885](https://github.com/airbytehq/airbyte/pull/40885) | Update dependencies |
| 3.0.7 | 2024-06-25 | [40355](https://github.com/airbytehq/airbyte/pull/40355) | Update dependencies |
| 3.0.6 | 2024-06-22 | [39955](https://github.com/airbytehq/airbyte/pull/39955) | Update dependencies |
| 3.0.5 | 2024-06-06 | [39285](https://github.com/airbytehq/airbyte/pull/39285) | [autopull] Upgrade base image to v1.2.2 |
| 3.0.4 | 2024-05-21 | [38518](https://github.com/airbytehq/airbyte/pull/38518) | [autopull] base image + poetry + up_to_date |
| `3.0.3`       | 2024-03-22   | [36389](https://github.com/airbytehq/airbyte/pull/36389)   | Add refresh token updater and add missing properties to streams                                                                                                                                                                                                                                                                                                                                          |
| `3.0.2`       | 2024-02-20   | [32236](https://github.com/airbytehq/airbyte/pull/32236)   | Small typo in spec correction                                                                                                                                                                                                                                                                                                                                                                            |
| `3.0.1`       | 2023-11-06   | [32236](https://github.com/airbytehq/airbyte/pull/32236)   | Upgrade to `airbyte-cdk>=0.52.10` to resolve refresh token issues                                                                                                                                                                                                                                                                                                                                        |
| `3.0.0`       | 2023-09-26   | [30770](https://github.com/airbytehq/airbyte/pull/30770)   | Update schema to use `number` instead of `integer`                                                                                                                                                                                                                                                                                                                                                       |
| `2.0.5`       | 2023-09-26   | [30766](https://github.com/airbytehq/airbyte/pull/30766)   | Fix improperly named keyword argument                                                                                                                                                                                                                                                                                                                                                                    |
| `2.0.4`       | 2023-06-28   | [27803](https://github.com/airbytehq/airbyte/pull/27803)   | Update following state breaking changes                                                                                                                                                                                                                                                                                                                                                                  |
| `2.0.3`       | 2023-06-08   | [27148](https://github.com/airbytehq/airbyte/pull/27148)   | Update description and example values of a Start Date in spec.json                                                                                                                                                                                                                                                                                                                                       |
| `2.0.2`       | 2023-06-07   | [26722](https://github.com/airbytehq/airbyte/pull/27053)   | Update CDK version and adjust authenticator configuration                                                                                                                                                                                                                                                                                                                                                |
| `2.0.1`       | 2023-05-28   | [26722](https://github.com/airbytehq/airbyte/pull/26722)   | Change datatype for undisclosed amount field in payments                                                                                                                                                                                                                                                                                                                                                 |
| `2.0.0`       | 2023-04-11   | [25045](https://github.com/airbytehq/airbyte/pull/25045)   | Fix datetime format, disable OAuth button in cloud                                                                                                                                                                                                                                                                                                                                                       |
| `1.0.0`       | 2023-03-20   | [24324](https://github.com/airbytehq/airbyte/pull/24324)   | Migrate to Low-Code                                                                                                                                                                                                                                                                                                                                                                                      |
| `0.1.5`       | 2022-02-17   | [10346](https://github.com/airbytehq/airbyte/pull/10346)   | Update label `Quickbooks` -> `QuickBooks`                                                                                                                                                                                                                                                                                                                                                                |
| `0.1.4`       | 2021-12-20   | [8960](https://github.com/airbytehq/airbyte/pull/8960)     | Update connector fields title/description                                                                                                                                                                                                                                                                                                                                                                |
| `0.1.3`       | 2021-08-10   | [4986](https://github.com/airbytehq/airbyte/pull/4986)     | Using number data type for decimal fields instead string                                                                                                                                                                                                                                                                                                                                                 |
| `0.1.2`       | 2021-07-06   | [4539](https://github.com/airbytehq/airbyte/pull/4539)     | Add `AIRBYTE_ENTRYPOINT` for Kubernetes support                                                                                                                                                                                                                                                                                                                                                          |

</details>
