/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.write.bulk_loader

import com.google.cloud.storage.BlobId
import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings
import io.airbyte.cdk.load.command.gcs.GcsClientConfiguration
import io.airbyte.cdk.load.file.gcs.GcsBlob
import io.airbyte.cdk.load.file.gcs.GcsClient
import io.airbyte.cdk.load.file.object_storage.StreamingUpload
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.InputStream
import java.nio.channels.Channels
import java.util.UUID
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

@SuppressFBWarnings(
    value = ["NP_NONNULL_PARAM_VIOLATION", "RV_RETURN_VALUE_IGNORED_NO_SIDE_EFFECT"],
    justification =
        "Kotlin coroutine resume stubs pass null placeholders; Storage.create uploads the object even when its return value is unused",
)
class BigqueryAdcGcsClient(
    private val storage: Storage,
    private val config: GcsClientConfiguration,
) : GcsClient, AutoCloseable {
    private val activeUploads = mutableSetOf<Upload>()
    private var closed = false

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
    ): StreamingUpload<GcsBlob> =
        synchronized(activeUploads) {
            check(!closed) { "GCS staging client is closed" }
            Upload(key, metadata).also { activeUploads.add(it) }
        }

    override fun close() {
        val unfinished =
            synchronized(activeUploads) {
                closed = true
                activeUploads.toList()
            }
        unfinished.forEach { it.abort() }
    }

    private fun blobId(key: String): BlobId = BlobId.of(config.gcsBucketName, key)

    private inner class Upload(private val key: String, private val metadata: Map<String, String>) :
        StreamingUpload<GcsBlob> {
        private val temporaryPrefix = "$key.airbyte-upload-${UUID.randomUUID()}"
        private val parts = ConcurrentSkipListMap<Int, String>()
        private val lifecycle = ReentrantReadWriteLock(true)
        private var completed = false
        private var aborted = false

        override suspend fun uploadPart(part: ByteArray, index: Int) {
            try {
                withContext(Dispatchers.IO) {
                    lifecycle.read {
                        check(!aborted && !completed) { "GCS staging upload is no longer active" }
                        val partKey = "$temporaryPrefix-part-$index"
                        parts[index] = partKey
                        storage.create(BlobInfo.newBuilder(blobId(partKey)).build(), part)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.IO + NonCancellable) { abort() }
                throw e
            }
        }

        fun abort() {
            lifecycle.write {
                if (!completed) {
                    aborted = true
                    deleteTemporaryObjects(parts.values)
                }
                synchronized(activeUploads) { activeUploads.remove(this) }
            }
        }

        override suspend fun complete(): GcsBlob =
            withContext(Dispatchers.IO) {
                lifecycle.write {
                    check(!aborted) { "GCS staging upload was aborted" }
                    if (!completed) {
                        val temporaryObjects = parts.values.toMutableList()
                        try {
                            if (temporaryObjects.isEmpty()) {
                                completed = true
                                return@write GcsBlob(key, config)
                            }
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
                            aborted = !completed
                            deleteTemporaryObjects(temporaryObjects)
                            synchronized(activeUploads) { activeUploads.remove(this@Upload) }
                        }
                    }
                    GcsBlob(key, config)
                }
            }

        private fun deleteTemporaryObjects(keys: Collection<String>) {
            keys.forEach { temporaryKey ->
                try {
                    storage.delete(blobId(temporaryKey))
                } catch (e: Exception) {
                    logger.warn(e) { "Failed to delete temporary GCS object $temporaryKey" }
                }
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
