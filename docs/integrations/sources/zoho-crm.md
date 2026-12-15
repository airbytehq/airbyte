# Zoho CRM

## Sync overview

The Zoho CRM source supports Full Refresh and Incremental syncs. It reads data through version 2 of the [Zoho CRM REST API](https://www.zoho.com/crm/developer/docs/api/v2/modules-api.html).

### Output schema

The connector syncs:

- Standard modules in your Zoho CRM account
- Custom modules you added to your account
- Custom fields in both standard and custom modules

There's no fixed list of streams. During discovery, the connector calls the [Modules API](https://www.zoho.com/crm/developer/docs/api/v2/modules-api.html) to list your modules, then the [Modules Metadata API](https://www.zoho.com/crm/developer/docs/api/v2/module-meta.html) and [Fields Metadata API](https://www.zoho.com/crm/developer/docs/api/v2/field-meta.html) to build a schema for each one. Discovery usually takes 10 to 30 seconds.

A module appears as a stream only if the Zoho CRM API returns module and field metadata for it. Some modules aren't available because of your Zoho CRM edition or because your OAuth token lacks the scope for them. For details, see [Scopes](https://www.zoho.com/crm/developer/docs/api/v2/scopes.html) in the Zoho CRM documentation.

### Data type mapping

| Integration Type      | Airbyte Type | Notes                     |
| :-------------------- | :----------- | :------------------------ |
| `boolean`             | `boolean`    |                           |
| `double`              | `number`     |                           |
| `currency`            | `number`     |                           |
| `integer`             | `integer`    |                           |
| `profileimage`        | `string`     |                           |
| `picklist`            | `string`     |                           |
| `textarea`            | `string`     |                           |
| `website`             | `string`     | format: uri               |
| `date`                | `string`     | format: date              |
| `datetime`            | `string`     | format: date-time         |
| `text`                | `string`     |                           |
| `phone`               | `string`     |                           |
| `bigint`              | `string`     | airbyte_type: big_integer |
| `event_reminder`      | `string`     |                           |
| `email`               | `string`     | format: email             |
| `autonumber`          | `string`     | airbyte_type: big_integer |
| `jsonarray`           | `array`      |                           |
| `jsonobject`          | `object`     |                           |
| `multiselectpicklist` | `array`      |                           |
| `lookup`              | `object`     |                           |
| `ownerlookup`         | `object`     |                           |
| `RRULE`               | `object`     |                           |
| `ALARM`               | `object`     |                           |

Any other data type not listed in the table above will be treated as `string`.

Picklist and multi-select picklist fields aren't restricted to the values currently defined in Zoho CRM. When you remove a value from a picklist, Zoho CRM keeps it on existing records, so the connector syncs whatever value the record holds.

Auto-number fields are the one exception to that table: when the field has a prefix or suffix configured in Zoho CRM, its values are plain strings such as `INV-1042`, so the connector drops the `big_integer` type and syncs them as strings.

### Features

| Feature                                   | Supported? \(Yes/No\) |
| :---------------------------------------- | :-------------------- |
| Full Refresh Overwrite Sync               | Yes                   |
| Full Refresh Append Sync                  | Yes                   |
| Incremental - Append Sync                 | Yes                   |
| Incremental - Append + Deduplication Sync | Yes                   |
| Namespaces                                | No                    |

### Incremental syncs

Every stream supports incremental syncs. The connector resolves the cursor field separately for each module, using the first of these fields that the module's field metadata exposes:

1. `Modified_Time`
2. `Action_Performed_Time`
3. `Created_Time`

Most modules use `Modified_Time`. Modules that don't expose it, such as `Actions_Performed`, use `Action_Performed_Time` instead. Because the cursor field varies by module, each stream stores its state under its own cursor field name.

To read only changed records, the connector sends the stored cursor value in the `If-Modified-Since` request header, advanced by one second so the last record of the previous sync isn't read again. Zoho CRM returns `304 Not Modified` when nothing changed, which the connector treats as an empty page. If a record has no value in the cursor field, the connector emits the record but doesn't advance the stream's state.

Every stream schema includes `id` and `Modified_Time`, even for modules that don't have a `Modified_Time` field. For those modules the column is always null, and the module's real cursor field carries the timestamp.

`id` and `Modified_Time` are the only fields that stream schemas mark as required. Fields that Zoho CRM marks as mandatory in its field metadata aren't required in the stream schemas, so records that leave them empty still match the schema.

#### Start date

**Start Date** is optional and sets how far back the first incremental sync reads. If you leave it empty, the connector reads from `1970-01-01T00:00:00+00:00`. Use an ISO 8601 value, with or without a time and UTC offset: `2024-01-01`, `2024-01-01 13:00:00`, `2024-01-01T13:00:00-07:00`, and `2024-01-01T13:00:00Z` are all accepted.

Connector versions earlier than 0.1.4 can't parse UTC timestamps that end in `Z`, and fail the sync with `Invalid isoformat string`. Upgrade to 0.1.4 or later if your start date or saved cursor value uses that format.

### Converted leads

The Zoho CRM API leaves converted leads out of the records it returns for the Leads module unless the request asks for them. The **Converted Leads** setting controls which leads the Leads stream syncs:

| Value   | Leads synced                           |
| :------ | :------------------------------------- |
| `false` | Only leads that haven't been converted |
| `true`  | Only converted leads                   |
| `both`  | All leads, converted or not            |

If you leave the setting empty, the connector doesn't send the filter, and Zoho CRM falls back to its own default of returning only leads that haven't been converted. The setting doesn't affect any other stream.

With `false` or an empty setting, a lead stops appearing in the API results once it's converted, so incremental syncs keep the last version synced before the conversion in your destination.

Changing the setting doesn't move the Leads stream's saved cursor, so the next incremental sync still reads only leads modified after it. To sync the older leads that the previous setting excluded, refresh the Leads stream after you change the setting.

## List of Supported Environments for Zoho CRM

### Production

| Environment | Base URL                |
| :---------- | :---------------------- |
| US          | https://zohoapis.com    |
| AU          | https://zohoapis.com.au |
| EU          | https://zohoapis.eu     |
| IN          | https://zohoapis.in     |
| CN          | https://zohoapis.com.cn |
| JP          | https://zohoapis.jp     |

### Sandbox

| Environment | Endpoint                        |
| :---------- | :------------------------------ |
| US          | https://sandbox.zohoapis.com    |
| AU          | https://sandbox.zohoapis.com.au |
| EU          | https://sandbox.zohoapis.eu     |
| IN          | https://sandbox.zohoapis.in     |
| CN          | https://sandbox.zohoapis.com.cn |
| JP          | https://sandbox.zohoapis.jp     |

### Developer

| Environment | Endpoint                          |
| :---------- | :-------------------------------- |
| US          | https://developer.zohoapis.com    |
| AU          | https://developer.zohoapis.com.au |
| EU          | https://developer.zohoapis.eu     |
| IN          | https://developer.zohoapis.in     |
| CN          | https://developer.zohoapis.com.cn |
| JP          | https://developer.zohoapis.jp     |

For more information about available environments, please visit [this page](https://www.zoho.com/crm/developer/sandbox.html?src=dev-hub)

### Performance considerations

Zoho CRM API calls consume credits, and each Zoho CRM edition has a credit limit in a 24-hour rolling window. Discovery is more expensive than it looks: the connector makes one call to list your modules, then two metadata calls per module (module metadata and field metadata). Take this into account when you set sync frequency. For the credit cost of each call, see [API limits](https://www.zoho.com/crm/developer/docs/api/v2/api-limits.html) in the Zoho CRM documentation.

When a request for records returns HTTP `429 Too Many Requests` or a `5xx` server error, the connector retries it before failing the sync.

The connector detects your **Zoho CRM Edition** automatically from the Zoho organization API (`/crm/v2/org`), which requires the `ZohoCRM.org.READ` scope. The detected edition controls how many metadata requests the connector makes in parallel while it builds the list of streams:

| Edition      | Parallel requests |
| :----------- | :---------------- |
| Free         | 5                 |
| Standard     | 10                |
| Professional | 15                |
| Enterprise   | 20                |
| Ultimate     | 25                |

If the connector can't detect your edition, it falls back to a concurrency limit of 5 (the Free tier) and logs a warning that explains why. Common causes:

- Your refresh token doesn't include the `ZohoCRM.org.READ` scope. Sources authenticated through Airbyte Cloud with connector version 0.2.0 didn't request this scope, so they fall into this group until you re-authenticate.
- Zoho reports an edition name that isn't one of the five in the table. The warning includes the name Zoho returned.

To skip detection, set **Max Concurrent Requests** to the number of parallel requests you want. Use this to raise the limit without re-authenticating, to match the limit Zoho lists for your plan in its [API limits](https://www.zoho.com/crm/developer/docs/api/v2/api-limits.html) table, or to throttle the connector when other integrations share the same Zoho API credits. A value higher than your account's concurrency limit can push the connector past what Zoho allows during discovery.

### Note about using the Zoho Developer Environment

The Zoho Developer environment API is inconsistent with production environment API. It contains about half of the modules supported in the production environment. Keep this in mind when pulling data from the Developer environment.

## Setup guide

There are two ways to authenticate, depending on where you run Airbyte. In both cases you also fill in these fields:

| Field                   | Required | Notes                                                                                      |
| :---------------------- | :------- | :----------------------------------------------------------------------------------------- |
| Data Center Location    | Yes      | The region that hosts your Zoho CRM account: `US`, `AU`, `EU`, `IN`, `CN`, or `JP`         |
| Environment             | Yes      | `Production`, `Developer`, or `Sandbox`                                                    |
| Start Date              | No       | See [Start date](#start-date)                                                              |
| Max Concurrent Requests | No       | Overrides edition detection. See [Performance considerations](#performance-considerations) |
| Converted Leads         | No       | Which leads the Leads stream syncs. See [Converted leads](#converted-leads)                |

### Airbyte Cloud: sign in with Zoho

1. Select your **Data Center Location** first. Zoho runs a separate accounts server per data center, and the sign-in flow uses the one for the region you pick.
2. Select **Authenticate your Zoho CRM account** and sign in. Airbyte requests these read-only scopes:
   - `ZohoCRM.settings.modules.READ` and `ZohoCRM.settings.fields.READ`, to list your modules and their fields
   - `ZohoCRM.modules.READ` and `ZohoCRM.modules.custom.READ`, to read records from standard and custom modules
   - `ZohoCRM.org.READ`, to detect your Zoho CRM edition and set the request concurrency
3. Fill in the remaining fields and select **Set up source**.

The flow stores only the refresh token in your source. The client ID and secret belong to Airbyte's Zoho app.

### Airbyte Open Source

Create a Zoho API client and generate a refresh token yourself, then enter the **Client ID**, **Client Secret** and **Refresh Token** in the source.

#### Get Client ID, Client Secret, and Grant Token

1. Log into https://api-console.zoho.com/
2. Choose client
3. Enter the scopes the refresh and access tokens cover. The connector reads module and field metadata, reads records from each module, and detects the edition from the organization API, so grant `ZohoCRM.settings.modules.READ`, `ZohoCRM.settings.fields.READ`, `ZohoCRM.modules.READ`, `ZohoCRM.modules.custom.READ`, and `ZohoCRM.org.READ` (or `ZohoCRM.modules.ALL` if you prefer a single module scope for records). **Make sure the scope covers every module you want to sync.** If the token lacks metadata access for a module, that module doesn't appear as a stream; if it lacks record access, the stream appears but the sync fails when it tries to read data.
4. Enter grant token's lifetime and description, click "Create".
5. Copy Grant token, close the popup and copy Client ID and Client Secret on the "Client Secret" tab.

#### Create Refresh Token

For generating the refresh token, please refer to [this page](https://www.zoho.com/crm/developer/docs/api/v2/access-refresh.html).
Make sure to complete the auth flow quickly, as the initial token granted by Zoho CRM is only live for a few minutes before it can no longer be used to generate a refresh token.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Pull Request | Subject |
| :------ | :--------- | :------------------------------------------------------- | :---------------------------------------------------------------------------------------------------------------------------------------- |
| 0.5.0 | 2026-12-14 | [TBD](https://github.com/airbytehq/airbyte/pull/TBD) | Add optional `converted_leads` setting (`false`, `true`, or `both`) to choose whether the Leads stream syncs converted leads |
| 0.4.1 | 2026-11-10 | [91774](https://github.com/airbytehq/airbyte/pull/91774) | Update dependencies |
| 0.4.0 | 2026-11-03 | [90861](https://github.com/airbytehq/airbyte/pull/90861) | Upgrade to Python 3.13 base image and airbyte-cdk 7; stop marking Zoho mandatory fields as required in stream schemas |
| 0.3.8 | 2026-11-03 | [90811](https://github.com/airbytehq/airbyte/pull/90811) | Update dependencies |
| 0.3.7 | 2026-11-02 | [88944](https://github.com/airbytehq/airbyte/pull/88944) | Stop declaring picklist values as a closed `enum` in stream schemas, as records keep values removed from a picklist |
| 0.3.6 | 2026-10-27 | [90099](https://github.com/airbytehq/airbyte/pull/90099) | Update dependencies |
| 0.3.5 | 2026-10-20 | [89462](https://github.com/airbytehq/airbyte/pull/89462) | Update dependencies |
| 0.3.4 | 2026-10-13 | [88877](https://github.com/airbytehq/airbyte/pull/88877) | Update dependencies |
| 0.3.3 | 2026-10-06 | [88089](https://github.com/airbytehq/airbyte/pull/88089) | Update dependencies |
| 0.3.2 | 2026-09-29 | [87414](https://github.com/airbytehq/airbyte/pull/87414) | Update dependencies |
| 0.3.1 | 2026-09-22 | [86874](https://github.com/airbytehq/airbyte/pull/86874) | Update dependencies |
| 0.3.0 | 2026-09-21 | [86491](https://github.com/airbytehq/airbyte/pull/86491) | Auto-detect Zoho CRM edition from the organization API instead of the `edition` config field (defaulting to a concurrency limit of 5 when detection fails); add optional `max_concurrent_requests` override |
| 0.2.0 | 2026-09-16 | [85833](https://github.com/airbytehq/airbyte/pull/85833) | Add `advanced_auth` with declarative OAuth (data-center-aware consent and token URLs) requesting Zoho's documented read scopes; document the OAuth and manual setup paths |
| 0.1.6 | 2026-09-15 | [86301](https://github.com/airbytehq/airbyte/pull/86301) | Update dependencies |
| 0.1.5 | 2026-08-25 | [79062](https://github.com/airbytehq/airbyte/pull/79062) | Update dependencies |
| 0.1.4 | 2026-08-24 | [80278](https://github.com/airbytehq/airbyte/pull/80278) | Fix incremental sync: tolerate `Z`-suffixed (UTC) cursor values and resolve cursor field per module instead of hardcoding `Modified_Time` |
| 0.1.3 | 2025-02-05 | [42864](https://github.com/airbytehq/airbyte/pull/42864) | Migrate to Poetry |
| 0.1.2 | 2023-03-19 | [23906](https://github.com/airbytehq/airbyte/pull/23906) | added support for the latest CDK, fixed SAT |
| 0.1.1 | 2023-03-15 | [24034](https://github.com/airbytehq/airbyte/pull/24034) | Set airbyte type to string for zoho autonumbers when they include prefix or suffix |
| 0.1.0 | 2022-04-06 | [11193](https://github.com/airbytehq/airbyte/pull/11193) | Initial release |

</details>
