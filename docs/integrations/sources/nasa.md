# NASA

## Overview

The NASA source reads the Astronomy Picture of the Day (APOD) archive. It supports full refresh and incremental syncs.

### Output schema

This source has one stream:

- `nasa_apod`: one record for each picture, from the [APOD archive](https://apod.nasa.gov/apod/archivepix.html).

Since version 0.4.0, the connector reads the APOD endpoint at `science.nasa.gov`. NASA moved APOD to this endpoint and took the old `api.nasa.gov/planetary/apod` endpoint offline on 2026-12-01. The records of the new endpoint are different:

- `explanation`, `copyright` and `credit` contain HTML. The connector does not change them.
- `url` is the address of the picture's page at `science.nasa.gov`. `hdurl` is the address of the image file.
- New fields: `alt`, `basic_html`, `basic_html_url`, `credit`, `permalink` and `post_id`.
- The endpoint does not return `service_version`, `concept_tags`, `concepts`, `resource` and `thumbnail_url`. The schema keeps these fields, and their value is always empty.

If there are more endpoints you'd like Airbyte to support, please [create an issue.](https://github.com/airbytehq/airbyte/issues/new/choose)

### Features

| Feature           | Supported? |
| :---------------- | :--------- |
| Full Refresh Sync | Yes        |
| Incremental Sync  | Yes        |
| SSL connection    | No         |
| Namespaces        | No         |

The stream has no primary key. The cursor field is `date`. The value of `date` is not unique in the archive: two pictures have the date 2007-07-16. The value of `post_id` is unique.

### Incremental sync

The endpoint has no date filter. It returns the newest pictures first, 25 pictures on each page. The connector reads pages until it gets to a picture that is older than the previous cursor value minus 31 days, or older than the start date. Thus each incremental sync reads the pictures of the last 31 days again. This also reads a picture that NASA publishes after a sync with a date that is older than the cursor value.

If NASA publishes a picture while a sync reads the pages, the sync can read one picture two times.

The connector saves the cursor value only at the end of a sync, because the newest pictures come first. If a sync fails before the end, the next attempt reads all pages of that sync again. In the Append sync modes, the destination then gets the records of these pages two times.

### Performance considerations

A sync with no start date reads the full archive, which is approximately 460 pages. The endpoint does not need an API key and does not send rate limit headers.

## Getting started

### Requirements

- No API key. The `API Key` field of the configurations from versions before 0.4.0 is not used and is not sent to the endpoint.

### Set up the connector

1. Optional: set `Start Date` to the date of the oldest picture to read, in the format `YYYY-MM-DD`. If you do not set it, the connector reads all pictures since 1995-06-16.

Since version 0.4.0, the options `API Key`, `concept_tags`, `count`, `end_date` and `thumbs` are hidden. The connector has not used `concept_tags`, `count`, `end_date` or `thumbs` since version 0.2.0. Configurations that contain these options continue to work.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                    |
| :------ | :--------- | :------------------------------------------------------- | :----------------------------------------- |
| 0.4.0 | 2026-12-15 | [94472](https://github.com/airbytehq/airbyte/pull/94472) | Read APOD from the `science.nasa.gov` endpoint (the old endpoint is offline); `url` is now the page of the picture (the image file is in `hdurl`), and `explanation`, `copyright` and `credit` contain HTML; upgrade to CDK 7.51.2 |
| 0.3.32 | 2025-07-26 | [63834](https://github.com/airbytehq/airbyte/pull/63834) | Update dependencies |
| 0.3.31 | 2025-07-19 | [63410](https://github.com/airbytehq/airbyte/pull/63410) | Update dependencies |
| 0.3.30 | 2025-07-12 | [63258](https://github.com/airbytehq/airbyte/pull/63258) | Update dependencies |
| 0.3.29 | 2025-07-05 | [62620](https://github.com/airbytehq/airbyte/pull/62620) | Update dependencies |
| 0.3.28 | 2025-06-28 | [62396](https://github.com/airbytehq/airbyte/pull/62396) | Update dependencies |
| 0.3.27 | 2025-06-21 | [61046](https://github.com/airbytehq/airbyte/pull/61046) | Update dependencies |
| 0.3.26 | 2025-05-24 | [60543](https://github.com/airbytehq/airbyte/pull/60543) | Update dependencies |
| 0.3.25 | 2025-05-10 | [60116](https://github.com/airbytehq/airbyte/pull/60116) | Update dependencies |
| 0.3.24 | 2025-05-03 | [59501](https://github.com/airbytehq/airbyte/pull/59501) | Update dependencies |
| 0.3.23 | 2025-04-27 | [59067](https://github.com/airbytehq/airbyte/pull/59067) | Update dependencies |
| 0.3.22 | 2025-04-19 | [58504](https://github.com/airbytehq/airbyte/pull/58504) | Update dependencies |
| 0.3.21 | 2025-04-12 | [57921](https://github.com/airbytehq/airbyte/pull/57921) | Update dependencies |
| 0.3.20 | 2025-04-05 | [57287](https://github.com/airbytehq/airbyte/pull/57287) | Update dependencies |
| 0.3.19 | 2025-03-29 | [56667](https://github.com/airbytehq/airbyte/pull/56667) | Update dependencies |
| 0.3.18 | 2025-03-22 | [56032](https://github.com/airbytehq/airbyte/pull/56032) | Update dependencies |
| 0.3.17 | 2025-03-08 | [55503](https://github.com/airbytehq/airbyte/pull/55503) | Update dependencies |
| 0.3.16 | 2025-03-01 | [54783](https://github.com/airbytehq/airbyte/pull/54783) | Update dependencies |
| 0.3.15 | 2025-02-22 | [54341](https://github.com/airbytehq/airbyte/pull/54341) | Update dependencies |
| 0.3.14 | 2025-02-15 | [53803](https://github.com/airbytehq/airbyte/pull/53803) | Update dependencies |
| 0.3.13 | 2025-02-08 | [53303](https://github.com/airbytehq/airbyte/pull/53303) | Update dependencies |
| 0.3.12 | 2025-02-01 | [52778](https://github.com/airbytehq/airbyte/pull/52778) | Update dependencies |
| 0.3.11 | 2025-01-25 | [52275](https://github.com/airbytehq/airbyte/pull/52275) | Update dependencies |
| 0.3.10 | 2025-01-18 | [51793](https://github.com/airbytehq/airbyte/pull/51793) | Update dependencies |
| 0.3.9 | 2025-01-11 | [51178](https://github.com/airbytehq/airbyte/pull/51178) | Update dependencies |
| 0.3.8 | 2024-12-28 | [50595](https://github.com/airbytehq/airbyte/pull/50595) | Update dependencies |
| 0.3.7 | 2024-12-21 | [50083](https://github.com/airbytehq/airbyte/pull/50083) | Update dependencies |
| 0.3.6 | 2024-12-14 | [49637](https://github.com/airbytehq/airbyte/pull/49637) | Update dependencies |
| 0.3.5 | 2024-12-12 | [49231](https://github.com/airbytehq/airbyte/pull/49231) | Update dependencies |
| 0.3.4 | 2024-12-11 | [48990](https://github.com/airbytehq/airbyte/pull/48990) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.3.3 | 2024-10-29 | [47740](https://github.com/airbytehq/airbyte/pull/47740) | Update dependencies |
| 0.3.2 | 2024-10-28 | [47491](https://github.com/airbytehq/airbyte/pull/47491) | Update dependencies |
| 0.3.1 | 2024-08-16 | [44196](https://github.com/airbytehq/airbyte/pull/44196) | Bump source-declarative-manifest version |
| 0.3.0 | 2024-08-15 | [44115](https://github.com/airbytehq/airbyte/pull/44115) | Refactor connector to manifest-only format |
| 0.2.14 | 2024-08-12 | [43907](https://github.com/airbytehq/airbyte/pull/43907) | Update dependencies |
| 0.2.13 | 2024-08-10 | [43625](https://github.com/airbytehq/airbyte/pull/43625) | Update dependencies |
| 0.2.12 | 2024-08-03 | [43295](https://github.com/airbytehq/airbyte/pull/43295) | Update dependencies |
| 0.2.11 | 2024-07-27 | [42592](https://github.com/airbytehq/airbyte/pull/42592) | Update dependencies |
| 0.2.10 | 2024-07-20 | [42163](https://github.com/airbytehq/airbyte/pull/42163) | Update dependencies |
| 0.2.9 | 2024-07-13 | [41776](https://github.com/airbytehq/airbyte/pull/41776) | Update dependencies |
| 0.2.8 | 2024-07-10 | [41545](https://github.com/airbytehq/airbyte/pull/41545) | Update dependencies |
| 0.2.7 | 2024-07-09 | [41154](https://github.com/airbytehq/airbyte/pull/41154) | Update dependencies |
| 0.2.6 | 2024-07-06 | [40764](https://github.com/airbytehq/airbyte/pull/40764) | Update dependencies |
| 0.2.5 | 2024-06-25 | [40416](https://github.com/airbytehq/airbyte/pull/40416) | Update dependencies |
| 0.2.4 | 2024-06-22 | [40114](https://github.com/airbytehq/airbyte/pull/40114) | Update dependencies |
| 0.2.3 | 2024-06-15 | [39498](https://github.com/airbytehq/airbyte/pull/39498) | Make compatible with builder |
| 0.2.2 | 2024-06-06 | [39218](https://github.com/airbytehq/airbyte/pull/39218) | [autopull] Upgrade base image to v1.2.2 |
| 0.2.1 | 2024-05-21 | [38520](https://github.com/airbytehq/airbyte/pull/38520) | [autopull] base image + poetry + up_to_date |
| 0.2.0 | 2023-10-10 | [31051](https://github.com/airbytehq/airbyte/pull/31051) | Migrate to lowcode |
| 0.1.1 | 2023-02-13 | [22934](https://github.com/airbytehq/airbyte/pull/22934) | Specified date formatting in specification |
| 0.1.0 | 2022-10-24 | [18394](https://github.com/airbytehq/airbyte/pull/18394) | 🎉 New Source: NASA APOD |

</details>
