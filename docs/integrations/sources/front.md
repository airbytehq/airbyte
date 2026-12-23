# Front
This page contains the setup guide and reference information for the [Front](https://app.frontapp.com) source connector.

## Documentation reference:
Visit `https://dev.frontapp.com/reference/introduction` for API documentation

## Authentication setup
`Source-front` uses bearer token authentication,
Visit `https://dev.frontapp.com/docs/create-and-revoke-api-tokens` for getting your API token.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key.  |  |
| `start_date` | `string` | Start date. `events` (by emission time) and `contacts` (by last update) are read from this date. Other streams ignore it.  |  |
| `page_limit` | `string` | Page limit. Page limit for the responses | 50 |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| events | id | DefaultPaginator | ✅ |  ✅  |
| inboxes | id | DefaultPaginator | ✅ |  ❌  |
| inboxes_channels | id | DefaultPaginator | ✅ |  ❌  |
| inboxes_conversations | id | DefaultPaginator | ✅ |  ✅  |
| inboxes_teammates | id | DefaultPaginator | ✅ |  ❌  |
| conversations | id | DefaultPaginator | ✅ |  ✅  |
| conversations_events | id | DefaultPaginator | ✅ |  ✅  |
| conversations_followers | id | DefaultPaginator | ✅ |  ❌  |
| conversations_inboxes |  | DefaultPaginator | ✅ |  ❌  |
| conversations_messages | id | DefaultPaginator | ✅ |  ✅  |
| links | id | DefaultPaginator | ✅ |  ❌  |
| accounts | id | DefaultPaginator | ✅ |  ✅  |
| accounts_contacts | id | DefaultPaginator | ✅ |  ✅  |
| contacts | id | DefaultPaginator | ✅ |  ✅  |
| channels | id | DefaultPaginator | ✅ |  ❌  |
| company_tags | id | DefaultPaginator | ✅ |  ✅  |
| teammates | id | DefaultPaginator | ✅ |  ❌  |
| tags | id | DefaultPaginator | ✅ |  ✅  |
| tags_children | id | DefaultPaginator | ✅ |  ✅  |
| teammates_tags | id | DefaultPaginator | ✅ |  ✅  |
| teams | id | DefaultPaginator | ✅ |  ❌  |
| teams_tags | id | DefaultPaginator | ✅ |  ✅  |
| contact_groups | id | DefaultPaginator | ✅ |  ❌  |
| conversations_drafts | id | DefaultPaginator | ✅ |  ✅  |
| contacts_notes |  | DefaultPaginator | ✅ |  ✅  |
| teammates_contact_groups | id | DefaultPaginator | ✅ |  ❌  |
| teams_contact_groups |  | DefaultPaginator | ✅ |  ❌  |
| knowledge_bases | id | DefaultPaginator | ✅ |  ✅  |
| knowledge_bases_articles |  | DefaultPaginator | ✅ |  ✅  |
| knowledge_bases_categories |  | DefaultPaginator | ✅ |  ✅  |
| message_template_folders | id | DefaultPaginator | ✅ |  ✅  |
| teams_signatures | id | DefaultPaginator | ✅ |  ❌  |
| message_templates | id | DefaultPaginator | ✅ |  ✅  |
| teammates_message_templates | id | DefaultPaginator | ✅ |  ❌  |
| teams_message_templates | id | DefaultPaginator | ✅ |  ✅  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| ------------------ | ------------ | --- | ---------------- |
| 1.0.1 | 2026-12-17 | [85892](https://github.com/airbytehq/airbyte/pull/85892) | Migrate `contact_groups`, `teammates_contact_groups`, and `teams_contact_groups` streams to the `contact_lists` endpoints (Front deprecated `contact_groups` on 2025-09-01). The `_links.self` and `_links.related.contacts` URLs may now contain `/contact_lists/` instead of `/contact_groups/` |
| 1.0.0 | 2026-12-08 | [94141](https://github.com/airbytehq/airbyte/pull/94141) | `events` and `contacts`: send `start_date` and the incremental cursor to the API (`q[after]`, `q[updated_after]`, one-day lookback). Syncs without a state now start at `start_date` for these streams. See the [migration guide](/integrations/sources/front-migrations#upgrading-to-100) |
| 0.0.66 | 2026-11-17 | [93196](https://github.com/airbytehq/airbyte/pull/93196) | Update dependencies |
| 0.0.65 | 2026-11-10 | [91517](https://github.com/airbytehq/airbyte/pull/91517) | Update dependencies |
| 0.0.64 | 2026-11-04 | [90381](https://github.com/airbytehq/airbyte/pull/90381) | Replace composite error handlers with single handlers |
| 0.0.63 | 2026-11-03 | [90570](https://github.com/airbytehq/airbyte/pull/90570) | Update dependencies |
| 0.0.62 | 2026-10-27 | [89873](https://github.com/airbytehq/airbyte/pull/89873) | Update dependencies |
| 0.0.61 | 2026-10-20 | [89197](https://github.com/airbytehq/airbyte/pull/89197) | Update dependencies |
| 0.0.60 | 2026-10-13 | [88618](https://github.com/airbytehq/airbyte/pull/88618) | Update dependencies |
| 0.0.59 | 2026-10-06 | [87826](https://github.com/airbytehq/airbyte/pull/87826) | Update dependencies |
| 0.0.58 | 2026-09-29 | [87171](https://github.com/airbytehq/airbyte/pull/87171) | Update dependencies |
| 0.0.57 | 2026-09-22 | [86638](https://github.com/airbytehq/airbyte/pull/86638) | Update dependencies |
| 0.0.56 | 2026-09-15 | [86056](https://github.com/airbytehq/airbyte/pull/86056) | Update dependencies |
| 0.0.55 | 2026-09-08 | [85457](https://github.com/airbytehq/airbyte/pull/85457) | Update dependencies |
| 0.0.54 | 2026-08-18 | [84588](https://github.com/airbytehq/airbyte/pull/84588) | Update dependencies |
| 0.0.53 | 2026-08-11 | [83935](https://github.com/airbytehq/airbyte/pull/83935) | Update dependencies |
| 0.0.52 | 2026-08-04 | [83439](https://github.com/airbytehq/airbyte/pull/83439) | Update dependencies |
| 0.0.51 | 2026-07-28 | [82907](https://github.com/airbytehq/airbyte/pull/82907) | Update dependencies |
| 0.0.50 | 2026-07-21 | [82422](https://github.com/airbytehq/airbyte/pull/82422) | Update dependencies |
| 0.0.49 | 2026-07-14 | [81839](https://github.com/airbytehq/airbyte/pull/81839) | Update dependencies |
| 0.0.48 | 2026-06-30 | [81066](https://github.com/airbytehq/airbyte/pull/81066) | Update dependencies |
| 0.0.47 | 2026-06-23 | [80463](https://github.com/airbytehq/airbyte/pull/80463) | Update dependencies |
| 0.0.46 | 2026-06-16 | [79853](https://github.com/airbytehq/airbyte/pull/79853) | Update dependencies |
| 0.0.45 | 2026-06-09 | [79289](https://github.com/airbytehq/airbyte/pull/79289) | Update dependencies |
| 0.0.44 | 2026-06-02 | [78728](https://github.com/airbytehq/airbyte/pull/78728) | Update dependencies |
| 0.0.43 | 2026-04-28 | [77235](https://github.com/airbytehq/airbyte/pull/77235) | Update dependencies |
| 0.0.42 | 2026-04-21 | [76586](https://github.com/airbytehq/airbyte/pull/76586) | Update dependencies |
| 0.0.41 | 2026-03-17 | [74966](https://github.com/airbytehq/airbyte/pull/74966) | Update dependencies |
| 0.0.40 | 2026-03-10 | [74529](https://github.com/airbytehq/airbyte/pull/74529) | Update dependencies |
| 0.0.39 | 2026-02-24 | [73773](https://github.com/airbytehq/airbyte/pull/73773) | Update dependencies |
| 0.0.38 | 2026-02-10 | [73066](https://github.com/airbytehq/airbyte/pull/73066) | Update dependencies |
| 0.0.37 | 2026-02-03 | [72591](https://github.com/airbytehq/airbyte/pull/72591) | Update dependencies |
| 0.0.36 | 2026-01-20 | [71925](https://github.com/airbytehq/airbyte/pull/71925) | Update dependencies |
| 0.0.35 | 2026-01-14 | [71419](https://github.com/airbytehq/airbyte/pull/71419) | Update dependencies |
| 0.0.34 | 2025-12-18 | [70580](https://github.com/airbytehq/airbyte/pull/70580) | Update dependencies |
| 0.0.33 | 2025-11-25 | [69499](https://github.com/airbytehq/airbyte/pull/69499) | Update dependencies |
| 0.0.32 | 2025-10-29 | [68808](https://github.com/airbytehq/airbyte/pull/68808) | Update dependencies |
| 0.0.31 | 2025-10-21 | [68426](https://github.com/airbytehq/airbyte/pull/68426) | Update dependencies |
| 0.0.30 | 2025-10-14 | [68073](https://github.com/airbytehq/airbyte/pull/68073) | Update dependencies |
| 0.0.29 | 2025-10-07 | [67298](https://github.com/airbytehq/airbyte/pull/67298) | Update dependencies |
| 0.0.28 | 2025-09-30 | [66776](https://github.com/airbytehq/airbyte/pull/66776) | Update dependencies |
| 0.0.27 | 2025-09-24 | [65759](https://github.com/airbytehq/airbyte/pull/65759) | Update dependencies |
| 0.0.26 | 2025-08-23 | [65245](https://github.com/airbytehq/airbyte/pull/65245) | Update dependencies |
| 0.0.25 | 2025-08-09 | [64779](https://github.com/airbytehq/airbyte/pull/64779) | Update dependencies |
| 0.0.24 | 2025-07-26 | [64049](https://github.com/airbytehq/airbyte/pull/64049) | Update dependencies |
| 0.0.23 | 2025-07-19 | [63572](https://github.com/airbytehq/airbyte/pull/63572) | Update dependencies |
| 0.0.22 | 2025-07-12 | [62961](https://github.com/airbytehq/airbyte/pull/62961) | Update dependencies |
| 0.0.21 | 2025-07-05 | [62780](https://github.com/airbytehq/airbyte/pull/62780) | Update dependencies |
| 0.0.20 | 2025-06-28 | [62366](https://github.com/airbytehq/airbyte/pull/62366) | Update dependencies |
| 0.0.19 | 2025-06-21 | [61963](https://github.com/airbytehq/airbyte/pull/61963) | Update dependencies |
| 0.0.18 | 2025-06-14 | [61281](https://github.com/airbytehq/airbyte/pull/61281) | Update dependencies |
| 0.0.17 | 2025-05-24 | [60416](https://github.com/airbytehq/airbyte/pull/60416) | Update dependencies |
| 0.0.16 | 2025-05-10 | [59920](https://github.com/airbytehq/airbyte/pull/59920) | Update dependencies |
| 0.0.15 | 2025-05-03 | [59422](https://github.com/airbytehq/airbyte/pull/59422) | Update dependencies |
| 0.0.14 | 2025-04-26 | [58309](https://github.com/airbytehq/airbyte/pull/58309) | Update dependencies |
| 0.0.13 | 2025-04-12 | [57819](https://github.com/airbytehq/airbyte/pull/57819) | Update dependencies |
| 0.0.12 | 2025-04-05 | [57276](https://github.com/airbytehq/airbyte/pull/57276) | Update dependencies |
| 0.0.11 | 2025-03-29 | [56476](https://github.com/airbytehq/airbyte/pull/56476) | Update dependencies |
| 0.0.10 | 2025-03-22 | [55932](https://github.com/airbytehq/airbyte/pull/55932) | Update dependencies |
| 0.0.9 | 2025-03-08 | [55298](https://github.com/airbytehq/airbyte/pull/55298) | Update dependencies |
| 0.0.8 | 2025-03-01 | [54987](https://github.com/airbytehq/airbyte/pull/54987) | Update dependencies |
| 0.0.7 | 2025-02-22 | [54437](https://github.com/airbytehq/airbyte/pull/54437) | Update dependencies |
| 0.0.6 | 2025-02-15 | [50584](https://github.com/airbytehq/airbyte/pull/50584) | Update dependencies |
| 0.0.5 | 2024-12-21 | [50005](https://github.com/airbytehq/airbyte/pull/50005) | Update dependencies |
| 0.0.4 | 2024-12-14 | [49536](https://github.com/airbytehq/airbyte/pull/49536) | Update dependencies |
| 0.0.3 | 2024-12-12 | [48960](https://github.com/airbytehq/airbyte/pull/48960) | Update dependencies |
| 0.0.2 | 2024-10-29 | [47759](https://github.com/airbytehq/airbyte/pull/47759) | Update dependencies |
| 0.0.1 | 2024-09-11 | [45387](https://github.com/airbytehq/airbyte/pull/45387) | Initial release by [@btkcodedev](https://github.com/btkcodedev) via Connector Builder |

</details>
