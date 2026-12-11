---
dockerRepository: airbyte/source-netsuite-enterprise
enterprise-connector: true
---
# Source NetSuite

Airbyte’s incubating NetSuite enterprise source connector currently offers Full Refresh and cursor-based Incremental syncs for streams.

## Features

| Feature           | Supported?\(Yes/No\) | Notes |
| :---------------- | :------------------- | :---- |
| Full Refresh Sync | Yes                  |       |
| Incremental Sync  | Yes                  |       |

## Prerequisites

- Dedicated read-only Airbyte user with read-only access to tables needed for replication
- A NetSuite environment using **SuiteAnalytics Connect** and the **NetSuite2.com** data source for integrations
- Airbyte does not support connecting over SSL using custom Certificate Authority (CA)

## Setup Guide

### Requirements

- **Host:** Service hostname. Enter a single hostname, IPv4 address, or IPv6 address, without a scheme, port, or path.
- **Port:** Service port (Typically 1708). Enter the port here, as a number from 1 to 65535, and not in **Host**.
- **Account ID:** Identifies the NetSuite account (not the individual user account). It contains letters, digits, underscores, and hyphens, starts and ends with a letter or digit, and has at most 63 characters. Surrounding spaces are removed.
- **Authentication method:** Select between username and password or token based authentication to connect with a NetSuite user account to connect with Airbyte. See details below.
- **Role**: A user role with sufficient access on NetSuite for all tables to be replicated and is assigned to the user account. The Role ID contains digits only. Surrounding spaces are removed.

A Host, Port, Account ID, or Role ID value that doesn't meet these rules returns a configuration error.

To find details such as host, port, Account ID and role go on NetSuite home page, scroll down to Settings at the bottom left and click "Set Up SuiteAnalytics Connect".

![NetSuite Setup](/assets/docs/enterprise-connectors/netsuite-setup.png)

Note: the role controls what is visible and not to the connector. At a minimum the "SuiteAnalytics Connect" permission is required to connect to SuiteAnalytics over JDBC, as described in [NetSuite SuiteAnalytics documentations](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/section_4102771016.html#To-set-up-SuiteAnalytics-Connect-permissions-using-Manage-Roles%3A)

### Authentication Methods

Source NetSuite supports all authentication methods in SuiteAnalytics connect: username and password, Token Based Authentication (TBA) and OAuth 2.0 based authentication.

:::warning
Oracle NetSuite 2027.1 automatically enables [2FA for All Employee Roles](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/article_44130215942.html). Two-factor authentication isn't compatible with SuiteAnalytics Connect, so **Username and Password** authentication fails for any role that requires 2FA. From 2027.1, Oracle also blocks new Token Based Authentication (TBA) integrations for web services ([Preparing for TBA End of Support](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/section_0525020842.html)). Use **OAuth 2.0** for new connections, and move existing Username and Password connections to OAuth 2.0 before your account upgrades to 2027.1.
:::

#### Username and Password

Fill in the username and password of the NetSuite user account.
The user's role must not require two-factor authentication (2FA). From NetSuite 2027.1, all Employee roles require 2FA by default.
Ensure that the Role ID is assigned to this user (this can be done in the NetSuite UI by navigating to Setup > Users/Roles > Manage Users and selecting the user). The role must have sufficient permissions to access all the tables you want to replicate.

#### Token Based Authentication (TBA)

Airbyte requires the following details in order to set up TBA:
- **Client ID (Consumer Key)**
- **Client Secret (Consumer Secret)**
- **Token ID**
- **Token Secret**

The values are generated on netsuite as follows:

1. Confirm the following features are enabled in NetSuite (Setup > Company > Enable Features > SuiteCloud)
   - Client SuiteScript
   - Server SuiteScript
   - Token Based Authentication
2. Create an Integration Record (Setup > Integration > Manage Integrations > New)
   - Check the "Token Based Authentication" box only. (No need for TBA Authorization Flow)
   - Upon creation copy and save the Consumer Key and Consumer Secret.
3. Create an access token (Setup > Users/Roles > Access Tokens > New)
   - Select the application you just created - this is the integration record name created in step 2.
   - Select the user you want to use for the token. This user must have a role with the "Log in using Access Tokens" permission, in addition to "SuiteAnalytics Connect".
   - Select the role you want to use for the token. **This would typically be the "Data Warehouse Integrator" role**.
   - Upon creation copy and save the Token ID and Token Secret values.
4. On the Airbyte source-netsuite's config page fill-in the Client ID, Client Secret, Token ID and Token Secret values and the role ID for the role the token was created for in step 3.
5. Confirm NetSuite is accessible by clicking the "Test and save" button.

#### OAuth 2.0 Based Authentication

Airbyte requires the following details in order to set up OAuth 2.0 Based Authentication:
- **Client ID (Consumer Key)**
- **Certificate ID**
- **Private Key**

The process of setting up OAuth 2.0 for NetSuite SuiteAnalytics Connect is as follows:

1. Confirm the following features are enabled in NetSuite (Setup > Company > Enable Features > SuiteCloud)
    - Client SuiteScript
    - Server SuiteScript
    - OAUTH 2.0
2. Create an Integration Record (Setup > Integration > Manage Integrations > New)
    - Under OAuth 2.0 Check the "Client Credentials (Machine to Machine) Grant" box only. (No need for Authorization Code grant)
    - Check the "SuiteAnalytics Connect" scope.
    - Upon creation copy and save the Consumer Key.
3. Set Permission (Setup > Users/Roles > Manage Users)
    - Select or create the user you want to use for the token. This user must have a role with the "Log in using Access Tokens" permission, in addition to "SuiteAnalytics Connect".
    - Select or create the role you want to use for the token. **This would typically be the "Data Warehouse Integrator" role**.
4. Generate or upload the public key of a public/private key pair to NetSuite (Setup > Integration > Manage Authentication > OAuth 2.0 Client Credentials Setup)
    - In case you need to generate a new key pair, the following OpenSSL command can be used:

      ```bash
            openssl req -new -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -pkeyopt ec_param_enc:named_curve -nodes -days 365 -out public.pem -keyout private.pem
      ```

      Airbyte supports all key types supported by NetSuite.
    - Upload the public key to NetSuite and save the Certificate ID.
5. On the Airbyte source-netsuite's config page fill-in the Consumer key, Certificate ID and the role ID for the role the token was created or selected in step 3.
6. Upload the private key that was generated in step 4.
7. Confirm NetSuite is accessible by clicking the "Test and save" button.

Please consult the [NetSuite OAuth 2.0 for Connect documentation](https://docs.oracle.com/en/cloud/saas/netsuite/ns-online-help/article_0907012138.html) for further details.

### JDBC URL Params

**JDBC URL Params** passes NetSuite JDBC driver properties to the driver, for example `queryTimeout`, `loginTimeout`, `HostNameInCertificate`, `ValidateServerCertificate`, and `ServerDataSource`.

The connector manages the other connection settings itself, and the connection is always encrypted. The following properties return a configuration error:

- Properties that name another server, a trust store file, a library path, a log or trace file, or other credentials.
- The properties `ServerName`, `PortNumber`, `CustomProperties`, `user`, and `password`, when their value differs from the configured field. With token-based authentication, this also applies to `client_id`, `client_secret`, `token_id`, and `token_secret`. The connector accepts a value that matches the configured field.

The connector ignores names that aren't driver properties, or that have no effect in this driver, and writes a warning to the log.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                                    | Subject                                                                                              |
|:--------|:-----------|:----------------------------------------------------------------|:-----------------------------------------------------------------------------------------------------|
| 0.3.5   | 2026-12-09 | [522](https://github.com/airbytehq/airbyte-enterprise/pull/522) | Validate Host, Port, Account ID, Role ID and JDBC URL Params                                         |
| 0.3.2   | 2026-10-07 | [466](https://github.com/airbytehq/airbyte-enterprise/pull/466) | Persist the `transactionLine` cursor ceiling in grid checkpoints so a retried attempt does not miss rows |
| 0.3.1   | 2026-08-17 | [461](https://github.com/airbytehq/airbyte-enterprise/pull/461) | Non-splittable `transactionLine` grid partitions                                                     |
| 0.3.0   | 2026-08-17 | [455](https://github.com/airbytehq/airbyte-enterprise/pull/455) | Read `transactionLine` through a fixed `uniquekey` range grid                                        |
| 0.2.7   | 2026-05-06 | [429](https://github.com/airbytehq/airbyte-enterprise/pull/429) | Make spec `additionalPropertiesMap` non-required                                                     |
| 0.2.6   | 2026-01-08 | [339](https://github.com/airbytehq/airbyte-enterprise/pull/339) | Fix `transactionLine` incremental sync timing out on `SELECT MAX`                                    |
| 0.2.5   | 2026-01-07 | [301](https://github.com/airbytehq/airbyte-enterprise/pull/301) | Set a max limit on the number of rows pulled by each query                                           |
| 0.2.4   | -          | -                                                               | Previous changes                                                                                     |

</details>
