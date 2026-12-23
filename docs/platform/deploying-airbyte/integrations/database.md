---
products: oss-community
---

# External Database

For production deployments, we recommend using a dedicated database instance for better reliability, and backups (such as AWS RDS or GCP Cloud SQL) instead of the default internal Postgres database (`airbyte/db`) that Airbyte spins up within the Kubernetes cluster.

The following instructions assume that you've already configured a Postgres instance:

## Supported Postgres versions

Airbyte requires Postgres 13 or later. Airbyte tests its deployments through Postgres 17. Newer versions may work, but Airbyte doesn't test them.

## Secrets

```yaml
apiVersion: v1
kind: Secret
metadata:
  name: airbyte-config-secrets
type: Opaque
stringData:
  # Database Secrets
  database-user: ## e.g. airbyte
  database-password: ## e.g. password
```

## Values

Add external database details to your `values.yaml` file. This disables the default internal Postgres database (`airbyte/db`) and configures your external Postgres database.

Set `host`, `port`, and `name` in `values.yaml`. The Helm chart builds the database connection URL from these values in a ConfigMap, so a Kubernetes Secret cannot override them.

For credentials, Airbyte recommends creating your own Kubernetes Secret (such as [`airbyte-config-secrets`](#secrets)) and referencing it with `secretName`, `userSecretKey`, and `passwordSecretKey`. If you prefer to let the Helm chart manage the Secret, omit `secretName` and set `global.database.user` and `global.database.password` directly in `values.yaml`; the chart writes them to its own `<release>-airbyte-secrets` Secret.

```yaml title="values.yaml"
postgresql:
  enabled: false

global:
  database:
    type: external

    # -- Secret name where database credentials are stored
    secretName: "" # e.g. "airbyte-config-secrets"

    # -- The database host
    host: ""

    # -- The database port
    port: ""

    # -- The database name
    name: ""

    # -- The key within `secretName` where database user is stored
    userSecretKey: "" # e.g. "database-user"

    # -- The key within `secretName` where password is stored
    passwordSecretKey: "" # e.g."database-password"
```
