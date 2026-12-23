---
products: cloud-teams
sidebar_label: External Secret Management
---

import Tabs from '@theme/Tabs';
import TabItem from '@theme/TabItem';

# External Secret Management

This guide provides step-by-step instructions for configuring external secrets management with Airbyte. External secrets management allows Airbyte to securely store and manage connection credentials in your cloud provider's secrets manager (AWS Secrets Manager, Azure Key Vault, or Google Cloud Secret Manager) instead of storing them in Airbyte's internal database.

:::info
External secrets management is available for Airbyte Pro and Enterprise Flex customers.
:::

## Prerequisites

- Airbyte organization on a Pro or Enterprise Flex plan
- Active account with your chosen cloud provider (AWS, Azure, or GCP)
- Appropriate permissions to create and manage IAM roles/policies or service principals
- Access to your cloud provider's secrets management service

## Step 1: Configure Cloud Provider Permissions

First, you'll need to create the appropriate permissions in your cloud provider to allow Airbyte to manage secrets.

<Tabs>
<TabItem value="aws" label="AWS" default>

Create the following IAM policy in AWS for IAM role authentication. The policy lets Airbyte manage secrets, including deleting Airbyte-managed secrets that are no longer in use. The example uses the `AirbyteManaged` tag condition. For access-key authentication, grant the same actions, scope access to the secret resources Airbyte needs, and don't rely on Airbyte to add this tag.

```json
{
    "Version": "2012-10-17",
    "Statement": [
        {
            "Effect": "Allow",
            "Action": [
                "secretsmanager:GetSecretValue",
                "secretsmanager:CreateSecret",
                "secretsmanager:ListSecrets",
                "secretsmanager:DescribeSecret",
                "secretsmanager:TagResource",
                "secretsmanager:UpdateSecret"
            ],
            "Resource": [
                "*"
            ],
            "Condition": {
                "ForAllValues:StringEquals": {
                    "secretsmanager:ResourceTag/AirbyteManaged": "true"
                }
            }
        },
        {
            "Effect": "Allow",
            "Action": "secretsmanager:DeleteSecret",
            "Resource": "*",
            "Condition": {
                "StringEquals": {
                    "secretsmanager:ResourceTag/AirbyteManaged": "true"
                }
            }
        }
    ]
}
```

</TabItem>
<TabItem value="azure" label="Azure">

Airbyte requires the ability to write and read secrets in an Azure Key Vault. The built-in role that supports this is the **Key Vault Secrets Officer** role. Assign this role to the service principal that Airbyte uses to access your Key Vault.

```json
{
    "id": "/providers/Microsoft.Authorization/roleDefinitions/b86a8fe4-44ce-4948-aee5-eccb2c155cd7",
    "properties": {
        "roleName": "Key Vault Secrets Officer",
        "description": "Perform any action on the secrets of a key vault, except manage permissions. Only works for key vaults that use the 'Azure role-based access control' permission model.",
        "assignableScopes": ["/"],
        "permissions": [
            {
                "actions": [
                    "Microsoft.Authorization/*/read",
                    "Microsoft.Insights/alertRules/*",
                    "Microsoft.Resources/deployments/*",
                    "Microsoft.Resources/subscriptions/resourceGroups/read",
                    "Microsoft.Support/*",
                    "Microsoft.KeyVault/checkNameAvailability/read",
                    "Microsoft.KeyVault/deletedVaults/read",
                    "Microsoft.KeyVault/locations/*/read",
                    "Microsoft.KeyVault/vaults/*/read",
                    "Microsoft.KeyVault/operations/read"
                ],
                "notActions": [],
                "dataActions": ["Microsoft.KeyVault/vaults/secrets/*"],
                "notDataActions": []
            }
        ]
    }
}
```

</TabItem>
<TabItem value="gcp" label="Google Cloud">

Contact your Airbyte representative for GCP setup guidance and policy documentation.

</TabItem>
</Tabs>

## Step 2: Choose Authentication Method

The authentication method varies by cloud provider:

<Tabs>
<TabItem value="aws" label="AWS" default>

AWS supports two authentication methods:

| Method | Use Case | Security Note |
|--------|----------|---------------|
| **IAM Role (Recommended)** | Best for EKS deployments or when using IRSA (IAM Roles for Service Accounts) | More secure - no static credentials, uses temporary credentials |
| **Access Key** | For EC2 instances or non-Kubernetes deployments | Requires managing static credentials securely |

</TabItem>
<TabItem value="azure" label="Azure">

Azure uses service principal authentication with client credentials:

| Method | Use Case |
|--------|----------|
| **Service Principal with Client Secret** | Standard authentication method for Azure Key Vault access |

</TabItem>
<TabItem value="gcp" label="Google Cloud">

GCP authentication methods will be provided by your Airbyte representative during setup.

</TabItem>
</Tabs>

## Step 3: Set Up Cloud Provider Authentication

Follow the instructions for your chosen cloud provider:

<Tabs>
<TabItem value="aws" label="AWS" default>

Choose one of the following authentication methods:

IAM Role (Recommended)

1. Work with Airbyte to identify the AWS principal that will assume the role.
2. Create an IAM role that allows that principal to call `sts:AssumeRole`. In the role's trust policy, add a `StringEquals` condition for `sts:ExternalId`.
3. Attach the `AirbyteSecretsManagerPolicy` (created in Step 1) to the role.
4. Save the role ARN and the external ID for Step 4. The `externalId` in your Airbyte configuration must match the `sts:ExternalId` value in the trust policy.

IAM User with Access Keys

1. Create an IAM user
2. Attach the IAM policy for access-key authentication from Step 1 to this user
3. Generate an access key and secret access key for this user
4. Store these credentials securely in a way they can be safely shared with Airbyte

</TabItem>
<TabItem value="azure" label="Azure">

1. **Create an Azure Key Vault** (if you don't already have one)

2. **Create an application in Microsoft Entra ID**

   - This application will act as a service principal for Airbyte to access your Key Vault
   - Navigate to **Microsoft Entra ID** > **App registrations** > **New registration**
   - Name your application (e.g., "Airbyte Secrets Manager")
   - Register the application

3. **Create a client secret for the application**

   - In your application, go to **Manage** > **Certificates & secrets** > **Client secrets**
   - Click **New client secret**
   - Add a description and choose an expiration period
   - Click **Add** and **save the secret value immediately** (it's only shown once)

4. **Assign the Key Vault Secrets Officer role to the application**

   - Navigate to your Azure Key Vault
   - Go to **Access control (IAM)**
   - Click **Add** > **Add role assignment**
   - Under **Role**, select **Key Vault Secrets Officer**
   - Under **Members**, select **User, group, or service principal**
   - Search for and select the application you created
   - Click **Review + assign** to complete the role assignment

5. **Collect the required information**:

   - **Vault URI**: Found in your Key Vault's Overview page (e.g., `https://your-vault-name.vault.azure.net/`)
   - **Tenant ID**: Found in Microsoft Entra ID > Overview
   - **Client ID**: Found in your application's Overview page
   - **Client Secret Value**: The secret value you saved in step 3

</TabItem>
<TabItem value="gcp" label="Google Cloud">

Contact your Airbyte representative for detailed GCP setup instructions.

</TabItem>
</Tabs>

## Step 4: Provide Configuration to Airbyte

Provide Airbyte with the configuration details using the appropriate JSON format for your cloud provider:

<Tabs>
<TabItem value="aws" label="AWS" default>

IAM Role Example:

```json
{
  "auth_type": "IAM_ROLE",
  "roleArn": "arn:aws:iam::123456789012:role/AirbyteSecretsRole",
  "awsRegion": "us-east-1",
  "externalId": "YOUR_EXTERNAL_ID",
  "tagKey": "AirbyteManaged"
}
```

Access Key Example:

```json
{
  "auth_type": "ACCESS_KEY",
  "awsAccessKey": "AKIAIOSFODNN7EXAMPLE",
  "awsSecretAccessKey": "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
  "awsRegion": "us-west-2"
}
```

Airbyte uses `tagKey` only with IAM role authentication. When you set it to `AirbyteManaged`, Airbyte tags newly created secrets with `AirbyteManaged=true`. Airbyte doesn't add this tag with access-key authentication.

</TabItem>
<TabItem value="azure" label="Azure">

Example:

```json
{
  "vaultUrl": "https://my-airbyte-vault.vault.azure.net/",
  "tenantId": "12345678-1234-1234-1234-123456789012",
  "clientId": "87654321-4321-4321-4321-210987654321",
  "clientSecret": "your-client-secret-value-here"
}
```

</TabItem>
<TabItem value="gcp" label="Google Cloud">

Configuration format will be provided by your Airbyte representative.

</TabItem>
</Tabs>

In the Airbyte API, these secret storage configuration endpoints use the internal configuration API path, such as `POST /v1/secret_storage/create`, `POST /v1/secret_storage/list`, `POST /v1/secret_storage/get`, `POST /v1/secret_storage/delete`, and `POST /v1/secret_storage/migrate`.

## Using External Secret References in Connector Configurations {#external-secret-references}

Once your secret storage is configured, you can reference secrets stored in your external secret manager when creating or updating connectors via the API or Terraform. Instead of passing a raw secret value, use the `secret_coordinate::` prefix followed by the key or path of the secret in your configured secret manager.

This is useful when:

- You manage secrets externally (for example, via Terraform, CI/CD pipelines, or a secrets team) and want Airbyte connectors to reference them without Airbyte ever seeing the plain text value.
- You want to rotate secrets in your secret manager without updating Airbyte connector configurations.
- Compliance requirements prevent you from sending secret values through the Airbyte API.

### How It Works

Any field in a connector spec marked `airbyte_secret: true` can accept a value prefixed with `secret_coordinate::`. When Airbyte sees this prefix, it strips the prefix and stores the remaining text as an external reference to the secret in your configured secret manager rather than writing the value to Airbyte's own secret persistence.

At runtime, Airbyte resolves the reference by reading the secret value from your configured secret manager.

### Supported APIs

External secret references work with source and destination create and update endpoints.

For the public API, use the `configuration` field:

- **Create Source** (`POST /public/v1/sources`)
- **Update Source** (`PUT /public/v1/sources/{sourceId}`)
- **Patch Source** (`PATCH /public/v1/sources/{sourceId}`)
- **Create Destination** (`POST /public/v1/destinations`)
- **Update Destination** (`PUT /public/v1/destinations/{destinationId}`)
- **Patch Destination** (`PATCH /public/v1/destinations/{destinationId}`)

For the internal configuration API, use the `connectionConfiguration` field:

- **Create Source** (`POST /v1/sources/create`)
- **Update Source** (`POST /v1/sources/update`)
- **Partial Update Source** (`POST /v1/sources/partial_update`)
- **Create Destination** (`POST /v1/destinations/create`)
- **Update Destination** (`POST /v1/destinations/update`)
- **Partial Update Destination** (`POST /v1/destinations/partial_update`)

### API Example

```bash
curl --request POST \
  --url https://api.airbyte.com/v1/sources \
  --header 'Authorization: Bearer <YOUR_ACCESS_TOKEN>' \
  --header 'Content-Type: application/json' \
  --data '{
    "name": "My Postgres Source",
    "workspaceId": "<YOUR_WORKSPACE_ID>",
    "definitionId": "<POSTGRES_SOURCE_DEFINITION_ID>",
    "configuration": {
      "host": "db.example.com",
      "port": 5432,
      "database": "mydb",
      "username": "airbyte_user",
      "password": "secret_coordinate::production/database/password"
    }
  }'
```

In this example, `password` is an `airbyte_secret` field. Instead of providing the actual password, you pass `secret_coordinate::production/database/password`, and Airbyte resolves it from your configured secret manager. For AWS Secrets Manager, `production/database/password` is an example path-style secret name; Airbyte uses the text after `secret_coordinate::` as the AWS Secrets Manager `SecretId`.

### Terraform Example

The same approach works with the [Airbyte Terraform Provider](https://registry.terraform.io/providers/airbytehq/airbyte/latest):

```hcl
resource "airbyte_source" "postgres" {
  name          = "My Postgres Source"
  workspace_id  = var.workspace_id
  definition_id = var.postgres_source_definition_id

  configuration = jsonencode({
    host     = "db.example.com"
    port     = 5432
    database = "mydb"
    username = "airbyte_user"
    password = "secret_coordinate::production/database/password"
  })
}
```

:::tip
Secret fields are masked by default when you read a source or destination. To read back stored secret coordinates instead, pass `includeSecretCoordinates=true` to the supported API read endpoints or set `include_secret_coordinates = true` on the `airbyte_source` or `airbyte_destination` Terraform data sources.
:::

Supported API read endpoints for returning coordinates:

- **Internal source read** (`POST /v1/sources/get_with_metadata`) with `includeSecretCoordinates: true` in the request body
- **Public source read** (`GET /public/v1/sources/{sourceId}?includeSecretCoordinates=true`)
- **Public destination read** (`GET /public/v1/destinations/{destinationId}?includeSecretCoordinates=true`)

The internal `POST /v1/sources/get` and `POST /v1/destinations/get` endpoints always mask secrets. Airbyte doesn't provide an internal `POST /v1/destinations/get_with_metadata` endpoint.

### Limitations

- The secret coordinate you pass after the `secret_coordinate::` prefix must match the key, path, or name of a secret that exists (or will exist) in the secret manager configured for your workspace or organization.
- If you submit a new `secret_coordinate::` reference to a secret in your own secret manager without configuring custom secret storage for your workspace or organization, Airbyte rejects the save with HTTP `400 Bad Request`. Configure custom secret storage before using the reference.

## Verification Steps

After providing your configuration to Airbyte:

1. Airbyte will create a test secret in your secrets manager
2. Verify the secret appears in your cloud provider's console:
   - **AWS**: Check AWS Secrets Manager in your specified region
   - **Azure**: Check your Azure Key Vault secrets
   - **GCP**: Check Google Cloud Secret Manager
3. If you use an AWS IAM role with `"tagKey": "AirbyteManaged"`, confirm the secret has the `AirbyteManaged=true` tag. Skip this tag check if you use AWS access keys.
4. All future connection credentials will be stored as secrets in your external secrets manager

## Best Practices

### General Best Practices

- **Use the most secure authentication method** available for your cloud provider and deployment type
- **Use specific tags or naming conventions** to differentiate Airbyte-managed secrets from other secrets
- **Monitor access logs** for your secrets manager (CloudTrail for AWS, Azure Monitor for Azure, Cloud Audit Logs for GCP)
- **Implement least privilege access** - only grant the minimum permissions required
- **Choose a region close to your Airbyte deployment** for better performance and lower latency

### AWS-Specific Best Practices

- **Prefer IAM Roles over Access Keys** for enhanced security
- **Rotate access keys regularly** if using ACCESS_KEY authentication
- **Scope access** to the secrets Airbyte manages. If you use IAM role authentication with `tagKey`, you can use the tag in your policy conditions.

### Azure-Specific Best Practices

- **Rotate client secrets regularly** before they expire
- **Use Azure Key Vault's built-in logging** to monitor access patterns
- **Consider using managed identities** where possible for additional security

## Troubleshooting

<Tabs>
<TabItem value="aws" label="AWS" default>

**Issue:** "Access Denied" errors when Airbyte tries to access Secrets Manager

**Solution:** Check that you attached the IAM policy to the role or user. If you use IAM role authentication with `tagKey`, check that the policy's tag condition matches the tag in your configuration.

**Issue:** Secrets not appearing in AWS Console

**Solution:** Check that the correct AWS region is specified in the configuration

**Issue:** IAM Role authentication not working

**Solution:** Check that the trust policy allows Airbyte's AWS principal to assume the role and that `sts:ExternalId` matches the `externalId` in your Airbyte configuration.

</TabItem>
<TabItem value="azure" label="Azure">

**Issue:** Authentication failures when accessing Key Vault

**Solution:** Verify the client secret is correct and has not expired. Check that the service principal has been assigned the Key Vault Secrets Officer role

**Issue:** "Access Denied" errors in Azure Key Vault

**Solution:** Confirm the application has the correct role assignment (Key Vault Secrets Officer) and that the role assignment has propagated (can take a few minutes)

**Issue:** Cannot find the Vault URI

**Solution:** Navigate to your Key Vault in the Azure Portal and copy the Vault URI from the Overview page

</TabItem>
<TabItem value="general" label="General">

**Issue:** Test secret creation fails

**Solution:** Review your cloud provider's audit logs to identify the specific permission issue. Ensure all required permissions from Step 1 are correctly configured

**Issue:** Connection credentials not being stored externally

**Solution:** Verify that external secrets management is enabled for your Airbyte organization and that the configuration was successfully applied

</TabItem>
</Tabs>

## Security Considerations

- **Never commit credentials to version control** - always use secure methods to share configuration details with Airbyte
- **Regularly review and rotate credentials** - especially client secrets and access keys
- **Enable audit logging** - monitor all access to your secrets manager for suspicious activity
- **Use encryption** - ensure data is encrypted both in transit and at rest (most cloud providers enable this by default)
- **Implement network restrictions** where possible - limit access to your secrets manager to known IP ranges or VPCs
- **Set appropriate secret expiration policies** - configure automatic rotation where supported

## Additional Resources

### AWS

- [AWS Secrets Manager Documentation](https://docs.aws.amazon.com/secretsmanager/)
- [IAM Roles for Service Accounts (IRSA)](https://docs.aws.amazon.com/eks/latest/userguide/iam-roles-for-service-accounts.html)


### Azure

- [Azure Key Vault Documentation](https://docs.microsoft.com/azure/key-vault/)
- [Microsoft Entra ID App Registration](https://docs.microsoft.com/azure/active-directory/develop/quickstart-register-app)


### GCP

- [Google Cloud Secret Manager Documentation](https://cloud.google.com/secret-manager/docs)
- Contact your Airbyte representative for GCP-specific guidance

## Support

If you encounter issues not covered in this guide, please contact your Airbyte Customer Success representative or reach out to [support@airbyte.com](mailto:support@airbyte.com).
