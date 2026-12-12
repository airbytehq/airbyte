---
products: enterprise-flex
description: "Airbyte Enterprise Flex is a hybrid deployment: a managed cloud control plane with data planes in your own infrastructure."
---

# Enterprise Flex: hybrid deployment for Airbyte

import Head from '@docusaurus/Head';
import Heading from '@theme/Heading';

export const faqs = [
  {
    question: 'What is a hybrid deployment?',
    answer:
      'Airbyte manages the control plane in Airbyte Cloud, and you run data planes in your own infrastructure. You can also use Airbyte-managed data planes for workspaces that do not need a self-managed data plane.',
  },
  {
    question: 'How does Enterprise Flex differ from other Cloud plans?',
    answer:
      'Enterprise Flex lets you run self-managed data planes in your own infrastructure alongside Airbyte-managed data planes. See Airbyte pricing for a full plan comparison.',
  },
  {
    question: 'Can I run a data plane on EKS, GKE, AKS, or Airbox?',
    answer:
      'For Helm, use EKS on EC2, GKE on GCE (including Autopilot), or AKS. EKS on Fargate is not supported. Airbox deploys a data plane on a single machine with Docker.',
  },
  {
    question: 'What is a data plane?',
    answer:
      'The data plane initiates jobs, syncs data, completes jobs, and reports job status to the control plane. It is where your records are extracted, processed, and loaded.',
  },
  {
    question: 'Does my data leave my network?',
    answer:
      'Airbyte does not route the replication stream through the control plane. The control plane receives configuration and schema metadata, sync checkpoints, job history and statistics, failure details, Connector Builder test data, and sync logs if enabled. Checkpoints can include cursor or primary key values, and failure details can include record values.',
  },
  {
    question: 'Do data planes need inbound ports?',
    answer:
      'No. Data planes send outbound requests to the control plane and do not require inbound requests.',
  },
  {
    question: 'Can I use separate regions?',
    answer:
      'Each workspace uses one region. Set the workspace region in Workspace settings or with the API.',
  },
];

Airbyte Enterprise Flex is a hybrid deployment: a managed cloud control plane with data planes in your own infrastructure. Your records are extracted, processed, and loaded in your data plane. The control plane receives configuration and metadata; see [What data leaves your network](#what-data-leaves-your-network).

## What is Enterprise Flex

Your organization might need to meet regulatory or internal requirements for where you process and store data, or who can access it.

- **Compliance**: Regulations and internal policies can define how you process and manage data.
- **Data sovereignty**: You might need to keep data processing and storage within a specific country or region.
- **Security and operational policies**: Your policies might require data to stay within infrastructure that you control.

With Enterprise Flex, Airbyte manages the control plane, including the user interface, API, Terraform provider, and orchestration. You can run self-managed data planes in your own infrastructure and use Airbyte-managed data planes for workspaces that do not need a self-managed data plane.

## Control plane and data plane

| Responsibility | Control plane | Data plane |
| --- | --- | --- |
| Operation | Airbyte manages it in Airbyte Cloud. | You manage a self-managed data plane in your infrastructure. |
| Work | Provides the user interface, APIs, Terraform provider, and orchestration. | Initiates jobs, syncs data, completes jobs, and reports job status to the control plane. |
| Records | Stores connector configuration and metadata, including table and column names. | Extracts, processes, and loads records. |

![Airbyte Enterprise Flex hybrid deployment architecture showing a control plane exchanging requests, responses, job metadata, and job state with a data plane, which moves data between a source and destination and connects to log storage and a secrets manager](./enterprise-flex/img/enterprise-flex-architecture.png)

## What data leaves your network

During a sync, the source and destination connectors run in your self-managed data plane. Airbyte doesn't route the replication stream through the Airbyte control plane.

The following information reaches the Airbyte control plane:

- **Configuration and schema metadata**: Airbyte stores non-secret connector and connection settings, secret references, and schema metadata such as stream, table, and column names. Workloads also report the results of connector checks, discoveries, and specification requests.
- **Sync state (checkpoints)**: Airbyte stores checkpoints in the control plane so later syncs can resume. Depending on the connector and how the connection syncs data, checkpoints can include cursor or primary key values.
- **Job history, status, and statistics**: Airbyte stores job and attempt history and receives workload status and per-stream statistics, such as record and byte counts.
- **Errors and failure details**: Connector errors and failure summaries can include messages and stack traces. These details can contain values from your records, even if Airbyte-managed sync logging is off.
- **Connector Builder test data**: Test reads in Connector Builder send test records through the control plane. Normal syncs using published connectors run in the workspace's configured data plane.
- **Airbyte-managed sync logs, if enabled**: If you ask Airbyte to enable this option, your data plane can send sync logs to Airbyte-managed storage so you can view them in the Airbyte UI. Otherwise, collect logs in your own environment. Starting with Helm chart version 2.1.0, data plane components write structured JSON logs to standard output by default.

**Connector credentials.** A container in your data plane reads connector secrets directly from your secrets manager during a sync. If Airbyte registers the store configuration in the control plane, the data plane gets that configuration from the control plane. The control plane can also use it to read or write connector credentials for operations such as updating connector configuration. If Airbyte registers your store to use the configuration in your data plane environment, only the data plane uses the store credentials, and the control plane keeps only secret references. See [Use secret references](./enterprise-flex/data-plane.md#use-secret-references) for setup instructions.

## Network and security

Data planes send outbound HTTPS requests to the control plane at `https://cloud.airbyte.com` and authenticate with a data plane client ID and secret. They do not require inbound requests.

Enterprise Flex data planes use an external secrets manager for connector credentials. The data plane gets the store configuration from the control plane if you register it there, or uses the store credentials from its own environment. Enterprise Flex data planes support AWS Secrets Manager, Google Secret Manager, Azure Key Vault, and HashiCorp Vault. Data planes support access key authentication only. See [Secrets manager requirements](/platform/enterprise-flex/data-plane#secrets-manager-requirements).

Data in transit uses TLS or other encrypted channels. For Airbyte's security practices, see [Security](/platform/operating-airbyte/security). For certifications, compliance, and data retention, see the [Airbyte Trust Center](https://trust.airbyte.com/).

## Supported connectors

All connectors that work on Airbyte Cloud work on Enterprise Flex. Connectors you configure in a workspace run on that workspace's data plane. Browse the [connector catalog](/integrations/).

Connector Builder sends test data through the control plane during development and testing. On customer-owned Enterprise Flex data planes, you can't use agent access for sources or destinations, and search isn't available for connections. See [Connector Builder](/platform/connector-development/connector-builder-ui/overview) and [Sources, destinations, and connectors](/platform/move-data/sources-destinations-connectors).

## Sizing

Sizing depends on the type and size of the jobs you run. Your Airbyte Solution Architect works with you to recommend the right resource allocation for your needs.

Use [Scaling Airbyte](/platform/operator-guides/scaling-airbyte) to plan capacity for your data planes. For infrastructure requirements, see the [Helm prerequisites](/platform/enterprise-flex/data-plane#infrastructure-prerequisites) and [Airbox requirements](/platform/enterprise-flex/data-plane-util#infrastructure-requirements).

Self-managed data planes count toward your organization's data workers, the same as Airbyte-managed data planes. See [Manage and monitor data workers](/platform/cloud/managing-airbyte-cloud/manage-data-workers).

## Deployment options

### Helm

Deploy with Helm to EKS on EC2, GKE on GCE (including Autopilot), or AKS. EKS on Fargate isn't supported; Airbyte recommends Helm for production workloads. See [Get started with Enterprise Flex](/platform/enterprise-flex/getting-started) and [Deploy a data plane with Helm](/platform/enterprise-flex/data-plane).

### Airbox

Airbox deploys a data plane on a single machine with Docker and is an option for teams with limited Kubernetes expertise. Airbox doesn't support `values.yaml` customization. See [Deploy a data plane with Airbox](/platform/enterprise-flex/data-plane-util).

### Regions

Each workspace uses one region, which you can set in **Workspace settings** or with the API. Airbyte Cloud control planes run on GCP in the United States. Airbyte-managed data planes are available in the United States on GCP and in the European Union on AWS. See [Set data residency](/platform/cloud/managing-airbyte-cloud/manage-data-residency).

### Upgrades

Airbyte upgrades the control plane and Airbyte-managed data planes for you. You upgrade your self-managed data planes. To learn how long Airbyte supports each data plane version and how to upgrade, see the [support and upgrade policy](/platform/enterprise-flex/support-and-upgrade-policy).

## Enterprise Flex and other plans

Enterprise Flex lets you run self-managed data planes in your own infrastructure alongside Airbyte-managed data planes. See [Airbyte pricing](https://airbyte.com/pricing) for a full plan comparison. To upgrade, [talk to sales](https://airbyte.com/company/talk-to-sales).

## An example hybrid deployment

In this example, Workspace 1 uses Airbyte's managed data plane in `eu-west-3`. Workspaces 2 and 3 use self-managed data planes in `us-west-2` and `ap-southeast-4`.

- Workspace 1 handles data that can use an Airbyte-managed data plane.
- Workspaces 2 and 3 keep records in their self-managed data planes. See [What data leaves your network](#what-data-leaves-your-network) for what reaches the control plane.

![Example hybrid deployment with three workspaces: Workspace 1 uses a managed data plane in eu-west-3, while Workspaces 2 and 3 use customer-owned data planes in us-west-2 and ap-southeast-4. Records stay in the customer-owned data planes, while connector configuration and metadata reach the control plane.](./enterprise-flex/img/flex-enterprise-example.png)

## Limitations

- The control plane stores cursor and primary key values, regardless of the data plane's location. If you can't store a field's data in the United States, don't use it as a cursor or primary key. See [Limitations and considerations](/platform/enterprise-flex/getting-started#limitations-and-considerations).
- Connector Builder processes test data through the control plane during development and testing. Published connector syncs use the workspace's region. See [Connector Builder data residency](/platform/cloud/managing-airbyte-cloud/manage-data-residency#connector-builder-data-residency).
- Each workspace uses one region. See [Set data residency](/platform/cloud/managing-airbyte-cloud/manage-data-residency).
- Data planes support access key authentication only. Changing connector secret storage causes existing connectors to fail. See [Secrets manager requirements](/platform/enterprise-flex/data-plane#secrets-manager-requirements).

## FAQ

{faqs.map((faq, index) => (
  <div key={faq.question}>
    <Heading as="h3" id={`faq-${index + 1}`}>
      {faq.question}
    </Heading>
    <p>{faq.answer}</p>
  </div>
))}

<Head>
  <script type="application/ld+json">
    {JSON.stringify({
      '@context': 'https://schema.org',
      '@type': 'FAQPage',
      mainEntity: faqs.map((faq) => ({
        '@type': 'Question',
        name: faq.question,
        acceptedAnswer: {
          '@type': 'Answer',
          text: faq.answer,
        },
      })),
    })}
  </script>
</Head>
