# Skip The Rest

[Skip The Rest](https://skiptherest.com) is a software directory that reads the prices makers of online software publish, and works out what a tool costs for a given number of people. This connector syncs what the tools your team uses cost at list price, day by day, and what changed at them. Each price comes with the maker's own page and the day it was last seen there.

Use it to put list prices beside what you really pay, to see what a bill becomes when the team grows, or to get an alert when a price goes up.

## Prerequisites

None. The [API](https://skiptherest.com/api) is free and needs no account and no key.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `software` | `array` | The tools your team uses. Each entry has `tool` (its name, or the address of its site) and `people` (for how many people). List a tool twice to compare two team sizes. | |
| `pay` | `string` | How you pay. `Whatever costs least over a year` includes paying for a year at once. `Only what can be stopped any month` leaves that out. | The price by the month |
| `start_date` | `string` | The day from which to read changes, as `YYYY-MM-DD`. | Every change on record |

The API covers the [kinds of software](https://skiptherest.com/kinds) that small teams use, such as booking, CRM, help desks, invoicing, newsletters, and time tracking. If a tool isn't covered, the sync fails and names it.

## Streams

| Stream Name | Endpoint | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|----------|-------------|------------|--------------------|----------------------|
| software_costs | `GET /cost` per tool and team size | tool, people, read_on | No pagination | ✅ | ❌ |
| software_changes | `GET /changed` per tool | tool, day, what, says | No pagination | ✅ | ✅ |
| kinds | `GET /kinds` | kind | No pagination | ✅ | ❌ |

### Stream notes

- **software_costs** is a snapshot with the day of the sync in `read_on`. Sync it as **Full Refresh | Append** once a day to keep a history.
- `a_month` and `a_year` are empty when a maker names no price, or when the price can't be worked out. `says` and `how` tell you which of the two.
- A price is in the currency its maker asks for, in `currency`. Nothing is converted.
- `seen_at` holds the maker's pages the price rests on, the words there, and the day they were last seen. Prices are checked again every 30 days, so read that day with the price.
- **software_changes** has price rises and cuts, plans that came or went, changed limits, and tools that stopped. It's empty when nothing changed at your tools since the start date.
- **kinds** lists what the API covers.

## Performance considerations

The API takes 120 requests a minute. The connector stays below that, and retries a 429 or a 5xx response. A sync costs one request for each tool and team size, one for each tool, and one for the kinds.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.1.0 | 2026-12-29 | [94657](https://github.com/airbytehq/airbyte/pull/94657) | New Source: Skip The Rest |

</details>
