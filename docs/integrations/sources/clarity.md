# Clarity
Microsoft Clarity Data Export API (v1). Exposes the `project-live-insights` endpoint, which returns Clarity dashboard metrics for the last 1-3 days, optionally broken down by up to three dimensions.

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_token` | `string` | API token. Clarity Data Export API token (JWT). Create it as a project admin in Clarity: Settings &gt; Data Export &gt; Generate new API token. The token is scoped to a single Clarity project. |  |
| `dimension1` | `string` | Dimension 1. Optional first breakdown dimension. Leave empty for project totals. Note: Microsoft documents this dimension as &quot;Country/Region&quot; but the API generally accepts &quot;Country&quot; - if one returns 400, try the other. |  |
| `dimension2` | `string` | Dimension 2. Optional second breakdown dimension. |  |
| `dimension3` | `string` | Dimension 3. Optional third breakdown dimension. |  |
| `num_of_days` | `string` | Number of days. How much history to request, relative to the moment of the API call: 1 = last 24 hours, 2 = last 48 hours, 3 = last 72 hours. Clarity does not serve data older than 3 days. | 3 |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| project_live_insights | metricName | NoPagination | ✅ |  ❌  |

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.0.1 | 2026-12-23 | | Initial release by [@wouterremmers](https://github.com/wouterremmers) via Connector Builder |

</details>
