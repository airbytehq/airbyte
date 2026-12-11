# Rootly
## Overview

The Rootly source supports _Full Refresh_ as well as _Incremental_ syncs.
Documentation: https://rootly.com/api#/

## Configuration

| Input | Type | Description | Default Value |
|-------|------|-------------|---------------|
| `api_key` | `string` | API Key.  |  |
| `start_date` | `string` | Start date.  |  |
| `schedule_from` | `string` | Optional start of the shifts and on-call time range, in UTC. |  |
| `schedule_to` | `string` | Optional end of the shifts and on-call time range, in UTC. |  |

## Streams
| Stream Name | Primary Key | Pagination | Supports Full Sync | Supports Incremental |
|-------------|-------------|------------|---------------------|----------------------|
| dashboards | id | DefaultPaginator | ✅ |  ✅  |
| incidents | id | DefaultPaginator | ✅ |  ✅  |
| authorizations | id | DefaultPaginator | ✅ |  ✅  |
| dashboards_panels | id | DefaultPaginator | ✅ |  ✅  |
| users | id | DefaultPaginator | ✅ |  ✅  |
| incident_types | id | DefaultPaginator | ✅ |  ✅  |
| ip_ranges | id | DefaultPaginator | ✅ |  ❌  |
| users_notification_rules | id | DefaultPaginator | ✅ |  ✅  |
| teams | id | DefaultPaginator | ✅ |  ✅  |
| sub_statuses | id | DefaultPaginator | ✅ |  ✅  |
| incidents_sub_statuses | id | DefaultPaginator | ✅ |  ✅  |
| incident_roles | id | DefaultPaginator | ✅ |  ✅  |
| post_mortems | id | DefaultPaginator | ✅ |  ✅  |
| status-pages | id | DefaultPaginator | ✅ |  ✅  |
| severities | id | DefaultPaginator | ✅ |  ✅  |
| services | id | DefaultPaginator | ✅ |  ✅  |
| incident_permission_sets | id | DefaultPaginator | ✅ |  ✅  |
| incident_permission_sets_resources | id | DefaultPaginator | ✅ |  ✅  |
| incident_permission_sets_booleans | id | DefaultPaginator | ✅ |  ✅  |
| roles | id | DefaultPaginator | ✅ |  ✅  |
| incidents_events | id | DefaultPaginator | ✅ |  ✅  |
| workflows | id | DefaultPaginator | ✅ |  ✅  |
| workflow_groups | id | DefaultPaginator | ✅ |  ✅  |
| workflows_tasks | id | DefaultPaginator | ✅ |  ✅  |
| form_sets | id | DefaultPaginator | ✅ |  ✅  |
| form_fields | id | DefaultPaginator | ✅ |  ✅  |
| playbooks | id | DefaultPaginator | ✅ |  ✅  |
| incidents_action_items | id | DefaultPaginator | ✅ |  ✅  |
| retrospective_configurations | id | DefaultPaginator | ✅ |  ✅  |
| retrospective_processes | id | DefaultPaginator | ✅ |  ✅  |

| action_items | id | Page number | ✅ | ❌ |
| ai_sre_instructions | id | None | ✅ | ❌ |
| ai_sre_investigation_rules | id | Page number | ✅ | ❌ |
| ai_automations | id | Page number | ✅ | ❌ |
| ai_automations_slack_channels | id | Page number | ✅ | ❌ |
| ai_automations_slack_users | id | Page number | ✅ | ❌ |
| ai_automations_slack_user_groups | id | Page number | ✅ | ❌ |
| ai_investigations | id | Page number | ✅ | ❌ |
| ai_skills | id | Page number | ✅ | ❌ |
| ai_tool_call_events | id | Page number | ✅ | ❌ |
| alert_events | id | Cursor | ✅ | ❌ |
| alert_fields | id | Page number | ✅ | ❌ |
| alert_groups | id | None | ✅ | ❌ |
| alert_routes | id | Page number | ✅ | ❌ |
| alert_routing_rules | id | Page number | ✅ | ❌ |
| alert_sources | id | Page number | ✅ | ❌ |
| alert_urgencies | id | Page number | ✅ | ❌ |
| alerts | id | Page number | ✅ | ✅ |
| audits | id | Page number | ✅ | ❌ |
| catalog_checklist_templates | id | Page number | ✅ | ❌ |
| catalog_entity_checklists | id | Page number | ✅ | ❌ |
| catalogs | id | Page number | ✅ | ❌ |
| causes | id | Page number | ✅ | ❌ |
| causes_properties | id | Page number | ✅ | ❌ |
| communications_groups | id | Page number | ✅ | ❌ |
| communications_stages | id | Page number | ✅ | ❌ |
| communications_templates | id | Page number | ✅ | ❌ |
| communications_types | id | Page number | ✅ | ❌ |
| custom_forms | id | Page number | ✅ | ❌ |
| environments | id | Page number | ✅ | ❌ |
| environments_properties | id | Page number | ✅ | ❌ |
| escalation_policies | id | Page number | ✅ | ❌ |
| functionalities | id | Page number | ✅ | ❌ |
| functionalities_properties | id | Page number | ✅ | ❌ |
| heartbeats | id | Page number | ✅ | ❌ |
| incident_types_properties | id | Page number | ✅ | ❌ |
| live_call_routers | id | Page number | ✅ | ❌ |
| on_call_roles | id | Page number | ✅ | ❌ |
| oncalls | id | None | ✅ | ❌ |
| post_mortem_templates | id | Page number | ✅ | ❌ |
| pulses | id | Page number | ✅ | ❌ |
| schedules | id | Page number | ✅ | ❌ |
| services_properties | id | Page number | ✅ | ❌ |
| shifts | id | Page number | ✅ | ❌ |
| slas | id | Page number | ✅ | ❌ |
| statuses | id | Page number | ✅ | ❌ |
| teams_properties | id | Page number | ✅ | ❌ |
| ai_automations_runs | id | Page number | ✅ | ❌ |
| ai_skills_versions | id | Page number | ✅ | ❌ |
| alerts_events | id | Page number | ✅ | ❌ |
| catalogs_entities | id | Page number | ✅ | ❌ |
| escalation_policies_escalation_levels | id | Page number | ✅ | ❌ |
| escalation_policies_escalation_paths | id | Page number | ✅ | ❌ |
| escalation_paths_escalation_levels | id | Page number | ✅ | ❌ |
| form_fields_options | id | Page number | ✅ | ❌ |
| form_fields_placements | id | Page number | ✅ | ❌ |
| form_fields_positions | id | Page number | ✅ | ❌ |
| form_field_placements_condition_groups | id | Page number | ✅ | ❌ |
| form_field_placements_conditions | id | Page number | ✅ | ❌ |
| form_sets_conditions | id | Page number | ✅ | ❌ |
| incident_roles_incident_role_tasks | id | Page number | ✅ | ❌ |
| incidents_alerts | incident_id, id | Page number | ✅ | ❌ |
| incidents_feedbacks | id | Page number | ✅ | ❌ |
| incidents_form_field_selections | id | Page number | ✅ | ❌ |
| incidents_status_page_events | id | Page number | ✅ | ❌ |
| playbooks_playbook_tasks | id | Page number | ✅ | ❌ |
| post_mortems_comments | id | Page number | ✅ | ❌ |
| retrospective_processes_groups | id | Page number | ✅ | ❌ |
| retrospective_processes_retrospective_steps | id | Page number | ✅ | ❌ |
| retrospective_process_groups_steps | id | Page number | ✅ | ❌ |
| schedules_on_call_shadows | id | Page number | ✅ | ❌ |
| schedules_override_shifts | id | Page number | ✅ | ❌ |
| schedules_schedule_rotations | id | Page number | ✅ | ❌ |
| schedules_shift_coverage_requests | id | Page number | ✅ | ❌ |
| schedule_rotations_schedule_rotation_active_days | id | Page number | ✅ | ❌ |
| schedule_rotations_schedule_rotation_users | id | Page number | ✅ | ❌ |
| status_pages_announcements | id | Page number | ✅ | ❌ |
| status_pages_component_groups | id | Page number | ✅ | ❌ |
| status_pages_components | id | Page number | ✅ | ❌ |
| status_pages_teams | id | Page number | ✅ | ❌ |
| status_pages_templates | id | Page number | ✅ | ❌ |
| workflows_action_item_form_field_conditions | id | Page number | ✅ | ❌ |
| workflows_form_field_conditions | id | Page number | ✅ | ❌ |
| workflows_workflow_runs | id | Page number | ✅ | ❌ |

### Stream behavior

- `alerts` supports incremental sync on `updated_at`. `alert_events` uses Rootly's cursor-paginated organization-wide feed. It supports full refresh so edits to older events are included.
- `action_items` reads organization-wide incident action items. `incidents_action_items` remains available for existing connections.
- Join `incidents_form_field_selections.attributes.incident_id` to `incidents.id` and `incidents_form_field_selections.attributes.form_field_id` to `form_fields.id` to report on incident form field values.
- Shifts and on-call coverage are snapshots. Without explicit boundaries, `shifts` uses a 30-day window starting at midnight UTC and `oncalls` returns current coverage. A single boundary requests coverage at that instant. Use a range of up to two months for `shifts`.
- The API key needs access to each selected stream. Some resources require a Rootly feature or a particular role. Alert source and heartbeat streams omit credentials and ingestion addresses.

## IP allow list

If you use Airbyte Cloud and your organization restricts access to specific IPs, add the [Airbyte Cloud IP addresses](https://docs.airbyte.com/platform/operating-airbyte/ip-allowlist) to your allow list.

## Changelog

<details>
  <summary>Expand to review</summary>

| Version          | Date              | Pull Request | Subject        |
|------------------|-------------------|--------------|----------------|
| 0.1.0 | 2026-12-01 | [94113](https://github.com/airbytehq/airbyte/pull/94113) | Add replication streams for alerts, on-call, incident form fields, catalogs, and more. |
| 0.0.75 | 2026-11-17 | [93352](https://github.com/airbytehq/airbyte/pull/93352) | Update dependencies |
| 0.0.74 | 2026-11-10 | [91696](https://github.com/airbytehq/airbyte/pull/91696) | Update dependencies |
| 0.0.73 | 2026-11-03 | [90937](https://github.com/airbytehq/airbyte/pull/90937) | Replace single-child composite error handlers with their child handler; no behavior change |
| 0.0.72 | 2026-11-03 | [90719](https://github.com/airbytehq/airbyte/pull/90719) | Update dependencies |
| 0.0.71 | 2026-10-20 | [89368](https://github.com/airbytehq/airbyte/pull/89368) | Update dependencies |
| 0.0.70 | 2026-10-13 | [88778](https://github.com/airbytehq/airbyte/pull/88778) | Update dependencies |
| 0.0.69 | 2026-10-06 | [88003](https://github.com/airbytehq/airbyte/pull/88003) | Update dependencies |
| 0.0.68 | 2026-09-29 | [87318](https://github.com/airbytehq/airbyte/pull/87318) | Update dependencies |
| 0.0.67 | 2026-09-22 | [86790](https://github.com/airbytehq/airbyte/pull/86790) | Update dependencies |
| 0.0.66 | 2026-09-15 | [86232](https://github.com/airbytehq/airbyte/pull/86232) | Update dependencies |
| 0.0.65 | 2026-09-08 | [85645](https://github.com/airbytehq/airbyte/pull/85645) | Update dependencies |
| 0.0.64 | 2026-08-18 | [84760](https://github.com/airbytehq/airbyte/pull/84760) | Update dependencies |
| 0.0.63 | 2026-08-11 | [84112](https://github.com/airbytehq/airbyte/pull/84112) | Update dependencies |
| 0.0.62 | 2026-08-04 | [83590](https://github.com/airbytehq/airbyte/pull/83590) | Update dependencies |
| 0.0.61 | 2026-07-28 | [83088](https://github.com/airbytehq/airbyte/pull/83088) | Update dependencies |
| 0.0.60 | 2026-07-21 | [82566](https://github.com/airbytehq/airbyte/pull/82566) | Update dependencies |
| 0.0.59 | 2026-07-14 | [81999](https://github.com/airbytehq/airbyte/pull/81999) | Update dependencies |
| 0.0.58 | 2026-06-30 | [81248](https://github.com/airbytehq/airbyte/pull/81248) | Update dependencies |
| 0.0.57 | 2026-06-23 | [80621](https://github.com/airbytehq/airbyte/pull/80621) | Update dependencies |
| 0.0.56 | 2026-06-16 | [80047](https://github.com/airbytehq/airbyte/pull/80047) | Update dependencies |
| 0.0.55 | 2026-06-09 | [79507](https://github.com/airbytehq/airbyte/pull/79507) | Update dependencies |
| 0.0.54 | 2026-06-02 | [78948](https://github.com/airbytehq/airbyte/pull/78948) | Update dependencies |
| 0.0.53 | 2026-04-28 | [77412](https://github.com/airbytehq/airbyte/pull/77412) | Update dependencies |
| 0.0.52 | 2026-04-21 | [76735](https://github.com/airbytehq/airbyte/pull/76735) | Update dependencies |
| 0.0.51 | 2026-03-31 | [75852](https://github.com/airbytehq/airbyte/pull/75852) | Update dependencies |
| 0.0.50 | 2026-03-17 | [74970](https://github.com/airbytehq/airbyte/pull/74970) | Update dependencies |
| 0.0.49 | 2026-03-10 | [74690](https://github.com/airbytehq/airbyte/pull/74690) | Update dependencies |
| 0.0.48 | 2026-02-24 | [73742](https://github.com/airbytehq/airbyte/pull/73742) | Update dependencies |
| 0.0.47 | 2026-02-17 | [73487](https://github.com/airbytehq/airbyte/pull/73487) | Update dependencies |
| 0.0.46 | 2026-02-10 | [73159](https://github.com/airbytehq/airbyte/pull/73159) | Update dependencies |
| 0.0.45 | 2026-02-03 | [72565](https://github.com/airbytehq/airbyte/pull/72565) | Update dependencies |
| 0.0.44 | 2026-01-20 | [72105](https://github.com/airbytehq/airbyte/pull/72105) | Update dependencies |
| 0.0.43 | 2026-01-14 | [71514](https://github.com/airbytehq/airbyte/pull/71514) | Update dependencies |
| 0.0.42 | 2025-12-18 | [70738](https://github.com/airbytehq/airbyte/pull/70738) | Update dependencies |
| 0.0.41 | 2025-11-25 | [69970](https://github.com/airbytehq/airbyte/pull/69970) | Update dependencies |
| 0.0.40 | 2025-11-18 | [69698](https://github.com/airbytehq/airbyte/pull/69698) | Update dependencies |
| 0.0.39 | 2025-10-29 | [68915](https://github.com/airbytehq/airbyte/pull/68915) | Update dependencies |
| 0.0.38 | 2025-10-21 | [68433](https://github.com/airbytehq/airbyte/pull/68433) | Update dependencies |
| 0.0.37 | 2025-10-14 | [67924](https://github.com/airbytehq/airbyte/pull/67924) | Update dependencies |
| 0.0.36 | 2025-10-07 | [67225](https://github.com/airbytehq/airbyte/pull/67225) | Update dependencies |
| 0.0.35 | 2025-09-30 | [66857](https://github.com/airbytehq/airbyte/pull/66857) | Update dependencies |
| 0.0.34 | 2025-09-24 | [66635](https://github.com/airbytehq/airbyte/pull/66635) | Update dependencies |
| 0.0.33 | 2025-09-09 | [66112](https://github.com/airbytehq/airbyte/pull/66112) | Update dependencies |
| 0.0.32 | 2025-08-24 | [65467](https://github.com/airbytehq/airbyte/pull/65467) | Update dependencies |
| 0.0.31 | 2025-08-16 | [65033](https://github.com/airbytehq/airbyte/pull/65033) | Update dependencies |
| 0.0.30 | 2025-08-02 | [63961](https://github.com/airbytehq/airbyte/pull/63961) | Update dependencies |
| 0.0.29 | 2025-07-12 | [63034](https://github.com/airbytehq/airbyte/pull/63034) | Update dependencies |
| 0.0.28 | 2025-06-28 | [62279](https://github.com/airbytehq/airbyte/pull/62279) | Update dependencies |
| 0.0.27 | 2025-06-21 | [61813](https://github.com/airbytehq/airbyte/pull/61813) | Update dependencies |
| 0.0.26 | 2025-06-14 | [60584](https://github.com/airbytehq/airbyte/pull/60584) | Update dependencies |
| 0.0.25 | 2025-05-11 | [60207](https://github.com/airbytehq/airbyte/pull/60207) | Update dependencies |
| 0.0.24 | 2025-05-04 | [59597](https://github.com/airbytehq/airbyte/pull/59597) | Update dependencies |
| 0.0.23 | 2025-04-27 | [58986](https://github.com/airbytehq/airbyte/pull/58986) | Update dependencies |
| 0.0.22 | 2025-04-19 | [58420](https://github.com/airbytehq/airbyte/pull/58420) | Update dependencies |
| 0.0.21 | 2025-04-12 | [57955](https://github.com/airbytehq/airbyte/pull/57955) | Update dependencies |
| 0.0.20 | 2025-04-05 | [57294](https://github.com/airbytehq/airbyte/pull/57294) | Update dependencies |
| 0.0.19 | 2025-03-29 | [56765](https://github.com/airbytehq/airbyte/pull/56765) | Update dependencies |
| 0.0.18 | 2025-03-22 | [56191](https://github.com/airbytehq/airbyte/pull/56191) | Update dependencies |
| 0.0.17 | 2025-03-08 | [55531](https://github.com/airbytehq/airbyte/pull/55531) | Update dependencies |
| 0.0.16 | 2025-03-01 | [55012](https://github.com/airbytehq/airbyte/pull/55012) | Update dependencies |
| 0.0.15 | 2025-02-23 | [54604](https://github.com/airbytehq/airbyte/pull/54604) | Update dependencies |
| 0.0.14 | 2025-02-15 | [54004](https://github.com/airbytehq/airbyte/pull/54004) | Update dependencies |
| 0.0.13 | 2025-02-08 | [53502](https://github.com/airbytehq/airbyte/pull/53502) | Update dependencies |
| 0.0.12 | 2025-02-01 | [53017](https://github.com/airbytehq/airbyte/pull/53017) | Update dependencies |
| 0.0.11 | 2025-01-25 | [52484](https://github.com/airbytehq/airbyte/pull/52484) | Update dependencies |
| 0.0.10 | 2025-01-18 | [51851](https://github.com/airbytehq/airbyte/pull/51851) | Update dependencies |
| 0.0.9 | 2025-01-11 | [51301](https://github.com/airbytehq/airbyte/pull/51301) | Update dependencies |
| 0.0.8 | 2024-12-28 | [50735](https://github.com/airbytehq/airbyte/pull/50735) | Update dependencies |
| 0.0.7 | 2024-12-21 | [50262](https://github.com/airbytehq/airbyte/pull/50262) | Update dependencies |
| 0.0.6 | 2024-12-14 | [49717](https://github.com/airbytehq/airbyte/pull/49717) | Update dependencies |
| 0.0.5 | 2024-12-12 | [49355](https://github.com/airbytehq/airbyte/pull/49355) | Update dependencies |
| 0.0.4 | 2024-12-11 | [49063](https://github.com/airbytehq/airbyte/pull/49063) | Starting with this version, the Docker image is now rootless. Please note that this and future versions will not be compatible with Airbyte versions earlier than 0.64 |
| 0.0.3 | 2024-11-04 | [48240](https://github.com/airbytehq/airbyte/pull/48240) | Update dependencies |
| 0.0.2 | 2024-10-29 | [47833](https://github.com/airbytehq/airbyte/pull/47833) | Update dependencies |
| 0.0.1 | 2024-10-09 | [46669](https://github.com/airbytehq/airbyte/pull/46669) | Initial release by [@gemsteam](https://github.com/gemsteam) via Connector Builder |

</details>
