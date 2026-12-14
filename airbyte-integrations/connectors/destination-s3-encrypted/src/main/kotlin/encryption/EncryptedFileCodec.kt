/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted.encryption

import com.fasterxml.jackson.annotation.JsonProperty
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64

data class FileHeader(
    @get:JsonProperty("format_version") val formatVersion: Int,
    @get:JsonProperty("aad_version") val aadVersion: Int,
    @get:JsonProperty("profile_id") val profileId: String,
    @get:JsonProperty("streaming_algorithm") val algorithm: String,
    @get:JsonProperty("keyset_format") val keysetFormat: String,
    @get:JsonProperty("encrypted_keyset") val encryptedKeyset: String,
    @get:JsonProperty("keyset_sha256") val keysetSha256: String,
    @get:JsonProperty("dataset_id") val datasetId: String,
    @get:JsonProperty("file_id") val fileId: String,
    @get:JsonProperty("original_size") val originalSize: Long,
)

/** Framing only: cryptography is exclusively supplied by Tink/KMS. */
object EncryptedFileCodec {
    val MAGIC: ByteArray
        get() = byteArrayOf(0x41, 0x42, 0x53, 0x33, 0x46, 0x49, 0x0d, 0x0a)

    const val ALGORITHM = "AES128_GCM_HKDF_1MB"
    const val MAX_HEADER = 96 * 1024
    const val MAX_KEYSET = 64 * 1024
    private val names =
        setOf(
            "format_version",
            "aad_version",
            "profile_id",
            "streaming_algorithm",
            "keyset_format",
            "encrypted_keyset",
            "keyset_sha256",
            "dataset_id",
            "file_id",
            "original_size",
        )
    private val mapper = strictMapper()

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    fun hex(bytes: ByteArray): String = java.util.HexFormat.of().formatHex(bytes)

    fun keysetAad(profile: String): ByteArray = framed {
        text("io.airbyte.destination-s3-encrypted/keyset")
        writeInt(1)
        text(profile)
    }

    fun fileAad(header: ByteArray, dataset: String, file: String): ByteArray = framed {
        text("io.airbyte.destination-s3-encrypted/file")
        writeInt(1)
        bytes(MAGIC)
        bytes(sha256(header))
        text(dataset)
        text(file)
    }

    private fun framed(block: DataOutputStream.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { it.block() }
        return out.toByteArray()
    }

    private fun DataOutputStream.bytes(value: ByteArray) {
        writeInt(value.size)
        write(value)
    }

    private fun DataOutputStream.text(value: String) = bytes(value.toByteArray(Charsets.UTF_8))

    fun encode(h: FileHeader): ByteArray {
        validate(h)
        return mapper.writeValueAsBytes(h).also {
            requireSafe(it.size in 1..MAX_HEADER, "Header exceeds limit")
        }
    }

    fun decode(bytes: ByteArray): FileHeader {
        requireSafe(bytes.size in 1..MAX_HEADER, "Invalid encrypted file header length")
        val tree = mapper.readTree(bytes)
        requireSafe(
            tree.isObject && tree.fieldNames().asSequence().toSet() == names,
            "Invalid encrypted file header fields",
        )
        requireSafe(
            listOf("format_version", "aad_version", "original_size").all {
                tree[it].isIntegralNumber && tree[it].canConvertToLong()
            },
            "Invalid header number",
        )
        requireSafe(
            (names - setOf("format_version", "aad_version", "original_size")).all {
                tree[it].isTextual
            },
            "Invalid header text",
        )
        return mapper.treeToValue(tree, FileHeader::class.java).also { validate(it) }
    }

    fun validate(h: FileHeader) {
        requireSafe(
            h.formatVersion == 1 &&
                h.aadVersion == 1 &&
                h.algorithm == ALGORITHM &&
                h.keysetFormat == "tink-encrypted-keyset-proto-v1",
            "Unsupported encrypted file format",
        )
        requireSafe(
            ID.matches(h.datasetId) &&
                ID.matches(h.profileId) &&
                UUID_PATTERN.matches(h.fileId) &&
                h.originalSize >= 0,
            "Invalid encrypted file context",
        )
        requireSafe(
            h.encryptedKeyset.length <= ((MAX_KEYSET + 2) / 3) * 4,
            "Encrypted keyset too large",
        )
        val keyset = Base64.getDecoder().decode(h.encryptedKeyset)
        requireSafe(
            keyset.size in 1..MAX_KEYSET &&
                Base64.getEncoder().encodeToString(keyset) == h.encryptedKeyset,
            "Invalid encrypted keyset",
        )
        requireSafe(h.keysetSha256 == hex(sha256(keyset)), "Encrypted keyset digest mismatch")
    }

    fun read(input: InputStream): Pair<FileHeader, ByteArray> {
        val data = DataInputStream(input)
        requireSafe(data.readNBytes(8).contentEquals(MAGIC), "Invalid encrypted file magic")
        val size = data.readInt()
        requireSafe(size in 1..MAX_HEADER, "Invalid encrypted file header length")
        val bytes = data.readNBytes(size)
        requireSafe(bytes.size == size, "Truncated encrypted file header")
        return decode(bytes) to bytes
    }
}
