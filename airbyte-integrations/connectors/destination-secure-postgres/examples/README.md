# Secure Postgres examples

All resource names and connection values here are examples. Supply deployment
credentials separately and adjust the policy to the actual source catalog.
See the [connector README](../README.md) for the current runtime contract.

| File | Use |
|---|---|
| [encryption-config.json](encryption-config.json) | Current encryption v2 object for whole-column selections; insert under the destination's `encryption` property |
| [issues-nested-encryption.json](issues-nested-encryption.json) | Current encryption v2 object selecting a nested JSON value |
| [raw-destination-config.json](raw-destination-config.json) | Example destination settings with legacy raw storage and encryption v2; complete connection/authentication settings for the deployment |
| [profiles-v1.json](profiles-v1.json) | Current field profile registry schema version 1; mount at `AIRBYTE_ENCRYPTION_PROFILES_PATH` |
| [users-schema-v1.json](users-schema-v1.json), [issues-nested-schema-v1.json](issues-nested-schema-v1.json) | Historical manifest examples retained as development artifacts; not inputs to the current v2 write pipeline |

The catalog and v2 policies now determine the encryption plan. Do not mount a
historical manifest or add an `approved_manifest` setting to configure current
syncs. Profile registry version 1 is still current and is independent of the
encryption configuration version.
