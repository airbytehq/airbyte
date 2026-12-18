---
products: all
---

# Browsing logs

Airbyte records the full logs as a part of each sync. These logs can be used to understand the underlying operations Airbyte performs to read data from the source and write to the destination as a part of the [Airbyte Protocol](/platform/understanding-airbyte/airbyte-protocol). The logs includes many details, including any errors that can be helpful when troubleshooting sync errors.

To find the logs for a connection, navigate to a connection's `Job History` tab to see the latest syncs.

## View the logs in the UI

To open the logs in the UI, select the three grey dots next to a sync and select `View logs`. This will open our full screen in-app log viewer.

:::tip
If you are troubleshooting a sync error, you can search for `Error`, `Exception`, or `Fail` to find common errors.
:::

The in-app log viewer will only search for instances of the search term within that attempt. To search across all attempts, download the logs locally.

## Link to a sync job

To help others quickly find your job, copy the link to the logs to your clipboard, select the three grey dots next to a sync and select `Copy link to job`.

You can also access the link to a sync job from the in-app log viewer.

## Download the logs

To download a copy of the logs locally, select the three grey dots next to a sync and select `Download logs`.

You can also access the download log button from the in-app log viewer.

:::note
If a sync was completed across multiple attempts, downloading the logs will union all the logs for all attempts for that job.
:::

## View sync logs in Kubernetes

<AppliesTo oss />

On Kubernetes, each sync attempt runs in one replication pod with separate `source`, `destination`, and `orchestrator` containers. The source and destination send their output to the orchestrator, which collects their logs. To read the sync logs directly, follow these steps:

1. In **Job History**, find the job ID and the attempt you want to inspect. The pod name follows the format `replication-job-JOB_ID-attempt-ATTEMPT_ID`. In the pod name, Airbyte numbers the first attempt `0`.

2. List the pods in the namespace where Airbyte runs syncs. Replace `airbyte` with your namespace.

   ```bash
   kubectl get pods --namespace airbyte
   ```

3. Read the `orchestrator` container logs. Replace the namespace and pod name with the ones from the previous step. This example reads the sync logs for job `123`:

   ```bash
   kubectl logs --namespace airbyte replication-job-123-attempt-0 --container orchestrator
   ```

   If Kubernetes has already removed the pod, [download the logs](#download-the-logs) from Airbyte instead.
