# Fusion archive toolkit

Shared environment configuration, object paths, metadata and Google Cloud Storage (GCS) uploads for destination archives.
This module has no dependency on either legacy or bulk CDK core/protocol models. Connectors
retain their serialization, schema descriptor, hashing, batching and success lifecycle logic.

The toolkit is published at `io.airbyte.bulk-cdk:bulk-cdk-toolkit-load-fusion:<load-cdk-version>`.
Use load CDK 1.2.0 or later for GCS.

## Configuration and APIs

`FusionConfiguration.fromEnvironment(env)` returns null unless `AIRBYTE_FUSION_GCS_ENABLED`
is `true` (case-insensitive). When enabled, it requires an absolute path in
`AIRBYTE_FUSION_GCS_TOKEN_FILE` and canonical UUIDs in
`AIRBYTE_{ORGANIZATION,WORKSPACE,SOURCE,CONNECTION,DESTINATION}_ID`. Only tests set
`AIRBYTE_FUSION_GCS_ENDPOINT` to point at a fake.

Platform supplies the token file on a read-only mount. The file has one of these forms:

```json
{"access_token":"<token>","expires_at":"2026-12-01T12:30:00Z","bucket":"<bucket>","object_prefix":"fusion/organizations/<org>/workspaces/<ws>/sources/<src>/connections/<conn>/destinations/<dest>/syncs/"}
```

```json
{"disabled":true,"reason":"<reason>"}
```

The disabled form turns off copies for the run. Otherwise, the bucket and base prefix come
from the file, and the scope must match the five IDs through the end of `syncs/`.
Unknown fields are ignored. A missing file at startup is retried for up to five minutes.
During a sync, Platform atomically replaces the token file. The uploader rereads it within
five minutes of the recorded expiration and waits for a usable token when at most one minute
remains. If no usable token arrives within ten minutes after expiry, the upload fails.
There is no fallback to an ambient identity.

`FusionPaths.run(config, namespace: String?, streamName, runId, epochSeconds)` returns:

```text
{prefix}/organizations/{id}/workspaces/{id}/sources/{id}/connections/{id}/destinations/{id}/syncs/streams/{escaped_namespace}/{escaped_name}/runs/{run_id}/{epoch}/
```

Namespace components are encoded without collisions:

- Null namespace: literal `~null`.
- Empty namespace: literal `~empty`.
- Nonempty namespace: `escape(namespace).replace("~", "%7E")`. `escape` percent-encodes
  UTF-8 bytes with uppercase hexadecimal, preserving ASCII letters, digits, `-`, `_`, `~`,
  and dots except when the entire component is `.` or `..`. Then every literal tilde is
  encoded as `%7E`, reserving the sentinel spelling for null and empty namespaces only.
  Thus namespace `~null` becomes `%7Enull`, `~empty` becomes `%7Eempty`, and literal
  `%7Enull` becomes `%257Enull`. Slashes are `%2F`; `é` becomes `%C3%A9`.

Stream names use the unchanged `escape(streamName)` encoding, including literal tildes.
Namespace and name are separate components, so identical names in different namespaces
have distinct paths. This is the only supported layout; every caller must supply the
original namespace, including null when the source provides none.

Run paths reserve `batches/{uuid}.jsonl.gz` after the run path and reject keys exceeding
1024 UTF-8 bytes before upload. The path includes the encoded namespace
in that limit; exactly 1024 bytes is allowed.

`FusionSchema.fromConfiguredStream(configuredStream: JsonNode)` extracts the original
`stream.json_schema`, `primary_key` and `cursor_field` into `source_schema`, `primary_key`
and `cursor`. Missing keys/cursors become empty lists; schema annotations are preserved.
Use your JSON mapper to turn the configured protocol stream into a tree, then combine this
map with the connector descriptor.

`FusionMetadata(config, runId, epochSeconds)` exposes:

- `schema(descriptor, schemaId, generationId, syncId)`: adds authoritative identity,
  run, schema and generation fields. Descriptor must contain `source_schema`, `primary_key`,
  and `cursor`; connector-specific fields are retained.
- `streamComplete(jobId, minGenerationId = null)`: returns `job_id` and adds
  `min_generation_id` when the minimum generation is zero or greater.
- `batch(streamKey, generationId, syncId, schemaId, recordCount: Long, batchId)`:
  shared GCS custom metadata.

`FusionUploader` exposes asynchronous file and JSON byte uploads. `GcsFusionUploader(config)`
writes file objects as `application/gzip` without a content encoding and JSON objects as
`application/json`. Every upload is create-only (`ifGenerationMatch=0`) and sends a CRC32C.
An existing object fails the upload unless the immediately preceding attempt may have
succeeded without a response. The scoped token can't overwrite, read, list, or delete objects.
Serialize metadata with the connector's existing JSON mapper. Await uploads before emitting
successful state and write `{runPath}batches/stream_complete.json` only after successful
stream completion, including empty streams.

## Controlled uploads in connector tests

The Java test fixtures variant provides a Kotlin helper with Java concurrency primitives
and no dependency on core CDK or coroutines:

```kotlin
testImplementation(testFixtures("io.airbyte.bulk-cdk:bulk-cdk-toolkit-load-fusion:<load-cdk-version>"))
```

Inject `io.airbyte.cdk.fusion.testing.ControlledFusionUploader` into the connector's real
copy service. Run the operation under test on a separate worker, then on the test thread:

```kotlin
val upload = uploader.awaitUpload(10, TimeUnit.SECONDS)
assertArrayEquals(expectedBytes, upload.bytes)
assertEquals(expectedKey, upload.key)
upload.result.complete(Unit) // Or completeExceptionally(error) to exercise failure.
```

`Upload` contains `path`, `key`, copied `metadata`, captured `bytes`, and a
`CompletableFuture<Unit>` named `result`. `awaitUpload` consumes the next started file
upload from a blocking queue and throws `TimeoutException` if none arrives. `uploads`
retains a thread-safe list snapshot of all requests. JSON uploads complete immediately;
`jsonUploads` captures their keys and copied bytes for schema/completion assertions.
Byte arrays are test-owned snapshots; treat them as read-only.

Use independent gates for the primary destination operation to establish that both sides
started before releasing either. Avoid blocking `awaitUpload` on the same thread needed
to launch the upload. Always close the fixture in test cleanup: close fails unresolved
upload futures, rejects new uploads, and leaves connector-owned files untouched. The
fixture reads each complete file into memory at upload entry; use small test payloads.
It verifies connector coordination and bytes, not SDK transport or reader-drain behavior.
