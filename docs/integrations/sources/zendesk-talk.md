# Zendesk Talk

## Prerequisites

- A Zendesk account on a plan that includes the [Zendesk Talk](https://www.zendesk.com/service/voice/) add-on
- Your Zendesk subdomain (for example, if your Zendesk URL is `https://mycompany.zendesk.com`, the subdomain is `mycompany`)
- OAuth 2.0 credentials. In Airbyte Cloud, you authenticate from the Airbyte UI. In self-managed Airbyte, you need a Zendesk OAuth client with a client ID and client secret.

The setup form offers **OAuth2.0** and, for sources whose configuration you manage outside Airbyte, **OAuth2.0 Client Credentials**. See [Authenticate with OAuth client credentials](#authenticate-with-oauth-client-credentials). Sources that already use an API token or legacy OAuth keep working. See [Existing sources that use an API token or legacy OAuth](#existing-sources-that-use-an-api-token-or-legacy-oauth).

## Setup guide

### Step 1: Set up Zendesk

<!-- env:oss -->

Register an OAuth client in your Zendesk Admin Center under **Apps and integrations > APIs > OAuth Clients**, and note the client's unique identifier and secret. In the client's **Redirect URLs**, add the redirect URL that the Airbyte setup form shows under **Authentication**. It's your Airbyte URL followed by `/auth_flow`. For details, see [Using OAuth authentication with your application](https://support.zendesk.com/hc/en-us/articles/4408845965210-Using-OAuth-authentication-with-your-application) in the Zendesk documentation.

:::caution
Zendesk refresh tokens are single-use. Every refresh returns a new refresh token and invalidates the previous one, so only one source can use a refresh token. Don't copy the same value into a second source or a second Airbyte deployment.
:::

<!-- /env:oss -->

<!-- env:cloud -->

Airbyte Cloud runs the OAuth flow for you. You need a Zendesk user who can authorize access to your account.

<!-- /env:cloud -->

### OAuth token lifetimes

For the OAuth 2.0 refresh-token flow, the connector requests access tokens with `expires_in=172800` (2 days), both during authorization and when refreshing a token. Zendesk's [grant-type token API](https://developer.zendesk.com/api-reference/ticketing/oauth/grant_type_tokens/) supports refresh-token lifetimes from 7 to 90 days, with a default of 30 days. The connector does not set `refresh_token_expires_in`, so it uses that default when requesting tokens.

Each refresh invalidates the previous access token and refresh token. If your refresh token expires, obtain new OAuth credentials before resuming syncs.

### Step 2: Set up the Zendesk Talk connector in Airbyte

<!-- env:cloud -->

**For Airbyte Cloud:**

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. In the left navigation bar, click **Sources**. In the top-right corner, click **+ New source**.
3. Select **Zendesk Talk** from the Source type dropdown.
4. Enter your **Subdomain**.
5. Under **Authentication**, authenticate with **OAuth 2.0**.
6. Set a **Start Date** for incremental streams. Data created or updated after this date is replicated.
7. Click **Set up source**.

<!-- /env:cloud -->

<!-- env:oss -->

**For Airbyte Open Source:**

1. Navigate to the Airbyte Open Source dashboard.
2. In the left navigation bar, click **Sources**. In the top-right corner, click **+ New source**.
3. Select **Zendesk Talk** from the Source type dropdown.
4. Enter your **Subdomain**.
5. Under **Authentication**, enter the **Client ID** and **Client Secret** from step 1. Click **Authenticate your Zendesk Talk account** and approve access in Zendesk.
6. Set a **Start Date** for incremental streams. Data created or updated after this date is replicated.
7. Click **Set up source**.

Zendesk accepts only `https` redirect URLs, except for `localhost` and `127.0.0.1`. If your Airbyte URL doesn't meet that rule, click **Set up manually** in step 5 and enter the tokens yourself:

1. Complete Zendesk's [authorization code flow](https://developer.zendesk.com/documentation/ticketing/working-with-oauth/creating-and-using-oauth-tokens-with-the-api/) with the `read` scope, and include `expires_in` in the token request. Zendesk only issues a refresh token when the access token expires.
2. Enter the **Refresh Token** and the **Access Token** from the token response.
3. Set **Token Expiry Date** to the time of the token response plus `expires_in` seconds, for example `2027-01-15T10:00:00Z`.

:::caution
Enter all three values. If you leave **Access Token** or **Token Expiry Date** empty, the connection test exchanges the refresh token for a new one. Airbyte versions that test the connection before they create the source don't save the new refresh token, and the source then fails on its first sync because Zendesk has already invalidated the one you entered.
:::

<!-- /env:oss -->

### Authenticate with OAuth client credentials

Use **OAuth2.0 Client Credentials** when you manage the source's configuration outside Airbyte, for example with Terraform or the Airbyte API. This option uses Zendesk's [client credentials grant](https://developer.zendesk.com/api-reference/ticketing/oauth/grant_type_tokens/#client-credentials-grant-type), which has no refresh token. The connector exchanges the client ID and secret for an access token whenever it needs one, so the stored configuration never changes and you can recreate the source from the same values.

1. In Admin Center, register an OAuth client and set its kind to **Confidential**. Zendesk allows the client credentials grant for confidential clients only. If you restrict the client's allowed scopes, include `read`.
2. Under **Authentication**, select **OAuth2.0 Client Credentials** and enter the client's **Client ID** and **Client Secret**.

The connector reads with the permissions of the admin who created the OAuth client. It requests access tokens that expire after 2 hours (`expires_in=7200`) and requests a new one when a token expires.

### Existing sources that use an API token or legacy OAuth

Sources that already use **API Token** or **OAuth2.0 (Legacy)** authentication keep syncing, and you can still change their other settings. The setup form no longer lists these two options, so **Authentication** shows no selected option and the stored credentials aren't displayed. The source keeps its stored credentials until you select **OAuth2.0** and authenticate again. After you switch a source to OAuth 2.0, you can't switch it back in the setup form.

:::caution
Zendesk is [removing API tokens as an authentication method](https://support.zendesk.com/hc/en-us/articles/10851263566234). Since October 27, 2026, Zendesk accounts can't create new API tokens. Zendesk also deactivates any token that goes unused for 30 days. On April 30, 2027, Zendesk permanently deactivates all remaining API tokens, and sources that use them stop syncing. Re-authenticate every source that uses an API token with OAuth 2.0 before April 30, 2027.
:::

## Supported sync modes

The **Zendesk Talk** source connector supports the following [sync modes](https://docs.airbyte.com/cloud/core-concepts#connection-sync-modes):

- Full Refresh
- Incremental Sync

## Supported streams

This connector syncs the following streams:

- [Account Overview](https://developer.zendesk.com/api-reference/voice/talk-api/stats/#show-account-overview)
- [Addresses](https://developer.zendesk.com/api-reference/voice/talk-api/addresses/#list-addresses)
- [Agents Activity](https://developer.zendesk.com/api-reference/voice/talk-api/stats/#list-agents-activity)
- [Agents Overview](https://developer.zendesk.com/api-reference/voice/talk-api/stats/#show-agents-overview)
- [Calls](https://developer.zendesk.com/api-reference/voice/talk-api/incremental_exports/#incremental-calls-export) (Incremental)
- [Call Legs](https://developer.zendesk.com/api-reference/voice/talk-api/incremental_exports/#incremental-call-legs-export) (Incremental)
- [Current Queue Activity](https://developer.zendesk.com/api-reference/voice/talk-api/stats/#show-current-queue-activity)
- [Greeting Categories](https://developer.zendesk.com/api-reference/voice/talk-api/greetings/#list-greeting-categories)
- [Greetings](https://developer.zendesk.com/api-reference/voice/talk-api/greetings/#list-greetings)
- [IVRs](https://developer.zendesk.com/api-reference/voice/talk-api/ivrs/#list-ivrs)
- [IVR Menus](https://developer.zendesk.com/api-reference/voice/talk-api/ivrs/#list-ivrs)
- [IVR Routes](https://developer.zendesk.com/api-reference/voice/talk-api/ivr_routes/#list-ivr-routes)
- [Phone Numbers](https://developer.zendesk.com/api-reference/voice/talk-api/phone_numbers/#list-phone-numbers)

## Performance considerations

The connector respects the [Zendesk Talk API rate limits](https://developer.zendesk.com/api-reference/voice/talk-api/introduction/#rate-limits). The Talk API enforces the following limits in addition to the standard Zendesk Support API limits:

| Endpoint | Rate limit |
|:--|:--|
| All Talk API endpoints | 15,000 requests per 5 minutes |
| Current Queue Activity | 2,500 requests per 5 minutes |
| Incremental Exports (Calls, Call Legs) | 10 requests per minute |

The connector automatically handles rate limiting by respecting `429` responses and the `Retry-After` header. Under normal usage, you should not encounter rate limit issues. If you do, [create an issue](https://github.com/airbytehq/airbyte/issues).

### Subscription plan

Set **Subscription Plan/Tier** to match your Zendesk plan. If you are unsure, leave the default, **Team**, for the most conservative limit. The connector configures its request budget as follows:

- **Team**: 200 requests per minute
- **Growth**: 400 requests per minute
- **Professional**: 400 requests per minute
- **Enterprise**: 700 requests per minute
- **Enterprise Plus**: 2,500 requests per minute

These are the connector's configured budgets, not a guarantee of available API capacity. The [Zendesk Support API limits](https://developer.zendesk.com/api-reference/introduction/rate-limits/) also apply to Talk API requests, in addition to the endpoint limits above.

## Data type map

| Integration Type | Airbyte Type |
|:--|:--|
| `string` | `string` |
| `number` | `number` |
| `array` | `array` |
| `object` | `object` |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
|:--|:--|:--|:--|
| 2.2.0 | 2026-11-30 | [PR_NUMBER](https://github.com/airbytehq/airbyte/pull/PR_NUMBER) | Add the `OAuth2.0 Client Credentials` authentication option, which uses Zendesk's client credentials grant and stores no refresh token, so sources managed with Terraform or the Airbyte API keep working when they're recreated |
| 2.1.1 | 2026-11-25 | — | Republish the connector with the OAuth-only setup form and Zendesk Marketplace header updates |
| 2.1.0 | 2026-11-16 | [93024](https://github.com/airbytehq/airbyte/pull/93024) | The setup form offers only OAuth 2.0 authentication. Sources that use an API token or legacy OAuth keep working. Re-authenticate API token sources with OAuth before April 30, 2027 |
| 2.0.37 | 2026-11-16 | [93026](https://github.com/airbytehq/airbyte/pull/93026) | Airbyte Cloud: send the Zendesk Marketplace request headers on every request to Zendesk. Self-managed Airbyte sends them only on the OAuth authorization code exchange from the setup form |
| 2.0.36 | 2026-11-10 | [91795](https://github.com/airbytehq/airbyte/pull/91795) | Update dependencies |
| 2.0.35 | 2026-11-03 | [90906](https://github.com/airbytehq/airbyte/pull/90906) | Simplify rate-limit and retry error handling configuration with no change in behavior |
| 2.0.34 | 2026-11-03 | [90809](https://github.com/airbytehq/airbyte/pull/90809) | Update dependencies |
| 2.0.33 | 2026-10-27 | [90071](https://github.com/airbytehq/airbyte/pull/90071) | Update dependencies |
| 2.0.32 | 2026-10-20 | [89478](https://github.com/airbytehq/airbyte/pull/89478) | Update dependencies |
| 2.0.31 | 2026-10-13 | [88855](https://github.com/airbytehq/airbyte/pull/88855) | Update dependencies |
| 2.0.30 | 2026-10-06 | [88101](https://github.com/airbytehq/airbyte/pull/88101) | Update dependencies |
| 2.0.29 | 2026-09-29 | [87435](https://github.com/airbytehq/airbyte/pull/87435) | Update dependencies |
| 2.0.28 | 2026-09-22 | [86870](https://github.com/airbytehq/airbyte/pull/86870) | Update dependencies |
| 2.0.27 | 2026-09-15 | [86299](https://github.com/airbytehq/airbyte/pull/86299) | Update dependencies |
| 2.0.26 | 2026-09-08 | [85734](https://github.com/airbytehq/airbyte/pull/85734) | Update dependencies |
| 2.0.25 | 2026-08-18 | [84810](https://github.com/airbytehq/airbyte/pull/84810) | Update dependencies |
| 2.0.24 | 2026-08-11 | [83814](https://github.com/airbytehq/airbyte/pull/83814) | Persist OAuth token expiry on initial authentication so the first sync no longer refreshes and rotates away the single-use refresh token |
| 2.0.23 | 2026-08-11 | [84187](https://github.com/airbytehq/airbyte/pull/84187) | Update dependencies |
| 2.0.22 | 2026-07-28 | [83194](https://github.com/airbytehq/airbyte/pull/83194) | Update to CDK 7.23.8 (fixes AirbyteCustomCodeNotPermittedError for bundled custom components) and remove the temporary Cloud version override |
| 2.0.21 | 2026-07-28 | [1082](https://github.com/airbytehq/airbyte-python-cdk/issues/1082) | Roll Cloud back to 2.0.19 — 2.0.20 is built on SDM 7.23.7, which breaks bundled custom components |
| 2.0.20 | 2026-07-28 | [83181](https://github.com/airbytehq/airbyte/pull/83181) | Update dependencies |
| 2.0.19 | 2026-07-21 | [82651](https://github.com/airbytehq/airbyte/pull/82651) | Update dependencies |
| 2.0.18 | 2026-07-14 | [82090](https://github.com/airbytehq/airbyte/pull/82090) | Update dependencies |
| 2.0.17 | 2026-07-10 | [81516](https://github.com/airbytehq/airbyte/pull/81516) | Fix infinite pagination loop on `call_legs` and `calls` incremental streams |
| 2.0.16 | 2026-06-30 | [81319](https://github.com/airbytehq/airbyte/pull/81319) | Update dependencies |
| 2.0.15 | 2026-06-23 | [80706](https://github.com/airbytehq/airbyte/pull/80706) | Update dependencies |
| 2.0.14 | 2026-06-16 | [80118](https://github.com/airbytehq/airbyte/pull/80118) | Update dependencies |
| 2.0.13 | 2026-06-09 | [79570](https://github.com/airbytehq/airbyte/pull/79570) | Update dependencies |
| 2.0.12 | 2026-06-02 | [76832](https://github.com/airbytehq/airbyte/pull/76832) | Update dependencies |
| 2.0.11 | 2026-04-30 | [77647](https://github.com/airbytehq/airbyte/pull/77647) | Promoted release candidate to GA |
| 2.0.11-rc.5 | 2026-04-24 | [77007](https://github.com/airbytehq/airbyte/pull/77007) | Add subscription_tier config field and re-enable HTTPAPIBudget as dynamic tier-based budget for tuning iteration 5 |
| 2.0.11-rc.4 | 2026-04-22 | [76872](https://github.com/airbytehq/airbyte/pull/76872) | Decrease default_concurrency from 6 to 4 and comment out HTTPAPIBudget for tuning iteration 4 |
| 2.0.11-rc.3 | 2026-04-17 | [76449](https://github.com/airbytehq/airbyte/pull/76449) | Decrease default_concurrency from 9 to 6 for tuning iteration 3 |
| 2.0.11-rc.2 | 2026-04-13 | [76266](https://github.com/airbytehq/airbyte/pull/76266) | Decrease default_concurrency from 12 to 9 for tuning iteration 2 |
| 2.0.11-rc.1 | 2026-04-10 | [76203](https://github.com/airbytehq/airbyte/pull/76203) | Add concurrency support with default_concurrency of 12 |
| 2.0.10 | 2026-04-07 | [76106](https://github.com/airbytehq/airbyte/pull/76106) | Add `token_expiry_date` to `complete_oauth_output_specification` so it is hidden from the UI as an OAuth-managed field |
| 2.0.9 | 2026-03-31 | [75808](https://github.com/airbytehq/airbyte/pull/75808) | Update dependencies |
| 2.0.8 | 2026-03-11 | [74395](https://github.com/airbytehq/airbyte/pull/74395) | Migrate to scopes object array format |
| 2.0.7 | 2026-03-10 | [74446](https://github.com/airbytehq/airbyte/pull/74446) | Update dependencies |
| 2.0.6 | 2026-02-24 | [73990](https://github.com/airbytehq/airbyte/pull/73990) | Update dependencies |
| 2.0.5 | 2026-02-17 | [73506](https://github.com/airbytehq/airbyte/pull/73506) | Update dependencies |
| 2.0.4 | 2026-02-10 | [72070](https://github.com/airbytehq/airbyte/pull/72070) | Update dependencies |
| 2.0.3 | 2026-02-03 | [72782](https://github.com/airbytehq/airbyte/pull/72782) | Upgrade CDK version to 7.8.1 |
| 2.0.2 | 2026-01-28 | [72424](https://github.com/airbytehq/airbyte/pull/72424) | Update breaking change deadline from Jan 31 to Jan 30 |
| 2.0.1 | 2026-01-27 | [72383](https://github.com/airbytehq/airbyte/pull/72383) | Fix OAuth race condition with concurrent token refresh |
| 2.0.0 | 2026-01-21 | [71857](https://github.com/airbytehq/airbyte/pull/71857) | Add OAuth2.0 with refresh token support. Users who authenticate via OAuth must re-authenticate. |
| 1.2.29 | 2026-01-14 | [71686](https://github.com/airbytehq/airbyte/pull/71686) | Update dependencies |
| 1.2.28 | 2025-12-18 | [70683](https://github.com/airbytehq/airbyte/pull/70683) | Update dependencies |
| 1.2.27 | 2025-11-25 | [70102](https://github.com/airbytehq/airbyte/pull/70102) | Update dependencies |
| 1.2.26 | 2025-11-18 | [69569](https://github.com/airbytehq/airbyte/pull/69569) | Update dependencies |
| 1.2.25 | 2025-10-29 | [68944](https://github.com/airbytehq/airbyte/pull/68944) | Update dependencies |
| 1.2.24 | 2025-10-22 | [68591](https://github.com/airbytehq/airbyte/pull/68591) | Add `suggestedStreams` |
| 1.2.23 | 2025-10-21 | [68411](https://github.com/airbytehq/airbyte/pull/68411) | Update dependencies |
| 1.2.22 | 2025-10-14 | [67991](https://github.com/airbytehq/airbyte/pull/67991) | Update dependencies |
| 1.2.21 | 2025-10-07 | [67246](https://github.com/airbytehq/airbyte/pull/67246) | Update dependencies |
| 1.2.20 | 2025-09-30 | [66855](https://github.com/airbytehq/airbyte/pull/66855) | Update dependencies |
| 1.2.19 | 2025-09-24 | [66473](https://github.com/airbytehq/airbyte/pull/66473) | Update dependencies |
| 1.2.18 | 2025-09-09 | [65721](https://github.com/airbytehq/airbyte/pull/65721) | Update dependencies |
| 1.2.17 | 2025-08-24 | [65426](https://github.com/airbytehq/airbyte/pull/65426) | Update dependencies |
| 1.2.16 | 2025-08-10 | [64871](https://github.com/airbytehq/airbyte/pull/64871) | Update dependencies |
| 1.2.15 | 2025-08-02 | [64320](https://github.com/airbytehq/airbyte/pull/64320) | Update dependencies |
| 1.2.14 | 2025-07-27 | [64081](https://github.com/airbytehq/airbyte/pull/64081) | Update dependencies |
| 1.2.13 | 2025-07-19 | [63611](https://github.com/airbytehq/airbyte/pull/63611) | Update dependencies |
| 1.2.12 | 2025-07-12 | [63180](https://github.com/airbytehq/airbyte/pull/63180) | Update dependencies |
| 1.2.11 | 2025-07-05 | [62730](https://github.com/airbytehq/airbyte/pull/62730) | Update dependencies |
| 1.2.10 | 2025-06-28 | [62224](https://github.com/airbytehq/airbyte/pull/62224) | Update dependencies |
| 1.2.9 | 2025-06-21 | [61753](https://github.com/airbytehq/airbyte/pull/61753) | Update dependencies |
| 1.2.8 | 2025-06-15 | [61223](https://github.com/airbytehq/airbyte/pull/61223) | Update dependencies |
| 1.2.7 | 2025-05-24 | [60770](https://github.com/airbytehq/airbyte/pull/60770) | Update dependencies |
| 1.2.6 | 2025-05-10 | [59917](https://github.com/airbytehq/airbyte/pull/59917) | Update dependencies |
| 1.2.5 | 2025-05-04 | [58933](https://github.com/airbytehq/airbyte/pull/58933) | Update dependencies |
| 1.2.4 | 2025-04-19 | [58541](https://github.com/airbytehq/airbyte/pull/58541) | Update dependencies |
| 1.2.3 | 2025-04-13 | [58053](https://github.com/airbytehq/airbyte/pull/58053) | Update dependencies |
| 1.2.2 | 2025-04-05 | [56838](https://github.com/airbytehq/airbyte/pull/56838) | Update dependencies |
| 1.2.1 | 2025-03-22 | [48245](https://github.com/airbytehq/airbyte/pull/48245) | Update dependencies |
| 1.2.0 | 2025-02-07 | [50956](https://github.com/airbytehq/airbyte/pull/50956) | Restore Unit Test |
| 1.1.0-rc.1 | 2024-10-31 | [47313](https://github.com/airbytehq/airbyte/pull/47313) | Migrate to Manifest-only |
| 1.0.21 | 2024-10-29 | [47082](https://github.com/airbytehq/airbyte/pull/47082) | Update dependencies |
| 1.0.20 | 2024-10-12 | [46861](https://github.com/airbytehq/airbyte/pull/46861) | Update dependencies |
| 1.0.19 | 2024-10-05 | [46394](https://github.com/airbytehq/airbyte/pull/46394) | Update dependencies |
| 1.0.18 | 2024-09-28 | [46149](https://github.com/airbytehq/airbyte/pull/46149) | Update dependencies |
| 1.0.17 | 2024-09-21 | [45783](https://github.com/airbytehq/airbyte/pull/45783) | Update dependencies |
| 1.0.16 | 2024-09-14 | [45524](https://github.com/airbytehq/airbyte/pull/45524) | Update dependencies |
| 1.0.15 | 2024-09-07 | [45301](https://github.com/airbytehq/airbyte/pull/45301) | Update dependencies |
| 1.0.14 | 2024-08-31 | [45019](https://github.com/airbytehq/airbyte/pull/45019) | Update dependencies |
| 1.0.13 | 2024-08-24 | [44624](https://github.com/airbytehq/airbyte/pull/44624) | Update dependencies |
| 1.0.12 | 2024-08-17 | [44214](https://github.com/airbytehq/airbyte/pull/44214) | Update dependencies |
| 1.0.11 | 2024-08-10 | [43558](https://github.com/airbytehq/airbyte/pull/43558) | Update dependencies |
| 1.0.10 | 2024-08-03 | [43203](https://github.com/airbytehq/airbyte/pull/43203) | Update dependencies |
| 1.0.9 | 2024-07-27 | [42669](https://github.com/airbytehq/airbyte/pull/42669) | Update dependencies |
| 1.0.8 | 2024-07-20 | [42328](https://github.com/airbytehq/airbyte/pull/42328) | Update dependencies |
| 1.0.7 | 2024-07-13 | [41727](https://github.com/airbytehq/airbyte/pull/41727) | Update dependencies |
| 1.0.6 | 2024-07-10 | [41350](https://github.com/airbytehq/airbyte/pull/41350) | Update dependencies |
| 1.0.5 | 2024-07-09 | [41119](https://github.com/airbytehq/airbyte/pull/41119) | Update dependencies |
| 1.0.4 | 2024-07-06 | [40855](https://github.com/airbytehq/airbyte/pull/40855) | Update dependencies |
| 1.0.3 | 2024-06-25 | [40278](https://github.com/airbytehq/airbyte/pull/40278) | Update dependencies |
| 1.0.2 | 2024-06-22 | [40056](https://github.com/airbytehq/airbyte/pull/40056) | Update dependencies |
| 1.0.1 | 2024-06-04 | [39036](https://github.com/airbytehq/airbyte/pull/39036) | [autopull] Upgrade base image to v1.2.1 |
| 1.0.0 | 2024-05-06 | [35780](https://github.com/airbytehq/airbyte/pull/35780) | Migrate implementation to low-code CDK |
| 0.2.1 | 2024-05-02 | [36625](https://github.com/airbytehq/airbyte/pull/36625) | Schema descriptions and CDK 0.80.0 |
| 0.2.0 | 2024-03-25 | [36459](https://github.com/airbytehq/airbyte/pull/36459) | Unpin CDK version, add record counts in state messages |
| 0.1.13 | 2024-03-04 | [35783](https://github.com/airbytehq/airbyte/pull/35783) | Change order of authentication methods in spec |
| 0.1.12 | 2024-02-12 | [35156](https://github.com/airbytehq/airbyte/pull/35156) | Manage dependencies with Poetry. |
| 0.1.11 | 2024-01-12 | [34204](https://github.com/airbytehq/airbyte/pull/34204) | Prepare for airbyte-lib |
| 0.1.10 | 2023-12-04 | [33030](https://github.com/airbytehq/airbyte/pull/33030) | Base image migration: remove Dockerfile and use python-connector-base image |
| 0.1.9 | 2023-08-03 | [29031](https://github.com/airbytehq/airbyte/pull/29031) | Reverted `advancedAuth` spec changes |
| 0.1.8 | 2023-08-01 | [28910](https://github.com/airbytehq/airbyte/pull/28910) | Updated `advancedAuth` broken references |
| 0.1.7 | 2023-02-10 | [22815](https://github.com/airbytehq/airbyte/pull/22815) | Specified date formatting in specification |
| 0.1.6 | 2023-01-27 | [22028](https://github.com/airbytehq/airbyte/pull/22028) | Set `AvailabilityStrategy` for streams explicitly to `None` |
| 0.1.5 | 2022-09-29 | [17362](https://github.com/airbytehq/airbyte/pull/17362) | always use the latest CDK version |
| 0.1.4 | 2022-08-19 | [15764](https://github.com/airbytehq/airbyte/pull/15764) | Support OAuth2.0 |
| 0.1.3 | 2021-11-11 | [7173](https://github.com/airbytehq/airbyte/pull/7173) | Fix pagination and migrate to CDK |

</details>
