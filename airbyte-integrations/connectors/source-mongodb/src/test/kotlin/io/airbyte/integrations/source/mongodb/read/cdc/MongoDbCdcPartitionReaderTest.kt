/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mongodb.read.cdc

import com.mongodb.MongoNamespace
import com.mongodb.client.ChangeStreamIterable
import com.mongodb.client.MongoChangeStreamCursor
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.changestream.ChangeStreamDocument
import com.mongodb.client.model.changestream.OperationType
import com.mongodb.client.model.changestream.UpdateDescription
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.bson.BsonDocument
import org.bson.BsonString
import org.bson.BsonTimestamp
import org.bson.RawBsonDocument
import org.bson.conversions.Bson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Pure unit tests for [MongoDbCdcPartitionReader] batch sizing, prefetching, and cancellation. */
class MongoDbCdcPartitionReaderTest {

    @Test
    fun testWarmDrainUsesBoundedBatchSizeAndPrefetchesConcurrently() = runBlocking {
        val emitStarted = CountDownLatch(1)
        val releaseFirstEmit = CountDownLatch(1)
        val secondEventPrefetched = CountDownLatch(1)
        val emittedIds = mutableListOf<String>()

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
                        1 -> {
                            secondEventPrefetched.countDown()
                            event2
                        }
                        else -> null
                    }
                }
                every { resumeToken } returns finalToken
            }

        val fixture =
            createFixture(
                priorToken = token0,
                clusterTime = targetTime,
                cursor = cursor,
                onEmit = { payload ->
                    emittedIds.add(payload.toString())
                    if (emittedIds.size == 1) {
                        emitStarted.countDown()
                        assertTrue(
                            secondEventPrefetched.await(5, TimeUnit.SECONDS),
                            "producer should prefetch the next event while the first is emitting",
                        )
                        releaseFirstEmit.countDown()
                    }
                },
            )

        fixture.reader.run()

        assertTrue(emitStarted.await(1, TimeUnit.SECONDS))
        assertTrue(releaseFirstEmit.await(1, TimeUnit.SECONDS))
        assertEquals(2, emittedIds.size)
        verify(exactly = 1) {
            fixture.changeStream.batchSize(MongoDbCdcPartitionReader.DEFAULT_CDC_BATCH_SIZE)
        }
        val checkpoint = fixture.reader.checkpoint()
        assertEquals(2L, checkpoint.numRecords)
        val savedState = MongoDbCdcState.fromOpaqueStateValue(checkpoint.opaqueStateValue)
        assertEquals(finalToken, savedState?.resumeTokenBson())
    }

    @Test
    fun testCursorErrorPropagatesCleanly() {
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

        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking { fixture.reader.run() }
        }
        assertEquals("simulated cursor failure", thrown.message)
        verify(atLeast = 1) { cursor.close() }
    }

    @Test
    fun testByteBudgetBackpressuresProducerUntilConsumerEmits() = runBlocking {
        val emit1Entered = CountDownLatch(1)
        val releaseEmit1 = CountDownLatch(1)
        val poll2Entered = CountDownLatch(1)
        val poll3Entered = CountDownLatch(1)

        val token0 = resumeToken(100, 1)
        val targetTime = BsonTimestamp(105, 1)
        val finalToken = resumeToken(105, 1)

        val largeValue = "x".repeat(220)
        val event1 = insertEvent(resumeToken(101, 1), BsonTimestamp(101, 1), "doc-1", largeValue)
        val event2 = insertEvent(resumeToken(102, 1), BsonTimestamp(102, 1), "doc-2", largeValue)
        val event3 = insertEvent(resumeToken(103, 1), BsonTimestamp(103, 1), "doc-3", largeValue)
        val singleEventBytes = event1.fullDocument!!.byteBuffer.remaining()

        val pollCount = AtomicInteger(0)
        val cursor =
            mockk<MongoChangeStreamCursor<ChangeStreamDocument<RawBsonDocument>>>(relaxed = true) {
                every { tryNext() } answers {
                    when (pollCount.getAndIncrement()) {
                        0 -> event1
                        1 -> {
                            poll2Entered.countDown()
                            event2
                        }
                        2 -> {
                            poll3Entered.countDown()
                            event3
                        }
                        else -> null
                    }
                }
                every { resumeToken } returns finalToken
            }

        var emitted = 0
        val fixture =
            createFixture(
                priorToken = token0,
                clusterTime = targetTime,
                cursor = cursor,
                // Budget fits one event in flight; event 2 must wait until event 1 finishes.
                prefetchMaxBytes = singleEventBytes + 10,
                onEmit = {
                    if (++emitted == 1) {
                        emit1Entered.countDown()
                        assertTrue(poll2Entered.await(5, TimeUnit.SECONDS))
                        // Producer should block in byte-budget acquire before polling event 3.
                        assertEquals(false, poll3Entered.await(150, TimeUnit.MILLISECONDS))
                        releaseEmit1.countDown()
                    }
                },
            )

        fixture.reader.run()

        assertTrue(emit1Entered.await(1, TimeUnit.SECONDS))
        assertTrue(releaseEmit1.await(1, TimeUnit.SECONDS))
        assertTrue(poll3Entered.await(1, TimeUnit.SECONDS))
        assertEquals(3, emitted)
        assertEquals(3L, fixture.reader.checkpoint().numRecords)
    }

    @Test
    fun testByteBudgetCountsUpdateDescriptionAndDocumentKeyWhenFullDocumentIsNull() = runBlocking {
        val emit1Entered = CountDownLatch(1)
        val releaseEmit1 = CountDownLatch(1)
        val poll2Entered = CountDownLatch(1)
        val poll3Entered = CountDownLatch(1)

        val token0 = resumeToken(100, 1)
        val targetTime = BsonTimestamp(105, 1)
        val finalToken = resumeToken(105, 1)

        val largeValue = "x".repeat(220)
        val event1 = nullPostImageUpdateEvent(resumeToken(101, 1), BsonTimestamp(101, 1), "doc-1", largeValue)
        val event2 = nullPostImageUpdateEvent(resumeToken(102, 1), BsonTimestamp(102, 1), "doc-2", largeValue)
        val event3 = nullPostImageUpdateEvent(resumeToken(103, 1), BsonTimestamp(103, 1), "doc-3", largeValue)

        val pollCount = AtomicInteger(0)
        val cursor =
            mockk<MongoChangeStreamCursor<ChangeStreamDocument<RawBsonDocument>>>(relaxed = true) {
                every { tryNext() } answers {
                    when (pollCount.getAndIncrement()) {
                        0 -> event1
                        1 -> {
                            poll2Entered.countDown()
                            event2
                        }
                        2 -> {
                            poll3Entered.countDown()
                            event3
                        }
                        else -> null
                    }
                }
                every { resumeToken } returns finalToken
            }

        var emitted = 0
        val fixture =
            createFixture(
                priorToken = token0,
                clusterTime = targetTime,
                cursor = cursor,
                // Fits one ~250-byte updateDescription + documentKey, but not two.
                prefetchMaxBytes = 300,
                onEmit = {
                    if (++emitted == 1) {
                        emit1Entered.countDown()
                        assertTrue(poll2Entered.await(5, TimeUnit.SECONDS))
                        assertEquals(false, poll3Entered.await(150, TimeUnit.MILLISECONDS))
                        releaseEmit1.countDown()
                    }
                },
            )

        fixture.reader.run()

        assertTrue(emit1Entered.await(1, TimeUnit.SECONDS))
        assertTrue(releaseEmit1.await(1, TimeUnit.SECONDS))
        assertTrue(poll3Entered.await(1, TimeUnit.SECONDS))
        assertEquals(3, emitted)
        assertEquals(3L, fixture.reader.checkpoint().numRecords)
    }

    @Test
    fun testCheckpointDoesNotAdvancePastUnemittedPrefetchedEvents() = runBlocking {
        val emit2Started = CountDownLatch(1)
        val releaseEmit2 = CountDownLatch(1)
        val event3Prefetched = CountDownLatch(1)

        val token0 = resumeToken(100, 1)
        val token1 = resumeToken(101, 1)
        val token2 = resumeToken(102, 1)
        val token3 = resumeToken(103, 1)
        val targetTime = BsonTimestamp(105, 1)

        val event1 = insertEvent(token1, BsonTimestamp(101, 1), "doc-1")
        val event2 = insertEvent(token2, BsonTimestamp(102, 1), "doc-2")
        val event3 = insertEvent(token3, BsonTimestamp(103, 1), "doc-3")

        val pollCount = AtomicInteger(0)
        val cursor =
            mockk<MongoChangeStreamCursor<ChangeStreamDocument<RawBsonDocument>>>(relaxed = true) {
                every { tryNext() } answers {
                    when (pollCount.getAndIncrement()) {
                        0 -> event1
                        1 -> event2
                        2 -> {
                            event3Prefetched.countDown()
                            event3
                        }
                        else -> {
                            try {
                                Thread.sleep(5_000)
                            } catch (_: InterruptedException) {
                                // Expected on cancellation.
                            }
                            null
                        }
                    }
                }
                every { resumeToken } returns token3
            }

        var emitCount = 0
        val fixture =
            createFixture(
                priorToken = token0,
                clusterTime = targetTime,
                cursor = cursor,
                onEmit = {
                    if (++emitCount == 2) {
                        emit2Started.countDown()
                        releaseEmit2.await(5, TimeUnit.SECONDS)
                        throw CancellationException("cancelled before event 2 finished emitting")
                    }
                },
            )

        val job = launch(Dispatchers.Default) { fixture.reader.run() }

        assertTrue(emit2Started.await(5, TimeUnit.SECONDS))
        assertTrue(
            event3Prefetched.await(5, TimeUnit.SECONDS),
            "event 3 should be prefetched while event 2 is paused in emit",
        )

        // Mid-emission of event 2 (with event 3 already prefetched), checkpoint must still be event 1.
        val midCheckpoint = fixture.reader.checkpoint()
        assertEquals(1L, midCheckpoint.numRecords)
        assertEquals(
            token1,
            MongoDbCdcState.fromOpaqueStateValue(midCheckpoint.opaqueStateValue)?.resumeTokenBson(),
        )

        // Cancel before event 2 completes; checkpoint must remain at event 1.
        job.cancel()
        releaseEmit2.countDown()
        job.join()

        val cancelledCheckpoint = fixture.reader.checkpoint()
        assertEquals(1L, cancelledCheckpoint.numRecords)
        assertEquals(
            token1,
            MongoDbCdcState.fromOpaqueStateValue(cancelledCheckpoint.opaqueStateValue)
                ?.resumeTokenBson(),
        )
    }

    @Test
    fun testCancellationClosesCursorAndUnblocksProducer() = runBlocking {
        val token0 = resumeToken(100, 1)
        val targetTime = BsonTimestamp(105, 1)
        val tryNextEntered = CountDownLatch(1)
        val producerInterrupted = CountDownLatch(1)
        val cursorClosed = CountDownLatch(1)

        val cursor =
            mockk<MongoChangeStreamCursor<ChangeStreamDocument<RawBsonDocument>>>(relaxed = true) {
                every { tryNext() } answers {
                    tryNextEntered.countDown()
                    try {
                        CountDownLatch(1).await(30, TimeUnit.SECONDS)
                    } catch (e: InterruptedException) {
                        producerInterrupted.countDown()
                        throw e
                    }
                    null
                }
                every { close() } answers { cursorClosed.countDown() }
            }

        val fixture =
            createFixture(
                priorToken = token0,
                clusterTime = targetTime,
                cursor = cursor,
            )

        val job = launch(Dispatchers.Default) { fixture.reader.run() }
        assertTrue(tryNextEntered.await(5, TimeUnit.SECONDS))
        job.cancelAndJoin()

        assertTrue(
            producerInterrupted.await(1, TimeUnit.SECONDS),
            "cancellation should interrupt blocking cursor.tryNext()",
        )
        assertTrue(cursorClosed.await(1, TimeUnit.SECONDS), "cancellation should close cursor")
        assertTrue(job.isCancelled)
    }

    @Test
    fun testUninterruptibleBlockingReadStillTerminatesWithinTeardownTimeoutOnCancellation() =
        runBlocking {
            val token0 = resumeToken(100, 1)
            val targetTime = BsonTimestamp(105, 1)
            val tryNextEntered = CountDownLatch(1)
            val releaseSocket = CountDownLatch(1)
            val cursorClosed = CountDownLatch(1)

            val cursor =
                mockk<MongoChangeStreamCursor<ChangeStreamDocument<RawBsonDocument>>>(
                    relaxed = true,
                ) {
                    every { tryNext() } answers {
                        tryNextEntered.countDown()
                        // Simulate SocketStream.read() ignoring Thread.interrupt().
                        while (true) {
                            try {
                                releaseSocket.await(10, TimeUnit.SECONDS)
                                break
                            } catch (_: InterruptedException) {
                                // Ignore interrupt like java.net.SocketInputStream.read().
                            }
                        }
                        null
                    }
                    every { close() } answers { cursorClosed.countDown() }
                }

            val fixture =
                createFixture(
                    priorToken = token0,
                    clusterTime = targetTime,
                    cursor = cursor,
                    teardownTimeoutMs = 150L,
                )

            val job = launch(Dispatchers.Default) { fixture.reader.run() }
            assertTrue(tryNextEntered.await(5, TimeUnit.SECONDS))

            // Cancellation must complete promptly despite the uninterruptible blocking read.
            withTimeout(1_500) { job.cancelAndJoin() }
            assertTrue(job.isCancelled)

            // Once the simulated socket eventually returns, the producer still closes the cursor.
            releaseSocket.countDown()
            assertTrue(cursorClosed.await(5, TimeUnit.SECONDS))
        }

    @Test
    fun testEmissionFailurePropagatesWithinTeardownTimeoutWhenProducerIsBlocked() = runBlocking {
        val token0 = resumeToken(100, 1)
        val token1 = resumeToken(101, 1)
        val targetTime = BsonTimestamp(105, 1)
        val secondPollBlocked = CountDownLatch(1)
        val releaseSocket = CountDownLatch(1)
        val cursorClosed = CountDownLatch(1)
        val event1 = insertEvent(token1, BsonTimestamp(101, 1), "doc-1")

        val pollCount = AtomicInteger(0)
        val cursor =
            mockk<MongoChangeStreamCursor<ChangeStreamDocument<RawBsonDocument>>>(relaxed = true) {
                every { tryNext() } answers {
                    if (pollCount.getAndIncrement() == 0) {
                        event1
                    } else {
                        secondPollBlocked.countDown()
                        while (true) {
                            try {
                                releaseSocket.await(10, TimeUnit.SECONDS)
                                break
                            } catch (_: InterruptedException) {
                                // Ignore interrupt like java.net.SocketInputStream.read().
                            }
                        }
                        null
                    }
                }
                every { close() } answers { cursorClosed.countDown() }
            }

        val fixture =
            createFixture(
                priorToken = token0,
                clusterTime = targetTime,
                cursor = cursor,
                teardownTimeoutMs = 150L,
                onEmit = {
                    assertTrue(secondPollBlocked.await(5, TimeUnit.SECONDS))
                    throw IllegalStateException("downstream emit failure")
                },
            )

        val thrown =
            withTimeout(1_500) {
                assertThrows(IllegalStateException::class.java) {
                    runBlocking { fixture.reader.run() }
                }
            }
        assertEquals("downstream emit failure", thrown.message)

        releaseSocket.countDown()
        assertTrue(cursorClosed.await(5, TimeUnit.SECONDS))
    }

    private class Fixture(
        val reader: MongoDbCdcPartitionReader,
        val changeStream: ChangeStreamIterable<RawBsonDocument>,
    )

    private fun createFixture(
        priorToken: BsonDocument,
        clusterTime: BsonTimestamp,
        cursor: MongoChangeStreamCursor<ChangeStreamDocument<RawBsonDocument>>,
        prefetchMaxBytes: Int = MongoDbCdcPartitionReader.PREFETCH_MAX_BYTES,
        teardownTimeoutMs: Long = MongoDbCdcPartitionReader.DEFAULT_TEARDOWN_TIMEOUT_MS,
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

        val reader =
            MongoDbCdcPartitionReader(sharedState, bootstrap, prefetchMaxBytes, teardownTimeoutMs)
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
        payload: String = "v",
    ): ChangeStreamDocument<RawBsonDocument> {
        val raw = RawBsonDocument.parse("""{"_id": "$id", "value": "$payload"}""")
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

    private fun nullPostImageUpdateEvent(
        token: BsonDocument,
        clusterTime: BsonTimestamp,
        id: String,
        updatedValue: String,
    ): ChangeStreamDocument<RawBsonDocument> =
        mockk(relaxed = true) {
            every { resumeToken } returns token
            every { this@mockk.clusterTime } returns clusterTime
            every { namespace } returns MongoNamespace(DB, COLL)
            every { operationType } returns OperationType.UPDATE
            every { fullDocument } returns null
            every { fullDocumentBeforeChange } returns null
            every { documentKey } returns BsonDocument("_id", BsonString(id))
            every { updateDescription } returns
                UpdateDescription(
                    emptyList(),
                    BsonDocument("blob", BsonString(updatedValue)),
                    emptyList(),
                )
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
