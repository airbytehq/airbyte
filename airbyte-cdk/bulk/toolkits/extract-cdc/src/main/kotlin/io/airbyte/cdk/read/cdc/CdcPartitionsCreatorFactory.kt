/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.cdk.read.cdc

import io.airbyte.cdk.read.ConcurrencyResource
import io.airbyte.cdk.read.FeedBootstrap
import io.airbyte.cdk.read.GlobalFeedBootstrap
import io.airbyte.cdk.read.PartitionsCreator
import io.airbyte.cdk.read.PartitionsCreatorFactory
import io.airbyte.cdk.read.PartitionsCreatorFactorySupplier
import io.airbyte.cdk.read.ResourceAcquirer
import io.micronaut.core.annotation.Order
import jakarta.inject.Singleton
import java.util.concurrent.atomic.AtomicReference

@Singleton
@Order(10)
/** [PartitionsCreatorFactory] implementation for CDC with Debezium. */
class CdcPartitionsCreatorFactory<T : PartiallyOrdered<T>>(
    val concurrencyResource: ConcurrencyResource,
    val resourceAcquirer: ResourceAcquirer,
    val cdcPartitionsCreatorDbzOps: CdcPartitionsCreatorDebeziumOperations<T>,
    val cdcPartitionReaderDbzOps: CdcPartitionReaderDebeziumOperations<T>,
) : PartitionsCreatorFactory {

    /**
     * [AtomicReference] to a WAL position lower bound value shared by all [CdcPartitionsCreator]s.
     * This value is updated by the [CdcPartitionsCreator] based on the incumbent state and is used
     * to detect stalls.
     */
    private val lowerBoundReference = AtomicReference<T>()

    /**
     * [AtomicReference] to a WAL position upper bound value shared by all [CdcPartitionsCreator]s.
     * This value is set exactly once by the first [CdcPartitionsCreator].
     */
    private val upperBoundReference = AtomicReference<T>()

    /**
     * [AtomicReference] set by the [CdcPartitionsCreator] which resets an invalid incumbent state;
     * when not null, the sync was reset and continues in-process as a cold start.
     */
    private val resetReason = AtomicReference<String?>(null)

    override fun make(feedBootstrap: FeedBootstrap<*>): PartitionsCreator? {
        if (feedBootstrap !is GlobalFeedBootstrap) {
            // Fall through on non-Global streams.
            return null
        }
        return CdcPartitionsCreator(
            concurrencyResource,
            resourceAcquirer,
            feedBootstrap,
            cdcPartitionsCreatorDbzOps,
            cdcPartitionReaderDbzOps,
            lowerBoundReference,
            upperBoundReference,
            resetReason,
        )
    }
}

@Singleton
class CdcPartitionsCreatorFactorySupplier<
    F : CdcPartitionsCreatorFactory<P>,
    P : PartiallyOrdered<P>,
>(val factory: F) : PartitionsCreatorFactorySupplier<F> {
    override fun get(): F = factory
}
