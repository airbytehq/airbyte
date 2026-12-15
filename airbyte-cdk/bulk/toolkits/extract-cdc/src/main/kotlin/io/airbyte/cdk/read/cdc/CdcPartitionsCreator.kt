/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.read.cdc

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.read.ConcurrencyResource
import io.airbyte.cdk.read.GlobalFeedBootstrap
import io.airbyte.cdk.read.PartitionReader
import io.airbyte.cdk.read.PartitionsCreator
import io.airbyte.cdk.read.ResourceAcquirer
import io.airbyte.cdk.read.Stream
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.concurrent.atomic.AtomicReference

/** [PartitionsCreator] implementation for CDC with Debezium. */
class CdcPartitionsCreator<T : PartiallyOrdered<T>>(
    val concurrencyResource: ConcurrencyResource,
    val resourceAcquirer: ResourceAcquirer,
    val feedBootstrap: GlobalFeedBootstrap,
    val creatorOps: CdcPartitionsCreatorDebeziumOperations<T>,
    val readerOps: CdcPartitionReaderDebeziumOperations<T>,
    val lowerBoundReference: AtomicReference<T>,
    val upperBoundReference: AtomicReference<T>,
    val resetReason: AtomicReference<String?>,
) : PartitionsCreator {
    private val log = KotlinLogging.logger {}
    private val acquiredThread = AtomicReference<ConcurrencyResource.AcquiredThread>()

    override fun tryAcquireResources(): PartitionsCreator.TryAcquireResourcesStatus {
        val acquiredThread: ConcurrencyResource.AcquiredThread =
            concurrencyResource.tryAcquire()
                ?: return PartitionsCreator.TryAcquireResourcesStatus.RETRY_LATER
        this.acquiredThread.set(acquiredThread)
        return PartitionsCreator.TryAcquireResourcesStatus.READY_TO_RUN
    }

    override fun releaseResources() {
        acquiredThread.getAndSet(null)?.close()
    }

    override suspend fun run(): List<PartitionReader> {
        resetReason.get()?.let { reason: String ->
            // The incumbent CDC state was reset by an earlier round of this same READ, see the
            // ResetDebeziumWarmStartState case below. There is nothing to throw here: by now the
            // state is a valid cold-start state and this round proceeds as any round following a
            // cold start does.
            log.warn {
                "Incumbent CDC state was invalid and has been reset in this sync, reason: $reason. " +
                    "Continuing as a cold start: all streams of the global feed are snapshotted " +
                    "again in this sync. Changes made between the invalid saved position and " +
                    "the current position are lost."
            }
        }
        var allStreams: List<Stream> = feedBootstrap.feed.streams
        val activeStreams: List<Stream> by lazy {
            feedBootstrap.feed.streams.filter { feedBootstrap.currentState(it) != null }
        }
        val syntheticOffset: DebeziumOffset by lazy { creatorOps.generateColdStartOffset() }
        // Ensure that the WAL position upper bound has been computed for this sync.
        val upperBound: T = upperBoundReference.updateAndGet {
            it ?: creatorOps.position(syntheticOffset)
        }
        // Deserialize the incumbent state value, if it exists.
        val warmStartState: DebeziumWarmStartState? =
            feedBootstrap.currentState?.let {
                try {
                    creatorOps.deserializeState(it)
                } catch (e: Exception) {
                    // This catch should be redundant for well-behaved implementations
                    // but is included anyway for safety.
                    AbortDebeziumWarmStartState(e.toString())
                }
            }
        val debeziumProperties: Map<String, String>
        val startingOffset: DebeziumOffset
        val startingSchemaHistory: DebeziumSchemaHistory?
        when (warmStartState) {
            null -> {
                debeziumProperties = creatorOps.generateColdStartProperties(allStreams)
                startingOffset = syntheticOffset
                startingSchemaHistory = null
            }
            is ValidDebeziumWarmStartState -> {
                debeziumProperties = creatorOps.generateWarmStartProperties(activeStreams)
                startingOffset = warmStartState.offset
                startingSchemaHistory = warmStartState.schemaHistory
            }
            is AbortDebeziumWarmStartState -> {
                val e =
                    ConfigErrorException(
                        "Incumbent CDC state is invalid, reason: ${warmStartState.reason}",
                    )
                log.error(e) { "Aborting. ${e.message}." }
                throw e
            }
            is ResetDebeziumWarmStartState -> {
                // The incumbent CDC state value is invalid and the sync needs to be reset.
                // The reset is an in-process cold start: all corresponding feeds are zeroed in the
                // StateManager and a CdcPartitionReader is returned for a cold start with a
                // synthetic offset. This CdcPartitionReader will run, after which a STATE message
                // with the post-reset state is emitted. The next CdcPartitionsCreator then finds a
                // valid state at the target position and returns no partitions, the global feed
                // completes, and the stream feeds, whose states are now null, snapshot the tables
                // in this same READ.
                //
                // This deliberately does not fail the sync with a TransientErrorException to have
                // the next attempt do the snapshot: that relies on the platform committing a STATE
                // message emitted right before a failure, which does not happen in SOCKET mode,
                // where that message never leaves the process and the next attempt starts over
                // from the same invalid state.
                resetReason.set(warmStartState.reason)
                log.warn {
                    "Incumbent CDC state is invalid, reason: ${warmStartState.reason}. " +
                        "Resetting it with a synthetic state at the current position; all " +
                        "streams of the global feed are snapshotted again in this sync. Changes " +
                        "made between the saved position and the current position are lost."
                }
                feedBootstrap.resetAll()
                debeziumProperties = creatorOps.generateColdStartProperties(allStreams)
                startingOffset = syntheticOffset
                startingSchemaHistory = null
            }
        }
        // Optional startup hook
        creatorOps.runStartup(startingOffset)
        // Build and return PartitionReader instance, if applicable.
        val partitionReader =
            CdcPartitionReader(
                resourceAcquirer,
                readerOps,
                upperBound,
                debeziumProperties,
                startingOffset,
                startingSchemaHistory,
                warmStartState !is ValidDebeziumWarmStartState,
                feedBootstrap,
            )
        val lowerBound: T = creatorOps.position(startingOffset)
        val lowerBoundInPreviousRound: T? = lowerBoundReference.getAndSet(lowerBound)
        if (partitionReader.isInputStateSynthetic) {
            // Handle synthetic offset edge-case, which always needs to run.
            // Debezium needs to run to generate the full state, which might include schema history.
            log.info { "Current offset is synthetic." }
            return listOf(partitionReader)
        }
        if (lowerBound.isGreaterOrEqual(upperBound)) {
            // Handle completion due to reaching the WAL position upper bound.
            log.info {
                "Current position '$lowerBound' equals or exceeds target position '$upperBound'."
            }
            return emptyList()
        }
        if (lowerBoundInPreviousRound.isGreaterOrEqual(lowerBound)) {
            // Handle completion due to stalling.
            log.info {
                "Current position '$lowerBound' has not increased in the last round, " +
                    "prior to which is was '$lowerBoundInPreviousRound'."
            }
            return emptyList()
        }
        // Handle common case.
        log.info { "Current position '$lowerBound' does not exceed target position '$upperBound'." }
        return listOf(partitionReader)
    }
}
