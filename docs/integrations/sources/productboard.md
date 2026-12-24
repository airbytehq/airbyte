# Productboard
A manifest only source for Productboard. https://www.productboard.com/

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `access_token` | `string` | Access Token. Your Productboard access token. See https://developer.productboard.com/reference/authentication for steps to generate one. |  |
| `start_date` | `string` | Start date.  |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| products | id | DefaultPaginator | ✅ |  ❌  |
| features | id | DefaultPaginator | ✅ |  ❌  |
| subfeatures | id | DefaultPaginator | ✅ |  ❌  |
| components | id | DefaultPaginator | ✅ |  ❌  |
| companies | id | DefaultPaginator | ✅ |  ❌  |
| users | id | DefaultPaginator | ✅ |  ❌  |
| release-groups | id | DefaultPaginator | ✅ |  ❌  |
| releases | id | DefaultPaginator | ✅ |  ❌  |
| objectives | id | DefaultPaginator | ✅ |  ❌  |
| notes | id | DefaultPaginator | ✅ |  ✅  |

The connector reads Productboard API v2. The `notes` stream syncs incrementally on `updatedAt`. The other streams are full refresh only.

### Limitations

- Each record holds only the first page of its relationships. When `relationships.links.next` isn't empty, Productboard has more relationships that the connector doesn't read.
- Entity types depend on your workspace. If your workspace doesn't have an entity type, for example objectives, Productboard rejects the request and the stream fails. Turn off the stream in that case.
- Productboard returns `[redacted]` for email addresses and names when the access token doesn't have the `members:pii:read` or `users:pii:read` scope.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                                                   |
|---------|------------|----------------------------------------------------------|-------------------------------------------------------------------------------------------|
| 1.0.0 | 2027-01-05 | [94641](https://github.com/airbytehq/airbyte/pull/94641) | Migrate to Productboard API v2, remove eight streams, add the `subfeatures` stream, and fix the `notes` cursor |
| 0.0.79 | 2026-11-17 | [93328](https://github.com/airbytehq/airbyte/pull/93328) | Update dependencies |
| 0.0.78 | 2026-11-10 | [91683](https://github.com/airbytehq/airbyte/pull/91683) | Update dependencies |
| 0.0.77 | 2026-11-03 | [90347](https://github.com/airbytehq/airbyte/pull/90347) | Replace single-child `CompositeErrorHandler` blocks with their `DefaultErrorHandler` (no behavior change) |
| 0.0.76 | 2026-11-03 | [90702](https://github.com/airbytehq/airbyte/pull/90702) | Update dependencies |
| 0.0.75 | 2026-10-27 | [90039](https://github.com/airbytehq/airbyte/pull/90039) | Update dependencies |
| 0.0.74 | 2026-10-20 | [89364](https://github.com/airbytehq/airbyte/pull/89364) | Update dependencies |
| 0.0.73 | 2026-10-13 | [88762](https://github.com/airbytehq/airbyte/pull/88762) | Update dependencies |
| 0.0.72 | 2026-10-06 | [87956](https://github.com/airbytehq/airbyte/pull/87956) | Update dependencies |
| 0.0.71 | 2026-09-29 | [87277](https://github.com/airbytehq/airbyte/pull/87277) | Update dependencies |
| 0.0.70 | 2026-09-22 | [86710](https://github.com/airbytehq/airbyte/pull/86710) | Update dependencies |
| 0.0.69 | 2026-09-15 | [86188](https://github.com/airbytehq/airbyte/pull/86188) | Update dependencies |
| 0.0.68 | 2026-09-08 | [85623](https://github.com/airbytehq/airbyte/pull/85623) | Update dependencies |
| 0.0.67 | 2026-08-18 | [84716](https://github.com/airbytehq/airbyte/pull/84716) | Update dependencies |
| 0.0.66 | 2026-08-11 | [84062](https://github.com/airbytehq/airbyte/pull/84062) | Update dependencies |
| 0.0.65 | 2026-08-04 | [83563](https://github.com/airbytehq/airbyte/pull/83563) | Update dependencies |
| 0.0.64 | 2026-07-28 | [83048](https://github.com/airbytehq/airbyte/pull/83048) | Update dependencies |
| 0.0.63 | 2026-07-21 | [82536](https://github.com/airbytehq/airbyte/pull/82536) | Update dependencies |
| 0.0.62 | 2026-07-14 | [81938](https://github.com/airbytehq/airbyte/pull/81938) | Update dependencies |
| 0.0.61 | 2026-06-30 | [81202](https://github.com/airbytehq/airbyte/pull/81202) | Update dependencies |
| 0.0.60 | 2026-06-23 | [80613](https://github.com/airbytehq/airbyte/pull/80613) | Update dependencies |
| 0.0.59 | 2026-06-16 | [79994](https://github.com/airbytehq/airbyte/pull/79994) | Update dependencies |
| 0.0.58 | 2026-06-09 | [79435](https://github.com/airbytehq/airbyte/pull/79435) | Update dependencies |
| 0.0.57 | 2026-06-02 | [78913](https://github.com/airbytehq/airbyte/pull/78913) | Update dependencies |
| 0.0.56 | 2026-04-28 | [77386](https://github.com/airbytehq/airbyte/pull/77386) | Update dependencies |
| 0.0.55 | 2026-04-21 | [76707](https://github.com/airbytehq/airbyte/pull/76707) | Update dependencies |
| 0.0.54 | 2026-03-31 | [75867](https://github.com/airbytehq/airbyte/pull/75867) | Update dependencies |
| 0.0.53 | 2026-03-17 | [74930](https://github.com/airbytehq/airbyte/pull/74930) | Update dependencies |
| 0.0.52 | 2026-03-10 | [74617](https://github.com/airbytehq/airbyte/pull/74617) | Update dependencies |
| 0.0.51 | 2026-03-03 | [74218](https://github.com/airbytehq/airbyte/pull/74218) | Update dependencies |
| 0.0.50 | 2026-02-17 | [73498](https://github.com/airbytehq/airbyte/pull/73498) | Update dependencies |
| 0.0.49 | 2026-02-10 | [73215](https://github.com/airbytehq/airbyte/pull/73215) | Update dependencies |
| 0.0.48 | 2026-01-20 | [72061](https://github.com/airbytehq/airbyte/pull/72061) | Update dependencies |
| 0.0.47 | 2026-01-14 | [71477](https://github.com/airbytehq/airbyte/pull/71477) | Update dependencies |
| 0.0.46 | 2025-12-18 | [70612](https://github.com/airbytehq/airbyte/pull/70612) | Update dependencies |
| 0.0.45 | 2025-11-25 | [70010](https://github.com/airbytehq/airbyte/pull/70010) | Update dependencies |
| 0.0.44 | 2025-11-18 | [69620](https://github.com/airbytehq/airbyte/pull/69620) | Update dependencies |
| 0.0.43 | 2025-10-29 | [68919](https://github.com/airbytehq/airbyte/pull/68919) | Update dependencies |
| 0.0.42 | 2025-10-21 | [68371](https://github.com/airbytehq/airbyte/pull/68371) | Update dependencies |
| 0.0.41 | 2025-10-14 | [67880](https://github.com/airbytehq/airbyte/pull/67880) | Update dependencies |
| 0.0.40 | 2025-10-07 | [67533](https://github.com/airbytehq/airbyte/pull/67533) | Update dependencies |
| 0.0.39 | 2025-09-30 | [66436](https://github.com/airbytehq/airbyte/pull/66436) | Update dependencies |
| 0.0.38 | 2025-09-09 | [66119](https://github.com/airbytehq/airbyte/pull/66119) | Update dependencies |
| 0.0.37 | 2025-08-24 | [65503](https://github.com/airbytehq/airbyte/pull/65503) | Update dependencies |
| 0.0.36 | 2025-08-09 | [64718](https://github.com/airbytehq/airbyte/pull/64718) | Update dependencies |
| 0.0.35 | 2025-08-02 | [64221](https://github.com/airbytehq/airbyte/pull/64221) | Update dependencies |
| 0.0.34 | 2025-07-26 | [63918](https://github.com/airbytehq/airbyte/pull/63918) | Update dependencies |
| 0.0.33 | 2025-07-19 | [63400](https://github.com/airbytehq/airbyte/pull/63400) | Update dependencies |
| 0.0.32 | 2025-07-12 | [63236](https://github.com/airbytehq/airbyte/pull/63236) | Update dependencies |
| 0.0.31 | 2025-07-05 | [62658](https://github.com/airbytehq/airbyte/pull/62658) | Update dependencies |
| 0.0.30 | 2025-06-28 | [62374](https://github.com/airbytehq/airbyte/pull/62374) | Update dependencies |
| 0.0.29 | 2025-06-21 | [61037](https://github.com/airbytehq/airbyte/pull/61037) | Update dependencies |
| 0.0.28 | 2025-05-24 | [60509](https://github.com/airbytehq/airbyte/pull/60509) | Update dependencies |
| 0.0.27 | 2025-05-10 | [60147](https://github.com/airbytehq/airbyte/pull/60147) | Update dependencies |
| 0.0.26 | 2025-05-03 | [59472](https://github.com/airbytehq/airbyte/pull/59472) | Update dependencies |
| 0.0.25 | 2025-04-27 | [59060](https://github.com/airbytehq/airbyte/pull/59060) | Update dependencies |
| 0.0.24 | 2025-04-19 | [58514](https://github.com/airbytehq/airbyte/pull/58514) | Update dependencies |
| 0.0.23 | 2025-04-12 | [57919](https://github.com/airbytehq/airbyte/pull/57919) | Update dependencies |
| 0.0.22 | 2025-04-05 | [57329](https://github.com/airbytehq/airbyte/pull/57329) | Update dependencies |
| 0.0.21 | 2025-03-29 | [56732](https://github.com/airbytehq/airbyte/pull/56732) | Update dependencies |
| 0.0.20 | 2025-03-22 | [56183](https://github.com/airbytehq/airbyte/pull/56183) | Update dependencies |
| 0.0.19 | 2025-03-08 | [55540](https://github.com/airbytehq/airbyte/pull/55540) | Update dependencies |
| 0.0.18 | 2025-03-01 | [54999](https://github.com/airbytehq/airbyte/pull/54999) | Update dependencies |
| 0.0.17 | 2025-02-23 | [54577](https://github.com/airbytehq/airbyte/pull/54577) | Update dependencies |
| 0.0.16 | 2025-02-15 | [53946](https://github.com/airbytehq/airbyte/pull/53946) | Update dependencies |
| 0.0.15 | 2025-02-08 | [53485](https://github.com/airbytehq/airbyte/pull/53485) | Update dependencies |
| 0.0.14 | 2025-02-01 | [53008](https://github.com/airbytehq/airbyte/pull/53008) | Update dependencies |
| 0.0.13 | 2025-01-25 | [52504](https://github.com/airbytehq/airbyte/pull/52504) | Update dependencies |
| 0.0.12 | 2025-01-18 | [51902](https://github.com/airbytehq/airbyte/pull/51902) | Update dependencies |
| 0.0.11 | 2025-01-11 | [51300](https://github.com/airbytehq/airbyte/pull/51300) | Update dependencies |
| 0.0.10 | 2024-12-28 | [50705](https://github.com/airbytehq/airbyte/pull/50705) | Update dependencies |
| 0.0.9 | 2024-12-21 | [50290](https://github.com/airbytehq/airbyte/pull/50290) | Update dependencies |
| 0.0.8 | 2024-12-14 | [49686](https://github.com/airbytehq/airbyte/pull/49686) | Update dependencies |
| 0.0.7 | 2024-12-12 | [49331](https://github.com/airbytehq/airbyte/pull/49331) | Update dependencies |
| 0.0.6 | 2024-12-11 | [49087](https://github.com/airbytehq/airbyte/pull/49087) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.5 | 2024-11-05 | [48365](https://github.com/airbytehq/airbyte/pull/48365) | Revert to source-declarative-manifest v5.17.0 |
| 0.0.4 | 2024-11-05 | [48324](https://github.com/airbytehq/airbyte/pull/48324) | Update dependencies |
| 0.0.3 | 2024-10-29 | [47774](https://github.com/airbytehq/airbyte/pull/47774) | Update dependencies |
| 0.0.2 | 2024-10-28 | [47677](https://github.com/airbytehq/airbyte/pull/47677) | Update dependencies |
| 0.0.1 | 2024-09-13 | [45449](https://github.com/airbytehq/airbyte/pull/45449) | Initial release by [@pabloescoder](https://github.com/pabloescoder) via Connector Builder |

</details>
