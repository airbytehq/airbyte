/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.integrations.destination.bigquery.copy

import com.google.auth.oauth2.OAuth2CredentialsWithRefresh
import com.google.cloud.WriteChannel
import com.google.cloud.storage.Storage
import io.airbyte.cdk.fusion.FusionGcsCredentials
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32C
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class StreamingGcsArchiveUploadTest {
    @TempDir lateinit var directory: Path
    private val key = "${fusionObjectPrefix}batches/stream.jsonl"

    @Test
    fun `parts use one session in order with a CRC32C header only on finalize`() = runBlocking {
        val bytes = ByteArray(GcsArchiveUploader.PART_SIZE + 27) { (it % 251).toByte() }
        ArchiveStorageFake().use { fake ->
            val credentials = credentials()
            val budget = StreamingArchiveDiskBudget()
            GcsArchiveUploader.createStorage(fake.endpoint, credentials, fake.clientTls).use {
                storage ->
                streaming(storage, credentials, budget).use { upload ->
                    upload.append(bytes)
                    upload.seal()
                    upload.finish()
                }
            }
            val (start, chunk, finalize) = fake.requests
            assertEquals(3, fake.requests.size)
            assertTrue(start.query!!.contains("ifGenerationMatch=0"))
            assertNull(start.hash)
            assertNull(chunk.hash)
            assertEquals("bytes 0-${GcsArchiveUploader.PART_SIZE - 1}/*", chunk.range)
            assertEquals(
                "bytes ${GcsArchiveUploader.PART_SIZE}-${bytes.lastIndex}/${bytes.size}",
                finalize.range,
            )
            assertEquals("crc32c=${CRC32C().apply { update(bytes) }.encoded()}", finalize.hash)
            assertArrayEquals(bytes, chunk.body + finalize.body)
            assertEquals(0L, budget.retainedBytes())
            assertSpoolEmpty()
        }
    }

    @Test
    fun `an exact size chunk can retry after renewal and finalize with no remaining bytes`() =
        runBlocking {
            val bytes = ByteArray(GcsArchiveUploader.PART_SIZE) { (it % 251).toByte() }
            val credentials = credentials()
            val staged = writeFusionToken(directory.resolve("pending.json"), token = "renewed")
            ArchiveStorageFake(
                    chunkCodes = listOf(401, 308),
                    onChunk = { index ->
                        if (index == 0)
                            Files.move(
                                staged,
                                directory.resolve("token.json"),
                                ATOMIC_MOVE,
                                REPLACE_EXISTING,
                            )
                    },
                )
                .use { fake ->
                    GcsArchiveUploader.createStorage(
                            fake.endpoint,
                            credentials,
                            fake.clientTls,
                        )
                        .use { storage ->
                            streaming(storage, credentials, StreamingArchiveDiskBudget()).use {
                                upload ->
                                upload.append(bytes)
                                upload.finish()
                            }
                        }
                    assertEquals(4, fake.requests.size)
                    val (_, rejected, retried, finalize) = fake.requests
                    assertEquals("Bearer original-token", rejected.authorization)
                    assertEquals("Bearer renewed", retried.authorization)
                    assertEquals("Bearer renewed", finalize.authorization)
                    assertEquals(rejected.range, retried.range)
                    assertArrayEquals(bytes, retried.body)
                    assertTrue(finalize.body.isEmpty())
                    assertEquals(
                        "crc32c=${CRC32C().apply { update(bytes) }.encoded()}",
                        finalize.hash,
                    )
                }
        }

    @ParameterizedTest
    @CsvSource("429, true", "412, false")
    fun `a nonfinal chunk retries transient failures without accepting a collision`(
        second: Int,
        succeeds: Boolean,
    ) = runBlocking {
        val bytes = ByteArray(GcsArchiveUploader.PART_SIZE) { (it % 251).toByte() }
        val credentials = credentials()
        ArchiveStorageFake(chunkCodes = listOf(503, second, 308)).use { fake ->
            GcsArchiveUploader.createStorage(fake.endpoint, credentials, fake.clientTls).use {
                storage ->
                streaming(storage, credentials, StreamingArchiveDiskBudget()).use { upload ->
                    upload.append(bytes)
                    assertEquals(succeeds, runCatching { upload.finish() }.isSuccess)
                }
            }
            assertEquals(1, fake.requests.count { it.path.startsWith("/upload/") })
            val chunks = fake.requests.drop(1).filter { it.range?.endsWith("/*") == true }
            assertEquals(if (succeeds) 3 else 2, chunks.size)
            chunks.forEach {
                assertEquals("bytes 0-${bytes.lastIndex}/*", it.range)
                assertArrayEquals(bytes, it.body)
            }
            assertEquals(if (succeeds) 1 else 0, fake.requests.count { it.hash != null })
            assertSpoolEmpty()
        }
    }

    @ParameterizedTest
    @CsvSource(
        "412, 200, 1, false",
        "408, 412, 2, true",
        "503, 412, 2, true",
        "401, 412, 2, false",
        "403, 200, 1, false",
    )
    fun `finalization retries the same session only after an ambiguous result or a 401`(
        first: Int,
        second: Int,
        attempts: Int,
        succeeds: Boolean,
    ) = runBlocking {
        ArchiveStorageFake(finalizeCodes = listOf(first, second)).use { fake ->
            val credentials = credentials()
            val budget = StreamingArchiveDiskBudget()
            GcsArchiveUploader.createStorage(fake.endpoint, credentials, fake.clientTls).use {
                storage ->
                streaming(storage, credentials, budget).use { upload ->
                    upload.append("records".toByteArray())
                    val result = runCatching { upload.finish() }
                    assertEquals(
                        succeeds,
                        result.isSuccess,
                        result.exceptionOrNull()?.stackTraceToString(),
                    )
                    assertFalse(
                        result
                            .exceptionOrNull()
                            ?.stackTraceToString()
                            .orEmpty()
                            .contains("original-token"),
                    )
                }
            }
            assertEquals(1, fake.requests.count { it.path.startsWith("/upload/") })
            val finalizes = fake.requests.filter { it.path == "/session" }
            assertEquals(attempts, finalizes.size)
            finalizes.forEach {
                assertArrayEquals("records".toByteArray(), it.body)
                assertNotNull(it.hash)
            }
            assertEquals(0L, budget.retainedBytes())
            assertSpoolEmpty()
        }
    }

    @Test
    fun `streaming finalization times out even while the response body is arriving`() =
        runBlocking {
            ArchiveStorageFake(
                    finalizeCodes = listOf(200, 412),
                    respondToFirstFinalize = { exchange ->
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, 0)
                        repeat(200) {
                            exchange.responseBody.write(' '.code)
                            exchange.responseBody.flush()
                            Thread.sleep(50)
                        }
                    },
                )
                .use { fake ->
                    val credentials = credentials()
                    val budget = StreamingArchiveDiskBudget()
                    GcsArchiveUploader.createStorage(fake.endpoint, credentials, fake.clientTls)
                        .use { storage ->
                            streaming(
                                    storage,
                                    credentials,
                                    budget,
                                    callTimeout = Duration.ofSeconds(2),
                                )
                                .use { upload ->
                                    upload.append("records".toByteArray())
                                    withTimeout(6_000) { upload.finish() }
                                }
                        }
                    assertEquals(
                        listOf("/upload/storage/v1/b/platform-bucket/o", "/session", "/session"),
                        fake.requests.map { it.path },
                    )
                    assertEquals(0L, budget.retainedBytes())
                    assertSpoolEmpty()
                }
        }

    @Test
    fun `an unsealed upload releases both queued parts without finalizing`() = runBlocking {
        val storage = mockk<Storage>(relaxed = true)
        val writer = mockk<WriteChannel>(relaxed = true)
        val started = CountDownLatch(1)
        every { storage.writer(any(), any<Storage.BlobWriteOption>()) } returns writer
        every { writer.write(any()) } answers
            {
                started.countDown()
                CountDownLatch(1).await(10, TimeUnit.SECONDS)
                0
            }
        val budget = StreamingArchiveDiskBudget()
        val upload = streaming(storage, credentials(), budget, partSize = 2)
        try {
            upload.append(byteArrayOf(1, 2))
            assertTrue(started.await(5, TimeUnit.SECONDS))
            upload.append(byteArrayOf(3, 4, 5, 6))
            assertEquals(6L, budget.retainedBytes())

            val fourth = async(Dispatchers.IO) { runCatching { upload.append(byteArrayOf(7, 8)) } }
            assertNull(kotlinx.coroutines.withTimeoutOrNull(150) { fourth.await() })
            upload.close()
            assertTrue(withTimeout(5000) { fourth.await() }.isFailure)
            verify(exactly = 0) { writer.close() }
            assertEquals(0L, budget.retainedBytes())
            assertSpoolEmpty()
        } finally {
            upload.close()
        }
    }

    @Test
    fun `size cap and budget rejection release the current spool`() {
        val storage = mockk<Storage>(relaxed = true)
        val budget = StreamingArchiveDiskBudget(maximum = 2)
        streaming(storage, credentials(), budget, partSize = 4).use { upload ->
            upload.append(byteArrayOf(1, 2))
            assertEquals(2L, budget.retainedBytes())
            val error =
                assertThrows(IllegalStateException::class.java) { upload.append(byteArrayOf(3)) }
            assertTrue(error.message!!.contains("disk budget"))
        }
        assertEquals(0L, budget.retainedBytes())
        streaming(storage, credentials(), budget, partSize = 1).use { upload ->
            val error =
                assertThrows(IllegalStateException::class.java) { upload.append(ByteArray(10_001)) }
            assertTrue(error.message!!.contains("size limit"))
        }
        verify(exactly = 0) { storage.writer(any(), any<Storage.BlobWriteOption>()) }
        assertSpoolEmpty()
    }

    @Test
    fun `streaming metadata rejects record counts at session creation`() {
        val storage = mockk<Storage>()
        for (field in listOf("record-count", "input-record-count", "loaded-record-count")) {
            assertThrows(IllegalArgumentException::class.java) {
                streaming(
                    storage,
                    credentials(),
                    StreamingArchiveDiskBudget(),
                    metadata = mapOf(field to "1"),
                )
            }
        }
    }

    private fun credentials(): OAuth2CredentialsWithRefresh {
        val token = writeFusionToken(directory.resolve("token.json"), token = "original-token")
        return FusionGcsCredentials(token, "platform-bucket", fusionObjectPrefix).credentials()
    }

    private fun streaming(
        storage: Storage,
        credentials: OAuth2CredentialsWithRefresh,
        budget: StreamingArchiveDiskBudget,
        partSize: Int = GcsArchiveUploader.PART_SIZE,
        metadata: Map<String, String> = mapOf("stream-key" to "test"),
        callTimeout: Duration = GcsArchiveWrite.CALL_TIMEOUT,
    ): StreamingGcsArchiveUpload =
        StreamingGcsArchiveUpload(
            storage,
            archiveBlob("platform-bucket", key, "application/x-ndjson", metadata).build(),
            GcsArchiveWrite("platform-bucket", key, credentials, callTimeout),
            directory,
            budget,
            Semaphore(8),
            partSize = partSize,
        )

    private fun assertSpoolEmpty() {
        assertFalse(
            Files.list(directory).use { files ->
                files.anyMatch { it.fileName.toString().endsWith(".jsonl") }
            },
        )
    }
}
