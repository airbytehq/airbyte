---
products: cloud
---

# Airbyte Embedded

Airbyte Embedded lets you add data replication to your product using the Airbyte API, without embedding the Airbyte UI. Your backend can provision a workspace per customer, then create and run connections in that workspace. Keep Application credentials and access tokens on your backend, not in the browser.

This walkthrough creates a Faker source and a Dev Null destination, then syncs ten synthetic user records. Dev Null discards the records; use an actual destination when you need to store customer data.

## Before you start

- Have an Airbyte organization with a plan that allows Application creation and an additional workspace. The user who owns the Application must be an **Organization Admin** in the organization where you create the workspace.
- In the Airbyte UI, go to **User settings** > **Applications** to [create an Application](/platform/using-airbyte/configuring-api-access). Save its client ID and secret securely.
- Use Bash, cURL, and `jq`. Export `CLIENT_ID` and `CLIENT_SECRET` from your secret store so `jq` can read them, and set `ORGANIZATION_ID` to your organization's ID.

The examples use the Cloud API base URL. The provisioning and sync requests were verified against a local build of the Cloud platform, not hosted Cloud. If you're using the same local development stack, set `API_URL=https://api.airbyte.dev/v1` instead.

```bash
API_URL=https://api.airbyte.com/v1
```

## 1. Get an access token

Exchange the Application credentials for a short-lived access token. Use the returned `expires_in` to decide when to refresh it; repeat this request when you need a new token.

```bash
ACCESS_TOKEN=$(
  jq -n '{client_id: env.CLIENT_ID, client_secret: env.CLIENT_SECRET,
    "grant-type": "client_credentials"}' |
    curl --fail-with-body --silent --show-error "$API_URL/applications/token" \
      --header 'Content-Type: application/json' --data-binary @- |
    jq -er '.access_token'
)
```

Define a helper for subsequent requests:

```bash
airbyte() {
  curl --fail-with-body --silent --show-error \
    --header @<(printf 'Authorization: Bearer %s\n' "$ACCESS_TOKEN") "$@"
}
```

## 2. Create a customer workspace

Pass `organizationId` explicitly so the workspace goes into the intended organization. Save the returned `workspaceId` and use it for both connectors.

```bash
WORKSPACE_ID=$(airbyte "$API_URL/workspaces" \
  --header 'Content-Type: application/json' \
  --data '{"name":"Example customer","organizationId":"'"$ORGANIZATION_ID"'"}' |
  jq -er '.workspaceId')
```

## 3. Create a source

Use the Faker connector definition and set `count` to ten.

```bash
SOURCE_ID=$(airbyte "$API_URL/sources" \
  --header 'Content-Type: application/json' \
  --data '{
    "name":"Example Faker",
    "workspaceId":"'"$WORKSPACE_ID"'",
    "definitionId":"dfd88b22-b603-4c3d-aad7-3701784586b1",
    "configuration":{"count":10}
  }' | jq -er '.sourceId')
```

## 4. Create a destination

Use the Dev Null connector definition in the same workspace. The silent configuration discards the example data without writing it to storage.

```bash
DESTINATION_ID=$(airbyte "$API_URL/destinations" \
  --header 'Content-Type: application/json' \
  --data '{
    "name":"Example Dev Null",
    "workspaceId":"'"$WORKSPACE_ID"'",
    "definitionId":"a7bcc9d8-13b3-4e49-b80d-d020b90045e3",
    "configuration":{"test_destination":{"test_destination_type":"SILENT"}}
  }' | jq -er '.destinationId')
```

## 5. Create a connection

Set a manual schedule and explicitly select only the `users` stream with the `full_refresh_overwrite` sync mode.

```bash
CONNECTION_ID=$(airbyte "$API_URL/connections" \
  --header 'Content-Type: application/json' \
  --data '{
    "name":"Example sync",
    "sourceId":"'"$SOURCE_ID"'",
    "destinationId":"'"$DESTINATION_ID"'",
    "schedule":{"scheduleType":"manual"},
    "configurations":{"streams":[{"name":"users","syncMode":"full_refresh_overwrite"}]}
  }' | jq -er '.connectionId')
```

## 6. Run and verify a sync

Start a sync and save the job ID. A successful response only means Airbyte accepted the job.

```bash
JOB_ID=$(airbyte "$API_URL/jobs" \
  --header 'Content-Type: application/json' \
  --data '{"connectionId":"'"$CONNECTION_ID"'","jobType":"sync"}' |
  jq -er '.jobId')
```

Poll the job until it reaches a terminal state or the polling window ends:

```bash
for ((i=0; i<48; ++i)); do
  JOB=$(airbyte "$API_URL/jobs/$JOB_ID") || break
  jq '{status,rowsSynced}' <<< "$JOB"
  case $(jq -r '.status' <<< "$JOB") in
    succeeded|failed|cancelled) break ;;
  esac
  sleep 10
done
```

Treat only `succeeded` as success. The local test ended with `{"status":"succeeded","rowsSynced":10}`. If the job is still running when the polling window ends, check the same job ID again rather than starting another sync.

## Optional: Check API-mode OAuth

Faker doesn't require OAuth. For an OAuth source, API-mode initiation requires the feature to be enabled for your organization. The following probe uses Google Ads and an example HTTPS callback. It doesn't create an OAuth source or complete provider consent.

```bash
curl --silent --show-error --write-out '\nHTTP %{http_code}\n' \
  --header @<(printf 'Authorization: Bearer %s\n' "$ACCESS_TOKEN") \
  --header 'Content-Type: application/json' \
  --data '{
    "sourceType":"google-ads",
    "workspaceId":"'"$WORKSPACE_ID"'",
    "redirectUrl":"https://example.com/oauth/callback",
    "clientType":"api"
  }' "$API_URL/sources/initiateOAuth"
```

The local probe returned HTTP `403` with a JSON error containing `type`, `title`, `status`, `detail`, and `message`. It did not return a consent URL. If you receive a `403`, confirm API-mode availability and workspace permissions before building an OAuth flow. See [Create OAuth sources](https://reference.airbyte.com/reference/creating-oauth-sources) for next steps.

## Clean up

Delete the resources in dependency order. If the access token expired, refresh it first.

```bash
airbyte --request DELETE "$API_URL/connections/$CONNECTION_ID"
airbyte --request DELETE "$API_URL/sources/$SOURCE_ID"
airbyte --request DELETE "$API_URL/destinations/$DESTINATION_ID"
airbyte --request DELETE "$API_URL/workspaces/$WORKSPACE_ID"
```

If you created an Application just for this walkthrough, delete it in **User settings** > **Applications**.
