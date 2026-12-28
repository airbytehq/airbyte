# Planhat

This page contains the setup guide and reference information for the [Planhat](https://www.planhat.com/) source connector. It reads Planhat's [REST API](https://www.planhat.com/developers/api/introduction).

## Prerequisites

- A Planhat account
- One of:
  - A Planhat API access token with view access to every model you want to sync
  - A Planhat OAuth client with view access to every model you want to sync

## Setup guide

The connector authenticates with an API access token or with OAuth 2.0.

### Option 1: API access token

1. In Planhat, open **App Center** and create a **Private App**.
2. Give the app view access to the models you want to sync, for example Companies, End Users, Conversations and Deals.
3. Copy the app's API access token.
4. In Airbyte, create a new source and select **Planhat**.
5. Under **Authentication**, select **API Access Token** and paste the token into **API Token**.
6. Select **Set up source**. Airbyte checks the token by reading the `companies` and `endusers` streams.

See [Authentication & Limits](https://www.planhat.com/developers/api/authentication-limits) in the Planhat API documentation.

### Option 2: OAuth 2.0

1. In Planhat, create an OAuth client and give it view access to the models you want to sync in its **Permissions** tab. The connector requests the `inclusive` scope: each user grants the permissions that are both in the client's Permissions tab and in their own Planhat role. See [Planhat OAuth Clients](https://help.planhat.com/en/articles/14060025-planhat-oauth-clients-overview).
2. Add Airbyte's OAuth redirect URI to the client and copy its client ID and client secret.
3. In Airbyte, create a new source, select **Planhat**, then select **OAuth 2.0** under **Authentication** and sign in to Planhat.

A Private OAuth client works only in the Planhat tenant that created it. To connect other tenants, Planhat must publish the client.

| Input                       | Type     | Description                                                                                                    |
| --------------------------- | -------- | -------------------------------------------------------------------------------------------------------------- |
| `credentials.auth_type`     | `string` | `api_token` or `oauth2.0`. Required.                                                                           |
| `credentials.api_token`     | `string` | Your Planhat [API access token](https://www.planhat.com/developers/api/authentication-limits). API token only. |
| `credentials.client_id`     | `string` | Client ID of the Planhat OAuth client. OAuth only.                                                             |
| `credentials.client_secret` | `string` | Client secret of the Planhat OAuth client. OAuth only.                                                         |
| `credentials.refresh_token` | `string` | OAuth refresh token, replaced on every token refresh. OAuth only.                                              |

Sources created before version 0.2.0 store the token in a top-level `api_token`. The connector moves it to `credentials.api_token` on the next run; no action is needed.

## Supported sync modes

| Sync mode                      | Supported |
| ------------------------------ | --------- |
| Full Refresh - Overwrite       | Yes       |
| Full Refresh - Append          | Yes       |
| Incremental - Append           | No        |
| Incremental - Append + Deduped | No        |

## Supported streams

Every stream has the primary key `_id` and reads its endpoint with `limit` and `offset` paging.

| Stream          | Endpoint         | Planhat model                                                                         | Page size |
| --------------- | ---------------- | ------------------------------------------------------------------------------------- | --------- |
| `assets`        | `/assets`        | [Asset](https://www.planhat.com/developers/api/asset)                                 | 2000      |
| `churn`         | `/churn`         | [Churn](https://www.planhat.com/developers/api/churn)                                 | 2000      |
| `companies`     | `/companies`     | [Company](https://www.planhat.com/developers/api/company)                             | 5000      |
| `conversations` | `/conversations` | [Conversation](https://www.planhat.com/developers/api/conversation)                   | 2000      |
| `custom_fields` | `/customfields`  | [Custom Field](https://www.planhat.com/developers/api/custom-field)                   | 2000      |
| `deals`         | `/deals`         | [Deal](https://www.planhat.com/developers/api/deal)                                   | 2000      |
| `endusers`      | `/endusers`      | [End User](https://www.planhat.com/developers/api/enduser)                            | 2000      |
| `invoices`      | `/invoices`      | [Invoice](https://www.planhat.com/developers/api/invoice)                             | 2000      |
| `issues`        | `/issues`        | [Issue](https://www.planhat.com/developers/api/issue)                                 | 2000      |
| `licenses`      | `/licenses`      | [License](https://www.planhat.com/developers/api/license)                             | 2000      |
| `nps`           | `/nps`           | [NPS](https://www.planhat.com/developers/api/nps)                                     | 10000     |
| `objectives`    | `/objectives`    | [Objective](https://www.planhat.com/developers/api/objective)                         | 2000      |
| `opportunities` | `/opportunities` | [Opportunity](https://www.planhat.com/developers/api/opportunity)                     | 2000      |
| `sales`         | `/sales`         | [Sale](https://www.planhat.com/developers/api/sale)                                   | 2000      |
| `tasks`         | `/tasks`         | [Task](https://www.planhat.com/developers/api/task)                                   | 10000     |
| `tickets`       | `/tickets`       | [Ticket](https://www.planhat.com/developers/api/ticket)                               | 10000     |
| `users`         | `/users`         | [User](https://www.planhat.com/developers/api/user)                                   | 10000     |
| `workflows`     | `/workflows`     | [Workflows overview](https://help.planhat.com/en/articles/9587102-workflows-overview) | 2000      |

Each stream's schema declares every property in the Planhat model's property table. Every property is nullable, and properties the schema does not declare are still emitted in the record.

Planhat's API reference does not cover the `workflows` endpoint. Planhat Workflows (formerly Playbooks) are Projects and Sequences created from Workflow Templates and applied to companies, end users and other records; see the [Workflows overview](https://help.planhat.com/en/articles/9587102-workflows-overview) help article.

Planhat stores notes as conversations, so notes are synced in the `conversations` stream.

## Limitations & Troubleshooting

### Rate limits

Planhat allows 200 API calls per minute (soft quota) and 150 requests per second (hard limit). The connector reads with at most 2 concurrent requests. On HTTP 429 and on 500, 502, 503 or 504 it retries with exponential backoff, and the sync fails after 5 retries.

### Syncs fail with HTTP 401 or 403

A 401 means Planhat rejected the API token or OAuth access token. With OAuth, the connector refreshes the access token once and retries the request; with an API token, it retries 5 times with backoff, which takes about 5 minutes. A 403 means the token has no view access to the model of the failing stream. Both fail the sync as a configuration error. Create a new token, or give the Private App view access to that model, or deselect the stream.

### OAuth syncs fail and ask you to re-authenticate

Planhat access tokens last about one hour, and each refresh token can be used only once: the connector stores the new refresh token after every refresh. If a refresh token is reused, Planhat disconnects the connection and the sync fails with a configuration error. Re-authenticate with Planhat in the source settings. Use one Airbyte source per OAuth connection, and do not copy OAuth credentials between sources.

### Field types that differ from the Planhat documentation

`companies.orgLevel` and `companies.orgUnits` are declared as strings, while Planhat documents them as numbers. The `users` schema declares both `createAt` and `createdAt`; Planhat documents `createdAt`.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                                                                                                                                                                            |
| ------- | ---------- | -------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| 0.2.0   | 2026-12-15 | [94475](https://github.com/airbytehq/airbyte/pull/94475) | Add OAuth 2.0 authentication; the API token moves under `credentials` with an automatic config migration                                                                                                           |
| 0.1.0   | 2026-12-10 | [94358](https://github.com/airbytehq/airbyte/pull/94358) | Add `deals` stream and the fields Planhat documents to the `assets`, `churn`, `companies`, `conversations`, `endusers`, `issues`, `tasks` and `users` schemas; shared stream definitions, explicit 429/5xx retries |
| 0.0.76  | 2026-11-17 | [93317](https://github.com/airbytehq/airbyte/pull/93317) | Update dependencies                                                                                                                                                                                                |
| 0.0.75  | 2026-11-10 | [91654](https://github.com/airbytehq/airbyte/pull/91654) | Update dependencies                                                                                                                                                                                                |
| 0.0.74  | 2026-11-03 | [90662](https://github.com/airbytehq/airbyte/pull/90662) | Update dependencies                                                                                                                                                                                                |
| 0.0.73  | 2026-10-27 | [90016](https://github.com/airbytehq/airbyte/pull/90016) | Update dependencies                                                                                                                                                                                                |
| 0.0.72  | 2026-10-20 | [89329](https://github.com/airbytehq/airbyte/pull/89329) | Update dependencies                                                                                                                                                                                                |
| 0.0.71  | 2026-10-13 | [88752](https://github.com/airbytehq/airbyte/pull/88752) | Update dependencies                                                                                                                                                                                                |
| 0.0.70  | 2026-10-06 | [87986](https://github.com/airbytehq/airbyte/pull/87986) | Update dependencies                                                                                                                                                                                                |
| 0.0.69  | 2026-09-29 | [87301](https://github.com/airbytehq/airbyte/pull/87301) | Update dependencies                                                                                                                                                                                                |
| 0.0.68  | 2026-09-22 | [86754](https://github.com/airbytehq/airbyte/pull/86754) | Update dependencies                                                                                                                                                                                                |
| 0.0.67  | 2026-09-15 | [86169](https://github.com/airbytehq/airbyte/pull/86169) | Update dependencies                                                                                                                                                                                                |
| 0.0.66  | 2026-09-08 | [85611](https://github.com/airbytehq/airbyte/pull/85611) | Update dependencies                                                                                                                                                                                                |
| 0.0.65  | 2026-08-18 | [84699](https://github.com/airbytehq/airbyte/pull/84699) | Update dependencies                                                                                                                                                                                                |
| 0.0.64  | 2026-08-11 | [84074](https://github.com/airbytehq/airbyte/pull/84074) | Update dependencies                                                                                                                                                                                                |
| 0.0.63  | 2026-08-04 | [83586](https://github.com/airbytehq/airbyte/pull/83586) | Update dependencies                                                                                                                                                                                                |
| 0.0.62  | 2026-07-28 | [83041](https://github.com/airbytehq/airbyte/pull/83041) | Update dependencies                                                                                                                                                                                                |
| 0.0.61  | 2026-07-21 | [82549](https://github.com/airbytehq/airbyte/pull/82549) | Update dependencies                                                                                                                                                                                                |
| 0.0.60  | 2026-07-14 | [81956](https://github.com/airbytehq/airbyte/pull/81956) | Update dependencies                                                                                                                                                                                                |
| 0.0.59  | 2026-06-30 | [81207](https://github.com/airbytehq/airbyte/pull/81207) | Update dependencies                                                                                                                                                                                                |
| 0.0.58  | 2026-06-23 | [80612](https://github.com/airbytehq/airbyte/pull/80612) | Update dependencies                                                                                                                                                                                                |
| 0.0.57  | 2026-06-16 | [79973](https://github.com/airbytehq/airbyte/pull/79973) | Update dependencies                                                                                                                                                                                                |
| 0.0.56  | 2026-06-09 | [79426](https://github.com/airbytehq/airbyte/pull/79426) | Update dependencies                                                                                                                                                                                                |
| 0.0.55  | 2026-06-02 | [78904](https://github.com/airbytehq/airbyte/pull/78904) | Update dependencies                                                                                                                                                                                                |
| 0.0.54  | 2026-04-28 | [77387](https://github.com/airbytehq/airbyte/pull/77387) | Update dependencies                                                                                                                                                                                                |
| 0.0.53  | 2026-04-21 | [76704](https://github.com/airbytehq/airbyte/pull/76704) | Update dependencies                                                                                                                                                                                                |
| 0.0.52  | 2026-03-31 | [75844](https://github.com/airbytehq/airbyte/pull/75844) | Update dependencies                                                                                                                                                                                                |
| 0.0.51  | 2026-03-17 | [75025](https://github.com/airbytehq/airbyte/pull/75025) | Update dependencies                                                                                                                                                                                                |
| 0.0.50  | 2026-03-03 | [73878](https://github.com/airbytehq/airbyte/pull/73878) | Update dependencies                                                                                                                                                                                                |
| 0.0.49  | 2026-02-17 | [73195](https://github.com/airbytehq/airbyte/pull/73195) | Update dependencies                                                                                                                                                                                                |
| 0.0.48  | 2026-02-03 | [72669](https://github.com/airbytehq/airbyte/pull/72669) | Update dependencies                                                                                                                                                                                                |
| 0.0.47  | 2026-01-20 | [72181](https://github.com/airbytehq/airbyte/pull/72181) | Update dependencies                                                                                                                                                                                                |
| 0.0.46  | 2026-01-14 | [71566](https://github.com/airbytehq/airbyte/pull/71566) | Update dependencies                                                                                                                                                                                                |
| 0.0.45  | 2025-12-18 | [70481](https://github.com/airbytehq/airbyte/pull/70481) | Update dependencies                                                                                                                                                                                                |
| 0.0.44  | 2025-11-25 | [69952](https://github.com/airbytehq/airbyte/pull/69952) | Update dependencies                                                                                                                                                                                                |
| 0.0.43  | 2025-11-18 | [69614](https://github.com/airbytehq/airbyte/pull/69614) | Update dependencies                                                                                                                                                                                                |
| 0.0.42  | 2025-10-29 | [68970](https://github.com/airbytehq/airbyte/pull/68970) | Update dependencies                                                                                                                                                                                                |
| 0.0.41  | 2025-10-21 | [68227](https://github.com/airbytehq/airbyte/pull/68227) | Update dependencies                                                                                                                                                                                                |
| 0.0.40  | 2025-10-14 | [67483](https://github.com/airbytehq/airbyte/pull/67483) | Update dependencies                                                                                                                                                                                                |
| 0.0.39  | 2025-10-01 | [66969](https://github.com/airbytehq/airbyte/pull/66969) | Update dependencies                                                                                                                                                                                                |
| 0.0.38  | 2025-09-23 | [66427](https://github.com/airbytehq/airbyte/pull/66427) | Update dependencies                                                                                                                                                                                                |
| 0.0.37  | 2025-09-09 | [65763](https://github.com/airbytehq/airbyte/pull/65763) | Update dependencies                                                                                                                                                                                                |
| 0.0.36  | 2025-08-23 | [65230](https://github.com/airbytehq/airbyte/pull/65230) | Update dependencies                                                                                                                                                                                                |
| 0.0.35  | 2025-08-09 | [64682](https://github.com/airbytehq/airbyte/pull/64682) | Update dependencies                                                                                                                                                                                                |
| 0.0.34  | 2025-08-02 | [64289](https://github.com/airbytehq/airbyte/pull/64289) | Update dependencies                                                                                                                                                                                                |
| 0.0.33  | 2025-07-26 | [63867](https://github.com/airbytehq/airbyte/pull/63867) | Update dependencies                                                                                                                                                                                                |
| 0.0.32  | 2025-07-19 | [63401](https://github.com/airbytehq/airbyte/pull/63401) | Update dependencies                                                                                                                                                                                                |
| 0.0.31  | 2025-07-12 | [63222](https://github.com/airbytehq/airbyte/pull/63222) | Update dependencies                                                                                                                                                                                                |
| 0.0.30  | 2025-07-05 | [62605](https://github.com/airbytehq/airbyte/pull/62605) | Update dependencies                                                                                                                                                                                                |
| 0.0.29  | 2025-06-28 | [62297](https://github.com/airbytehq/airbyte/pull/62297) | Update dependencies                                                                                                                                                                                                |
| 0.0.28  | 2025-06-21 | [61909](https://github.com/airbytehq/airbyte/pull/61909) | Update dependencies                                                                                                                                                                                                |
| 0.0.27  | 2025-06-14 | [61071](https://github.com/airbytehq/airbyte/pull/61071) | Update dependencies                                                                                                                                                                                                |
| 0.0.26  | 2025-05-24 | [60451](https://github.com/airbytehq/airbyte/pull/60451) | Update dependencies                                                                                                                                                                                                |
| 0.0.25  | 2025-05-10 | [60101](https://github.com/airbytehq/airbyte/pull/60101) | Update dependencies                                                                                                                                                                                                |
| 0.0.24  | 2025-05-03 | [59494](https://github.com/airbytehq/airbyte/pull/59494) | Update dependencies                                                                                                                                                                                                |
| 0.0.23  | 2025-04-27 | [59111](https://github.com/airbytehq/airbyte/pull/59111) | Update dependencies                                                                                                                                                                                                |
| 0.0.22  | 2025-04-19 | [58473](https://github.com/airbytehq/airbyte/pull/58473) | Update dependencies                                                                                                                                                                                                |
| 0.0.21  | 2025-04-12 | [57865](https://github.com/airbytehq/airbyte/pull/57865) | Update dependencies                                                                                                                                                                                                |
| 0.0.20  | 2025-04-05 | [57352](https://github.com/airbytehq/airbyte/pull/57352) | Update dependencies                                                                                                                                                                                                |
| 0.0.19  | 2025-03-29 | [56761](https://github.com/airbytehq/airbyte/pull/56761) | Update dependencies                                                                                                                                                                                                |
| 0.0.18  | 2025-03-22 | [56176](https://github.com/airbytehq/airbyte/pull/56176) | Update dependencies                                                                                                                                                                                                |
| 0.0.17  | 2025-03-08 | [55542](https://github.com/airbytehq/airbyte/pull/55542) | Update dependencies                                                                                                                                                                                                |
| 0.0.16  | 2025-03-01 | [55008](https://github.com/airbytehq/airbyte/pull/55008) | Update dependencies                                                                                                                                                                                                |
| 0.0.15  | 2025-02-23 | [54583](https://github.com/airbytehq/airbyte/pull/54583) | Update dependencies                                                                                                                                                                                                |
| 0.0.14  | 2025-02-15 | [53464](https://github.com/airbytehq/airbyte/pull/53464) | Update dependencies                                                                                                                                                                                                |
| 0.0.13  | 2025-02-01 | [52496](https://github.com/airbytehq/airbyte/pull/52496) | Update dependencies                                                                                                                                                                                                |
| 0.0.12  | 2025-01-18 | [51857](https://github.com/airbytehq/airbyte/pull/51857) | Update dependencies                                                                                                                                                                                                |
| 0.0.11  | 2025-01-11 | [51345](https://github.com/airbytehq/airbyte/pull/51345) | Update dependencies                                                                                                                                                                                                |
| 0.0.10  | 2024-12-28 | [50675](https://github.com/airbytehq/airbyte/pull/50675) | Update dependencies                                                                                                                                                                                                |
| 0.0.9   | 2024-12-21 | [50270](https://github.com/airbytehq/airbyte/pull/50270) | Update dependencies                                                                                                                                                                                                |
| 0.0.8   | 2024-12-14 | [49672](https://github.com/airbytehq/airbyte/pull/49672) | Update dependencies                                                                                                                                                                                                |
| 0.0.7   | 2024-12-12 | [49347](https://github.com/airbytehq/airbyte/pull/49347) | Update dependencies                                                                                                                                                                                                |
| 0.0.6   | 2024-12-11 | [49102](https://github.com/airbytehq/airbyte/pull/49102) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64                                             |
| 0.0.5   | 2024-11-04 | [48157](https://github.com/airbytehq/airbyte/pull/48157) | Update dependencies                                                                                                                                                                                                |
| 0.0.4   | 2024-10-29 | [47778](https://github.com/airbytehq/airbyte/pull/47778) | Update dependencies                                                                                                                                                                                                |
| 0.0.3   | 2024-10-28 | [47625](https://github.com/airbytehq/airbyte/pull/47625) | Update dependencies                                                                                                                                                                                                |
| 0.0.2   | 2024-09-30 | [46271](https://github.com/airbytehq/airbyte/pull/46271) | Documentation update                                                                                                                                                                                               |
| 0.0.1   | 2024-08-22 |                                                          | Initial release by natikgadzhi via Connector Builder                                                                                                                                                               |

</details>
