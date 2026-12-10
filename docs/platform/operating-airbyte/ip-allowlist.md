---
products: cloud
---

import AirbyteCloudIps from '@site/static/_airbyte_cloud_ips.md';

# IP allow list for Cloud

If your source or destination restricts inbound traffic by IP address, add the applicable Airbyte Cloud IP addresses to your firewall's allow list.

Syncs, connection checks, and schema discovery use the data plane IP addresses for your workspace's region. Connector Builder test reads use the control plane IP addresses in the United States, regardless of your workspace's region. To check which region a workspace uses, go to **Workspace settings** and look under **Region**. See [Set data residency](/platform/cloud/managing-airbyte-cloud/manage-data-residency) for details.

<AirbyteCloudIps />

## Context layer

If your organization uses the [context layer](../context-layer/readme.md), allow the following IP addresses for agent access and for [Search backfills](../context-layer/search.md#backfill-existing-data) that read from your Snowflake or BigQuery destination. Regular syncs use your workspace region's data plane IP addresses. Ongoing Search indexing uses data from those syncs and doesn't read from your destination.

| Cloud provider | Cloud region | Context layer IP address |
| -------------- | ------------ | ------------------------ |
| AWS            | `us-west-2`  | `44.226.44.242`          |
| AWS            | `us-west-2`  | `35.163.106.179`         |
| AWS            | `us-west-2`  | `44.227.212.246`         |
