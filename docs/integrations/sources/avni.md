# Avni

This page contains the setup guide and reference information for the Avni source connector.

## Prerequisites

- Username of Avni account
- Password of Avni account

## Setup guide

### Step 1: Set up an Avni account

1. Signup on [Avni](https://avniproject.org/) to create an account.
2. Create Forms for Subjects Registrations, Programs Enrolment, Program Encounter using Avni Web Console -> [Getting Started](https://avniproject.org/getting-started/)
3. Register Subjects, Enrol them in Program using Avni Android Application [Here](https://play.google.com/store/apps/details?id=com.openchsclient&hl=en&gl=US)

### Step 2: Set up the Avni connector in Airbyte

**For Airbyte Open Source:**

1. Go to local Airbyte page.
2. In the left navigation bar, click **Sources**. In the top-right corner, click **+ New Source**.
3. On the source setup page, select **Avni** from the Source type dropdown and enter a name for this connector.
4. Enter the **username** and **password** of your Avni account
5. Enter the **lastModifiedDateTime**, ALl the data which have been updated since this time will be returned. The Value should be specified in "yyyy-MM-dd'T'HH:mm:ss.SSSz", e.g. "2000-10-31T01:30:00.000Z". If all the data needed to be fetch keep this parameter to any old date or use e.g. date.
6. Click **Set up source**.

## Supported sync modes

The Avni source connector supports the following[ sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):
​

- [Full Refresh - Overwrite](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-overwrite)
- [Full Refresh - Append](https://docs.airbyte.com/understanding-airbyte/connections/full-refresh-append)
- [Incremental Sync - Append](https://docs.airbyte.com/understanding-airbyte/connections/incremental-append)
- Recommended: [Incremental Sync - Append and Deduped](https://docs.airbyte.com/platform/using-airbyte/core-concepts/sync-modes/incremental-append-deduped)

## Supported Streams

Avni Source connector Support Following Streams:

- **Subjects Stream** : This stream provides details of registered subjects. You can retrieve information about subjects who have been registered in the system.
- **Program Enrolment Stream** : This stream provides program enrolment data. You can obtain information about subjects who have enrolled in programs.
- **Program Encounter Stream**, This stream provides data about encounters that occur within programs. You can retrieve information about all the encounters that have taken place within programs.
- **Subject Encounter Stream**, This stream provides data about encounters involving subjects, excluding program encounters. You can obtain information about all the encounters that subjects have had outside of program-encounter.

avirajsingh7 marked this conversation as resolved.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| 0.1.2 | 2026-10-06 | [88141](https://github.com/airbytehq/airbyte/pull/88141) | Migrate to manifest-only and replace the custom Cognito authenticator with declarative authentication; removes the boto3 dependency. |
| 0.1.6 | 2026-11-17 | [93066](https://github.com/airbytehq/airbyte/pull/93066) | Update dependencies |
| 0.1.5 | 2026-11-10 | [91344](https://github.com/airbytehq/airbyte/pull/91344) | Update dependencies |
| 0.1.4 | 2026-11-03 | [90466](https://github.com/airbytehq/airbyte/pull/90466) | Update dependencies |
| 0.1.3 | 2026-10-27 | [78581](https://github.com/airbytehq/airbyte/pull/78581) | Update dependencies |
| 0.1.1 | 2025-02-26 | [54696](https://github.com/airbytehq/airbyte/pull/54696) | Update requests-mock version |
| 0.1.0 | 2023-09-07 | [30222](https://github.com/airbytehq/airbyte/pull/30222) | Avni Source Connector |

</details>
