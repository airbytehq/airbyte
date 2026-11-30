# Contributing to source-asana

For general guidance on contributing to Airbyte connectors, see the [Connector Development documentation](https://docs.airbyte.com/connector-development/).

## Incremental Stream Considerations

The Asana API supports `modified_since` filtering on tasks and other endpoints. PR airbytehq/airbyte#76838 (in flight) adds incremental sync for the `tasks` stream.

The opt-in `goals` and `time_periods` streams are declarative Full Refresh streams. They request nested metric and fiscal-period fields explicitly. Their workspace enumeration and list requests use `goal_error_handler` to report entitlement and permission errors. Each workspace has its own offset cursor, and a null `next_page` ends pagination. Business date fields are preserved as dates.

**Connector type:** Manifest-only (declarative CDK), defined in the root `manifest.yaml`.

**Analysis status:** All streams currently use full refresh.

### Future incremental stream candidates

- Incremental support is deferred until after the manifest-only migration.

## Request fields

Each stream sets `retriever.requester.request_parameters.opt_fields`. Preserve schema property order:
scalars and scalar arrays use the property name; objects and arrays of objects use `property.gid`.
For tasks, use bare `custom_fields`, `hearts.user.gid`, `likes.user.gid`, and
`memberships.(project|section).gid`. For users, use bare `photo`.
Requester references merge shallowly, so every stream's requester override must include its complete request parameter map.
When changing schemas, update the stream's `opt_fields` and `unit_tests/opt_fields_1.7.2.json`; `test_opt_fields_match_schema` fails until both match the schema.
