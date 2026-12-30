---
dockerRepository: airbyte/source-netsuite-enterprise
enterprise-connector: true
---
# Source NetSuite

The NetSuite enterprise source connector syncs data from NetSuite2.com through SuiteAnalytics Connect.

## Features

| Sync mode | Supported | Notes |
| :--- | :--- | :--- |
| Full Refresh | Yes | Reads all rows in the selected streams. |
| Incremental | Yes, for streams with an eligible cursor column | Select a cursor column that tracks inserts and updates. |

## Streams

Airbyte discovers streams from the tables and views available to your NetSuite role rather than using a fixed list. For record types and fields available to your role through NetSuite's APIs, use the Records Catalog in NetSuite. See [Connect Data Source](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/chapter_N752122.html). To check which tables and columns are available through SuiteAnalytics Connect, use the [`oa_tables` and `oa_columns` system tables](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/section_4407755805.html). If a table or column is missing, verify that your role has access to it in NetSuite, then refresh the source schema in Airbyte.

## Prerequisites

- A NetSuite account with **SuiteAnalytics Connect** enabled and access to the **NetSuite2.com** data source.
- A dedicated NetSuite user with a role that has read access to the data you want to sync. Give the role the [**SuiteAnalytics Connect** permission](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/section_4102771016.html) and the permissions required by your authentication method.

Roles with IP address restrictions can't access NetSuite2.com through SuiteAnalytics Connect. The **Administrator** role can connect only with OAuth 2.0. See [NetSuite2.com access restrictions](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/subsect_162885566786.html).

## Set up the connector

### Connection settings

In NetSuite, select **Set Up Analytics Connect** under **Settings** on the home page to open the **SuiteAnalytics Connect Driver Download** page. Under **Your Configuration**, find **Service Host**, **Service Port**, **Account ID**, and **Role ID**.

- **Host**: the service hostname or a single IPv4 or IPv6 address, without a scheme, port, or path.
- **Port**: the service port, `1708` for SuiteAnalytics Connect. Enter the port here, not in **Host**. Airbyte accepts port numbers from `1` to `65535`.
- **Account ID**: the ID of the NetSuite account, not of the individual user. Use up to 63 letters, digits, underscores, or hyphens. Start and end with a letter or digit. Airbyte trims surrounding spaces.
- **Role ID**: the numeric ID of the role assigned to your NetSuite user. Airbyte trims surrounding spaces.
- **User**: your NetSuite user's email address. Airbyte requires this field for all authentication methods.
- **Authentication Method**: choose **Password Authentication**, **Token Based Authentication**, or **OAuth2 Authentication** and follow the setup steps below.

A Host, Port, Account ID, or Role ID value that doesn't meet these rules returns a configuration error.

![SuiteAnalytics Connect settings in NetSuite](/assets/docs/enterprise-connectors/netsuite-setup.png)

### Authentication methods

Oracle [recommends OAuth 2.0 for SuiteAnalytics Connect](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/article_0907011905.html). After you enter your connection and authentication settings, test and save the source in Airbyte.

#### Username and password

Enter the NetSuite user's password in **Password**. To verify that the user has the role you specified, open **Setup > Users/Roles > Manage Users** in NetSuite and select the user.

Password authentication doesn't work with a role that requires two-factor authentication. Use OAuth 2.0 instead.

#### Token-based authentication {#token-based-authentication-tba}

1. In NetSuite, go to **Setup > Company > Enable Features > SuiteCloud**. Enable **Token-based Authentication**.
2. Go to **Setup > Integration > Manage Integrations > New**. Create an integration record with only **Token-based Authentication** selected. Save the **Consumer Key** and **Consumer Secret**.
3. Go to **Setup > Users/Roles > Access Tokens > New**. Select the integration record you created, the NetSuite user, and a role with **Log in using Access Tokens** and **SuiteAnalytics Connect** permissions. Save the **Token ID** and **Token Secret**.
4. In Airbyte, enter the **Consumer Key**, **Consumer Secret**, **Token ID**, and **Token Secret**. Use the **Role ID** of the role you selected when creating the access token.

See [Oracle's token-based authentication requirements for SuiteAnalytics Connect](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/article_163239880280.html) for more details.

#### OAuth 2.0 authentication

1. Confirm that NetSuite has **OAuth 2.0** on. NetSuite turns it on automatically when you enable **SuiteAnalytics Connect**.
2. Go to **Setup > Integration > Manage Integrations > New**. Create an integration record and select **Client Credentials (Machine to Machine) Grant** and the **SuiteAnalytics Connect** scope. You don't need the authorization code grant. Save the **Consumer Key**.
3. Assign the NetSuite user the **Data Warehouse Integrator** role or a custom role. Make sure the role has **Log in Using OAuth 2.0 Access Tokens** and **SuiteAnalytics Connect** permissions, plus read access to the data you want to sync.
4. Prepare an X.509 certificate and its matching private key. NetSuite requires an RSA key of 3072 or 4096 bits or an elliptic curve key on P-256, P-384, or P-521. NetSuite limits certificate validity to two years. For RSA keys, Airbyte signs OAuth 2.0 client assertions with probabilistic signature scheme padding: `PS256`, `PS384`, or `PS512`. See [Oracle's certificate requirements](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/subsect_162755332391.html) or use this example to generate an elliptic curve key and certificate:

   ```bash
   openssl req -new -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -pkeyopt ec_param_enc:named_curve -nodes -days 365 -out public.pem -keyout private.pem
   ```

5. Go to **Setup > Integration > Manage Authentication > OAuth 2.0 Client Credentials (M2M) Setup** and click **Create New**. Select the user, role, and integration record, then upload the public certificate (`public.pem` if you used the example). Save the mapping and copy the **Certificate ID**.
6. In Airbyte, enter the **Consumer Key**, **Certificate ID**, and **Role ID** for the role in the mapping. Paste the contents of the matching private key file in **OAuth2 Private Key**.

See [Oracle's OAuth 2.0 requirements for SuiteAnalytics Connect](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/article_0907012731.html) for more details.

### Optional settings

- **SSH Tunnel Method**: choose a direct connection or configure an SSH tunnel to reach the NetSuite host. With a tunnel, the driver connects to the local end of the tunnel, so add `HostNameInCertificate=<your service host>` to **JDBC URL Params** so the driver can match the server certificate.
- **Concurrency**: the maximum number of concurrent queries, `1` by default. Each SuiteAnalytics Connect session can run one query at a time. The connection limit varies, and more than 50 open connections can cause errors. If connections fail after you increase concurrency, reduce it. See [SuiteAnalytics Connect connection limits](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/section_4153627846.html).
- **Checkpoint Target Time Interval**: the target number of seconds between sync checkpoints, when possible. The default is `300`.

### JDBC URL Params

Enter optional NetSuite driver properties as `key=value` pairs separated by `&`, for example `queryTimeout=60&loginTimeout=30`.

The connector encrypts the connection and doesn't support custom certificate authorities. The following properties return a configuration error:

- Properties that name another server, a trust store file, a library path, a log or trace file, or other credentials.
- The properties `ServerName`, `PortNumber`, `CustomProperties`, `user`, and `password`, when their value differs from the configured field. With token-based authentication, this also applies to `client_id`, `client_secret`, `token_id`, and `token_secret`. The connector accepts a value that matches the configured field.

The connector ignores names that aren't driver properties, or that have no effect in this driver, and writes a warning to the log.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                                    | Subject                                                                                                 |
|:--------|:-----------|:----------------------------------------------------------------|:--------------------------------------------------------------------------------------------------------|
| 0.3.5   | 2026-12-09 | [522](https://github.com/airbytehq/airbyte-enterprise/pull/522) | Validate Host, Port, Account ID, Role ID, and driver properties                                         |
| 0.3.4   | 2026-11-16 | [480](https://github.com/airbytehq/airbyte-enterprise/pull/480) | Read `TransactionAccountingLine` snapshots in transaction ID ranges to prevent repeated reads           |
| 0.3.3   | 2026-10-17 | [472](https://github.com/airbytehq/airbyte-enterprise/pull/472) | Upgrade the Bulk Connector Development Kit to 1.1.22                                                    |
| 0.3.2   | 2026-10-08 | [466](https://github.com/airbytehq/airbyte-enterprise/pull/466) | Persist the `transactionLine` cursor ceiling in grid checkpoints so a retried attempt doesn't miss rows |
| 0.3.1   | 2026-08-17 | [461](https://github.com/airbytehq/airbyte-enterprise/pull/461) | Non-splittable `transactionLine` grid partitions                                                        |
| 0.3.0   | 2026-08-17 | [455](https://github.com/airbytehq/airbyte-enterprise/pull/455) | Read `transactionLine` through a fixed `uniquekey` range grid                                           |
| 0.2.7   | 2026-05-06 | [429](https://github.com/airbytehq/airbyte-enterprise/pull/429) | Make spec `additionalPropertiesMap` non-required                                                        |
| 0.2.6   | 2026-01-08 | [339](https://github.com/airbytehq/airbyte-enterprise/pull/339) | Fix `transactionLine` incremental sync timing out on `SELECT MAX`                                       |
| 0.2.5   | 2026-01-07 | [301](https://github.com/airbytehq/airbyte-enterprise/pull/301) | Set a max limit on the number of rows pulled by each query                                              |
| 0.2.4   | -          | -                                                               | Previous changes                                                                                        |

</details>
