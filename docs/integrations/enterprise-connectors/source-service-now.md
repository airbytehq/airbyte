---
dockerRepository: airbyte/source-service-now
enterprise-connector: true
---
# Source ServiceNow

<HideInUI>

:::info We no longer sell this connector

Airbyte no longer sells this connector, but we continue to support it if you purchased it in the past.

:::

</HideInUI>

Airbyte’s incubating ServiceNow enterprise source connector currently offers Full Refresh syncs for streams that are part of Software Asset Management and Configuration Management Database applications.

## Features

| Feature           | Supported?\(Yes/No\) | Notes |
| :---------------- | :------------------- | :---- |
| Full Refresh Sync | Yes                  |       |
| Incremental Sync  | No                   |       |

## Setup Guide

1. Enter the hostname of your ServiceNow instance as the Base URL, for example `acme.service-now.com`. Leave out `https://`, any port, any path and a trailing `/`.
2. Enter the username and password for a ServiceNow user account that has access to all tables that you want to include in the connection.

![ServiceNow Connector setup with credentials](/assets/docs/enterprise-connectors/service-now-setup.png)

## Supported streams

### Configuration Management Database (CMDB)

- cmdb_ci_wap_network
- cmdb_ci_ip_router
- cmdb_ci_ip_switch
- cmdb_ci_lb_bigip
- cmdb_ci_ip_firewall
- cmdb_ci_printer
- cmdb_ci_scanner
- cmdb_ci_linux_server
- cmdb_ci_comm
- cmdb_ci_win_server
- cmdb_ci_ucs_chassis
- cmdb_ci_storage_switch
- cmdb_ci_pc_hardware
- cmdb_ci_esx_server
- cmdb_ci_aix_server
- cmdb_ci_solaris_server
- cmdb_ci_chassis_server
- cmdb_ci_server
- cmdb_ci_net_app_server

### Software Asset Management (SAM)

- cmdb_model_category
- sam_sw_product_lifecycle
- alm_license

## Changelog

<details>
  <summary>Expand to review</summary>

The connector is still incubating; this section exists to satisfy Airbyte's QA checks.

- 0.1.3 (2026-12-22, [tbd](https://github.com/airbytehq/airbyte-enterprise/pull/tbd)): Upgrade the Declarative CDK to 7.53.0 and validate Base URL before making requests, while continuing to accept a trailing `/` or `:443`.
- 0.1.2 (2026-12-08): Base URL must be a hostname such as `acme.service-now.com`. A Base URL with `https://`, a path, a query, user info, an IP address, a single-label host or a port other than 443 now fails with a config error; change it to the hostname only. A trailing `/` or `:443` is still accepted. Requests go only to the configured host.
- 0.1.1 (2025-02-25): Version bump, no functional change.
- 0.1.0

</details>
