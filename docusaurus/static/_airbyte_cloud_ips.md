The documentation below is meant to aid in identifying Airbyte traffic. You can use these IP addresses to manage your own ingress and egress rules as related to Airbyte's data replication products.

If you use [Private Links](/platform/operating-airbyte/privatelink), you don't need to allow these public IP addresses for traffic that uses a Private Link.

## Data plane IPs

The below IP addresses will be used when running sync jobs in each respective region.

| Workspace region | Cloud provider | Cloud region        | IP address or CIDR range |
| ---------------- | -------------- | ------------------- | ------------------------ |
| `US`             | Google Cloud   | `us-west3`          | `34.106.196.165`         |
| `US`             | Google Cloud   | `us-west3`          | `34.106.229.69`          |
| `US`             | Google Cloud   | `us-west3`          | `34.106.218.58`          |
| `US`             | Google Cloud   | `us-west3`          | `34.106.225.141`         |
| `US-Central`     | Google Cloud   | `us-central1`       | `34.33.7.0/29`           |
| `EU`             | AWS            | `eu-west-3` (Paris) | `13.37.4.46`             |
| `EU`             | AWS            | `eu-west-3` (Paris) | `13.37.142.60`           |
| `EU`             | AWS            | `eu-west-3` (Paris) | `35.181.124.238`         |

## Control plane and Connector Builder IPs

The control plane and [Connector Builder](/platform/connector-development/connector-builder-ui/overview) use these IP addresses for all workspace regions.

| Cloud provider | Cloud region | IP address       |
| -------------- | ------------ | ---------------- |
| Google Cloud   | `us-west3`   | `34.106.109.131` |
| Google Cloud   | `us-west3`   | `34.106.60.246`  |
| Google Cloud   | `us-west3`   | `34.106.127.139` |
| Google Cloud   | `us-west3`   | `34.106.115.240` |
