# EZOfficeInventory
A manifest only source for EZOfficeInventory. https://ezo.io/ezofficeinventory/

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key. Your EZOfficeInventory Access Token. API Access is disabled by default. Enable API Access in Settings &gt; Integrations &gt; API Integration and click on Update to generate a new access token |  |
| `subdomain` | `string` | Subdomain. The company name used in signup, also visible in the URL when logged in. |  |
| `start_date` | `string` | Start date. Earliest date you want to sync historical streams (inventory_histories, asset_histories, asset_stock_histories) from |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| inventories | identifier | DefaultPaginator | ✅ |  ❌  |
| assets | identifier | DefaultPaginator | ✅ |  ❌  |
| checked_out_assets | identifier | DefaultPaginator | ✅ |  ❌  |
| asset_stocks | identifier | DefaultPaginator | ✅ |  ❌  |
| members | id | DefaultPaginator | ✅ |  ❌  |
| locations | id | DefaultPaginator | ✅ |  ❌  |
| groups | id | DefaultPaginator | ✅ |  ❌  |
| subgroups | id | DefaultPaginator | ✅ |  ❌  |
| vendors | id | DefaultPaginator | ✅ |  ❌  |
| labels | id | DefaultPaginator | ✅ |  ❌  |
| custom_fields | id | DefaultPaginator | ✅ |  ❌  |
| purchase_orders | id | DefaultPaginator | ✅ |  ❌  |
| bundles |  | DefaultPaginator | ✅ |  ❌  |
| carts |  | DefaultPaginator | ✅ |  ❌  |
| inventory_histories |  | DefaultPaginator | ✅ |  ✅  |
| asset_histories |  | DefaultPaginator | ✅ |  ✅  |
| asset_stock_histories |  | DefaultPaginator | ✅ |  ✅  |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date       | Pull Request                                             | Subject                                                                                   |
|---------|------------|----------------------------------------------------------|-------------------------------------------------------------------------------------------|
| 0.0.76 | 2026-12-08 | [94307](https://github.com/airbytehq/airbyte/pull/94307) | Validate `subdomain` before building request URLs and update to `source-declarative-manifest` `7.50.5`. |
| 0.0.75 | 2026-11-17 | [93153](https://github.com/airbytehq/airbyte/pull/93153) | Update dependencies |
| 0.0.74 | 2026-11-10 | [91530](https://github.com/airbytehq/airbyte/pull/91530) | Update dependencies |
| 0.0.73 | 2026-11-04 | [90339](https://github.com/airbytehq/airbyte/pull/90339) | Simplify the stream error handlers; no change to rate-limit retry behavior |
| 0.0.72 | 2026-11-03 | [90552](https://github.com/airbytehq/airbyte/pull/90552) | Update dependencies |
| 0.0.71 | 2026-10-27 | [89868](https://github.com/airbytehq/airbyte/pull/89868) | Update dependencies |
| 0.0.70 | 2026-10-20 | [89207](https://github.com/airbytehq/airbyte/pull/89207) | Update dependencies |
| 0.0.69 | 2026-10-13 | [88621](https://github.com/airbytehq/airbyte/pull/88621) | Update dependencies |
| 0.0.68 | 2026-10-06 | [87831](https://github.com/airbytehq/airbyte/pull/87831) | Update dependencies |
| 0.0.67 | 2026-09-29 | [87169](https://github.com/airbytehq/airbyte/pull/87169) | Update dependencies |
| 0.0.66 | 2026-09-22 | [86606](https://github.com/airbytehq/airbyte/pull/86606) | Update dependencies |
| 0.0.65 | 2026-09-15 | [86031](https://github.com/airbytehq/airbyte/pull/86031) | Update dependencies |
| 0.0.64 | 2026-09-08 | [85463](https://github.com/airbytehq/airbyte/pull/85463) | Update dependencies |
| 0.0.63 | 2026-08-18 | [84560](https://github.com/airbytehq/airbyte/pull/84560) | Update dependencies |
| 0.0.62 | 2026-08-11 | [83918](https://github.com/airbytehq/airbyte/pull/83918) | Update dependencies |
| 0.0.61 | 2026-08-04 | [83448](https://github.com/airbytehq/airbyte/pull/83448) | Update dependencies |
| 0.0.60 | 2026-07-28 | [82901](https://github.com/airbytehq/airbyte/pull/82901) | Update dependencies |
| 0.0.59 | 2026-07-21 | [82389](https://github.com/airbytehq/airbyte/pull/82389) | Update dependencies |
| 0.0.58 | 2026-07-14 | [81797](https://github.com/airbytehq/airbyte/pull/81797) | Update dependencies |
| 0.0.57 | 2026-06-30 | [81078](https://github.com/airbytehq/airbyte/pull/81078) | Update dependencies |
| 0.0.56 | 2026-06-23 | [80467](https://github.com/airbytehq/airbyte/pull/80467) | Update dependencies |
| 0.0.55 | 2026-06-16 | [79832](https://github.com/airbytehq/airbyte/pull/79832) | Update dependencies |
| 0.0.54 | 2026-06-09 | [79321](https://github.com/airbytehq/airbyte/pull/79321) | Update dependencies |
| 0.0.53 | 2026-06-02 | [78682](https://github.com/airbytehq/airbyte/pull/78682) | Update dependencies |
| 0.0.52 | 2026-04-28 | [77233](https://github.com/airbytehq/airbyte/pull/77233) | Update dependencies |
| 0.0.51 | 2026-04-21 | [76587](https://github.com/airbytehq/airbyte/pull/76587) | Update dependencies |
| 0.0.50 | 2026-03-31 | [75806](https://github.com/airbytehq/airbyte/pull/75806) | Update dependencies |
| 0.0.49 | 2026-03-17 | [74999](https://github.com/airbytehq/airbyte/pull/74999) | Update dependencies |
| 0.0.48 | 2026-03-10 | [74432](https://github.com/airbytehq/airbyte/pull/74432) | Update dependencies |
| 0.0.47 | 2026-02-24 | [73897](https://github.com/airbytehq/airbyte/pull/73897) | Update dependencies |
| 0.0.46 | 2026-02-17 | [73455](https://github.com/airbytehq/airbyte/pull/73455) | Update dependencies |
| 0.0.45 | 2026-02-10 | [72984](https://github.com/airbytehq/airbyte/pull/72984) | Update dependencies |
| 0.0.44 | 2026-02-03 | [72606](https://github.com/airbytehq/airbyte/pull/72606) | Update dependencies |
| 0.0.43 | 2026-01-20 | [71887](https://github.com/airbytehq/airbyte/pull/71887) | Update dependencies |
| 0.0.42 | 2026-01-14 | [71611](https://github.com/airbytehq/airbyte/pull/71611) | Update dependencies |
| 0.0.41 | 2025-12-18 | [70546](https://github.com/airbytehq/airbyte/pull/70546) | Update dependencies |
| 0.0.40 | 2025-11-25 | [70188](https://github.com/airbytehq/airbyte/pull/70188) | Update dependencies |
| 0.0.39 | 2025-11-18 | [69417](https://github.com/airbytehq/airbyte/pull/69417) | Update dependencies |
| 0.0.38 | 2025-10-29 | [68741](https://github.com/airbytehq/airbyte/pull/68741) | Update dependencies |
| 0.0.37 | 2025-10-21 | [68575](https://github.com/airbytehq/airbyte/pull/68575) | Update dependencies |
| 0.0.36 | 2025-10-14 | [67762](https://github.com/airbytehq/airbyte/pull/67762) | Update dependencies |
| 0.0.35 | 2025-10-07 | [67286](https://github.com/airbytehq/airbyte/pull/67286) | Update dependencies |
| 0.0.34 | 2025-09-30 | [65832](https://github.com/airbytehq/airbyte/pull/65832) | Update dependencies |
| 0.0.33 | 2025-08-23 | [65297](https://github.com/airbytehq/airbyte/pull/65297) | Update dependencies |
| 0.0.32 | 2025-08-09 | [64709](https://github.com/airbytehq/airbyte/pull/64709) | Update dependencies |
| 0.0.31 | 2025-08-02 | [63976](https://github.com/airbytehq/airbyte/pull/63976) | Update dependencies |
| 0.0.30 | 2025-07-19 | [63544](https://github.com/airbytehq/airbyte/pull/63544) | Update dependencies |
| 0.0.29 | 2025-07-12 | [63020](https://github.com/airbytehq/airbyte/pull/63020) | Update dependencies |
| 0.0.28 | 2025-07-05 | [62763](https://github.com/airbytehq/airbyte/pull/62763) | Update dependencies |
| 0.0.27 | 2025-06-28 | [62355](https://github.com/airbytehq/airbyte/pull/62355) | Update dependencies |
| 0.0.26 | 2025-06-21 | [61943](https://github.com/airbytehq/airbyte/pull/61943) | Update dependencies |
| 0.0.25 | 2025-06-14 | [61235](https://github.com/airbytehq/airbyte/pull/61235) | Update dependencies |
| 0.0.24 | 2025-05-24 | [60380](https://github.com/airbytehq/airbyte/pull/60380) | Update dependencies |
| 0.0.23 | 2025-05-10 | [59943](https://github.com/airbytehq/airbyte/pull/59943) | Update dependencies |
| 0.0.22 | 2025-05-03 | [58867](https://github.com/airbytehq/airbyte/pull/58867) | Update dependencies |
| 0.0.21 | 2025-04-19 | [58368](https://github.com/airbytehq/airbyte/pull/58368) | Update dependencies |
| 0.0.20 | 2025-04-12 | [57789](https://github.com/airbytehq/airbyte/pull/57789) | Update dependencies |
| 0.0.19 | 2025-04-05 | [57228](https://github.com/airbytehq/airbyte/pull/57228) | Update dependencies |
| 0.0.18 | 2025-03-29 | [56512](https://github.com/airbytehq/airbyte/pull/56512) | Update dependencies |
| 0.0.17 | 2025-03-22 | [55341](https://github.com/airbytehq/airbyte/pull/55341) | Update dependencies |
| 0.0.16 | 2025-03-01 | [54958](https://github.com/airbytehq/airbyte/pull/54958) | Update dependencies |
| 0.0.15 | 2025-02-22 | [54399](https://github.com/airbytehq/airbyte/pull/54399) | Update dependencies |
| 0.0.14 | 2025-02-15 | [53709](https://github.com/airbytehq/airbyte/pull/53709) | Update dependencies |
| 0.0.13 | 2025-02-08 | [53316](https://github.com/airbytehq/airbyte/pull/53316) | Update dependencies |
| 0.0.12 | 2025-02-01 | [52805](https://github.com/airbytehq/airbyte/pull/52805) | Update dependencies |
| 0.0.11 | 2025-01-25 | [51698](https://github.com/airbytehq/airbyte/pull/51698) | Update dependencies |
| 0.0.10 | 2025-01-11 | [51095](https://github.com/airbytehq/airbyte/pull/51095) | Update dependencies |
| 0.0.9 | 2024-12-28 | [50580](https://github.com/airbytehq/airbyte/pull/50580) | Update dependencies |
| 0.0.8 | 2024-12-21 | [50054](https://github.com/airbytehq/airbyte/pull/50054) | Update dependencies |
| 0.0.7 | 2024-12-14 | [49506](https://github.com/airbytehq/airbyte/pull/49506) | Update dependencies |
| 0.0.6 | 2024-12-12 | [49164](https://github.com/airbytehq/airbyte/pull/49164) | Update dependencies |
| 0.0.5 | 2024-12-11 | [48932](https://github.com/airbytehq/airbyte/pull/48932) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.4 | 2024-11-04 | [48180](https://github.com/airbytehq/airbyte/pull/48180) | Update dependencies |
| 0.0.3 | 2024-10-29 | [47913](https://github.com/airbytehq/airbyte/pull/47913) | Update dependencies |
| 0.0.2 | 2024-10-28 | [47535](https://github.com/airbytehq/airbyte/pull/47535) | Update dependencies |
| 0.0.1 | 2024-09-15 | [45590](https://github.com/airbytehq/airbyte/pull/45590) | Initial release by [@pabloescoder](https://github.com/pabloescoder) via Connector Builder |

</details>
