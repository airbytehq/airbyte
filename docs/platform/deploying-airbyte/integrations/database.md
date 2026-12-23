---
products: oss-community
---

# External Database

For production deployments, we recommend using a dedicated database instance for better reliability, and backups (such as AWS RDS or GCP Cloud SQL) instead of the default internal Postgres database (`airbyte/db`) that Airbyte spins up within the Kubernetes cluster.

The following instructions assume that you've already configured a Postgres instance:

## Supported Postgres versions

Airbyte requires Postgres 13 or later. Airbyte tests its deployments through Postgres 17. Newer versions may work, but Airbyte doesn't test them.

## Secrets

With Helm chart V2, you can supply database credentials in a Kubernetes Secret or set `global.database.user` and `global.database.password` directly in `values.yaml`. For direct values, leave the Secret name and key overrides unset so Helm writes the credentials to `<release>-airbyte-secrets`.

To use your own Secret, set `global.database.secretName`. If it isn't set, the chart uses `global.secretName` before falling back to the Helm-created Secret. The default keys for the primary database are `DATABASE_USER` and `DATABASE_PASSWORD`. This example uses custom key names that match the values below:

```yaml
apiVersion: v1
kind: Secret
metadata:
  name: airbyte-config-secrets
type: Opaque
stringData:
  database-user: "<username>"
  database-password: "<password>"
```

## Values

Add the external database details to your `values.yaml` file and turn off the internal Postgres database. This example uses the Secret from the previous section and reuses its primary credentials for the replica references:

```yaml title="values.yaml"
postgresql:
  enabled: false

global:
  database:
    type: external

    secretName: airbyte-config-secrets
    host: "<database-host>"
    port: 5432
    name: "<database-name>"
    userSecretKey: database-user
    passwordSecretKey: database-password
    replica:
      userSecretKey: database-user
      passwordSecretKey: database-password
```

## Read replica

If you have a read replica, set `global.database.replica.url` to its JDBC URL. If you omit it, the chart uses the primary database URL.

When Helm creates the Secret, it uses `global.database.replica.user` and `global.database.replica.password` if set, or the primary credentials otherwise. When you supply your own Secret, the chart reads the replica credentials from that same Secret. It expects `CONFIG_DATABASE_REPLICA_USER` and `CONFIG_DATABASE_REPLICA_PASSWORD` by default, even if you don't configure a replica. If you set `global.cloudSqlProxy.enabled: true`, the chart omits these credential references.

If your Secret only contains the primary credentials, set `global.database.replica.userSecretKey` and `global.database.replica.passwordSecretKey` to the primary key names, as in the example. If you use the default primary names, point them to `DATABASE_USER` and `DATABASE_PASSWORD`, respectively. Alternatively, add both replica keys to the Secret with the appropriate credentials.
