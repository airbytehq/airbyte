/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted

import io.airbyte.cdk.load.check.DestinationChecker
import io.airbyte.cdk.load.command.aws.AwsAssumeRoleCredentials
import io.airbyte.cdk.load.file.s3.S3ClientFactory
import io.airbyte.cdk.load.file.s3.S3Object
import io.airbyte.integrations.destination.s3_encrypted.encryption.StreamingEncryptionRuntime
import jakarta.inject.Singleton
import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking

@Singleton
class S3V2Checker<T : OutputStream>(
    private val runtime: StreamingEncryptionRuntime,
    private val assumeRoleCredentials: AwsAssumeRoleCredentials?,
) : DestinationChecker<S3V2Configuration<T>> {
    override fun check(config: S3V2Configuration<T>) = runBlocking {
        val temp = Files.createTempDirectory("s3-encryption-check-")
        var remote: S3Object? = null
        val client = S3ClientFactory.make(config, assumeRoleCredentials)
        try {
            val sample = "encrypted-s3-check".toByteArray()
            val id = UUID.randomUUID().toString()
            val path =
                runtime
                    .session(config.encryption)
                    .encrypt(
                        ByteArrayInputStream(sample),
                        sample.size.toLong(),
                        config.encryption.datasetId,
                        id,
                        temp,
                    )
            val key =
                config.objectStoragePathConfiguration.prefix.trimEnd('/') +
                    "/_encryption_check/" +
                    id +
                    ".tink"
            val upload =
                client.startStreamingUpload(
                    key.trimStart('/'),
                    metadata = mapOf("airbyte-encryption-format" to "tink-streaming-file-v1"),
                )
            Files.newInputStream(path).use { input ->
                var part = 1
                while (true) {
                    val bytes = input.readNBytes(config.partSizeBytes.toInt())
                    if (bytes.isEmpty()) break
                    upload.uploadPart(bytes, part++)
                }
            }
            remote = upload.complete()
        } finally {
            remote?.let { client.delete(it) }
            Files.list(temp).use { it.forEach { path -> Files.deleteIfExists(path) } }
            Files.deleteIfExists(temp)
        }
        Unit
    }
}
