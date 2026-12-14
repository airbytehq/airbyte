/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted

import io.airbyte.cdk.load.file.object_storage.RemoteObject
import io.airbyte.cdk.load.message.DestinationRecordRaw
import io.airbyte.cdk.load.pipline.object_storage.ObjectKey
import io.airbyte.cdk.load.pipline.object_storage.file.FileTransferProcessor
import io.airbyte.cdk.load.pipline.object_storage.file.PreparedFileTransfer
import io.airbyte.integrations.destination.s3_encrypted.encryption.*
import jakarta.annotation.PreDestroy
import jakarta.inject.Singleton
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** Owns only ciphertext temp files it created. Never identifies encryption by extension. */
@Singleton
class EncryptedFileTransferProcessor(
    private val config: S3V2Configuration<*>,
    private val runtime: StreamingEncryptionRuntime,
) : FileTransferProcessor {
    private data class Pending(
        val prepared: PreparedFileTransfer,
        val source: Path,
        val row: String?,
        val token: String,
        var readingDone: Boolean = false,
        var complete: Boolean = false,
    )

    private val pending = ConcurrentHashMap<String, Pending>()
    private var directory: Path? = null

    @Synchronized
    private fun workDirectory(root: Path): Path {
        if (directory == null)
            directory =
                Files.createTempDirectory(
                    root,
                    ".s3-encrypted-",
                    PosixFilePermissions.asFileAttribute(
                        PosixFilePermissions.fromString("rwx------")
                    ),
                )
        return directory!!
    }

    override suspend fun prepare(
        stagingPath: String,
        size: Long,
        objectKey: String,
        record: DestinationRecordRaw,
    ): PreparedFileTransfer =
        runInterruptible(Dispatchers.IO) {
            val rootEnv = System.getenv("AIRBYTE_S3_ENCRYPTION_STAGING_ROOT")
            requireSafe(!rootEnv.isNullOrBlank(), "Missing AIRBYTE_S3_ENCRYPTION_STAGING_ROOT")
            val root = Path.of(rootEnv!!).toRealPath()
            requireSafe(root.parent != null, "Staging root must be a dedicated directory")
            val source = Path.of(stagingPath)
            requireSafe(
                Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) &&
                    source.toRealPath().startsWith(root),
                "Staging file outside allowed root",
            )
            requireSafe(size >= 0 && Files.size(source) == size, "Invalid staging file size")
            requireSafe(
                !Path.of(objectKey).isAbsolute && Path.of(objectKey).none { it.toString() == ".." },
                "Invalid file object key",
            )
            val node = record.asJsonRecord()
            val row =
                if (config.uploadResultReporting.enabled) node["attachment_row_id"]?.asText()
                else null
            val token =
                if (config.uploadResultReporting.enabled) node["processing_token"]?.asText()
                else UUID.randomUUID().toString()
            validateAttachmentIdentity(row, token)
            val fileId = row ?: token!!
            val sourceHash =
                if (config.uploadResultReporting.enabled)
                    verifySourceChecksum(source, size, node)
                else null
            val work = workDirectory(root)
            val needed =
                try {
                    Math.addExact(size, Math.addExact(size / 100, 2L * 1024 * 1024))
                } catch (_: ArithmeticException) {
                    Long.MAX_VALUE
                }
            requireSafe(
                Files.getFileStore(work).usableSpace >= needed,
                "Insufficient staging space",
            )
            val path =
                Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS).use {
                    runtime
                        .session(config.encryption)
                        .encrypt(it, size, config.encryption.datasetId, fileId, work)
                }
            // Keep legacy routing until conditional upload and verified reuse are available.
            val key = objectKey + "." + token + ".tink"
            val header = Files.newInputStream(path).use { EncryptedFileCodec.read(it).first }
            val prepared =
                PreparedFileTransfer(
                    path.toString(),
                    key,
                    Files.size(path),
                    mapOf(
                        "airbyte-encryption-format" to "tink-streaming-file-v1",
                        "airbyte-profile-id" to header.profileId,
                        "airbyte-dataset-id" to header.datasetId,
                        "airbyte-file-id" to header.fileId,
                        "airbyte-keyset-sha256" to header.keysetSha256,
                        "airbyte-original-size" to size.toString(),
                    ) + if (row != null) mapOf(
                        "airbyte-attachment-id" to row,
                        "airbyte-source-sha256" to sourceHash!!,
                    ) else emptyMap(),
                )
            if (pending.putIfAbsent(key, Pending(prepared, source, row, token!!)) != null) {
                Files.deleteIfExists(path)
                throw FileEncryptionException()
            }
            prepared
        }

    private fun validateAttachmentIdentity(row: String?, token: String?) {
        requireSafe(token != null && UUID_PATTERN.matches(token), "Missing processing token")
        if (config.uploadResultReporting.enabled)
            requireSafe(row != null && UUID_PATTERN.matches(row), "Missing attachment identity")
    }

    private fun verifySourceChecksum(
        source: Path,
        size: Long,
        node: com.fasterxml.jackson.databind.JsonNode,
    ): String {
        val expected = node["sha256"]?.takeIf { it.isTextual }?.asText()
        val reportedSize = node["bytes"]
        requireSafe(
            expected != null && Regex("[0-9a-f]{64}").matches(expected) &&
                reportedSize != null && reportedSize.isIntegralNumber &&
                reportedSize.canConvertToLong() && reportedSize.asLong() == size,
            "Invalid source checksum or size",
        )
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = EncryptedFileCodec.hex(digest.digest())
        requireSafe(actual == expected, "Source checksum mismatch")
        return actual
    }

    override fun uploadMetadata(key: ObjectKey): Map<String, String> {
        if (!key.isFileTransfer) {
            requireSafe(key.fileTransfer == null, "Unexpected prepared record object")
            return emptyMap()
        }
        val result = key.fileTransfer
        val owned = pending[key.objectKey]
        requireSafe(
            result != null &&
                owned?.prepared === result &&
                Files.size(Path.of(result.localPath)) == result.size,
            "File did not pass encrypted preparation",
        )
        return result!!.metadata
    }

    override fun readingFinished(prepared: PreparedFileTransfer) {
        val entry = pending[prepared.objectKey] ?: throw FileEncryptionException()
        synchronized(entry) {
            entry.readingDone = true
            cleanup(entry)
        }
    }

    override suspend fun completed(remote: RemoteObject<*>, record: DestinationRecordRaw) {
        val entry = pending[remote.key] ?: throw FileEncryptionException()
        requireSafe(
            record.asJsonRecord()["_airbyte_file_path"]?.asText() == remote.key,
            "File completion context mismatch",
        )
        val actual =
            remote as? io.airbyte.cdk.load.file.s3.S3Object ?: throw FileEncryptionException()
        requireSafe(
            actual.storageConfig.s3BucketName == config.s3BucketConfiguration.s3BucketName,
            "File completion bucket mismatch",
        )
        val uri =
            java.net
                .URI("s3", config.s3BucketConfiguration.s3BucketName, "/" + remote.key, null)
                .toASCIIString()
        if (config.uploadResultReporting.enabled)
            reportUpload(config.uploadResultReporting, entry.row!!, entry.token, uri)
        synchronized(entry) {
            entry.complete = true
            cleanup(entry)
        }
    }

    private fun cleanup(entry: Pending) {
        if (entry.readingDone && entry.complete) {
            Files.deleteIfExists(Path.of(entry.prepared.localPath))
            Files.deleteIfExists(entry.source)
            pending.remove(entry.prepared.objectKey, entry)
        }
    }

    @PreDestroy
    fun close() {
        pending.values.forEach { entry ->
            synchronized(entry) {
                if (entry.readingDone) Files.deleteIfExists(Path.of(entry.prepared.localPath))
            }
        }
        directory?.let {
            if (Files.list(it).use { files -> files.findAny().isEmpty }) Files.deleteIfExists(it)
        }
    }
}
