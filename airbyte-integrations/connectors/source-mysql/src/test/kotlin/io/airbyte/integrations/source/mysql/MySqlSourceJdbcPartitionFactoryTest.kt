/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mysql

import com.fasterxml.jackson.databind.node.BinaryNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.ClockFactory
import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.command.OpaqueStateValue
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.discover.MetaField
import io.airbyte.cdk.discover.MetaFieldDecorator
import io.airbyte.cdk.jdbc.BigIntegerFieldType
import io.airbyte.cdk.jdbc.BinaryStreamFieldType
import io.airbyte.cdk.jdbc.DefaultJdbcConstants
import io.airbyte.cdk.jdbc.IntFieldType
import io.airbyte.cdk.jdbc.LocalDateTimeFieldType
import io.airbyte.cdk.jdbc.OffsetDateTimeFieldType
import io.airbyte.cdk.output.BufferingOutputConsumer
import io.airbyte.cdk.output.DataChannelFormat
import io.airbyte.cdk.output.DataChannelMedium
import io.airbyte.cdk.output.sockets.NativeRecordPayload
import io.airbyte.cdk.read.ConcurrencyResource
import io.airbyte.cdk.read.ConfiguredSyncMode
import io.airbyte.cdk.read.DefaultJdbcSharedState
import io.airbyte.cdk.read.ResourceAcquirer
import io.airbyte.cdk.read.SelectQuerier
import io.airbyte.cdk.read.StateManager
import io.airbyte.cdk.read.Stream
import io.airbyte.cdk.read.StreamFeedBootstrap
import io.airbyte.cdk.util.Jsons
import io.airbyte.protocol.models.v0.StreamDescriptor
import io.mockk.mockk
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.Base64
import kotlin.test.assertNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class MySqlSourceJdbcPartitionFactoryTest {
    companion object {
        private val selectQueryGenerator = MySqlSourceOperations()
        private val sharedState = sharedState()
        private val cdcSharedState = sharedState(global = true)
        private val config = mockk<MySqlSourceConfiguration>()

        val mySqlSourceJdbcPartitionFactory =
            MySqlSourceJdbcPartitionFactory(sharedState, selectQueryGenerator, config)
        val mysqlCdcJdbcPartitionFactory =
            MySqlSourceJdbcPartitionFactory(cdcSharedState, selectQueryGenerator, config)

        val fieldId = EmittedField("id", IntFieldType)
        val stream =
            Stream(
                id =
                    StreamIdentifier.from(
                        StreamDescriptor().withNamespace("test").withName("stream1"),
                    ),
                schema = setOf(fieldId),
                configuredSyncMode = ConfiguredSyncMode.INCREMENTAL,
                configuredPrimaryKey = listOf(fieldId),
                configuredCursor = fieldId,
            )
        val timestampFieldId = EmittedField("id2", OffsetDateTimeFieldType)

        val timestampStream =
            Stream(
                id =
                    StreamIdentifier.from(
                        StreamDescriptor().withNamespace("test").withName("stream2"),
                    ),
                schema = setOf(timestampFieldId),
                configuredSyncMode = ConfiguredSyncMode.INCREMENTAL,
                configuredPrimaryKey = listOf(timestampFieldId),
                configuredCursor = timestampFieldId,
            )

        val bigintUnsignedFieldId = EmittedField("id5", BigIntegerFieldType)

        val binaryFieldId = EmittedField("id3", BinaryStreamFieldType)

        val binaryStream =
            Stream(
                id =
                    StreamIdentifier.from(
                        StreamDescriptor().withNamespace("test").withName("stream3"),
                    ),
                schema = setOf(binaryFieldId),
                configuredSyncMode = ConfiguredSyncMode.INCREMENTAL,
                configuredPrimaryKey = listOf(binaryFieldId),
                configuredCursor = binaryFieldId,
            )

        val compositeIdField = EmittedField("id", IntFieldType)
        val compositeSubField = EmittedField("sub", IntFieldType)

        // CDC stream with a composite primary key (id, sub).
        val compositePkStream =
            Stream(
                id =
                    StreamIdentifier.from(
                        StreamDescriptor().withNamespace("test").withName("composite"),
                    ),
                schema = setOf(compositeIdField, compositeSubField),
                configuredSyncMode = ConfiguredSyncMode.INCREMENTAL,
                configuredPrimaryKey = listOf(compositeIdField, compositeSubField),
                configuredCursor = null,
            )

        // Cursor-based stream with a composite primary key (id, sub) and cursor `sub`.
        val compositePkCursorStream =
            Stream(
                id =
                    StreamIdentifier.from(
                        StreamDescriptor().withNamespace("test").withName("composite_cursor"),
                    ),
                schema = setOf(compositeIdField, compositeSubField),
                configuredSyncMode = ConfiguredSyncMode.INCREMENTAL,
                configuredPrimaryKey = listOf(compositeIdField, compositeSubField),
                configuredCursor = compositeSubField,
            )

        val datetimeFieldId = EmittedField("id4", LocalDateTimeFieldType)

        val datetimeStream =
            Stream(
                id =
                    StreamIdentifier.from(
                        StreamDescriptor().withNamespace("test").withName("stream4"),
                    ),
                schema = setOf(datetimeFieldId),
                configuredSyncMode = ConfiguredSyncMode.INCREMENTAL,
                configuredPrimaryKey = listOf(datetimeFieldId),
                configuredCursor = datetimeFieldId,
            )

        private fun sharedState(
            global: Boolean = false,
        ): DefaultJdbcSharedState {

            val configSpec =
                MySqlSourceConfigurationSpecification().apply {
                    host = "localhost"
                    port = 0
                    username = "foo"
                    password = "bar"
                    database = "localhost"
                }
            if (global) {
                configSpec.setIncrementalValue(Cdc())
            } else {
                configSpec.setIncrementalValue(UserDefinedCursor)
            }
            val configFactory = MySqlSourceConfigurationFactory(featureFlags = emptySet())
            val configuration = configFactory.make(configSpec)

            val mockSelectQuerier = mockk<SelectQuerier>()

            return DefaultJdbcSharedState(
                configuration,
                mockSelectQuerier,
                DefaultJdbcConstants(),
                ConcurrencyResource(configuration),
                ResourceAcquirer(emptyList()),
            )
        }

        private fun streamFeedBootstrap(
            stream: Stream,
            incumbentStateValue: OpaqueStateValue? = null,
        ) =
            StreamFeedBootstrap(
                outputConsumer = BufferingOutputConsumer(ClockFactory().fixed()),
                metaFieldDecorator =
                    object : MetaFieldDecorator {
                        override val globalCursor: MetaField? = null
                        override val globalMetaFields: Set<MetaField> = emptySet()

                        override fun decorateRecordData(
                            timestamp: OffsetDateTime,
                            globalStateValue: OpaqueStateValue?,
                            stream: Stream,
                            recordData: ObjectNode,
                        ) {}

                        override fun decorateRecordData(
                            timestamp: OffsetDateTime,
                            globalStateValue: OpaqueStateValue?,
                            stream: Stream,
                            recordData: NativeRecordPayload,
                        ) {
                            // no-op
                        }
                    },
                stateManager =
                    StateManager(initialStreamStates = mapOf(stream to incumbentStateValue)),
                stream,
                DataChannelFormat.JSONL,
                DataChannelMedium.STDIO,
                8192,
                ClockFactory().fixed(),
            )
    }

    @Test
    fun testColdStartWithPkCursorBased() {
        val jdbcPartition = mySqlSourceJdbcPartitionFactory.create(streamFeedBootstrap(stream))
        assertTrue(jdbcPartition is MySqlSourceJdbcSnapshotWithCursorPartition)
    }

    @Test
    fun testColdStartWithPkCdc() {
        val jdbcPartition = mysqlCdcJdbcPartitionFactory.create(streamFeedBootstrap(stream))
        assertTrue(jdbcPartition is MySqlSourceJdbcCdcSnapshotPartition)
    }

    @Test
    fun testColdStartWithoutPk() {
        val streamWithoutPk =
            Stream(
                id =
                    StreamIdentifier.from(
                        StreamDescriptor().withNamespace("test").withName("stream7"),
                    ),
                schema = setOf(fieldId),
                configuredSyncMode = ConfiguredSyncMode.INCREMENTAL,
                configuredPrimaryKey = listOf(),
                configuredCursor = fieldId,
            )
        val jdbcPartition =
            mySqlSourceJdbcPartitionFactory.create(streamFeedBootstrap(streamWithoutPk))
        assertTrue(jdbcPartition is MySqlSourceJdbcNonResumableSnapshotWithCursorPartition)
    }

    @Test
    fun testResumeFromCompletedCursorBasedRead() {
        val incomingStateValue: OpaqueStateValue =
            Jsons.readTree(
                """
                {
                "cursor": "2",
                "version": 2,
                "state_type": "cursor_based",
                "stream_name": "stream1",
                "cursor_field": [
                  "id"
                ],
                "stream_namespace": "test",
                "cursor_record_count": 1 
                } 
                """
                    .trimIndent(),
            )

        val jdbcPartition =
            mySqlSourceJdbcPartitionFactory.create(streamFeedBootstrap(stream, incomingStateValue))
        assertTrue(jdbcPartition is MySqlSourceJdbcCursorIncrementalPartition)
    }

    @ParameterizedTest
    @CsvSource(
        "'2025-09-03T05:23:35', '2025-09-03T05:23:35.000000Z'",
        "'2025-09-03T05:23:35.0', '2025-09-03T05:23:35.000000Z'",
        "'2025-09-03T05:23:35.1', '2025-09-03T05:23:35.100000Z'",
        "'2025-09-03T05:23:35.123', '2025-09-03T05:23:35.123000Z'",
        "'2025-09-03T05:23:35.123456789', '2025-09-03T05:23:35.123456Z'",
        "'2025-09-03T05:23:35.123+00:00', '2025-09-03T05:23:35.123000Z'",
        "'2025-09-03T05:23:35.123+00:00', '2025-09-03T05:23:35.123000Z'",
        "'2025-09-03T05:23:35Z', '2025-09-03T05:23:35.000000Z'",
        "'2025-09-03T05:23:35 Z', '2025-09-03T05:23:35.000000Z'",
        "'2025-09-03T05:23:35.12345 +12:34', '2025-09-03T05:23:35.123450+12:34'",
    )
    fun testResumeFromCompletedCursorBasedReadTimestamp(
        cursorVal: String,
        expectedLowerBound: String,
    ) {
        val incomingStateValue: OpaqueStateValue =
            Jsons.readTree(
                """
              {
                  "cursor": "$cursorVal",
                  "version": 2,
                  "state_type": "cursor_based",
                  "stream_name": "stream2",
                  "cursor_field": [
                    "id2"
                  ],
                  "stream_namespace": "test",
                  "cursor_record_count": 1 
              } 
        """
                    .trimIndent(),
            )

        val jdbcPartition =
            mySqlSourceJdbcPartitionFactory.create(
                streamFeedBootstrap(timestampStream, incomingStateValue),
            )
        assertTrue(jdbcPartition is MySqlSourceJdbcCursorIncrementalPartition)

        assertEquals(
            Jsons.valueToTree(expectedLowerBound),
            (jdbcPartition as MySqlSourceJdbcCursorIncrementalPartition).cursorLowerBound,
        )
    }

    @Test
    fun testResumeFromCompletedCursorBasedReadTimestampWithoutTimezone() {
        val incomingStateValue: OpaqueStateValue =
            Jsons.readTree(
                """
                {
                    "cursor": "2024-11-21T11:59:57.123",
                    "version": 2,
                    "state_type": "cursor_based",
                    "stream_name": "stream4",
                    "cursor_field": [
                      "id4"
                    ],
                    "stream_namespace": "test",
                    "cursor_record_count": 1 
                } 
                """
                    .trimIndent(),
            )

        val jdbcPartition =
            mySqlSourceJdbcPartitionFactory.create(
                streamFeedBootstrap(datetimeStream, incomingStateValue),
            )
        assertTrue(jdbcPartition is MySqlSourceJdbcCursorIncrementalPartition)

        assertEquals(
            Jsons.valueToTree("2024-11-21T11:59:57.123000"),
            (jdbcPartition as MySqlSourceJdbcCursorIncrementalPartition).cursorLowerBound,
        )
    }

    @Test
    fun testBigintUnsignedBoundaries() {
        val opaqueStateValues =
            listOf(
                Jsons.readTree("""{"pk_val": 10}"""),
                Jsons.readTree("""{"pk_val": 20}"""),
                Jsons.readTree("""{"pk_val": 30}"""),
            )

        val result =
            mySqlSourceJdbcPartitionFactory.calculateBoundaries(
                opaqueStateValues,
                BigDecimal("0"),
                BigDecimal("18446744073709551615"),
            )!!

        assertEquals(opaqueStateValues.size, result.size)
        assertEquals(BigDecimal("0"), result.keys.first())
        assertEquals(null, result.values.last())
    }

    @Test
    fun testBigintUnsignedStateValue() {
        val result =
            mySqlSourceJdbcPartitionFactory.stateValueToJsonNode(
                bigintUnsignedFieldId,
                "18446744073709551615",
            )

        assertEquals(BigDecimal("18446744073709551615"), result.decimalValue())
    }

    @Test
    fun testResumeFromCursorBasedReadInitialRead() {
        val incomingStateValue: OpaqueStateValue =
            Jsons.readTree(
                """
                {
                "pk_val": "9063170",
                "pk_name": "id",
                "version": 2,
                "state_type": "primary_key",
                "incremental_state": {}  
                }
                """
                    .trimIndent(),
            )

        val jdbcPartition =
            mySqlSourceJdbcPartitionFactory.create(streamFeedBootstrap(stream, incomingStateValue))

        assertTrue(jdbcPartition is MySqlSourceJdbcSnapshotWithCursorPartition)
    }

    @Test
    fun testResumeFromCdcInitialRead() {
        val incomingStateValue: OpaqueStateValue =
            Jsons.readTree(
                """
                {
                "pk_val": "29999",
                "pk_name": "id",
                "version": 2,
                "state_type": "primary_key",
                "incremental_state": {}
                }
                """
                    .trimIndent(),
            )

        val jdbcPartition =
            mysqlCdcJdbcPartitionFactory.create(streamFeedBootstrap(stream, incomingStateValue))
        assertTrue(jdbcPartition is MySqlSourceJdbcCdcSnapshotPartition)
    }

    @Test
    fun testResumeFromCdcInitialReadComplete() {
        val incomingStateValue: OpaqueStateValue =
            Jsons.readTree(
                """
                {
                "stream_name": "stream1",
                "cursor_field": [],
                "stream_namespace": "test"
                }
                """
                    .trimIndent(),
            )

        val jdbcPartition =
            mysqlCdcJdbcPartitionFactory.create(streamFeedBootstrap(stream, incomingStateValue))
        assertNull(jdbcPartition)
    }

    @Test
    fun testResumeFromCompletedCursorBasedReadBinary() {
        val incomingStateValue: OpaqueStateValue =
            Jsons.readTree(
                """
                {
                    "cursor": "OQAAAAAAAAAAAAAAAAAAAA==",
                    "version": 2,
                    "state_type": "cursor_based",
                    "stream_name": "stream3",
                    "cursor_field": [
                      "id3"
                    ],
                    "stream_namespace": "test",
                    "cursor_record_count": 1 
                } 
                """
                    .trimIndent(),
            )

        val jdbcPartition =
            mySqlSourceJdbcPartitionFactory.create(
                streamFeedBootstrap(binaryStream, incomingStateValue),
            )
        assertTrue(jdbcPartition is MySqlSourceJdbcCursorIncrementalPartition)

        assertEquals(
            Jsons.valueToTree<BinaryNode>(Base64.getDecoder().decode("OQAAAAAAAAAAAAAAAAAAAA==")),
            (jdbcPartition as MySqlSourceJdbcCursorIncrementalPartition).cursorLowerBound,
        )
    }

    // Simulates a table where most PKs are GUID but upper bound is a sentinel marker
    @Test
    fun testUpperBoundWithSentinelValue() {

        val opaqueStateValues =
            listOf(
                Jsons.readTree("""{"pk_val": "550e8400-e29b-41d4-a716-446655440000"}"""),
                Jsons.readTree("""{"pk_val": "660e8400-e29b-41d4-a716-446655440000"}"""),
            )

        // Should fall back to unicodeInterpolatedStrings
        val result =
            mySqlSourceJdbcPartitionFactory.internalCalculateBoundaries(
                opaqueStateValues,
                "00000000-0000-0000-0000-000000000000",
                "TTTSep24Jnls04",
            )

        assertEquals(opaqueStateValues.size + 1, result.size)
    }

    // Simulates a table where the lower bound is not a GUID
    @Test
    fun testLowerBoundNonGuid() {
        val opaqueStateValues =
            listOf(
                Jsons.readTree("""{"pk_val": "550e8400-e29b-41d4-a716-446655440000"}"""),
                Jsons.readTree("""{"pk_val": "660e8400-e29b-41d4-a716-446655440000"}"""),
            )

        // Should fall back to unicodeInterpolatedStrings
        val result =
            mySqlSourceJdbcPartitionFactory.internalCalculateBoundaries(
                opaqueStateValues,
                "NOT-A-GUID",
                "ffffffff-ffff-ffff-ffff-ffffffffffff",
            )

        assertEquals(opaqueStateValues.size + 1, result.size)
    }

    // Simulates a table where there are no PK values in the samples
    @Test
    fun testEmptyStateValues() {
        val result =
            mySqlSourceJdbcPartitionFactory.internalCalculateBoundaries(
                emptyList(),
                "00000000-0000-0000-0000-000000000000",
                "ffffffff-ffff-ffff-ffff-ffffffffffff",
            )

        assertEquals(1, result.size)
    }

    // Concurrent snapshot partitions bound only the FIRST primary key column, so the lower bound
    // is a strict prefix of the checkpoint columns for composite keys. The first partition must
    // still include its lower bound, otherwise every row sharing the minimum first-column value
    // is silently skipped.
    @Test
    fun testCdcSplitPartitionCompositePkFirstPartitionIncludesLowerBound() {
        val partition =
            MySqlSourceJdbcSplittableCdcRfrSnapshotPartition(
                selectQueryGenerator,
                mysqlCdcJdbcPartitionFactory.streamState(streamFeedBootstrap(compositePkStream)),
                primaryKey = listOf(compositeIdField, compositeSubField),
                lowerBound = listOf(Jsons.numberNode(1)),
                upperBound = listOf(Jsons.numberNode(10)),
                isLowerBoundIncluded = true,
            )
        assertEquals(
            "SELECT `id`, `sub` FROM `test`.`composite` WHERE (`id` >= ?) AND (`id` <= ?)",
            partition.nonResumableQuery.sql,
        )
    }

    @Test
    fun testCdcSplitPartitionCompositePkLaterPartitionExcludesLowerBound() {
        val partition =
            MySqlSourceJdbcSplittableCdcRfrSnapshotPartition(
                selectQueryGenerator,
                mysqlCdcJdbcPartitionFactory.streamState(streamFeedBootstrap(compositePkStream)),
                primaryKey = listOf(compositeIdField, compositeSubField),
                lowerBound = listOf(Jsons.numberNode(10)),
                upperBound = listOf(Jsons.numberNode(20)),
                isLowerBoundIncluded = false,
            )
        assertEquals(
            "SELECT `id`, `sub` FROM `test`.`composite` WHERE (`id` > ?) AND (`id` <= ?)",
            partition.nonResumableQuery.sql,
        )
    }

    @Test
    fun testCdcSplitPartitionCompositePkLastPartitionHasNoUpperBound() {
        val partition =
            MySqlSourceJdbcSplittableCdcRfrSnapshotPartition(
                selectQueryGenerator,
                mysqlCdcJdbcPartitionFactory.streamState(streamFeedBootstrap(compositePkStream)),
                primaryKey = listOf(compositeIdField, compositeSubField),
                lowerBound = listOf(Jsons.numberNode(1)),
                upperBound = null,
                isLowerBoundIncluded = true,
            )
        assertEquals(
            "SELECT `id`, `sub` FROM `test`.`composite` WHERE `id` >= ?",
            partition.nonResumableQuery.sql,
        )
    }

    // Single-column primary keys were already correct; make sure they stay that way.
    @Test
    fun testCdcSplitPartitionSingleColumnPkFirstPartitionIncludesLowerBound() {
        val partition =
            MySqlSourceJdbcSplittableCdcRfrSnapshotPartition(
                selectQueryGenerator,
                mysqlCdcJdbcPartitionFactory.streamState(streamFeedBootstrap(stream)),
                primaryKey = listOf(fieldId),
                lowerBound = listOf(Jsons.numberNode(1)),
                upperBound = listOf(Jsons.numberNode(10)),
                isLowerBoundIncluded = true,
            )
        assertEquals(
            "SELECT `id` FROM `test`.`stream1` WHERE (`id` >= ?) AND (`id` <= ?)",
            partition.nonResumableQuery.sql,
        )
    }

    // Full refresh (RFR) split partitions, cursor-based and CDC alike, are
    // MySqlSourceJdbcRfrSnapshotPartition instances. Adjacent splits share their boundary value
    // and the upper bound is inclusive, so only the first split may include its lower bound;
    // otherwise every row of the boundary group is read by two partitions.
    @Test
    fun testRfrSplitPartitionCompositePkFirstPartitionIncludesLowerBound() {
        val partition =
            MySqlSourceJdbcSplittableRfrSnapshotPartition(
                selectQueryGenerator,
                mySqlSourceJdbcPartitionFactory.streamState(streamFeedBootstrap(compositePkStream)),
                primaryKey = listOf(compositeIdField, compositeSubField),
                lowerBound = listOf(Jsons.numberNode(1)),
                upperBound = listOf(Jsons.numberNode(10)),
                isLowerBoundIncluded = true,
            )
        assertEquals(
            "SELECT `id`, `sub` FROM `test`.`composite` WHERE (`id` >= ?) AND (`id` <= ?)",
            partition.nonResumableQuery.sql,
        )
    }

    @Test
    fun testRfrSplitPartitionCompositePkLaterPartitionExcludesLowerBound() {
        val partition =
            MySqlSourceJdbcSplittableRfrSnapshotPartition(
                selectQueryGenerator,
                mySqlSourceJdbcPartitionFactory.streamState(streamFeedBootstrap(compositePkStream)),
                primaryKey = listOf(compositeIdField, compositeSubField),
                lowerBound = listOf(Jsons.numberNode(10)),
                upperBound = listOf(Jsons.numberNode(20)),
                isLowerBoundIncluded = false,
            )
        assertEquals(
            "SELECT `id`, `sub` FROM `test`.`composite` WHERE (`id` > ?) AND (`id` <= ?)",
            partition.nonResumableQuery.sql,
        )
    }

    @Test
    fun testRfrSplitPartitionSingleColumnPkLaterPartitionExcludesLowerBound() {
        val partition =
            MySqlSourceJdbcSplittableRfrSnapshotPartition(
                selectQueryGenerator,
                mySqlSourceJdbcPartitionFactory.streamState(streamFeedBootstrap(stream)),
                primaryKey = listOf(fieldId),
                lowerBound = listOf(Jsons.numberNode(10)),
                upperBound = listOf(Jsons.numberNode(20)),
                isLowerBoundIncluded = false,
            )
        assertEquals(
            "SELECT `id` FROM `test`.`stream1` WHERE (`id` > ?) AND (`id` <= ?)",
            partition.nonResumableQuery.sql,
        )
    }

    // An unsplit RFR partition resuming from a checkpoint keeps its inclusive lower bound.
    @Test
    fun testRfrResumedPartitionDefaultsToInclusiveLowerBound() {
        val partition =
            MySqlSourceJdbcRfrSnapshotPartition(
                selectQueryGenerator,
                mySqlSourceJdbcPartitionFactory.streamState(streamFeedBootstrap(stream)),
                primaryKey = listOf(fieldId),
                lowerBound = listOf(Jsons.numberNode(10)),
                upperBound = listOf(Jsons.numberNode(20)),
            )
        assertEquals(
            "SELECT `id` FROM `test`.`stream1` WHERE (`id` >= ?) AND (`id` <= ?)",
            partition.nonResumableQuery.sql,
        )
    }

    // The cursor-based (non-CDC) initial snapshot uses the same split machinery.
    @Test
    fun testCursorBasedSplitPartitionCompositePkFirstPartitionIncludesLowerBound() {
        val partition =
            MySqlSourceJdbcSplittableSnapshotWithCursorPartition(
                selectQueryGenerator,
                mySqlSourceJdbcPartitionFactory.streamState(
                    streamFeedBootstrap(compositePkCursorStream),
                ),
                primaryKey = listOf(compositeIdField, compositeSubField),
                lowerBound = listOf(Jsons.numberNode(1)),
                upperBound = listOf(Jsons.numberNode(10)),
                cursor = compositeSubField,
                cursorUpperBound = Jsons.numberNode(100),
                isLowerBoundIncluded = true,
            )
        assertEquals(
            "SELECT `id`, `sub` FROM `test`.`composite_cursor` WHERE (`id` >= ?) AND (`id` <= ?)",
            partition.nonResumableQuery.sql,
        )
    }

    // When the lower bound covers every checkpoint column (resuming from a checkpoint), the
    // inclusive comparison applies to the LAST column only, as before.
    @Test
    fun testFullCompositeLowerBoundIsInclusiveOnLastColumnOnly() {
        val partition =
            MySqlSourceJdbcSplittableCdcRfrSnapshotPartition(
                selectQueryGenerator,
                mysqlCdcJdbcPartitionFactory.streamState(streamFeedBootstrap(compositePkStream)),
                primaryKey = listOf(compositeIdField, compositeSubField),
                lowerBound = listOf(Jsons.numberNode(1), Jsons.numberNode(5)),
                upperBound = null,
                isLowerBoundIncluded = true,
            )
        assertEquals(
            "SELECT `id`, `sub` FROM `test`.`composite` " +
                "WHERE (`id` > ?) OR ((`id` = ?) AND (`sub` >= ?))",
            partition.nonResumableQuery.sql,
        )
    }

    @Test
    fun testFullCompositeLowerBoundExclusiveWhenNotIncluded() {
        val partition =
            MySqlSourceJdbcSplittableCdcRfrSnapshotPartition(
                selectQueryGenerator,
                mysqlCdcJdbcPartitionFactory.streamState(streamFeedBootstrap(compositePkStream)),
                primaryKey = listOf(compositeIdField, compositeSubField),
                lowerBound = listOf(Jsons.numberNode(1), Jsons.numberNode(5)),
                upperBound = null,
                isLowerBoundIncluded = false,
            )
        assertEquals(
            "SELECT `id`, `sub` FROM `test`.`composite` " +
                "WHERE (`id` > ?) OR ((`id` = ?) AND (`sub` > ?))",
            partition.nonResumableQuery.sql,
        )
    }

    // Simulates a table where both lower and upper bound are GUIDs
    @Test
    fun testBothBoundsAreGuid() {
        val opaqueStateValues =
            listOf(
                Jsons.readTree("""{"pk_val": "550e8400-e29b-41d4-a716-446655440000"}"""),
                Jsons.readTree("""{"pk_val": "660e8400-e29b-41d4-a716-446655440000"}"""),
            )

        val result =
            mySqlSourceJdbcPartitionFactory.internalCalculateBoundaries(
                opaqueStateValues,
                "00000000-0000-0000-0000-000000000000",
                "ffffffff-ffff-ffff-ffff-ffffffffffff",
            )

        assertEquals(opaqueStateValues.size + 1, result.size)
        // All boundary keys should be valid GUIDs
        result.keys.forEach { key ->
            assertEquals(36, key.length, "Boundary '$key' should be GUID length")
        }
    }
}
