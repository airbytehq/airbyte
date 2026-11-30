Allow the control plane IP addresses and the data plane IP addresses for each region your workspaces use. If you aren't sure which regions your workspaces use, allow all addresses in both tables until you can confirm.

If you use [Private Links](/platform/operating-airbyte/privatelink), you don't need to allow these public IP addresses for traffic that uses a Private Link.

## Data plane IP addresses by workspace region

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

The `US-Central` range includes `34.33.7.0` through `34.33.7.7`.

## Control plane IP addresses

These addresses apply to all workspace regions.

| Cloud provider | Cloud region | IP address       |
| -------------- | ------------ | ---------------- |
| Google Cloud   | `us-west3`   | `34.106.109.131` |
| Google Cloud   | `us-west3`   | `34.106.60.246`  |
| Google Cloud   | `us-west3`   | `34.106.127.139` |
| Google Cloud   | `us-west3`   | `34.106.115.240` |
