/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.write.bulk_loader

import com.google.cloud.storage.BlobId
import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import io.airbyte.cdk.load.command.gcs.GcsClientConfiguration
import io.airbyte.cdk.load.file.gcs.GcsBlob
import io.airbyte.cdk.load.file.gcs.GcsClient
import io.airbyte.cdk.load.file.object_storage.StreamingUpload
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.InputStream
import java.nio.channels.Channels
import java.util.UUID
import java.util.concurrent.ConcurrentSkipListMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class BigqueryAdcGcsClient(
    private val storage: Storage,
    private val config: GcsClientConfiguration,
) : GcsClient {
    override suspend fun list(prefix: String) = flow {
        storage
            .list(config.gcsBucketName, Storage.BlobListOption.prefix(prefix))
            .iterateAll()
            .forEach { emit(GcsBlob(it.name, config)) }
    }
        .flowOn(Dispatchers.IO)

    override suspend fun move(remoteObject: GcsBlob, toKey: String): GcsBlob =
        move(remoteObject.key, toKey)

    override suspend fun move(key: String, toKey: String): GcsBlob =
        withContext(Dispatchers.IO) {
            val source = blobId(key)
            storage
                .copy(
                    Storage.CopyRequest.newBuilder()
                        .setSource(source)
                        .setTarget(blobId(toKey))
                        .build(),
                )
                .getResult()
            storage.delete(source)
            GcsBlob(toKey, config)
        }

    override suspend fun <U> get(key: String, block: (InputStream) -> U): U =
        withContext(Dispatchers.IO) {
            Channels.newInputStream(storage.reader(blobId(key))).use(block)
        }

    override suspend fun getMetadata(key: String): Map<String, String> =
        withContext(Dispatchers.IO) {
            buildMap {
                storage.get(blobId(key))?.metadata?.forEach { (name, value) ->
                    if (value != null) put(name, value)
                }
            }
        }

    override suspend fun put(key: String, bytes: ByteArray): GcsBlob =
        withContext(Dispatchers.IO) {
            storage.create(BlobInfo.newBuilder(blobId(key)).build(), bytes)
            GcsBlob(key, config)
        }

    override suspend fun delete(remoteObject: GcsBlob) = delete(remoteObject.key)

    override suspend fun delete(key: String) {
        withContext(Dispatchers.IO) { storage.delete(blobId(key)) }
    }

    override suspend fun delete(keys: Set<String>) {
        withContext(Dispatchers.IO) { keys.forEach { storage.delete(blobId(it)) } }
    }

    override suspend fun startStreamingUpload(
        key: String,
        metadata: Map<String, String>,
    ): StreamingUpload<GcsBlob> = Upload(key, metadata)

    private fun blobId(key: String): BlobId = BlobId.of(config.gcsBucketName, key)

    private inner class Upload(private val key: String, private val metadata: Map<String, String>) :
        StreamingUpload<GcsBlob> {
        private val temporaryPrefix = "$key.airbyte-upload-${UUID.randomUUID()}"
        private val parts = ConcurrentSkipListMap<Int, String>()
        private val completionMutex = Mutex()
        private var completed = false

        override suspend fun uploadPart(part: ByteArray, index: Int) {
            withContext(Dispatchers.IO) {
                val partKey = "$temporaryPrefix-part-$index"
                storage.create(BlobInfo.newBuilder(blobId(partKey)).build(), part)
                parts[index] = partKey
            }
        }

        override suspend fun complete(): GcsBlob =
            withContext(Dispatchers.IO) {
                completionMutex.withLock {
                    if (!completed && parts.isNotEmpty()) {
                        val temporaryObjects = parts.values.toMutableList()
                        try {
                            var sources = temporaryObjects.toList()
                            var level = 0
                            while (sources.size > MAX_COMPOSE_SOURCES) {
                                sources =
                                    sources.chunked(MAX_COMPOSE_SOURCES).mapIndexed { index, chunk
                                        ->
                                        val intermediateKey =
                                            "$temporaryPrefix-compose-$level-$index"
                                        temporaryObjects.add(intermediateKey)
                                        compose(intermediateKey, chunk)
                                        intermediateKey
                                    }
                                level++
                            }
                            compose(key, sources, metadata)
                            completed = true
                        } finally {
                            temporaryObjects.forEach { temporaryKey ->
                                try {
                                    storage.delete(blobId(temporaryKey))
                                } catch (e: Exception) {
                                    logger.warn(e) {
                                        "Failed to delete temporary GCS object $temporaryKey"
                                    }
                                }
                            }
                        }
                    }
                    GcsBlob(key, config)
                }
            }
    }

    private fun compose(
        key: String,
        sources: List<String>,
        metadata: Map<String, String> = emptyMap(),
    ) {
        val target = BlobInfo.newBuilder(blobId(key)).setMetadata(metadata).build()
        val request = Storage.ComposeRequest.newBuilder().setTarget(target)
        sources.forEach { request.addSource(it) }
        storage.compose(request.build())
    }

    private companion object {
        const val MAX_COMPOSE_SOURCES = 32
        val logger = KotlinLogging.logger {}
    }
}
