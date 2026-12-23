/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.fusion

import com.google.api.client.http.HttpRequestInitializer
import com.google.api.client.http.apache.v2.ApacheHttpTransport
import com.google.api.gax.retrying.RetrySettings
import com.google.cloud.ServiceOptions
import com.google.cloud.http.HttpTransportOptions
import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import com.google.cloud.storage.StorageException
import com.google.cloud.storage.StorageOptions
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32C
import org.apache.http.HttpClientConnection
import org.apache.http.HttpRequest
import org.apache.http.HttpResponse
import org.apache.http.protocol.HttpContext
import org.apache.http.protocol.HttpRequestExecutor
import org.slf4j.LoggerFactory

class GcsFusionUploader
internal constructor(
    private val config: FusionConfiguration,
    private val attemptTimeout: Duration,
) : FusionUploader {
    constructor(config: FusionConfiguration) : this(config, Duration.ofMinutes(2))

    private val tokenFile =
        FusionGcsCredentials(config.tokenFile, config.bucket, config.objectPrefix)
    private val credentials = tokenFile.credentials()
    private val disabled = AtomicBoolean(false)
    private val attemptDeadline = ThreadLocal<Long>()
    private val requestTimeouts =
        ScheduledThreadPoolExecutor(1) { runnable ->
                Thread(runnable, "fusion-gcs-request-timeout").apply { isDaemon = true }
            }
            .apply { removeOnCancelPolicy = true }
    private val transport =
        ApacheHttpTransport(
            ApacheHttpTransport.newDefaultHttpClientBuilder()
                .setRequestExecutor(
                    object : HttpRequestExecutor() {
                        override fun execute(
                            request: HttpRequest,
                            connection: HttpClientConnection,
                            context: HttpContext,
                        ): HttpResponse {
                            if (disabled.get()) {
                                throw FusionUploadDisabledException("already_disabled")
                            }
                            tokenFile.checkTokenFile()
                            val remaining = attemptDeadline.get() - System.nanoTime()
                            if (remaining <= 0) {
                                throw SocketTimeoutException("Fusion GCS upload attempt timed out")
                            }
                            val lock = Any()
                            var inFlight = true
                            val abort =
                                requestTimeouts.schedule(
                                    {
                                        synchronized(lock) {
                                            if (inFlight) connection.shutdown()
                                        }
                                    },
                                    remaining,
                                    TimeUnit.NANOSECONDS,
                                )
                            try {
                                return super.execute(request, connection, context)
                            } finally {
                                synchronized(lock) { inFlight = false }
                                abort.cancel(false)
                            }
                        }
                    },
                )
                .build(),
        )
    private val storage =
        StorageOptions.newBuilder()
            .setProjectId("airbyte-fusion")
            .setCredentials(credentials)
            .setRetrySettings(
                RetrySettings.newBuilder()
                    .setMaxAttempts(1)
                    .setTotalTimeoutDuration(attemptTimeout)
                    .setInitialRpcTimeoutDuration(attemptTimeout)
                    .setMaxRpcTimeoutDuration(attemptTimeout)
                    .build(),
            )
            .setTransportOptions(
                object :
                    HttpTransportOptions(
                        HttpTransportOptions.newBuilder().setHttpTransportFactory { transport },
                    ) {
                    override fun getHttpRequestInitializer(
                        serviceOptions: ServiceOptions<*, *>,
                    ): HttpRequestInitializer {
                        val initialize = super.getHttpRequestInitializer(serviceOptions)
                        return HttpRequestInitializer { request ->
                            initialize.initialize(request)
                            // Let the uploader see 401s rather than having the auth adapter retry.
                            request.unsuccessfulResponseHandler = null
                            request.numberOfRetries = 0
                            request.followRedirects = false
                            request.isLoggingEnabled = false
                            request.isCurlLoggingEnabled = false
                            val authenticate = request.interceptor
                            request.interceptor = { outgoing ->
                                authenticate?.intercept(outgoing)
                                val remaining = attemptDeadline.get() - System.nanoTime()
                                if (remaining <= 0) {
                                    throw SocketTimeoutException(
                                        "Fusion GCS upload attempt timed out",
                                    )
                                }
                                val timeout =
                                    TimeUnit.NANOSECONDS.toMillis(remaining)
                                        .toInt()
                                        .coerceAtLeast(1)
                                outgoing.connectTimeout = timeout
                                outgoing.readTimeout = timeout
                            }
                        }
                    }
                },
            )
            .apply { config.endpoint?.let { setHost(it) } }
            .build()
            .service
    private val pool =
        Executors.newFixedThreadPool(16) { runnable ->
            Thread(runnable, "fusion-gcs-upload").apply { isDaemon = true }
        }

    override fun upload(
        path: Path,
        key: String,
        metadata: Map<String, String>,
    ): CompletableFuture<Unit> = submit {
        val checksum = CRC32C()
        Files.newInputStream(path).use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                checksum.update(buffer, 0, count)
            }
        }
        val blob = blob(key, "application/gzip", checksum).setMetadata(metadata).build()
        write(key) {
            storage.createFrom(
                blob,
                path,
                Storage.BlobWriteOption.doesNotExist(),
                Storage.BlobWriteOption.crc32cMatch(),
            )
        }
    }

    override fun uploadJson(bytes: ByteArray, key: String): CompletableFuture<Unit> = submit {
        val checksum = CRC32C().apply { update(bytes) }
        val blob = blob(key, "application/json", checksum).build()
        write(key) {
            // The byte-array overload always sends its computed CRC32C.
            storage.create(blob, bytes, Storage.BlobTargetOption.doesNotExist())
        }
    }

    private fun submit(upload: () -> Unit): CompletableFuture<Unit> {
        if (disabled.get()) return CompletableFuture.completedFuture(Unit)
        return CompletableFuture.supplyAsync(
            {
                if (!disabled.get()) {
                    try {
                        tokenFile.checkTokenFile()
                        upload()
                    } catch (e: Exception) {
                        val revocation =
                            generateSequence<Throwable>(e) { it.cause }
                                .filterIsInstance<FusionUploadDisabledException>()
                                .firstOrNull() ?: throw e
                        if (disabled.compareAndSet(false, true)) {
                            log.info("Fusion copy disabled by Platform: {}", revocation.reason)
                        }
                    }
                }
            },
            pool,
        )
    }

    private fun blob(key: String, contentType: String, checksum: CRC32C): BlobInfo.Builder =
        BlobInfo.newBuilder(config.bucket, key)
            .setContentType(contentType)
            .setCrc32c(
                Base64.getEncoder()
                    .encodeToString(ByteBuffer.allocate(4).putInt(checksum.value.toInt()).array()),
            )

    private fun write(key: String, upload: () -> Unit) {
        val deadline = System.nanoTime() + Duration.ofMinutes(30).toNanos()
        var previousOutcomeUncertain = false
        var retriedUnauthorized = false
        for (attempt in 1..3) {
            if (disabled.get()) return
            try {
                tokenFile.checkTokenFile()
                credentials.getRequestMetadata(null)
                val now = System.nanoTime()
                if (now >= deadline) throw SocketTimeoutException("Fusion GCS upload timed out")
                attemptDeadline.set(minOf(now + attemptTimeout.toNanos(), deadline))
                upload()
                return
            } catch (e: Exception) {
                val causes = generateSequence<Throwable>(e) { it.cause }.toList()
                causes.filterIsInstance<FusionUploadDisabledException>().firstOrNull()?.let {
                    throw it
                }
                causes.filterIsInstance<FusionTokenException>().firstOrNull()?.let { throw it }
                if (disabled.get()) return
                tokenFile.checkTokenFile()
                val status = causes.filterIsInstance<StorageException>().firstOrNull()?.code
                val rootCause = causes.last()
                when (status) {
                    412 -> {
                        if (previousOutcomeUncertain) return
                        throw IOException("Fusion object already exists: $key")
                    }
                    403 ->
                        throw IOException(
                            "Fusion upload denied for ${config.bucket}/$key (HTTP 403)",
                        )
                    401 -> {
                        if (retriedUnauthorized || attempt == 3) {
                            throw uploadFailure(key, status, rootCause)
                        }
                        credentials.refresh()
                        retriedUnauthorized = true
                        previousOutcomeUncertain = false
                    }
                    429 -> {
                        previousOutcomeUncertain = false
                        val remaining = deadline - System.nanoTime()
                        if (attempt == 3 || remaining <= 0) {
                            throw uploadFailure(key, status, rootCause)
                        }
                        TimeUnit.NANOSECONDS.sleep(minOf(remaining, RATE_LIMIT_BACKOFF.toNanos()))
                    }
                    else -> {
                        previousOutcomeUncertain =
                            status == 408 ||
                                (status != null && status in 500..599) ||
                                ((status == null || status == 0) &&
                                    causes.any { it is IOException })
                        if (!previousOutcomeUncertain || attempt == 3) {
                            throw uploadFailure(key, status, rootCause)
                        }
                    }
                }
                log.warn(
                    "Retrying Fusion GCS upload after attempt {} ({}): {}/{}",
                    attempt,
                    status?.takeIf { it > 0 }?.let { "HTTP $it" } ?: rootCause.javaClass.simpleName,
                    config.bucket,
                    key,
                )
            } finally {
                attemptDeadline.remove()
            }
        }
    }

    private fun uploadFailure(key: String, status: Int?, rootCause: Throwable): IOException {
        val httpStatus = status?.takeIf { it > 0 }
        val safeTransportCause = rootCause.takeIf {
            httpStatus == null &&
                (it is SocketException ||
                    it is InterruptedIOException ||
                    it is UnknownHostException)
        }
        return IOException(
            "Fusion upload failed for ${config.bucket}/$key" +
                (httpStatus?.let { " (HTTP $it)" } ?: ""),
            safeTransportCause,
        )
    }

    override fun close() {
        pool.shutdown()
        var interrupted = false
        try {
            while (!pool.isTerminated) {
                try {
                    pool.awaitTermination(1, TimeUnit.DAYS)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            try {
                storage.close()
            } finally {
                transport.shutdown()
            }
        } finally {
            requestTimeouts.shutdown()
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(GcsFusionUploader::class.java)
        val RATE_LIMIT_BACKOFF: Duration = Duration.ofMillis(250)
    }
}
