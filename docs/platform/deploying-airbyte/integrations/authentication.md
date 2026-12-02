---
products: oss-community
---

# Authentication

Airbyte Core comes with built-in authentication based on the email provided at setup and a generated password. If you need to
view your password and you are running Airbyte through `abctl` you can run the following:

```shell
abctl local credentials
```

Which should output something similar to:

```shell
{
  "password": "password",
  "client-id": "client_id",
  "client-secret": "client_secret"
}
```

If you have deployed to your own Kubernetes cluster using Helm, then you can view your credentials by running the
following:

```shell
kubectl get secret airbyte-auth-secrets -n <YOUR_NAMESPACE> -o yaml
```

Which will return something similar to:

```shell
apiVersion: v1
data:
  instance-admin-client-id: Y2Q1ZTc4ZWEtMzkwNy00ZThmLWE1ZWMtMjIyNGVhZTFiYzcw
  instance-admin-client-secret: cmhvQkhCODlMRmh1REdXMWt3REpHZTJMaUd3N3c2MjU=
  instance-admin-password: d0V2bklvZEo1QUNHQnpPRWxrOWNSeHdFUGpJMWVzMWg=
kind: Secret
metadata:
  creationTimestamp: "2024-07-31T04:22:54Z"
  name: airbyte-auth-secrets
  namespace: airbyte-abctl
  resourceVersion: "600"
  uid: f47170eb-f739-4e58-9013-b7afb3ac336a
type: Opaque
```

These values are base64 encoded, to decode your password run the following:

```shell
echo 'cmhvQkhCODlMRmh1REdXMWt3REpHZTJMaUd3N3c2MjU=' | base64 -d
```

## Turning Off Authentication

There may be times when your wish to turn off authentication, for instance if you have already configured a proxy that
authenticates users with your organization's SSO. In these cases you can turn off Airbyte Core's authentication by adding the
following to your values.yaml file:

```yaml
global:
  auth:
    enabled: false
```

For users that are using the `abctl` tool you can apply this by running the following:

```shell
abctl local install --values ./values.yaml
```

## Setting a Password via Secrets

You can also control the default password by supplying your own values as a Kubernetes secret. Start by creating a file
called `secret.yaml` and add the following Kubernetes Secret into that file:

```yaml
apiVersion: v1
kind: Secret
metadata:
  name: airbyte-auth-secrets
type: Opaque
stringData:
  instance-admin-password: # password

  # Override these if you want to access the API with known credentials
  #instance-admin-client-id: # my-client-id
  #instance-admin-client-secret: # my-client-secret
```

If you are deploying Airbyte with `abctl` you can run:

```shell
abctl local install --secret secret.yaml
```

If you are deploying to your own Kubernetes cluster, run:

```shell
kubectl apply -f secret.yaml -n <YOUR_NAMESPACE>
```

You may need to restart the airbyte-server pod for the changes to take effect.

## Authentication secrets in Helm chart V2

The `bootloader` reads its initial credentials from a bootstrap Secret. Set `global.auth.secretName` to name that Secret. If you omit it, the chart uses `global.secretName`. If you don't set either value, Helm creates and uses `<release>-airbyte-secrets`.

| Default bootstrap key | Value in `values.yaml` | Key name override in `values.yaml` |
| --- | --- | --- |
| `AB_INSTANCE_ADMIN_PASSWORD` | `global.auth.instanceAdmin.password` | `global.auth.instanceAdmin.passwordSecretKey` |
| `AB_INSTANCE_ADMIN_CLIENT_ID` | `global.auth.instanceAdmin.clientId` | `global.auth.instanceAdmin.clientIdSecretKey` |
| `AB_INSTANCE_ADMIN_CLIENT_SECRET` | `global.auth.instanceAdmin.clientSecret` | `global.auth.instanceAdmin.clientSecretSecretKey` |
| `AB_JWT_SIGNATURE_SECRET` | `global.auth.security.jwtSignatureSecret` | `global.auth.security.jwtSignatureSecretSecretKey` |

Helm writes the values under the default keys in the chart-managed Secret. If you supply a bootstrap Secret or override a key name, make sure the referenced Secret contains all four keys. Missing keys prevent the pod from starting, but their values can be empty. By default, `global.auth.secretCreationEnabled` is `true`. For each key, the `bootloader` uses the input if it isn't blank. Otherwise, it keeps the existing managed value or generates a credential if there isn't one.

The `bootloader` writes the result to a separate managed Secret named `airbyte-auth-secrets` by default. To change that name, set `global.auth.managedSecretName`. Each instance administrator key name override applies to both Secrets. Without overrides, the managed keys are `instance-admin-password`, `instance-admin-client-id`, and `instance-admin-client-secret`. If you set `global.auth.secretCreationEnabled: false`, supply the managed Secret and its credentials yourself. Neither that setting nor `global.auth.enabled: false` removes the bootstrap Secret references.

The default managed JWT key is `jwt-signature-secret`. If you customize it, set `global.auth.security.jwtSignatureSecretKey` and `global.auth.security.jwtSignatureSecretSecretKey` to the same name. The first sets the managed key the `bootloader` writes. The second sets the managed key workloads read and the key that must exist in the bootstrap Secret.

## Cookie Security Settings

### Disabling Secure Cookies

For users running Airbyte on a non-localhost domain without HTTPS, secure cookies cannot be set. To disable secure cookies, update your `values.yaml` file with the following snippet:

```yaml
global:
  auth:
    security:
      cookieSecureSetting: "false"
```

This setting should only be used if HTTPS is not available, as it reduces security by allowing cookies to be transmitted over non-secure connections.

### Modifying Cookie SameSite Setting

By default, Airbyte Core uses a `cookieSameSiteSetting` of `"Strict"`. If you need to allow cookies to be sent in a cross-site context, you can change this setting to `"None"`. Update your `values.yaml` file with the following:

```yaml
global:
  auth:
    security:
      cookieSameSiteSetting: "None"
```

Note: Setting `cookieSameSiteSetting` to `"None"` may be necessary for certain integrations but should be used cautiously as it can make your application more susceptible to CSRF attacks. Make sure other security measures are in place if you configure this setting.

These changes will take effect the next time you deploy Airbyte using your updated `values.yaml` file.
