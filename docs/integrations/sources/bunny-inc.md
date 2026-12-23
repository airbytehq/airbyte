# Bunny RevOps

Bunny provides a single platform for subscription management, billing, quoting, revenue recognition, and SaaS metrics.
[API Docs](https://docs.bunny.com/developer)

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `apikey` | `string` | API Key. A Bunny access token, sent as a `Bearer` token. Generate it for a Bunny API client application with the `standard:read` scope via the OAuth client-credentials flow described in [Authorizing API requests](https://docs.bunny.com/developer/using-the-graphql-api/authorizing-api-requests); tokens expire after the lifetime configured on the API client, so configure a long-lived token. |  |
| `subdomain` | `string` | Subdomain. The subdomain specific to your Bunny account or service (`https://<subdomain>.bunny.com`). |  |
| `start_date` | `string` | Start date.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| accounts | id | DefaultPaginator | ✅ |  ❌  |
| accountBalances | id | DefaultPaginator | ✅ |  ❌  |
| contacts | id | DefaultPaginator | ✅ |  ❌  |
| entities | id | DefaultPaginator | ✅ |  ❌  |
| invoices | id | DefaultPaginator | ✅ |  ❌  |
| invoiceItems | id | DefaultPaginator | ✅ |  ❌  |
| payments | id | DefaultPaginator | ✅ |  ❌  |
| products | id | DefaultPaginator | ✅ |  ❌  |
| plans | id | DefaultPaginator | ✅ |  ❌  |
| quotes | id | DefaultPaginator | ✅ |  ❌  |
| quote_charges | id | DefaultPaginator | ✅ |  ❌  |
| subscriptions | id | DefaultPaginator | ✅ |  ❌  |
| subscriptionCharges | id | DefaultPaginator | ✅ |  ❌  |
| transactions | id | DefaultPaginator | ✅ |  ❌  |
| tenants | id | DefaultPaginator | ✅ |  ❌  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.65 | 2026-12-08 | [94278](https://github.com/airbytehq/airbyte/pull/94278) | Validate `subdomain` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.64 | 2026-11-17 | [93094](https://github.com/airbytehq/airbyte/pull/93094) | Update dependencies |
| 0.0.63 | 2026-11-10 | [91382](https://github.com/airbytehq/airbyte/pull/91382) | Update dependencies |
| 0.0.62 | 2026-11-03 | [90461](https://github.com/airbytehq/airbyte/pull/90461) | Update dependencies |
| 0.0.61 | 2026-10-27 | [89796](https://github.com/airbytehq/airbyte/pull/89796) | Update dependencies |
| 0.0.60 | 2026-10-20 | [89140](https://github.com/airbytehq/airbyte/pull/89140) | Update dependencies |
| 0.0.59 | 2026-10-13 | [88547](https://github.com/airbytehq/airbyte/pull/88547) | Update dependencies |
| 0.0.58 | 2026-10-07 | [PR](https://github.com/airbytehq/airbyte/pull/88332) | Fix GraphQL queries rejected by the Bunny API (`quoteCharges` root field, removed fields on `tenants`/`entities`/`invoiceItems`/`transactions`, `subscriptions.cancellationDate`) and surface GraphQL errors instead of crashing |
| 0.0.57 | 2026-10-06 | [87769](https://github.com/airbytehq/airbyte/pull/87769) | Update dependencies |
| 0.0.56 | 2026-09-29 | [87095](https://github.com/airbytehq/airbyte/pull/87095) | Update dependencies |
| 0.0.55 | 2026-09-22 | [86552](https://github.com/airbytehq/airbyte/pull/86552) | Update dependencies |
| 0.0.54 | 2026-09-15 | [85969](https://github.com/airbytehq/airbyte/pull/85969) | Update dependencies |
| 0.0.53 | 2026-09-08 | [85397](https://github.com/airbytehq/airbyte/pull/85397) | Update dependencies |
| 0.0.52 | 2026-08-18 | [84477](https://github.com/airbytehq/airbyte/pull/84477) | Update dependencies |
| 0.0.51 | 2026-08-11 | [83852](https://github.com/airbytehq/airbyte/pull/83852) | Update dependencies |
| 0.0.50 | 2026-08-04 | [83383](https://github.com/airbytehq/airbyte/pull/83383) | Update dependencies |
| 0.0.49 | 2026-07-28 | [82812](https://github.com/airbytehq/airbyte/pull/82812) | Update dependencies |
| 0.0.48 | 2026-07-21 | [82331](https://github.com/airbytehq/airbyte/pull/82331) | Update dependencies |
| 0.0.47 | 2026-07-14 | [81740](https://github.com/airbytehq/airbyte/pull/81740) | Update dependencies |
| 0.0.46 | 2026-06-30 | [80971](https://github.com/airbytehq/airbyte/pull/80971) | Update dependencies |
| 0.0.45 | 2026-06-23 | [80376](https://github.com/airbytehq/airbyte/pull/80376) | Update dependencies |
| 0.0.44 | 2026-06-16 | [79786](https://github.com/airbytehq/airbyte/pull/79786) | Update dependencies |
| 0.0.43 | 2026-06-09 | [79232](https://github.com/airbytehq/airbyte/pull/79232) | Update dependencies |
| 0.0.42 | 2026-06-02 | [78603](https://github.com/airbytehq/airbyte/pull/78603) | Update dependencies |
| 0.0.41 | 2026-04-28 | [77174](https://github.com/airbytehq/airbyte/pull/77174) | Update dependencies |
| 0.0.40 | 2026-04-21 | [76533](https://github.com/airbytehq/airbyte/pull/76533) | Update dependencies |
| 0.0.39 | 2026-03-17 | [74909](https://github.com/airbytehq/airbyte/pull/74909) | Update dependencies |
| 0.0.38 | 2026-03-10 | [74634](https://github.com/airbytehq/airbyte/pull/74634) | Update dependencies |
| 0.0.37 | 2026-03-03 | [74201](https://github.com/airbytehq/airbyte/pull/74201) | Update dependencies |
| 0.0.36 | 2026-02-17 | [73439](https://github.com/airbytehq/airbyte/pull/73439) | Update dependencies |
| 0.0.35 | 2026-02-10 | [71494](https://github.com/airbytehq/airbyte/pull/71494) | Update dependencies |
| 0.0.34 | 2025-12-18 | [70629](https://github.com/airbytehq/airbyte/pull/70629) | Update dependencies |
| 0.0.33 | 2025-11-25 | [69973](https://github.com/airbytehq/airbyte/pull/69973) | Update dependencies |
| 0.0.32 | 2025-11-18 | [69441](https://github.com/airbytehq/airbyte/pull/69441) | Update dependencies |
| 0.0.31 | 2025-10-29 | [68737](https://github.com/airbytehq/airbyte/pull/68737) | Update dependencies |
| 0.0.30 | 2025-10-21 | [68223](https://github.com/airbytehq/airbyte/pull/68223) | Update dependencies |
| 0.0.29 | 2025-10-14 | [67860](https://github.com/airbytehq/airbyte/pull/67860) | Update dependencies |
| 0.0.28 | 2025-10-07 | [67204](https://github.com/airbytehq/airbyte/pull/67204) | Update dependencies |
| 0.0.27 | 2025-09-30 | [66314](https://github.com/airbytehq/airbyte/pull/66314) | Update dependencies |
| 0.0.26 | 2025-08-23 | [65340](https://github.com/airbytehq/airbyte/pull/65340) | Update dependencies |
| 0.0.25 | 2025-07-12 | [63050](https://github.com/airbytehq/airbyte/pull/63050) | Update dependencies |
| 0.0.24 | 2025-06-15 | [61624](https://github.com/airbytehq/airbyte/pull/61624) | Update dependencies |
| 0.0.23 | 2025-05-17 | [60646](https://github.com/airbytehq/airbyte/pull/60646) | Update dependencies |
| 0.0.22 | 2025-05-10 | [59789](https://github.com/airbytehq/airbyte/pull/59789) | Update dependencies |
| 0.0.21 | 2025-05-03 | [59363](https://github.com/airbytehq/airbyte/pull/59363) | Update dependencies |
| 0.0.20 | 2025-04-26 | [58687](https://github.com/airbytehq/airbyte/pull/58687) | Update dependencies |
| 0.0.19 | 2025-04-19 | [58285](https://github.com/airbytehq/airbyte/pull/58285) | Update dependencies |
| 0.0.18 | 2025-04-12 | [57638](https://github.com/airbytehq/airbyte/pull/57638) | Update dependencies |
| 0.0.17 | 2025-04-05 | [57147](https://github.com/airbytehq/airbyte/pull/57147) | Update dependencies |
| 0.0.16 | 2025-03-29 | [56582](https://github.com/airbytehq/airbyte/pull/56582) | Update dependencies |
| 0.0.15 | 2025-03-22 | [56088](https://github.com/airbytehq/airbyte/pull/56088) | Update dependencies |
| 0.0.14 | 2025-03-08 | [55420](https://github.com/airbytehq/airbyte/pull/55420) | Update dependencies |
| 0.0.13 | 2025-03-01 | [54840](https://github.com/airbytehq/airbyte/pull/54840) | Update dependencies |
| 0.0.12 | 2025-02-22 | [54260](https://github.com/airbytehq/airbyte/pull/54260) | Update dependencies |
| 0.0.11 | 2025-02-15 | [53915](https://github.com/airbytehq/airbyte/pull/53915) | Update dependencies |
| 0.0.10 | 2025-02-08 | [53442](https://github.com/airbytehq/airbyte/pull/53442) | Update dependencies |
| 0.0.9 | 2025-02-01 | [52912](https://github.com/airbytehq/airbyte/pull/52912) | Update dependencies |
| 0.0.8 | 2025-01-25 | [52154](https://github.com/airbytehq/airbyte/pull/52154) | Update dependencies |
| 0.0.7 | 2025-01-18 | [51720](https://github.com/airbytehq/airbyte/pull/51720) | Update dependencies |
| 0.0.6 | 2025-01-11 | [51283](https://github.com/airbytehq/airbyte/pull/51283) | Update dependencies |
| 0.0.5 | 2024-12-28 | [50470](https://github.com/airbytehq/airbyte/pull/50470) | Update dependencies |
| 0.0.4 | 2024-12-21 | [50190](https://github.com/airbytehq/airbyte/pull/50190) | Update dependencies |
| 0.0.3 | 2024-12-14 | [49555](https://github.com/airbytehq/airbyte/pull/49555) | Update dependencies |
| 0.0.2 | 2024-12-12 | [49007](https://github.com/airbytehq/airbyte/pull/49007) | Update dependencies |
| 0.0.1 | 2024-10-29 | | Initial release by [@tbpeders](https://github.com/tbpeders) via Connector Builder |

</details>
