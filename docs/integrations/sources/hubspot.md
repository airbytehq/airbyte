# HubSpot

<HideInUI>

This page contains the setup guide and reference information for the [HubSpot](https://www.hubspot.com/) source connector.

</HideInUI>

## Prerequisites

- HubSpot Account

<!-- env:oss -->

- **For Airbyte Open Source**: a Private App access token, a Service Key, or OAuth credentials (client ID, client secret, and refresh token)
<!-- /env:oss -->

## Setup guide

### Step 1: Set up HubSpot

<!-- env:cloud -->

**For Airbyte Cloud:**

**- OAuth** (Recommended). We highly recommend you use OAuth rather than Private App authentication, as it significantly simplifies the setup process.

**- Private App:** If you are using a Private App, you will need to use your Access Token to set up the connector. Please refer to the [official HubSpot documentation](https://developers.hubspot.com/docs/apps/legacy-apps/private-apps/overview) to learn how to obtain the access token. If your HubSpot account can no longer create Private Apps, create a [Service Key](#service-keys) instead and enter it in the same **Access token** field.

<!-- /env:cloud -->

<!-- env:oss -->

**For Airbyte Open Source:**

**- Private App setup** (Recommended): If you are authenticating via a Private App, you will need to use your Access Token to set up the connector. Please refer to the [official HubSpot documentation](https://developers.hubspot.com/docs/apps/legacy-apps/private-apps/overview) to learn how to obtain the access token. If your HubSpot account can no longer create Private Apps, create a [Service Key](#service-keys) instead and enter it in the same **Access token** field.

**- OAuth setup:** If you are using OAuth to authenticate on Airbyte Open Source, please refer to [HubSpot's detailed walkthrough](https://developers.hubspot.com/docs/api/working-with-oauth). To set up the connector, you will need to acquire your:

- Client ID
- Client Secret
- Refresh Token
<!-- /env:oss -->

For more details, refer to [HubSpot's authentication documentation](https://developers.hubspot.com/docs/apps/developer-platform/build-apps/authentication/overview).

#### Service keys

HubSpot is [retiring the creation of legacy Private Apps](https://developers.hubspot.com/changelog/legacy-private-app-creation-sunset): accounts created on or after September 28, 2026 can't create new Private Apps from that date, and all other accounts lose the ability on October 26, 2026. Existing Private Apps and their access tokens keep working.

For accounts that can't create a Private App, use a HubSpot [Service Key](https://developers.hubspot.com/docs/apps/developer-platform/build-apps/authentication/account-service-keys) (public beta). A Service Key is a static bearer token with the same `pat-` format and the same per-object scopes as a Private App access token, so the connector accepts it without any special configuration:

To create or manage a Service Key, you must be a HubSpot Super Admin or have the **Developer tools access** permission.

1. In HubSpot, go to **Development**, then **Keys** > **Service keys**, and click **Create service key**.
2. Add the scopes for the streams you want to sync (see [Step 2](#step-2-configure-the-scopes-for-your-streams-private-app-only)). HubSpot has deprecated the legacy `tickets` and `e-commerce` scopes, so the Service Key scope picker might not offer them; Step 2 lists their granular replacements.
3. Create the key, click **Show**, and copy it.
4. In Airbyte, choose the **Private App** authentication method and paste the Service Key into the **Access token** field.

If you rotate the Service Key in HubSpot, update the **Access token** in Airbyte before the old key expires. HubSpot can rotate Service Keys automatically, but Airbyte doesn't retrieve the replacement key for you.

A Service Key can only carry scopes that your HubSpot account and user already have. If HubSpot returns `403` for a stream, first confirm that the key has the scope listed in Step 2. If the scope is present, your account's subscription tier most likely doesn't include that object (for example, the `leads` stream needs the Leads object, which requires Sales Hub Professional or Enterprise).

### Step 2: Configure the scopes for your streams (Private App and Service Key only) {#step-2-configure-the-scopes-for-your-streams-private-app-only}

These instructions are only relevant if you are using a **Private App** or a **Service Key** for authentication. You can ignore this if you are authenticating via OAuth.

To set up a Private App or Service Key, you must manually configure scopes to ensure Airbyte can sync all available data. Each scope relates to a specific stream or streams. Refer to [HubSpot's documentation on scopes](https://developers.hubspot.com/docs/apps/developer-platform/build-apps/authentication/scopes) for instructions.

The legacy `tickets` and `e-commerce` scopes are deprecated and might not be available when you create a Service Key. Where the table lists `tickets`, grant `crm.objects.tickets.read` (and `crm.schemas.tickets.read` for ticket properties and pipelines). Where it lists `e-commerce`, grant `crm.objects.products.read`, `crm.objects.line_items.read`, and `crm.schemas.line_items.read`.

<details>
  <summary>Expand to review scopes</summary>


| Stream                      | Required Scope                                                                                               |
| :-------------------------- | :----------------------------------------------------------------------------------------------------------- |
| `campaigns`                 | `content`                                                                                                    |
| `companies`                 | `crm.objects.companies.read`, `crm.schemas.companies.read`                                                   |
| `contact_lists`             | `crm.lists.read`                                                                                             |
| `contacts`                  | `crm.objects.contacts.read`                                                                                  |
| `association_streams`       | Read scopes for the selected source and target objects                                                       |
| Custom CRM Objects          | `crm.objects.custom.read`                                                                                    |
| `custom_object_association_streams` | `crm.objects.custom.read` and the read scope for any selected standard object                         |
| `deal_pipelines`            | `crm.objects.contacts.read`                                                                                  |
| `deals`                     | `crm.objects.deals.read`, `crm.schemas.deals.read`                                                           |
| `deals_archived`            | `crm.objects.deals.read`, `crm.schemas.deals.read`                                                           |
| `email_events`              | `content`                                                                                                    |
| `email_subscriptions`       | `content`                                                                                                    |
| `engagements`               | `crm.objects.companies.read`, `crm.objects.contacts.read`, `crm.objects.deals.read`, `tickets`, `e-commerce` |
| `engagements_emails`        | `sales-email-read`                                                                                           |
| `engagements_task_pipelines` | `crm.objects.contacts.read`                                                                                 |
| `forms`                     | `forms`                                                                                                      |
| `form_submissions`          | `forms`                                                                                                      |
| `goals`                     | `crm.objects.goals.read`                                                                                     |
| `leads`                     | `crm.objects.leads.read`, `crm.schemas.leads.read`                                                   |
| `list_memberships`          | `crm.lists.read`                                                                                             |
| `line_items`                | `e-commerce`, `crm.objects.line_items.read`                                                                  |
| `listings`                  | `crm.objects.listings.read`                                                                                  |
| `owners`                    | `crm.objects.owners.read`                                                                                    |
| `products`                  | `e-commerce`                                                                                                 |
| `contacts_property_history` | `crm.objects.contacts.read`                                                                                  |
| `companies_property_history` | `crm.objects.companies.read`                                                                                |
| `deals_property_history`    | `crm.objects.deals.read`                                                                                     |
| `subscription_changes`      | `content`                                                                                                    |
| `tickets`                   | `tickets`                                                                                                    |
| `users`                     | `crm.objects.users.read`, `settings.users.read`                                                              |
| `account_details`           | `oauth`                                                                                                      |
| `deal_splits`               | `crm.objects.deals.read`                                                                                     |
| `properties`                | No additional scopes required                                                                                |
| `workflows`                 | `automation`                                                                                                 |
| `flows`                     | `automation`. Flows that reference sensitive data properties also need the matching sensitive data read scope. See [Flows vs. workflows](#flows-vs-workflows). |
| `contacts_web_analytics`    | `business-intelligence`, `crm.objects.contacts.read`                                                         |
| `companies_web_analytics`   | `business-intelligence`, `crm.objects.companies.read`                                                        |
| `deals_web_analytics`       | `business-intelligence`, `crm.objects.deals.read`                                                            |
| `tickets_web_analytics`     | `business-intelligence`, `tickets`                                                                           |
| `engagements_calls_web_analytics` | `business-intelligence`, `crm.objects.contacts.read`                                                   |
| `engagements_emails_web_analytics` | `business-intelligence`, `crm.objects.contacts.read`, `sales-email-read`                              |
| `engagements_meetings_web_analytics` | `business-intelligence`, `crm.objects.contacts.read`                                                |
| `engagements_notes_web_analytics` | `business-intelligence`, `crm.objects.contacts.read`                                                  |
| `engagements_tasks_web_analytics` | `business-intelligence`, `crm.objects.contacts.read`                                                  |
| `goals_web_analytics`       | `business-intelligence`, `crm.objects.goals.read`                                                            |
| `line_items_web_analytics`  | `business-intelligence`, `e-commerce`, `crm.objects.line_items.read`                                         |
| `products_web_analytics`    | `business-intelligence`, `e-commerce`                                                                        |

</details>

### Step 3: Set up the HubSpot connector in Airbyte

<!-- env:cloud -->

#### For Airbyte Cloud:

1. [Log into your Airbyte Cloud](https://cloud.airbyte.com/workspaces) account.
2. Click Sources and then click + New source.
3. On the Set up the source page, select HubSpot from the Source type dropdown.
4. Enter a name for the HubSpot connector.
5. From the **Authentication** dropdown, select your chosen authentication method:
   - (Recommended) To authenticate using OAuth, select **OAuth** and click **Authenticate your HubSpot account** to sign in with HubSpot and authorize your account.

     :::note HubSpot Authentication issues
     You may encounter an error during the authentication process in the popup window with the message `An invalid scope name was provided`. To resolve this, close the window and retry authentication.
     :::
   - (Not Recommended) To authenticate using a Private App, select **Private App** and enter the Access Token for your HubSpot account. A [Service Key](#service-keys) goes in the same field.

<!-- markdownlint-disable MD029 -->

<FieldAnchor field="start_date">

6. (Optional) For **Start date**, use the provided datepicker or enter a UTC timestamp, such as `2026-01-01T00:00:00Z`. For incremental streams, this sets the earliest cursor timestamp to sync. For `contacts` and `deals`, the cursor tracks last-modified time, so records created before this date can still be synced if they were modified afterward. If this is not set, `2006-06-01T00:00:00Z` is used as the start date.

</FieldAnchor>

7. (Optional) Set the **CRM Search Lookback Window** in minutes to re-fetch data for CRM Search streams (e.g. contacts, companies, deals, tickets) for a specified number of minutes before the state from the previous sync. This helps capture missing records in CRM Search streams. For `contacts`, `deals`, and custom objects, set it to at least the duration of the first incremental sync. See [Missing records](#limitations--troubleshooting) in Troubleshooting.
8. (Optional) Set the **CRM Search Window Size** in days (1 to 30, default 30). CRM Search streams read records in date windows of this size and save progress only after a whole window has been read. If a large share of your records was modified within a few weeks, lower this value (for example to `7` or `1`) so that a failed sync keeps more of its progress. Custom object and association streams don't use this setting. See [Syncs that never save progress](#limitations--troubleshooting).
9. (Optional) Set the **Property History Lookback Window** in minutes to re-fetch data for property history streams (`deals_property_history`, `contacts_property_history`, `companies_property_history`). This helps capture records that may be missed due to cursor drift caused by HubSpot calculated properties. A value of `43200` (30 days) is a reasonable starting point.
10. (Optional) To sync history for only some properties, list their internal names in **Deals Property History Properties**, **Contacts Property History Properties**, or **Companies Property History Properties**. See [Notes on the `property_history` streams](#notes-on-the-property_history-streams).
11. (Optional) Enable **Treat dynamic number and boolean properties as strings** if your destination rejects records because HubSpot returns values that don't match the declared `number` or `boolean` type. See [Destination type conversion errors](#limitations--troubleshooting) in Troubleshooting for details.
12. (Optional) Enable **Prefix custom objects that share a name with a built-in stream** if connection setup fails with a duplicate stream name error. See [Custom objects that share a name with a built-in stream](#custom-objects-that-share-a-name-with-a-built-in-stream).
13. (Optional) Set the **Number of concurrent threads** between 1 and 40. The default is 10. See [Sync concurrency](#sync-concurrency).
14. Click **Set up source** and wait for the tests to complete.

<!-- markdownlint-enable MD029 -->
<!-- /env:cloud -->

<!-- env:oss -->

#### For Airbyte Open Source:

1. Navigate to the Airbyte Open Source dashboard.
2. From the Airbyte UI, click **Sources**, then click on **+ New Source** and select **HubSpot** from the list of available sources.
3. Enter a **Source name** of your choosing.
4. From the **Authentication** dropdown, select your chosen authentication method:
   - (Recommended) To authenticate using a Private App, select **Private App** and enter the Access Token for your HubSpot account. A [Service Key](#service-keys) goes in the same field.
   - (Not Recommended:) To authenticate using OAuth, select **OAuth** and enter your Client ID, Client Secret, and Refresh Token.
5. (Optional) For **Start date**, use the provided datepicker or enter a UTC timestamp, such as `2026-01-01T00:00:00Z`. For incremental streams, this sets the earliest cursor timestamp to sync. For `contacts` and `deals`, the cursor tracks last-modified time, so records created before this date can still be synced if they were modified afterward. If this is not set, `2006-06-01T00:00:00Z` is used as the start date.
6. (Optional) Set the **CRM Search Lookback Window** in minutes to re-fetch data for CRM Search streams (e.g. contacts, companies, deals, tickets) for a specified number of minutes before the state from the previous sync. This helps capture missing records in CRM Search streams. For `contacts`, `deals`, and custom objects, set it to at least the duration of the first incremental sync. See [Missing records](#limitations--troubleshooting) in Troubleshooting.
7. (Optional) Set the **CRM Search Window Size** in days (1 to 30, default 30). CRM Search streams read records in date windows of this size and save progress only after a whole window has been read. If a large share of your records was modified within a few weeks, lower this value (for example to `7` or `1`) so that a failed sync keeps more of its progress. Custom object and association streams don't use this setting. See [Syncs that never save progress](#limitations--troubleshooting).
8. (Optional) Set the **Property History Lookback Window** in minutes to re-fetch data for property history streams (`deals_property_history`, `contacts_property_history`, `companies_property_history`). This helps capture records that may be missed due to cursor drift caused by HubSpot calculated properties. A value of `43200` (30 days) is a reasonable starting point.
9. (Optional) To sync history for only some properties, list their internal names in **Deals Property History Properties**, **Contacts Property History Properties**, or **Companies Property History Properties**. See [Notes on the `property_history` streams](#notes-on-the-property_history-streams).
10. (Optional) Enable **Treat dynamic number and boolean properties as strings** if your destination rejects records because HubSpot returns values that don't match the declared `number` or `boolean` type. See [Destination type conversion errors](#limitations--troubleshooting) in Troubleshooting for details.
11. (Optional) Enable **Prefix custom objects that share a name with a built-in stream** if connection setup fails with a duplicate stream name error. See [Custom objects that share a name with a built-in stream](#custom-objects-that-share-a-name-with-a-built-in-stream).
12. (Optional) Set the **Number of concurrent threads** between 1 and 40. The default is 10. See [Sync concurrency](#sync-concurrency).
13. Click **Set up source** and wait for the tests to complete.

<!-- /env:oss -->

<FieldAnchor field="num_worker">

### Sync concurrency

**Number of concurrent threads** sets how many streams and partitions the connector reads at the same time. It accepts a value from 1 to 40, and defaults to 10.

The connector paces its own requests to stay inside HubSpot's limits: 5 requests per second for CRM search endpoints, and 10 per second for everything else. More threads don't raise those ceilings, so they help most on streams whose runtime is dominated by HubSpot's response times rather than by the request budget. That includes streams that make extra requests behind each page or record, such as `deals` and the other CRM search streams, which fetch associations for every page, and `campaigns` and `flows`, which fetch details for every record.

Lower the value if other integrations share the same HubSpot account and you see repeated 429 responses in your sync logs. Fewer threads spread the same requests over a longer time, but they don't change how many requests a sync makes, so lowering this value won't help if you're exhausting your account's [daily request limit](#rate-limiting). Enable fewer streams or shorten the backfill window instead.

Versions before 6.8.1 ignored this field and always used 10 threads, so upgrade before you tune it.

</FieldAnchor>

<FieldAnchor field="enable_experimental_streams">

### Experimental streams

Enable the **Enable experimental streams** toggle to add the `flows` stream and 12 Web Analytics streams to the catalog.

The `flows` stream syncs full workflow definitions from HubSpot's [Automation v4 workflows API](https://developers.hubspot.com/docs/reference/api/automation/create-manage-workflows). See [Flows vs. workflows](#flows-vs-workflows).

The rest of this section covers the Web Analytics streams. Each Web Analytics stream reads HubSpot's [event occurrences endpoint](https://developers.hubspot.com/docs/api-reference/latest/events/retrieve-events/get-events) (`GET /events/event-occurrences/2026-03`) and emits the page views (`e_visited_page`) and form submissions (`e_submitted_form`) that HubSpot attributes to records of one CRM object type.

| Stream                               | Records read for each                | HubSpot `objectType` |
| :----------------------------------- | :----------------------------------- | :------------------- |
| `contacts_web_analytics`             | record in `contacts`                 | `contact`            |
| `companies_web_analytics`            | record in `companies`                | `company`            |
| `deals_web_analytics`                | record in `deals`                    | `deal`               |
| `tickets_web_analytics`              | record in `tickets`                  | `ticket`             |
| `engagements_calls_web_analytics`    | record in `engagements_calls`        | `calls`              |
| `engagements_emails_web_analytics`   | record in `engagements_emails`       | `emails`             |
| `engagements_meetings_web_analytics` | record in `engagements_meetings`     | `meetings`           |
| `engagements_notes_web_analytics`    | record in `engagements_notes`        | `notes`              |
| `engagements_tasks_web_analytics`    | record in `engagements_tasks`        | `tasks`              |
| `goals_web_analytics`                | record in `goals`                    | `goal_targets`       |
| `line_items_web_analytics`           | record in `line_items`               | `line_item`          |
| `products_web_analytics`             | record in `products`                 | `product`            |

#### Access requirements

Check the [Events API's supported products](https://developers.hubspot.com/docs/api/events/web-analytics) for the HubSpot subscription needed to read event occurrences. Seeing an event type in HubSpot's API responses doesn't prove your account can read its occurrences: HubSpot returns event types even when your subscription doesn't include the associated feature.

These streams need the `business-intelligence` scope in addition to the parent object's read scope, which the connector uses to list the parent records. See the scopes table in [Step 2](#step-2-configure-the-scopes-for-your-streams-private-app-only) for the exact scope per stream.

If you authenticate with OAuth, `business-intelligence` and `crm.objects.line_items.read` were added to the scopes Airbyte requests in version 6.8.0. Sources authorized before that version may not have them. If these streams return 403 errors, open the HubSpot source's settings and re-authenticate, then refresh the source schema.

The OAuth app must also be registered for these scopes. For Airbyte Cloud's managed OAuth, Airbyte must enable them on the shared HubSpot app; re-authenticating cannot grant scopes that the app isn't registered for. If the required scopes aren't available through managed OAuth, use a Private App or Service Key with the required scopes, or use your own OAuth app on Airbyte Open Source.

#### Sync behavior

These streams sync incrementally on the `occurredAt` timestamp, and Airbyte keeps a separate cursor for each parent record and event type. Because HubSpot returns events for one object at a time, the initial backfill issues at least one request per parent record, per event type, per 30-day window between your **Start date** and now. On a portal with tens of thousands of contacts, that first sync adds up quickly against your account's [daily API limit](#rate-limiting). Later syncs resume from each parent-record/event-type partition's saved cursor, so they only request the windows after that partition's last event.

To keep the volume manageable:

- Enable only the Web Analytics streams you plan to use. All 12 appear in the catalog once the toggle is on, and each one fans out over its own parent object.
- Set **Start date** to the earliest date you actually need events for. If you leave it empty, the connector backfills from `2006-06-01T00:00:00Z`. Keep in mind that **Start date** also limits which parent records the connector finds: it lists parents from the parent object stream, which filters on the parent's own last-modified date, so a recent **Start date** omits events for older records that haven't been modified since then.

These streams don't reuse state from connector versions 5.7.0 and earlier, so the first sync after you enable them backfills from **Start date** even if the same stream synced before version 5.8.0 removed it.

#### Record shape

Each record contains the event's `id`, `objectId`, `objectType`, `eventType`, and `occurredAt`, plus the event's `hs_` properties flattened to the top level as `properties_hs_page_url`, `properties_hs_referrer`, `properties_hs_utm_source`, and so on. Unlike other HubSpot streams, which keep both the nested `properties` object and its flattened copies, these streams emit only the flattened fields.

</FieldAnchor>

<FieldAnchor field="association_streams">

### Association streams

Use **Association Between Objects Streams** to sync relationships between two standard HubSpot CRM objects. Add one item for each relationship you want to sync. Each item creates one stream that reads IDs from the source object, calls HubSpot's [associations batch read API](https://developers.hubspot.com/docs/api-reference/latest/crm/associations/associate-records/batch/get-associations), and emits one record for each association.

Configure these fields for each association stream:

- **From Object**: The source object type, such as `tickets`, `deals`, or `contacts`.
- **To Object**: The target object type, such as `companies` or `contacts`.
- **Stream Name**: Optional. If you leave this empty, Airbyte names the stream `associations_<from_object>_<to_object>`. A stream name can't contain `{{`, `{%` or `{#`. A name that contains `{` or `\`, such as `Budget {FY26}`, also can't be wrapped in quotes, start or end with a space, span more than one line or contain ` #`.

For example, set **From Object** to `tickets` and **To Object** to `companies` to create the `associations_tickets_companies` stream. After you add or edit association stream settings, refresh the source schema so the generated streams appear in the catalog.

Association stream records include:

- `from_id`: The ID of the source object record.
- `to_id`: The ID of the target object record.
- `association_type_id`: HubSpot's numeric association type identifier.
- `category`: The association category, such as `HUBSPOT_DEFINED` or `USER_DEFINED`.
- `label`: The association label. This is `null` for unlabeled associations.

Association streams sync in Full Refresh mode: the stream itself tracks no incremental cursor. Each sync reads every parent record modified since the configured start date and fetches its associations.

If you authenticate with a Private App or Service Key, grant read scopes for both selected objects. For example, a tickets-to-companies association stream needs the `tickets` (or, for a Service Key, `crm.objects.tickets.read`) and `crm.objects.companies.read` scopes.

</FieldAnchor>

<FieldAnchor field="custom_object_association_streams">

### Custom object association streams

Use **Custom Object Association Streams** to sync relationships where at least one side is a custom HubSpot object. Add one item for each relationship you want to sync.

Configure these fields for each custom object association stream:

- **From Object**: The source object name or identifier.
- **To Object**: The target object name or identifier.
- **Stream Name**: Optional. If you leave this empty, Airbyte names the stream `associations_<from_object>_<to_object>`. A stream name can't contain `{{`, `{%` or `{#`. A name that contains `{` or `\`, such as `Budget {FY26}`, also can't be wrapped in quotes, start or end with a space, span more than one line or contain ` #`.

After you add or edit custom object association stream settings, refresh the source schema so the generated streams appear in the catalog.

For custom objects, use either:

- The custom object's `fullyQualifiedName`, such as `p_my_custom_object`.
- The custom object's `objectTypeId`, such as `2-12345`.

Don't use the custom object's display name or the bare name without the `p_` prefix. HubSpot can't resolve those, and the sync fails with a configuration error that names the `from_object` or `to_object` field. To find both identifiers, call HubSpot's [`GET /crm/v3/schemas`](https://developers.hubspot.com/docs/api-reference/crm-schemas-v3/core/get-crm-v3-schemas) endpoint, which returns `objectTypeId` and `fullyQualifiedName` for every custom object in your account.

You can use standard object names, such as `contacts`, `companies`, or `deals`, for the standard-object side of the relationship.

Enter each object name or identifier as it is, without quotes. Object names and identifiers can't contain `{`, `\` or `#`.

Custom object association streams emit the same fields as standard association streams: `from_id`, `to_id`, `association_type_id`, `category`, and `label`. Like standard association streams, they sync in Full Refresh mode.

If you authenticate with a Private App or Service Key, grant `crm.objects.custom.read` and the read scope for any standard object in the relationship.

</FieldAnchor>

<HideInUI>

## Supported sync modes

The HubSpot source connector supports the following [sync modes](https://docs.airbyte.com/platform/using-airbyte/core-concepts#sync-mode):

- Full Refresh
- Incremental

:::note
There are two types of incremental sync:

1. Incremental (standard server-side, where API returns only the data updated or generated since the last sync)
2. Client-Side Incremental (API returns all available data and connector filters out only new records)
   :::

## Supported Streams

The HubSpot source connector supports the following streams:

- [Campaigns](https://developers.hubspot.com/docs/api/marketing/campaigns) \(Client-Side Incremental\)
- [Companies](https://developers.hubspot.com/docs/api/crm/companies) \(Incremental\)
- [Contact Lists](https://developers.hubspot.com/docs/reference/api/crm/lists#post-%2Fcrm%2Fv3%2Flists%2Fsearch) \(Incremental\)
- [Contacts](https://developers.hubspot.com/docs/api/crm/contacts) \(Incremental\)
- [Deal Pipelines](https://developers.hubspot.com/docs/api/crm/pipelines) \(Client-Side Incremental\)
- [Deal Splits](https://developers.hubspot.com/docs/api/crm/deals) \(Incremental\)
- [Deals](https://developers.hubspot.com/docs/api/crm/deals) \(including Contact associations\) \(Incremental\)
  - Records that have been deleted (archived) and stored in HubSpot's recycle bin will only be kept for 90 days, see [response from HubSpot Team](https://community.hubspot.com/t5/APIs-Integrations/Archived-deals-deleted-or-different/m-p/714157)
- [Deals Archived](https://developers.hubspot.com/docs/api/crm/deals) \(including Contact associations\) \(Incremental\)
- [Email Events](https://developers.hubspot.com/docs/api/marketing/email-events) \(Incremental\)
- [Email Subscriptions](https://developers.hubspot.com/docs/api/marketing/subscriptions)
- [Engagements](https://developers.hubspot.com/docs/api/crm/engagements) \(Incremental\)
- [Engagements Calls](https://developers.hubspot.com/docs/api/crm/calls) \(Incremental\)
- [Engagements Emails](https://developers.hubspot.com/docs/api/crm/email) \(Incremental\)
- [Engagements Meetings](https://developers.hubspot.com/docs/api/crm/meetings) \(Incremental\)
- [Engagements Notes](https://developers.hubspot.com/docs/api/crm/notes) \(Incremental\)
- [Engagements Tasks](https://developers.hubspot.com/docs/api/crm/tasks) \(Incremental\)
- [Engagements Task Pipelines](https://developers.hubspot.com/docs/api/crm/pipelines) \(Client-Side Incremental\)
- [Forms](https://developers.hubspot.com/docs/api/marketing/forms) \(Client-Side Incremental\)
- [Form Submissions](https://developers.hubspot.com/docs/api/marketing/forms) \(Client-Side Incremental\)
- [Goals](https://developers.hubspot.com/docs/api/crm/goals) \(Incremental\)
- [Leads](https://developers.hubspot.com/docs/api/crm/leads) \(Incremental\)
- [List Memberships](https://developers.hubspot.com/docs/reference/api/crm/lists#retrieve-records-with-list-memberships) \(Full Refresh\)
- [Line Items](https://developers.hubspot.com/docs/api/crm/line-items) \(Incremental\)
- [Listings](https://developers.hubspot.com/docs/api-reference/latest/crm/objects/listings/guide) \(Incremental\)
- [Marketing Emails](https://developers.hubspot.com/docs/api-reference/marketing-marketing-emails-v3-v3/marketing-emails/get-marketing-v3-emails-) \(Incremental\)
- [Owners](https://developers.hubspot.com/docs/api/crm/owners) \(Client-Side Incremental\)
- [Owners Archived](https://developers.hubspot.com/docs/api/crm/owners) \(Client-Side Incremental)
- [Users](https://developers.hubspot.com/docs/api-reference/settings-user-provisioning-v3/users/get-settings-v3-users-) \(Full-Refresh\)
- [Products](https://developers.hubspot.com/docs/api/crm/products) \(Incremental\)
- [Properties](https://developers.hubspot.com/docs/api/crm/properties) \(Full Refresh\)
- [Contacts Property History](https://developers.hubspot.com/docs/api/crm/contacts) \(Client-Side Incremental\)
- [Companies Property History](https://developers.hubspot.com/docs/api/crm/companies) \(Client-Side Incremental\)
- [Deals Property History](https://developers.hubspot.com/docs/api/crm/deals) \(Client-Side Incremental\)
- [Subscription Changes](https://developers.hubspot.com/docs/api/marketing/subscriptions) \(Incremental\)
- [Tickets](https://developers.hubspot.com/docs/api/crm/tickets) \(Incremental\)
- [Ticket Pipelines](https://developers.hubspot.com/docs/api/crm/pipelines) \(Client-Side Incremental\)
- [Workflows](https://developers.hubspot.com/docs/api/automation/workflows) \(Client-Side Incremental\)
- [Flows](https://developers.hubspot.com/docs/reference/api/automation/create-manage-workflows) \(Client-Side Incremental, experimental\)
- [Web Analytics](https://developers.hubspot.com/docs/api-reference/latest/events/retrieve-events/get-events) for contacts, companies, deals, tickets, goals, line items, products, and each engagement type, such as `contacts_web_analytics` \(Incremental\). These streams only appear when you enable [experimental streams](#experimental-streams).
- [Account Details](https://developers.hubspot.com/docs/api-reference/account-account-info-v3/details/get-account-info-v3-details) \(Full Refresh\)
- [Association streams](https://developers.hubspot.com/docs/api-reference/latest/crm/associations/associate-records/batch/get-associations) for standard objects, such as `associations_tickets_companies` \(Full Refresh\)
- [Custom object association streams](https://developers.hubspot.com/docs/api-reference/latest/crm/associations/associate-records/batch/get-associations) for custom-to-standard or custom-to-custom associations \(Full Refresh\)

### Entity-Relationship Diagram (ERD)

<EntityRelationshipDiagram></EntityRelationshipDiagram>

### Notes on the `contacts` and `deals` streams

Starting with version 6.14.1 for `contacts` and 6.14.2 for `deals`, Full Refresh syncs and incremental syncs without saved state read from HubSpot's CRM list endpoints. This avoids omitting records that are modified after the connector generates its CRM Search date ranges. Subsequent incremental syncs with saved state use CRM Search, filtering on `lastmodifieddate` for contacts and `hs_lastmodifieddate` for deals. The `contacts_web_analytics` and `deals_web_analytics` streams continue to use CRM Search to find parent records.

If an earlier connector version omitted records, upgrade to 6.14.2 or later and [refresh the data](/platform/operator-guides/refreshes) for the affected `contacts` or `deals` stream to recover records that might fall before its saved cursor. Before the sync, set **CRM Search Lookback Window** to at least the duration of the initial sync, in minutes, to capture edits made while that sync runs. See [Missing records](#limitations--troubleshooting) for details.

### Flows vs. workflows

The connector exposes HubSpot automations through two independent streams. Neither replaces the other, and both can be synced at the same time.

| | `workflows` | `flows` |
| --- | --- | --- |
| HubSpot API | Legacy `GET /automation/v3/workflows` | `GET /automation/v4/flows` |
| Availability | Always available | Requires **Enable experimental streams** |
| Content | Inventory metadata only (name, type, enabled, counters, migration status) | Full workflow definitions |
| `id` type | Integer | String |
| Cursor format | Epoch milliseconds | ISO 8601 date-time |

Use `flows` when you need the workflow definition itself rather than an inventory: the `actions` action graph, `enrollmentCriteria`, `dataSources`, `enrollmentSchedule`, `timeWindows`, `blockedDates`, goal and suppression filter branches, and un-enrollment settings.

A few things to know about the `flows` stream:

- **It costs one extra API call per flow.** The list endpoint returns summaries only, so the connector fetches `GET /automation/v4/flows/{flowId}` for every flow it emits. Because filtering happens before enrichment, incremental syncs only pay this cost for flows that changed since the previous sync.
- **It covers more than contact-based workflows.** The v4 API returns contact-based workflows (`type` of `CONTACT_FLOW`), workflows based on other objects such as deals or tickets (`type` of `PLATFORM_FLOW`), and action sets (`flowType` of `ACTION_SET`). Filter on `type` and `flowType` downstream if you only want some of them.
- **Flows are not joinable to workflows by `id`.** The two APIs use different identifier spaces. HubSpot exposes `POST /automation/v4/workflow-id-mappings/batch/read` to translate between them; the connector does not call it.
- **Inaccessible flows degrade rather than fail.** HubSpot requires a sensitive data read scope for workflows that reference [sensitive data](https://knowledge.hubspot.com/account-security/store-sensitive-data) properties: `crm.objects.contacts.sensitive.read`, `crm.objects.companies.sensitive.read`, `crm.objects.deals.sensitive.read`, or `crm.objects.custom.sensitive.read`, depending on the workflow's object type. If a detail request fails for any reason, the connector logs a warning naming the flow and emits only the summary fields from the list endpoint (`id`, `name`, `flowType`, `isEnabled`, `objectTypeId`, `revisionId`, `createdAt`, `updatedAt`, `uuid`), so one restricted flow doesn't fail the whole stream. To recover full definitions for previously synced summaries, add the missing scope to your app and [refresh the data](/platform/operator-guides/refreshes) for the `flows` stream. An incremental sync alone can skip those flows because the connector filters on `updatedAt` before fetching details.
- **The upstream API is in beta.** HubSpot documents the v4 workflows API as a beta that's subject to change, which is why the stream sits behind the experimental toggle. The `actions`, `enrollmentCriteria`, `dataSources`, and filter-branch fields are typed as free-form objects so that new HubSpot action or criteria subtypes do not break syncs.

### Notes on the `property_history` streams

The property history streams (`contacts_property_history`, `companies_property_history`, `deals_property_history`) use Client-Side Incremental sync with a cursor timestamp to determine which records have changed since the previous sync.

HubSpot calculated properties — formula fields, rollup summaries, and analytics properties such as `hs_analytics_*` — always have a timestamp that mirrors the time of the latest sync, not the time of the last user-initiated change. This causes the sync cursor to advance past records that have not yet been synced, which can result in missing records.

To mitigate this, configure the **Property History Lookback Window** in the source settings. A value of `43200` (30 days) is a reasonable starting point. Because these streams use Append + Deduped sync mode, duplicate records from the lookback period are handled automatically.

By default, these streams request history for every property on the object, which can generate many API requests and a large volume of records. To sync history for only the properties you need, set **Deals Property History Properties**, **Contacts Property History Properties**, or **Companies Property History Properties** to a list of property internal names, such as `dealstage` or `lifecyclestage`. Each setting applies only to its own stream. If a list is empty or not set, that stream syncs history for all properties.

- Use the property's internal name, not its label. Names must match exactly, including case. Custom properties work the same way as default properties. For default internal names, see HubSpot's default [deal](https://knowledge.hubspot.com/properties/hubspots-default-deal-properties), [contact](https://knowledge.hubspot.com/properties/hubspots-default-contact-properties), and [company](https://knowledge.hubspot.com/properties/hubspot-crm-default-company-properties) properties.
- The connector drops any name that doesn't match a property on the object. If none of the names match, the sync doesn't fail, but the stream emits no property history.
- If you add a property to the list after the stream has already synced, the connector only emits that property's changes that are newer than the saved cursor, minus any **Property History Lookback Window**. To backfill the full history of a newly added property, clear the stream's data or run a **Refresh data** sync for it.

### Notes on the `engagements` stream

1. Objects in the `engagements` stream can have one of the following types: `note`, `email`, `task`, `meeting`, `call`. Depending on the type of engagement, different properties are set for that object in the `engagements_metadata` table in the destination:

- A `call` engagement has a corresponding `engagements_metadata` object with non-null values in the `toNumber`, `fromNumber`, `status`, `externalId`, `durationMilliseconds`, `externalAccountId`, `recordingUrl`, `body`, and `disposition` columns.
- An `email` engagement has a corresponding `engagements_metadata` object with non-null values in the `subject`, `html`, and `text` columns. In addition, there will be records in four related tables, `engagements_metadata_from`, `engagements_metadata_to`, `engagements_metadata_cc`, `engagements_metadata_bcc`.
- A `meeting` engagement has a corresponding `engagements_metadata` object with non-null values in the `body`, `startTime`, `endTime`, and `title` columns.
- A `note` engagement has a corresponding `engagements_metadata` object with non-null values in the `body` column.
- A `task` engagement has a corresponding `engagements_metadata` object with non-null values in the `body`, `status`, and `forObjectType` columns.

2. The `engagements` stream uses two different APIs based on the length of time since the last sync and the number of records which Airbyte hasn't yet synced.

- **EngagementsRecent** if the following two criteria are met:
  - The last sync was performed within the last 30 days
  - Fewer than 10,000 records are being synced
- **EngagementsAll** if either of these criteria are not met.

Because of this, the `engagements` stream can be slow to sync if it hasn't synced within the last 30 days and/or is generating large volumes of new data. To accommodate for this limitation, we recommend scheduling more frequent syncs.

### Notes on the `deal_pipelines` stream

Upgrade to version 6.13.3 or later before HubSpot [retires Pipelines API V1 on December 4, 2026](https://developers.hubspot.com/changelog/pipelines-api-v1-sunset). Earlier connector versions use the V1 endpoint for `deal_pipelines`, which stops working after that date.

Starting with version 6.13.3, the stream reads from HubSpot's [Pipelines API `2026-09`](https://developers.hubspot.com/docs/api-reference/latest/crm/pipelines/get-pipelines). The connector converts the records back to the V1 shape, preserving the `pipelineId` primary key, the `updatedAt` cursor in epoch milliseconds, and saved state. You don't need to reset the stream when upgrading. A few details of the output differ from earlier versions:

- The new API doesn't return `default`. The connector sets it to `true` when `pipelineId` is `default`, which is HubSpot's built-in deal pipeline, and to `false` for every other pipeline.
- The new API doesn't return `objectType` or `objectTypeId`. The connector sets them to `DEAL` and `0-3`, the values V1 returned for deal pipelines.
- Each item in `stages` has a new `writePermissions` field.
- Stages of the built-in pipeline can have `updatedAt` set to `0` instead of `null`.
- Stages within a pipeline can be listed in a different order.

### Notes on the `engagements_task_pipelines` stream

The `engagements_task_pipelines` stream reads HubSpot's `GET /crm/v3/pipelines/tasks` endpoint and emits one record per task pipeline, with that pipeline's stages nested in the `stages` array. Tasks in `engagements_tasks` only store a stage ID in the `hs_pipeline_stage` property, so use this stream to look up each task's stage label and whether the stage counts as open or closed:

- Join `stages[].id` to `properties_hs_pipeline_stage` (or `properties.hs_pipeline_stage`) on `engagements_tasks`. Both are strings. HubSpot's default task stages have UUID IDs, but stages you add later in HubSpot get numeric IDs such as `5996831934`, so don't cast the join key to an integer.
- Each stage's `metadata` object stores its state as strings, not booleans or enums: `isClosed` is `"true"` or `"false"`, and `state` is `"OPEN"` or `"CLOSED"`. Task stages don't use the `ticketState` key that ticket stages use.

The connector requests all task pipelines in a single call on every sync. In incremental mode, it then emits only the pipelines whose `updatedAt` is newer than the saved cursor, and uses `createdAt` for any pipeline that HubSpot returns without an `updatedAt`.

### Notes on the `Forms` and `Form Submissions` stream

This stream only syncs marketing forms.

### Notes on the `list_memberships` stream

The `list_memberships` stream reads memberships for every list returned by the `contact_lists` stream by calling HubSpot's `GET /crm/v3/lists/{listId}/memberships` endpoint. A few behaviors are worth knowing about:

- The stream only supports full refresh. HubSpot's memberships endpoint doesn't expose a cursor suitable for incremental sync.
- Records are keyed by the composite primary key `(recordId, listId)`. `listId` is emitted as a string so records serialize cleanly to Avro destinations.
- Some lists returned by `contact_lists` reference an `objectTypeId` that isn't active for your portal (for example, Leads lists with `objectTypeId` `0-136`). HubSpot's memberships endpoint rejects those lists with a 400 `VALIDATION_ERROR / ListError.INVALID_OBJECT_TYPE_FOR_LIST`. The connector skips those lists so they don't fail the sync, and logs an entry for each one. If you need memberships for those object types, enable the corresponding object in HubSpot or sync the object directly from its own stream (for example, `leads`).

### Notes on the `Custom CRM` Objects

Custom CRM Objects will appear as streams available for sync, alongside the standard objects listed above.

If you set up your connections before April 15th, 2023 (on Airbyte Cloud) or before 0.8.0 (OSS) then you'll need to do some additional work to sync custom CRM objects.

First you need to give the connector some additional permissions:

- **If you are using OAuth on Airbyte Cloud** go to the HubSpot source settings page in the Airbyte UI and re-authenticate via OAuth to allow Airbyte the permissions to access custom objects.

- **If you are using OAuth on OSS, Private App, or Service Key auth** go into the HubSpot UI where you created your Private App, Service Key, or OAuth application and add the `crm.objects.custom.read` scope to its scopes. See [HubSpot's scopes documentation](https://developers.hubspot.com/docs/apps/developer-platform/build-apps/authentication/scopes).

Then, go to the schema tab of your connection and click **refresh source schema** to pull in those new streams for syncing.

<FieldAnchor field="prefix_colliding_custom_objects">

#### Custom objects that share a name with a built-in stream

The connector names each custom object stream after the custom object's `name`. If that name matches a built-in stream, such as a custom object named `form_submissions`, the catalog contains two streams with the same name, and connection setup fails with a duplicate stream name error.

To fix this, enable **Prefix custom objects that share a name with a built-in stream** (`prefix_colliding_custom_objects`), then refresh the source schema. The connector renames each colliding custom object stream to `custom_object_<name>`, for example `custom_object_form_submissions`. Custom objects whose names don't collide keep their names. The setting is off by default, so existing stream names don't change when you upgrade.

If an existing connection used a colliding stream name, inspect its destination data before you continue syncing with the new catalog. Select `custom_object_<name>` if you want the custom object's data. Because the renamed stream has a different name, it usually writes to a different destination table.

</FieldAnchor>

## Limitations & Troubleshooting

<details>
<summary>
Expand to see details about HubSpot connector limitations and troubleshooting.
</summary>

### Rate limiting

HubSpot's [rate limits](https://developers.hubspot.com/docs/developer-tooling/platform/usage-guidelines) depend on your authentication method and subscription:

- Public OAuth apps, including Airbyte Cloud's OAuth integration, are limited to 110 requests per 10 seconds per installed HubSpot account, excluding CRM Search requests.
- Private Apps and Service Keys use the limits below. The burst limit applies per app or key, and the daily limit is shared across the HubSpot account.

| Product tier               | Burst (per 10 seconds) | Daily (per account)           |
| :------------------------- | :--------------------- | :---------------------------- |
| Free & Starter             | 100                    | 250,000                       |
| Professional               | 190                    | 625,000                       |
| Enterprise                 | 190                    | 1,000,000                     |
| API Limit Increase add-on  | 250                    | +1,000,000 per add-on (max 2) |

CRM Search requests have a separate limit of 5 requests per second. The connector throttles CRM Search requests to that rate and other requests to 100 per 10 seconds, even if your HubSpot plan allows more. It retries `429` responses using `Retry-After` when available, with exponential backoff as a fallback.

### Custom properties sync slowly

If you use [custom properties](https://knowledge.hubspot.com/properties/create-and-edit-properties) in HubSpot, syncs take longer. Airbyte doesn't alert you to the presence of custom properties, but you can check if you're using them with HubSpot's UI.

### Troubleshooting

- **Enabling streams:** Some streams, such as `workflows`, require specific scopes before they can be read. If the authenticated user does not have the necessary permissions, the connector logs a warning and skips the stream.

- **HubSpot object labels** In HubSpot, a label can be applied to a stream that differs from the original API name of the stream. HubSpot's UI shows the label of the stream, whereas Airbyte shows the name of the stream. If you are having issues seeing a particular stream your user should have access to, search for the `name` of the HubSpot object instead.

- **Unnesting top level properties**: Since version 1.5.0, in order to offer users access to nested fields, we also denest the top-level fields into individual fields in the destination. This is most commonly observed in the `properties` field, which is now split into each attribute in the destination.

  For instance:

  ```json
  {
    "id": 1,
    "updatedAt": "2020-01-01",
    "properties": {
      "hs_note_body": "World's best boss",
      "hs_created_by": "Michael Scott"
    }
  }
  ```

  becomes

  ```json
  {
    "id": 1,
    "updatedAt": "2020-01-01",
    "properties": {
      "hs_note_body": "World's best boss",
      "hs_created_by": "Michael Scott"
    },
    "properties_hs_note_body": "World's best boss",
    "properties_hs_created_by": "Michael Scott"
  }
  ```

- **401 Unauthorized Error (Private App Token or Service Key)**

  If you authenticate using a Private App access token or a Service Key and receive a 401 Unauthorized error, the connector fails immediately with a configuration error asking you to update your token. These tokens are static and cannot be refreshed, so retrying won't help. To resolve this, generate a new access token in your [HubSpot Private App settings](https://developers.hubspot.com/docs/apps/legacy-apps/private-apps/overview) or [rotate your Service Key](https://developers.hubspot.com/docs/apps/developer-platform/build-apps/authentication/account-service-keys) and update the connector configuration.

  If you authenticate using OAuth, the connector automatically refreshes expired tokens and retries the request. No action is needed unless the error persists, in which case you should re-authenticate the connector.

- **403 Forbidden Error**

  - HubSpot has **scopes** for each API call.
  - Each stream is tied to a scope and will need access to that scope to sync data.
  - Review [HubSpot's OAuth scope documentation](https://developers.hubspot.com/docs/api/working-with-oauth#scopes).
  - Additional permissions:

    `feedback_submissions`: Service Hub Professional account

    `marketing_emails`: Marketing Hub Starter account

    `workflows`: Sales, Service, and Marketing Hub Professional accounts

    `flows`: a Professional or Enterprise subscription to Marketing Hub, Sales Hub, Service Hub, Content Hub, Commerce Hub, or Data Hub

- Check out common troubleshooting issues for the HubSpot source connector on our [Airbyte Forum](https://github.com/airbytehq/airbyte/discussions).

- **Missing records** in CRM Search streams (`deals`, `companies`, `engagements_calls`, `engagements_emails`, `engagements_meetings`, `engagements_notes`, `engagements_tasks`, `contacts`, `deal_splits`, `leads`, `tickets`):
  - If you notice missing records during incremental syncs, it may be due to irregularities in HubSpot's API behavior.
  - To mitigate this, configure the **CRM Search Lookback Window** in the source settings. This re-fetches data for a specified number of minutes before the state from the previous sync, helping to capture missing records.
  - `contacts`, `deals`, and custom objects read their first incremental sync (and any sync after a reset or refresh) from the list endpoint instead of CRM Search. That sync can save a cursor later than the time it started. A record that was already read and was then edited before the sync finished is not picked up by the next sync. Set the **CRM Search Lookback Window** to at least the duration of that first sync, in minutes. With **Incremental | Append + Deduped**, the records fetched again are deduplicated.

- **Syncs that never save progress** in CRM Search streams (`companies`, `contacts`, `deals`, `deal_splits`, `engagements_calls`, `engagements_emails`, `engagements_meetings`, `engagements_notes`, `engagements_tasks`, `leads`, `listings` and `tickets`):
  - These streams read records in date windows (30 days by default) and save progress only after a whole window has been read. When many records were modified within the same few weeks, a single window can take many hours to read. If the sync fails before the window is finished, the next attempt reads that window again from the beginning, and with an Append sync mode the records it already wrote are written again.
  - To make each attempt keep more of its progress, lower the **CRM Search Window Size** (for example to `7` or `1`). Smaller windows make more requests: about one per window, even when a window is empty. Each stream pays this separately, and all of them share HubSpot's limit of 5 search requests per second. A stream pays it once, while its saved cursor moves from the start date to recent data. For example, with 1-day windows and the default start date (2006), each stream makes about 7,500 requests. A new connection that syncs ten of these streams makes about 75,000, which takes about 4 hours. To avoid this, set a **Start date** close to your oldest records.
  - The smallest window is 1 day. If more records were modified on a single day than one sync attempt can read (for example after an import or a workflow that updated every record), that day's window still starts over on every attempt, and lowering the setting doesn't help.
  - Until the first window that contains records is finished, the saved cursor stays at the start date even when earlier, empty windows have been read.
  - `contacts` and `deals` read a sync without saved state (the first sync, or one after a reset or refresh) from the list endpoint, which doesn't use windows. The setting applies to their later syncs.
  - Custom object streams and association streams don't use this setting. A custom object stream reads each incremental sync as a single window, from its saved cursor to the time of the sync, so it saves progress only when the sync finishes. Association streams always read their parent objects in 30-day windows.

- **Missing records** in property history streams (`deals_property_history`, `contacts_property_history`, `companies_property_history`):
  - HubSpot calculated properties (formula fields, rollup summaries, analytics properties) can emit timestamps ahead of user-initiated changes, causing the sync cursor to advance past records that have not yet been synced.
  - To mitigate this, configure the **Property History Lookback Window** in the source settings. A value of `43200` (30 days) is recommended. Since these streams use Append + Deduped sync mode, duplicate records from the lookback period are handled automatically.
  - If you don't need the history of calculated properties, leave them out of **Deals Property History Properties**, **Contacts Property History Properties**, or **Companies Property History Properties** so their timestamps don't advance the cursor. See [Notes on the `property_history` streams](#notes-on-the-property_history-streams).

- **Destination type conversion errors on dynamic `number` / `boolean` properties** (for example, `JSON → NUMERIC`, `JSON → BOOL`, or decimal-precision / scale errors on fields like `hs_hd_ticket_ids`, `zendesk_requester_id`, `hs_task_send_default_reminder`, or any `companies.properties.*` field):
  - HubSpot sometimes declares a property as `number` or `boolean` but returns values that cannot be cast to that type — for example, semicolon-separated IDs (`"3092727991;3881228353;15895321999"`) in a `number` field, multi-value text in a `boolean` field, or numbers beyond the declared precision. When that happens the connector emits the raw string, but because the published schema still says `number` / `boolean`, strict destinations reject the record.
  - To resolve this, enable **Treat dynamic number and boolean properties as strings** (`treat_numbers_and_booleans_as_strings`) in the source configuration. When this option is on, the connector declares every HubSpot dynamic property that would otherwise be `number` or `boolean` as `string`, so the affected values land in the destination as strings rather than failing type conversion.
  - The toggle only affects HubSpot dynamic `properties.*` fields. Static schema fields and non-property fields are not changed.
  - **After enabling the toggle you must refresh both the schema and the data**, otherwise the new string type will not reach the destination. In the Airbyte UI:
    1. Open the affected connection.
    2. Click **Refresh source schema** and save the updated catalog — the affected columns should now be `string`.
    3. Trigger a **Refresh data** sync (or clear the affected streams and run a new sync) so the destination tables are rewritten with the new column type and previously-rejected records are re-emitted as strings.
  - The same steps apply if you later disable the toggle — refresh the schema and the data so the destination column types match the new catalog.

- **`ValueError: No format in [...] matching True` before any records sync**:
  - Versions 6.6.0 through 6.8.1 crash at startup, failing the whole sync, if a connection previously synced an association stream in full refresh mode and that stream no longer syncs as full refresh — for example, because you deselected it, or because its sync mode changed to incremental. The connector seeds the parent object stream's incremental cursor from the association stream's saved state, and a full refresh stream's saved state isn't a valid cursor value.
  - Upgrade the source to version 6.8.2 or later. Affected connections recover on their next sync, with no configuration or catalog change needed.

- **A custom object association stream with `from_object: contacts` emits no records**:
  - In versions 6.6.0 through 6.13.1, a `custom_object_association_streams` entry whose `from_object` is `contacts` filters parent contacts on `hs_lastmodifieddate`. Contacts store their last-modified time in `lastmodifieddate` instead, so the stream finds no parent contacts and syncs no associations. Standard `association_streams` entries aren't affected.
  - Upgrade the source to version 6.13.2 or later. No configuration change is needed. Because association streams sync in Full Refresh mode, the next sync reads the associations for every matching contact.

- **Missing `testing.isAbVariation` or `teams[].primary` columns in Avro or Parquet output**:
  - Current schema-driven S3 and GCS Avro or Parquet writers drop fields the stream schema doesn't declare, and the drop isn't reported in `_airbyte_meta.changes`. Legacy destination versions can instead retain undeclared fields in `_airbyte_additional_properties`; see the [S3](/integrations/destinations/s3-migrations#upgrading-to-100) and [GCS](/integrations/destinations/gcs-migrations) migration guides. Before source version 6.9.0, the `marketing_emails` schema omitted `testing.isAbVariation` and the `owners` and `owners_archived` schemas omitted `teams[].primary`, even though HubSpot returns them.
  - Upgrade the source to version 6.9.0 or later, then click **Refresh source schema** on the connection so the new columns reach the destination.

</details>

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| :------------ | :----------- | :--------------------------------------------------------- | :----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 6.16.1 | 2026-12-17 | [94197](https://github.com/airbytehq/airbyte/pull/94197) | Cache the full-history endpoint choice for engagements when recent changes exceed the API limit, avoiding repeated probe requests. |
| 6.16.0 | 2026-12-15 | [94407](https://github.com/airbytehq/airbyte/pull/94407) | Add the optional **CRM Search Window Size** setting (`crm_search_window_days`, 1 to 30 days, default 30). Smaller windows let CRM Search streams save progress more often, so a failed sync keeps more of what it read. |
| 6.15.1 | 2026-12-12 | [94427](https://github.com/airbytehq/airbyte/pull/94427) | Fix `431 Request Header Fields Too Large` errors on accounts with many properties: property lists sent to list endpoints are now split into chunks of at most 8,000 characters instead of 15,000. |
| 6.15.0 | 2026-12-01 | [94125](https://github.com/airbytehq/airbyte/pull/94125) | Resolve association stream settings, custom object names and custom object property names as plain text, so custom objects named `None`, `True` or `False` no longer fail discovery. Association object identifiers can no longer contain `{`, `\` or `#`. Association stream names can no longer contain `{{`, `{%` or `{#`, and a name that contains `{` or `\` can't be quoted, padded, multi-line or followed by ` #`. |
| 6.14.3 | 2026-11-17 | [91554](https://github.com/airbytehq/airbyte/pull/91554) | Update dependencies |
| 6.14.2 | 2026-11-16 | [91806](https://github.com/airbytehq/airbyte/pull/91806) | Fix `deals` silently missing records in Full Refresh: read `deals` from the list endpoint when there is no state. |
| 6.14.1 | 2026-11-11 | [90854](https://github.com/airbytehq/airbyte/pull/90854) | Fix `contacts` silently missing records: CRM Search now pages by record ID, and Full Refresh reads `contacts` from the list endpoint. |
| 6.14.0 | 2026-11-04 | [88970](https://github.com/airbytehq/airbyte/pull/88970) | Add `listings` stream |
| 6.13.3 | 2026-11-04 | [90251](https://github.com/airbytehq/airbyte/pull/90251) | Migrate `deal_pipelines` to Pipelines API 2026-09 ahead of the V1 sunset. Columns, primary key and cursor are unchanged; stages gain `writePermissions`. See [Notes on the `deal_pipelines` stream](#notes-on-the-deal_pipelines-stream) |
| 6.13.2 | 2026-11-03 | [88157](https://github.com/airbytehq/airbyte/pull/88157) | Fix custom object association streams with `from_object: contacts` emitting no records by filtering parent contacts on `lastmodifieddate` instead of `hs_lastmodifieddate`, as the standard association streams do |
| 6.13.1 | 2026-11-03 | [89950](https://github.com/airbytehq/airbyte/pull/89950) | Update dependencies |
| 6.13.0 | 2026-10-20 | [88415](https://github.com/airbytehq/airbyte/pull/88415) | Add optional `prefix_colliding_custom_objects` setting that renames custom object streams whose names match a built-in stream to `custom_object_<name>`, to avoid duplicate stream name errors. Off by default |
| 6.12.2 | 2026-10-20 | [89246](https://github.com/airbytehq/airbyte/pull/89246) | Update dependencies |
| 6.12.1 | 2026-10-13 | [87204](https://github.com/airbytehq/airbyte/pull/87204) | Update dependencies |
| 6.12.0 | 2026-10-10 | [85854](https://github.com/airbytehq/airbyte/pull/85854) | Add experimental `flows` stream that syncs full workflow definitions from HubSpot's Automation v4 API. Available when `enable_experimental_streams` is on. The `workflows` stream is unchanged |
| 6.11.0 | 2026-10-09 | [87604](https://github.com/airbytehq/airbyte/pull/87604) | Add `deals_property_history_properties`, `contacts_property_history_properties`, and `companies_property_history_properties` config options to limit property history streams to a configured list of properties |
| 6.10.0 | 2026-10-05 | [86415](https://github.com/airbytehq/airbyte/pull/86415) | Add new `engagements_task_pipelines` stream exposing HubSpot task pipelines and their stages, so `engagements_tasks.properties.hs_pipeline_stage` can be resolved to a stage label and open/closed state |
| 6.9.3 | 2026-09-22 | [86682](https://github.com/airbytehq/airbyte/pull/86682) | Update dependencies |
| 6.9.2 | 2026-09-17 | [86350](https://github.com/airbytehq/airbyte/pull/86350) | Report an invalid `from_object`/`to_object` identifier in `custom_object_association_streams` as a configuration error instead of a generic credentials error |
| 6.9.1 | 2026-09-15 | [86075](https://github.com/airbytehq/airbyte/pull/86075) | Update dependencies |
| 6.9.0 | 2026-09-14 | [82769](https://github.com/airbytehq/airbyte/pull/82769) | Declare `marketing_emails` `testing.isAbVariation` and `teams[].primary` on `owners` and `owners_archived`, returned by the API but missing from the schemas |
| 6.8.3 | 2026-09-08 | [85528](https://github.com/airbytehq/airbyte/pull/85528) | Update dependencies |
| 6.8.2 | 2026-08-21 | [84917](https://github.com/airbytehq/airbyte/pull/84917) | Update CDK to 7.28.0 to fix a startup crash (`ValueError: No format in [...] matching True`) when a full-refresh association stream with an `incremental_dependency` parent is deselected. |
| 6.8.1 | 2026-08-18 | [84411](https://github.com/airbytehq/airbyte/pull/84411) | Fix the **Number of concurrent threads** setting being ignored. Earlier versions read a `num_workers` config key that the connector never wrote, so every sync ran with the default 10 threads. |
| 6.8.0 | 2026-07-28 | [80806](https://github.com/airbytehq/airbyte/pull/80806) | Restore the 12 Web Analytics streams removed in 5.8.0, using the 2026-03 Events API endpoint. The streams are gated behind `enable_experimental_streams`, require the `business-intelligence` scope plus each parent object's read scope, and start from `start_date` with fresh state. |
| 6.7.0 | 2026-06-11 | [76396](https://github.com/airbytehq/airbyte/pull/76396) | Add `treat_numbers_and_booleans_as_strings` config toggle to coerce dynamic `number`/`boolean` properties to `string` |
| 6.6.1 | 2026-06-10 | [79636](https://github.com/airbytehq/airbyte/pull/79636) | Add configurable `property_history_lookback_window` (minutes) to property history streams (deals, contacts, companies) to prevent silent record loss caused by cursor drift from HubSpot calculated properties. Clarify existing `lookback_window` field as CRM Search-specific. |
| 6.6.0 | 2026-06-08 | [71259](https://github.com/airbytehq/airbyte/pull/71259) | Add association streams for standard and custom objects, including optional OAuth scopes needed to support them |
| 6.5.5 | 2026-04-28 | [76323](https://github.com/airbytehq/airbyte/pull/76323) | Add failure_type classification to `list_memberships` error handler response filters |
| 6.5.4 | 2026-04-21 | [76848](https://github.com/airbytehq/airbyte/pull/76848) | Fix OAuth optional_scopes to align with connector streams |
| 6.5.3 | 2026-04-21 | [76073](https://github.com/airbytehq/airbyte/pull/76073) | Update CDK to pre-release with deadlock fix |
| 6.5.2 | 2026-04-21 | [76641](https://github.com/airbytehq/airbyte/pull/76641) | Update dependencies |
| 6.5.1 | 2026-04-20 | [76395](https://github.com/airbytehq/airbyte/pull/76395) | Emit `listId` as a string in the `list_memberships` stream, and skip lists whose `objectTypeId` is not active for the portal (for example, Leads) instead of failing the sync |
| 6.5.0 | 2026-04-14 | [75281](https://github.com/airbytehq/airbyte/pull/75281) | Add new `list_memberships` stream via V3 Lists API |
| 6.4.4 | 2026-04-13 | [76276](https://github.com/airbytehq/airbyte/pull/76276) | Rename "concurrent workers" to "concurrent threads" in connector spec |
| 6.4.3 | 2026-04-08 | [76149](https://github.com/airbytehq/airbyte/pull/76149) | Added missing OAuth scopes `crm.objects.users.read` and `settings.users.read` for the `users` stream |
| 6.4.2 | 2026-04-06 | [76096](https://github.com/airbytehq/airbyte/pull/76096) | Remove registry version overrides pinning to 6.3.1, fix stream count test assertions |
| 6.4.1 | 2026-04-03 | [75574](https://github.com/airbytehq/airbyte/pull/75574) | Add `oauth_connector_input_specification` with granular scopes and optional_scopes |
| 6.4.0 | 2026-04-01 | [70920](https://github.com/airbytehq/airbyte/pull/70920) | Add new stream Users |
| 6.3.5 | 2026-03-31 | [75665](https://github.com/airbytehq/airbyte/pull/75665) | Update dependencies |
| 6.3.4 | 2026-03-30 | [75595](https://github.com/airbytehq/airbyte/pull/75595) | Fixed HTTP 429 responses mapped to RETRY instead of RATE_LIMITED, enabling correct rate-limit handling |
| 6.3.3 | 2026-03-26 | [75452](https://github.com/airbytehq/airbyte/pull/75452) | Fixed HTTP 401 errors retrying indefinitely for Private App Token authentication |
| 6.3.2 | 2026-03-17 | [74526](https://github.com/airbytehq/airbyte/pull/74526) | Update dependencies |
| 6.3.1 | 2026-03-09 | [74410](https://github.com/airbytehq/airbyte/pull/74410) | Promoting release candidate 6.3.1-rc.1 to a main version. |
| 6.3.1-rc.1 | 2026-03-03 | [74032](https://github.com/airbytehq/airbyte/pull/74032) | fix(source-hubspot): use v3 properties API for CRM search streams |
| 6.3.0 | 2026-03-03 | [61703](https://github.com/airbytehq/airbyte/pull/61703) | Add new stream `account_details` |
| 6.2.2 | 2026-02-24 | [73909](https://github.com/airbytehq/airbyte/pull/73909) | Update dependencies |
| 6.2.1 | 2026-02-17 | [73491](https://github.com/airbytehq/airbyte/pull/73491) | Update dependencies |
| 6.2.0 | 2026-03-03 | [61704](https://github.com/airbytehq/airbyte/pull/61704) | Add new `properties` stream |
| 6.1.1 | 2026-02-10 | [70486](https://github.com/airbytehq/airbyte/pull/70486) | Update dependencies |
| 6.1.0 | 2026-02-06 | [72906](https://github.com/airbytehq/airbyte/pull/72906) | Promoting release candidate 6.1.0-rc.2 to a main version. |
| 6.1.0-rc.2 | 2026-02-03 | [72799](https://github.com/airbytehq/airbyte/pull/72799) | Bump the CDK version which fixed a bug where streams without incremental showed a cursor |
| 6.1.0-rc.1 | 2025-12-09 | [69782](https://github.com/airbytehq/airbyte/pull/69782) | Allow for user defined cursor field key in the configured catalog for incremental streams |
| 6.0.15 | 2025-11-25 | [70053](https://github.com/airbytehq/airbyte/pull/70053) | Update dependencies |
| 6.0.14 | 2025-11-24 | [69803](https://github.com/airbytehq/airbyte/pull/69803) | Add missing fields in Marketing Emails stream for Avro/Parquet conversions |
| 6.0.13 | 2025-11-19 | [69749](https://github.com/airbytehq/airbyte/pull/69749) | Fix retrieving associations for CRMSearch streams |
| 6.0.12 | 2025-11-19 | [69203](https://github.com/airbytehq/airbyte/pull/69203) | Add lookback window |
| 6.0.11 | 2025-11-18 | [69381](https://github.com/airbytehq/airbyte/pull/69381) | Update dependencies |
| 6.0.10 | 2025-11-03 | [69145](https://github.com/airbytehq/airbyte/pull/69145) | Promoting release candidate 6.0.10-rc.1 to a main version. |
| 6.0.10-rc.1 | 2025-10-30 | [68610](https://github.com/airbytehq/airbyte/pull/68610) | Add APIBudget |
| 6.0.9 | 2025-10-29 | [69077](https://github.com/airbytehq/airbyte/pull/69077) | Promoting release candidate 6.0.9-rc.1 to a main version. |
| 6.0.9-rc.1 | 2025-10-27 | [68665](https://github.com/airbytehq/airbyte/pull/68665) | Improve performance following CDK release 7.4.1 |
| 6.0.8 | 2025-10-27 | [68662](https://github.com/airbytehq/airbyte/pull/68662) | Promoting release candidate 6.0.8-rc.1 to a main version. |
| 6.0.8-rc.1 | 2025-10-22 | [63744](https://github.com/airbytehq/airbyte/pull/63744) | Switch all CRMSearch streams to use incremental endpoint for server-side filtering, even during full refresh |
| 6.0.7 | 2025-10-21 | [68582](https://github.com/airbytehq/airbyte/pull/68582) | Promoting release candidate 6.0.7-rc.1 to a main version. |
| 6.0.7-rc.1 | 2025-10-20 | [68159](https://github.com/airbytehq/airbyte/pull/68159) | Upgrade to latest version of CDK 7.3.7 to get the bug fix for missing custom properties during incremental syncs |
| 6.0.6 | 2025-10-14 | [67911](https://github.com/airbytehq/airbyte/pull/67911) | Update dependencies |
| 6.0.5 | 2025-10-07 | [67400](https://github.com/airbytehq/airbyte/pull/67400) | Update dependencies |
| 6.0.4 | 2025-09-30 | [66409](https://github.com/airbytehq/airbyte/pull/66409) | Update dependencies |
| 6.0.3 | 2025-09-25 | [66700](https://github.com/airbytehq/airbyte/pull/66700) | Revert to 6.0.1 |
| 6.0.2 | 2025-09-15 | [65947](https://github.com/airbytehq/airbyte/pull/65947) | Set fallback target type to 'string' for numbers and booleans |
| 6.0.1 | 2025-09-09 | [66100](https://github.com/airbytehq/airbyte/pull/66100) | Update dependencies |
| 6.0.0 | 2025-09-02 | [65100](https://github.com/airbytehq/airbyte/pull/65100) | Migrate Marketing Emails stream from deprecated v1 API to v3 API. Breaking change requires stream reset. This change also enables incremental syncs for `marketing_emails` stream. |
| 5.8.20 | 2025-08-25 | [65513](https://github.com/airbytehq/airbyte/pull/65513) | Add missing datetime format |
| 5.8.19 | 2025-08-23 | [65327](https://github.com/airbytehq/airbyte/pull/65327) | Update dependencies |
| 5.8.18 | 2025-08-09 | [64603](https://github.com/airbytehq/airbyte/pull/64603) | Update dependencies |
| 5.8.17 | 2025-08-03 | [64197](https://github.com/airbytehq/airbyte/pull/64197) | Update dependencies |
| 5.8.16 | 2025-07-26 | [63898](https://github.com/airbytehq/airbyte/pull/63898) | Update dependencies |
| 5.8.15 | 2025-07-21 | [63341](https://github.com/airbytehq/airbyte/pull/63341) | Bump memory on Discover to 1GB |
| 5.8.14 | 2025-07-19 | [63499](https://github.com/airbytehq/airbyte/pull/63499) | Update dependencies |
| 5.8.13 | 2025-07-12 | [63115](https://github.com/airbytehq/airbyte/pull/63115) | Update dependencies |
| 5.8.12 | 2025-07-08 | [62866](https://github.com/airbytehq/airbyte/pull/62866) | Handle non-numeric values in fields with declared numeric type |
| 5.8.11 | 2025-07-07 | [62838](https://github.com/airbytehq/airbyte/pull/62838) | Promoting release candidate 5.8.11-rc.1 to a main version. |
| 5.8.11-rc.1 | 2025-07-02 | [62481](https://github.com/airbytehq/airbyte/pull/62481) | For CRMSearch streams, fix retry behavior for the underlying associations HttpRequester to retry 401 errors |
| 5.8.10 | 2025-06-28 | [62179](https://github.com/airbytehq/airbyte/pull/62179) | Update dependencies |
| 5.8.9 | 2025-06-21 | [61842](https://github.com/airbytehq/airbyte/pull/61842) | Update dependencies |
| 5.8.8 | 2025-06-14 | [60640](https://github.com/airbytehq/airbyte/pull/60640) | Update dependencies |
| 5.8.7 | 2025-06-11 | [61543](https://github.com/airbytehq/airbyte/pull/61543) | Fix pagination for `contacts` and other CRM Search streams when paginating past 10,000 records streams |
| 5.8.6 | 2025-06-10 | [61502](https://github.com/airbytehq/airbyte/pull/61502) | Set cursor based pagination for CRM object streams |
| 5.8.5 | 2025-06-02 | [61326](https://github.com/airbytehq/airbyte/pull/61326) | Additional change for millisecond float timestamps |
| 5.8.4 | 2025-05-30 | [61013](https://github.com/airbytehq/airbyte/pull/61013) | Fix Typo |
| 5.8.3 | 2025-05-30 | [61007](https://github.com/airbytehq/airbyte/pull/61007) | Bump memory on Check to 1600mi |
| 5.8.2 | 2025-05-29 | [60962](https://github.com/airbytehq/airbyte/pull/60962) | Fix bug to allow millisecond timestamps coming in as a float string to be parsed into a datetime. |
| 5.8.1 | 2025-05-28 | [60937](https://github.com/airbytehq/airbyte/pull/60937) | Retry 401 Unauthorized errors since token might have just expired. |
| 5.8.0 | 2025-05-28 | [60855](https://github.com/airbytehq/airbyte/pull/60855) | Migrate to manifest-only |
| 5.7.0 | 2025-05-27 | [60919](https://github.com/airbytehq/airbyte/pull/60919) | Promoting release candidate 5.7.0-rc.2 to a main version. |
| 5.7.0-rc.2 | 2025-05-23 | [60881](https://github.com/airbytehq/airbyte/pull/60881) | Ignore 403 errors for dynamic streams to prevent sync failures |
| 5.7.0-rc.1 | 2025-05-22 | [60830](https://github.com/airbytehq/airbyte/pull/60830) | Migrate CustomObjects streams |
| 5.6.0 | 2025-05-21 | [60338](https://github.com/airbytehq/airbyte/pull/60338) | Migrate CRM search streams: contacts, deal_splits, leads, tickets |
| 5.5.0 | 2025-05-21 | [60812](https://github.com/airbytehq/airbyte/pull/60812) | Migrate CRM search companies stream |
| 5.4.0 | 2025-05-20 | [59727](https://github.com/airbytehq/airbyte/pull/59727) | Migrate CRM object streams: goals, product, line_items |
| 5.3.0 | 2025-05-16 | [60249](https://github.com/airbytehq/airbyte/pull/60249) | Migrate engagements_calls, engagements_emails, engagements_meetings, engagements_notes, engagements_tasks to low code |
| 5.2.0 | 2025-05-15 | [60306](https://github.com/airbytehq/airbyte/pull/60306) | Promoting release candidate 5.2.0-rc.1 to a main version. |
| 5.2.0-rc.1 | 2025-05-14 | [59127](https://github.com/airbytehq/airbyte/pull/59127) | Migrate deals to low code |
| 5.1.0 | 2025-05-14 | [60276](https://github.com/airbytehq/airbyte/pull/60276) | Promoting release candidate 5.1.0-rc.1 to a main version. |
| 5.1.0-rc.1 | 2025-05-13 | [58105](https://github.com/airbytehq/airbyte/pull/58105) | Migrate deals_archived, forms, form_submissions, owners, owners_archived to low-code |
| 5.0.0 | 2025-05-12 | [59673](https://github.com/airbytehq/airbyte/pull/59673) | Deprecate contacts_form_submissions, contacts_list_memberships, contacts_merged_audit streams which are not supported in Hubspot's V3 API. Update contact_lists to use V3 API. |
| 4.12.2 | 2025-05-09 | [59755](https://github.com/airbytehq/airbyte/pull/59755) | Add missing cursor format for workflows stream state migration |
| 4.12.1 | 2025-05-10 | [59810](https://github.com/airbytehq/airbyte/pull/59810) | Update dependencies |
| 4.12.0 | 2025-05-09 | [58592](https://github.com/airbytehq/airbyte/pull/58592) | Migrate incremental streams: email_events, engagements, subscription_changes |
| 4.11.0 | 2025-05-07 | [59216](https://github.com/airbytehq/airbyte/pull/59216) | Migrate workflows to low code |
| 4.10.0 | 2025-05-07 | [59195](https://github.com/airbytehq/airbyte/pull/59195) | Migrate deal_pipelines to low code |
| 4.9.0 | 2025-05-07 | [58135](https://github.com/airbytehq/airbyte/pull/58135) | Migrate campaigns to low code |
| 4.8.0 | 2025-05-06 | [59693](https://github.com/airbytehq/airbyte/pull/59693) | Promoting release candidate 4.8.0-rc.1 to a main version. |
| 4.8.0-rc.1 | 2025-04-30 | [58092](https://github.com/airbytehq/airbyte/pull/58092) | Migrate companies_property_history, contacts_property_history and deals_property_history to low code |
| 4.7.0 | 2025-04-30 | [59165](https://github.com/airbytehq/airbyte/pull/59165) | Promoting release candidate 4.7.0-rc.2 to a main version. |
| 4.7.0-rc.2 | 2025-04-28 | [59118](https://github.com/airbytehq/airbyte/pull/59118) | Add empty string state migration |
| 4.7.0-rc.1 | 2025-04-23 | [58083](https://github.com/airbytehq/airbyte/pull/58083) | Migrate ticket_pipelines to low code |
| 4.6.4 | 2025-04-22 | [58138](https://github.com/airbytehq/airbyte/pull/58138) | Use short-hand custom object type name path for custom object streams. |
| 4.6.3 | 2025-04-19 | [58226](https://github.com/airbytehq/airbyte/pull/58226) | Update dependencies |
| 4.6.2 | 2025-04-18 | [58137](https://github.com/airbytehq/airbyte/pull/58137) | Promoting release candidate 4.6.2-rc.1 to a main version. |
| 4.6.2-rc.1 | 2025-04-13 | [57534](https://github.com/airbytehq/airbyte/pull/57534) | Migrate marketing_emails and email_subscriptions to low code |
| 4.6.1 | 2025-04-12 | [57694](https://github.com/airbytehq/airbyte/pull/57694) | Update dependencies |
| 4.6.0 | 2025-04-11 | [57572](https://github.com/airbytehq/airbyte/pull/57572) | Promoting release candidate 4.6.0-rc.1 to a main version. |
| 4.6.0-rc.1 | 2025-03-31 | [56919](https://github.com/airbytehq/airbyte/pull/56919) | Update CDK to v6 |
| 4.5.6 | 2025-03-29 | [56647](https://github.com/airbytehq/airbyte/pull/56647) | Update dependencies |
| 4.5.5 | 2025-03-26 | [56416](https://github.com/airbytehq/airbyte/pull/56416) | Disabled `blog_comment` and `all` form-types for `Forms` and `FormSubmissions` stream |
| 4.5.4 | 2025-03-25 | [55822](https://github.com/airbytehq/airbyte/pull/55822) | add userIdIncludingInactive to owners and owners_archived streams |
| 4.5.3 | 2025-03-24 | [55245](https://github.com/airbytehq/airbyte/pull/55245) | Add conversionId to `form_submissions` schema |
| 4.5.2 | 2024-12-14 | [49141](https://github.com/airbytehq/airbyte/pull/49141) | Improves Forms stream by adding the formTypes query parameter to support all form types. This enhancement also propagates to the FormSubmission stream. |
| 4.5.1 | 2025-03-22 | [53818](https://github.com/airbytehq/airbyte/pull/53818) | Update dependencies |
| 4.5.0 | 2025-03-10 | [54177](https://github.com/airbytehq/airbyte/pull/54177) | Add option to cast fields from stream json schema per list of fields |
| 4.4.9 | 2025-02-01 | [52729](https://github.com/airbytehq/airbyte/pull/52729) | Update dependencies |
| 4.4.8 | 2025-01-25 | [52295](https://github.com/airbytehq/airbyte/pull/52295) | Update dependencies |
| 4.4.7 | 2025-01-11 | [51146](https://github.com/airbytehq/airbyte/pull/51146) | Update dependencies |
| 4.4.6 | 2025-01-04 | [50898](https://github.com/airbytehq/airbyte/pull/50898) | Update dependencies |
| 4.4.5 | 2024-12-28 | [50669](https://github.com/airbytehq/airbyte/pull/50669) | Update dependencies |
| 4.4.4 | 2024-12-21 | [50138](https://github.com/airbytehq/airbyte/pull/50138) | Update dependencies |
| 4.4.3 | 2024-12-14 | [48984](https://github.com/airbytehq/airbyte/pull/48984) | Update dependencies |
| 4.4.2 | 2024-12-10 | [48480](https://github.com/airbytehq/airbyte/pull/48480) | Adds individual read scopes to LineItems Stream |
| 4.4.1 | 2024-11-25 | [48662](https://github.com/airbytehq/airbyte/pull/48662) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 4.4.0 | 2024-11-18 | [48548](https://github.com/airbytehq/airbyte/pull/48548) | Promoting release candidate 4.4.0-rc.1 to a main version. |
| 4.4.0-rc.1 | 2024-11-18 | [48472](https://github.com/airbytehq/airbyte/pull/48472) | Adds support to maintain use of legacy fields for `Contacts`, `Deals`, and `DealsArchived` streams: `hs_lifecyclestage_{stage_id}_date`, `hs_date_entered_{stage_id}`, `hs_date_exited_{stage_id}`, `hs_time_in_{stage_id}`. |
| 4.3.0 | 2024-11-15 | [44481](https://github.com/airbytehq/airbyte/pull/44481) | Add `Leads` stream |
| 4.2.26 | 2024-11-04 | [48199](https://github.com/airbytehq/airbyte/pull/48199) | Update dependencies |
| 4.2.25 | 2024-10-29 | [47028](https://github.com/airbytehq/airbyte/pull/47028) | Update dependencies |
| 4.2.24 | 2024-10-12 | [46827](https://github.com/airbytehq/airbyte/pull/46827) | Update dependencies |
| 4.2.23 | 2024-10-05 | [46494](https://github.com/airbytehq/airbyte/pull/46494) | Update dependencies |
| 4.2.22 | 2024-09-28 | [46160](https://github.com/airbytehq/airbyte/pull/46160) | Update dependencies |
| 4.2.21 | 2024-09-23 | [44899](https://github.com/airbytehq/airbyte/pull/44899) | Fix incremental search to use primary key as placeholder instead of lastModifiedDate |
| 4.2.20 | 2024-09-21 | [45753](https://github.com/airbytehq/airbyte/pull/45753) | Update dependencies |
| 4.2.19 | 2024-09-14 | [45018](https://github.com/airbytehq/airbyte/pull/45018) | Update dependencies |
| 4.2.18 | 2024-08-24 | [43762](https://github.com/airbytehq/airbyte/pull/43762) | Update dependencies |
| 4.2.17 | 2024-08-21 | [44538](https://github.com/airbytehq/airbyte/pull/44538) | Fix issue with CRM search streams when they have no `associations` |
| 4.2.16 | 2024-08-20 | [42919](https://github.com/airbytehq/airbyte/pull/42919) | Add support for Deal Splits |
| 4.2.15 | 2024-08-08 | [43381](https://github.com/airbytehq/airbyte/pull/43381) | Fix associations retrieval for Engagements streams (calls, meetings, notes, tasks, emails) in Incremental with existing state |
| 4.2.14 | 2024-07-27 | [42688](https://github.com/airbytehq/airbyte/pull/42688) | Update dependencies |
| 4.2.13 | 2024-07-20 | [42264](https://github.com/airbytehq/airbyte/pull/42264) | Update dependencies |
| 4.2.12 | 2024-07-13 | [41766](https://github.com/airbytehq/airbyte/pull/41766) | Update dependencies |
| 4.2.11 | 2024-07-10 | [41558](https://github.com/airbytehq/airbyte/pull/41558) | Update dependencies |
| 4.2.10 | 2024-07-09 | [41286](https://github.com/airbytehq/airbyte/pull/41286) | Update dependencies |
| 4.2.9 | 2024-07-08 | [41045](https://github.com/airbytehq/airbyte/pull/41045) | Use latest `CDK` version possible |
| 4.2.8 | 2024-07-06 | [40923](https://github.com/airbytehq/airbyte/pull/40923) | Update dependencies |
| 4.2.7 | 2024-06-25 | [40441](https://github.com/airbytehq/airbyte/pull/40441) | Update dependencies |
| 4.2.6 | 2024-06-22 | [40126](https://github.com/airbytehq/airbyte/pull/40126) | Update dependencies |
| 4.2.5 | 2024-06-17 | [39432](https://github.com/airbytehq/airbyte/pull/39432) | Remove references to deprecated state method |
| 4.2.4 | 2024-06-10 | [38800](https://github.com/airbytehq/airbyte/pull/38800) | Retry hubspot _parse_and_handle_errors on JSON decode errors |
| 4.2.3 | 2024-06-06 | [39314](https://github.com/airbytehq/airbyte/pull/39314) | Added missing schema types for the `Workflows` stream schema |
| 4.2.2 | 2024-06-04 | [38981](https://github.com/airbytehq/airbyte/pull/38981) | [autopull] Upgrade base image to v1.2.1 |
| 4.2.1 | 2024-05-30 | [38024](https://github.com/airbytehq/airbyte/pull/38024) | Retry when attempting to get scopes |
| 4.2.0 | 2024-05-24 | [38049](https://github.com/airbytehq/airbyte/pull/38049) | Add resumable full refresh support to `contacts_form_submissions` and `contacts_merged_audit` streams |
| 4.1.5 | 2024-05-17 | [38243](https://github.com/airbytehq/airbyte/pull/38243) | Replace AirbyteLogger with logging.Logger |
| 4.1.4 | 2024-05-16 | [38286](https://github.com/airbytehq/airbyte/pull/38286) | Added default schema normalization for the  `Tickets` stream, to ensure the data types |
| 4.1.3 | 2024-05-13 | [38128](https://github.com/airbytehq/airbyte/pull/38128) | contacts_list_memberships as semi-incremental stream |
| 4.1.2 | 2024-04-24 | [36642](https://github.com/airbytehq/airbyte/pull/36642) | Schema descriptions and CDK 0.80.0 |
| 4.1.1 | 2024-04-11 | [35945](https://github.com/airbytehq/airbyte/pull/35945) | Add integration tests |
| 4.1.0 | 2024-03-27 | [36541](https://github.com/airbytehq/airbyte/pull/36541) | Added test configuration features, fixed type hints |
| 4.0.0 | 2024-03-10 | [35662](https://github.com/airbytehq/airbyte/pull/35662) | Update `Deals Property History` and `Companies Property History` schemas |
| 3.3.0 | 2024-02-16 | [34597](https://github.com/airbytehq/airbyte/pull/34597) | Make start date not required, sync all data from default value if it's not provided |
| 3.2.0 | 2024-02-15 | [35328](https://github.com/airbytehq/airbyte/pull/35328) | Add mailingIlsListsIncluded and mailingIlsListsExcluded fields to Marketing emails stream schema |
| 3.1.1 | 2024-02-12 | [35165](https://github.com/airbytehq/airbyte/pull/35165) | Manage dependencies with Poetry. |
| 3.1.0 | 2024-02-05 | [34829](https://github.com/airbytehq/airbyte/pull/34829) | Add `Contacts Form Submissions` stream |
| 3.0.1 | 2024-01-29 | [34635](https://github.com/airbytehq/airbyte/pull/34635) | Fix pagination for `CompaniesPropertyHistory` stream |
| 3.0.0 | 2024-01-25 | [34492](https://github.com/airbytehq/airbyte/pull/34492) | Update `marketing_emails` stream schema |
| 2.0.2 | 2023-12-15 | [33844](https://github.com/airbytehq/airbyte/pull/33844) | Make property_history PK combined to support Incremental/Deduped sync type |
| 2.0.1 | 2023-12-15 | [33527](https://github.com/airbytehq/airbyte/pull/33527) | Make query string calculated correctly for PropertyHistory streams to avoid 414 HTTP Errors |
| 2.0.0 | 2023-12-08 | [33266](https://github.com/airbytehq/airbyte/pull/33266) | Add ContactsPropertyHistory, CompaniesPropertyHistory, DealsPropertyHistory streams |
| 1.9.0 | 2023-12-04 | [33042](https://github.com/airbytehq/airbyte/pull/33042) | Add Web Analytics streams |
| 1.8.0 | 2023-11-23 | [32778](https://github.com/airbytehq/airbyte/pull/32778) | Extend `PropertyHistory` stream to support incremental sync |
| 1.7.0 | 2023-11-01 | [32035](https://github.com/airbytehq/airbyte/pull/32035) | Extend the `Forms` stream schema |
| 1.6.1 | 2023-10-20 | [31644](https://github.com/airbytehq/airbyte/pull/31644) | Base image migration: remove Dockerfile and use the python-connector-base image |
| 1.6.0 | 2023-10-19 | [31606](https://github.com/airbytehq/airbyte/pull/31606) | Add new field `aifeatures` to the `marketing emails` stream schema |
| 1.5.1 | 2023-10-04 | [31050](https://github.com/airbytehq/airbyte/pull/31050) | Add type transformer for `Engagements` stream |
| 1.5.0 | 2023-09-11 | [30322](https://github.com/airbytehq/airbyte/pull/30322) | Unnest stream schemas |
| 1.4.1 | 2023-08-22 | [29715](https://github.com/airbytehq/airbyte/pull/29715) | Fix python package configuration stream |
| 1.4.0 | 2023-08-11 | [29249](https://github.com/airbytehq/airbyte/pull/29249) | Add `OwnersArchived` stream |
| 1.3.3 | 2023-08-10 | [29248](https://github.com/airbytehq/airbyte/pull/29248) | Specify `threadId` in `engagements` stream to type string |
| 1.3.2 | 2023-08-10 | [29326](https://github.com/airbytehq/airbyte/pull/29326) | Add primary keys to streams `ContactLists` and `PropertyHistory` |
| 1.3.1 | 2023-08-08 | [29211](https://github.com/airbytehq/airbyte/pull/29211) | Handle 400 and 403 errors without interruption of the sync |
| 1.3.0 | 2023-08-01 | [28909](https://github.com/airbytehq/airbyte/pull/28909) | Add handling of source connection errors |
| 1.2.0 | 2023-07-27 | [27091](https://github.com/airbytehq/airbyte/pull/27091) | Add new stream `ContactsMergedAudit` |
| 1.1.2 | 2023-07-27 | [28558](https://github.com/airbytehq/airbyte/pull/28558) | Improve error messages during connector setup |
| 1.1.1 | 2023-07-25 | [28705](https://github.com/airbytehq/airbyte/pull/28705) | Fix retry handler for token expired error |
| 1.1.0 | 2023-07-18 | [28349](https://github.com/airbytehq/airbyte/pull/28349) | Add unexpected fields in schemas of streams `email_events`, `email_subscriptions`, `engagements`, `campaigns` |
| 1.0.1 | 2023-06-23 | [27658](https://github.com/airbytehq/airbyte/pull/27658) | Use fully qualified name to retrieve custom objects |
| 1.0.0 | 2023-06-08 | [27161](https://github.com/airbytehq/airbyte/pull/27161) | Fix increment sync for engagements stream, 'Recent' API is used for recent syncs of last recent 30 days and less than 10k records, otherwise full sync if performed by 'All' API |
| 0.9.0 | 2023-06-26 | [27726](https://github.com/airbytehq/airbyte/pull/27726) | License Update: Elv2 |
| 0.8.4 | 2023-05-17 | [26082](https://github.com/airbytehq/airbyte/pull/26082) | Fixed bug with wrong parsing of boolean encoded like "false" parsed as True |
| 0.8.3 | 2023-05-31 | [26831](https://github.com/airbytehq/airbyte/pull/26831) | Remove authSpecification from connector specification in favour of advancedAuth |
| 0.8.2 | 2023-05-16 | [26418](https://github.com/airbytehq/airbyte/pull/26418) | Add custom availability strategy which catches permission errors from parent streams |
| 0.8.1 | 2023-05-29 | [26719](https://github.com/airbytehq/airbyte/pull/26719) | Handle issue when `state` value is literally `"" (empty str)` |
| 0.8.0 | 2023-04-10 | [16032](https://github.com/airbytehq/airbyte/pull/16032) | Add new stream `Custom Object` |
| 0.7.0 | 2023-04-10 | [24450](https://github.com/airbytehq/airbyte/pull/24450) | Add new stream `Goals` |
| 0.6.2 | 2023-04-28 | [25667](https://github.com/airbytehq/airbyte/pull/25667) | Fix bug with `Invalid Date` like `2000-00-00T00:00:00Z` while settip up the connector |
| 0.6.1 | 2023-04-10 | [21423](https://github.com/airbytehq/airbyte/pull/21423) | Update scope for `DealPipelines` stream to only `crm.objects.contacts.read` |
| 0.6.0 | 2023-04-07 | [24980](https://github.com/airbytehq/airbyte/pull/24980) | Add new stream `DealsArchived` |
| 0.5.2 | 2023-04-07 | [24915](https://github.com/airbytehq/airbyte/pull/24915) | Fix field key parsing (replace whitespace with uderscore) |
| 0.5.1 | 2023-04-05 | [22982](https://github.com/airbytehq/airbyte/pull/22982) | Specified date formatting in specification |
| 0.5.0 | 2023-03-30 | [24711](https://github.com/airbytehq/airbyte/pull/24711) | Add incremental sync support for `campaigns`, `deal_pipelines`, `ticket_pipelines`, `forms`, `form_submissions`, `form_submissions`, `workflows`, `owners` |
| 0.4.0 | 2023-03-31 | [22910](https://github.com/airbytehq/airbyte/pull/22910) | Add `email_subscriptions` stream |
| 0.3.4 | 2023-03-28 | [24641](https://github.com/airbytehq/airbyte/pull/24641) | Convert to int only numeric values |
| 0.3.3 | 2023-03-27 | [24591](https://github.com/airbytehq/airbyte/pull/24591) | Fix pagination for `marketing emails` stream |
| 0.3.2 | 2023-02-07 | [22479](https://github.com/airbytehq/airbyte/pull/22479) | Turn on default HttpAvailabilityStrategy |
| 0.3.1 | 2023-01-27 | [22009](https://github.com/airbytehq/airbyte/pull/22009) | Set `AvailabilityStrategy` for streams explicitly to `None` |
| 0.3.0 | 2022-10-27 | [18546](https://github.com/airbytehq/airbyte/pull/18546) | Sunsetting API Key authentication. `Quotes` stream is no longer available |
| 0.2.2 | 2022-10-03 | [16914](https://github.com/airbytehq/airbyte/pull/16914) | Fix 403 forbidden error validation |
| 0.2.1 | 2022-09-26 | [17120](https://github.com/airbytehq/airbyte/pull/17120) | Migrate to per-stream state. |
| 0.2.0 | 2022-09-13 | [16632](https://github.com/airbytehq/airbyte/pull/16632) | Remove Feedback Submissions stream as the one using unstable (beta) API. |
| 0.1.83 | 2022-09-01 | [16214](https://github.com/airbytehq/airbyte/pull/16214) | Update Tickets, fix missing properties and change how state is updated. |
| 0.1.82 | 2022-08-18 | [15110](https://github.com/airbytehq/airbyte/pull/15110) | Check if it has a state on search streams before first sync |
| 0.1.81 | 2022-08-05 | [15354](https://github.com/airbytehq/airbyte/pull/15354) | Fix `Deals` stream schema |
| 0.1.80 | 2022-08-01 | [15156](https://github.com/airbytehq/airbyte/pull/15156) | Fix 401 error while retrieving associations using OAuth |
| 0.1.79 | 2022-07-28 | [15144](https://github.com/airbytehq/airbyte/pull/15144) | Revert v0.1.78 due to permission issues |
| 0.1.78 | 2022-07-28 | [15099](https://github.com/airbytehq/airbyte/pull/15099) | Fix to fetch associations when using incremental mode |
| 0.1.77 | 2022-07-26 | [15035](https://github.com/airbytehq/airbyte/pull/15035) | Make PropertyHistory stream read historic data not limited to 30 days |
| 0.1.76 | 2022-07-25 | [14999](https://github.com/airbytehq/airbyte/pull/14999) | Partially revert changes made in v0.1.75 |
| 0.1.75 | 2022-07-18 | [14744](https://github.com/airbytehq/airbyte/pull/14744) | Remove override of private CDK method |
| 0.1.74 | 2022-07-25 | [14412](https://github.com/airbytehq/airbyte/pull/14412) | Add private app authentication |
| 0.1.73 | 2022-07-13 | [14666](https://github.com/airbytehq/airbyte/pull/14666) | Decrease number of http requests made, disable Incremental mode for PropertyHistory stream |
| 0.1.72 | 2022-06-24 | [14054](https://github.com/airbytehq/airbyte/pull/14054) | Extended error logging |
| 0.1.71 | 2022-06-24 | [14102](https://github.com/airbytehq/airbyte/pull/14102) | Removed legacy `AirbyteSentry` dependency from the code |
| 0.1.70 | 2022-06-16 | [13837](https://github.com/airbytehq/airbyte/pull/13837) | Fix the missing data in CRM streams issue |
| 0.1.69 | 2022-06-10 | [13691](https://github.com/airbytehq/airbyte/pull/13691) | Fix the `URI Too Long` issue |
| 0.1.68 | 2022-06-08 | [13596](https://github.com/airbytehq/airbyte/pull/13596) | Fix for the `property_history` which did not emit records |
| 0.1.67 | 2022-06-07 | [13566](https://github.com/airbytehq/airbyte/pull/13566) | Report which scopes are missing to the user |
| 0.1.66 | 2022-06-05 | [13475](https://github.com/airbytehq/airbyte/pull/13475) | Scope `crm.objects.feedback_submissions.read` added for `feedback_submissions` stream |
| 0.1.65 | 2022-06-03 | [13455](https://github.com/airbytehq/airbyte/pull/13455) | Discover only returns streams for which required scopes were granted |
| 0.1.64 | 2022-06-03 | [13218](https://github.com/airbytehq/airbyte/pull/13218) | Transform `contact_lists` data to comply with schema |
| 0.1.63 | 2022-06-02 | [13320](https://github.com/airbytehq/airbyte/pull/13320) | Fix connector incremental state handling |
| 0.1.62 | 2022-06-01 | [13383](https://github.com/airbytehq/airbyte/pull/13383) | Add `line items` to `deals` stream |
| 0.1.61 | 2022-05-25 | [13381](https://github.com/airbytehq/airbyte/pull/13381) | Requests scopes as optional instead of required |
| 0.1.60 | 2022-05-25 | [13159](https://github.com/airbytehq/airbyte/pull/13159) | Use RFC3339 datetime |
| 0.1.59 | 2022-05-10 | [12711](https://github.com/airbytehq/airbyte/pull/12711) | Ensure oauth2.0 token has all needed scopes in "check" command |
| 0.1.58 | 2022-05-04 | [12482](https://github.com/airbytehq/airbyte/pull/12482) | Update input configuration copy |
| 0.1.57 | 2022-05-04 | [12198](https://github.com/airbytehq/airbyte/pull/12198) | Add deals associations for quotes |
| 0.1.56 | 2022-05-02 | [12515](https://github.com/airbytehq/airbyte/pull/12515) | Extra logs for troubleshooting 403 errors |
| 0.1.55 | 2022-04-28 | [12424](https://github.com/airbytehq/airbyte/pull/12424) | Correct schema for ticket_pipeline stream |
| 0.1.54 | 2022-04-28 | [12335](https://github.com/airbytehq/airbyte/pull/12335) | Mock time slep in unit test s |
| 0.1.53 | 2022-04-20 | [12230](https://github.com/airbytehq/airbyte/pull/12230) | Change spec json to yaml format |
| 0.1.52 | 2022-03-25 | [11423](https://github.com/airbytehq/airbyte/pull/11423) | Add tickets associations to engagements streams |
| 0.1.51 | 2022-03-24 | [11321](https://github.com/airbytehq/airbyte/pull/11321) | Fix updated at field non exists issue |
| 0.1.50 | 2022-03-22 | [11266](https://github.com/airbytehq/airbyte/pull/11266) | Fix Engagements Stream Pagination |
| 0.1.49 | 2022-03-17 | [11218](https://github.com/airbytehq/airbyte/pull/11218) | Anchor hyperlink in input configuration |
| 0.1.48 | 2022-03-16 | [11105](https://github.com/airbytehq/airbyte/pull/11105) | Fix float numbers, upd docs |
| 0.1.47 | 2022-03-15 | [11121](https://github.com/airbytehq/airbyte/pull/11121) | Add partition keys where appropriate |
| 0.1.46 | 2022-03-14 | [10700](https://github.com/airbytehq/airbyte/pull/10700) | Handle 10k+ records reading in Hubspot streams |
| 0.1.45 | 2022-03-04 | [10707](https://github.com/airbytehq/airbyte/pull/10707) | Remove stage history from deals stream to increase efficiency |
| 0.1.44 | 2022-02-24 | [9027](https://github.com/airbytehq/airbyte/pull/9027) | Add associations companies to deals, ticket and contact stream |
| 0.1.43 | 2022-02-24 | [10576](https://github.com/airbytehq/airbyte/pull/10576) | Cast timestamp to date/datetime |
| 0.1.42 | 2022-02-22 | [10492](https://github.com/airbytehq/airbyte/pull/10492) | Add `date-time` format to datetime fields |
| 0.1.41 | 2022-02-21 | [10177](https://github.com/airbytehq/airbyte/pull/10177) | Migrate to CDK |
| 0.1.40 | 2022-02-10 | [10142](https://github.com/airbytehq/airbyte/pull/10142) | Add associations to ticket stream |
| 0.1.39 | 2022-02-10 | [10055](https://github.com/airbytehq/airbyte/pull/10055) | Bug fix: reading not initialized stream |
| 0.1.38 | 2022-02-03 | [9786](https://github.com/airbytehq/airbyte/pull/9786) | Add new streams for engagements(calls, emails, meetings, notes and tasks) |
| 0.1.37 | 2022-01-27 | [9555](https://github.com/airbytehq/airbyte/pull/9555) | Getting form_submission for all forms |
| 0.1.36 | 2022-01-22 | [7784](https://github.com/airbytehq/airbyte/pull/7784) | Add Property History Stream |
| 0.1.35 | 2021-12-24 | [9081](https://github.com/airbytehq/airbyte/pull/9081) | Add Feedback Submissions stream and update Ticket Pipelines stream |
| 0.1.34 | 2022-01-20 | [9641](https://github.com/airbytehq/airbyte/pull/9641) | Add more fields for `email_events` stream |
| 0.1.33 | 2022-01-14 | [8887](https://github.com/airbytehq/airbyte/pull/8887) | More efficient support for incremental updates on Companies, Contact, Deals and Engagement streams |
| 0.1.32 | 2022-01-13 | [8011](https://github.com/airbytehq/airbyte/pull/8011) | Add new stream form_submissions |
| 0.1.31 | 2022-01-11 | [9385](https://github.com/airbytehq/airbyte/pull/9385) | Remove auto-generated `properties` from `Engagements` stream |
| 0.1.30 | 2021-01-10 | [9129](https://github.com/airbytehq/airbyte/pull/9129) | Created Contacts list memberships streams |
| 0.1.29 | 2021-12-17 | [8699](https://github.com/airbytehq/airbyte/pull/8699) | Add incremental sync support for `companies`, `contact_lists`, `contacts`, `deals`, `line_items`, `products`, `quotes`, `tickets` streams |
| 0.1.28 | 2021-12-15 | [8429](https://github.com/airbytehq/airbyte/pull/8429) | Update fields and descriptions |
| 0.1.27 | 2021-12-09 | [8658](https://github.com/airbytehq/airbyte/pull/8658) | Fix config backward compatibility issue by allowing additional properties in the spec |
| 0.1.26 | 2021-11-30 | [8329](https://github.com/airbytehq/airbyte/pull/8329) | Remove 'skip_dynamic_fields' config param |
| 0.1.25 | 2021-11-23 | [8216](https://github.com/airbytehq/airbyte/pull/8216) | Add skip dynamic fields for testing only |
| 0.1.24 | 2021-11-09 | [7683](https://github.com/airbytehq/airbyte/pull/7683) | Fix name issue 'Hubspot' -> 'HubSpot' |
| 0.1.23 | 2021-11-08 | [7730](https://github.com/airbytehq/airbyte/pull/7730) | Fix OAuth flow schema |
| 0.1.22 | 2021-11-03 | [7562](https://github.com/airbytehq/airbyte/pull/7562) | Migrate Hubspot source to CDK structure |
| 0.1.21 | 2021-10-27 | [7405](https://github.com/airbytehq/airbyte/pull/7405) | Change of package `import` from `urllib` to `urllib.parse` |
| 0.1.20 | 2021-10-26 | [7393](https://github.com/airbytehq/airbyte/pull/7393) | Hotfix for `split_properties` function, add the length of separator symbol `,`(`%2C` in HTTP format) to the checking of the summary URL length |
| 0.1.19 | 2021-10-26 | [6954](https://github.com/airbytehq/airbyte/pull/6954) | Fix issue with getting `414` HTTP error for streams |
| 0.1.18 | 2021-10-18 | [5840](https://github.com/airbytehq/airbyte/pull/5840) | Add new marketing emails (with statistics) stream |
| 0.1.17 | 2021-10-14 | [6995](https://github.com/airbytehq/airbyte/pull/6995) | Update `discover` method: disable `quotes` stream when using OAuth config |
| 0.1.16 | 2021-09-27 | [6465](https://github.com/airbytehq/airbyte/pull/6465) | Implement OAuth support. Use CDK authenticator instead of connector specific authenticator |
| 0.1.15 | 2021-09-23 | [6374](https://github.com/airbytehq/airbyte/pull/6374) | Use correct schema for `owners` stream |
| 0.1.14 | 2021-09-08 | [5693](https://github.com/airbytehq/airbyte/pull/5693) | Include deal_to_contact association when pulling deal stream and include contact ID in contact stream |
| 0.1.13 | 2021-09-08 | [5834](https://github.com/airbytehq/airbyte/pull/5834) | Fix array fields without items property in schema |
| 0.1.12 | 2021-09-02 | [5798](https://github.com/airbytehq/airbyte/pull/5798) | Treat empty string values as None for field with format to fix normalization errors |
| 0.1.11 | 2021-08-26 | [5685](https://github.com/airbytehq/airbyte/pull/5685) | Remove all date-time format from schemas |
| 0.1.10 | 2021-08-17 | [5463](https://github.com/airbytehq/airbyte/pull/5463) | Fix fail on reading stream using `API Key` without required permissions |
| 0.1.9 | 2021-08-11 | [5334](https://github.com/airbytehq/airbyte/pull/5334) | Fix empty strings inside float datatype |
| 0.1.8 | 2021-08-06 | [5250](https://github.com/airbytehq/airbyte/pull/5250) | Fix issue with printing exceptions |
| 0.1.7 | 2021-07-27 | [4913](https://github.com/airbytehq/airbyte/pull/4913) | Update fields schema |

</details>

</HideInUI>
