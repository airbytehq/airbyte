# Braintree

This page contains the setup guide and reference information for the Braintree source connector.

## Prerequisites

To set up the Braintree source connector, you'll need Braintree's:

1. [Public Key](https://developer.paypal.com/braintree/articles/control-panel/important-gateway-credentials#public-key)
2. [Environment](https://developer.paypal.com/braintree/articles/control-panel/important-gateway-credentials#environment)
3. [Merchant ID](https://developer.paypal.com/braintree/articles/control-panel/important-gateway-credentials#merchant-id)
4. [Private Key](https://developer.paypal.com/braintree/articles/control-panel/important-gateway-credentials#private-key)

We recommend creating a restricted, read-only key specifically for Airbyte access. This will allow you to control which resources Airbyte should be able to access.

## Set up the Braintree connector in Airbyte

1. [Log into your Airbyte Cloud](https://cloud.airbyte.io/workspaces) account or navigate to the Airbyte Open Source dashboard.
2. Click **Sources** and then click **+ New source**.
3. On the Set up the source page, select **Braintree** from the Source type dropdown.
4. Enter the name for the Braintree connector.
5. For **Public Key**, enter your [Braintree Public Key](https://developer.paypal.com/braintree/articles/control-panel/important-gateway-credentials#public-key).
6. For **Start Date**, enter the date in YYYY-MM-DDTHH:mm:ssZ format. The data added on and after this date will be replicated.
7. For **Environment**, choose the appropriate option from the dropdown.
8. For **Merchant ID**, enter your [Braintree Merchant ID](https://developer.paypal.com/braintree/articles/control-panel/important-gateway-credentials#merchant-id).
9. For **Private Key**, enter your [Braintree Private Key](https://developer.paypal.com/braintree/articles/control-panel/important-gateway-credentials#private-key).
10. Click **Set up source**.

## Sync overview

This source can sync data for the [Braintree API](https://developers.braintreepayments.com/start/overview). It supports both Full Refresh and Incremental syncs. You can choose if this connector will copy only the new or updated data, or all rows in the tables and columns you set up for replication, every time a sync is run.

### Supported Sync Modes

| Feature           | Supported?\(Yes/No\) | Notes |
| :---------------- | :------------------- | :---- |
| Full Refresh Sync | Yes                  |       |
| Incremental Sync  | Yes                  |       |
| Namespaces        | No                   |       |

## Supported Streams

The following streams are supported:

- [Customers](https://developer.paypal.com/braintree/docs/reference/request/customer/search)
- [Discounts](https://developer.paypal.com/braintree/docs/reference/response/discount)
- [Disputes](https://developer.paypal.com/braintree/docs/reference/request/dispute/search)
- [Transactions](https://developers.braintreepayments.com/reference/response/transaction/python)
- [Merchant Accounts](https://developer.paypal.com/braintree/docs/reference/response/merchant-account)
- [Plans](https://developer.paypal.com/braintree/docs/reference/response/plan)
- [Subscriptions](https://developer.paypal.com/braintree/docs/reference/response/subscription)

## Data type mapping

| Integration Type | Airbyte Type | Notes |
| :--------------- | :----------- | :---- |
| `string`         | `string`     |       |
| `number`         | `number`     |       |
| `array`          | `array`      |       |
| `object`         | `object`     |       |

## Performance considerations

The connector is restricted by normal Braintree [requests limitation](https://developers.braintreepayments.com/reference/general/searching/search-results/python#search-limit) on search transactions.

The Braintree connector should not run into Braintree API limitations under normal usage. Please [create an issue](https://github.com/airbytehq/airbyte/issues) if you see any rate limit issues that are not automatically retried successfully.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                              |
| :------ | :--------- | :------------------------------------------------------- | :--------------------------------------------------- |
| 0.3.52 | 2026-12-16 | [94495](https://github.com/airbytehq/airbyte/pull/94495) | Update the CDK to `7.51.3`, which replaces `orjson` with its patched fork `meteorjson` ([VU#691395](https://www.kb.cert.org/vuls/id/691395)). |
| 0.3.51 | 2026-12-15 | [94451](https://github.com/airbytehq/airbyte/pull/94451) | Upgrade to `airbyte-cdk` 7.51.0. Records omit top-level fields whose value is null; destinations still load them as null. `merchant_account_stream`, `discount_stream` and `plan_stream` no longer resume a full refresh: a retried attempt reads them again from the start. |
| 0.3.50 | 2026-11-03 | [90880](https://github.com/airbytehq/airbyte/pull/90880) | Upgrade base image to python-connector-base 4.0.2 (Python 3.11) and airbyte-cdk to 1.x, since airbyte-cdk 0.50 cannot run on Python 3.11 |
| 0.3.49 | 2026-11-03 | [90476](https://github.com/airbytehq/airbyte/pull/90476) | Update dependencies |
| 0.3.48 | 2026-10-27 | [89807](https://github.com/airbytehq/airbyte/pull/89807) | Update dependencies |
| 0.3.47 | 2026-10-20 | [89116](https://github.com/airbytehq/airbyte/pull/89116) | Update dependencies |
| 0.3.46 | 2026-10-13 | [88530](https://github.com/airbytehq/airbyte/pull/88530) | Update dependencies |
| 0.3.45 | 2026-10-06 | [87755](https://github.com/airbytehq/airbyte/pull/87755) | Update dependencies |
| 0.3.44 | 2026-09-29 | [87077](https://github.com/airbytehq/airbyte/pull/87077) | Update dependencies |
| 0.3.43 | 2026-09-22 | [86546](https://github.com/airbytehq/airbyte/pull/86546) | Update dependencies |
| 0.3.42 | 2026-09-15 | [85966](https://github.com/airbytehq/airbyte/pull/85966) | Update dependencies |
| 0.3.41 | 2026-09-01 | [85242](https://github.com/airbytehq/airbyte/pull/85242) | Update dependencies |
| 0.3.40 | 2026-08-25 | [85008](https://github.com/airbytehq/airbyte/pull/85008) | Update dependencies |
| 0.3.39 | 2026-08-18 | [84498](https://github.com/airbytehq/airbyte/pull/84498) | Update dependencies |
| 0.3.38 | 2026-08-11 | [83845](https://github.com/airbytehq/airbyte/pull/83845) | Update dependencies |
| 0.3.37 | 2026-08-04 | [83373](https://github.com/airbytehq/airbyte/pull/83373) | Update dependencies |
| 0.3.36 | 2026-07-28 | [82804](https://github.com/airbytehq/airbyte/pull/82804) | Update dependencies |
| 0.3.35 | 2026-07-14 | [81738](https://github.com/airbytehq/airbyte/pull/81738) | Update dependencies |
| 0.3.34 | 2026-07-07 | [81438](https://github.com/airbytehq/airbyte/pull/81438) | Update dependencies |
| 0.3.33 | 2026-06-23 | [80373](https://github.com/airbytehq/airbyte/pull/80373) | Update dependencies |
| 0.3.32 | 2026-06-09 | [79226](https://github.com/airbytehq/airbyte/pull/79226) | Update dependencies |
| 0.3.31 | 2026-06-02 | [78571](https://github.com/airbytehq/airbyte/pull/78571) | Update dependencies |
| 0.3.30 | 2026-04-28 | [77150](https://github.com/airbytehq/airbyte/pull/77150) | Update dependencies |
| 0.3.29 | 2026-04-21 | [65051](https://github.com/airbytehq/airbyte/pull/65051) | Update dependencies |
| 0.3.28 | 2025-02-01 | [52894](https://github.com/airbytehq/airbyte/pull/52894) | Update dependencies |
| 0.3.27 | 2025-01-25 | [51769](https://github.com/airbytehq/airbyte/pull/51769) | Update dependencies |
| 0.3.26 | 2025-01-11 | [51238](https://github.com/airbytehq/airbyte/pull/51238) | Update dependencies |
| 0.3.25 | 2024-12-28 | [50500](https://github.com/airbytehq/airbyte/pull/50500) | Update dependencies |
| 0.3.24 | 2024-12-21 | [50211](https://github.com/airbytehq/airbyte/pull/50211) | Update dependencies |
| 0.3.23 | 2024-12-14 | [49556](https://github.com/airbytehq/airbyte/pull/49556) | Update dependencies |
| 0.3.22 | 2024-12-12 | [49032](https://github.com/airbytehq/airbyte/pull/49032) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.3.21 | 2024-11-04 | [48212](https://github.com/airbytehq/airbyte/pull/48212) | Update dependencies |
| 0.3.20 | 2024-10-21 | [47062](https://github.com/airbytehq/airbyte/pull/47062) | Update dependencies |
| 0.3.19 | 2024-10-12 | [46849](https://github.com/airbytehq/airbyte/pull/46849) | Update dependencies |
| 0.3.18 | 2024-10-05 | [46496](https://github.com/airbytehq/airbyte/pull/46496) | Update dependencies |
| 0.3.17 | 2024-09-28 | [46180](https://github.com/airbytehq/airbyte/pull/46180) | Update dependencies |
| 0.3.16 | 2024-09-21 | [45810](https://github.com/airbytehq/airbyte/pull/45810) | Update dependencies |
| 0.3.15 | 2024-09-14 | [45555](https://github.com/airbytehq/airbyte/pull/45555) | Update dependencies |
| 0.3.14 | 2024-09-07 | [45310](https://github.com/airbytehq/airbyte/pull/45310) | Update dependencies |
| 0.3.13 | 2024-08-31 | [45041](https://github.com/airbytehq/airbyte/pull/45041) | Update dependencies |
| 0.3.12 | 2024-08-24 | [44287](https://github.com/airbytehq/airbyte/pull/44287) | Update dependencies |
| 0.3.11 | 2024-08-12 | [43953](https://github.com/airbytehq/airbyte/pull/43953) | Corrects timezone handling |
| 0.3.10 | 2024-08-10 | [43666](https://github.com/airbytehq/airbyte/pull/43666) | Update dependencies |
| 0.3.9 | 2024-08-03 | [43225](https://github.com/airbytehq/airbyte/pull/43225) | Update dependencies |
| 0.3.8 | 2024-07-29 | [42848](https://github.com/airbytehq/airbyte/pull/42848) | Corrects pagination issues |
| 0.3.7 | 2024-07-27 | [42796](https://github.com/airbytehq/airbyte/pull/42796) | Update dependencies |
| 0.3.6 | 2024-07-20 | [42372](https://github.com/airbytehq/airbyte/pull/42372) | Update dependencies |
| 0.3.5 | 2024-07-18 | [42096](https://github.com/airbytehq/airbyte/pull/42096) | Adds pagination to get more than 50 records per sync |
| 0.3.4 | 2024-07-13 | [41340](https://github.com/airbytehq/airbyte/pull/41340) | Update dependencies |
| 0.3.3 | 2024-07-09 | [41312](https://github.com/airbytehq/airbyte/pull/41312) | Update dependencies |
| 0.3.2 | 2024-07-06 | [40863](https://github.com/airbytehq/airbyte/pull/40863) | Update dependencies |
| 0.3.1 | 2024-07-02 | [40693](https://github.com/airbytehq/airbyte/pull/40693) | Corrects subscription stream fields |
| 0.2.1 | 2023-11-08 | [31489](https://github.com/airbytehq/airbyte/pull/31489) | Fix transaction stream custom fields |
| 0.2.0 | 2023-07-17 | [29200](https://github.com/airbytehq/airbyte/pull/29200) | Migrate connector to low-code framework |
| 0.1.5 | 2023-05-24 | [26340](https://github.com/airbytehq/airbyte/pull/26340) | Fix error in `check_connection` in integration tests |
| 0.1.4 | 2023-03-13 | [23548](https://github.com/airbytehq/airbyte/pull/23548) | Update braintree python library version to 4.18.1 |
| 0.1.3 | 2021-12-23 | [8434](https://github.com/airbytehq/airbyte/pull/8434) | Update fields in source-connectors specifications |
| 0.1.2 | 2021-12-22 | [9042](https://github.com/airbytehq/airbyte/pull/9042) | Fix `$ref` in schema and spec |
| 0.1.1 | 2021-10-27 | [7432](https://github.com/airbytehq/airbyte/pull/7432) | Dispute model should accept multiple Evidences |
| 0.1.0 | 2021-08-17 | [5362](https://github.com/airbytehq/airbyte/pull/5362) | Initial version |

</details>
