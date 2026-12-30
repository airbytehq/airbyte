/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.integrations.destination.bigquery.copy

import com.google.auth.oauth2.OAuth2CredentialsWithRefresh
import com.google.cloud.storage.Blob
import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import io.airbyte.cdk.fusion.FusionConfiguration
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32C
import java.util.zip.GZIPInputStream
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import uk.org.webcompere.systemstubs.environment.EnvironmentVariables

class GcsArchiveUploaderTest {
    @TempDir lateinit var directory: Path
    private val key = "${fusionObjectPrefix}schema.json"
    private val contents = "archive bytes".toByteArray()

    @Test
    fun `whole file sends unchanged bytes and create-only metadata with CRC32C`() = runBlocking {
        ArchiveStorageFake().use { fake ->
            val uploader = uploader(fake)
            try {
                uploader.validateCredentials()
                assertTrue(fake.requests.isEmpty(), "Credential check must not query the bucket")
                uploader.upload(file(), key, "application/gzip", mapOf("stream-key" to "test"))
                val (start, finish) = fake.requests
                assertTrue(start.path.startsWith("/upload/storage/v1/b/platform-bucket/"))
                assertTrue(start.query!!.contains("ifGenerationMatch=0"))
                val metadata = io.airbyte.cdk.load.util.Jsons.readTree(start.body.decodeToString())
                assertEquals(key, metadata["name"].asText())
                assertEquals("application/gzip", metadata["contentType"].asText())
                assertEquals("test", metadata["metadata"]["stream-key"].asText())
                assertEquals(
                    CRC32C().apply { update(contents) }.encoded(),
                    metadata["crc32c"].asText(),
                )
                assertFalse(metadata.has("contentEncoding"))
                assertArrayEquals(contents, finish.body)
                assertEquals("Bearer original-token", start.authorization)
                assertEquals("Bearer original-token", finish.authorization)
            } finally {
                uploader.close()
            }
        }
    }

    @ParameterizedTest
    @CsvSource(
        "412, 200, 1, false",
        "408, 412, 2, true",
        "503, 412, 2, true",
        "401, 412, 2, false",
        "403, 200, 1, false",
    )
    fun `file retry rule uses the previous attempt and never exposes service bodies`(
        first: Int,
        second: Int,
        count: Int,
        succeeds: Boolean,
    ) = runBlocking {
        ArchiveStorageFake(startCodes = listOf(first, second)).use { fake ->
            val uploader = uploader(fake)
            try {
                val result = runCatching { uploader.upload(file(), key, "application/json") }
                assertEquals(succeeds, result.isSuccess)
                val error = result.exceptionOrNull()?.stackTraceToString().orEmpty()
                assertFalse(error.contains("original-token"))
                if (!succeeds) assertTrue(error.contains("platform-bucket/$key"), error)
                assertEquals(count, fake.requests.size)
            } finally {
                uploader.close()
            }
        }
    }

    @Test
    fun `401 re-reads the atomically replaced token once`() = runBlocking {
        val token = directory.resolve("token.json")
        ArchiveStorageFake(
                startCodes = listOf(401, 401),
                onStart = { index ->
                    if (index == 0) {
                        val refreshed =
                            writeFusionToken(directory.resolve("renewed.json"), token = "refreshed")
                        Files.move(
                            refreshed,
                            token,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        )
                    }
                },
            )
            .use { fake ->
                val uploader = uploader(fake)
                try {
                    val error =
                        assertThrows(IOException::class.java) {
                            runBlocking { uploader.upload(file(), key, "application/json") }
                        }
                    assertTrue(error.message!!.contains("HTTP 401"))
                    assertEquals(
                        listOf("Bearer original-token", "Bearer refreshed"),
                        fake.requests.map { it.authorization },
                    )
                } finally {
                    uploader.close()
                }
            }
    }

    @Test
    fun `the Fusion client supplies credentials even if a metadata host is configured`() {
        ArchiveStorageFake().use { fake ->
            EnvironmentVariables()
                .remove("GOOGLE_APPLICATION_CREDENTIALS")
                .set("GCE_METADATA_HOST", URI.create(fake.endpoint).authority)
                .execute<Unit> {
                    runBlocking {
                        val uploader = uploader(fake)
                        try {
                            uploader.upload(file(), key, "application/json")
                            assertEquals(2, fake.requests.size)
                            assertTrue(
                                fake.requests.all { it.authorization == "Bearer original-token" },
                            )
                        } finally {
                            uploader.close()
                        }
                    }
                }
        }
    }

    @Test
    fun `socket timeout then collision succeeds without a third attempt`() = runBlocking {
        val (storage, uploader) = mockUploader()
        val calls = AtomicInteger()
        every {
            storage.createFrom(
                any<BlobInfo>(),
                any<InputStream>(),
                any<Int>(),
                any<Storage.BlobWriteOption>(),
                any<Storage.BlobWriteOption>(),
            )
        } answers
            {
                if (calls.incrementAndGet() == 1) throw SocketTimeoutException()
                throw com.google.cloud.storage.StorageException(412, "already exists")
            }
        try {
            uploader.upload(file(), key, "application/json")
            assertEquals(2, calls.get())
        } finally {
            uploader.close()
        }
    }

    @Test
    fun `no more than four whole files are uploading at once`() = runBlocking {
        val (storage, uploader) = mockUploader()
        val entered = CountDownLatch(4)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        every {
            storage.createFrom(
                any<BlobInfo>(),
                any<InputStream>(),
                any<Int>(),
                any<Storage.BlobWriteOption>(),
                any<Storage.BlobWriteOption>(),
            )
        } answers
            {
                calls.incrementAndGet()
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                mockk<Blob>()
            }
        val file = file()
        val uploads =
            (1..6).map {
                async(Dispatchers.IO) { uploader.upload(file, "$key-$it", "application/json") }
            }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(4, calls.get())
        } finally {
            release.countDown()
            try {
                uploads.awaitAll()
            } finally {
                uploader.close()
                uploader.close()
            }
        }
        assertEquals(6, calls.get())
        verify(exactly = 1) { storage.close() }
    }

    @ParameterizedTest
    @CsvSource("true", "false")
    fun `upload deadline interrupts the reader and poisons on unsafe cleanup`(stops: Boolean) {
        val (storage, uploader) = mockUploader(Duration.ofMillis(500), Duration.ofMillis(200))
        val started = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val input = AtomicReference<InputStream>()
        every {
            storage.createFrom(
                any<BlobInfo>(),
                any<InputStream>(),
                any<Int>(),
                any<Storage.BlobWriteOption>(),
                any<Storage.BlobWriteOption>(),
            )
        } answers
            {
                input.set(secondArg())
                started.countDown()
                try {
                    check(release.await(10, TimeUnit.SECONDS))
                } catch (e: InterruptedException) {
                    interrupted.countDown()
                    if (stops) throw e
                    check(release.await(10, TimeUnit.SECONDS))
                }
                mockk<Blob>()
            }
        val file = file()
        try {
            val failure = runBlocking {
                runCatching { uploader.upload(file, key, "application/json") }.exceptionOrNull()
            }
            assertEquals(0L, started.count)
            assertTrue(interrupted.await(2, TimeUnit.SECONDS))
            if (stops) {
                assertInstanceOf(TimeoutCancellationException::class.java, failure)
                assertThrows(IOException::class.java) { input.get().read() }
            } else {
                assertEquals(
                    file,
                    assertInstanceOf(ArchiveReaderStillActiveException::class.java, failure).path,
                )
                assertThrows(IllegalStateException::class.java) {
                    runBlocking { uploader.upload(file, key, "application/json") }
                }
            }
        } finally {
            release.countDown()
            uploader.close()
        }
    }

    private fun file() = Files.write(directory.resolve("archive"), contents)

    private fun uploader(fake: ArchiveStorageFake): GcsArchiveUploader {
        val path = writeFusionToken(directory.resolve("token.json"), token = "original-token")
        val env = fusionEnvironment(path) + ("AIRBYTE_FUSION_GCS_ENDPOINT" to fake.endpoint)
        return GcsArchiveUploader(
            requireNotNull(FusionConfiguration.fromEnvironment(env)),
            fake.clientTls,
        )
    }

    private fun mockUploader(
        uploadTimeout: Duration = Duration.ofSeconds(10),
        cleanupTimeout: Duration = Duration.ofSeconds(2),
    ): Pair<Storage, GcsArchiveUploader> {
        val storage = mockk<Storage>(relaxed = true)
        val credentials = mockk<OAuth2CredentialsWithRefresh>(relaxed = true)
        return storage to
            GcsArchiveUploader("archive", credentials, storage, uploadTimeout, cleanupTimeout)
    }
}

internal class ArchiveStorageFake(
    private val startCodes: List<Int> = emptyList(),
    private val chunkCodes: List<Int> = emptyList(),
    private val finalizeCodes: List<Int> = emptyList(),
    private val onStart: (Int) -> Unit = {},
    private val onChunk: (Int) -> Unit = {},
    private val respondToFirstFinalize: ((HttpExchange) -> Unit)? = null,
) : AutoCloseable {
    data class Request(
        val path: String,
        val query: String?,
        val authorization: String?,
        val range: String?,
        val hash: String?,
        val body: ByteArray,
    )

    private val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val endpoint = "https://127.0.0.1:${server.address.port}"
    val clientTls: SSLContext
        get() = tls.second

    val requests = CopyOnWriteArrayList<Request>()
    private var starts = 0
    private var chunks = 0
    private var finalizes = 0

    init {
        server.httpsConfigurator = HttpsConfigurator(tls.first)
        server.createContext("/") { exchange -> exchange.use(::respond) }
        server.start()
    }

    private fun respond(exchange: HttpExchange) {
        val headers = exchange.requestHeaders
        val body =
            exchange.requestBody
                .let {
                    if (headers.getFirst("Content-Encoding") == "gzip") GZIPInputStream(it) else it
                }
                .use { it.readBytes() }
        val request =
            Request(
                exchange.requestURI.path,
                exchange.requestURI.rawQuery,
                headers.getFirst("Authorization"),
                headers.getFirst("Content-Range"),
                headers.getFirst("X-Goog-Hash"),
                body,
            )
        requests += request
        val size = request.range?.substringAfterLast('/')?.toLongOrNull()
        when {
            exchange.requestMethod == "POST" && request.path.startsWith("/upload/storage/v1/") -> {
                val index = starts++
                onStart(index)
                val code = startCodes.getOrElse(index) { 200 }
                exchange.responseHeaders.set("Location", "$endpoint/session")
                exchange.reply(code, if (code == 200) "" else errorBody(code))
            }
            exchange.requestMethod == "PUT" && request.path == "/session" && size != null -> {
                val index = finalizes++
                if (index == 0 && respondToFirstFinalize != null) {
                    respondToFirstFinalize.invoke(exchange)
                    return
                }
                val code = finalizeCodes.getOrElse(index) { 200 }
                exchange.reply(
                    code,
                    if (code == 200)
                        """{"bucket":"platform-bucket","name":"archive","generation":"1","size":"$size"}"""
                    else errorBody(code),
                )
            }
            exchange.requestMethod == "PUT" &&
                request.path == "/session" &&
                request.range?.startsWith("bytes ") == true -> {
                val index = chunks++
                onChunk(index)
                val code = chunkCodes.getOrElse(index) { 308 }
                if (code == 308) {
                    val end = request.range.substringBefore('/').substringAfterLast('-')
                    exchange.responseHeaders.set("Range", "bytes=0-$end")
                }
                exchange.reply(code, if (code == 308) "" else errorBody(code))
            }
            else -> exchange.reply(404, errorBody(404))
        }
    }

    private fun errorBody(code: Int) =
        """{"error":{"code":$code,"message":"fixture error mentioning original-token"}}"""

    private fun HttpExchange.reply(status: Int, body: String) {
        responseHeaders.set("Content-Type", "application/json")
        val bytes = body.toByteArray()
        sendResponseHeaders(status, if (bytes.isEmpty()) -1L else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.write(bytes)
    }

    override fun close() = server.stop(0)

    private companion object {
        val tls by lazy {
            val keyPair =
                KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
            val name = X500Name("CN=BigQuery archive fixture")
            val now = Instant.now()
            val certificate =
                JcaX509CertificateConverter()
                    .getCertificate(
                        JcaX509v3CertificateBuilder(
                                name,
                                BigInteger.ONE,
                                Date.from(now.minusSeconds(60)),
                                Date.from(now.plusSeconds(3600)),
                                name,
                                keyPair.public,
                            )
                            .addExtension(
                                Extension.subjectAlternativeName,
                                false,
                                GeneralNames(GeneralName(GeneralName.iPAddress, "127.0.0.1")),
                            )
                            .build(
                                JcaContentSignerBuilder("SHA256withECDSA").build(keyPair.private),
                            ),
                    )
            val password = charArrayOf()
            val store =
                KeyStore.getInstance("PKCS12").apply {
                    load(null, null)
                    setKeyEntry("fixture", keyPair.private, password, arrayOf(certificate))
                    setCertificateEntry("trusted-fixture", certificate)
                }
            val keys =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                    init(store, password)
                }
            val trust =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                    init(store)
                }
            SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) } to
                SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
        }
    }
}
