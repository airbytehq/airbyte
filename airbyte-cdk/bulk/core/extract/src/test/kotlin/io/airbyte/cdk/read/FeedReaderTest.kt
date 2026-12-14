/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.read

import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.output.BufferingOutputConsumer
import io.airbyte.cdk.output.DataChannelFormat
import io.airbyte.cdk.output.DataChannelMedium
import io.airbyte.cdk.util.Jsons
import io.airbyte.protocol.models.v0.StreamDescriptor
import java.io.IOException
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FeedReaderTest {
    private val stream =
        Stream(
            id = StreamIdentifier.from(StreamDescriptor().withName("test")),
            schema = emptySet(),
            configuredSyncMode = ConfiguredSyncMode.FULL_REFRESH,
            configuredPrimaryKey = null,
            configuredCursor = null,
        )
    private val clock = Clock.systemUTC()
    private val resourceAcquirer = ResourceAcquirer(emptyList())
    private val root =
        RootReader(
            StateManager(initialStreamStates = mapOf(stream to null)),
            Duration.ofMillis(100),
            Duration.ofSeconds(10),
            BufferingOutputConsumer(clock),
            NoOpMetaFieldDecorator,
            resourceAcquirer,
            emptyList(),
            DataChannelFormat.JSONL,
            DataChannelMedium.STDIO,
            8192,
            clock,
        )
    private val feedReader =
        FeedReader(
            root,
            stream,
            resourceAcquirer,
            DataChannelFormat.JSONL,
            DataChannelMedium.STDIO,
            8192,
            clock,
        )
    private val cleanupFailure = IOException("Broken pipe")

    @Test
    fun testReadFailureStaysPrimaryWhenCleanupFails() {
        val readFailure = IllegalStateException("Read failed")

        val thrown =
            assertThrows(IllegalStateException::class.java) {
                readPartition(
                    readBlock = { throw readFailure },
                    checkpointBlock = { error("Read failed") },
                )
            }

        assertSame(readFailure, thrown.cause ?: thrown)
        assertEquals(listOf(cleanupFailure), thrown.suppressed.toList())
    }

    @Test
    fun testCheckpointFailureStaysPrimaryWhenCleanupFails() {
        val checkpointFailure = IllegalStateException("Checkpoint failed")

        val thrown =
            assertThrows(IllegalStateException::class.java) {
                readPartition(checkpointBlock = { throw checkpointFailure })
            }

        assertSame(checkpointFailure, thrown)
        assertEquals(listOf(cleanupFailure), thrown.suppressed.toList())
    }

    @Test
    fun testCleanupFailurePropagatesAfterReadTimeoutAndSuccessfulCheckpoint() {
        var checkpointed = false

        val thrown =
            assertThrows(IOException::class.java) {
                readPartition(
                    readBlock = { withTimeout(1) { awaitCancellation() } },
                    checkpointBlock = {
                        checkpointed = true
                        PartitionReadCheckpoint(Jsons.nullNode(), 0)
                    },
                )
            }

        assertTrue(checkpointed)
        assertSame(cleanupFailure, thrown)
    }

    @Test
    fun testCleanupFailurePropagatesOnItsOwn() {
        assertSame(cleanupFailure, assertThrows(IOException::class.java) { readPartition() })
    }

    private fun readPartition(
        readBlock: suspend () -> Unit = {},
        checkpointBlock: () -> PartitionReadCheckpoint = {
            PartitionReadCheckpoint(Jsons.nullNode(), 0)
        },
    ) {
        val reader =
            object : PartitionReader {
                override fun tryAcquireResources() =
                    PartitionReader.TryAcquireResourcesStatus.READY_TO_RUN

                override suspend fun run() = readBlock()

                override fun checkpoint() = checkpointBlock()

                override fun releaseResources() {
                    throw cleanupFailure
                }
            }
        runBlocking { feedReader.readPartitionWithResources(1, 1, reader) }
    }
}
