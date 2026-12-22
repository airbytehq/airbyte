# CheckDomainRating.com

This page contains the setup guide and reference information for the CheckDomainRating.com source connector.

[CheckDomainRating.com](https://checkdomainrating.com) gives any domain a rating from 0 to 100. The rating is an independent 0 to 100 logarithmic rating based on the number and authority of unique linking domains, computed from our own web-scale link index, refreshed monthly.

Use this connector to rate a list of domains, such as leads, partners or link prospects, and load the results into your warehouse next to the rest of your data. With a paid plan, it also syncs the list of monthly data files your plan covers, with a short-lived download link for each.

## Prerequisites

- A CheckDomainRating.com account. Signing up is free and needs only an email address.
- An API key. Any account can create one for free.

## Setup guide

### Step 1: Create an API key

1. Sign in at [checkdomainrating.com](https://checkdomainrating.com/en/account).
2. On your account page, create an API key. It starts with `cdr_`.
3. Copy the key straight away. It is shown only once. If you lose it, create a new one and the old one stops working.

### Step 2: Set up the CheckDomainRating.com connector in Airbyte

#### For Airbyte Cloud

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. In the left navigation bar, click **Sources**. In the top-right corner, click **+ New source**.
3. On the Set up the source page, select **CheckDomainRating.com** from the Source type dropdown.
4. Enter a name for the connector.
5. Enter your **API Key**.
6. Enter the **Domains** to rate, one per entry. A full web address such as `https://www.example.com/page` also works, and is rated as `example.com`.
7. Click **Set up source**.

#### For Airbyte Open Source

1. Navigate to the Airbyte Open Source dashboard.
2. In the left navigation bar, click **Sources**. In the top-right corner, click **+ New source**.
3. On the Set up the source page, select **CheckDomainRating.com** from the Source type dropdown.
4. Fill in the fields as described for Airbyte Cloud above.
5. Click **Set up source**.

## Supported sync modes

| Feature                       | Supported? |
| :---------------------------- | :--------- |
| Full Refresh Sync             | Yes        |
| Incremental Sync              | No         |
| Replicate Incremental Deletes | No         |
| SSL connection                | Yes        |
| Namespaces                    | No         |

## Supported Streams

| Stream      | Primary key | Sync modes   | Notes |
| :---------- | :---------- | :----------- | :---- |
| `ratings`   | `input`     | Full Refresh | One row per domain you entered: `input` (what you entered), `domain` (the main domain it names, or null) and `rating` (0 to 100, or null if the entry names no domain). |
| `downloads` | `month`     | Full Refresh | Needs a paid plan. One row per monthly data file: `month`, `filename`, `size_bytes`, `domain_count`, `etag`, `computed_at`, `url` and `url_expires_at`. With a free key this stream is skipped and the sync carries on. |

Ratings change once a month, when a new release comes out, so a daily or weekly sync is plenty.

## Limitations and troubleshooting

The connector sends your domains 100 at a time, which is the most one request takes.

A free key may make 25 requests a day, so it can rate up to 2,500 domains a day. The allowance resets at midnight UTC. When it runs out, the sync stops with a message saying so, rather than waiting until the next day. A paid plan lifts the daily limit. See [the plans](https://checkdomainrating.com/en/bulk-domain-rating-data).

If the API key is wrong, the connection check fails with a message saying the key was not accepted. Create a new key on your [account page](https://checkdomainrating.com/en/account).

Download links in the `downloads` stream work for a short time only. Use them soon after the sync, or sync again for fresh links.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject         |
| :------ | :--------- | :------------------------------------------------------- | :-------------- |
| 0.1.0   | 2026-11-06 | [PR_NUMBER](https://github.com/airbytehq/airbyte/pull/PR_NUMBER) | Initial release |

</details>
