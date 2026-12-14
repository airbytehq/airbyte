/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted.encryption

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import java.io.DataOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64

class StreamingSession(private val profileId: String, remoteKek: Aead) {
    private val primitive: StreamingAead
    private val encryptedKeyset: ByteArray

    init {
        requireSafe(ID.matches(profileId), "Invalid encryption profile")
        StreamingAeadConfig.register()
        val handle = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES128_GCM_HKDF_1MB)
        encryptedKeyset =
            TinkProtoKeysetFormat.serializeEncryptedKeyset(
                handle,
                remoteKek,
                EncryptedFileCodec.keysetAad(profileId),
                RegistryConfiguration.get(),
            )
        requireSafe(
            encryptedKeyset.size in 1..EncryptedFileCodec.MAX_KEYSET,
            "Encrypted keyset exceeds limit",
        )
        primitive = handle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
    }

    fun encrypt(
        input: InputStream,
        originalSize: Long,
        dataset: String,
        fileId: String,
        directory: Path,
    ): Path {
        val header =
            FileHeader(
                1,
                1,
                profileId,
                EncryptedFileCodec.ALGORITHM,
                "tink-encrypted-keyset-proto-v1",
                Base64.getEncoder().encodeToString(encryptedKeyset),
                EncryptedFileCodec.hex(EncryptedFileCodec.sha256(encryptedKeyset)),
                dataset,
                fileId,
                originalSize,
            )
        val encoded = EncryptedFileCodec.encode(header)
        val partial =
            Files.createTempFile(
                directory,
                "encrypted-",
                ".partial",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")),
            )
        try {
            Files.newOutputStream(partial).use { output ->
                DataOutputStream(output).apply {
                    write(EncryptedFileCodec.MAGIC)
                    writeInt(encoded.size)
                    write(encoded)
                    flush()
                }
                primitive
                    .newEncryptingStream(
                        output,
                        EncryptedFileCodec.fileAad(encoded, dataset, fileId),
                    )
                    .use { encrypted ->
                        val buffer = ByteArray(64 * 1024)
                        var count = 0L
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedException()
                            val read = input.read(buffer)
                            if (read < 0) break
                            count = Math.addExact(count, read.toLong())
                            requireSafe(count <= originalSize, "Staging file size changed")
                            encrypted.write(buffer, 0, read)
                        }
                        requireSafe(count == originalSize, "Staging file size changed")
                    }
            }
            val ready =
                partial.resolveSibling(
                    partial.fileName.toString().removeSuffix(".partial") + ".ready"
                )
            return Files.move(partial, ready, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            Files.deleteIfExists(partial)
            throw FileEncryptionException()
        }
    }
}
