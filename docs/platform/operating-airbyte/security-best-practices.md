---
products: all
sidebar_label: Security best practices
---

# Security best practices

Follow these practices to reduce credential exposure, limit network access, and control who can manage your Airbyte deployment. Apply the recommendations that match your plan and architecture, from Airbyte Cloud to Airbyte Core and Enterprise Flex.

For an overview of Airbyte's architecture, compliance certifications, and vulnerability disclosure process, see [Security](./security.md).

## Secure network access

Restrict network paths between Airbyte, your sources, and your destinations so only authorized traffic can reach your data systems.

### Restrict traffic with IP allowlists

If your sources or destinations sit behind a firewall, restrict inbound access to Airbyte's static IP addresses instead of opening endpoints to the public internet.

- On **Airbyte Cloud**, allowlist the regional IP addresses listed in [IP allowlist](./ip-allowlist.md).
- If your organization uses the Context Layer, allowlist the additional Context Layer IP addresses documented on the same page.
- On **Airbyte Core**, deploy Airbyte inside a private network, restrict access to the Airbyte UI and API by IP or VPN, and place a reverse proxy with TLS in front of the deployment. See [Securing Airbyte Core](./security.md#securing-airbyte-open-source) for configuration examples.

### Use AWS PrivateLink for private connectivity

On **Airbyte Cloud** (Pro and Enterprise Flex), use [AWS PrivateLink](./privatelink.md) to route sync traffic privately over the AWS backbone instead of the public internet.

- PrivateLink removes the need for public IP allowlisting on PrivateLink-enabled endpoints.
- If one side of a connection uses PrivateLink and the other side connects over the public internet, keep IP allowlisting enabled on the public endpoint.
- PrivateLink works only with sources and destinations running in AWS (in any AWS region, using AWS cross-region PrivateLink from Airbyte's `us-east-1` and `eu-west-3` endpoints). Azure and GCP private connectivity aren't generally available yet.

### Require encrypted transport

Enable TLS/SSL on all database and warehouse connectors, and use SSH tunneling when direct TLS connections aren't available. Airbyte Cloud connects to sources and destinations over encrypted channels (TLS, HTTPS, or SSH tunnels).

## Apply least privilege to connector credentials

Limit the blast radius of any single connector credential by scoping access tightly at the source and destination.

- **Use dedicated service accounts**: create a separate database user, IAM role, or API service account for Airbyte rather than reusing personal or administrative accounts.
- **Grant minimum required permissions**: give source credentials read-only access to the specific schemas, tables, or API scopes Airbyte needs. Give destination credentials write access only to the target schema, database, or storage bucket.
- **Avoid sensitive columns as cursors or primary keys**: Airbyte stores incremental sync state, including cursor and primary key values, in the control plane for sync coordination and troubleshooting. Choose non-sensitive columns such as `updated_at` or surrogate IDs instead of personally identifiable information (PII).
- **Prefer OAuth over static keys**: where a connector supports OAuth, prefer it over long-lived passwords or static API keys. OAuth uses short-lived access tokens and lets you revoke individual grants without rotating shared credentials across other systems.

## Choose between Airbyte-managed and self-managed OAuth apps

On **Airbyte Cloud**, supported Airbyte connectors use Airbyte-managed OAuth apps by default. You can also register your own OAuth app at the workspace or organization level using [OAuth override credentials](../using-airbyte/oauth.md). On **Airbyte Core**, and for custom or Marketplace connectors, you always supply your own OAuth app credentials.

Both options behave identically at runtime for token refresh: connectors automatically refresh short-lived access tokens, and connectors that use single-use refresh tokens persist the replacement refresh token when the provider issues one. Airbyte doesn't proactively rotate your OAuth refresh tokens on Airbyte-managed apps.

| Consideration                         | Airbyte-managed OAuth app                                                                                                 | Self-managed OAuth app (override)                                                                         |
| ------------------------------------- | ------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------- |
| **Credential ownership**              | Airbyte stores and injects `client_id` and `client_secret`.                                                               | You own and configure `client_id` and `client_secret` via workspace or organization overrides.            |
| **Client secret rotation**            | Airbyte can rotate the shared app's `client_secret` centrally without your action.                                        | You control when and how to rotate `client_secret` in your provider console and update the override.      |
| **Access and refresh token behavior** | Connector runtime refreshes short-lived access tokens and persists single-use refresh tokens when issued by the provider. | Identical connector runtime behavior.                                                                     |
| **App governance and isolation**      | Shared Airbyte OAuth app; Airbyte manages provider app verification.                                                      | Dedicated app under your organization's governance, scopes, conditional access policies, and audit trail. |
| **Setup and maintenance**             | Fastest setup; no third-party app registration required.                                                                  | Requires creating, verifying, and maintaining an OAuth app in each third-party provider.                  |

### When to use a self-managed OAuth app

Use your own OAuth app when you need to:

- Isolate your connections from a shared multi-tenant OAuth app.
- Enforce organization-specific app policies, IP restrictions, or custom scopes in the third-party provider.
- Audit or revoke OAuth app access centrally from your provider's administrator console.

Deleting a connector in Airbyte doesn't automatically revoke its OAuth grant at the third-party provider (with narrow connector-specific exceptions). If you need to revoke grants, do this directly in the third-party provider's console.

See [OAuth](../using-airbyte/oauth.md) for setup instructions.

## Keep secrets in your own secret manager

Instead of storing connector credentials in Airbyte's default secret persistence, store them in your own cloud secret manager.

### Airbyte Cloud (Pro and Enterprise Flex)

Configure [External Secret Management](./external-secrets.md) to store connector credentials in AWS Secrets Manager, Azure Key Vault, or Google Cloud Secret Manager.

- **Use external secret references for API and Terraform workflows**: pass `secret_coordinate::` values for secret fields so plaintext credentials never transit the Airbyte API. You can then rotate secret values directly in your secret manager without updating connector configurations in Airbyte.
- **Scope secret manager IAM permissions**: restrict Airbyte's IAM role or service principal to Airbyte-managed secrets (using resource tags or prefixes) and monitor access through your cloud provider's audit logs (such as AWS CloudTrail).
- **Plan before migrating**: changing secret storage configuration for an existing workspace can disrupt connectors that saved secrets to the previous store. Configure external secret management before creating production connectors, or plan time to re-enter credentials.
- **Data plane authentication**: on Airbyte Cloud control planes, prefer IAM role authentication if your plan supports it. See [Deploy a data plane](../enterprise-flex/data-plane.md) for current prerequisites.

### Airbyte Core

By default, Airbyte Core stores connector secrets in its internal app database. For production deployments, configure an external secret manager (AWS Secrets Manager, Google Secret Manager, Azure Key Vault, or HashiCorp Vault) as described in [Secret Management](../deploying-airbyte/integrations/secrets.md).

## Harden platform access and governance

Protect who can access Airbyte, configure connections, and invoke the Airbyte API.

- **Enforce SSO**: require SSO with your identity provider (Okta or Microsoft Entra ID via OIDC) on Plus, Pro, and Enterprise Flex plans. See [Single Sign-On (SSO)](../access-management/sso.md).
- **Automate offboarding with SCIM**: on Pro and Enterprise Flex plans, enable [SCIM](../access-management/scim.md) so user deactivation and group changes in your identity provider immediately propagate to Airbyte. Store SCIM bearer tokens in a secret manager and rotate them periodically, because they don't expire automatically.
- **Enforce least-privilege RBAC**: on Pro and Enterprise Flex plans, assign the lowest necessary role at the organization level and grant higher permissions only on specific workspaces. Use `Source editor` and `Destination editor` roles to separate who can configure sources from who can modify destinations, and keep the number of organization administrators small. See [Role-Based Access Control (RBAC)](../access-management/rbac.md).
- **Use service accounts for API access**: Airbyte API access tokens inherit the permissions of the user who owns the app and expire after 15 minutes. Create API apps under a dedicated, minimally scoped service account rather than an individual administrator's account. See [Configuring API access](../using-airbyte/configuring-api-access.md).
- **Review audit logs**: on Pro and Enterprise Flex plans, monitor [Audit logs](../access-management/audit-logs.md) (retained for 365 days) to track changes to workspaces, connections, connectors, users, permissions, and settings.
- **Avoid debug logging in production (Airbyte Core)**: keep server log levels at `INFO` outside active troubleshooting so initial connector configurations aren't written to logs.

## Isolate data processing with Enterprise Flex

When strict data residency, network isolation, or regulatory requirements mean your data can't leave your infrastructure, [Enterprise Flex](../hybrid-deployment.md) is the strongest deployment option.

Enterprise Flex separates the Airbyte-managed control plane from self-managed data planes that run in your own cloud or on-premises Kubernetes cluster:

- **Records stay in your environment**: data planes extract, process, and load all records inside your infrastructure. Sync logs can also remain in your storage.
- **Outbound-only networking**: data planes communicate with the Airbyte control plane over outbound HTTPS requests only, so you don't need inbound firewall ports into your private network.
- **Your own secret storage**: self-managed data planes require an external secret manager (AWS Secrets Manager, Google Secret Manager, Azure Key Vault, or HashiCorp Vault) so connector credentials stay in your vault.
- **Regional workspace isolation**: each workspace maps to a single data plane region, keeping regulated workloads isolated.

### What metadata still reaches the control plane

Even with self-managed data planes, the Airbyte control plane stores connector configuration metadata, table and column names, incremental cursor and primary key values, and job status. Connector Builder also processes test data through the control plane during development. To keep sensitive data out of the control plane, avoid using sensitive columns (such as PII) as cursors or primary keys, and use non-sensitive test data when developing in Connector Builder.

### When to choose Enterprise Flex

Choose Enterprise Flex over Airbyte Cloud when IP allowlisting or AWS PrivateLink isn't enough for your security or compliance requirements:

- **Compliance and data sovereignty**: your regulations or internal policies require data processing to stay inside your own infrastructure or within a specific country or region.
- **Private or on-premises sources**: you need to sync from internal networks or on-premises systems that you can't expose to Airbyte Cloud.
- **Infrastructure ownership**: your security policies require your team to control the compute environment, logs, and secret manager used during syncs.

To get started with Enterprise Flex, see [Hybrid deployment overview](../hybrid-deployment.md) or [contact the Airbyte sales team](https://airbyte.com/company/talk-to-sales).
