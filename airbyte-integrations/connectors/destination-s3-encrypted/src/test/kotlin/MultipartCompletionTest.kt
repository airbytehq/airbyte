/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted

import aws.sdk.kotlin.services.s3.S3Client
import aws.sdk.kotlin.services.s3.model.*
import io.airbyte.cdk.load.command.s3.S3BucketConfiguration
import io.airbyte.cdk.load.file.s3.S3StreamingUpload
import io.mockk.*
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MultipartCompletionTest {
    @Test
    fun `completion failure is retryable and abort skips successfully completed objects`() =
        runBlocking {
            val client = mockk<S3Client>()
            val bucket = mockk<S3BucketConfiguration>(relaxed = true)
            val upload =
                S3StreamingUpload(
                    client,
                    bucket,
                    CreateMultipartUploadResponse {
                        this.bucket = "test"
                        key = "test/key"
                        uploadId = "id"
                    },
                )
            coEvery { client.uploadPart(any()) } returns UploadPartResponse { eTag = "etag" }
            coEvery { client.completeMultipartUpload(any()) } throws
                IOException("synthetic") andThen
                CompleteMultipartUploadResponse {}
            upload.uploadPart(byteArrayOf(1), 1)
            assertThrows(IOException::class.java) { runBlocking { upload.complete() } }
            assertEquals("test/key", upload.complete().key)
            upload.complete()
            upload.abort()
            coVerify(exactly = 2) { client.completeMultipartUpload(any()) }
            coVerify(exactly = 0) { client.abortMultipartUpload(any()) }
        }

    @Test
    fun `unfinished multipart can be aborted`() = runBlocking {
        val client = mockk<S3Client>()
        val bucket = mockk<S3BucketConfiguration>(relaxed = true)
        coEvery { client.abortMultipartUpload(any()) } returns AbortMultipartUploadResponse {}
        S3StreamingUpload(
                client,
                bucket,
                CreateMultipartUploadResponse {
                    this.bucket = "test"
                    key = "test/key"
                    uploadId = "id"
                },
            )
            .abort()
        coVerify(exactly = 1) { client.abortMultipartUpload(match { it.uploadId == "id" }) }
    }
}
