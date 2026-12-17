---
products: oss-community
---

import Tabs from '@theme/Tabs';
import TabItem from '@theme/TabItem';

# State and Logging Storage

Airbyte recommends using an object storage solution for such as S3 and GCS for storing [State](../../understanding-airbyte/airbyte-protocol/#state--checkpointing) and [Logging information](../../operator-guides/browsing-output-logs).
You must select which type of blob store to use. Airbyte supports Amazon S3, Google Cloud Storage (GCS), Azure Blob Storage, and S3-compatible object stores (using the `minio` storage type). If you use an S3-compatible store with a custom endpoint, use `type: "minio"` with `global.storage.minio.endpoint` and `minio.enabled: false`; the `s3` storage type ignores custom endpoints.

Setting `global.storage.type` to `s3`, `gcs`, or `azure` disables the default internal MinIO instance (`airbyte/minio`). When using `type: "minio"` with an external S3-compatible store, set `minio.enabled: false` to disable the internal instance. While there are three separate buckets presented in the Values section below, Airbyte recommends using a single bucket across all three values.

## Secrets

<Tabs >
<TabItem value="S3" label="S3" default>

```yaml
apiVersion: v1
kind: Secret
metadata:
  name: airbyte-config-secrets
type: Opaque
stringData:
  # AWS S3 Secrets
  s3-access-key-id: ## e.g. AKIAIOSFODNN7EXAMPLE
  s3-secret-access-key: ## e.g. wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY

```

</TabItem>
<TabItem value="S3-compatible" label="S3-compatible">

```yaml
apiVersion: v1
kind: Secret
metadata:
  name: airbyte-config-secrets
type: Opaque
stringData:
  # S3-compatible storage Secrets
  minio-access-key-id: ## e.g. AKIAIOSFODNN7EXAMPLE
  minio-secret-access-key: ## e.g. wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY
```

</TabItem>
<TabItem value="GCS" label="GCS">

```yaml
apiVersion: v1
kind: Secret
metadata:
  name: airbyte-config-secrets
type: Opaque
stringData:
  gcp.json: |
    {
      "type": "service_account",
      "project_id": "cloud-proj",
      "private_key_id": "2f3b9c8e7d5a1b4f23e697c0d84af6e1",
      "private_key": "-----BEGIN PRIVATE KEY-----<REDACTED>\n-----END PRIVATE KEY-----\n",
      "client_email": "cloud-proj.iam.gserviceaccount.com",
      "client_id": "9876543210987654321",
      "auth_uri": "https://accounts.google.com/o/oauth2/auth",
      "token_uri": "https://oauth2.googleapis.com/token",
      "auth_provider_x509_cert_url": "https://www.googleapis.com/oauth2/v1/certs",
      "client_x509_cert_url": "https://www.googleapis.com/robot/v1/metadata/x509/cloud-proj.iam.gserviceaccount.com"
    }
```

</TabItem>

<TabItem value="Azure Blob" label="Azure">

Define a Secret with an [Azure storage connection string](https://learn.microsoft.com/en-us/azure/storage/common/storage-configure-connection-string). The connection string specifies the storage account name and the key or token for authentication.

```yaml
apiVersion: v1
kind: Secret
metadata:
  name: airbyte-config-secrets
type: Opaque
stringData:
  # Azure Secrets
  azure-blob-store-connection-string: ## DefaultEndpointsProtocol=https;AccountName=mystorageaccount;AccountKey=wJalrXUtnFEMI/wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY/wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY==;EndpointSuffix=core.windows.net
```

</TabItem>

</Tabs>

## Values

<Tabs >
<TabItem value="S3" label="S3" default>

Ensure you've already created a Kubernetes secret containing both your S3 access key ID, and secret access key. By default, secrets are expected in the `airbyte-config-secrets` Kubernetes secret, under the `s3-access-key-id` and `s3-secret-access-key` keys. Steps to configure these are in the above [prerequisites](#secrets).

```yaml title="values.yaml"
global:
  storage:
    type: "s3"
    secretName: airbyte-config-secrets # Name of your Kubernetes secret.
    bucket: # S3 bucket names that you've created. We recommend storing the following all in one bucket.
      log: airbyte-bucket
      state: airbyte-bucket
      workloadOutput: airbyte-bucket
    s3:
      region: "" # e.g. us-east-1
      accessKeyIdSecretKey: s3-access-key-id
      secretAccessKeySecretKey: s3-secret-access-key
      accessKeyId: "" # Optional if not using secretName
      secretAccessKey: "" # Optional if not using secretName
```

Airbyte authenticates to S3 using static access keys whenever an access key ID is set. If the access key ID is empty, Airbyte falls back to the AWS SDK default credential provider chain (for example, an IAM role attached to the pod or node).

If you use an IAM role and reference an existing Kubernetes Secret with `secretName`, keep both `s3-access-key-id` and `s3-secret-access-key` in that Secret with empty string values (`""`) so Kubernetes can mount the environment variables while Airbyte falls back to the IAM role. Alternatively, omit `secretName` and leave `accessKeyId` and `secretAccessKey` empty.

</TabItem>
<TabItem value="S3-compatible" label="S3-compatible">

To use an external S3-compatible object store with a custom endpoint (such as external MinIO, Ceph, or Cloudflare R2), set `global.storage.type` to `"minio"`, configure `global.storage.minio.endpoint`, and set `minio.enabled: false` so Helm doesn't deploy the default internal MinIO instance. Steps to configure the credentials Secret are in [Secrets](#secrets).

```yaml title="values.yaml"
minio:
  enabled: false

global:
  storage:
    type: "minio"
    secretName: airbyte-config-secrets # Name of your Kubernetes secret.
    bucket: # Bucket names that you've created. We recommend storing the following all in one bucket.
      log: airbyte-bucket
      state: airbyte-bucket
      workloadOutput: airbyte-bucket
    minio:
      endpoint: "https://s3-compatible.example.com" # Custom S3-compatible endpoint URL
      accessKeyIdSecretKey: minio-access-key-id
      secretAccessKeySecretKey: minio-secret-access-key
```

</TabItem>
<TabItem value="GCS" label="GCS">

Ensure you've already created a Kubernetes secret containing the credentials blob for the service account to be assumed by the cluster. By default, secrets are expected in the `airbyte-config-secrets` Kubernetes secret, under a `gcp.json` key. Steps to configure these are in the above [prerequisites](#secrets).

```yaml title="values.yaml"
global:
  storage:
    type: "gcs"
    secretName: airbyte-config-secrets
    bucket: # GCS bucket names that you've created. We recommend storing the following all in one bucket.
      log: airbyte-bucket
      state: airbyte-bucket
      workloadOutput: airbyte-bucket
    gcs:
      credentialsJsonSecretKey: gcp.json
```

</TabItem>

<TabItem value="Azure Blob" label="Azure">

Ensure you've already created a Kubernetes Secret containing the connection string to be used by the cluster. Steps to configure the secret are in the above [prerequisites](#secrets). In the Helm chart, set the secret name and the key of the connection string. Set the three destination containers within the storage account under the `bucket` map.

```yaml title="values.yaml"
global:
  storage:
    type: "azure"
    secretName: airbyte-config-secrets # Name of your Kubernetes secret.
    bucket: # Name Containers that you've created. We recommend storing the following all in one Container.
      log: airbyte-container
      state: airbyte-container
      workloadOutput: airbyte-container
    azure:
      connectionStringSecretKey: azure-blob-store-connection-string # key of your Kubernetes secret
```

</TabItem>

</Tabs>
