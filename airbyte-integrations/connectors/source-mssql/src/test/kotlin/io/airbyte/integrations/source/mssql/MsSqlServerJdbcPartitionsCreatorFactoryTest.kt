/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import io.airbyte.cdk.ClockFactory
import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.SystemErrorException
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.jdbc.DefaultJdbcConstants
import io.airbyte.cdk.jdbc.IntFieldType
import io.airbyte.cdk.output.BufferingOutputConsumer
import io.airbyte.cdk.output.DataChannelFormat
import io.airbyte.cdk.output.DataChannelMedium
import io.airbyte.cdk.read.ConcurrencyResource
import io.airbyte.cdk.read.ConfiguredSyncMode
import io.airbyte.cdk.read.DefaultJdbcSharedState
import io.airbyte.cdk.read.DefaultJdbcStreamState
import io.airbyte.cdk.read.JdbcConcurrentPartitionsCreator
import io.airbyte.cdk.read.JdbcSequentialPartitionsCreator
import io.airbyte.cdk.read.PartitionsCreatorFactory.TryAcquireResourcesResult
import io.airbyte.cdk.read.ResourceAcquirer
import io.airbyte.cdk.read.StateManager
import io.airbyte.cdk.read.Stream
import io.airbyte.cdk.read.StreamFeedBootstrap
import io.airbyte.protocol.models.v0.StreamDescriptor
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MsSqlServerJdbcPartitionsCreatorFactoryTest {

    private class Fixture(method: IncrementalConfigurationSpecification) {
        private val configuration: MsSqlServerSourceConfiguration =
            MsSqlServerSourceConfigurationFactory()
                .make(
                    MsSqlServerSourceConfigurationSpecification().apply {
                        host = "localhost"
                        port = 1433
                        username = "sa"
                        password = "Password123!"
                        database = "master"
                        concurrency = 1
                        setIncrementalValue(method)
                    },
                )
        val operations = MsSqlSourceOperations({ configuration })
        private val sharedState =
            DefaultJdbcSharedState(
                configuration,
                mockk(),
                DefaultJdbcConstants(),
                ConcurrencyResource(configuration),
                ResourceAcquirer(emptyList()),
            )
        private val partitionFactory =
            MsSqlServerJdbcPartitionFactory(sharedState, operations, configuration, mockk())

        fun factory(mode: String = "concurrent") =
            MsSqlServerJdbcPartitionsCreatorFactory(partitionFactory, mode)

        val streamState: MsSqlServerJdbcStreamState by lazy {
            val id = EmittedField("id", IntFieldType)
            val stream =
                Stream(
                    StreamIdentifier.from(StreamDescriptor().withNamespace("dbo").withName("t")),
                    setOf(id),
                    ConfiguredSyncMode.INCREMENTAL,
                    listOf(id),
                    id,
                )
            val bootstrap =
                StreamFeedBootstrap(
                    BufferingOutputConsumer(ClockFactory().fixed()),
                    operations,
                    StateManager(initialStreamStates = mapOf(stream to null)),
                    stream,
                    DataChannelFormat.JSONL,
                    DataChannelMedium.STDIO,
                    8192,
                    ClockFactory().fixed(),
                )
            MsSqlServerJdbcStreamState(DefaultJdbcStreamState(sharedState, bootstrap))
        }
    }

    /** The first partition of a tracked table needs a connection to be made. */
    @Test
    fun testTakesTurnsWithChangeTracking() {
        val factory = Fixture(ChangeTracking()).factory()
        val first: TryAcquireResourcesResult = factory.tryAcquireResources()
        assertSame(TryAcquireResourcesResult.RetryLater, factory.tryAcquireResources())
        (first as TryAcquireResourcesResult.ReadyToRun).acquired.close()
        assertTrue(factory.tryAcquireResources() is TryAcquireResourcesResult.ReadyToRun)
    }

    @Test
    fun testNeedsNothingWithoutChangeTracking() {
        for (method in listOf(UserDefinedCursor(), Cdc())) {
            val factory = Fixture(method).factory()
            repeat(2) {
                assertSame(
                    TryAcquireResourcesResult.NO_RESOURCES_NEEDED,
                    factory.tryAcquireResources(),
                )
            }
        }
    }

    /** The deletes of an emptied table would be lost. */
    @Test
    fun testSequentialModeIsRefusedForTrackedTables() {
        val fixture = Fixture(ChangeTracking())
        val state =
            MsSqlServerChangeTrackingStateValue(
                changeVersion = 1,
                schema = ChangeTrackingSchema(1, -2, 0, emptyList()),
            )
        val changes =
            MsSqlServerJdbcChangeTrackingPartition(
                fixture.operations,
                fixture.streamState,
                listOf("id"),
                emptySet(),
                state,
                state.copy(changeVersion = 2),
            )
        assertThrows(SystemErrorException::class.java) {
            fixture.factory("sequential").partitionsCreator(changes)
        }
        assertSame(changes, fixture.factory().partitionsCreator(changes).partition)
    }

    @Test
    fun testCreatorsOfOtherPartitions() {
        val fixture = Fixture(UserDefinedCursor())
        val partition =
            MsSqlServerJdbcNonResumableSnapshotPartition(fixture.operations, fixture.streamState)
        assertEquals(
            JdbcSequentialPartitionsCreator::class,
            fixture.factory("sequential").partitionsCreator(partition)::class,
        )
        assertEquals(
            JdbcConcurrentPartitionsCreator::class,
            fixture.factory().partitionsCreator(partition)::class,
        )
    }
}
