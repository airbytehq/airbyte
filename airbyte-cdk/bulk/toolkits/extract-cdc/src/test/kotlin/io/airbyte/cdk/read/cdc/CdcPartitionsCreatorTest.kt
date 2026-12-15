/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.read.cdc

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.discover.StringFieldType
import io.airbyte.cdk.discover.TestMetaFieldDecorator
import io.airbyte.cdk.read.ConcurrencyResource
import io.airbyte.cdk.read.ConfiguredSyncMode
import io.airbyte.cdk.read.Global
import io.airbyte.cdk.read.GlobalFeedBootstrap
import io.airbyte.cdk.read.PartitionReader
import io.airbyte.cdk.read.ResourceAcquirer
import io.airbyte.cdk.read.Stream
import io.airbyte.cdk.util.Jsons
import io.airbyte.protocol.models.v0.StreamDescriptor
import io.mockk.Runs
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import io.mockk.just
import io.mockk.verify
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

data class CreatorPosition(val value: Long) : PartiallyOrdered<CreatorPosition> {
    override fun compareTo(other: CreatorPosition): Int? = value.compareTo(other.value)
}

/** These unit tests play out the scenarios possible in [CdcPartitionsCreator.run]. */
@ExtendWith(MockKExtension::class)
class CdcPartitionsCreatorTest {

    @MockK lateinit var concurrencyResource: ConcurrencyResource

    @MockK lateinit var creatorOps: CdcPartitionsCreatorDebeziumOperations<CreatorPosition>

    @MockK lateinit var readerOps: CdcPartitionReaderDebeziumOperations<CreatorPosition>

    @MockK lateinit var globalFeedBootstrap: GlobalFeedBootstrap

    val stream =
        Stream(
            id = StreamIdentifier.from(StreamDescriptor().withName("test")),
            schema =
                setOf(EmittedField("test", StringFieldType), TestMetaFieldDecorator.GlobalCursor),
            configuredSyncMode = ConfiguredSyncMode.INCREMENTAL,
            configuredPrimaryKey = null,
            configuredCursor = TestMetaFieldDecorator.GlobalCursor,
        )
    val streams = listOf(stream)
    val global = Global(streams)

    val lowerBoundReference = AtomicReference<CreatorPosition>(null)
    val upperBoundReference = AtomicReference<CreatorPosition>(null)
    val reset = AtomicReference<String?>(null)

    val creator: CdcPartitionsCreator<CreatorPosition>
        get() =
            CdcPartitionsCreator(
                concurrencyResource,
                ResourceAcquirer(listOf()),
                globalFeedBootstrap,
                creatorOps,
                readerOps,
                lowerBoundReference,
                upperBoundReference,
                reset,
            )

    val syntheticOffset = DebeziumOffset(mapOf(Jsons.objectNode() to Jsons.objectNode()))
    val incumbentOffset = DebeziumOffset(mapOf(Jsons.objectNode() to Jsons.objectNode()))

    @BeforeEach
    fun setup() {
        every { globalFeedBootstrap.feed } returns global
        every { globalFeedBootstrap.feeds } returns listOf(global, stream)
        every { globalFeedBootstrap.streamRecordConsumers() } returns emptyMap()
        every { creatorOps.position(syntheticOffset) } returns CreatorPosition(123L)
        every { creatorOps.position(incumbentOffset) } returns CreatorPosition(123L)
        every { creatorOps.runStartup(any()) } just Runs
        every { creatorOps.generateColdStartOffset() } returns syntheticOffset
        every { creatorOps.generateColdStartProperties(streams) } returns emptyMap()
        every { creatorOps.generateWarmStartProperties(streams) } returns emptyMap()
    }

    @Test
    fun testCreateWithSyntheticOffset() {
        every { globalFeedBootstrap.currentState } returns null
        every { globalFeedBootstrap.currentState(stream) } returns null
        val syntheticOffset = DebeziumOffset(mapOf(Jsons.nullNode() to Jsons.nullNode()))
        every { creatorOps.position(syntheticOffset) } returns CreatorPosition(123L)
        every { creatorOps.generateColdStartOffset() } returns syntheticOffset
        upperBoundReference.set(null)
        val readers: List<PartitionReader> = runBlocking { creator.run() }
        Assertions.assertEquals(1, readers.size)
        val reader = readers.first() as CdcPartitionReader<*>
        Assertions.assertEquals(CreatorPosition(123L), reader.upperBound)
        Assertions.assertEquals(syntheticOffset, reader.startingOffset)
    }

    @Test
    fun testCreateWithDeserializedOffset() {
        every { globalFeedBootstrap.currentState } returns Jsons.objectNode()
        every { globalFeedBootstrap.currentState(stream) } returns Jsons.objectNode()
        val deserializedState =
            ValidDebeziumWarmStartState(offset = incumbentOffset, schemaHistory = null)
        every { creatorOps.deserializeState(Jsons.objectNode()) } returns deserializedState
        upperBoundReference.set(CreatorPosition(1_000_000L))
        val readers: List<PartitionReader> = runBlocking { creator.run() }
        Assertions.assertEquals(1, readers.size)
        val reader = readers.first() as CdcPartitionReader<*>
        Assertions.assertEquals(CreatorPosition(1_000_000L), reader.upperBound)
        Assertions.assertEquals(deserializedState.offset, reader.startingOffset)
    }

    @Test
    fun testCreateNothing() {
        every { globalFeedBootstrap.currentState } returns Jsons.objectNode()
        every { globalFeedBootstrap.currentState(stream) } returns Jsons.objectNode()
        val deserializedState =
            ValidDebeziumWarmStartState(offset = incumbentOffset, schemaHistory = null)
        every { creatorOps.deserializeState(Jsons.objectNode()) } returns deserializedState
        upperBoundReference.set(CreatorPosition(1L))
        val readers: List<PartitionReader> = runBlocking { creator.run() }
        Assertions.assertEquals(emptyList<PartitionReader>(), readers)
    }

    @Test
    fun testCreateWithFailedValidation() {
        every { globalFeedBootstrap.currentState } returns Jsons.objectNode()
        every { globalFeedBootstrap.currentState(stream) } returns Jsons.objectNode()
        every { creatorOps.deserializeState(Jsons.objectNode()) } returns
            AbortDebeziumWarmStartState("boom")
        assertThrows(ConfigErrorException::class.java) { runBlocking { creator.run() } }
    }

    // Verifies that ResetDebeziumWarmStartState triggers a synthetic snapshot
    @Test
    fun testCreateWithResetState() {
        every { globalFeedBootstrap.currentState } returns Jsons.objectNode()
        every { globalFeedBootstrap.currentState(stream) } returns Jsons.objectNode()
        every { globalFeedBootstrap.resetAll() } returns Unit
        every { creatorOps.deserializeState(Jsons.objectNode()) } returns
            ResetDebeziumWarmStartState(
                "Saved offset no longer present on the server, auto-resetting",
            )
        upperBoundReference.set(null)

        val readers: List<PartitionReader> = runBlocking { creator.run() }

        // Should return a synthetic partition reader
        Assertions.assertEquals(1, readers.size)
        val reader = readers.first() as CdcPartitionReader<*>
        Assertions.assertTrue(reader.isInputStateSynthetic)
        Assertions.assertEquals(syntheticOffset, reader.startingOffset)
        // resetReason should be set
        Assertions.assertEquals(
            "Saved offset no longer present on the server, auto-resetting",
            reset.get(),
        )
    }

    // Verifies that the round following a reset neither throws nor starts Debezium again: the
    // global feed completes, which lets the stream feeds snapshot in the same READ.
    @Test
    fun testCreateAfterResetState() {
        // Round 1: the incumbent state is invalid and gets reset.
        every { globalFeedBootstrap.currentState } returns Jsons.objectNode()
        every { globalFeedBootstrap.currentState(stream) } returns Jsons.objectNode()
        every { globalFeedBootstrap.resetAll() } returns Unit
        every { creatorOps.deserializeState(Jsons.objectNode()) } returns
            ResetDebeziumWarmStartState("Saved offset no longer present on the server")
        upperBoundReference.set(null)
        val readersInRound1: List<PartitionReader> = runBlocking { creator.run() }
        Assertions.assertEquals(1, readersInRound1.size)
        verify(exactly = 1) { globalFeedBootstrap.resetAll() }
        Assertions.assertNotNull(reset.get())

        // Round 2: the synthetic-offset reader of round 1 has checkpointed a valid state at the
        // target position, and the stream states are null since the reset.
        val postResetState = Jsons.objectNode().put("post", "reset")
        every { globalFeedBootstrap.currentState } returns postResetState
        every { globalFeedBootstrap.currentState(stream) } returns null
        every { creatorOps.deserializeState(postResetState) } returns
            ValidDebeziumWarmStartState(offset = incumbentOffset, schemaHistory = null)
        every { creatorOps.generateWarmStartProperties(emptyList()) } returns emptyMap()
        val readersInRound2: List<PartitionReader> = runBlocking { creator.run() }
        Assertions.assertEquals(emptyList<PartitionReader>(), readersInRound2)
        // The state is reset once, not once per round.
        verify(exactly = 1) { globalFeedBootstrap.resetAll() }
    }
}
