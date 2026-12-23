---
products: enterprise-flex
sidebar_label: Deploy a data plane with Helm
---

import Tabs from '@theme/Tabs';
import TabItem from '@theme/TabItem';

# Deploy a data plane with Helm in Enterprise Flex

Airbyte Enterprise Flex customers can use Airbyte's public API to define regions and create independent data planes that operate in those regions. This ensures you're satisfying your data residency and governance requirements with a single Airbyte Cloud deployment, and it can help you reduce data egress costs with cloud providers.

![Stylized diagram showing a control plane above multiple data planes in different global regions](img/data-planes.png)

## How it works

If you're not familiar with Kubernetes, think of the control plane as the brain and data planes as the muscles doing work the brain tells them to do.

- The control plane is responsible for Airbyte's user interface, APIs, Terraform provider, and orchestrating work. Airbyte manages this for you in the cloud, reducing the time and resources it takes to start moving your data.
- The data plane initiates jobs, syncs data, completes jobs, and reports its status back to the control plane. We offer [cloud regions](https://docs.airbyte.com/platform/cloud/managing-airbyte-cloud/manage-data-residency) equipped to do this for you, but you also have the flexibility to deploy your own to keep sensitive data protected or meet local data residency requirements.

This separation of duties is what allows a single Airbyte deployment to ensure your data remains segregated and compliant.

By default, Airbyte has a single data plane that any workspace in the organization can access, and it's automatically tied to the default workspace when Airbyte first starts. To configure additional data planes and regions, complete these steps.

If you have not already, ensure you have the [required infrastructure](getting-started) to run your data plane.

1. [Create a region](#step-1).
2. [Create a data plane](#step-2) in that region.
3. [Configure Kubernetes secrets](#step-3).
4. [Create your values.yaml file](#step-4).
5. [Deploy your data plane](#step-5).
6. [Associate your region to an Airbyte workspace](#step-6). You can tie each workspace to exactly one region.


## Prerequisites

Before you begin, make sure you've completed the following:

- You must be an Organization Administrator to manage regions and data planes.

- You need a Kubernetes cluster on which your data plane can run. For example, if you want your data plane to run on eu-west-1, create an EKS cluster on eu-west-1.

- You need to use a [secrets manager](/platform/deploying-airbyte/integrations/secrets) for the connections on your data plane. See [secrets manager requirements](#secrets-manager-requirements) below for details.

- If you haven't already, get access to Airbyte's API by creating an application and generating an access token. For help, see [Configuring API access](/platform/using-airbyte/configuring-api-access).

### Secrets manager requirements {#secrets-manager-requirements}

Enterprise Flex data planes require an external secrets manager for connector credentials. If Airbyte registers the store configuration in the control plane, the data plane gets that configuration from the control plane. If Airbyte registers your store to use the configuration in your data plane environment, the data plane uses its local store credentials instead. For details on what the control plane can access in either setup, see [What data leaves your network](../hybrid-deployment.md#what-data-leaves-your-network).

- Use one of Airbyte's supported secrets managers: AWS Secrets Manager, Google Secret Manager, Azure Key Vault, or HashiCorp Vault. For Kubernetes secret manifests and `values.yaml` examples, see [Secret Management](/platform/deploying-airbyte/integrations/secrets).
- Only access key authentication is supported on data planes at this time.
- Modifying the configuration of connector secret storage causes existing connectors to fail. Use newly created workspaces with the new data plane whenever possible.

See [Get started with Enterprise Flex](/platform/enterprise-flex/getting-started#self-managed-data-planes) for additional self-managed data plane considerations.

#### Use secret references {#use-secret-references}

Airbyte registers your secret store and determines where its configuration comes from. To switch between the two setups below, contact Airbyte. Changing your Helm values alone doesn't switch your setup.

Airbyte registers a store for your whole organization or for a single workspace. A workspace's own registration takes precedence over the organization's, so the workspaces on your data plane can use a different store or setup than the rest of your organization. Ask Airbyte to register the store before you create connectors in those workspaces.

- If Airbyte registers your store to use the configuration in your data plane environment, you configure the store in the data plane's Helm values. The control plane can't write connector credentials to that store, so you must use secret references instead of entering credential values.
- If Airbyte registers the store configuration in the control plane, secret references are optional. You can also enter credential values directly.

If your store uses the configuration in your data plane environment and you deploy with version `2.6.0` of the `airbyte-data-plane` Helm chart, use the example for your secret manager below. The examples use the `airbyte-config-secrets` Kubernetes Secret and keys from [Secret Management](../deploying-airbyte/integrations/secrets.md#secrets). Add the settings to your data plane's `values.yaml`, replacing the example region, project ID, vault URL, or tenant ID with your own as applicable.

<Tabs>
<TabItem value="AWS Secrets Manager" label="AWS Secrets Manager" default>

Add both key references under `workloadLauncher.extraEnv` so the job pod's `init` container can read the AWS access key ID and secret access key. Use the Kubernetes Secret name and key names, not the credentials themselves.

```yaml title="values.yaml"
secretsManager:
  type: AWS_SECRET_MANAGER
  secretName: airbyte-config-secrets
  awsSecretManager:
    region: us-west-2
    accessKeyIdSecretKey: aws-secret-manager-access-key-id
    secretAccessKeySecretKey: aws-secret-manager-secret-access-key
workloadLauncher:
  extraEnv:
    - name: AWS_SECRET_MANAGER_ACCESS_KEY_ID_REF_NAME
      value: airbyte-config-secrets
    - name: AWS_SECRET_MANAGER_ACCESS_KEY_ID_REF_KEY
      value: aws-secret-manager-access-key-id
    - name: AWS_SECRET_MANAGER_SECRET_ACCESS_KEY_REF_NAME
      value: airbyte-config-secrets
    - name: AWS_SECRET_MANAGER_SECRET_ACCESS_KEY_REF_KEY
      value: aws-secret-manager-secret-access-key
```

</TabItem>
<TabItem value="Google Secret Manager" label="Google Secret Manager">

Add the Kubernetes Secret name and the `gcp.json` key under `workloadLauncher.extraEnv` so the job pod's `init` container can read the service account credentials. Don't paste the credentials JSON into `values.yaml`.

```yaml title="values.yaml"
secretsManager:
  type: GOOGLE_SECRET_MANAGER
  secretName: airbyte-config-secrets
  googleSecretManager:
    projectId: my-gcp-project
    credentialsSecretKey: gcp.json
workloadLauncher:
  extraEnv:
    - name: SECRET_STORE_GCP_SECRET_NAME
      value: airbyte-config-secrets
    - name: SECRET_STORE_GCP_SECRET_KEY
      value: gcp.json
```

If you omit `credentialsSecretKey`, the chart reads the `SECRET_STORE_GCP_CREDENTIALS` key instead. In either case, set `SECRET_STORE_GCP_SECRET_KEY` to the key the chart reads.

</TabItem>
<TabItem value="Azure Key Vault" label="Azure Key Vault">

Set the Kubernetes Secret name and its client ID and client secret keys under `secretsManager`. The chart supplies the references for the job pod's `init` container automatically, so you don't need any `workloadLauncher.extraEnv` entries for Azure.

```yaml title="values.yaml"
secretsManager:
  type: AZURE_KEY_VAULT
  secretName: airbyte-config-secrets
  azureKeyVault:
    vaultUrl: https://my-vault.vault.azure.net/
    tenantId: "<your-azure-tenant-id>"
    clientIdSecretKey: azure-key-vault-client-id
    clientSecretSecretKey: azure-key-vault-client-secret
```

</TabItem>
</Tabs>

To use a secret reference:

1. Create the secret directly in the secret manager that serves your connector's workspace. Grant the identity your data plane uses to access the store permission to read the secret.
2. When you create or update a source or destination, enter `secret_coordinate::<name or path>` as the entire value of the existing secret field. Use the same string in the public API's `configuration` object. The prefix is case-sensitive.

   | Secret manager | Example value | How Airbyte reads the secret |
   | --- | --- | --- |
   | AWS Secrets Manager | `secret_coordinate::production/database/password` | Use the secret name or ARN. Airbyte reads the entire `SecretString`. |
   | Google Secret Manager | `secret_coordinate::database-password` | For a global secret, use the secret ID, not a `projects/...` resource name. Airbyte reads the `latest` version. |
   | Azure Key Vault | `secret_coordinate::database-password` | Use the secret name. Airbyte converts underscores in the name to hyphens. |

   Each reference identifies a whole secret, not a field inside a JSON secret. Store each credential you need to reference separately.

3. In the Airbyte UI, select **Save & Test** when you create or edit the connector. If the form only offers **Save**, save the connector first. To verify a saved connector, including one configured through the public API or Terraform, open its settings and select **Retest saved source** or **Retest saved destination**, or run a sync that uses the connector. The public API doesn't provide a connection check endpoint.

   The secret field is masked by default when you read back the configuration. To see the reference rather than the mask, use `includeSecretCoordinates=true` on a [supported API endpoint](../operating-airbyte/external-secrets.md#external-secret-references).

If saving fails, confirm that Airbyte registered a secret store for your workspace or organization. The public API can return HTTP 500 (`unexpected-problem`) if no store is registered or if you send a credential value when only the data plane can access the store. A pattern in the connector's schema can also reject the prefixed string.

Saving a reference doesn't verify that the secret exists. If a check or sync reports `That secret was not found in the store! Coordinate: <name>`, check the job pod's `init` container logs. Confirm that the data plane uses the intended store, the secret exists under the specified name, and the `init` container has credentials with permission to read it.

To rotate a credential, update its value in the store without changing the reference, or create a new secret and update the connector field to reference it. Verify the change on the saved connector.

### Infrastructure prerequisites

For a production-ready deployment of self-managed data planes, you require the following infrastructure components. Airbyte recommend deploying to Amazon EKS, Google Kubernetes Engine, or Azure Kubernetes Service.

<Tabs>
<TabItem value="Amazon" label="Amazon" default>

| Component                | Recommendation                                                                                                                                                            |
| ------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Kubernetes Cluster       | Amazon EKS cluster running on EC2 instances in [2 or more availability zones](https://docs.aws.amazon.com/eks/latest/userguide/disaster-recovery-resiliency.html). |
| External Secrets Manager | [Amazon Secrets Manager](/platform/operator-guides/configuring-airbyte#secrets) for storing connector secrets, using a dedicated Airbyte role using a [policy with all required permissions](/platform/operating-airbyte/external-secrets#step-1-configure-cloud-provider-permissions). |
| Object Storage (Optional)| Amazon S3 bucket with a directory for log storage.                                                                         |

</TabItem>
<TabItem value="Azure" label="Azure" default>

| Component                | Recommendation                                                                                                                                                            |
| ------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Kubernetes Cluster       | Azure Kubernetes Service cluster running in [2 or more availability zones](https://learn.microsoft.com/en-us/azure/aks/reliability-zone-resiliency-recommendations). |
| External Secrets Manager | [Azure Key Vault](/platform/operator-guides/configuring-airbyte#secrets) for storing connector secrets, using a dedicated Airbyte role using a [policy with all required permissions](/platform/operating-airbyte/external-secrets#step-1-configure-cloud-provider-permissions). |
| Object Storage (Optional)| Azure Blob Storage with a directory for log storage.                                                                         |

</TabItem>
</Tabs>

A few notes on Kubernetes cluster provisioning for self-managed data planes and Airbyte Enterprise Flex:

- We support Amazon Elastic Kubernetes Service (EKS) on EC2, Google Kubernetes Engine (GKE) on Google Compute Engine (GCE), or Azure Kubernetes Service (AKS) on Azure.
- While we support GKE Autopilot, we do not support Amazon EKS on Fargate.

We require you to install and configure the following Kubernetes tooling:

1. Install `helm` by following [these instructions](https://helm.sh/docs/intro/install/)
2. Install `kubectl` by following [these instructions](https://kubernetes.io/docs/tasks/tools/).
3. Configure `kubectl` to connect to your cluster by using `kubectl use-context my-cluster-name`:

<details>
<summary>Configure kubectl to connect to your cluster</summary>

<Tabs>
<TabItem value="Amazon EKS" label="Amazon EKS" default>

1. Configure your [AWS CLI](https://docs.aws.amazon.com/cli/latest/userguide/cli-chap-configure.html) to connect to your project.
2. Install [eksctl](https://eksctl.io/introduction/).
3. Run `eksctl utils write-kubeconfig --cluster=$CLUSTER_NAME` to make the context available to kubectl.
4. Use `kubectl config get-contexts` to show the available contexts.
5. Run `kubectl config use-context $EKS_CONTEXT` to access the cluster with kubectl.

</TabItem>

<TabItem value="GKE" label="GKE">

1. Configure `gcloud` with `gcloud auth login`.
2. On the Google Cloud Console, the cluster page will have a "Connect" button, with a command to run locally: `gcloud container clusters get-credentials $CLUSTER_NAME --zone $ZONE_NAME --project $PROJECT_NAME`.
3. Use `kubectl config get-contexts` to show the available contexts.
4. Run `kubectl config use-context $EKS_CONTEXT` to access the cluster with kubectl.

</TabItem>
</Tabs>

</details>

We also require you to create a Kubernetes namespace for your Airbyte deployment:

```
kubectl create namespace airbyte
```

## 1. Create a region {#step-1}

The first step is to create a region. Regions are objects that contain data planes, and which you associate to workspaces.

<details>
  <summary>Request</summary>

Send a POST request to /v1/regions/.

```bash
curl --request POST \
  --url https://api.airbyte.com/v1/regions \
  --header "Authorization: Bearer $TOKEN" \
  --header "Content-Type: application/json" \
  --data '{
  "name": "aws-us-east-1",
  "organizationId": "00000000-0000-0000-0000-000000000000"
}'
```

Include the following parameters in your request.

| Body parameter   | Required? | Description                                                                                                                              |
| ---------------- | --------- | ---------------------------------------------------------------------------------------------------------------------------------------- |
| `name`           | Required  | The name of your region in Airbyte. We recommend as best practice that you include the cloud provider  (if applicable), and actual region in the name. |
| `organizationId` | Required  | Your Airbyte organization ID. To find this in the UI, navigate to **Organizaton settings** > **General**.                                             |
| `enabled`        | Optional  | Defaults to true. Set this to `false` if you don't want this region enabled.                                                             |

For additional request examples, see [the API reference](https://reference.airbyte.com/reference/regions#/).

</details>

<details>
  <summary>Response</summary>

Make note of your `regionId`. You need it to create a data plane.

```json title="200 Successful operation"
{
  //highlight-next-line
  "regionId": "uuid-string",
  "name": "region-name",
  "organizationId": "org-uuid-string",
  "enabled": true,
  "createdAt": "timestamp-string",
  "updatedAt": "timestamp-string"
}
```
</details>

## 2. Create a data plane {#step-2}

Once you have a region, you create a data plane within it.

<details>
  <summary>Request</summary>

Send a POST request to /v1/dataplanes.

```bash
curl -X POST https://api.airbyte.com/v1/dataplanes \
  --header "Authorization: Bearer $TOKEN" \
  --header "Content-Type: application/json" \
  -d '{
    "name": "aws-us-east-1",
    "regionId": "00000000-0000-0000-0000-000000000000"
  }'
```

Include the following parameters in your request.

| Body parameter | Required? | Description                                                                                                         |
| -------------- | --------- | ------------------------------------------------------------------------------------------------------------------- |
| `name`         | Required  | The name of your data plane. For simplicity, you might want to name it based on the region in which you created it. |
| `regionId`     | Optional  | The region this data plane belongs to.                                                                              |

For additional request examples, see [the API reference](https://reference.airbyte.com/reference/dataplanes#/).

</details>

<details>
  <summary>Response</summary>

Make note of your `dataplaneId`, `clientId` and `clientSecret`. You need these values later to deploy your data plane on Kubernetes.

```json title="200 Successful operation"
json
{
  "dataplaneId": "uuid-string",
  "clientId": "client-id-string",
  "clientSecret": "client-secret-string"
}
```

</details>


## 3. Configure Kubernetes Secrets {#step-3}

Your data plane relies on Kubernetes secrets to identify itself with the control plane.

Create the required Kubernetes secrets before deploying your data plane. In [step 4](#step-4), you reference the secrets by name and key in `values.yaml`.

See [Secrets manager requirements](#secrets-manager-requirements) for the two ways to configure access to your secrets manager. Only access key authentication is supported.

While you can set the name of the secret to whatever you prefer, you need to set that name in your values.yaml file. For this reason it's easiest to keep the name of airbyte-config-secrets unless you have a reason to change it.

<details>
<summary>airbyte-config-secrets</summary>

<Tabs>
<TabItem value="AWS" label="AWS" default>

```yaml
apiVersion: v1
kind: Secret
metadata:
  name: airbyte-config-secrets
type: Opaque
stringData:
  # Insert the data plane credentials received in step 2
  DATA_PLANE_CLIENT_ID: your-data-plane-client-id
  DATA_PLANE_CLIENT_SECRET: your-data-plane-client-secret
  
  # Set these keys if your data plane Helm values reference them.
  AWS_SECRET_MANAGER_ACCESS_KEY_ID: your-aws-secret-manager-access-key
  AWS_SECRET_MANAGER_SECRET_ACCESS_KEY: your-aws-secret-manager-secret-key
  # Set these keys if you configure a self-managed S3 bucket.
  S3_ACCESS_KEY_ID: your-s3-access-key
  S3_SECRET_ACCESS_KEY: your-s3-secret-key
```

Apply your secrets manifest in your command-line tool with `kubectl`: `kubectl apply -f <file>.yaml -n <namespace>`.

You can also use `kubectl` to create the secret directly from the command-line tool:

```bash
kubectl create secret generic airbyte-config-secrets \
  --from-literal=DATA_PLANE_CLIENT_ID='' \
  --from-literal=DATA_PLANE_CLIENT_SECRET='' \
  --from-literal=S3_ACCESS_KEY_ID='' \
  --from-literal=S3_SECRET_ACCESS_KEY='' \
  --from-literal=AWS_SECRET_MANAGER_ACCESS_KEY_ID='' \
  --from-literal=AWS_SECRET_MANAGER_SECRET_ACCESS_KEY='' \
  --namespace airbyte
```

</TabItem>

<TabItem value="Azure" label="Azure" default>

Create the Kubernetes Secret separately with the name and keys referenced below. Add these settings to your Helm values in [step 4](#step-4). This example isn't a Kubernetes Secret manifest.

```yaml title="values.yaml"
airbyteUrl: https://cloud.airbyte.com # Base URL for the control plane so Airbyte knows where to authenticate

dataPlane:
  # Used to render the data plane creds secret into the Helm chart.
  secretName: airbyte-config-secrets
  # Optional: the dataplaneId from step 2. If the client ID is wrong, Airbyte uses it
  # to report the failed login against this data plane. Values that aren't UUIDs are ignored.
  id: ""

  # Describe secret name and key where each of the client ID and secret are stored
  clientIdSecretName: airbyte-config-secrets
  clientIdSecretKey: DATA_PLANE_CLIENT_ID
  clientSecretSecretName: airbyte-config-secrets
  clientSecretSecretKey: DATA_PLANE_CLIENT_SECRET

# Secret manager secrets/config
secretsManager:
  secretName: airbyte-config-secrets
  type: AZURE_KEY_VAULT
  azureKeyVault:
      vaultUrl: ## https://my-vault.vault.azure.net/
      tenantId: ## 3fc863e9-4740-4871-bdd4-456903a04d4e
      clientId: ""
      clientIdSecretKey: ""
      clientSecret: ""
      clientSecretSecretKey: ""
```

</TabItem>

</Tabs>
</details>

## 4. Create your deployment values {#step-4}

Add the following overrides to a new `values.yaml` file.

```yaml title="values.yaml"
airbyteUrl: https://cloud.airbyte.com # Base URL for the control plane so Airbyte knows where to authenticate

dataPlane:
  # Used to render the data plane creds secret into the Helm chart.
  secretName: airbyte-config-secrets
  # Optional: the dataplaneId from step 2. If the client ID is wrong, Airbyte uses it
  # to report the failed login against this data plane. Values that aren't UUIDs are ignored.
  id: ""

  # Describe secret name and key where each of the client ID and secret are stored
  clientIdSecretName: airbyte-config-secrets
  clientIdSecretKey: DATA_PLANE_CLIENT_ID
  clientSecretSecretName: airbyte-config-secrets
  clientSecretSecretKey: DATA_PLANE_CLIENT_SECRET


# S3 bucket secrets/config
# Only set this section if you are using a self-managed bucket, otherwise it can be omitted.
storage:
  secretName: airbyte-config-secrets
  type: "s3"
  bucket:
    log: my-bucket-name
    state: my-bucket-name
    workloadOutput: my-bucket-name 
  s3:
    region: "us-west-2"
    authenticationType: credentials
    accessKeyIdSecretKey: S3_ACCESS_KEY_ID
    secretAccessKeySecretKey: S3_SECRET_ACCESS_KEY

# Secret manager secrets/config
secretsManager:
  secretName: airbyte-config-secrets
  type: AWS_SECRET_MANAGER
  awsSecretManager:
    region: us-west-2 
    accessKeyIdSecretKey: AWS_SECRET_MANAGER_ACCESS_KEY_ID 
    secretAccessKeySecretKey: AWS_SECRET_MANAGER_SECRET_ACCESS_KEY
```

## 5. Deploy your data plane {#step-5}

First, add the Airbyte Helm chart repository and update your local index.

```bash
helm repo add airbyte https://airbytehq.github.io/charts
helm repo update
```

The `airbyte-data-plane` chart is published to `https://airbytehq.github.io/charts`. You can browse all available chart versions on [Artifact Hub](https://artifacthub.io/packages/helm/airbyte/airbyte-data-plane).

Then, deploy the data plane using `helm upgrade`. The examples here may not reflect your actual Airbyte version and namespace conventions, so make sure you use the settings that are appropriate for your environment.

```bash title="Example using the default namespace in your cluster"
helm upgrade --install airbyte-enterprise airbyte/airbyte-data-plane --version 2.4.0 --values values.yaml
```

```bash title="Example using or creating a namespace called 'airbyte-dataplane'"
helm upgrade --install airbyte-enterprise airbyte/airbyte-data-plane --version 2.4.0 -n airbyte-dataplane --create-namespace --values values.yaml
```

## 6. Associate a region to a workspace {#step-6}

One you have a region and a data plane, you need to associate that region to your workspace. You can associate a workspace with a region when you create that workspace or later, after it exists.

:::note
You can only associate each workspace with one region.
:::

<Tabs>
  <TabItem value="workspace-association-ui" label="UI" default>

Follow these steps to associate your region to your current workspace using Airbyte's user interface.

1. In the navigation panel, click **Workspace settings** > **General**.

2. Under **Region**, select your region.

3. Click **Save changes**. Now, run any sync. You will see the workloads spin up in the new data plane you've configured.

  </TabItem>
  <TabItem value="workspace-association-api" label="API">

When creating a new workspace:

<details>
  <summary>Request</summary>

Send a POST request to /v1/workspaces/

```bash
curl -X POST "api.airbyte.com/v1/workspaces" \
  --header "Authorization: Bearer $TOKEN" \
  --header "Content-Type: application/json" \
  -d '{
    "name": "My New Workspace",
    "dataResidency": "auto"
  }'
```

Include the following parameters in your request.

| Body parameter  | Description                                               |
| --------------- | --------------------------------------------------------- |
| `name`          | The name of your workspace in Airbyte.                    |
| `dataResidency` | A string with a region identifier you received in step 1. |

For additional request examples, see [the API reference](https://reference.airbyte.com/reference/workspaces#/).

</details>

<details>
  <summary>Response</summary>

```json
{
  "workspaceId": "uuid-string",
  "name": "workspace-name",
  "dataResidency": "auto",
  "notifications": {
    "failure": {},
    "success": {}
  }
}
```

</details>

When updating a workspace:

<details>
  <summary>Request</summary>

Send a PATCH request to /v1/workspaces/`{workspaceId}`.

```bash
curl -X PATCH "https://api.airbyte.com/v1/workspaces/{workspaceId}" \
  --header "Authorization: Bearer $TOKEN" \
  --header "Content-Type: application/json" \
  -d '{
    "name": "Updated Workspace Name",
    "dataResidency": "us-west"
  }'
```

Include the following parameters in your request.

| Body parameter  | Description                                               |
| --------------- | --------------------------------------------------------- |
| `name`          | The name of your workspace in Airbyte.                    |
| `dataResidency` | A string with a region identifier you received in step 1. |

For additional request examples, see [the API reference](https://reference.airbyte.com/reference/workspaces#/).

</details>

<details>
  <summary>Response</summary>

```json
{
  "workspaceId": "uuid-string",
  "name": "updated-workspace-name",
  "dataResidency": "region-identifier",
  "notifications": {
    "failure": {},
    "success": {}
  }
}
```

</details>
  </TabItem>
</Tabs>

## Upgrade your data plane {#upgrade}

Airbyte releases new versions of the `airbyte-data-plane` chart regularly, and you're responsible for upgrading your self-managed data planes. To learn which versions Airbyte supports, how often to upgrade, and how to upgrade, see the [support and upgrade policy](support-and-upgrade-policy).

## Check which region your workspaces use

<Tabs>
  <TabItem value="check-regions" label="UI" default>

You can see a list of your workspaces and the region associated to each from Airbyte's organization settings.

1. In Airbyte's user interface, click **Workspace settings** > **General**. Airbyte displays your workspaces and each workspace region under **Regions**.

![Multiple regions displayed in Airbyte's General Organization settings](img/multiple-regions-in-airbyte.png)

  </TabItem>
  <TabItem value="check-regions-api" label="API">

Request:

```bash
bash
curl -X GET "https://api.airbyte.com/v1/workspaces/{workspaceId}" \
  -H "Authorization: Bearer YOUR_ACCESS_TOKEN" \
  -H "Content-Type: application/json"
```

Response:

```json
{
  "workspaceId": "18dccc91-0ab1-4f72-9ed7-0b8fc27c5826",
  "name": "Acme Company",
  //highlight-next-line
  "dataResidency": "auto",
}
```

  </TabItem>
</Tabs>
