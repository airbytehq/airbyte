/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.load.file.s3

import aws.sdk.kotlin.services.s3.model.CompleteMultipartUploadRequest
import aws.sdk.kotlin.services.s3.model.CompletedMultipartUpload
import aws.sdk.kotlin.services.s3.model.CompletedPart
import aws.sdk.kotlin.services.s3.model.CreateMultipartUploadResponse
import aws.sdk.kotlin.services.s3.model.UploadPartRequest
import aws.smithy.kotlin.runtime.content.ByteStream
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings
import io.airbyte.cdk.load.command.s3.S3BucketConfiguration
import io.airbyte.cdk.load.file.object_storage.StreamingUpload
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.sync.withLock
import org.apache.mina.util.ConcurrentHashSet

@SuppressFBWarnings("NP_NONNULL_PARAM_VIOLATION", justification = "Kotlin async continuation")
class S3StreamingUpload(
    private val client: aws.sdk.kotlin.services.s3.S3Client,
    private val bucketConfig: S3BucketConfiguration,
    private val response: CreateMultipartUploadResponse,
) : StreamingUpload<S3Object> {
    private val log = KotlinLogging.logger {}
    private val uploadedParts = ConcurrentHashSet<CompletedPart>()
    private val completedSuccessfully = AtomicBoolean(false)

    override suspend fun uploadPart(part: ByteArray, index: Int) {
        log.debug { "Uploading part $index to ${response.key} (uploadId=${response.uploadId}" }

        try {
            val request = UploadPartRequest {
                uploadId = response.uploadId
                bucket = response.bucket
                key = response.key
                body = ByteStream.fromBytes(part)
                this.partNumber = index
            }
            val uploadResponse = client.uploadPart(request)
            uploadedParts.add(
                CompletedPart {
                    this.partNumber = index
                    this.eTag = uploadResponse.eTag
                }
            )
        } catch (e: Exception) {
            log.error(e) {
                "Failed to upload part $index to ${response.key} (uploadId=${response.uploadId}"
            }
            throw e
        }
    }

    override suspend fun abort() {
        if (!completedSuccessfully.get()) {
            client.abortMultipartUpload(
                aws.sdk.kotlin.services.s3.model.AbortMultipartUploadRequest {
                    bucket = response.bucket
                    key = response.key
                    uploadId = response.uploadId
                }
            )
        }
    }

    private val completionMutex = kotlinx.coroutines.sync.Mutex()

    override suspend fun complete(): S3Object =
        completionMutex.withLock {
            if (!completedSuccessfully.get()) {
                val partsSorted = uploadedParts.toList().sortedBy { it.partNumber }
                if (partsSorted.isNotEmpty()) {
                    client.completeMultipartUpload(
                        CompleteMultipartUploadRequest {
                            uploadId = response.uploadId
                            bucket = response.bucket
                            key = response.key
                            multipartUpload = CompletedMultipartUpload { parts = partsSorted }
                        }
                    )
                    completedSuccessfully.set(true)
                }
            }
            S3Object(response.key!!, bucketConfig)
        }
}
