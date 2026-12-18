# Track PMS

An Airbyte source for the Track Property Management System (PMS)  
Enterprise-class property management solutions for vacation rental companies  

Website: https://tnsinc.com/  
API Docs: https://developer.trackhs.com  
Authentication Docs: https://developer.trackhs.com/docs/authentication#authentication  

## Prerequisites

To use this connector, you need your Track PMS account's domain and an API key and secret with server-context access. Track's [PMS units API](https://developer.trackhs.com/reference/getunits) requires a server-context key for external access; the connector uses this endpoint to test the connection. Contact your Track PMS administrator or Track support to obtain these credentials. For more information, see the [Track authentication documentation](https://developer.trackhs.com/docs/authentication#authentication).

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `customer_domain` | `string` | Your account-specific Track PMS domain, such as `your-company.trackhs.com`. Enter only the hostname, without `https://` or `/api`; the connector adds those parts. |  |
| `api_key` | `string` | Your Track API key, used as the username for authentication. |  |
| `api_secret` | `string` | Your Track API secret, used as the password for authentication. |  |

The connector uses HTTP Basic authentication, sending `api_key` as the username and `api_secret` as the password. If authentication fails, verify that you have provided both values correctly.

In Airbyte, select **Track PMS** as your source and enter **Customer Domain**, **API Key**, and **API Secret** using your Track credentials.

## Sync behavior

Streams marked as incremental in the table below use `updatedAt` as their cursor and send an `updatedSince` filter to Track. The first incremental sync reads historical records from January 1, 1900; subsequent syncs use the saved cursor. You can't configure the start date. The `units`, `units_daily_pricing_parent`, and `units_taxes_parent` streams support full refresh only.

Every stream adds an `_airbyte_record_md5` field, an MD5 hash of the record's other fields with keys sorted. The connector computes the hash after it removes fields such as `_links` and adds fields such as parent IDs, so a change only in a removed field doesn't change the hash. The hash covers every field of the record, including fields that you don't select in the connection. The `quotes` stream keeps `_links` in its records, so `_links` is part of its hash. Track doesn't reliably update `updatedAt` when a record changes, so compare `_airbyte_record_md5` between syncs to detect changed records. The hash can only be compared for records that a sync reads. Incremental streams still send `updatedSince` with the saved cursor, so a changed record whose `updatedAt` stays behind the cursor is not read, and its change goes undetected. To detect those changes, use a full refresh sync. The hash can also change without a change in the data: when Track sends a number in another format, such as `1.0` instead of `1`, when Track starts or stops sending a field as `null`, or when a connector version adds or removes fields in a stream.

### Rate limits and reservation substreams

Track's [API rate limit](https://developer.trackhs.com/docs/rate-limits) is 10,000 requests per 5 minutes per IP address. Connections that send requests from the same IP address share this limit. After a rate-limit response (HTTP 429), the connector waits 305 seconds before retrying. A request that is still rate limited after about 10 minutes fails the stream.

The `reservations_fees`, `reservations_tags`, and `reservations_booking_fees` streams support full refresh only. Each reads the full `reservations` history and sends at least one request per reservation, so enabling two of them for 20,000 reservations requires at least 40,000 requests. Enable only the ones that you need. These streams skip only the 404 for a missing reservation and log its URL. `reservations_fees` and `reservations_tags` match the text `Reservation was not found.`, and `reservations_booking_fees`, which reads an endpoint that Track doesn't document, matches the code `RESERVATION_NOT_FOUND`. Any other 404, such as one for a removed endpoint, fails the sync.

`reservations_booking_fees`, `folios_events` and `folios_events_v2` are new in 5.1.0. With **Propagate all field and stream changes**, a schema refresh can enable all three, which adds API requests and can send email addresses to the destination. To prevent this, use **Propagate field changes only** or **Approve all changes myself**, or deselect the streams after the refresh.

`folios_events` reads every folio event: reservation notes (`type` is `note`), logs, and guest messages (`type` is `comm.guest-message`, with the text in `notes`). `folios_events_v2` reads overlapping events from Track's [v2 endpoint](https://developer.trackhs.com/reference/listfolioevents) and is complementary: it has `message` in place of `notes` and adds fields such as `messageDirection`, `source` and `notifications`. Each stream sends at least one request per folio, so enabling both, or `folios_events` with `folios_logs` (deprecated in Track's changelog, with the same entries as `folios_events`), reads each folio twice. `folios_events_v2` skips the 404 `Thread does not exist.`, which Track returns for some folios without events, such as split sub-folios. `params` (both streams) and `notifications` (v2) can contain user, guest or recipient email addresses. In both streams, `attachments[].url` is a time-limited link to a private file: it can stop working after the sync and can change the record's `_airbyte_record_md5` between syncs.

The `reservations` and `reservations_v2` streams page through Track's results with a scroll token. If Track returns HTTP 422 "Scroll ID has expired.", the connector restarts the stream's read from the first page instead of failing the sync. This happens at most once per sync: if the scroll expires again in the same sync, the stream fails. Records read before the restart are read and sent again, so a sync that restarts can deliver duplicate records, including in the reservation child streams, which request the re-read reservations again. Sync modes that deduplicate on the primary key remove them in the destination.

### Availability

The `units_availability` and `nodes_availability` streams read availability for each unit and node returned by the `units` and `nodes` streams. Both are full refresh only and use Track's default date range; for units, that is from today through 18 months ahead. If Track returns HTTP 404 for a unit's or node's availability endpoint, the connector skips that response without failing the sync.

### Daily pricing

The `units_daily_pricing_v2` and `units_types_daily_pricing_v2` streams read pricing for each unit and unit type returned by their respective parent streams, `units_daily_pricing_parent` and `units_types_daily_pricing_parent`. Starting in version 4.4.0, these parents include units and unit types without a lodging type. Pricing is full refresh only. If Track returns HTTP 404 for a unit's or unit type's pricing endpoint, the connector skips that response without failing the sync.

## Streams

| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental | API Docs |
|-------------|-------------|------------|---------------------|----------------------|----------------------|
| accounting_accounts | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getledgeraccounts) |
| accounting_bills | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getbillscollection) |
| accounting_charges | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getaccountingchargescollection) |
| accounting_deposits | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getalldeposits-1) |
| accounting_deposits_payments | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getdepositpayments) |
| accounting_items | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getitemscollection) |
| accounting_transactions | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getaccountingtransactionscollection) |
| booking_fees | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getbookingfees) |
| charges | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getchargescollection) |
| companies | id | DefaultPaginator | ✅ |  ✅  | [Link](https://developer.trackhs.com/reference/getcompanies) |
| contacts | id | DefaultPaginator | ✅ |  ✅  | [Link](https://developer.trackhs.com/reference/getcontacts) |
| contacts_companies | contactId.companyId | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getcontactcompanies) |
| contacts_pii_redacted | id | DefaultPaginator | ✅ |  ✅  | [Link](https://developer.trackhs.com/reference/getcontacts) |
| contracts | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getownercontractcollection) |
| crm_company_attachment | company_id.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getcompanyattachments) |
| crm_tasks | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/gettasks) |
| custom_fields | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getcustomfields) |
| date_groups | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getdategroupcollection) |
| documents | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getalldocuments) |
| folios | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getfolioscollection) |
| folios_events | folio_id.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getfolioevents) |
| folios_events_v2 | folio_id.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/listfolioevents) |
| folios_logs | folio_id.id | DefaultPaginator | ✅ |  ❌  | Undocumented |
| folios_rules | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getfoliorulescollection) |
| folios_transactions | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getfolioidtransactionscollection) |
| fractionals | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/get-pms-fractionals) |
| fractionals_inventory | fraction_id.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/get-pms-fractionals-fractionalid-invetories) |
| fractionals_owners | fraction_id.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/get-pms-fractionals-owners) |
| groups | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getgroupscollection) |
| groups_blocks | group_id.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getgroupblockmappingcollection) |
| groups_breakdown | group_id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getgroupbreakdown) |
| groups_tags | group_id.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getgrouptagmappingcollection) |
| housekeeping_clean_types | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getcleantypes) |
| housekeeping_task_list | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getalltasklists) |
| housekeeping_work_orders | id | DefaultPaginator | ✅ |  ✅  | [Link](https://developer.trackhs.com/reference/getworkorders) |
| housekeeping_zones | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/gethousekeepingzonescollection) |
| lodging_types | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getlodgingtypescollection) |
| maintenance_problems | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getmaintenanceproblemscollection) |
| maintenance_work_orders | id | DefaultPaginator | ✅ |  ✅  | [Link](https://developer.trackhs.com/reference/getmaintworkorders) |
| nodes | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getnodes) |
| nodes_availability | node_id.date | No pagination | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getv2nodeavailability) |
| nodes_types | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getallnodetypes) |
| owners | id | DefaultPaginator | ✅ |  ✅  | [Link](https://developer.trackhs.com/reference/getownercollection) |
| owners_contracts | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getownercontractcollection) |
| owners_pii_redacted | id | DefaultPaginator | ✅ |  ✅  | [Link](https://developer.trackhs.com/reference/getownercollection) |
| owners_statements | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/get-pms-statements) |
| owners_statements_transactions | statement_id.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getstatementtransactionscollection) |
| owners_units | ownerId.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getownerunitscollection) |
| promo_codes | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/openapi/v2-pms-promo-codes-api.json) |
| quotes | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getquotescollectionv2) |
| rate_types | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getallratetypes) |
| reservations | id | Elastic Search PIT | ✅ |  ✅  | [Link](https://developer.trackhs.com/reference/getreservations) |
| reservations_booking_fees | reservation_id.id | DefaultPaginator | ✅ |  ❌  | Undocumented |
| reservations_cancellation_policies | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getcancellationpolicies) |
| reservations_cancellation_reasons | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getcancellationreasons) |
| reservations_discount_reasons | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getdiscountreasons) |
| reservations_fees | reservation_id.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getreservationfees) |
| reservations_guarantee_policies | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/get-pms-reservations-policies-guaranties) |
| reservations_tags | reservation_id.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getv1reservationtags) |
| reservations_types | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getreservationtypes) |
| reservations_v2 | id | Elastic Search PIT | ✅ |  ✅  | [Link](https://developer.trackhs.com/reference/getreservationsv2) |
| reviews | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getreviewscollection) |
| roles | id | DefaultPaginator | ✅ |  ❌  | Undocumented |
| suspend_code_reasons | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getsuspendcodereasons) |
| tags | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/gettagscollection) |
| tax_districts | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/gettaxdistrictscollection) |
| tax_policies | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/gettaxpolicycollection) |
| taxes | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/gettaxcollection) |
| travel_insurance_products | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/gettravelinsuranceproducts) |
| units | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getchannelunits) |
| units_amenities | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getunitamenities) |
| units_amenity_groups | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getunitamenitygroups) |
| units_availability | unit_id.date | No pagination | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getunitavailabilityv2) |
| units_bed_types | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getbedtypescollection) |
| units_blocks | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getunitblockscollection) |
| units_channel | unit_id.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getunitchannelunitcollection) |
| units_daily_pricing_parent | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getchannelunits) |
| units_daily_pricing_v2 | unit_id.rateTypeId | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getv2unitdailypricing) |
| units_taxes | unit_id.id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getunitchanneltaxcollection) |
| units_taxes_parent | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getchannelunits) |
| units_types | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getunittypes-2) |
| units_types_daily_pricing_parent | id | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getunittypes-2) |
| units_types_daily_pricing_v2 | unit_type_id.rateTypeId | DefaultPaginator | ✅ |  ❌  | [Link](https://developer.trackhs.com/reference/getv2unittypedailypricing) |
| users | id | DefaultPaginator | ✅ |  ❌  | Undocumented |
| users_pii_redacted | id | DefaultPaginator | ✅ |  ❌  | Undocumented |

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version | Date | Subject |
| ------------------ | ------------ | ---------------- |
| 5.1.0 | 2026-12-16 | [94354](https://github.com/airbytehq/airbyte/pull/94354): Added `reservations_booking_fees`, which reads an endpoint that Track doesn't document, `folios_events`, which reads every folio event, and `folios_events_v2`, which reads folio events from Track's v2 endpoint. The events overlap with `folios_events`, and each stream carries fields the other lacks. Filter on `type = 'note'` for reservation notes, which Track's changelog lists as [removed](https://developer.trackhs.com/changelog/2025-01-092). `folios_logs` now includes `params`, which changes the `_airbyte_record_md5` of its records once. `reservations` reads 50 records per page instead of 100, to shorten the time between scroll requests. `reservations_fees`, `reservations_tags` and `reservations_booking_fees` skip only the 404 for a missing reservation. |
| 4.6.0 | 2026-12-14 | [94344](https://github.com/airbytehq/airbyte/pull/94344): Added an `_airbyte_record_md5` field, a hash of the record contents, to every stream to detect changes that Track doesn't reflect in `updatedAt`. |
| 4.5.0 | 2026-12-09 | [94094](https://github.com/airbytehq/airbyte/pull/94094): Added `units_availability` and `nodes_availability` streams and a `unit_id` field to `groups_blocks`. `reservations` and `reservations_v2` now restart from the first page when Track returns HTTP 422 "Scroll ID has expired." The `users` and `users_pii_redacted` streams now send `page=1` on the first request. |
| 4.4.0 | 2026-11-11 | [91833](https://github.com/airbytehq/airbyte/pull/91833): Added housekeeping zones and reservation fees and tags streams. `units_daily_pricing_parent` and `units_types_daily_pricing_parent` no longer drop units and unit types without a lodging type, so they now emit the same records as `units` and `units_types`; `units_daily_pricing_v2` and `units_types_daily_pricing_v2` now include those units' rates. |
| 4.3.22 | 2026-10-20 | Update dependencies |
| 4.3.21 | 2026-10-13 | Update dependencies |
| 4.3.20 | 2026-10-12 | Mark `api_key` as `airbyte_secret` |
| 4.3.19 | 2026-10-06 | Update dependencies |
| 4.3.18 | 2026-09-29 | Update dependencies |
| 4.3.17 | 2026-09-22 | Update dependencies |
| 4.3.16 | 2026-09-15 | Update dependencies |
| 4.3.15 | 2026-09-08 | Update dependencies |
| 4.3.14 | 2026-08-18 | Update dependencies |
| 4.3.13 | 2026-08-11 | Update dependencies |
| 4.3.12 | 2026-08-04 | Update dependencies |
| 4.3.11 | 2026-07-28 | Update dependencies |
| 4.3.10 | 2026-07-21 | Update dependencies |
| 4.3.9 | 2026-07-14 | Update dependencies |
| 4.3.8 | 2026-06-30 | Update dependencies |
| 4.3.7 | 2026-06-23 | Update dependencies |
| 4.3.6 | 2026-06-16 | Update dependencies |
| 4.3.5 | 2026-06-09 | Update dependencies |
| 4.3.4 | 2026-06-02 | Update dependencies |
| 4.3.3 | 2026-04-28 | Update dependencies |
| 4.3.2 | 2026-04-21 | Update dependencies |
| 4.3.1 | 2025-11-30 | Fix travel insurance products record selector path |
| 4.3.0 | 2025-09-30 | Improve 404 err handling for units pricing, drop unneeded parent streams, rename units pricing parent streams |
| 4.2.0 | 2025-07-20 | Improved reservations & reservations_v2 scroll index handling; add folios_transactions stream |
| 4.1.0 | 2025-06-30 | Fix error handler, add scroll parameter for reservations endpoints, add booking fees endpoint, schema updates |
| 4.0.0 | 2025-03-30 | Prune units schema; fix docs; update error handler; diable connector auto schema determination |
| 3.0.0 | 2025-02-26 | Drop redundant streams & omit unneeded sensitive fields from accounting_* streams |
| 2.0.0 | 2025-02-13 | Rename and alphabetize folio_id stream |
| 1.0.0 | 2025-01-16 | Fix housekeeping_work_orders incremental field; add reservations endpoint |
| 0.1.0 | 2025-01-16 | Move kebab case streams to snake case; alphabetize streams |
| 0.0.1 | 2024-10-18 | Initial release by [@blakeflei](https://github.com/blakeflei) via Connector Builder|

</details>
