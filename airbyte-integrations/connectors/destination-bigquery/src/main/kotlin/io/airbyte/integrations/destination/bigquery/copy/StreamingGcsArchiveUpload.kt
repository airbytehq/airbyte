/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.integrations.destination.bigquery.copy

import com.google.cloud.WriteChannel
import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32C
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

interface StreamingArchiveUpload : AutoCloseable {
    fun append(bytes: ByteArray)

    fun seal()

    suspend fun finish()

    override fun close()
}

internal class StreamingArchiveDiskBudget(private val maximum: Long = 4L shl 30) {
    private var used = 0L

    init {
        require(maximum > 0)
    }

    @Synchronized
    fun reserve(bytes: Long) {
        check(bytes <= maximum - used) {
            "Fusion streaming archive exceeds shared disk budget ($maximum)"
        }
        used += bytes
    }

    @Synchronized
    fun release(bytes: Long) {
        used -= bytes
    }

    @Synchronized fun retainedBytes(): Long = used
}

internal class StreamingGcsArchiveUpload(
    private val storage: Storage,
    private val blob: BlobInfo,
    private val request: GcsArchiveWrite,
    private val directory: Path?,
    private val budget: StreamingArchiveDiskBudget,
    private val globalParts: Semaphore,
    private val cleanupTimeout: Duration = Duration.ofSeconds(10),
    private val checkAvailable: () -> Unit = {},
    private val onUnsafe: () -> Unit = {},
    private val onClosed: (StreamingGcsArchiveUpload) -> Unit = {},
    private val partSize: Int = GcsArchiveUploader.PART_SIZE,
) : StreamingArchiveUpload {
    private val lock = Any()
    private val appendLock = Any()
    private val closed = AtomicBoolean()
    private val failure = AtomicReference<Throwable?>()
    private val cleanupFailure = AtomicReference<Throwable?>()
    private val activePart = AtomicReference<Part?>()
    private var sealed = false
    private var current: Part? = null
    private var output: OutputStream? = null
    private var total = 0L
    private val crc = CRC32C()
    private var finalChecksum: String? = null

    // Reserve a queue slot before spooling. seal() can hand off the last part without waiting.
    private val queueSlots = Channel<Unit>(2).apply { repeat(2) { check(trySend(Unit).isSuccess) } }
    private val parts = Channel<Part>(2, onUndeliveredElement = ::deletePart)

    init {
        require(partSize > 0)
        val metadata = blob.metadata.orEmpty()
        require(
            listOf("record-count", "input-record-count", "loaded-record-count").none {
                it in metadata
            },
        ) {
            "Streaming archive metadata must omit record counts until they are known"
        }
    }

    private val worker =
        CoroutineScope(Dispatchers.IO).async {
            var channel: WriteChannel? = null
            try {
                for (part in parts) {
                    activePart.set(part)
                    try {
                        queueSlots.trySend(Unit)
                        ensureActive()
                        checkAvailable()
                        globalParts.withPermit {
                            runInterruptible {
                                val writer =
                                    channel
                                        ?: request
                                            .call {
                                                storage
                                                    .writer(
                                                        blob,
                                                        Storage.BlobWriteOption.doesNotExist(),
                                                    )
                                                    .also {
                                                        it.setChunkSize(
                                                            GcsArchiveUploader.PART_SIZE,
                                                        )
                                                    }
                                            }
                                            .also { channel = it }
                                val bytes = Files.readAllBytes(part.path)
                                val state = writer.capture()
                                request.call { attempt ->
                                    val currentWriter =
                                        if (attempt == 1) writer
                                        else state.restore().also { channel = it }
                                    val spool = ByteBuffer.wrap(bytes)
                                    while (spool.hasRemaining()) {
                                        check(currentWriter.write(spool) > 0) {
                                            "Fusion streaming archive writer stopped accepting bytes"
                                        }
                                    }
                                }
                            }
                        }
                    } finally {
                        deletePart(part)
                        activePart.set(null)
                    }
                }
                ensureActive()
                checkAvailable()
                channel?.let { writer ->
                    globalParts.withPermit {
                        runInterruptible {
                            // close() consumes the SDK buffer even on failure. Replay the
                            // captured final request on the same resumable session, not the object.
                            val state = writer.capture()
                            request.retry(checksum = requireNotNull(finalChecksum)) { attempt ->
                                (if (attempt == 1) writer else state.restore()).close()
                            }
                        }
                    }
                }
                cleanupFailure.get()?.let { throw it }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
                throw t
            } finally {
                parts.cancel()
                queueSlots.cancel()
            }
        }

    override fun append(bytes: ByteArray) {
        try {
            synchronized(appendLock) {
                synchronized(lock) {
                    checkOpen()
                    check(!sealed) { "Fusion streaming archive is sealed" }
                    check(bytes.size <= 10_000L * partSize - total) {
                        "Fusion streaming archive exceeds the size limit (${10_000L * partSize} bytes)"
                    }
                }
                var offset = 0
                while (offset < bytes.size) {
                    if (synchronized(lock) { current == null }) {
                        val slot = runBlocking { queueSlots.receiveCatching() }
                        if (slot.isClosed) {
                            checkOpen()
                            throw IllegalStateException("Fusion streaming archive stopped")
                        }
                    }
                    synchronized(lock) {
                        checkOpen()
                        val part = current ?: newPart()
                        val count = minOf(bytes.size - offset, partSize - part.size)
                        budget.reserve(count.toLong())
                        part.size += count
                        total += count
                        requireNotNull(output).write(bytes, offset, count)
                        crc.update(bytes, offset, count)
                        offset += count
                        if (part.size == partSize) submitPart()
                    }
                }
            }
        } catch (t: Throwable) {
            throw closeAfterFailure(t)
        }
    }

    override fun seal() {
        synchronized(appendLock) {
            synchronized(lock) {
                checkOpen()
                if (sealed) return
                sealed = true
                finalChecksum = crc.encoded()
                if (current != null) submitPart()
                parts.close()
            }
        }
    }

    override suspend fun finish() {
        try {
            seal()
            worker.await()
        } catch (t: Throwable) {
            throw withContext(NonCancellable + Dispatchers.IO) { closeAfterFailure(t) }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        worker.cancel()
        queueSlots.cancel()
        parts.cancel()
        try {
            synchronized(lock) {
                try {
                    output?.close()
                } finally {
                    output = null
                    current?.let(::deletePart)
                    current = null
                }
            }
            val stopped = runBlocking {
                withTimeoutOrNull(cleanupTimeout.toMillis()) {
                    worker.join()
                    true
                } ?: false
            }
            if (!stopped) {
                onUnsafe()
                val timeout = TimeoutException("Timed out closing the Fusion streaming archive")
                val path = activePart.get()?.path
                if (path != null) throw ArchiveReaderStillActiveException(path, timeout)
                throw timeout
            }
            cleanupFailure.get()?.let { throw it }
        } finally {
            onClosed(this)
        }
    }

    private fun checkOpen() {
        failure.get()?.let { throw it }
        cleanupFailure.get()?.let { throw it }
        checkAvailable()
        check(!closed.get()) { "Fusion streaming archive is closed" }
    }

    private fun closeAfterFailure(error: Throwable): Throwable {
        val cleanup = runCatching { close() }.exceptionOrNull()
        if (cleanup is ArchiveReaderStillActiveException && cleanup !== error) {
            cleanup.addSuppressed(error)
            return cleanup
        }
        if (cleanup != null && cleanup !== error) error.addSuppressed(cleanup)
        return error
    }

    private fun newPart(): Part {
        val path =
            if (directory == null) Files.createTempFile("bigquery-fusion-part-", ".jsonl")
            else Files.createTempFile(directory, "bigquery-fusion-part-", ".jsonl")
        return Part(path).also {
            current = it
            output = Files.newOutputStream(path).buffered()
        }
    }

    private fun submitPart() {
        val part = requireNotNull(current)
        output?.close()
        output = null
        current = null
        if (!parts.trySend(part).isSuccess) {
            deletePart(part)
            throw failure.get() ?: CancellationException("Fusion streaming archive stopped")
        }
    }

    private fun deletePart(part: Part) {
        try {
            Files.deleteIfExists(part.path)
            budget.release(part.size.toLong())
        } catch (e: IOException) {
            cleanupFailure.compareAndSet(null, e)
            onUnsafe()
        }
    }

    private class Part(val path: Path, var size: Int = 0)
}
