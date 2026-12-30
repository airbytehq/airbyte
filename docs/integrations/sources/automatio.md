# Automatio

[Automatio](https://automatio.ai) is an AI agent for automation, coding and research. This connector reads the results of web searches, the text of web pages, and the tasks of your account with their results, through the [Automatio API](https://automatio.ai/api-docs).

## Prerequisites

- An Automatio account and an API key, made under [Integrations, API keys](https://automatio.ai/integrations?tab=api-keys). An account starts free with 1,000 credits.
- For the streams `tasks` and `task_results`: a key with agent runs switched on.

## Setup guide

1. In Airbyte, create a new source and select **Automatio**.
2. Enter your **API Key**.
3. Add **Queries** for the stream `search_results`, **URLs** for the stream `pages`, or both.
4. Optionally set the **Country**, the **Language** and the **Start date**.
5. Select **Set up source**. The connection check reads your key's own details, which costs no credits.

## Configuration

| Input        | Type     | Description                                                                                       | Default Value |
| ------------ | -------- | ------------------------------------------------------------------------------------------------- | ------------- |
| `api_key`    | `string` | Your Automatio API key, sent as a Bearer token.                                                   |               |
| `queries`    | `array`  | The searches for the stream `search_results`. Each costs 1 credit per sync.                       |               |
| `urls`       | `array`  | The pages for the stream `pages`. Each costs 1 credit per sync.                                   |               |
| `country`    | `string` | Optional. Two-letter country code for the searches, such as `us` or `de`.                         |               |
| `language`   | `string` | Optional. Two-letter language code for the searches, such as `en` or `de`.                        |               |
| `start_date` | `string` | Optional. Leave out tasks that last changed before this date, for example `2027-01-01T00:00:00Z`. |               |

## Streams

| Stream Name    | Endpoint                          | Primary Key   | Pagination            | Supports Full Sync | Supports Incremental |
| -------------- | --------------------------------- | ------------- | --------------------- | ------------------ | -------------------- |
| api_key        | `GET /api/v1/me`                  |               | No pagination         | ✅                 | ❌                   |
| search_results | `POST /api/v1/tools/web_search`   | query, url    | One request per query | ✅                 | ❌                   |
| pages          | `POST /api/v1/tools/web_read_url` | requested_url | One request per page  | ✅                 | ❌                   |
| tasks          | `GET /api/v1/agent/jobs`          | jobId         | Cursor                | ✅                 | ✅                   |
| task_results   | `GET /api/v1/agent/{jobId}`       | jobId         | One request per task  | ✅                 | ❌                   |

### Stream notes

- **api_key** is one row about the key: its name, what it may use and its limits. The connection check reads it.
- **search_results** and **pages** are what the web shows at the time of the sync. To keep a history, sync them with **Full Refresh | Append**; `searched_at` and `read_at` hold the time.
- **pages** has the main content of each page as Markdown.
- **tasks** is incremental on `updatedAt`. The API has no date filter, so each sync reads the whole list and leaves out the tasks that did not change.
- **task_results** has the answers of completed tasks.

### Error handling

- 401, 402 and 403 fail the sync as a configuration error with Automatio's own message: the key was refused, the credits ran out, or the key lacks a permission.
- 429 is retried after the wait the API asks for, and server errors with exponential backoff, up to 4 times.
- A page that cannot be read is left out, and the sync log says why. The other pages still load.

## Limitations

- Each sync runs every query and reads every page again.
- The connector does not start tasks. It reads the ones you started elsewhere.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject               |
| ------- | ---------- | -------------------------------------------------------- | --------------------- |
| 0.1.0   | 2026-12-30 | [PRNUM](https://github.com/airbytehq/airbyte/pull/PRNUM) | New Source: Automatio |

</details>
