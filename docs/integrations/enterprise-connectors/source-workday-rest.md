---
dockerRepository: airbyte/source-workday-rest
enterprise-connector: true
---
# Source Workday REST

<HideInUI>

:::info We no longer sell this connector

Airbyte no longer sells this connector, but we continue to support it if you purchased it in the past.

:::

</HideInUI>

Airbyte's [Workday](https://workday.com) enterprise source connector currently offers the following features:

- Incremental as well as Full Refresh [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode). Note that incremental syncs are only supported for specific streams.
- Reliable replication at any size with [checkpointing](https://docs.airbyte.com/understanding-airbyte/airbyte-protocol/#state--checkpointing).
- Support for REST API Workday streams.

## Features

| Feature                       | Supported? |
|:------------------------------|:-----------|
| Full Refresh Sync             | Yes        |
| Incremental Sync              | Yes        |
| Replicate Incremental Deletes | No         |
| SSL connection                | Yes        |
| Namespaces                    | No         |

## Prerequisites

- Workday tenant - The Organization ID for your Workday environment. To find it, log in to Workday and go to **My Account > Organization ID**. Use only letters, digits, hyphens (-), and underscores (_).
- Workday hostname - To find it, log in to Workday, search for “Public Web Service,” and select the appropriate report. In the ellipsis (...) menu, select **Web Service > View WSDL**. Copy only the hostname from the URL, without `https://`, a port, or a path.
- Access token - An OAuth 2.0 access token for API client integrations. More information and instructions can be found in the Workday community documentation for your environment about creating and registering a Workday API Client. If you are using Airbyte Teams, when registering the API Client for Airbyte, you can use https://cloud.airbyte.com/auth_flow for the Redirection URI field . If you are using Self-Managed Enterprise, you can use the URL of your Airbyte deployment instead.

## Setup Guide

1. Log into your Airbyte Cloud account.
2. Click Sources and then click **+ New source**.
3. On the Set up the source page, select Workday REST.
4. Enter a name for the Workday connector.
5. Enter the Tenant and Hostname for your Workday environment.
6. Enter the access token.
7. **Start Date (Optional)** is the earliest date for data that will be synced. If a date is not specified, all data from the last 2 years will be synced.
8. Click Set up source.

## Configuration

You can set **Number of concurrent threads** to control how many worker threads Airbyte uses during the sync. Valid values are `1` through `50`. The default is `20`.

## Supported sync modes

The Workday REST source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

- Full Refresh
- Incremental for the following streams:
  - Worker Payslips
  - Worker Time Off Entries

## Supported Streams

The Workday REST connector supports the following streams:

- Jobs
- Job Families
- Job Profiles
- People
- Workers
- Workers Direct Reports
- Worker History
- Worker Payslips (Incremental)
- Worker Time Off Entries (Incremental)

## Changelog

<details>
  <summary>Expand to review</summary>

- 0.1.1 (2026-12-08, [519](https://github.com/airbytehq/airbyte-enterprise/pull/519)): Validate the Workday hostname and tenant ID before connecting, and send requests only to the configured host. Normalize legacy hosts with a trailing slash, `/ccx`, `:443`, or a trailing dot. Upgrade the source-declarative-manifest base image to 7.53.0.
- 0.1.0

</details>
