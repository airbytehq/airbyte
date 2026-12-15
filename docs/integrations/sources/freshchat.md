# Freshchat
Freshchat is a cloud based messaging solution that allows you to effectively interact with your business users. It provides an efficient messaging service for lead generation, customer engagement, and customer support and thereby, makes your business competent.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key.  |  |
| `start_date` | `string` | Start date.  |  |
| `account_name` | `string` | Account Name. The unique account name for your Freshchat instance |  |

To get started, and obtain the API key;
- navigate to Admin > CONFIGURE > API Tokens page
- click the Generate Token button. The authentication server returns the access token.

See more in the [API doc](https://developers.freshchat.com/api/#authentication)

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| account | account_id | DefaultPaginator | ✅ |  ❌  |
| users | id | DefaultPaginator | ✅ |  ✅  |
| users_conversations | id | No pagination | ✅ |  ❌  |
| conversations | conversation_id | No pagination | ✅ |  ✅  |
| conversations_messages | id | DefaultPaginator | ✅ |  ✅  |
| conversations_properties | id | No pagination | ✅ |  ❌  |
| agents | id | DefaultPaginator | ✅ |  ✅  |
| groups | id | DefaultPaginator | ✅ |  ❌  |
| channels | id | DefaultPaginator | ✅ |  ✅  |
| roles | id | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
|---------|------|--------------|---------|
| 0.0.66 | 2026-12-08 | [94290](https://github.com/airbytehq/airbyte/pull/94290) | Validate `account_name` before building request URLs and update to `source-declarative-manifest` `7.50.5` |
| 0.0.65 | 2026-11-17 | [93188](https://github.com/airbytehq/airbyte/pull/93188) | Update dependencies |
| 0.0.64 | 2026-11-10 | [91492](https://github.com/airbytehq/airbyte/pull/91492) | Update dependencies |
| 0.0.63 | 2026-11-03 | [90547](https://github.com/airbytehq/airbyte/pull/90547) | Update dependencies |
| 0.0.62 | 2026-10-27 | [89891](https://github.com/airbytehq/airbyte/pull/89891) | Update dependencies |
| 0.0.61 | 2026-10-20 | [89193](https://github.com/airbytehq/airbyte/pull/89193) | Update dependencies |
| 0.0.60 | 2026-10-13 | [88630](https://github.com/airbytehq/airbyte/pull/88630) | Update dependencies |
| 0.0.59 | 2026-10-06 | [87761](https://github.com/airbytehq/airbyte/pull/87761) | Update dependencies |
| 0.0.58 | 2026-09-29 | [87185](https://github.com/airbytehq/airbyte/pull/87185) | Update dependencies |
| 0.0.57 | 2026-09-22 | [86622](https://github.com/airbytehq/airbyte/pull/86622) | Update dependencies |
| 0.0.56 | 2026-09-15 | [86051](https://github.com/airbytehq/airbyte/pull/86051) | Update dependencies |
| 0.0.55 | 2026-09-08 | [85498](https://github.com/airbytehq/airbyte/pull/85498) | Update dependencies |
| 0.0.54 | 2026-08-18 | [84591](https://github.com/airbytehq/airbyte/pull/84591) | Update dependencies |
| 0.0.53 | 2026-08-11 | [83950](https://github.com/airbytehq/airbyte/pull/83950) | Update dependencies |
| 0.0.52 | 2026-08-04 | [83462](https://github.com/airbytehq/airbyte/pull/83462) | Update dependencies |
| 0.0.51 | 2026-07-28 | [82898](https://github.com/airbytehq/airbyte/pull/82898) | Update dependencies |
| 0.0.50 | 2026-07-21 | [82401](https://github.com/airbytehq/airbyte/pull/82401) | Update dependencies |
| 0.0.49 | 2026-07-14 | [81809](https://github.com/airbytehq/airbyte/pull/81809) | Update dependencies |
| 0.0.48 | 2026-06-30 | [81085](https://github.com/airbytehq/airbyte/pull/81085) | Update dependencies |
| 0.0.47 | 2026-06-23 | [80478](https://github.com/airbytehq/airbyte/pull/80478) | Update dependencies |
| 0.0.46 | 2026-06-16 | [79833](https://github.com/airbytehq/airbyte/pull/79833) | Update dependencies |
| 0.0.45 | 2026-06-09 | [79329](https://github.com/airbytehq/airbyte/pull/79329) | Update dependencies |
| 0.0.44 | 2026-06-02 | [78696](https://github.com/airbytehq/airbyte/pull/78696) | Update dependencies |
| 0.0.43 | 2026-04-28 | [77249](https://github.com/airbytehq/airbyte/pull/77249) | Update dependencies |
| 0.0.42 | 2026-04-21 | [76606](https://github.com/airbytehq/airbyte/pull/76606) | Update dependencies |
| 0.0.41 | 2026-03-17 | [74947](https://github.com/airbytehq/airbyte/pull/74947) | Update dependencies |
| 0.0.40 | 2026-03-03 | [74186](https://github.com/airbytehq/airbyte/pull/74186) | Update dependencies |
| 0.0.39 | 2026-02-17 | [73371](https://github.com/airbytehq/airbyte/pull/73371) | Update dependencies |
| 0.0.38 | 2026-02-10 | [73138](https://github.com/airbytehq/airbyte/pull/73138) | Update dependencies |
| 0.0.37 | 2026-02-03 | [72552](https://github.com/airbytehq/airbyte/pull/72552) | Update dependencies |
| 0.0.36 | 2026-01-20 | [71982](https://github.com/airbytehq/airbyte/pull/71982) | Update dependencies |
| 0.0.35 | 2026-01-14 | [71612](https://github.com/airbytehq/airbyte/pull/71612) | Update dependencies |
| 0.0.34 | 2025-12-18 | [70574](https://github.com/airbytehq/airbyte/pull/70574) | Update dependencies |
| 0.0.33 | 2025-11-25 | [69975](https://github.com/airbytehq/airbyte/pull/69975) | Update dependencies |
| 0.0.32 | 2025-11-18 | [69471](https://github.com/airbytehq/airbyte/pull/69471) | Update dependencies |
| 0.0.31 | 2025-10-29 | [68784](https://github.com/airbytehq/airbyte/pull/68784) | Update dependencies |
| 0.0.30 | 2025-10-21 | [68422](https://github.com/airbytehq/airbyte/pull/68422) | Update dependencies |
| 0.0.29 | 2025-10-14 | [68051](https://github.com/airbytehq/airbyte/pull/68051) | Update dependencies |
| 0.0.28 | 2025-10-07 | [67305](https://github.com/airbytehq/airbyte/pull/67305) | Update dependencies |
| 0.0.27 | 2025-09-30 | [66769](https://github.com/airbytehq/airbyte/pull/66769) | Update dependencies |
| 0.0.26 | 2025-09-24 | [66429](https://github.com/airbytehq/airbyte/pull/66429) | Update dependencies |
| 0.0.25 | 2025-09-09 | [65823](https://github.com/airbytehq/airbyte/pull/65823) | Update dependencies |
| 0.0.24 | 2025-08-23 | [65255](https://github.com/airbytehq/airbyte/pull/65255) | Update dependencies |
| 0.0.23 | 2025-08-09 | [64667](https://github.com/airbytehq/airbyte/pull/64667) | Update dependencies |
| 0.0.22 | 2025-08-02 | [64388](https://github.com/airbytehq/airbyte/pull/64388) | Update dependencies |
| 0.0.21 | 2025-07-26 | [64035](https://github.com/airbytehq/airbyte/pull/64035) | Update dependencies |
| 0.0.20 | 2025-07-19 | [63576](https://github.com/airbytehq/airbyte/pull/63576) | Update dependencies |
| 0.0.19 | 2025-07-12 | [62991](https://github.com/airbytehq/airbyte/pull/62991) | Update dependencies |
| 0.0.18 | 2025-07-05 | [62819](https://github.com/airbytehq/airbyte/pull/62819) | Update dependencies |
| 0.0.17 | 2025-06-28 | [62370](https://github.com/airbytehq/airbyte/pull/62370) | Update dependencies |
| 0.0.16 | 2025-06-21 | [61945](https://github.com/airbytehq/airbyte/pull/61945) | Update dependencies |
| 0.0.15 | 2025-06-14 | [61209](https://github.com/airbytehq/airbyte/pull/61209) | Update dependencies |
| 0.0.14 | 2025-05-24 | [60425](https://github.com/airbytehq/airbyte/pull/60425) | Update dependencies |
| 0.0.13 | 2025-05-10 | [60048](https://github.com/airbytehq/airbyte/pull/60048) | Update dependencies |
| 0.0.12 | 2025-05-03 | [59403](https://github.com/airbytehq/airbyte/pull/59403) | Update dependencies |
| 0.0.11 | 2025-04-26 | [58887](https://github.com/airbytehq/airbyte/pull/58887) | Update dependencies |
| 0.0.10 | 2025-04-19 | [57771](https://github.com/airbytehq/airbyte/pull/57771) | Update dependencies |
| 0.0.9 | 2025-04-05 | [57204](https://github.com/airbytehq/airbyte/pull/57204) | Update dependencies |
| 0.0.8 | 2025-03-29 | [56505](https://github.com/airbytehq/airbyte/pull/56505) | Update dependencies |
| 0.0.7 | 2025-03-22 | [55960](https://github.com/airbytehq/airbyte/pull/55960) | Update dependencies |
| 0.0.6 | 2025-03-08 | [55295](https://github.com/airbytehq/airbyte/pull/55295) | Update dependencies |
| 0.0.5 | 2025-03-01 | [54991](https://github.com/airbytehq/airbyte/pull/54991) | Update dependencies |
| 0.0.4 | 2025-02-22 | [54427](https://github.com/airbytehq/airbyte/pull/54427) | Update dependencies |
| 0.0.3 | 2025-02-15 | [53784](https://github.com/airbytehq/airbyte/pull/53784) | Update dependencies |
| 0.0.2 | 2025-02-08 | [47591](https://github.com/airbytehq/airbyte/pull/47591) | Update dependencies |
| 0.0.1 | 2024-09-22 | | Initial release by [@topefolorunso](https://github.com/topefolorunso) via Connector Builder |

</details>
