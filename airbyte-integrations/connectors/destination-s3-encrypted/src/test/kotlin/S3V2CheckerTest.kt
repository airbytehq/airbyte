/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted

import io.airbyte.cdk.load.file.object_storage.StreamingUpload
import io.airbyte.cdk.load.file.s3.S3Client
import io.airbyte.cdk.load.file.s3.S3ClientFactory
import io.airbyte.cdk.load.file.s3.S3Object
import io.airbyte.integrations.destination.s3_encrypted.encryption.*
import io.mockk.*
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.parallel.Isolated

@Isolated
class S3V2CheckerTest {
    private val config = mockk<S3V2Configuration<OutputStream>>()
    private val runtime = mockk<StreamingEncryptionRuntime>()
    private val session = mockk<StreamingSession>()
    private val client = mockk<S3Client>()
    private val upload = mockk<StreamingUpload<S3Object>>()
    private lateinit var staging: Path

    @BeforeEach
    fun setup() {
        mockkObject(S3ClientFactory.Companion)
        every { S3ClientFactory.make(config, null) } returns client
        every { config.encryption } returns
            EncryptionSpecification(datasetId = "test", profileId = "test")
        every { config.objectStoragePathConfiguration } returns
            mockk {
                every { prefix } returns "check-test"
            }
        every { config.partSizeBytes } returns 2
        every { runtime.session(any()) } returns session
        every { session.encrypt(any(), any(), any(), any(), any()) } answers
            {
                staging = arg(4)
                Files.write(staging.resolve("ciphertext.tink"), byteArrayOf(1, 2, 3))
            }
        coEvery { client.startStreamingUpload(any(), any()) } returns upload
        coEvery { upload.uploadPart(any(), any()) } just Runs
        coEvery { upload.abort() } just Runs
    }

    @AfterEach
    fun cleanup() {
        unmockkObject(S3ClientFactory.Companion)
    }

    @Test
    fun `part failure aborts upload and removes local staging`() {
        val failure = IOException("part failure")
        coEvery { upload.uploadPart(any(), any()) } throws failure
        assertSame(
            failure,
            assertThrows<IOException> { S3V2Checker<OutputStream>(runtime, null).check(config) },
        )
        coVerify(exactly = 1) { upload.abort() }
        coVerify(exactly = 0) { upload.complete() }
        assertFalse(Files.exists(staging))
    }

    @Test
    fun `completion failure aborts upload without deleting an object`() {
        coEvery { upload.complete() } throws IOException("completion failure")
        assertThrows<IOException> { S3V2Checker<OutputStream>(runtime, null).check(config) }
        coVerify(exactly = 1) { upload.abort() }
        coVerify(exactly = 0) { client.delete(any<S3Object>()) }
        assertFalse(Files.exists(staging))
    }

    @Test
    fun `successful check deletes the completed object without aborting`() {
        val remote = S3Object("check-test/probe.tink", mockk())
        coEvery { upload.complete() } returns remote
        coEvery { client.delete(remote) } just Runs
        S3V2Checker<OutputStream>(runtime, null).check(config)
        coVerify(exactly = 1) { client.delete(remote) }
        coVerify(exactly = 0) { upload.abort() }
        assertFalse(Files.exists(staging))
    }

    @Test
    fun `cancellation still allows suspending abort cleanup`() {
        coEvery { upload.uploadPart(any(), any()) } coAnswers
            {
                currentCoroutineContext().cancel()
                throw CancellationException("cancelled check")
            }
        var aborted = false
        coEvery { upload.abort() } coAnswers
            {
                delay(10)
                aborted = true
            }
        assertThrows<CancellationException> {
            S3V2Checker<OutputStream>(runtime, null).check(config)
        }
        assertTrue(aborted)
        assertFalse(Files.exists(staging))
    }

    @Test
    fun `abort failure preserves the original error and still removes staging`() {
        val original = IOException("part failure")
        val cleanup = IOException("abort failure")
        coEvery { upload.uploadPart(any(), any()) } throws original
        coEvery { upload.abort() } throws cleanup
        val raised =
            assertThrows<IOException> { S3V2Checker<OutputStream>(runtime, null).check(config) }
        assertSame(original, raised)
        assertTrue(raised.suppressed.any { it is IOException && it.message == cleanup.message })
        assertFalse(Files.exists(staging))
    }

    @Test
    fun `stalled abort is bounded and local staging is still removed`() {
        val original = IOException("part failure")
        coEvery { upload.uploadPart(any(), any()) } throws original
        coEvery { upload.abort() } coAnswers { awaitCancellation() }
        val started = System.nanoTime()
        val raised =
            assertThrows<IOException> { S3V2Checker<OutputStream>(runtime, null).check(config) }
        assertSame(original, raised)
        assertTrue(raised.suppressed.any { it is TimeoutCancellationException })
        assertTrue(System.nanoTime() - started < 7_000_000_000L)
        assertFalse(Files.exists(staging))
    }
}
