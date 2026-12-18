---
sidebar_label: "Nov 2026: The Airbyte MCP is live, plus semantic search and nine certified connectors"
---
# The Airbyte MCP is live, plus semantic search and nine certified connectors

_Published November 2026._

![Airbyte](https://airbyte.com/images/community/newsletter/bodies/external/nov-2026-the-airbyte-mcp-is-live-plus-semantic-search-and-nine-certified-connectors/newsletter-header-november-2026-0797381593.jpg)

Happy November!

We've been busy here at Airbyte HQ. In case you missed it, we recently announced the full release of Airbyte MCP. You can find a recording of the webinar where Ian Alton demos all its best features [here](https://share.descript.com/view/VezQu9VLy36).

We're really excited about this release because it came directly from community feedback. If you didn't get your two cents in from the last survey, we've got you covered. We have another survey for you. **Let us know what you'd like to see next from Airbyte [here](https://forms.gle/jk3j93GKAZr1nbAo7).** (You can take the survey regardless of whether you answered the last one; we just want to keep hearing from you.) Fill it out for a chance to win a $100 gift card.

**Nine connectors moved to the certified tier**, and we shipped major upgrades to both the MySQL and BigQuery sources.

We're also releasing new webinars. Our next webinar is about implementing a hybrid deployment with Airbyte Flex, on November 18.

[Save your seat for the next live webinar →](https://airbyte.com/livestorm-form)

[View the Airbyte MCP webinar →](https://share.descript.com/view/VezQu9VLy36)

[Fill out the survey →](https://forms.gle/jk3j93GKAZr1nbAo7)

Here's what shipped since our last issue:

- The Airbyte MCP Is Live, with Semantic Search
- Run the Airbyte MCP on Airbyte Core from Codex
- Sync Logs and Decision Guides for Enterprise Flex
- Airbyte Core 2.5 Security Release
- Draft Mode for Sources and Destinations
- Key Changes in Release Notes
- Linear, Gong, and YouTube Data Are Certified
- Six More Certified Connectors and a Faster MySQL
- BigQuery Source 1.0 Reads 1 TB an Hour
- App Store Connect, Zoho CRM, and Reddit Ads Updates

[![Platform](https://airbyte.com/images/community/newsletter/bodies/external/nov-2026-the-airbyte-mcp-is-live-plus-semantic-search-and-nine-certified-connectors/01m275v38z9a5jryjjmsgx0ynb-5a070c4948.png)](https://cloud.airbyte.com)

## The Airbyte MCP is live, free on every plan

Point Claude, ChatGPT, Cursor, or VS Code at `https://mcp.airbyte.com/mcp` and your agent can create connections from one prompt, read job logs to troubleshoot a failed sync, and monitor pipeline health. Turn on the context layer for direct reads and semantic search.

[See what the MCP can do →](https://airbyte.com/blog/airbyte-mcp)

[Turn on semantic search →](https://airbyte.com/blog/search-in-airbyte-context-layer)

## Run the Airbyte MCP from Codex against self-managed Airbyte Core

On Airbyte Core, run the MCP locally with `uvx`, point it at your Core API, and keep credentials in an env file. This setup gives you pipeline management and troubleshooting; to get the context layer, you'll need Airbyte Cloud.

[Follow the Codex setup →](https://airbyte.com/blog/connect-codex-to-airbyte-core-with-airbyte-mcp)

## Enterprise Flex can now forward sync logs to the Airbyte UI

Upgrade your data plane to 2.4 and ask your Airbyte rep to turn on log forwarding. Logs can include field names, table names, and partial record data; make sure to run it past your security team first. Still choosing a deployment? Two new guides compare Flex to Airbyte Core and Pro plus PrivateLink.

[Set up Flex sync logs →](https://airbyte.com/blog/sync-logs-for-enterprise-flex)

[Compare Flex and self-hosted Core →](https://airbyte.com/blog/flex-vs-oss)

[Compare Flex and PrivateLink →](https://airbyte.com/blog/pro-privatelink-vs-enterprise-flex)

## Airbyte Core 2.5 patches security vulnerabilities

We strongly recommend upgrading. Version 2.5 replaces the compromised eMudhra root certificate and patches CVEs in nginx and Temporal. Retry defaults also drop from 10 to 5 failed attempts with no data synced, and from 20 to 10 with some data synced.

[Read the upgrade checklist →](https://docs.airbyte.com/release_notes/self-managed/v-2.5)

## Save a half-finished source or destination as a draft

Waiting on a credential or an access request? Select **Save as a draft** and pick it up later. Draft mode is live for every Airbyte Cloud user.

[See how drafts work →](https://airbyte.com/blog/save-in-progress-sources-and-destinations)

## Manual syncs now follow your plan's sync-frequency limit

As of November 6, manual syncs count toward your plan's frequency limit. If you use **Propagate field changes only**, tables deleted at the source drop from the connection on the next sync.

[Skim the release notes →](https://docs.airbyte.com/release_notes/cloud)

[![Connectors](https://airbyte.com/images/community/newsletter/bodies/external/nov-2026-the-airbyte-mcp-is-live-plus-semantic-search-and-nine-certified-connectors/01m275v7ny0884zm31s0kfgf6j-0af6c8e20e.png)](https://docs.airbyte.com/integrations)

## Linear, Gong, and YouTube Data are now certified

Gong and Linear ship with no breaking changes. YouTube Data has one. Existing connections auto-upgrade on October 31, 2026. If you haven't yet, refresh the source schema and read the migration guide.

[See what certification covers →](https://airbyte.com/blog/linear-gong-youtube-data-certified-connectors)

## Six more certified connectors, and MySQL syncs run about 4x faster

MySQL, Gmail, Ashby, Pipedrive, Reddit Ads, and Zoom moved to the certified tier. Two connectors auto-upgrade soon: Zoom on November 23 and Ashby on November 30. Be sure to back up affected tables and refresh schemas when you upgrade.

[See what to do for each connector →](https://airbyte.com/blog/mysql-gmail-ashby-pipedrive-reddit-ads-zoom-certified-connectors)

## Source BigQuery 1.0 reads 1 TB in under an hour

On Airbyte Cloud, the rebuilt source reads through the BigQuery Storage Read API at 480 MB/s, compared with 3.7 MB/s on the standard query path. It includes new native types and an interrupted sync resumes from its last checkpoint. Upgrade by December 1, 2026.

[Check the throughput numbers →](https://airbyte.com/blog/bigquery-source-updates)

## App Store Connect joins the connector catalog, and Zoho CRM and Reddit Ads add real-time reads

Apple keeps Sales and Trends data for 365 days and finance reports for about 11 months, so set it up early to hold onto your history. Zoho CRM offers real-time access across six data center regions. Reddit Ads adds nine read operations.

[See the setup details →](https://airbyte.com/blog/agentic-upgrades-zoho-crm-reddit-ads)

_That's it for November!_

Thanks for reading. Follow along on the social links below to keep up with what's new in Airbyte.

[![Airbyte](https://airbyte.com/images/community/newsletter/bodies/external/nov-2026-the-airbyte-mcp-is-live-plus-semantic-search-and-nine-certified-connectors/01kqtaxn01pxwaf1qhx06apcjw-995766ab9e.png)](https://airbyte.com/)
