# DarkEye

[DarkEye](https://darkeye.io) runs two threat-intelligence products with public APIs: [HaveIBeenRansom](https://haveibeenransom.com), which indexes ransomware leak-site victims and data breaches, and [Breach House](https://breach.house), which tracks ransomware victims, data breaches, leaked lead lists and stealer logs. This connector looks up the domains you list in each product you have a key for and syncs what it finds, so you can track your own or your suppliers' exposure next to your other security data.

## Prerequisites

- At least one API key:
  - **HaveIBeenRansom:** the API token from your profile on haveibeenransom.com. Every plan comes with a daily request quota.
  - **Breach House:** the API token from your panel on breach.house.
- The domains to look up.

Each product's key is optional. A product without a key is never called and its streams are left out of the catalog. The connection check reads every stream of each product that has a key.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `domains` | `array` | Domains to look up, for example `example.com`. | |
| `hibr_api_key` | `string` | HaveIBeenRansom API token, sent as a Bearer token. Leave empty to skip the `hibr_*` streams. | |
| `breach_house_api_key` | `string` | Breach House API token, sent as a Bearer token. Leave empty to skip the `breach_house_*` streams. | |
| `breach_house_limit` | `integer` | Maximum Breach House results per section and domain (up to 200). | 200 |

## Streams

| Stream Name | Endpoint | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|----------|-------------|------------|--------------------|----------------------|
| hibr_ransomware | `GET /api/metadata/domain/{domain}/{page}?dataset=ransomware` | id, domain | Page number (20 per page) | ✅ | ❌ |
| hibr_breaches | `GET /api/metadata/domain/{domain}/{page}?dataset=breach` | id, domain | Page number (20 per page) | ✅ | ❌ |
| breach_house_ransomware | `GET /api/v1/search?q={domain}` (`ransomware`) | id, domain | No pagination | ✅ | ❌ |
| breach_house_breaches | `GET /api/v1/search?q={domain}` (`breaches`) | id, domain | No pagination | ✅ | ❌ |
| breach_house_leads | `GET /api/v1/search?q={domain}` (`leads`) | id, domain | No pagination | ✅ | ❌ |
| breach_house_stealers | `GET /api/v1/search?q={domain}` (`stealers`) | id, domain | No pagination | ✅ | ❌ |

Every record has `product` (`HaveIBeenRansom` or `Breach House`), `category` (`ransomware`, `breach`, `lead` or `stealer`) and the `domain` it was found for, so the streams can be combined into one table.

### Stream notes

- The HaveIBeenRansom streams return metadata about each source (company, group, post title, country and dates). They do not return the leaked records themselves.
- Breach House answers all four sections in one search, so each of its streams makes one request per domain. Each section is capped at `breach_house_limit` results.

### Error handling

- 401 and 403 fail the sync as a configuration error (wrong key, or a plan without API access).
- A HaveIBeenRansom 429 means the daily quota is used up. The quota resets once a day, so the sync fails instead of retrying.
- Breach House 429 and 5xx responses are retried, honoring `Retry-After`, then with exponential backoff.

## Limitations

- HaveIBeenRansom counts every page as one request against your plan's daily quota.
- Breach House returns at most 200 results per section and domain.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.1.0 | 2026-12-15 | [94546](https://github.com/airbytehq/airbyte/pull/94546) | New Source: DarkEye |

</details>
