/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.fusion

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.GZIPInputStream
import kotlin.io.path.writeText
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.api.parallel.Resources
import uk.org.webcompere.systemstubs.environment.EnvironmentVariables
import uk.org.webcompere.systemstubs.properties.SystemProperties

class GcsFusionUploaderTest {
    @TempDir private lateinit var temp: Path
    private lateinit var server: HttpServer
    private lateinit var config: FusionConfiguration
    private val requests = CopyOnWriteArrayList<Request>()
    private val mapper = ObjectMapper()
    private val payload = "123456789"
    private val checksum = "4waSgw=="
    private val token = "fixture-bearer"
    private val key
        get() = config.objectPrefix + "stream/object"

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        config = configuration("http://127.0.0.1:${server.address.port}")
        writeToken(token)
    }

    private fun configuration(endpoint: String) =
        FusionConfiguration(
            bucket = "test-archive",
            tokenFile = temp.resolve("token.json"),
            endpoint = endpoint,
            connectionId = UUID(0, 1),
            workspaceId = UUID(0, 2),
            sourceId = UUID(0, 3),
            prefix = "fusion",
            organizationId = UUID(0, 4),
            destinationId = UUID(0, 5),
        )

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    @Test
    fun `batch upload starts a create only session with object metadata and CRC32C`() {
        serve { exchange, index ->
            if (index == 1) {
                exchange.responseHeaders.set("Location", "${config.endpoint}/session")
                exchange.reply(200, "")
            } else {
                exchange.reply(200)
            }
        }
        val file = temp.resolve("batch.csv.gz").apply { writeText(payload) }
        GcsFusionUploader(config).use { it.upload(file, key, mapOf("record-count" to "9")).await() }
        val (create, data) = requests.toList()
        assertEquals(2, requests.size)
        assertTrue(create.query!!.contains("ifGenerationMatch=0"))
        assertTrue(create.query.contains("uploadType=resumable"))
        val info = mapper.readTree(create.body)
        assertEquals(key, info["name"].asText())
        assertEquals("application/gzip", info["contentType"].asText())
        assertEquals("9", info["metadata"]["record-count"].asText())
        assertEquals(checksum, info["crc32c"].asText())
        assertFalse(info.has("contentEncoding"))
        assertEquals("/session", data.path)
        assertEquals(payload, data.body)
        assertTrue(requests.all { it.authorization == "Bearer $token" })
    }

    @Test
    fun `json uses create only multipart with checksum and no object encoding`() {
        serve { exchange, _ -> exchange.reply(200) }
        GcsFusionUploader(config).use { it.uploadJson(payload.toByteArray(), key).await() }
        val request = requests.single()
        assertTrue(request.query!!.contains("ifGenerationMatch=0"))
        assertTrue(request.body.contains(""""contentType":"application/json""""))
        assertTrue(request.body.contains(""""crc32c":"$checksum""""))
        assertFalse(request.body.contains("contentEncoding"))
        assertTrue(request.body.contains(payload))
        assertEquals("Bearer $token", request.authorization)
    }

    @Test
    fun `401 refreshes from the file and retries once`() {
        serve { exchange, index ->
            if (index == 1) writeToken("renewed")
            exchange.responseHeaders.set("WWW-Authenticate", """Bearer error="invalid_token"""")
            exchange.reply(401)
        }
        assertTrue(failUpload().contains("HTTP 401"))
        assertEquals(listOf("Bearer $token", "Bearer renewed"), requests.map { it.authorization })
    }

    @Test
    fun `disabled marker stops uploads even with cached credentials`() {
        serve { exchange, _ -> exchange.reply(200) }
        val missingFile = temp.resolve("unused.csv.gz")
        GcsFusionUploader(config).use { uploader ->
            uploader.uploadJson(payload.toByteArray(), key).await()
            writeDisabledMarker()
            uploader.upload(missingFile, key, emptyMap()).await()

            writeToken("renewed")
            uploader.upload(missingFile, key, emptyMap()).await()
            uploader.uploadJson(payload.toByteArray(), "$key/stream_complete.json").await()
        }
        assertEquals(1, requests.size)
    }

    @Test
    fun `disabled marker during unauthorized refresh stops uploads without retry`() {
        serve { exchange, _ ->
            writeDisabledMarker()
            exchange.responseHeaders.set("WWW-Authenticate", """Bearer error="invalid_token"""")
            exchange.reply(401)
        }
        GcsFusionUploader(config).use { uploader ->
            uploader.uploadJson(payload.toByteArray(), key).await()
            uploader.uploadJson(payload.toByteArray(), "$key/stream_complete.json").await()
        }
        assertEquals(1, requests.size)
    }

    @Test
    fun `disabled marker during a retryable GCS failure stops the next request`() {
        serve { exchange, _ ->
            writeDisabledMarker()
            exchange.reply(503)
        }
        GcsFusionUploader(config).use { uploader ->
            uploader.uploadJson(payload.toByteArray(), key).await()
        }
        assertEquals(1, requests.size)
    }

    @Test
    fun `disabled marker after starting a resumable session prevents sending the batch`() {
        serve { exchange, index ->
            if (index == 1) {
                writeDisabledMarker()
                exchange.responseHeaders.set("Location", "${config.endpoint}/session")
                exchange.reply(200, "")
            } else {
                exchange.reply(200)
            }
        }
        val file = temp.resolve("batch.csv.gz").apply { writeText(payload) }
        GcsFusionUploader(config).use { uploader ->
            uploader.upload(file, key, emptyMap()).await()
            uploader.uploadJson(payload.toByteArray(), "$key/stream_complete.json").await()
        }
        assertEquals(1, requests.size)
        assertTrue(requests.single().query!!.contains("uploadType=resumable"))
    }

    @Test
    fun `disabled marker written during a denied request prevents upload failure`() {
        serve { exchange, _ ->
            writeDisabledMarker()
            exchange.reply(403)
        }
        GcsFusionUploader(config).use { uploader ->
            uploader.uploadJson(payload.toByteArray(), key).await()
        }
        assertEquals(1, requests.size)
    }

    @Test
    fun `malformed missing and changed token files still fail without disabling uploads`() {
        serve { exchange, _ -> exchange.reply(200) }
        GcsFusionUploader(config).use { uploader ->
            uploader.uploadJson(payload.toByteArray(), key).await()
            fun assertTokenFailure(message: String) {
                val failure =
                    assertThrows(ExecutionException::class.java) {
                        uploader.uploadJson(payload.toByteArray(), key).await()
                    }
                val cause = assertInstanceOf(FusionTokenException::class.java, failure.cause)
                assertTrue(cause.message!!.contains(message), cause.message)
            }

            config.tokenFile.writeText("{}")
            assertTokenFailure("Malformed Fusion GCS token file")
            Files.delete(config.tokenFile)
            assertTokenFailure("Fusion GCS token file not found")
            writeToken(token, objectPrefix = "different/scope/")
            assertTokenFailure("Fusion GCS token scope changed")

            writeToken(token)
            uploader.uploadJson(payload.toByteArray(), key).await()
        }
        assertEquals(2, requests.size)
    }

    @Test
    fun `403 fails without retry and redacts service error response`() {
        serve { exchange, _ -> exchange.reply(403) }
        val error = failUpload()
        assertTrue(error.contains("${config.bucket}/$key"))
        assertTrue(error.contains("HTTP 403"))
        assertFalse(error.contains(token))
        assertEquals(1, requests.size)
    }

    @Test
    fun `first attempt collision fails`() {
        serve { exchange, _ -> exchange.reply(412) }
        assertTrue(failUpload().contains("Fusion object already exists: $key"))
        assertEquals(1, requests.size)
    }

    @Test
    fun `collision after a 5xx is accepted by uploader not retried inside SDK`() {
        serve { exchange, index -> exchange.reply(if (index == 1) 503 else 412) }
        GcsFusionUploader(config).use { it.uploadJson(payload.toByteArray(), key).await() }
        assertEquals(2, requests.size)
    }

    @Test
    fun `collision after a definite 4xx fails even if an earlier attempt was uncertain`() {
        serve { exchange, index -> exchange.reply(listOf(503, 401, 412)[index - 1]) }
        assertTrue(failUpload().contains("Fusion object already exists: $key"))
        assertEquals(3, requests.size)
    }

    @Test
    fun `upload succeeds after a 429`() {
        serve { exchange, index -> exchange.reply(if (index == 1) 429 else 200) }
        GcsFusionUploader(config).use { it.uploadJson(payload.toByteArray(), key).await() }
        assertEquals(2, requests.size)
    }

    @Test
    fun `collision after a 408 is accepted`() {
        serve { exchange, index -> exchange.reply(if (index == 1) 408 else 412) }
        GcsFusionUploader(config).use { it.uploadJson(payload.toByteArray(), key).await() }
        assertEquals(2, requests.size)
    }

    @Test
    fun `collision after a 429 fails`() {
        serve { exchange, index -> exchange.reply(if (index == 1) 429 else 412) }
        assertTrue(failUpload().contains("Fusion object already exists: $key"))
        assertEquals(2, requests.size)
    }

    @Test
    fun `upload fails after three 429 responses`() {
        serve { exchange, _ -> exchange.reply(429) }
        val failure = failUpload()
        assertTrue(failure.contains("HTTP 429"))
        assertFalse(failure.contains(token))
        assertEquals(3, requests.size)
    }

    @Test
    fun `upload to unreachable server preserves connection refused cause`() {
        server.start()
        server.stop(0)
        GcsFusionUploader(config, Duration.ofSeconds(1)).use { uploader ->
            val failure =
                assertThrows(ExecutionException::class.java) {
                    uploader.uploadJson(payload.toByteArray(), key).await()
                }
            val cause = assertInstanceOf(ConnectException::class.java, failure.cause?.cause)
            assertTrue(cause.message.orEmpty().contains("Connection refused", ignoreCase = true))
        }
    }

    @Test
    fun `does not use credential file or reachable metadata server for ADC`() {
        val credentialFile = temp.resolve("adc.json").apply { writeText("{not a valid ADC file}") }
        serve { exchange, _ -> exchange.reply(200) }
        EnvironmentVariables()
            .set("GOOGLE_APPLICATION_CREDENTIALS", credentialFile.toString())
            .set("GCE_METADATA_HOST", "127.0.0.1:${server.address.port}")
            .execute<Unit> {
                GcsFusionUploader(config).use { it.uploadJson(payload.toByteArray(), key).await() }
            }
        EnvironmentVariables()
            .remove("GOOGLE_APPLICATION_CREDENTIALS")
            .set("GCE_METADATA_HOST", "127.0.0.1:${server.address.port}")
            .execute<Unit> {
                GcsFusionUploader(config).use { it.uploadJson(payload.toByteArray(), key).await() }
            }
        assertEquals(2, requests.size)
        assertTrue(
            requests.all { it.path.startsWith("/upload/") && it.authorization == "Bearer $token" },
        )
    }

    @Test
    fun `close waits for an active upload`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        serve { exchange, _ ->
            started.countDown()
            release.await(10, TimeUnit.SECONDS)
            exchange.reply(200)
        }
        val uploader = GcsFusionUploader(config)
        try {
            val upload = uploader.uploadJson(payload.toByteArray(), key)
            assertTrue(started.await(10, TimeUnit.SECONDS))
            val closing = CountDownLatch(1)
            val close = CompletableFuture.runAsync {
                closing.countDown()
                uploader.close()
            }
            assertTrue(closing.await(10, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) { close.get(200, TimeUnit.MILLISECONDS) }
            release.countDown()
            close.await()
            assertTrue(upload.isDone)
            upload.await()
        } finally {
            release.countDown()
            uploader.close()
        }
    }

    @Test
    fun `batch upload fails within the retry budget when the server does not read the body`() {
        val release = CountDownLatch(1)
        val bodySizes = CopyOnWriteArrayList<Long>()
        val file = Files.write(temp.resolve("batch.csv.gz"), ByteArray(16 * 1024 * 1024))
        Executors.newCachedThreadPool().use { executor ->
            server.executor = executor
            server.createContext("/") { exchange ->
                exchange.use {
                    exchange.requestBody.readAllBytes()
                    exchange.responseHeaders.set("Location", "${config.endpoint}/session")
                    exchange.reply(200, "")
                }
            }
            server.createContext("/session") { exchange ->
                exchange.use {
                    bodySizes += exchange.requestHeaders.getFirst("Content-Length").toLong()
                    release.await()
                }
            }
            server.start()
            GcsFusionUploader(config, Duration.ofSeconds(1)).use { uploader ->
                try {
                    val upload = uploader.upload(file, key, emptyMap())
                    val failure = assertThrows(ExecutionException::class.java) { upload.await() }
                    assertTrue(failure.cause!!.message!!.contains("Fusion upload failed"))
                    assertEquals(3, bodySizes.size, "$bodySizes")
                    assertTrue(bodySizes.all { it >= 8 * 1024 * 1024 }, "$bodySizes")
                } finally {
                    release.countDown()
                    server.stop(0)
                }
            }
        }
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    fun `HTTPS upload fails within the retry budget when the proxy never answers CONNECT`() {
        val release = CountDownLatch(1)
        val connectRequests = CopyOnWriteArrayList<String>()
        val host = "fusion.invalid"
        ServerSocket().use { proxy ->
            proxy.bind(InetSocketAddress("127.0.0.1", 0))
            Executors.newSingleThreadExecutor().use { executor ->
                executor.submit {
                    val connections = mutableListOf<Socket>()
                    try {
                        repeat(3) {
                            val socket = proxy.accept()
                            connections += socket
                            socket.soTimeout = 3000
                            connectRequests += socket.getInputStream().bufferedReader().readLine()
                        }
                        release.await()
                    } finally {
                        connections.forEach { it.close() }
                    }
                }
                SystemProperties()
                    .set("https.proxyHost", "127.0.0.1")
                    .set("https.proxyPort", proxy.localPort.toString())
                    .set("http.nonProxyHosts", "localhost|127.*|[::1]")
                    .execute<Unit> {
                        val proxyConfig = configuration("https://$host")
                        GcsFusionUploader(proxyConfig, Duration.ofSeconds(1)).use { uploader ->
                            try {
                                val upload = uploader.uploadJson(payload.toByteArray(), key)
                                val failure =
                                    assertThrows(ExecutionException::class.java) { upload.await() }
                                assertTrue(
                                    failure.cause!!.message!!.contains("Fusion upload failed"),
                                )
                                assertEquals(
                                    List(3) { "CONNECT $host:443 HTTP/1.1" },
                                    connectRequests,
                                )
                            } finally {
                                release.countDown()
                                proxy.close()
                            }
                        }
                    }
            }
        }
    }

    private fun failUpload(): String =
        GcsFusionUploader(config).use { uploader ->
            assertThrows(ExecutionException::class.java) {
                    uploader.uploadJson(payload.toByteArray(), key).await()
                }
                .stackTraceToString()
        }

    private fun serve(respond: (HttpExchange, Int) -> Unit) {
        server.createContext("/") { exchange ->
            exchange.use {
                val body = exchange.requestBody
                val encoding = exchange.requestHeaders.getFirst("Content-Encoding")
                val decoded = if (encoding == "gzip") GZIPInputStream(body) else body
                requests +=
                    Request(
                        exchange.requestURI.path,
                        exchange.requestURI.rawQuery,
                        exchange.requestHeaders.getFirst("Authorization"),
                        decoded.bufferedReader().use { it.readText() },
                    )
                respond(exchange, requests.size)
            }
        }
        server.start()
    }

    private fun HttpExchange.reply(
        status: Int,
        body: String =
            if (status == 200) {
                """{"bucket":"${config.bucket}","name":"$key","generation":"1","size":"${payload.length}","crc32c":"$checksum"}"""
            } else {
                """{"error":{"code":$status,"message":"fixture response mentioning $token"}}"""
            },
    ) {
        val bytes = body.toByteArray()
        responseHeaders.set("Content-Type", "application/json")
        sendResponseHeaders(status, if (bytes.isEmpty()) -1L else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.write(bytes)
    }

    private fun writeDisabledMarker() {
        config.tokenFile.writeText("""{"disabled":true,"reason":"not_enabled"}""")
    }

    private fun writeToken(value: String, objectPrefix: String = config.objectPrefix) {
        config.tokenFile.writeText(
            """{"access_token":"$value","expires_at":"${Instant.now().plusSeconds(1860)}","bucket":"${config.bucket}","object_prefix":"$objectPrefix"}""",
        )
    }

    private fun CompletableFuture<*>.await() = get(10, TimeUnit.SECONDS)

    private data class Request(
        val path: String,
        val query: String?,
        val authorization: String?,
        val body: String,
    )
}
