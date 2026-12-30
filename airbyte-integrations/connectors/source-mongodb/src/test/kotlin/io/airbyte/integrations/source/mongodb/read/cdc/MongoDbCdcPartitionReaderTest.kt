/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mongodb.read.cdc

import com.mongodb.MongoNamespace
import com.mongodb.client.ChangeStreamIterable
import com.mongodb.client.MongoChangeStreamCursor
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.changestream.ChangeStreamDocument
import com.mongodb.client.model.changestream.OperationType
import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.command.OpaqueStateValue
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.output.DataChannelFormat
import io.airbyte.cdk.output.DataChannelMedium
import io.airbyte.cdk.output.sockets.NativeRecordPayload
import io.airbyte.cdk.read.FeedBootstrap
import io.airbyte.cdk.read.Global
import io.airbyte.cdk.read.GlobalFeedBootstrap
import io.airbyte.cdk.read.PartitionReader
import io.airbyte.cdk.read.Resource
import io.airbyte.cdk.read.ResourceType
import io.airbyte.cdk.read.SocketResource
import io.airbyte.cdk.read.Stream
import io.airbyte.cdk.util.Jsons
import io.airbyte.integrations.source.mongodb.config.InvalidCdcCursorPositionBehavior
import io.airbyte.integrations.source.mongodb.config.MongoDbSourceConfiguration
import io.airbyte.integrations.source.mongodb.discover.MongoDbFieldType
import io.airbyte.integrations.source.mongodb.read.record.MongoDbSharedState
import io.airbyte.protocol.models.v0.StreamDescriptor
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.nio.ByteBuffer
import java.time.Clock
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.bson.BsonDocument
import org.bson.BsonString
import org.bson.BsonTimestamp
import org.bson.RawBsonDocument
import org.bson.conversions.Bson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** Pure unit tests for [MongoDbCdcPartitionReader] change-stream options and draining. */
class MongoDbCdcPartitionReaderTest {

    @Test
    fun testWarmDrainUsesBoundedBatchSizeAndMaxAwaitTime() = runBlocking {
        val token0 = resumeToken(100, 1)
        val token1 = resumeToken(101, 1)
        val token2 = resumeToken(102, 1)
        val targetTime = BsonTimestamp(105, 1)
        val finalToken = resumeToken(105, 1)

        val event1 = insertEvent(token1, BsonTimestamp(101, 1), "doc-1")
        val event2 = insertEvent(token2, BsonTimestamp(102, 1), "doc-2")

        val pollCount = AtomicInteger(0)
        val cursor =
            mockk<MongoChangeStreamCursor<ChangeStreamDocument<RawBsonDocument>>>(relaxed = true) {
                every { tryNext() } answers {
                    when (pollCount.getAndIncrement()) {
                        0 -> event1
                        1 -> event2
                        else -> null
                    }
                }
                every { resumeToken } returns finalToken
            }

        val emitted = mutableListOf<NativeRecordPayload>()
        val fixture =
            createFixture(
                priorToken = token0,
                clusterTime = targetTime,
                cursor = cursor,
                onEmit = { emitted.add(it) },
            )

        fixture.reader.run()

        assertEquals(2, emitted.size)
        verify(exactly = 1) {
            fixture.changeStream.batchSize(MongoDbCdcPartitionReader.DEFAULT_CDC_BATCH_SIZE)
        }
        verify(exactly = 1) {
            fixture.changeStream.maxAwaitTime(
                MongoDbCdcPartitionReader.DEFAULT_MAX_AWAIT_TIME_MS,
                TimeUnit.MILLISECONDS,
            )
        }
        verify(exactly = 1) { cursor.close() }
        val checkpoint = fixture.reader.checkpoint()
        assertEquals(2L, checkpoint.numRecords)
        val savedState = MongoDbCdcState.fromOpaqueStateValue(checkpoint.opaqueStateValue)
        assertEquals(finalToken, savedState?.resumeTokenBson())
    }

    @Test
    fun testCursorErrorPropagatesCleanlyAndClosesCursor() {
        val token0 = resumeToken(100, 1)
        val targetTime = BsonTimestamp(105, 1)
        val failure = IllegalStateException("simulated cursor failure")
        val cursor =
            mockk<MongoChangeStreamCursor<ChangeStreamDocument<RawBsonDocument>>>(relaxed = true) {
                every { tryNext() } throws failure
            }

        val fixture =
            createFixture(
                priorToken = token0,
                clusterTime = targetTime,
                cursor = cursor,
            )

        val thrown =
            assertThrows(IllegalStateException::class.java) {
                runBlocking { fixture.reader.run() }
            }
        assertEquals("simulated cursor failure", thrown.message)
        verify(exactly = 1) { cursor.close() }
    }

    private class Fixture(
        val reader: MongoDbCdcPartitionReader,
        val changeStream: ChangeStreamIterable<RawBsonDocument>,
    )

    private fun createFixture(
        priorToken: BsonDocument,
        clusterTime: BsonTimestamp,
        cursor: MongoChangeStreamCursor<ChangeStreamDocument<RawBsonDocument>>,
        onEmit: (NativeRecordPayload) -> Unit = {},
    ): Fixture {
        val streamId =
            StreamIdentifier.from(StreamDescriptor().withNamespace(DB).withName(COLL))
        val stream =
            mockk<Stream>(relaxed = true) {
                every { id } returns streamId
                every { namespace } returns DB
                every { name } returns COLL
                every { schema } returns setOf(EmittedField("_id", MongoDbFieldType.STRING))
            }
        val globalFeed =
            mockk<Global>(relaxed = true) {
                every { streams } returns listOf(stream)
            }
        val priorState: OpaqueStateValue =
            MongoDbCdcState.of(
                    resumeToken = priorToken,
                    schemaEnforced = false,
                    cdcSyncedUntil = null,
                    prior = null,
                )
                .toOpaqueStateValue()
        val streamCheckpoint: OpaqueStateValue =
            Jsons.readTree("""{"status":"COMPLETE","idType":"OBJECT_ID"}""")

        val changeStream = mockk<ChangeStreamIterable<RawBsonDocument>>(relaxed = true)
        every { changeStream.fullDocument(any()) } returns changeStream
        every { changeStream.batchSize(any()) } returns changeStream
        every { changeStream.maxAwaitTime(any(), any()) } returns changeStream
        every { changeStream.comment(any<String>()) } returns changeStream
        every { changeStream.fullDocumentBeforeChange(any()) } returns changeStream
        every { changeStream.resumeAfter(any()) } returns changeStream
        every { changeStream.cursor() } returns cursor

        val helloResponse =
            BsonDocument("\$clusterTime", BsonDocument("clusterTime", clusterTime))
        val adminDb =
            mockk<MongoDatabase> {
                every { runCommand(any<Bson>(), BsonDocument::class.java) } returns helloResponse
            }
        val watchedDb =
            mockk<MongoDatabase> {
                every { watch(any<List<Bson>>(), RawBsonDocument::class.java) } returns changeStream
            }
        val client =
            mockk<MongoClient> {
                every { getDatabase("admin") } returns adminDb
                every { getDatabase(DB) } returns watchedDb
            }
        val config =
            mockk<MongoDbSourceConfiguration>(relaxed = true) {
                every { databases } returns listOf(DB)
                every { schemaEnforced } returns false
                every { invalidCdcCursorPositionBehavior } returns
                    InvalidCdcCursorPositionBehavior.FAIL_SYNC
            }
        val dbLease = mockk<Resource.Acquired>(relaxed = true)
        val socketLease = SocketResource.AcquiredSocket(mockk(relaxed = true))
        val sharedState =
            mockk<MongoDbSharedState>(relaxed = true) {
                every { configuration } returns config
                every { this@mockk.client } returns client
                every { supportsPreImages } returns false
                every { tryAcquireResourcesForReader(any()) } returns
                    mapOf(
                        ResourceType.RESOURCE_DB_CONNECTION to dbLease,
                        ResourceType.RESOURCE_OUTPUT_SOCKET to socketLease,
                    )
            }
        val recordConsumer =
            mockk<FeedBootstrap<Global>.ProtoEfficientStreamRecordConsumer>(relaxed = true) {
                every { accept(any(), any()) } answers {
                    onEmit(firstArg())
                }
            }
        val bootstrap =
            mockk<GlobalFeedBootstrap>(relaxed = true) {
                every { feed } returns globalFeed
                every { currentState } returns priorState
                every { currentState(stream) } returns streamCheckpoint
                every { dataChannelMedium } returns DataChannelMedium.SOCKET
                every { dataChannelFormat } returns DataChannelFormat.PROTOBUF
                every { clock } returns Clock.systemUTC()
                every { bufferByteSizeThresholdForFlush } returns 1024
                every { outputConsumer } returns mockk(relaxed = true)
                every { streamProtoRecordConsumers(any()) } returns mapOf(streamId to recordConsumer)
            }

        val reader = MongoDbCdcPartitionReader(sharedState, bootstrap)
        assertEquals(
            PartitionReader.TryAcquireResourcesStatus.READY_TO_RUN,
            reader.tryAcquireResources(),
        )
        return Fixture(reader, changeStream)
    }

    private fun insertEvent(
        token: BsonDocument,
        clusterTime: BsonTimestamp,
        id: String,
    ): ChangeStreamDocument<RawBsonDocument> {
        val raw = RawBsonDocument.parse("""{"_id": "$id", "value": "v"}""")
        return mockk(relaxed = true) {
            every { resumeToken } returns token
            every { this@mockk.clusterTime } returns clusterTime
            every { namespace } returns MongoNamespace(DB, COLL)
            every { operationType } returns OperationType.INSERT
            every { fullDocument } returns raw
            every { fullDocumentBeforeChange } returns null
            every { documentKey } returns null
            every { updateDescription } returns null
        }
    }

    private fun resumeToken(seconds: Int, increment: Int): BsonDocument {
        val bytes =
            ByteBuffer.allocate(9)
                .put(0x82.toByte())
                .putInt(seconds)
                .putInt(increment)
                .array()
        val hex = bytes.joinToString("") { "%02x".format(it) }
        return BsonDocument("_data", BsonString(hex))
    }

    companion object {
        private const val DB = "test_db"
        private const val COLL = "items"
    }
}
