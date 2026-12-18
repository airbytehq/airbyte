---
sidebar_label: "Sep 2026: Updates to semantic search and connector skills, as well as six new community connectors"
---
# Updates to semantic search and connector skills, as well as six new community connectors

_Published September 2026._

![Airbyte](https://airbyte.com/images/community/newsletter/bodies/external/sep-2026-updates-to-semantic-search-connector-skills-and-six-new-community-connectors/newsletter-hero-banner-september-32c9f3a7d9.jpg)

Welcome to the Airbyte September 2026 newsletter. Here's what you'll find from Airbyte this month.

- Enterprise Connector Access Beta Program
- Semantic Search for Freshdesk, Twilio, Typeform, and incident.io
- Connector Skills: Teaching Agents How Each System Works
- Destination Databricks 4.0
- Six New Community Connectors
- Data Worker Capacity Charts and Audit Logs
- SCIM Provisioning and User Groups
- Why You Need More Than Auth for Agent Tools
- Key Changes in Release Notes

[![Connectors](https://airbyte.com/images/community/newsletter/bodies/external/sep-2026-updates-to-semantic-search-connector-skills-and-six-new-community-connectors/01m275v7ny0884zm31s0kfgf6j-0af6c8e20e.png)](https://app.airbyte.ai/sign-in)

## Want early access to six enterprise connectors?

We are opening access to IBM Db2, SAP HANA, ServiceNow, SharePoint, Workday RaaS, and Workday REST in a beta program, and looking for members of the Airbyte Community who could use them. If you're interested in gaining access to these connectors, all we need is bug reports. If you want to go further, you can also submit pull requests on the connectors. Tell us which connectors you'd use and how you would like to contribute.

[Take the survey →](https://docs.google.com/forms/d/e/1FAIpQLSe33EDz3aH6o0vHf4Hsyog2j_TyxPcWgEb-SD3npJEEEJc2Sw/viewform?usp=header)

## Semantic search now covers Freshdesk, Twilio, Typeform, and incident.io

You can now search these sources by meaning as well as keyword. With these additional sources, Airbyte now offers agentic semantic search for ten connectors. A Gmail connector also shipped in this release, with OAuth sign-in and programmatic access to threads, labels, messages, and profile data.

[Read the blog →](https://airbyte.com/blog/airbyte-agents-updates)

## Connector Skills now teach your agents

Connector skill docs are generated from each connector definition and its live sync state, so agents discover them the same way they discover data. Airbyte-authored skills go further into domain work like Shopify commerce analytics, support ticket triage, and advanced SOQL. Progressive disclosure ensures agents read the outline first, then pulls only the sections it needs, helping to lower the token count.

[See how skills work →](https://airbyte.com/blog/connector-skills-airbyte-agents)

## Destination Databricks 4.0 runs up to 4.5x faster

Direct Loading writes typed data straight to final tables and skips raw tables, staging moves from CSV plus gzip to Avro plus Snappy, and the connector is rebuilt on the Bulk CDK for better parallelism. One thing to plan for: if anything downstream reads the `_airbyte_raw_*` tables, migrate those queries and dbt models to the final tables before you upgrade. The deadline is October 1, 2026.

[Check out the benchmarks →](https://airbyte.com/blog/databricks-direct-loading-speed-mode)

## Six new community-built connectors joined the catalog

Ramp, Claude, Dust, Reddit Ads, Mntn, and Commission Junction all landed as sources, contributed by the community. These new connectors cover corporate card spend, Claude Platform usage and seat engagement, connected TV and Reddit ad performance, and affiliate commissions.

[See the six connectors →](https://airbyte.com/blog/six-new-airbyte-connectors)

[![Platform](https://airbyte.com/images/community/newsletter/bodies/external/sep-2026-updates-to-semantic-search-connector-skills-and-six-new-community-connectors/01m275v38z9a5jryjjmsgx0ynb-5a070c4948.png)](https://cloud.airbyte.com)

## Capacity charts rebuilt, and audit logs for organization admins

Redesigned data worker capacity charts show real consumption instead of approximations, hold up to a year of history, and let you compare one period against another. Audit logs give organization admins an immutable record of who did what. Both are live now for Pro and Enterprise Flex.

[Find out what shipped →](https://airbyte.com/blog/data-worker-capacity-charts-and-audit-logs)

## SCIM provisioning and user groups are live

Connect Airbyte to Okta or Microsoft Entra ID to automatically add new users based on group settings and deactivate them when they leave. Both features are available on Pro and Enterprise Flex, and they comply with SOC 2 requirements.

[Read the details →](https://airbyte.com/blog/scim-provisioning-and-user-groups)

[![News & Updates](https://airbyte.com/images/community/newsletter/bodies/external/sep-2026-updates-to-semantic-search-connector-skills-and-six-new-community-connectors/01m28tmmp364ha1505d46n6g9k-b6f5a40dd5.png)](https://docs.airbyte.com/release_notes)

## Auth gets your agent in the door. It does not get it to an answer

Credentials solve access. They do not solve memory, discovery, or cross-document relationships. Pre-indexing that data first closes the gap: benchmarks show up to 80% fewer tokens, 40% fewer tool calls, and up to 90% lower cost on multi-source queries.

[Read the argument →](https://airbyte.com/blog/auth-is-the-first-step)

## Release notes callouts

Klaviyo email templates are now searchable by meaning, templates and body content included, so you can find the campaign from two months ago you only half remember. And very long PDFs no longer fail to index; they are processed in smaller sections, saving memory.

[Skim the release notes →](https://docs.airbyte.com/release_notes/agents)

_That's it for September!_

Thanks for reading. Follow along on the social links below to keep up with what's new in Airbyte.

[![Airbyte](https://airbyte.com/images/community/newsletter/bodies/external/sep-2026-updates-to-semantic-search-connector-skills-and-six-new-community-connectors/01kqtaxn01pxwaf1qhx06apcjw-995766ab9e.png)](https://airbyte.com/)
