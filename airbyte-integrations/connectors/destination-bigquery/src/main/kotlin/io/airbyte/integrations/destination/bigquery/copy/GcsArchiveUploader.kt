/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.integrations.destination.bigquery.copy

import com.google.api.client.http.HttpRequestInitializer
import com.google.api.client.http.apache.v2.ApacheHttpTransport
import com.google.api.gax.retrying.RetrySettings
import com.google.auth.oauth2.OAuth2CredentialsWithRefresh
import com.google.cloud.ServiceOptions
import com.google.cloud.http.HttpTransportOptions
import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import com.google.cloud.storage.StorageException
import com.google.cloud.storage.StorageOptions
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings
import io.airbyte.cdk.fusion.FusionConfiguration
import io.airbyte.cdk.fusion.FusionGcsCredentials
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Base64
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32C
import javax.net.ssl.SSLContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.http.HttpRequestInterceptor
import org.apache.http.client.methods.HttpRequestBase
import org.apache.http.client.methods.HttpRequestWrapper
import org.apache.http.conn.ssl.SSLConnectionSocketFactory
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.core.config.Configurator

@SuppressFBWarnings(
    value = ["NP_NONNULL_PARAM_VIOLATION"],
    justification = "Kotlin coroutine resume stubs pass null placeholders for saved arguments",
)
class GcsArchiveUploader
internal constructor(
    private val bucket: String,
    private val credentials: OAuth2CredentialsWithRefresh,
    private val storage: Storage,
    private val uploadTimeout: Duration = Duration.ofMinutes(30),
    private val cleanupTimeout: Duration = Duration.ofSeconds(10),
    installShutdownHook: Boolean = false,
) : ArchiveUploader {
    private constructor(
        config: FusionConfiguration,
        credentials: OAuth2CredentialsWithRefresh,
        sslContext: SSLContext?,
    ) : this(
        config.bucket,
        credentials,
        createStorage(config.endpoint, credentials, sslContext),
        installShutdownHook = true,
    )

    constructor(configuration: FusionConfiguration) : this(configuration, null)

    internal constructor(
        configuration: FusionConfiguration,
        sslContext: SSLContext?,
    ) : this(
        configuration,
        FusionGcsCredentials(
                configuration.tokenFile,
                configuration.bucket,
                configuration.objectPrefix,
            )
            .credentials(),
        sslContext,
    )

    private val lock = Any()
    private val closed = AtomicBoolean()
    private val poisoned = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transfers = mutableSetOf<Job>()
    private val slots = Semaphore(4)
    private val streamingParts = Semaphore(8)
    private val streamingBudget = StreamingArchiveDiskBudget()
    private val streaming = mutableSetOf<StreamingArchiveUpload>()
    private val shutdownHook =
        if (installShutdownHook) Thread({ close() }, "fusion-gcs-shutdown") else null

    init {
        shutdownHook?.let { Runtime.getRuntime().addShutdownHook(it) }
    }

    override suspend fun validateCredentials() {
        checkAvailable()
        runInterruptible(Dispatchers.IO) { credentials.refresh() }
        checkAvailable()
    }

    override suspend fun upload(
        path: Path,
        key: String,
        contentType: String,
        metadata: Map<String, String>,
    ) {
        slots.withPermit {
            val deadline = System.nanoTime() + uploadTimeout.toNanos()
            val transfer =
                synchronized(lock) {
                    checkAvailable()
                    scope
                        .async {
                            runInterruptible {
                                val blob =
                                    archiveBlob(bucket, key, contentType, metadata)
                                        .setCrc32c(fileChecksum(path))
                                        .build()
                                GcsArchiveWrite(bucket, key, credentials).retry(deadline) {
                                    Files.newInputStream(path).use { input ->
                                        storage.createFrom(
                                            blob,
                                            input,
                                            PART_SIZE,
                                            Storage.BlobWriteOption.doesNotExist(),
                                            Storage.BlobWriteOption.crc32cMatch(),
                                        )
                                    }
                                }
                            }
                        }
                        .also { transfers.add(it) }
                }
            try {
                withTimeout(uploadTimeout.toMillis()) { transfer.await() }
            } catch (failure: Throwable) {
                transfer.cancel()
                val stopped =
                    withContext(NonCancellable) {
                        withTimeoutOrNull(cleanupTimeout.toMillis()) {
                            transfer.join()
                            true
                        } ?: false
                    }
                if (!stopped) {
                    poisoned.set(true)
                    throw ArchiveReaderStillActiveException(path, failure)
                }
                throw failure
            } finally {
                synchronized(lock) { transfers.remove(transfer) }
            }
        }
    }

    override fun startStreaming(
        key: String,
        contentType: String,
        metadata: Map<String, String>,
        directory: Path?,
    ): StreamingArchiveUpload =
        synchronized(lock) {
            checkAvailable()
            val upload =
                StreamingGcsArchiveUpload(
                    storage,
                    archiveBlob(bucket, key, contentType, metadata).build(),
                    GcsArchiveWrite(bucket, key, credentials),
                    directory,
                    streamingBudget,
                    streamingParts,
                    cleanupTimeout,
                    checkAvailable = ::checkAvailable,
                    onUnsafe = { poisoned.set(true) },
                    onClosed = { closedUpload ->
                        synchronized(lock) { streaming.remove(closedUpload) }
                    },
                )
            streaming.add(upload)
            upload
        }

    private fun checkAvailable() {
        check(!poisoned.get()) { "Fusion archive uploader disabled after a file cleanup failure" }
        check(!closed.get()) { "Fusion archive uploader is closed" }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val (uploads, files) = synchronized(lock) { streaming.toList() to transfers.toList() }
        val cleanup = FutureTask {
            try {
                uploads.forEach { upload ->
                    runCatching { upload.close() }
                        .onFailure {
                            log.warn { "Could not clean up a Fusion streaming archive" }
                        }
                }
                files.forEach { it.cancel() }
                runBlocking { files.forEach { it.join() } }
            } finally {
                storage.close()
            }
        }
        Thread(cleanup, "fusion-gcs-cleanup").apply { isDaemon = true }.start()
        try {
            cleanup.get(cleanupTimeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            log.warn { "Timed out closing the Fusion archive uploader" }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            scope.coroutineContext[Job]?.cancel()
            shutdownHook?.let { runCatching { Runtime.getRuntime().removeShutdownHook(it) } }
        }
    }

    companion object {
        internal const val PART_SIZE = 16 * 1024 * 1024
        private val log = KotlinLogging.logger {}

        internal fun createStorage(
            endpoint: String?,
            credentials: OAuth2CredentialsWithRefresh,
            sslContext: SSLContext? = null,
        ): Storage {
            // Apache wire logs include bearer headers and resumable session URLs.
            Configurator.setLevel("org.apache.http", Level.WARN)
            val transport =
                ApacheHttpTransport(
                    ApacheHttpTransport.newDefaultHttpClientBuilder()
                        .apply {
                            sslContext?.let { setSSLSocketFactory(SSLConnectionSocketFactory(it)) }
                        }
                        .disableContentCompression()
                        .addInterceptorFirst(
                            HttpRequestInterceptor { request, _ ->
                                val original =
                                    (request as HttpRequestWrapper).original as HttpRequestBase
                                GcsArchiveWrite.currentRequest
                                    .get()
                                    ?.abortAtDeadline(original::abort)
                            },
                        )
                        .build(),
                )
            val storage =
                StorageOptions.newBuilder()
                    .setProjectId("airbyte-fusion")
                    .setCredentials(credentials)
                    .setRetrySettings(
                        RetrySettings.newBuilder()
                            .setMaxAttempts(1)
                            .setTotalTimeoutDuration(GcsArchiveWrite.CALL_TIMEOUT)
                            .setInitialRpcTimeoutDuration(GcsArchiveWrite.CALL_TIMEOUT)
                            .setMaxRpcTimeoutDuration(GcsArchiveWrite.CALL_TIMEOUT)
                            .build(),
                    )
                    .setTransportOptions(
                        object :
                            HttpTransportOptions(
                                HttpTransportOptions.newBuilder().setHttpTransportFactory {
                                    transport
                                },
                            ) {
                            override fun getHttpRequestInitializer(
                                serviceOptions: ServiceOptions<*, *>,
                            ): HttpRequestInitializer {
                                val initialize = super.getHttpRequestInitializer(serviceOptions)
                                return HttpRequestInitializer { request ->
                                    initialize.initialize(request)
                                    request.unsuccessfulResponseHandler = null
                                    request.numberOfRetries = 0
                                    request.followRedirects = false
                                    request.isLoggingEnabled = false
                                    request.isCurlLoggingEnabled = false
                                    val authenticate = request.interceptor
                                    request.interceptor = { outgoing ->
                                        authenticate?.intercept(outgoing)
                                        val attempt = GcsArchiveWrite.currentRequest.get()
                                        val remaining =
                                            attempt?.deadline?.minus(System.nanoTime())
                                                ?: GcsArchiveWrite.CALL_TIMEOUT.toNanos()
                                        if (remaining <= 0) {
                                            throw SocketTimeoutException(
                                                "Fusion GCS upload attempt timed out",
                                            )
                                        }
                                        val millis =
                                            TimeUnit.NANOSECONDS.toMillis(remaining)
                                                .toInt()
                                                .coerceAtLeast(1)
                                        outgoing.connectTimeout = minOf(10_000, millis)
                                        outgoing.readTimeout = minOf(120_000, millis)
                                        // Only the final JSON API PUT has a concrete total size.
                                        val total =
                                            outgoing.headers.contentRange?.substringAfterLast('/')
                                        if (
                                            outgoing.requestMethod == "PUT" &&
                                                total?.toLongOrNull() != null
                                        ) {
                                            attempt?.checksum?.let {
                                                outgoing.headers.set("X-Goog-Hash", "crc32c=$it")
                                            }
                                        }
                                    }
                                }
                            }
                        },
                    )
                    .apply { endpoint?.let { setHost(it) } }
                    .build()
                    .service
            return object : Storage by storage {
                override fun close() {
                    try {
                        storage.close()
                    } finally {
                        transport.shutdown()
                    }
                }
            }
        }
    }
}

internal fun archiveBlob(
    bucket: String,
    key: String,
    contentType: String,
    metadata: Map<String, String>,
): BlobInfo.Builder =
    BlobInfo.newBuilder(bucket, key).setContentType(contentType).setMetadata(metadata)

internal fun CRC32C.encoded(): String =
    Base64.getEncoder().encodeToString(ByteBuffer.allocate(4).putInt(value.toInt()).array())

private fun fileChecksum(path: Path): String {
    val crc = CRC32C()
    Files.newInputStream(path).use { stream ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val count = stream.read(buffer)
            if (count < 0) break
            crc.update(buffer, 0, count)
        }
    }
    return crc.encoded()
}

internal class GcsArchiveWrite(
    private val bucket: String,
    private val key: String,
    private val credentials: OAuth2CredentialsWithRefresh,
    private val callTimeout: Duration = CALL_TIMEOUT,
) {
    internal class Request(val deadline: Long, val checksum: String?) : AutoCloseable {
        private val aborts = mutableListOf<ScheduledFuture<*>>()

        fun abortAtDeadline(abort: () -> Unit) {
            // Keep the abort armed until the SDK has consumed the response body.
            aborts +=
                requestTimeouts.schedule(abort, deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
        }

        override fun close() {
            aborts.forEach { it.cancel(false) }
        }
    }

    fun <T> call(block: (Int) -> T): T =
        execute(Long.MAX_VALUE, null, onAmbiguousCollision = null, block)

    fun retry(
        deadline: Long = Long.MAX_VALUE,
        checksum: String? = null,
        block: (Int) -> Unit,
    ) = execute(deadline, checksum, onAmbiguousCollision = {}, block)

    private fun <T> execute(
        deadline: Long,
        checksum: String?,
        onAmbiguousCollision: (() -> T)?,
        block: (Int) -> T,
    ): T {
        var ambiguous = false
        var refreshed = false
        for (attempt in 1..3) {
            try {
                return request(deadline, checksum) { block(attempt) }
            } catch (e: Exception) {
                if (e is CancellationException || e is InterruptedException) throw e
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val status = status(e)
                when (status) {
                    412 -> {
                        if (ambiguous && onAmbiguousCollision != null) return onAmbiguousCollision()
                        throw IOException("Fusion archive already exists: $bucket/$key (HTTP 412)")
                    }
                    401 -> {
                        if (refreshed || attempt == 3) throw sanitizedFailure(e)
                        refresh()
                        refreshed = true
                        ambiguous = false
                    }
                    else -> {
                        ambiguous =
                            status == 408 ||
                                (status != null && status in 500..599) ||
                                ((status == null || status == 0) &&
                                    causes(e).any { it is IOException })
                        if ((!ambiguous && status != 429) || attempt == 3) {
                            throw sanitizedFailure(e)
                        }
                    }
                }
            }
        }
        error("No Fusion archive write attempt completed")
    }

    private fun <T> request(deadline: Long, checksum: String?, block: () -> T): T {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        // Let the shared credentials reader wait for renewal before starting the RPC clock.
        credentials.requestMetadata
        val now = System.nanoTime()
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        if (now >= deadline) throw SocketTimeoutException("Fusion GCS upload timed out")
        Request(minOf(deadline, now + callTimeout.toNanos()), checksum).use { request ->
            currentRequest.set(request)
            try {
                return block()
            } finally {
                currentRequest.remove()
            }
        }
    }

    private fun refresh() {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        try {
            credentials.refresh()
        } catch (refresh: IOException) {
            throw sanitizedFailure(refresh)
        }
    }

    private fun sanitizedFailure(e: Exception): Exception {
        if (e is InterruptedException || e is CancellationException) return e
        val code = status(e)?.takeIf { it > 0 }
        val message =
            if (code == 403) "Fusion archive write denied" else "Fusion archive write failed"
        // SDK exception chains can include the resumable session URL or a response with
        // credentials.
        return IOException("$message for $bucket/$key" + (code?.let { " (HTTP $it)" } ?: ""))
    }

    private fun status(e: Exception): Int? =
        causes(e).filterIsInstance<StorageException>().firstOrNull()?.code

    private fun causes(e: Throwable): Sequence<Throwable> = generateSequence(e) { it.cause }

    companion object {
        val CALL_TIMEOUT: Duration = Duration.ofMinutes(7)
        val currentRequest = ThreadLocal<Request>()
        private val requestTimeouts =
            ScheduledThreadPoolExecutor(1) { runnable ->
                    Thread(runnable, "fusion-gcs-request-timeout").apply { isDaemon = true }
                }
                .apply { removeOnCancelPolicy = true }
    }
}
