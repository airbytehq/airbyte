# Freshservice

## Overview

The Freshservice connector supports both full refresh and incremental syncs. You can choose if this connector will copy only the new or updated data, or all rows in the tables and columns you set up for replication, every time a sync is run.

### Output schema

Several output streams are available from this source:

- [Tickets](https://api.freshservice.com/v2/#view_all_ticket) (Incremental)
- [Problems](https://api.freshservice.com/v2/#problems) (Incremental)
- [Changes](https://api.freshservice.com/v2/#changes) (Incremental)
- [Releases](https://api.freshservice.com/v2/#releases) (Incremental)
- [Requesters](https://api.freshservice.com/v2/#requesters)
- [Agents](https://api.freshservice.com/v2/#agents)
- [Locations](https://api.freshservice.com/v2/#locations)
- [Products](https://api.freshservice.com/v2/#products)
- [Vendors](https://api.freshservice.com/v2/#vendors)
- [Assets](https://api.freshservice.com/v2/#assets)
- [PurchaseOrders](https://api.freshservice.com/v2/#purchase-order)
- [Software](https://api.freshservice.com/v2/#software)
- [Satisfaction Survey Responses](https://api.freshservice.com/#ticket_csat_attributes)
- [Requested Items](https://api.freshservice.com/v2/#requested-items)

If there are more endpoints you'd like Airbyte to support, please [create an issue.](https://github.com/airbytehq/airbyte/issues/new/choose)

### Features

| Feature           | Supported? |
| :---------------- | :--------- |
| Full Refresh Sync | Yes        |
| Incremental Sync  | Yes        |
| SSL connection    | Yes        |
| Namespaces        | No         |

### Performance considerations

The Freshservice connector should not run into Freshservice API limitations under normal usage. The API implements rate limiting that varies based on the Freshservice plan:

- Starter: 100 requests/min overall limit
- Growth: 200 requests/min overall limit
- Pro: 400 requests/min overall limit
- Enterprise: 500 requests/min overall limit

There are also sublimits for specific operations (e.g., "View Ticket" which is 50 requests/min for the Starter plan). The connector automatically handles rate limiting with backoff strategies. Please [create an issue](https://github.com/airbytehq/airbyte/issues) if you see any rate limit issues that are not automatically retried successfully.

## Getting started

### Requirements

- Freshservice Account
- Freshservice API Key
- Freshservice domain name (e.g., `your-domain.freshservice.com`)
- Replication Start Date (in ISO 8601 format: `YYYY-MM-DDTHH:MM:SSZ`)

### Setup guide

#### Freshservice API Key

1. Log in to your Freshservice account
2. Navigate to your profile settings by clicking on your profile picture in the top right corner
3. Under the API section, you will find your API key
4. If you don't have an API key, you can generate a new one

For more details, please read [How to find your API key](https://api.freshservice.com/#authentication).

#### Domain Name

Your Freshservice domain is the subdomain of your Freshservice account URL. For example, if you access Freshservice at `https://your-company.freshservice.com`, then your domain name is `your-company.freshservice.com`.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Reference

This connector uses the [Freshservice REST API v2](https://api.freshservice.com/). All API requests must use HTTPS.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                                                |
| :------ | :--------- | :------------------------------------------------------- |:---------------------------------------------------------------------------------------|
| 1.4.78 | 2026-12-21 | [90340](https://github.com/airbytehq/airbyte/pull/90340) | Simplify error handling while preserving permission skips and retry behavior. |
| 1.4.77 | 2026-11-17 | [93173](https://github.com/airbytehq/airbyte/pull/93173) | Update dependencies |
| 1.4.76 | 2026-11-10 | [91537](https://github.com/airbytehq/airbyte/pull/91537) | Update dependencies |
| 1.4.75 | 2026-11-03 | [90551](https://github.com/airbytehq/airbyte/pull/90551) | Update dependencies |
| 1.4.74 | 2026-10-27 | [89870](https://github.com/airbytehq/airbyte/pull/89870) | Update dependencies |
| 1.4.73 | 2026-10-20 | [89231](https://github.com/airbytehq/airbyte/pull/89231) | Update dependencies |
| 1.4.72 | 2026-10-13 | [88607](https://github.com/airbytehq/airbyte/pull/88607) | Update dependencies |
| 1.4.71 | 2026-10-06 | [87871](https://github.com/airbytehq/airbyte/pull/87871) | Update dependencies |
| 1.4.70 | 2026-09-29 | [87144](https://github.com/airbytehq/airbyte/pull/87144) | Update dependencies |
| 1.4.69 | 2026-09-22 | [86630](https://github.com/airbytehq/airbyte/pull/86630) | Update dependencies |
| 1.4.68 | 2026-09-15 | [86046](https://github.com/airbytehq/airbyte/pull/86046) | Update dependencies |
| 1.4.67 | 2026-09-08 | [85496](https://github.com/airbytehq/airbyte/pull/85496) | Update dependencies |
| 1.4.66 | 2026-08-18 | [84581](https://github.com/airbytehq/airbyte/pull/84581) | Update dependencies |
| 1.4.65 | 2026-08-11 | [83925](https://github.com/airbytehq/airbyte/pull/83925) | Update dependencies |
| 1.4.64 | 2026-08-04 | [83430](https://github.com/airbytehq/airbyte/pull/83430) | Update dependencies |
| 1.4.63 | 2026-07-28 | [82935](https://github.com/airbytehq/airbyte/pull/82935) | Update dependencies |
| 1.4.62 | 2026-07-21 | [82413](https://github.com/airbytehq/airbyte/pull/82413) | Update dependencies |
| 1.4.61 | 2026-07-14 | [81825](https://github.com/airbytehq/airbyte/pull/81825) | Update dependencies |
| 1.4.60 | 2026-06-30 | [81068](https://github.com/airbytehq/airbyte/pull/81068) | Update dependencies |
| 1.4.59 | 2026-06-23 | [80458](https://github.com/airbytehq/airbyte/pull/80458) | Update dependencies |
| 1.4.58 | 2026-06-16 | [79876](https://github.com/airbytehq/airbyte/pull/79876) | Update dependencies |
| 1.4.57 | 2026-06-09 | [79316](https://github.com/airbytehq/airbyte/pull/79316) | Update dependencies |
| 1.4.56 | 2026-06-02 | [78718](https://github.com/airbytehq/airbyte/pull/78718) | Update dependencies |
| 1.4.55 | 2026-04-28 | [77256](https://github.com/airbytehq/airbyte/pull/77256) | Update dependencies |
| 1.4.54 | 2026-04-21 | [76612](https://github.com/airbytehq/airbyte/pull/76612) | Update dependencies |
| 1.4.53 | 2026-03-31 | [75664](https://github.com/airbytehq/airbyte/pull/75664) | Update dependencies |
| 1.4.52 | 2026-03-17 | [74560](https://github.com/airbytehq/airbyte/pull/74560) | Update dependencies |
| 1.4.51 | 2026-03-03 | [74208](https://github.com/airbytehq/airbyte/pull/74208) | Update dependencies |
| 1.4.50 | 2026-02-17 | [73399](https://github.com/airbytehq/airbyte/pull/73399) | Update dependencies |
| 1.4.49 | 2026-02-10 | [73174](https://github.com/airbytehq/airbyte/pull/73174) | Update dependencies |
| 1.4.48 | 2026-02-03 | [72545](https://github.com/airbytehq/airbyte/pull/72545) | Update dependencies |
| 1.4.47 | 2026-01-20 | [71975](https://github.com/airbytehq/airbyte/pull/71975) | Update dependencies |
| 1.4.46 | 2026-01-14 | [71605](https://github.com/airbytehq/airbyte/pull/71605) | Update dependencies |
| 1.4.45 | 2025-12-18 | [70535](https://github.com/airbytehq/airbyte/pull/70535) | Update dependencies |
| 1.4.44 | 2025-11-25 | [69955](https://github.com/airbytehq/airbyte/pull/69955) | Update dependencies |
| 1.4.43 | 2025-11-18 | [69476](https://github.com/airbytehq/airbyte/pull/69476) | Update dependencies |
| 1.4.42 | 2025-10-29 | [68819](https://github.com/airbytehq/airbyte/pull/68819) | Update dependencies |
| 1.4.41 | 2025-10-21 | [68424](https://github.com/airbytehq/airbyte/pull/68424) | Update dependencies |
| 1.4.40 | 2025-10-14 | [68037](https://github.com/airbytehq/airbyte/pull/68037) | Update dependencies |
| 1.4.39 | 2025-10-07 | [67297](https://github.com/airbytehq/airbyte/pull/67297) | Update dependencies |
| 1.4.38 | 2025-09-30 | [66772](https://github.com/airbytehq/airbyte/pull/66772) | Update dependencies |
| 1.4.37 | 2025-09-24 | [66430](https://github.com/airbytehq/airbyte/pull/66430) | Update dependencies |
| 1.4.36 | 2025-09-09 | [65776](https://github.com/airbytehq/airbyte/pull/65776) | Update dependencies |
| 1.4.35 | 2025-08-23 | [65272](https://github.com/airbytehq/airbyte/pull/65272) | Update dependencies |
| 1.4.34 | 2025-08-09 | [64701](https://github.com/airbytehq/airbyte/pull/64701) | Update dependencies |
| 1.4.33 | 2025-08-02 | [64359](https://github.com/airbytehq/airbyte/pull/64359) | Update dependencies |
| 1.4.32 | 2025-07-26 | [64025](https://github.com/airbytehq/airbyte/pull/64025) | Update dependencies |
| 1.4.31 | 2025-07-19 | [63575](https://github.com/airbytehq/airbyte/pull/63575) | Update dependencies |
| 1.4.30 | 2025-07-12 | [62965](https://github.com/airbytehq/airbyte/pull/62965) | Update dependencies |
| 1.4.29 | 2025-07-05 | [62766](https://github.com/airbytehq/airbyte/pull/62766) | Update dependencies |
| 1.4.28 | 2025-06-28 | [62320](https://github.com/airbytehq/airbyte/pull/62320) | Update dependencies |
| 1.4.27 | 2025-06-21 | [61954](https://github.com/airbytehq/airbyte/pull/61954) | Update dependencies |
| 1.4.26 | 2025-06-14 | [60426](https://github.com/airbytehq/airbyte/pull/60426) | Update dependencies |
| 1.4.25 | 2025-05-10 | [59922](https://github.com/airbytehq/airbyte/pull/59922) | Update dependencies |
| 1.4.24 | 2025-05-03 | [59405](https://github.com/airbytehq/airbyte/pull/59405) | Update dependencies |
| 1.4.23 | 2025-04-26 | [58877](https://github.com/airbytehq/airbyte/pull/58877) | Update dependencies |
| 1.4.22 | 2025-04-19 | [58343](https://github.com/airbytehq/airbyte/pull/58343) | Update dependencies |
| 1.4.21 | 2025-04-12 | [57781](https://github.com/airbytehq/airbyte/pull/57781) | Update dependencies |
| 1.4.20 | 2025-04-05 | [57197](https://github.com/airbytehq/airbyte/pull/57197) | Update dependencies |
| 1.4.19 | 2025-03-29 | [56501](https://github.com/airbytehq/airbyte/pull/56501) | Update dependencies |
| 1.4.18 | 2025-03-22 | [55953](https://github.com/airbytehq/airbyte/pull/55953) | Update dependencies |
| 1.4.17 | 2025-03-08 | [55272](https://github.com/airbytehq/airbyte/pull/55272) | Update dependencies |
| 1.4.16 | 2025-03-01 | [54928](https://github.com/airbytehq/airbyte/pull/54928) | Update dependencies |
| 1.4.15 | 2025-02-22 | [54438](https://github.com/airbytehq/airbyte/pull/54438) | Update dependencies |
| 1.4.14 | 2025-02-15 | [53758](https://github.com/airbytehq/airbyte/pull/53758) | Update dependencies |
| 1.4.13 | 2025-02-08 | [53333](https://github.com/airbytehq/airbyte/pull/53333) | Update dependencies |
| 1.4.12 | 2025-02-01 | [52816](https://github.com/airbytehq/airbyte/pull/52816) | Update dependencies |
| 1.4.11 | 2025-01-25 | [52313](https://github.com/airbytehq/airbyte/pull/52313) | Update dependencies |
| 1.4.10 | 2025-01-18 | [51684](https://github.com/airbytehq/airbyte/pull/51684) | Update dependencies |
| 1.4.9 | 2025-01-11 | [51075](https://github.com/airbytehq/airbyte/pull/51075) | Update dependencies |
| 1.4.8 | 2024-12-28 | [50574](https://github.com/airbytehq/airbyte/pull/50574) | Update dependencies |
| 1.4.7 | 2024-12-21 | [50026](https://github.com/airbytehq/airbyte/pull/50026) | Update dependencies |
| 1.4.6 | 2024-12-14 | [49519](https://github.com/airbytehq/airbyte/pull/49519) | Update dependencies |
| 1.4.5 | 2024-12-12 | [49187](https://github.com/airbytehq/airbyte/pull/49187) | Update dependencies |
| 1.4.4 | 2024-12-11 | [48939](https://github.com/airbytehq/airbyte/pull/48939) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 1.4.3 | 2024-10-29 | [47732](https://github.com/airbytehq/airbyte/pull/47732) | Update dependencies |
| 1.4.2 | 2024-10-28 | [47449](https://github.com/airbytehq/airbyte/pull/47449) | Update dependencies |
| 1.4.1 | 2024-08-16 | [44196](https://github.com/airbytehq/airbyte/pull/44196) | Bump source-declarative-manifest version |
| 1.4.0 | 2024-08-15 | [44148](https://github.com/airbytehq/airbyte/pull/44148) | Refactor connector to manifest-only format |
| 1.3.17 | 2024-08-10 | [43545](https://github.com/airbytehq/airbyte/pull/43545) | Update dependencies |
| 1.3.16 | 2024-08-03 | [43254](https://github.com/airbytehq/airbyte/pull/43254) | Update dependencies |
| 1.3.15 | 2024-07-27 | [42663](https://github.com/airbytehq/airbyte/pull/42663) | Update dependencies |
| 1.3.14 | 2024-07-20 | [42382](https://github.com/airbytehq/airbyte/pull/42382) | Update dependencies |
| 1.3.13 | 2024-07-13 | [41713](https://github.com/airbytehq/airbyte/pull/41713) | Update dependencies |
| 1.3.12 | 2024-07-10 | [41423](https://github.com/airbytehq/airbyte/pull/41423) | Update dependencies |
| 1.3.11 | 2024-07-09 | [41311](https://github.com/airbytehq/airbyte/pull/41311) | Update dependencies |
| 1.3.10 | 2024-07-06 | [40941](https://github.com/airbytehq/airbyte/pull/40941) | Update dependencies |
| 1.3.9 | 2024-06-25 | [40381](https://github.com/airbytehq/airbyte/pull/40381) | Update dependencies |
| 1.3.8 | 2024-06-22 | [40177](https://github.com/airbytehq/airbyte/pull/40177) | Update dependencies |
| 1.3.7 | 2024-06-06 | [39173](https://github.com/airbytehq/airbyte/pull/39173) | [autopull] Upgrade base image to v1.2.2 |
| 1.3.6 | 2024-05-15 | [38195](https://github.com/airbytehq/airbyte/pull/38195) | Make connector compatible with builder |
| 1.3.5 | 2024-04-19 | [37162](https://github.com/airbytehq/airbyte/pull/37162) | Updating to 0.80.0 CDK |
| 1.3.4 | 2024-04-18 | [37162](https://github.com/airbytehq/airbyte/pull/37162) | Manage dependencies with Poetry. |
| 1.3.3 | 2024-04-15 | [37162](https://github.com/airbytehq/airbyte/pull/37162) | Base image migration: remove Dockerfile and use the python-connector-base image |
| 1.3.2 | 2024-04-12 | [37162](https://github.com/airbytehq/airbyte/pull/37162) | schema descriptions |
| 1.3.1 | 2024-01-29 | [34633](https://github.com/airbytehq/airbyte/pull/34633) | Add backoff policy for `Requested Items` stream |
| 1.3.0 | 2024-01-15 | [29126](https://github.com/airbytehq/airbyte/pull/29126) | Add `Requested Items` stream |
| 1.2.0 | 2023-08-06 | [29126](https://github.com/airbytehq/airbyte/pull/29126) | Migrated to Low-Code CDK |
| 1.1.0 | 2023-05-09 | [25929](https://github.com/airbytehq/airbyte/pull/25929) | Add stream for customer satisfaction survey responses endpoint |
| 1.0.0 | 2023-05-02 | [25743](https://github.com/airbytehq/airbyte/pull/25743) | Correct data types in tickets, agents and requesters schemas to match Freshservice API |
| 0.1.1 | 2021-12-28 | [9143](https://github.com/airbytehq/airbyte/pull/9143) | Update titles and descriptions |
| 0.1.0 | 2021-10-29 | [6967](https://github.com/airbytehq/airbyte/pull/6967) | 🎉 New Source: Freshservice |

</details>
