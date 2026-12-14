/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted

import com.google.crypto.tink.Aead
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.subtle.AesGcmJce
import io.airbyte.cdk.load.command.*
import io.airbyte.cdk.load.config.DataChannelMedium
import io.airbyte.cdk.load.data.ObjectType
import io.airbyte.integrations.destination.s3_encrypted.encryption.*
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.UUID
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class StreamingEncryptionTest {
    @TempDir lateinit var dir: Path
    private val profile = "test-s3-v1"
    private val dataset = "test-files"
    private val kek = AesGcmJce(ByteArray(32) { it.toByte() })

    @Test
    fun `writer only calls KEK encrypt and preserves bytes over many segments`() {
        var wraps = 0
        val encryptOnly =
            object : Aead {
                override fun encrypt(plain: ByteArray, aad: ByteArray): ByteArray {
                    wraps++
                    return kek.encrypt(plain, aad)
                }

                override fun decrypt(cipher: ByteArray, aad: ByteArray): ByteArray =
                    error("Writer cannot decrypt")
            }
        val session = StreamingSession(profile, encryptOnly)
        for (size in listOf(0, 1, 1024, 3 * 1024 * 1024 + 17)) {
            val input = ByteArray(size) { (it % 251).toByte() }
            val id = UUID.randomUUID().toString()
            val path = session.encrypt(ByteArrayInputStream(input), size.toLong(), dataset, id, dir)
            Files.newInputStream(path).use { source ->
                val (header, raw) = EncryptedFileCodec.read(source)
                val handle =
                    TinkProtoKeysetFormat.parseEncryptedKeyset(
                        Base64.getDecoder().decode(header.encryptedKeyset),
                        kek,
                        EncryptedFileCodec.keysetAad(profile),
                        RegistryConfiguration.get(),
                    )
                val primitive =
                    handle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
                assertArrayEquals(
                    input,
                    primitive
                        .newDecryptingStream(source, EncryptedFileCodec.fileAad(raw, dataset, id))
                        .readBytes(),
                )
            }
        }
        assertEquals(1, wraps)
    }

    @Test
    fun `wrong context tamper truncation and invalid header fail`() {
        val id = UUID.randomUUID().toString()
        val path =
            StreamingSession(profile, kek)
                .encrypt(ByteArrayInputStream(ByteArray(128)), 128, dataset, id, dir)
        val encoded = Files.readAllBytes(path)
        val variants =
            listOf(
                encoded.copyOf(encoded.size - 1),
                encoded.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() },
            )
        for (bytes in variants) assertThrows(Exception::class.java) {
            val source = ByteArrayInputStream(bytes)
            val (h, raw) = EncryptedFileCodec.read(source)
            val handle =
                TinkProtoKeysetFormat.parseEncryptedKeyset(
                    Base64.getDecoder().decode(h.encryptedKeyset),
                    kek,
                    EncryptedFileCodec.keysetAad(profile),
                    RegistryConfiguration.get(),
                )
            handle
                .getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
                .newDecryptingStream(source, EncryptedFileCodec.fileAad(raw, dataset, id))
                .readBytes()
        }
        assertThrows(Exception::class.java) {
            EncryptedFileCodec.read(
                ByteArrayInputStream(EncryptedFileCodec.MAGIC + byteArrayOf(0x7f, 0x7f, 0x7f, 0x7f))
            )
        }
        assertThrows(Exception::class.java) { EncryptedFileCodec.decode("{}".toByteArray()) }
    }

    @Test
    fun `size mismatch never publishes a ready file`() {
        assertThrows(Exception::class.java) {
            StreamingSession(profile, kek)
                .encrypt(
                    ByteArrayInputStream(byteArrayOf(1, 2)),
                    1,
                    dataset,
                    UUID.randomUUID().toString(),
                    dir,
                )
        }
        assertEquals(0L, Files.list(dir).use { it.count() })
    }

    @Test
    fun `reject unsupported pipeline and refresh before KMS`() {
        fun catalog(include: Boolean = true, mode: ImportType = Append, min: Long = 0) =
            DestinationCatalog(
                listOf(
                    DestinationStream(
                        null,
                        "files",
                        mode,
                        ObjectType(linkedMapOf()),
                        0,
                        min,
                        0,
                        isFileBased = true,
                        includeFiles = include,
                        namespaceMapper = NamespaceMapper(),
                    )
                )
            )
        validateEncryptedMode(catalog(), DataChannelMedium.STDIO, false)
        for (bad in
            listOf(catalog(false), catalog(min = 1), catalog(mode = Overwrite))) assertThrows(
            Exception::class.java
        ) {
            validateEncryptedMode(bad, DataChannelMedium.STDIO, false)
        }
        assertThrows(Exception::class.java) {
            validateEncryptedMode(catalog(), DataChannelMedium.SOCKET, false)
        }
        assertThrows(Exception::class.java) {
            validateEncryptedMode(catalog(), DataChannelMedium.STDIO, true)
        }
        assertThrows(Exception::class.java) {
            EncryptionSpecification(enabled = false, datasetId = dataset, profileId = profile)
                .validate()
        }
    }

    @Test
    fun `emit synthetic Kotlin fixtures for independent Python reader`() {
        val output = Path.of("build/cross-language")
        Files.createDirectories(output)
        val id = "12345678-1234-1234-1234-123456789abc"
        for (size in listOf(0, 1024, 3 * 1024 * 1024 + 17)) {
            val payload = ByteArray(size) { (it % 251).toByte() }
            val path =
                StreamingSession(profile, kek)
                    .encrypt(ByteArrayInputStream(payload), size.toLong(), dataset, id, dir)
            Files.copy(
                path,
                output.resolve("kotlin-$size.tink"),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        }
        Files.write(output.resolve("keyset-aad.bin"), EncryptedFileCodec.keysetAad(profile))
    }
}
