# iGaming Tools

[iGaming Tools](https://i-gaming.tools/) is a data API about online slot games, not a casino. It collects slot game specs from the playable demos that game providers publish: RTP variants, volatility, maximum win, mechanic, release date and bonus features. It also keeps profiles of slot game providers, a list of gambling regulators and a feed of industry news from provider and regulator websites.

This source connector syncs the slot catalog, providers, regulators and news through the [iGaming Tools REST API](https://i-gaming.tools/docs/).

## Prerequisites

- An iGaming Tools API key. The key is free: sign up at [i-gaming.tools](https://i-gaming.tools/login/) and create a key on your [account page](https://i-gaming.tools/account/).

## Setup guide

1. Create an API key on your [iGaming Tools account page](https://i-gaming.tools/account/).
2. In Airbyte, create a new source and select **iGaming Tools**.
3. Paste the key into **API Key**. Optionally set **Start Date** to limit the first slots sync to recently updated games.
4. Save the source.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key. Your iGaming Tools API key. |  |
| `start_date` | `string` | Start Date. Optional. Sync slots updated on or after this UTC date-time, for example 2024-01-01T00:00:00Z. | 2020-01-01T00:00:00Z |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| slots | slug | DefaultPaginator | ✅ |  ✅  |
| providers | slug | DefaultPaginator | ✅ |  ❌  |
| regulators | slug | DefaultPaginator | ✅ |  ❌  |
| news | id | DefaultPaginator | ✅ |  ❌  |

- `slots`: one record per slot game, with provider, game category, default RTP, volatility, maximum win, mechanic, release date, demo link and last update time.
- `providers`: slot game providers, with aliases and the number of news articles linked to each.
- `regulators`: gambling regulators, with aliases and the number of news articles linked to each.
- `news`: industry news articles, newest first, with the English title, publication time, original language, the related provider or regulator, and a link to the original article.

The `slots` stream supports incremental sync on `updated_at`: each sync asks the API only for slots updated since the last saved state (or since **Start Date** on the first sync). Use **Incremental | Append + Deduped** to keep one row per slot.

`providers`, `regulators` and `news` use full refresh. The provider and regulator lists are small and have no update time. News articles can be discovered some time after their publication date, so an incremental cursor on `published_at` could miss records. Use **Full Refresh | Overwrite** or **Full Refresh | Overwrite + Deduped** for these streams.

This connector does not sync full slot records (all RTP variants, bonus buy options, themes, features, symbols) or full provider profiles. They come from per-item endpoints described in the [API documentation](https://i-gaming.tools/docs/).

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.1 | 2026-12-12 | | Initial release |

</details>
