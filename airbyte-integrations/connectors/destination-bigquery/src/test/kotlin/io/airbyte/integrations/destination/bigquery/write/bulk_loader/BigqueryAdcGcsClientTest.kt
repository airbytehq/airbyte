/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.bigquery.write.bulk_loader

import com.google.cloud.storage.Blob
import com.google.cloud.storage.BlobId
import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import io.airbyte.cdk.load.command.gcs.GcsClientConfiguration
import io.airbyte.cdk.load.command.gcs.GcsHmacKeyConfiguration
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BigqueryAdcGcsClientTest {
    @Test
    fun `a prefixed object with more than 32 parts is composed in order and cleaned up`() =
        runBlocking {
            val config =
                GcsClientConfiguration(
                    "bucket",
                    "staging/prefix",
                    GcsHmacKeyConfiguration("", ""),
                    null,
                )
            val storage = mockk<Storage>()
            val keys = mutableMapOf<String, List<Int>>()
            val requests = mutableListOf<Storage.ComposeRequest>()
            every { storage.create(any<BlobInfo>(), any<ByteArray>()) } answers
                {
                    keys[firstArg<BlobInfo>().name] =
                        listOf(secondArg<ByteArray>().single().toInt())
                    mockk<Blob>()
                }
            every { storage.compose(capture(requests)) } answers
                {
                    val request = firstArg<Storage.ComposeRequest>()
                    keys[request.target.name] =
                        request.sourceBlobs.flatMap { keys.getValue(it.name) }
                    mockk<Blob>()
                }
            every { storage.delete(any<BlobId>()) } answers
                {
                    keys.remove(firstArg<BlobId>().name) != null
                }
            val key = "staging/prefix/data.csv.gz"
            val client = BigqueryAdcGcsClient(storage, config)
            val upload = client.startStreamingUpload(key, mapOf("generation" to "1"))

            for (index in 35 downTo 1) {
                upload.uploadPart(byteArrayOf(index.toByte()), index)
            }
            val blob = upload.complete()
            assertEquals(blob, upload.complete())

            assertEquals(key, blob.key)
            assertEquals(listOf(32, 3, 2), requests.map { it.sourceBlobs.size })
            assertEquals(mapOf("generation" to "1"), requests.last().target.metadata)
            assertEquals(mapOf(key to (1..35).toList()), keys)
            client.delete(blob)
            verify { storage.delete(BlobId.of("bucket", key)) }
            assertEquals(emptyMap<String, List<Int>>(), keys)
        }
}
