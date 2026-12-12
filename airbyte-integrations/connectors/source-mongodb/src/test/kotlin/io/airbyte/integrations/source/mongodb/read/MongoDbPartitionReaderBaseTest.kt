/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mongodb.read

import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.output.DataChannelFormat
import io.airbyte.cdk.output.DataChannelMedium
import io.airbyte.cdk.read.FeedBootstrap
import io.airbyte.cdk.read.Global
import io.airbyte.cdk.read.GlobalFeedBootstrap
import io.airbyte.cdk.read.PartitionReadCheckpoint
import io.airbyte.cdk.read.PartitionReader
import io.airbyte.cdk.read.Resource
import io.airbyte.cdk.read.ResourceType
import io.airbyte.cdk.read.SocketResource
import io.airbyte.integrations.source.mongodb.read.partition.MongoDbPartitionReaderBase
import io.airbyte.integrations.source.mongodb.read.record.MongoDbSharedState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import java.time.Clock
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class MongoDbPartitionReaderBaseTest {
    private val dbLease = mockk<Resource.Acquired>(relaxed = true)
    private val socketLease = SocketResource.AcquiredSocket(mockk(relaxed = true))
    private val flushError = IOException("Broken pipe")
    private val sharedState =
        mockk<MongoDbSharedState> {
            every { tryAcquireResourcesForReader(any()) } returns
                mapOf(
                    ResourceType.RESOURCE_DB_CONNECTION to dbLease,
                    ResourceType.RESOURCE_OUTPUT_SOCKET to socketLease,
                )
        }
    private val bootstrap =
        mockk<GlobalFeedBootstrap> {
            every { dataChannelMedium } returns DataChannelMedium.SOCKET
            every { dataChannelFormat } returns DataChannelFormat.PROTOBUF
            every { outputConsumer } returns mockk()
            every { clock } returns Clock.systemUTC()
            every { bufferByteSizeThresholdForFlush } returns 1024
            every { streamProtoRecordConsumers(any()) } returns
                mapOf(
                    mockk<StreamIdentifier>() to
                        mockk<FeedBootstrap<Global>.ProtoEfficientStreamRecordConsumer> {
                            every { close() } throws flushError
                        },
                )
        }

    @Test
    fun testFlushFailureAlonePropagatesAndReleasesLeases() {
        val reader = acquireReader()

        assertSame(flushError, assertThrows(IOException::class.java, reader::releaseResources))
        assertLeasesReleased()
    }

    @Test
    fun testFlushFailureIsSuppressedAfterReadFailure() {
        val readError = IllegalStateException("Read failed")
        val reader = acquireReader(readError = readError)

        val thrown =
            assertThrows(IllegalStateException::class.java) {
                try {
                    runBlocking { reader.run() }
                } finally {
                    reader.releaseResources()
                }
            }

        assertSame(readError, thrown)
        assertEquals(listOf(flushError), thrown.suppressed.toList())
        assertLeasesReleased()
    }

    private fun acquireReader(readError: Throwable? = null): MongoDbPartitionReaderBase {
        val reader =
            object : MongoDbPartitionReaderBase(sharedState, bootstrap) {
                override suspend fun readPartition() {
                    readError?.let { throw it }
                }

                override fun buildCheckpoint(): PartitionReadCheckpoint = error("Not used")
            }
        assertEquals(
            PartitionReader.TryAcquireResourcesStatus.READY_TO_RUN,
            reader.tryAcquireResources(),
        )
        return reader
    }

    private fun assertLeasesReleased() {
        verify(exactly = 1) { dbLease.close() }
        verify(exactly = 1) { socketLease.socketDatachannel.unbind() }
    }
}
