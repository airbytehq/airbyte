/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import com.google.protobuf.ByteString
import io.airbyte.integrations.destination.postgres.encryption.proto.StoredEncryptedField
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Base64

class EnvelopeException :
    IllegalArgumentException("Invalid or unsupported encrypted envelope or context")

data class EncryptionEnvelopeHeader(
    val profileId: String,
    val streamId: String,
    val fieldId: String,
    val envelopeVersion: Int = 2,
    val payloadVersion: Int = 1,
    val aadVersion: Int = 2,
    val keysetSha256: ByteString = ByteString.copyFrom(ByteArray(32)),
)

/** Values supplied by the query/plan, never reconstructed solely from an untrusted cell. */
data class EncryptionContext(
    val datasetId: String,
    val streamId: String,
    val fieldId: String,
    val rawId: String,
    val concretePath: String? = null,
)

/** Parsing is not authentication. Only successful AEAD decryption authenticates this result. */
data class ParsedEncryptedField(
    val header: EncryptionEnvelopeHeader,
    val tinkCiphertext: ByteString,
)

/** P3 framing/AAD only. No KMS calls, plaintext decoding, or writer activation. */
class StoredEncryptedFieldCodec(registry: ProfileRegistry) {
    private val profiles = checked {
        registry.validate()
        registry.profiles.toMap()
    }

    fun associatedData(header: EncryptionEnvelopeHeader, context: EncryptionContext): ByteArray =
        checked {
            validate(header, context)
            val output = ByteArrayOutputStream()
            DataOutputStream(output).use { data ->
                fun bytes(value: ByteArray) {
                    data.writeInt(value.size)
                    data.write(value)
                }
                fun text(value: String) = bytes(utf8(value))
                text("io.airbyte.destination-secure-postgres/field")
                data.writeInt(header.aadVersion)
                bytes(MAGIC)
                data.writeInt(header.envelopeVersion)
                text(header.profileId)
                data.writeInt(header.payloadVersion)
                bytes(header.keysetSha256.toByteArray())
                text(context.datasetId)
                text(header.streamId)
                text(header.fieldId)
                text("airbyte_raw_id")
                text(context.rawId)
                data.writeInt(if (context.concretePath == null) 0 else 1)
                context.concretePath?.let { text(it) }
            }
            output.toByteArray()
        }

    fun encode(
        header: EncryptionEnvelopeHeader,
        ciphertext: ByteArray,
        context: EncryptionContext,
    ): ByteArray = checked {
        validate(header, context)
        requireValid(ciphertext.isNotEmpty() && ciphertext.size <= MAX_CIPHERTEXT_BYTES)
        val body =
            StoredEncryptedField.newBuilder()
                .setEnvelopeVersion(header.envelopeVersion)
                .setProfileId(header.profileId)
                .setPayloadVersion(header.payloadVersion)
                .setAadVersion(header.aadVersion)
                .setStreamId(header.streamId)
                .setFieldId(header.fieldId)
                .setTinkCiphertext(ByteString.copyFrom(ciphertext))
                .setKeysetSha256(header.keysetSha256)
                .build()
                .toByteArray()
        requireValid(body.size + FRAME_BYTES <= MAX_ENVELOPE_BYTES)
        ByteBuffer.allocate(FRAME_BYTES + body.size).put(MAGIC).putInt(body.size).put(body).array()
    }

    fun decode(envelope: ByteArray, context: EncryptionContext): ParsedEncryptedField = checked {
        requireValid(envelope.size in (FRAME_BYTES + 1)..MAX_ENVELOPE_BYTES)
        val buffer = ByteBuffer.wrap(envelope)
        val magic = ByteArray(MAGIC.size)
        buffer.get(magic)
        requireValid(magic.contentEquals(MAGIC))
        val bodyLength = buffer.int.toLong() and 0xffffffffL
        requireValid(bodyLength == buffer.remaining().toLong())
        val body = ByteArray(buffer.remaining())
        buffer.get(body)
        val message = StoredEncryptedField.parseFrom(body)
        requireValid(message.unknownFields.asMap().isEmpty())
        // v1 writers emit the generated scalar-field encoding. Reject duplicates, alternate
        // varints and reordered fields; AAD still uses its own encoding, never these bytes.
        requireValid(body.contentEquals(message.toByteArray()))
        val header =
            EncryptionEnvelopeHeader(
                message.profileId,
                message.streamId,
                message.fieldId,
                message.envelopeVersion,
                message.payloadVersion,
                message.aadVersion,
                message.keysetSha256,
            )
        validate(header, context)
        requireValid(
            !message.tinkCiphertext.isEmpty &&
                message.tinkCiphertext.size() <= MAX_CIPHERTEXT_BYTES,
        )
        ParsedEncryptedField(header, message.tinkCiphertext)
    }

    fun encodeJsonNode(
        header: EncryptionEnvelopeHeader,
        ciphertext: ByteArray,
        context: EncryptionContext,
    ): String =
        JSON_PREFIX + Base64.getEncoder().encodeToString(encode(header, ciphertext, context))

    fun decodeJsonNode(value: String, context: EncryptionContext): ParsedEncryptedField = checked {
        requireValid(
            value.startsWith(JSON_PREFIX) && value.length <= JSON_PREFIX.length + MAX_BASE64_CHARS,
        )
        val encoded = value.substring(JSON_PREFIX.length)
        val bytes = Base64.getDecoder().decode(encoded)
        requireValid(Base64.getEncoder().encodeToString(bytes) == encoded)
        decode(bytes, context)
    }

    private fun validate(header: EncryptionEnvelopeHeader, context: EncryptionContext) {
        requireValid(
            header.envelopeVersion == 2 &&
                header.payloadVersion == 1 &&
                header.aadVersion == 2 &&
                header.keysetSha256.size() == 32,
        )
        requireValid(
            ID.matches(header.profileId) &&
                ID.matches(header.streamId) &&
                ID.matches(header.fieldId),
        )
        requireValid(profiles[header.profileId]?.payloadVersion == header.payloadVersion)
        requireValid(ID.matches(context.datasetId))
        requireValid(context.streamId == header.streamId && context.fieldId == header.fieldId)
        requireValid(RAW_ID.matches(context.rawId))
        context.concretePath?.let {
            requireValid(utf8(it).size <= 2048)
            requireValid(JsonFieldPath.parse(it).segments.none { segment -> segment == "*" })
        }
    }

    companion object {
        const val MAX_CIPHERTEXT_BYTES = 17 * 1024 * 1024
        const val MAX_ENVELOPE_BYTES = MAX_CIPHERTEXT_BYTES + 1024
        const val JSON_PREFIX = "enc:v2:"
        private const val FRAME_BYTES = 12
        private const val MAX_BASE64_CHARS = ((MAX_ENVELOPE_BYTES + 2) / 3) * 4
        private val MAGIC = byteArrayOf(0x41, 0x42, 0x53, 0x45, 0x50, 0x47, 0x0d, 0x0a)
        private val ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
        private val RAW_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        private fun utf8(value: String): ByteArray {
            val buffer =
                StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(java.nio.CharBuffer.wrap(value))
            return ByteArray(buffer.remaining()).also { buffer.get(it) }
        }

        private fun requireValid(condition: Boolean) {
            if (!condition) throw EnvelopeException()
        }

        private inline fun <T> checked(block: () -> T): T =
            try {
                block()
            } catch (_: RuntimeException) {
                throw EnvelopeException()
            } catch (_: IOException) {
                throw EnvelopeException()
            }
    }
}
