/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted

import io.airbyte.cdk.load.command.*
import io.airbyte.cdk.load.data.ObjectType
import io.airbyte.cdk.load.file.s3.S3Object
import io.airbyte.cdk.load.message.*
import io.airbyte.cdk.load.pipline.object_storage.ObjectKey
import io.airbyte.cdk.load.pipline.object_storage.file.FileChunkTask.Companion.enrichRecordWithFilePath
import io.airbyte.integrations.destination.s3_encrypted.encryption.*
import io.airbyte.protocol.models.Jsons
import io.airbyte.protocol.models.v0.AirbyteMessage
import io.airbyte.protocol.models.v0.AirbyteRecordMessage
import io.mockk.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class EncryptedFileTransferTest {
    private fun stream() =
        DestinationStream(
            null,
            "files",
            Append,
            ObjectType(linkedMapOf()),
            0,
            0,
            0,
            includeFiles = true,
            namespaceMapper = NamespaceMapper(),
        )

    private fun config(): S3V2Configuration<*> {
        val spec =
            strictMapper()
                .readValue(
                    """{"s3_bucket_name":"test-bucket","s3_bucket_path":"test","s3_bucket_region":"us-east-1","encryption":{"enabled":true,"config_version":1,"dataset_id":"test-files","profile_id":"test-s3-v1"}}""",
                    S3V2Specification::class.java,
                )
        return S3V2ConfigurationFactory(DestinationCatalog(listOf(stream())))
            .makeWithoutExceptionHandling(spec)
    }

    private fun record(data: String = "{}"): DestinationRecordRaw {
        val message =
            AirbyteMessage()
                .withRecord(
                    AirbyteRecordMessage().withStream("files").withData(Jsons.deserialize(data))
                )
        return DestinationRecordRaw(
            stream = stream(),
            rawData = DestinationRecordJsonSource(message),
            serializedSizeBytes = 0L,
            airbyteRawId = UUID.randomUUID(),
        )
    }

    @Test
    fun `only prepared descriptor uploads and cleanup waits for complete`() = runBlocking {
        val root = Path.of(System.getenv("AIRBYTE_S3_ENCRYPTION_STAGING_ROOT"))
        val source = Files.createTempFile(root, "source-", ".bin")
        Files.write(source, byteArrayOf(1, 2, 3))
        val runtime = mockk<StreamingEncryptionRuntime>()
        every { runtime.session(any()) } returns
            StreamingSession("test-s3-v1", com.google.crypto.tink.subtle.AesGcmJce(ByteArray(32)))
        val cfg = config()
        val processor = EncryptedFileTransferProcessor(cfg, runtime)
        try {
            val parent = record()
            val prepared = processor.prepare(source.toString(), 3, "test/file.bin", parent)
            parent.enrichRecordWithFilePath(prepared.objectKey)
            val upload =
                ObjectKey(
                    parent.stream.mappedDescriptor,
                    prepared.objectKey,
                    "upload",
                    prepared,
                    true,
                )
            assertEquals(
                "tink-streaming-file-v1",
                processor.uploadMetadata(upload)["airbyte-encryption-format"],
            )
            assertThrows(Exception::class.java) {
                processor.uploadMetadata(upload.copy(fileTransfer = prepared.copy()))
            }
            assertThrows(Exception::class.java) {
                processor.uploadMetadata(upload.copy(fileTransfer = null))
            }
            assertTrue(Files.exists(source))
            processor.readingFinished(prepared)
            assertTrue(Files.exists(Path.of(prepared.localPath)))
            processor.completed(S3Object(prepared.objectKey, cfg.s3BucketConfiguration), parent)
            assertFalse(Files.exists(source))
            assertFalse(Files.exists(Path.of(prepared.localPath)))
        } finally {
            processor.close()
            Files.deleteIfExists(source)
        }
    }

    @Test
    fun `out of scope staging path fails before runtime`() = runBlocking {
        val runtime = mockk<StreamingEncryptionRuntime>()
        val processor = EncryptedFileTransferProcessor(config(), runtime)
        val file = Files.createTempFile("outside-encrypted-staging-", ".bin")
        try {
            assertThrows(Exception::class.java) {
                runBlocking { processor.prepare(file.toString(), 0, "test/key", record()) }
            }
            verify(exactly = 0) { runtime.session(any()) }
        } finally {
            Files.deleteIfExists(file)
            processor.close()
        }
    }

    @Test
    fun `callback configuration rejects non-http schemes and secret newlines`() {
        assertThrows(Exception::class.java) {
            UploadResultReporting(true, "ftp://example.test", "token").validate()
        }
        assertThrows(Exception::class.java) {
            UploadResultReporting(true, "https://example.test", "token\nvalue").validate()
        }
        UploadResultReporting(true, "https://example.test", "token").validate()
        UploadResultReporting(true, "http://10.0.0.5:8020", "token").validate()
    }
    @Test
    fun `attachment file identity stays stable while callback uses current token`() = runBlocking {
        val root = Path.of(System.getenv("AIRBYTE_S3_ENCRYPTION_STAGING_ROOT"))
        val row = UUID.randomUUID().toString()
        val hash = EncryptedFileCodec.hex(EncryptedFileCodec.sha256(byteArrayOf(1, 2, 3)))
        val tokens = listOf(UUID.randomUUID().toString(), UUID.randomUUID().toString())
        mockkStatic(::reportUpload)
        coEvery { reportUpload(any(), any(), any(), any()) } returns Unit
        try {
            for (token in tokens) {
                val source = Files.createTempFile(root, "source-", ".bin")
                Files.write(source, byteArrayOf(1, 2, 3))
                val runtime = mockk<StreamingEncryptionRuntime>()
                every { runtime.session(any()) } returns
                    StreamingSession("test-s3-v1", com.google.crypto.tink.subtle.AesGcmJce(ByteArray(32)))
                val cfg = config().copy(uploadResultReporting = UploadResultReporting(true, "https://example.test", "test-token"))
                val processor = EncryptedFileTransferProcessor(cfg, runtime)
                try {
                    val parent = record("""{"attachment_row_id":"$row","processing_token":"$token","bytes":3,"sha256":"$hash"}""")
                    val prepared = processor.prepare(source.toString(), 3, "test/file.bin", parent)
                    assertEquals(row, prepared.metadata["airbyte-file-id"])
                    assertEquals(row, prepared.metadata["airbyte-attachment-id"])
                    assertEquals(hash, prepared.metadata["airbyte-source-sha256"])
                    val header = Files.newInputStream(Path.of(prepared.localPath)).use { EncryptedFileCodec.read(it).first }
                    assertEquals(row, header.fileId)
                    parent.enrichRecordWithFilePath(prepared.objectKey)
                    processor.readingFinished(prepared)
                    processor.completed(S3Object(prepared.objectKey, cfg.s3BucketConfiguration), parent)
                    coVerify(exactly = 1) { reportUpload(cfg.uploadResultReporting, row, token, any()) }
                } finally {
                    processor.close()
                    Files.deleteIfExists(source)
                }
            }
        } finally {
            unmockkStatic(::reportUpload)
        }
    }

    @Test
    fun `wrong source checksum fails before encryption or callback`() = runBlocking {
        val root = Path.of(System.getenv("AIRBYTE_S3_ENCRYPTION_STAGING_ROOT"))
        val source = Files.createTempFile(root, "source-", ".bin")
        Files.write(source, byteArrayOf(1, 2, 3))
        val runtime = mockk<StreamingEncryptionRuntime>()
        val cfg = config().copy(uploadResultReporting = UploadResultReporting(true, "https://example.test", "test-token"))
        val processor = EncryptedFileTransferProcessor(cfg, runtime)
        try {
            val parent = record("""{"attachment_row_id":"${UUID.randomUUID()}","processing_token":"${UUID.randomUUID()}","bytes":3,"sha256":"${"0".repeat(64)}"}""")
            assertThrows(Exception::class.java) {
                runBlocking { processor.prepare(source.toString(), 3, "test/file.bin", parent) }
            }
            verify(exactly = 0) { runtime.session(any()) }
            assertTrue(Files.exists(source))
        } finally {
            processor.close()
            Files.deleteIfExists(source)
        }
    }

}
