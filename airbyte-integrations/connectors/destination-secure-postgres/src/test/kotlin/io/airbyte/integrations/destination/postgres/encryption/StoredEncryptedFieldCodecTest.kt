/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import io.airbyte.integrations.destination.postgres.encryption.proto.StoredEncryptedField
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class StoredEncryptedFieldCodecTest {
    private val mapper = ObjectMapper().registerKotlinModule()
    private val fixtures =
        mapper.readTree(javaClass.getResourceAsStream("/encryption/envelope-v1.json"))
    private val registry = mapper.treeToValue(fixtures["registry"], ProfileRegistry::class.java)
    private val codec = StoredEncryptedFieldCodec(registry)
    private val header = EncryptionEnvelopeHeader("gcp-pii-profile-v1", "users-v1", "email-v1")
    private val context =
        EncryptionContext(
            "reports-poc-v1",
            "users-v1",
            "email-v1",
            "00000000-0000-4000-8000-000000000001",
        )
    private val ciphertext = byteArrayOf(0, 1, 2, 127, 0x80.toByte(), 0xfe.toByte(), 0xff.toByte())

    @Test
    fun `Python and Kotlin framing AAD and JSON node bytes match`() {
        val outputs =
            fixtures["vectors"].map { vector ->
                val h = header(vector["header"])
                val c = context(vector["context"])
                val encrypted = hex(vector["ciphertext_hex"].asText())
                val envelope = codec.encode(h, encrypted, c)
                val aad = codec.associatedData(h, c)
                assertArrayEquals(
                    hex(vector["envelope_hex"].asText()),
                    envelope,
                    vector["name"].asText(),
                )
                assertArrayEquals(hex(vector["aad_hex"].asText()), aad)
                assertEquals(vector["json_node"].asText(), codec.encodeJsonNode(h, encrypted, c))
                val decoded = codec.decode(envelope, c)
                assertEquals(h, decoded.header)
                assertArrayEquals(encrypted, decoded.tinkCiphertext.toByteArray())
                assertEquals(decoded, codec.decodeJsonNode(vector["json_node"].asText(), c))
                mapOf(
                    "name" to vector["name"].asText(),
                    "envelope_hex" to hex(envelope),
                    "aad_hex" to hex(aad),
                )
            }
        Files.createDirectories(Path.of("build/codec"))
        mapper
            .writerWithDefaultPrettyPrinter()
            .writeValue(Path.of("build/codec/kotlin-envelope-vectors.json").toFile(), outputs)
    }

    @Test
    fun `real local AEAD rejects header ciphertext and trusted context substitution`() {
        // Only an AEAD test harness. This is NOT Tink's envelope format or production crypto.
        val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val nonce = ByteArray(12) { it.toByte() }
        fun crypt(
            mode: Int,
            bytes: ByteArray,
            aad: ByteArray,
            iv: ByteArray = nonce,
        ): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(mode, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            return cipher.doFinal(bytes)
        }
        val payload = TypedFieldCodec().encode("synthetic-private-value", LogicalType.STRING)
        val encrypted = crypt(Cipher.ENCRYPT_MODE, payload, codec.associatedData(header, context))
        val stored = codec.encode(header, encrypted, context)
        val parsed = codec.decode(stored, context)
        assertArrayEquals(
            payload,
            crypt(
                Cipher.DECRYPT_MODE,
                parsed.tinkCiphertext.toByteArray(),
                codec.associatedData(parsed.header, context),
            ),
        )
        val replacements =
            listOf(
                header to context.copy(datasetId = "another-dataset"),
                header to context.copy(rawId = "00000000-0000-4000-8000-000000000002"),
                header to context.copy(concretePath = "/contacts/0/email"),
                header.copy(fieldId = "phone-v1") to context.copy(fieldId = "phone-v1"),
                header.copy(streamId = "contacts-v1") to context.copy(streamId = "contacts-v1"),
                header.copy(profileId = "gcp-pii-profile-v2") to context,
            )
        replacements.forEach { (h, c) ->
            assertThrows<AEADBadTagException> {
                crypt(Cipher.DECRYPT_MODE, encrypted, codec.associatedData(h, c))
            }
        }
        val arrayAad =
            codec.associatedData(header, context.copy(concretePath = "/contacts/0/email"))
        val arrayNonce = nonce.copyOf().also { it[11] = 12 }
        val arrayEncrypted = crypt(Cipher.ENCRYPT_MODE, payload, arrayAad, arrayNonce)
        assertThrows<AEADBadTagException> {
            crypt(
                Cipher.DECRYPT_MODE,
                arrayEncrypted,
                codec.associatedData(header, context.copy(concretePath = "/contacts/1/email")),
                arrayNonce,
            )
        }
        val tampered =
            encrypted.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertThrows<AEADBadTagException> {
            crypt(Cipher.DECRYPT_MODE, tampered, codec.associatedData(header, context))
        }
        assertThrows<EnvelopeException> { codec.decode(stored, context.copy(fieldId = "phone-v1")) }
        assertThrows<EnvelopeException> {
            codec.decode(stored, context.copy(streamId = "contacts-v1"))
        }
    }

    @Test
    fun `reject malformed oversized duplicate unknown and incompatible envelopes safely`() {
        val valid = codec.encode(header, ciphertext, context)
        val message = StoredEncryptedField.parseFrom(valid.copyOfRange(12, valid.size))
        val invalid =
            mutableListOf(
                byteArrayOf(),
                valid.copyOf(12),
                valid.copyOf(valid.size - 1),
                valid + byteArrayOf(0),
                valid.copyOf().also { it[0] = 0 },
                valid.copyOf().also { ByteBuffer.wrap(it).putInt(8, -1) },
                ByteArray(StoredEncryptedFieldCodec.MAX_ENVELOPE_BYTES + 1),
            )
        invalid += frame(message.toByteArray() + byteArrayOf(0x40, 1)) // unknown field 8
        invalid += frame(message.toByteArray() + byteArrayOf(8, 1)) // duplicate version
        invalid +=
            frame(byteArrayOf(8, 0x81.toByte(), 0) + message.toByteArray().drop(2).toByteArray())
        listOf(
                message.toBuilder().setEnvelopeVersion(0),
                message.toBuilder().setEnvelopeVersion(3),
                message.toBuilder().setPayloadVersion(0),
                message.toBuilder().setPayloadVersion(2),
                message.toBuilder().setAadVersion(0),
                message.toBuilder().setAadVersion(3),
                message.toBuilder().clearProfileId(),
                message.toBuilder().setProfileId("unlisted-profile"),
                message.toBuilder().clearStreamId(),
                message.toBuilder().clearFieldId(),
                message.toBuilder().clearTinkCiphertext(),
                message.toBuilder().setProfileId("PRIVATE-CANARY"),
            )
            .forEach {
                invalid += frame(it.build().toByteArray())
            }
        invalid.forEach {
            val error = assertThrows<EnvelopeException> { codec.decode(it, context) }
            assertEquals("Invalid or unsupported encrypted envelope or context", error.message)
            assertNull(error.cause)
        }
        assertThrows<EnvelopeException> { codec.encode(header, byteArrayOf(), context) }
        assertThrows<EnvelopeException> {
            codec.encode(
                header,
                ByteArray(StoredEncryptedFieldCodec.MAX_CIPHERTEXT_BYTES + 1),
                context,
            )
        }
        assertThrows<EnvelopeException> { StoredEncryptedFieldCodec(ProfileRegistry()) }
    }

    @Test
    fun `context requires canonical raw UUID explicit pointer and snapshotted allowlist`() {
        listOf(
                context.copy(datasetId = ""),
                context.copy(rawId = "PRIVATE-CANARY"),
                context.copy(rawId = "AAAAAAAA-0000-4000-8000-000000000001"),
                context.copy(concretePath = ""),
                context.copy(concretePath = "/a~2"),
                context.copy(concretePath = "/a/*"),
                context.copy(concretePath = "/\uD800"),
                context.copy(concretePath = "/" + "é".repeat(1024)),
                context.copy(concretePath = "/a".repeat(33)),
            )
            .forEach {
                assertThrows<EnvelopeException> { codec.associatedData(header, it) }
            }
        assertFalse(
            codec
                .associatedData(header, context)
                .contentEquals(codec.associatedData(header, context.copy(concretePath = "/"))),
        )
        val mutable = registry.profiles.toMutableMap()
        val snapshotted = StoredEncryptedFieldCodec(ProfileRegistry(profiles = mutable))
        mutable.clear()
        assertArrayEquals(
            codec.associatedData(header, context),
            snapshotted.associatedData(header, context),
        )
    }

    @Test
    fun `JSON node framing requires exact prefix canonical base64 and size bound`() {
        val node = codec.encodeJsonNode(header, ciphertext, context)
        listOf(
                node.replace("enc:v2:", "enc:v1:"),
                node + "=",
                node + "\n",
                "enc:v2:!",
                "enc:v2:",
                node.dropLast(1),
                "enc:v2:" +
                    "A".repeat(((StoredEncryptedFieldCodec.MAX_ENVELOPE_BYTES + 2) / 3) * 4 + 1),
            )
            .forEach {
                assertThrows<EnvelopeException> { codec.decodeJsonNode(it, context) }
            }
    }

    private fun header(node: JsonNode) =
        EncryptionEnvelopeHeader(
            node["profile_id"].asText(),
            node["stream_id"].asText(),
            node["field_id"].asText(),
            node["envelope_version"].asInt(),
            node["payload_version"].asInt(),
            node["aad_version"].asInt(),
        )

    private fun context(node: JsonNode) =
        EncryptionContext(
            node["dataset_id"].asText(),
            node["stream_id"].asText(),
            node["field_id"].asText(),
            node["raw_id"].asText(),
            node["concrete_path"].takeUnless { it.isNull }?.asText(),
        )

    private fun hex(text: String) = java.util.HexFormat.of().parseHex(text)

    private fun hex(bytes: ByteArray) = java.util.HexFormat.of().formatHex(bytes)

    private fun frame(body: ByteArray): ByteArray =
        ByteBuffer.allocate(12 + body.size)
            .put("ABSEPG\r\n".toByteArray())
            .putInt(body.size)
            .put(body)
            .array()
}
