---
description: 'This connector extracts "collections" from Webflow'
---

# Webflow

Webflow is a CMS system that is used for publishing websites and blogs. This connector returns data that is made available by [Webflow APIs](https://developers.webflow.com/).

Webflow uses [Collections](https://developers.webflow.com/data/reference/cms) to store different kinds of information. A collection can be "Blog Posts", or "Blog Authors", etc. Collection names are not pre-defined, the number of collections is not known in advance, and the schema for each collection may be different.

This connector dynamically figures out which collections are available, creates the schema for each collection based on data extracted from Webflow, and creates an [Airbyte Stream](https://docs.airbyte.com/connector-development/cdk-python/full-refresh-stream/) for each collection.

## Webflow credentials

The connector uses the [Webflow Data API v2](https://developers.webflow.com/data/reference). It needs an API token and the ID of your site.

### Create an API token

Create a [site token](https://developers.webflow.com/data/reference/authentication/site-token) for the Data API v2. Only a site administrator can create one. Legacy v1 tokens don't work.

1. In Webflow, open the settings of your site.
2. Select **Apps & integrations**, then go to the **API access** section.
3. Select **Generate API token** and enter a name.
4. Set the **CMS** permission to **Read**. To find your site ID with the API, as described in the next section, also set the **Sites** permission to **Read**.
5. Select **Generate token**, then copy the token.

A site token gives access to one site. Create a token and an Airbyte source for each site that you want to sync. Webflow expires a token that isn't used for 365 days.

### Find your site ID

List the sites that the token can access. This request needs the **Sites: Read** permission:

```bash
curl https://api.webflow.com/v2/sites \
  -H "Authorization: Bearer <your API token>"
```

The site ID is the `id` value in the response:

```json
{
  "sites": [
    {
      "id": "<your site ID>",
      "displayName": "Airbyte",
      "shortName": "airbyte-dev"
    }
  ]
}
```

Enter the site ID in **Site id** and the token in **API token** when you set up the Webflow source in Airbyte.

## Supported sync modes

The connector supports full refresh syncs only. Each sync reads all items of the selected collections.

## Streams

The connector creates one stream for each collection of the site. The stream has the name of the collection. The streams contain all items of the collection, including drafts and archived items. The primary key is `id`.

If your site has more than one locale, the streams contain the items of the primary locale only.

Each record has these fields:

| Field | Type | Description |
| :--- | :--- | :--- |
| `id` | String | ID of the item |
| `cmsLocaleId` | String | ID of the locale of the item |
| `createdOn` | Timestamp | Time when the item was created |
| `lastUpdated` | Timestamp | Time of the last change to the item |
| `lastPublished` | Timestamp | Time when the item was last published |
| `isArchived` | Boolean | Whether the item is archived |
| `isDraft` | Boolean | Whether the item is a draft |
| `fieldData` | Object | The fields of the collection, including `name` and `slug` |

The connector declares the type of each field in `fieldData` from its [Webflow field type](https://developers.webflow.com/data/reference/field-types-item-values):

| Webflow type | Airbyte type |
| :--- | :--- |
| `Color`, `Email`, `Link`, `Option`, `Phone`, `PlainText`, `Reference`, `RichText`, `VideoLink` | String |
| `DateTime` | Timestamp |
| `Number` | Number |
| `Switch` | Boolean |
| `File`, `Image` | Object |
| `MultiImage` | Array of objects |
| `MultiReference` | Array of strings |

`Option` fields contain the ID of the option. `Reference` and `MultiReference` fields contain the IDs of the referenced items. If a field has any other type, the records contain its value, but the schema doesn't declare the field.

## Performance considerations

Webflow [limits the number of requests per minute](https://developers.webflow.com/data/reference/rate-limits). When a sync reaches the limit, the connector waits until the limit resets, then continues.

## Related tutorial

If you are interested in learning more about the Webflow API and implementation details of this connector, you may wish to consult the [tutorial about how to build a connector to extract data from the Webflow API](https://airbyte.com/tutorials/extract-data-from-the-webflow-api).

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                                |
| :------ | :--------- | :------------------------------------------------------- | :--------------------------------------------------------------------- |
| 1.0.0 | 2026-12-16 | [00000](https://github.com/airbytehq/airbyte/pull/00000) | Migrate to the Webflow Data API v2. This is a breaking change, see the [migration guide](https://docs.airbyte.com/integrations/sources/webflow-migrations#upgrading-to-100) |
| 0.1.47 | 2026-12-15 | [89532](https://github.com/airbytehq/airbyte/pull/89532) | Upgrade to airbyte-cdk 7.x and Python 3.13 |
| 0.1.46 | 2025-05-24 | [59994](https://github.com/airbytehq/airbyte/pull/59994) | Update dependencies |
| 0.1.45 | 2025-05-04 | [58958](https://github.com/airbytehq/airbyte/pull/58958) | Update dependencies |
| 0.1.44 | 2025-04-19 | [58556](https://github.com/airbytehq/airbyte/pull/58556) | Update dependencies |
| 0.1.43 | 2025-04-12 | [58011](https://github.com/airbytehq/airbyte/pull/58011) | Update dependencies |
| 0.1.42 | 2025-04-05 | [57370](https://github.com/airbytehq/airbyte/pull/57370) | Update dependencies |
| 0.1.41 | 2025-03-29 | [56853](https://github.com/airbytehq/airbyte/pull/56853) | Update dependencies |
| 0.1.40 | 2025-03-22 | [56285](https://github.com/airbytehq/airbyte/pull/56285) | Update dependencies |
| 0.1.39 | 2025-03-08 | [55612](https://github.com/airbytehq/airbyte/pull/55612) | Update dependencies |
| 0.1.38 | 2025-03-01 | [55156](https://github.com/airbytehq/airbyte/pull/55156) | Update dependencies |
| 0.1.37 | 2025-02-22 | [54505](https://github.com/airbytehq/airbyte/pull/54505) | Update dependencies |
| 0.1.36 | 2025-02-15 | [54076](https://github.com/airbytehq/airbyte/pull/54076) | Update dependencies |
| 0.1.35 | 2025-02-01 | [53089](https://github.com/airbytehq/airbyte/pull/53089) | Update dependencies |
| 0.1.34 | 2025-01-25 | [52435](https://github.com/airbytehq/airbyte/pull/52435) | Update dependencies |
| 0.1.33 | 2025-01-18 | [52027](https://github.com/airbytehq/airbyte/pull/52027) | Update dependencies |
| 0.1.32 | 2025-01-11 | [51437](https://github.com/airbytehq/airbyte/pull/51437) | Update dependencies |
| 0.1.31 | 2024-12-28 | [50811](https://github.com/airbytehq/airbyte/pull/50811) | Update dependencies |
| 0.1.30 | 2024-12-21 | [50367](https://github.com/airbytehq/airbyte/pull/50367) | Update dependencies |
| 0.1.29 | 2024-12-14 | [49759](https://github.com/airbytehq/airbyte/pull/49759) | Update dependencies |
| 0.1.28 | 2024-12-12 | [49391](https://github.com/airbytehq/airbyte/pull/49391) | Update dependencies |
| 0.1.27 | 2024-11-25 | [48643](https://github.com/airbytehq/airbyte/pull/48643) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.1.26 | 2024-10-29 | [47871](https://github.com/airbytehq/airbyte/pull/47871) | Update dependencies |
| 0.1.25 | 2024-10-28 | [47102](https://github.com/airbytehq/airbyte/pull/47102) | Update dependencies |
| 0.1.24 | 2024-10-12 | [46854](https://github.com/airbytehq/airbyte/pull/46854) | Update dependencies |
| 0.1.23 | 2024-10-05 | [46410](https://github.com/airbytehq/airbyte/pull/46410) | Update dependencies |
| 0.1.22 | 2024-09-28 | [46194](https://github.com/airbytehq/airbyte/pull/46194) | Update dependencies |
| 0.1.21 | 2024-09-21 | [45729](https://github.com/airbytehq/airbyte/pull/45729) | Update dependencies |
| 0.1.20 | 2024-09-14 | [45296](https://github.com/airbytehq/airbyte/pull/45296) | Update dependencies |
| 0.1.19 | 2024-08-31 | [45040](https://github.com/airbytehq/airbyte/pull/45040) | Update dependencies |
| 0.1.18 | 2024-08-24 | [44724](https://github.com/airbytehq/airbyte/pull/44724) | Update dependencies |
| 0.1.17 | 2024-08-17 | [44347](https://github.com/airbytehq/airbyte/pull/44347) | Update dependencies |
| 0.1.16 | 2024-08-10 | [43620](https://github.com/airbytehq/airbyte/pull/43620) | Update dependencies |
| 0.1.15 | 2024-08-03 | [43240](https://github.com/airbytehq/airbyte/pull/43240) | Update dependencies |
| 0.1.14 | 2024-07-27 | [42646](https://github.com/airbytehq/airbyte/pull/42646) | Update dependencies |
| 0.1.13 | 2024-07-20 | [42297](https://github.com/airbytehq/airbyte/pull/42297) | Update dependencies |
| 0.1.12 | 2024-07-13 | [41690](https://github.com/airbytehq/airbyte/pull/41690) | Update dependencies |
| 0.1.11 | 2024-07-10 | [41482](https://github.com/airbytehq/airbyte/pull/41482) | Update dependencies |
| 0.1.10 | 2024-07-09 | [41280](https://github.com/airbytehq/airbyte/pull/41280) | Update dependencies |
| 0.1.9 | 2024-07-06 | [40996](https://github.com/airbytehq/airbyte/pull/40996) | Update dependencies |
| 0.1.8 | 2024-06-26 | [40549](https://github.com/airbytehq/airbyte/pull/40549) | Migrate off deprecated auth package |
| 0.1.7 | 2024-06-25 | [40259](https://github.com/airbytehq/airbyte/pull/40259) | Update dependencies |
| 0.1.6 | 2024-06-22 | [40009](https://github.com/airbytehq/airbyte/pull/40009) | Update dependencies |
| 0.1.5 | 2024-06-06 | [39151](https://github.com/airbytehq/airbyte/pull/39151) | [autopull] Upgrade base image to v1.2.2 |
| 0.1.4 | 2024-05-21 | [38498](https://github.com/airbytehq/airbyte/pull/38498) | [autopull] base image + poetry + up_to_date |
| 0.1.3 | 2022-12-11 | [33315](https://github.com/airbytehq/airbyte/pull/33315) | Updates CDK to latest version and adds additional properties to schema |
| 0.1.2 | 2022-07-14 | [14689](https://github.com/airbytehq/airbyte/pull/14689) | Webflow added IDs to streams |
| 0.1.1 | 2022-06-22 | [13617](https://github.com/airbytehq/airbyte/pull/13617) | Updates Spec Documentation URL |
| 0.1.0 | 2022-06-22 | [13617](https://github.com/airbytehq/airbyte/pull/13617) | Initial release |

</details>
