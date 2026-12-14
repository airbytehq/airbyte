/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.ObjectMapper
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.subtle.AesGcmJce
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.airbyte.cdk.ConfigErrorException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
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

class OpenBaoTransitAeadTest {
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
        val sanitized = sanitizedCryptoError(error)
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

    @Test
    fun `tink wraps a keyset through the aead and reads it back with the same aad only`() {
        val handle = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
        val wrapped =
            TinkProtoKeysetFormat.serializeEncryptedKeyset(
                handle,
                aead(),
                aad,
                RegistryConfiguration.get(),
            )
        assertEquals(1, seen.size)
        assertTrue(String(wrapped, Charsets.ISO_8859_1).contains("vault:v1:"))

        val reopened =
            TinkProtoKeysetFormat.parseEncryptedKeyset(wrapped, aead(), aad)
                .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        val ciphertext =
            handle
                .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
                .encrypt(byteArrayOf(5, 6), aad)
        assertArrayEquals(byteArrayOf(5, 6), reopened.decrypt(ciphertext, aad))
        assertThrows<GeneralSecurityException> {
            TinkProtoKeysetFormat.parseEncryptedKeyset(wrapped, aead(), byteArrayOf(9))
        }
    }

    @Test
    fun `a writer wraps one keyset per profile no matter how many fields it encrypts`() {
        val registry =
            ProfileRegistry(
                profiles =
                    mapOf(
                        "bao-v1" to
                            EncryptionProfile(
                                provider = KmsProviders.OPENBAO_TRANSIT,
                                kmsKeyUri = "openbao://transit_test/keys/test-key",
                            ),
                    ),
            )
        val provider = EnvelopeProvider.open(registry, OpenBaoTransitKek(client()))
        val encryptor = provider.encryptor("bao-v1")
        repeat(3) {
            encryptor.encrypt(
                "value-$it",
                LogicalType.STRING,
                EncryptionContext(
                    "dataset-v1",
                    "users-v1",
                    "email-v1",
                    UUID.randomUUID().toString(),
                ),
            )
        }
        assertEquals(1, seen.size)
        assertTrue(seen.single().path.contains("/encrypt/"))
        assertTrue(String(encryptor.encryptedKeyset, Charsets.ISO_8859_1).contains("vault:v1:"))
        // The keyset AAD is bound: only the right profile opens it.
        TinkProtoKeysetFormat.parseEncryptedKeyset(
            encryptor.encryptedKeyset,
            aead(),
            TinkFieldEncryptor.keysetAssociatedData("bao-v1"),
        )
        assertThrows<GeneralSecurityException> {
            TinkProtoKeysetFormat.parseEncryptedKeyset(
                encryptor.encryptedKeyset,
                aead(),
                TinkFieldEncryptor.keysetAssociatedData("other-profile"),
            )
        }
        provider.close()
    }

    @Test
    fun `an openbao failure surfaces as a sanitized field encryption error`() {
        responder = { _, _ -> Reply(403, "") }
        val registry =
            ProfileRegistry(
                profiles =
                    mapOf(
                        "bao-v1" to
                            EncryptionProfile(
                                provider = KmsProviders.OPENBAO_TRANSIT,
                                kmsKeyUri = "openbao://transit_test/keys/test-key",
                            ),
                    ),
            )
        val encryptor =
            EnvelopeProvider.open(registry, OpenBaoTransitKek(client())).encryptor("bao-v1")
        val error =
            assertThrows<FieldEncryptionException> {
                encryptor.encrypt(
                    "v",
                    LogicalType.STRING,
                    EncryptionContext(
                        "dataset-v1",
                        "users-v1",
                        "email-v1",
                        UUID.randomUUID().toString(),
                    ),
                )
            }
        assertEquals("PERMISSION_DENIED", error.code)
        assertNull(error.cause)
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
        val registry =
            ProfileRegistry(
                profiles =
                    mapOf(
                        "bao-v1" to
                            EncryptionProfile(
                                provider = KmsProviders.OPENBAO_TRANSIT,
                                kmsKeyUri = "openbao://transit_test/keys/test-key",
                            ),
                    ),
            )
        assertThrows<ConfigErrorException> { EnvelopeProvider.open(registry) { null } }
        assertEquals(0, seen.size)
    }

    @Test
    fun `exports a cross language vector for the python readers`() {
        val profile = "pii-bao-v1"
        val registry =
            ProfileRegistry(
                profiles =
                    mapOf(
                        profile to
                            EncryptionProfile(
                                provider = KmsProviders.OPENBAO_TRANSIT,
                                kmsKeyUri = "openbao://transit_test/keys/test-key",
                            ),
                    ),
            )
        val encryptor =
            EnvelopeProvider.open(registry, OpenBaoTransitKek(client())).encryptor(profile)
        val rawId = "2f6b9f3e-1c4d-4e7a-8b21-0a1b2c3d4e5f"
        val fields =
            listOf(
                Triple("email-v1", null, "alice@example.com"),
                Triple("profile-v1", "/contact/phone", "+84 90 000 0000"),
            )
        val hex = HexFormat.of()
        val vectors = fields.map { (field, path, value) ->
            val context = EncryptionContext("openbao-fixture-v1", "users-v1", field, rawId, path)
            mapOf(
                "field_id" to field,
                "concrete_path" to path,
                "expected" to value,
                "envelope_hex" to
                    hex.formatHex(encryptor.encrypt(value, LogicalType.STRING, context)),
            )
        }
        val out = Path.of("build/codec/kotlin-openbao-vectors.json")
        Files.createDirectories(out.parent)
        mapper
            .writerWithDefaultPrettyPrinter()
            .writeValue(
                out.toFile(),
                mapOf(
                    "test_only" to true,
                    "note" to "Fake Transit: AES-GCM with kek_key_hex. Not a real key.",
                    "profile_id" to profile,
                    "kms_key_uri" to "openbao://transit_test/keys/test-key",
                    "kek_key_hex" to hex.formatHex(ByteArray(32) { (it + 1).toByte() }),
                    "dataset_id" to "openbao-fixture-v1",
                    "stream_id" to "users-v1",
                    "raw_id" to rawId,
                    "keyset_hex" to hex.formatHex(encryptor.encryptedKeyset),
                    "vectors" to vectors,
                ),
            )
        assertTrue(Files.size(out) > 0)
    }
}
