/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.google.api.gax.rpc.ApiException
import com.google.api.gax.rpc.StatusCode
import com.google.crypto.tink.Aead
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.subtle.AesGcmJce
import io.mockk.every
import io.mockk.mockk
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path
import java.security.GeneralSecurityException
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Real Tink wire format, PUBLIC local test KEK; no assertion of GCP interoperability/IAM. */
class TinkFieldEncryptorTest {
    // Only trusted synthetic fixtures reach this test helper; production Python reader is bounded.
    private fun gunzip(bytes: ByteArray): ByteArray =
        java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(bytes)).use {
            val result = it.readNBytes(16 * 1024 * 1024 + 1)
            check(result.size <= 16 * 1024 * 1024)
            result
        }

    private val mapper = ObjectMapper().registerKotlinModule()
    private val fixture =
        mapper.readTree(javaClass.getResourceAsStream("/encryption/tink-local-v1.json"))
    private val registry = mapper.treeToValue(fixture["registry"], ProfileRegistry::class.java)
    private val codec = StoredEncryptedFieldCodec(registry)
    private val header = EncryptionEnvelopeHeader("gcp-pii-profile-v1", "users-v1", "email-v1")
    private val context =
        EncryptionContext(
            "reports-poc-v1",
            "users-v1",
            "email-v1",
            "00000000-0000-4000-8000-000000000001",
        )

    private class TestKek(val decryptAllowed: Boolean = true) : Aead {
        val local = AesGcmJce(ByteArray(32) { it.toByte() })
        var wraps = 0
        var unwraps = 0

        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
            wraps++
            return local.encrypt(plaintext, associatedData)
        }

        override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray {
            unwraps++
            if (!decryptAllowed) throw GeneralSecurityException("test-only permission denied")
            return local.decrypt(ciphertext, associatedData)
        }
    }

    @Test
    fun `decrypt actual Python Tink ciphertext and emit independently encrypted Kotlin values`() {
        AeadConfig.register()

        val writerKek = TestKek(decryptAllowed = false)
        val writer = TinkFieldEncryptor(header.profileId, registry, writerKek)
        val expected =
            mapper
                .readTree(javaClass.getResourceAsStream("/encryption/golden-v1.json"))
                .associateBy { it["name"].asText() }
        val outputs =
            fixture["vectors"].map { vector ->
                val name = vector["name"].asText()
                val source = expected.getValue(name)
                val c = vector["context"]
                val context =
                    EncryptionContext(
                        c["dataset_id"].asText(),
                        c["stream_id"].asText(),
                        c["field_id"].asText(),
                        c["raw_id"].asText(),
                    )
                val envelope = Base64.getDecoder().decode(vector["envelope_base64"].asText())
                val reader =
                    TinkProtoKeysetFormat.parseEncryptedKeyset(
                            Base64.getDecoder().decode(vector["encrypted_keyset_base64"].asText()),
                            TestKek(),
                            TinkFieldEncryptor.keysetAssociatedData(header.profileId),
                            RegistryConfiguration.get(),
                        )
                        .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
                val parsed = codec.decode(envelope, context)
                val payload =
                    gunzip(
                        reader.decrypt(
                            parsed.tinkCiphertext.toByteArray(),
                            codec.associatedData(parsed.header, context),
                        ),
                    )
                assertArrayEquals(
                    Base64.getDecoder().decode(source["protobuf_base64"].asText()),
                    payload,
                    name,
                )
                val type = LogicalType.entries.single { it.wireName == source["type"].asText() }
                val value: Any? =
                    if (source["value"].isNull) null
                    else
                        when (type) {
                            LogicalType.INTEGER -> BigInteger(source["value"].asText())
                            LogicalType.DECIMAL -> BigDecimal(source["value"].asText())
                            LogicalType.BOOLEAN -> source["value"].booleanValue()
                            LogicalType.BINARY ->
                                Base64.getDecoder().decode(source["value"].asText())
                            else -> source["value"].asText()
                        }
                val kotlin = writer.encrypt(value, type, context)
                val repeated = writer.encrypt(value, type, context)
                assertFalse(kotlin.contentEquals(repeated), "Fresh nonce for every encryption")
                mapOf(
                    "name" to name,
                    "type" to type.wireName,
                    "context" to vector["context"],
                    "encrypted_keyset_base64" to
                        Base64.getEncoder().encodeToString(writer.encryptedKeyset),
                    "envelope_base64" to Base64.getEncoder().encodeToString(kotlin),
                )
            }
        assertEquals(1, writerKek.wraps)
        assertEquals(0, writerKek.unwraps)
        Files.createDirectories(Path.of("build/codec"))
        mapper
            .writerWithDefaultPrettyPrinter()
            .writeValue(Path.of("build/codec/kotlin-tink-vectors.json").toFile(), outputs)
    }

    @Test
    fun `writer validates before wrapping and never falls back to plaintext`() {
        val kek = TestKek(false)
        val writer = TinkFieldEncryptor(header.profileId, registry, kek)
        assertThrows<PayloadCodecException> { writer.encrypt("35", LogicalType.INTEGER, context) }
        assertThrows<EnvelopeException> {
            writer.encrypt("canary", LogicalType.STRING, context.copy(rawId = "bad"))
        }
        assertEquals(0, kek.wraps)
        val api = mockk<ApiException>()
        every { api.statusCode.code } returns StatusCode.Code.PERMISSION_DENIED
        val denied =
            object : Aead {
                override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
                    throw GeneralSecurityException("PRIVATE-CANARY", api)

                override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray =
                    error("unexpected decrypt")
            }
        val error =
            assertThrows<FieldEncryptionException> {
                TinkFieldEncryptor(header.profileId, registry, denied)
                    .encrypt("PRIVATE-CANARY", LogicalType.STRING, context)
            }
        assertEquals("PERMISSION_DENIED", error.code)
        assertFalse(error.message!!.contains("PRIVATE-CANARY"))
        assertNull(error.cause)
    }

    @Test
    fun `concurrent fields share one encrypt-only wrap and new writers create independent keysets`() {
        val kek = TestKek(false)
        val first = TinkFieldEncryptor(header.profileId, registry, kek)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val values =
            try {
                (1..100)
                    .map { n ->
                        pool.submit<ByteArray> {
                            first.encrypt("value-$n", LogicalType.STRING, context)
                        }
                    }
                    .map { it.get(10, TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
            }
        assertEquals(1, kek.wraps)
        assertEquals(0, kek.unwraps)
        assertEquals(100, values.map { Base64.getEncoder().encodeToString(it) }.toSet().size)
        val storedKeyset = first.encryptedKeyset
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(storedKeyset)
        values.forEach { value ->
            assertArrayEquals(
                digest,
                codec.decode(value, context).header.keysetSha256.toByteArray(),
            )
        }
        val second = TinkFieldEncryptor(header.profileId, registry, kek)
        assertFalse(storedKeyset.contentEquals(second.encryptedKeyset))
        assertEquals(2, kek.wraps)
        val unwrapped =
            TinkProtoKeysetFormat.parseEncryptedKeyset(
                    storedKeyset,
                    TestKek(),
                    TinkFieldEncryptor.keysetAssociatedData(header.profileId),
                    RegistryConfiguration.get(),
                )
                .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        val parsed = codec.decode(values.first(), context)
        assertArrayEquals(
            TypedFieldCodec().encode("value-1", LogicalType.STRING),
            gunzip(
                unwrapped.decrypt(
                    parsed.tinkCiphertext.toByteArray(),
                    codec.associatedData(parsed.header, context),
                ),
            ),
        )
    }

    @Test
    fun `GCP retry policy has per RPC and total bounds and excludes permission errors`() {
        val settings = GcpKmsKek.settings()
        val retry = settings.encryptSettings().retrySettings
        assertEquals(3, retry.maxAttempts)
        assertEquals(Duration.ofSeconds(10), retry.totalTimeoutDuration)
        assertEquals(Duration.ofSeconds(3), retry.maxRpcTimeoutDuration)
        assertEquals(
            setOf(
                StatusCode.Code.UNAVAILABLE,
                StatusCode.Code.RESOURCE_EXHAUSTED,
                StatusCode.Code.DEADLINE_EXCEEDED,
            ),
            settings.encryptSettings().retryableCodes,
        )
        assertFalse(
            settings.encryptSettings().retryableCodes.contains(StatusCode.Code.PERMISSION_DENIED),
        )
    }

    @Test
    fun `async encrypt cancellation interrupts blocking wrap`() = runBlocking {
        val entered = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val blocking =
            object : Aead {
                override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                    entered.countDown()
                    try {
                        Thread.sleep(30000)
                    } finally {
                        interrupted.countDown()
                    }
                    error("expected cancellation")
                }

                override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray =
                    error("unexpected decrypt")
            }
        val writer = TinkFieldEncryptor(header.profileId, registry, blocking)
        val job =
            launch(Dispatchers.Default) {
                writer.encryptAsync("synthetic", LogicalType.STRING, context)
            }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            withTimeout(3000) { job.cancelAndJoin() }
            assertTrue(interrupted.await(1, TimeUnit.SECONDS))
        } finally {
            job.cancelAndJoin()
        }
    }
}
