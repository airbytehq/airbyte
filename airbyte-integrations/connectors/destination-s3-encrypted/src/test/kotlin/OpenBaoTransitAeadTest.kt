/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted

import com.fasterxml.jackson.databind.ObjectMapper
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.subtle.AesGcmJce
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.integrations.destination.s3_encrypted.encryption.*
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.util.Base64
import java.util.HexFormat
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class OpenBaoTransitAeadTest {
    @TempDir lateinit var dir: Path

    private data class Seen(
        val method: String,
        val path: String,
        val headers: Map<String, List<String>>,
        val body: String,
    )

    private data class Reply(
        val status: Int,
        val body: String,
        val hangMillis: Long = 0,
        val bodyDelayMillis: Long = 0,
        val byteDelayMillis: Long = 0,
    )

    private val mapper = ObjectMapper()
    private val seen = CopyOnWriteArrayList<Seen>()
    private val sleeps = CopyOnWriteArrayList<Long>()
    private val headersSent = AtomicInteger()
    private lateinit var server: HttpServer
    private lateinit var base: URI

    /** Scripted by each test; the default behaves like a healthy Transit. */
    private var responder: (Seen, Int) -> Reply = { request, _ -> transit(request) }

    private val kek = AesGcmJce(ByteArray(32) { (it + 1).toByte() })
    private val aad = byteArrayOf(0x01, 0x02, 0xff.toByte(), 0x00)

    @BeforeEach
    fun start() {
        AeadConfig.register()
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
        base = URI("http://127.0.0.1:${server.address.port}")
    }

    @AfterEach
    fun stop() {
        try {
            server.stop(0) // Some tests stop it themselves.
        } catch (_: RuntimeException) {}
    }

    private fun handle(exchange: HttpExchange) {
        val headers = TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER)
        exchange.requestHeaders.forEach { (k, v) -> headers[k] = v }
        val request =
            Seen(
                exchange.requestMethod,
                exchange.requestURI.path,
                headers,
                exchange.requestBody.readAllBytes().toString(Charsets.UTF_8),
            )
        seen += request
        val reply = responder(request, seen.size)
        if (reply.hangMillis > 0) Thread.sleep(reply.hangMillis)
        val bytes = reply.body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(reply.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        headersSent.incrementAndGet()
        try {
            if (reply.bodyDelayMillis > 0) Thread.sleep(reply.bodyDelayMillis)
            if (bytes.isNotEmpty())
                exchange.responseBody.use { output ->
                    if (reply.byteDelayMillis > 0) {
                        for (byte in bytes) {
                            output.write(byte.toInt())
                            output.flush()
                            Thread.sleep(reply.byteDelayMillis)
                        }
                    } else output.write(bytes)
                }
        } catch (_: java.io.IOException) {
            // Deadline tests deliberately cancel the response while the server is writing.
        } finally {
            exchange.close()
        }
    }

    /** A tiny Transit: AES-GCM with a fixed key, honouring associated_data like the real one. */
    private fun transit(request: Seen): Reply {
        val body = mapper.readTree(request.body)
        val associated =
            body
                .path("associated_data")
                .takeIf { it.isTextual }
                ?.textValue()
                ?.let {
                    Base64.getDecoder().decode(it)
                } ?: ByteArray(0)
        return try {
            if (request.path.contains("/encrypt/")) {
                val clear = Base64.getDecoder().decode(body.path("plaintext").textValue())
                val sealed = Base64.getEncoder().encodeToString(kek.encrypt(clear, associated))
                Reply(
                    200,
                    """{"data":{"ciphertext":"vault:v1:$sealed","key_version":1},"warnings":["w"],"lease_id":""}""",
                )
            } else {
                val ct = body.path("ciphertext").textValue().removePrefix("vault:v1:")
                val clear = kek.decrypt(Base64.getDecoder().decode(ct), associated)
                Reply(
                    200,
                    """{"data":{"plaintext":"${Base64.getEncoder().encodeToString(clear)}"}}""",
                )
            }
        } catch (_: GeneralSecurityException) {
            Reply(400, """{"errors":["CANARY-body decryption failed"]}""")
        }
    }

    private fun client(nanoTime: () -> Long = System::nanoTime) =
        OpenBaoTransitClient(base, nanoTime = nanoTime, sleeper = { sleeps += it })

    private fun aead() = OpenBaoTransitAead(client(), "transit_test", "test-key")

    @Test
    fun `stalled and trickling bodies cannot outlive the remaining deadline`() {
        for (trickle in listOf(false, true)) {
            responder = { request, _ ->
                transit(request)
                    .copy(
                        bodyDelayMillis = if (trickle) 0 else 1000,
                        byteDelayMillis = if (trickle) 30 else 0,
                    )
            }
            val ticks = listOf(0L, 9_750_000_000L).iterator()
            val before = headersSent.get()
            val started = System.nanoTime()
            client { if (ticks.hasNext()) ticks.next() else 11_000_000_000L }
                .use { client ->
                    val error =
                        assertThrows<OpenBaoException> {
                            client.encrypt("transit_test", "test-key", byteArrayOf(1), aad)
                        }
                    assertEquals("DEADLINE_EXCEEDED", error.code)
                }
            assertTrue(headersSent.get() > before, "The response must reach its body phase")
            assertTrue(
                System.nanoTime() - started < 900_000_000L,
                "The body must be cancelled before it completes",
            )
        }
    }

    @Test
    fun `encrypt sends the transit request without a token and binds associated data`() {
        val plaintext = "keyset-bytes".toByteArray()
        val wrapped = aead().encrypt(plaintext, aad)

        val request = seen.single()
        assertEquals("POST", request.method)
        assertEquals("/v1/transit_test/encrypt/test-key", request.path)
        assertEquals(listOf("true"), request.headers["X-Vault-Request"])
        assertFalse(request.headers.containsKey("X-Vault-Token"))
        assertFalse(request.headers.containsKey("Authorization"))
        val body = mapper.readTree(request.body)
        assertArrayEquals(plaintext, Base64.getDecoder().decode(body["plaintext"].textValue()))
        assertArrayEquals(aad, Base64.getDecoder().decode(body["associated_data"].textValue()))
        assertTrue(String(wrapped, Charsets.UTF_8).startsWith("vault:v1:"))
    }

    @Test
    fun `decrypt reverses encrypt and a wrong associated data is rejected`() {
        val plaintext = ByteArray(64) { it.toByte() }
        val wrapped = aead().encrypt(plaintext, aad)
        assertArrayEquals(plaintext, aead().decrypt(wrapped, aad))
        val error = assertThrows<OpenBaoException> { aead().decrypt(wrapped, byteArrayOf(9)) }
        assertEquals("INVALID_ARGUMENT", error.code)
    }

    @Test
    fun `statuses map to codes and only transient ones retry`() {
        data class Case(val status: Int, val code: String, val requests: Int)
        listOf(
                Case(400, "INVALID_ARGUMENT", 1),
                Case(403, "PERMISSION_DENIED", 1),
                Case(404, "NOT_FOUND", 1),
                Case(412, "FAILED_PRECONDITION", 1),
                Case(418, "CRYPTO_FAILURE", 1),
                Case(500, "INTERNAL", 1),
                Case(429, "RESOURCE_EXHAUSTED", 3),
                Case(502, "UNAVAILABLE", 3),
                Case(503, "UNAVAILABLE", 3),
                Case(504, "UNAVAILABLE", 3),
            )
            .forEach { case ->
                seen.clear()
                sleeps.clear()
                responder = { _, _ -> Reply(case.status, """{"errors":["CANARY-body"]}""") }
                val error =
                    assertThrows<OpenBaoException>("status ${case.status}") {
                        aead().encrypt(byteArrayOf(1), aad)
                    }
                assertEquals(case.code, error.code, "status ${case.status}")
                assertEquals(case.requests, seen.size, "requests for ${case.status}")
                assertEquals(case.requests - 1, sleeps.size)
            }
    }

    @Test
    fun `transient failure then success returns and backs off`() {
        responder = { request, n -> if (n == 1) Reply(503, "") else transit(request) }
        val wrapped = aead().encrypt(byteArrayOf(7), aad)
        assertEquals(2, seen.size)
        assertEquals(listOf(200L), sleeps)
        assertTrue(wrapped.isNotEmpty())
    }

    @Test
    fun `backoff doubles up to the cap`() {
        responder = { _, _ -> Reply(503, "") }
        assertThrows<OpenBaoException> { aead().encrypt(byteArrayOf(1), aad) }
        assertEquals(listOf(200L, 400L), sleeps)
    }

    @Test
    fun `an exhausted overall budget fails before any request`() {
        val ticks = listOf(0L, 11_000_000_000L).iterator()
        val error =
            assertThrows<OpenBaoException> {
                OpenBaoTransitAead(
                        client { if (ticks.hasNext()) ticks.next() else 11_000_000_000L },
                        "transit_test",
                        "test-key",
                    )
                    .encrypt(byteArrayOf(1), aad)
            }
        assertEquals("DEADLINE_EXCEEDED", error.code)
        assertEquals(0, seen.size)
    }

    @Test
    fun `a request that exceeds its timeout is a deadline error`() {
        responder = { _, _ -> Reply(200, "{}", hangMillis = 2_000) }
        // Budget leaves 200ms for the first attempt; the later clock reads exhaust it.
        val ticks = listOf(0L, 9_800_000_000L).iterator()
        val error =
            assertThrows<OpenBaoException> {
                OpenBaoTransitAead(
                        client { if (ticks.hasNext()) ticks.next() else 11_000_000_000L },
                        "transit_test",
                        "test-key",
                    )
                    .encrypt(byteArrayOf(1), aad)
            }
        assertEquals("DEADLINE_EXCEEDED", error.code)
    }

    @Test
    fun `connection failures are unavailable and retried`() {
        server.stop(0)
        val error = assertThrows<OpenBaoException> { aead().encrypt(byteArrayOf(1), aad) }
        assertEquals("UNAVAILABLE", error.code)
        assertEquals(2, sleeps.size)
    }

    @Test
    fun `malformed or hostile responses are rejected`() {
        listOf(
                "not json",
                "{}",
                """{"data":{}}""",
                """{"data":{"ciphertext":5}}""",
                """{"data":{"ciphertext":"plain-text"}}""",
                """{"data":{"ciphertext":"vault:v0:AAAA"}}""",
                """{"data":{"ciphertext":"vault:v1:${"A".repeat(20_000)}"}}""",
                "x".repeat(70_000),
            )
            .forEach { body ->
                responder = { _, _ -> Reply(200, body) }
                val error = assertThrows<OpenBaoException> { aead().encrypt(byteArrayOf(1), aad) }
                assertEquals("CRYPTO_FAILURE", error.code, body.take(40))
            }
    }

    @Test
    fun `errors never carry the address body or a cause`() {
        responder = { _, _ -> Reply(403, """{"errors":["CANARY-body 127.0.0.1"]}""") }
        val error = assertThrows<OpenBaoException> { aead().encrypt(byteArrayOf(1), aad) }
        assertEquals("OpenBao Transit request failed", error.message)
        assertNull(error.cause)
        val sanitized = cryptoFailure(error)
        assertEquals("PERMISSION_DENIED", sanitized.code)
        assertFalse(sanitized.message!!.contains("CANARY"))
        assertFalse(sanitized.message!!.contains("127.0.0.1"))
        assertNull(sanitized.cause)
    }

    @Test
    fun `mount and key are validated before any request`() {
        assertThrows<OpenBaoException> {
            OpenBaoTransitAead(client(), "../sys", "k").encrypt(byteArrayOf(1), aad)
        }
        assertThrows<OpenBaoException> {
            OpenBaoTransitAead(client(), "transit", "a/b").encrypt(byteArrayOf(1), aad)
        }
        assertEquals(0, seen.size)
    }

    private val profile = "s3-bao-v1"
    private val baoUri = "openbao://transit_test/keys/test-key"

    private fun registry(provider: String = KmsProviders.OPENBAO_TRANSIT, uri: String = baoUri) =
        StreamingProfiles(
            version = 1,
            profiles =
                mapOf(
                    profile to StreamingProfile(provider, uri, EncryptedFileCodec.ALGORITHM, 1),
                ),
        )

    @Test
    fun `tink wraps a keyset through the aead and reads it back with the same aad only`() {
        val handle = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
        val keysetAad = EncryptedFileCodec.keysetAad(profile)
        val wrapped =
            TinkProtoKeysetFormat.serializeEncryptedKeyset(
                handle,
                aead(),
                keysetAad,
                RegistryConfiguration.get(),
            )
        assertEquals(1, seen.size)
        assertTrue(String(wrapped, Charsets.ISO_8859_1).contains("vault:v1:"))
        TinkProtoKeysetFormat.parseEncryptedKeyset(wrapped, aead(), keysetAad)
        assertThrows<GeneralSecurityException> {
            TinkProtoKeysetFormat.parseEncryptedKeyset(
                wrapped,
                aead(),
                EncryptedFileCodec.keysetAad("other-profile"),
            )
        }
    }

    @Test
    fun `a session wraps one keyset for many files and the files open with that keyset`() {
        val provider = StreamingProvider.open(registry(), OpenBaoTransitKek(client()))
        val session = provider.encryptor(profile)
        val dataset = "test-files"
        val files =
            (1..2).map { n ->
                val id = UUID.randomUUID().toString()
                val clear = ByteArray(1024 * n) { (it % 251).toByte() }
                Triple(
                    id,
                    clear,
                    session.encrypt(clear.inputStream(), clear.size.toLong(), dataset, id, dir),
                )
            }
        assertEquals(1, seen.size, "one encrypt request for the whole session")
        assertTrue(seen.single().path.contains("/encrypt/"))
        files.forEach { (id, clear, path) ->
            Files.newInputStream(path).use { source ->
                val (header, raw) = EncryptedFileCodec.read(source)
                val wrapped = Base64.getDecoder().decode(header.encryptedKeyset)
                assertTrue(String(wrapped, Charsets.ISO_8859_1).contains("vault:v1:"))
                val primitive =
                    TinkProtoKeysetFormat.parseEncryptedKeyset(
                            wrapped,
                            aead(),
                            EncryptedFileCodec.keysetAad(profile),
                            RegistryConfiguration.get(),
                        )
                        .getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
                assertArrayEquals(
                    clear,
                    primitive
                        .newDecryptingStream(source, EncryptedFileCodec.fileAad(raw, dataset, id))
                        .readBytes(),
                )
            }
        }
        provider.close()
    }

    @Test
    fun `an openbao failure surfaces as a sanitized file encryption error`() {
        responder = { _, _ -> Reply(403, "") }
        val provider = StreamingProvider.open(registry(), OpenBaoTransitKek(client()))
        val error = assertThrows<FileEncryptionException> { provider.encryptor(profile) }
        assertEquals("PERMISSION_DENIED", error.code)
        assertNull(error.cause)
        assertFalse(error.message!!.contains("127.0.0.1"))
    }

    @Test
    fun `registry accepts one provider per registry and a matching uri only`() {
        registry().validate()
        assertEquals(KmsProviders.OPENBAO_TRANSIT, registry().provider())
        val gcp = "gcp-kms://projects/p/locations/global/keyRings/r/cryptoKeys/k"
        registry(KmsProviders.GCP_KMS, gcp).validate()
        assertThrows<ConfigErrorException> { registry(KmsProviders.GCP_KMS, baoUri).validate() }
        assertThrows<ConfigErrorException> {
            registry(KmsProviders.OPENBAO_TRANSIT, gcp).validate()
        }
        assertThrows<ConfigErrorException> { registry("aws-kms", "aws-kms://arn").validate() }
        assertThrows<ConfigErrorException> { registry(provider = "", uri = baoUri).validate() }
        val mixed =
            StreamingProfiles(
                version = 1,
                profiles =
                    mapOf(
                        "a" to
                            StreamingProfile(
                                KmsProviders.GCP_KMS,
                                gcp,
                                EncryptedFileCodec.ALGORITHM,
                                1,
                            ),
                        "b" to
                            StreamingProfile(
                                KmsProviders.OPENBAO_TRANSIT,
                                baoUri,
                                EncryptedFileCodec.ALGORITHM,
                                1,
                            ),
                    ),
            )
        assertThrows<ConfigErrorException> { mixed.validate() }
        listOf(
                "openbao://transit/keys/../x",
                "openbao://a/b/keys/k",
                "openbao://transit/keys/k/extra",
                "openbao:///keys/k",
                "openbao://transit/keys/k?x=1",
                "openbao://user@transit/keys/k",
            )
            .forEach { uri ->
                assertThrows<ConfigErrorException>(uri) { registry(uri = uri).validate() }
            }
    }

    @Test
    fun `a registry file with openbao profiles loads and a mixed one does not`() {
        val file = dir.resolve("profiles.json")
        Files.writeString(
            file,
            """{"version":1,"profiles":{"s3-bao-v1":{"provider":"openbao-transit","kms_key_uri":"$baoUri","streaming_algorithm":"AES128_GCM_HKDF_1MB","file_format_version":1}}}""",
        )
        assertEquals(KmsProviders.OPENBAO_TRANSIT, StreamingProfiles.load(file).provider())
        Files.writeString(
            file,
            """{"version":1,"profiles":{"a":{"provider":"openbao-transit","kms_key_uri":"$baoUri","streaming_algorithm":"AES128_GCM_HKDF_1MB","file_format_version":1},"b":{"provider":"gcp-kms","kms_key_uri":"gcp-kms://projects/p/locations/global/keyRings/r/cryptoKeys/k","streaming_algorithm":"AES128_GCM_HKDF_1MB","file_format_version":1}}}""",
        )
        assertThrows<ConfigErrorException> { StreamingProfiles.load(file) }
    }

    @Test
    fun `address parsing accepts https and in cluster http only with the flag`() {
        fun env(vararg pairs: Pair<String, String>): (String) -> String? = mapOf(*pairs)::get
        val addr = OpenBaoAddress.ADDRESS_ENV
        val flag = OpenBaoAddress.ALLOW_INSECURE_ENV

        assertEquals(
            URI("https://bao.example.com:8200"),
            OpenBaoAddress.parse(env(addr to "https://bao.example.com:8200/")),
        )
        assertEquals(
            URI("http://openbao-writer-proxy.airbyte-abctl.svc.cluster.local:8100"),
            OpenBaoAddress.parse(
                env(
                    addr to "http://openbao-writer-proxy.airbyte-abctl.svc.cluster.local:8100",
                    flag to "true",
                ),
            ),
        )
        assertEquals(
            URI("http://127.0.0.1:8100"),
            OpenBaoAddress.parse(env(addr to "http://127.0.0.1:8100", flag to "true")),
        )
        listOf(
                env(addr to "http://openbao-writer-proxy.airbyte-abctl.svc:8100"),
                env(addr to "http://openbao-writer-proxy.airbyte-abctl.svc:8100", flag to "yes"),
                env(addr to "http://192.0.2.10:8200", flag to "true"),
                env(addr to "http://bao.example.com", flag to "true"),
                env(addr to "https://u:p@bao.example.com"),
                env(addr to "https://bao.example.com/v1"),
                env(addr to "https://bao.example.com?x=1"),
                env(addr to "https://bao.example.com#f"),
                env(addr to "ftp://bao.example.com"),
                env(addr to "https://"),
                env(addr to "not a uri"),
                env(addr to "   "),
                env(),
            )
            .forEachIndexed { i, e ->
                val error =
                    assertThrows<ConfigErrorException>("case $i") { OpenBaoAddress.parse(e) }
                assertFalse(error.message!!.contains("192.0.2.10"))
                assertFalse(error.message!!.contains("bao.example.com"))
            }
    }

    @Test
    fun `opening an openbao registry without an address is a config error and makes no request`() {
        assertThrows<ConfigErrorException> { StreamingProvider.open(registry()) { null } }
        assertEquals(0, seen.size)
    }

    @Test
    fun `exports a cross language file vector for the python readers`() {
        val dataset = "openbao-fixture-v1"
        val provider = StreamingProvider.open(registry(), OpenBaoTransitKek(client()))
        val clear = ByteArray(1024) { (it % 251).toByte() }
        val fileId = "7c1f2a3b-4d5e-4f60-8a71-92b3c4d5e6f7"
        val encrypted =
            provider
                .encryptor(profile)
                .encrypt(clear.inputStream(), clear.size.toLong(), dataset, fileId, dir)
        val out = Path.of("build/cross-language")
        Files.createDirectories(out)
        Files.copy(
            encrypted,
            out.resolve("kotlin-openbao-1024.tink"),
            StandardCopyOption.REPLACE_EXISTING,
        )
        val hex = HexFormat.of()
        mapper
            .writerWithDefaultPrettyPrinter()
            .writeValue(
                out.resolve("kotlin-openbao-1024.json").toFile(),
                mapOf(
                    "test_only" to true,
                    "note" to "Fake Transit: AES-GCM with kek_key_hex. Not a real key.",
                    "profile_id" to profile,
                    "kms_key_uri" to baoUri,
                    "kek_key_hex" to hex.formatHex(ByteArray(32) { (it + 1).toByte() }),
                    "dataset_id" to dataset,
                    "file_id" to fileId,
                    "plaintext_size" to clear.size,
                    "plaintext_sha256" to
                        hex.formatHex(
                            java.security.MessageDigest.getInstance("SHA-256").digest(clear),
                        ),
                ),
            )
    }
}
