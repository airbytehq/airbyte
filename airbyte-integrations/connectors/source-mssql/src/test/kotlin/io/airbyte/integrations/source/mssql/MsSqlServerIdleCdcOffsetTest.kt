/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.read.cdc.DebeziumOffset
import io.airbyte.cdk.read.cdc.ResetDebeziumWarmStartState
import io.airbyte.cdk.util.Jsons
import io.debezium.connector.sqlserver.Lsn
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Statement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MsSqlServerIdleCdcOffsetTest {

    private val jdbcConnectionFactory = mockk<JdbcConnectionFactory>()

    private val operations =
        MsSqlServerDebeziumOperations(
            jdbcConnectionFactory,
            MsSqlServerSourceConfigurationFactory()
                .make(
                    MsSqlServerSourceConfigurationSpecification().also {
                        it.host = "localhost"
                        it.port = 1433
                        it.database = "testdb"
                        it.username = "sa"
                        it.password = "Password123!"
                        it.encryptionJson =
                            MsSqlServerEncryptionRequiredTrustServerCertificateConfigurationSpecification
                        it.replicationMethodJson =
                            Cdc().also { cdc ->
                                cdc.invalidCdcCursorPositionBehavior = "Re-sync data"
                            }
                    },
                ),
        )

    private val safe: (Lsn, Lsn) -> Boolean = { _, _ -> true }

    @Test
    fun advancesHeartbeatOffsetToUpperBound() {
        val start = offset(SAVED_LSN, changeLsn = CHANGE_LSN, eventSerialNo = 3)
        val heartbeat = offset(SAVED_LSN, changeLsn = "NULL", eventSerialNo = 0)
        var checkedRange: Pair<Lsn, Lsn>? = null

        val advanced =
            operations.idleOffsetAdvance(heartbeat, start, Lsn.valueOf(UPPER_LSN)) { after, upTo ->
                checkedRange = after to upTo
                true
            }

        assertNotNull(advanced)
        val value = value(advanced!!)
        assertEquals(UPPER_LSN, value["commit_lsn"].asText())
        assertEquals("NULL", value["change_lsn"].asText())
        assertEquals(0, value["event_serial_no"].asInt())
        assertTrue(value["snapshot_completed"].asBoolean())
        assertEquals(Lsn.valueOf(SAVED_LSN) to Lsn.valueOf(UPPER_LSN), checkedRange)
        assertEquals(heartbeat.wrapped.keys, advanced.wrapped.keys)
    }

    @Test
    fun advancesColdStartOffsetAndDropsSnapshotKey() {
        val coldStart = offset(SAVED_LSN, snapshot = true, snapshotCompleted = true)

        val advanced =
            operations.idleOffsetAdvance(
                coldStart,
                coldStart,
                Lsn.valueOf(UPPER_LSN),
                safe,
            )

        assertNotNull(advanced)
        val value = value(advanced!!)
        assertEquals(UPPER_LSN, value["commit_lsn"].asText())
        assertFalse(value.has("snapshot"))
        assertTrue(value["snapshot_completed"].asBoolean())
    }

    @Test
    fun keepsOffsetWhenTransactionMayBePartlyRead() {
        val start = offset(SAVED_LSN, changeLsn = CHANGE_LSN, eventSerialNo = 3)

        assertNull(
            operations.idleOffsetAdvance(start, start, Lsn.valueOf(UPPER_LSN), safe),
        )
    }

    @Test
    fun keepsOffsetWhenServerDoesNotConfirmItIsSafe() {
        val start = offset(SAVED_LSN, changeLsn = "NULL")

        assertNull(
            operations.idleOffsetAdvance(start, start, Lsn.valueOf(UPPER_LSN)) { _, _ -> false },
        )
    }

    @Test
    fun keepsOffsetWhenDebeziumProgressed() {
        val start = offset(SAVED_LSN, changeLsn = "NULL")
        val progressed = offset(PROGRESSED_LSN, changeLsn = "NULL")

        assertNull(
            operations.idleOffsetAdvance(
                progressed,
                start,
                Lsn.valueOf(UPPER_LSN),
                safe,
            ),
        )
    }

    @Test
    fun keepsOffsetWhenUpperBoundIsNotAhead() {
        val start = offset(UPPER_LSN, changeLsn = "NULL")

        assertNull(
            operations.idleOffsetAdvance(start, start, Lsn.valueOf(UPPER_LSN), safe),
        )
        assertNull(
            operations.idleOffsetAdvance(start, start, Lsn.valueOf(SAVED_LSN), safe),
        )
    }

    @Test
    fun doesNotQueryWhenAGuardAlreadyFails() {
        val start = offset(SAVED_LSN, changeLsn = CHANGE_LSN)

        operations.idleOffsetAdvance(start, start, Lsn.valueOf(UPPER_LSN)) { _, _ ->
            throw AssertionError("should not query")
        }
    }

    @Test
    fun keepSnapshotCompletedRestoresFlagWhileLsnUnmoved() {
        val start = offset(UPPER_LSN, changeLsn = "NULL", snapshotCompleted = true)
        val heartbeat = offset(UPPER_LSN, changeLsn = "NULL")

        val kept = operations.keepSnapshotCompleted(heartbeat, start)

        assertTrue(value(kept)["snapshot_completed"].asBoolean())
    }

    @Test
    fun keepSnapshotCompletedLeavesProgressedOffsetAlone() {
        val start = offset(SAVED_LSN, changeLsn = "NULL", snapshotCompleted = true)
        val progressed = offset(PROGRESSED_LSN, changeLsn = CHANGE_LSN)

        assertEquals(progressed, operations.keepSnapshotCompleted(progressed, start))
    }

    @Test
    fun keepSnapshotCompletedIgnoresStartWithoutFlag() {
        val start = offset(SAVED_LSN, changeLsn = CHANGE_LSN)

        assertEquals(start, operations.keepSnapshotCompleted(start, start))
        assertEquals(start, operations.keepSnapshotCompleted(start, null))
    }

    @Test
    fun safeWhenNoTransactionsAndCaptureInstancesUnchanged() {
        val statements = stubServer(current = mapOf(QUIET to MIN_LSN, BUSY to MIN_LSN))

        assertTrue(operations.isSafeToAdvance(Lsn.valueOf(SAVED_LSN), Lsn.valueOf(UPPER_LSN)))
        statements.forEach { verify { it.queryTimeout = 60 } }
    }

    @Test
    fun notSafeWhenATransactionLiesInBetween() {
        stubServer(hasTransactions = 1)

        assertFalse(operations.isSafeToAdvance(Lsn.valueOf(SAVED_LSN), Lsn.valueOf(UPPER_LSN)))
    }

    @Test
    fun notSafeWhenMappingNoLongerReachesUpperBound() {
        stubServer(reachesUpperBound = 0)

        assertFalse(operations.isSafeToAdvance(Lsn.valueOf(SAVED_LSN), Lsn.valueOf(UPPER_LSN)))
    }

    @Test
    fun notSafeWhenCleanupMovedOneCaptureInstance() {
        // Cleanup is partway through: one instance moved past the saved offset, the other has not,
        // so the oldest start_lsn still covers it.
        stubServer(current = mapOf(QUIET to MIN_LSN, BUSY to PROGRESSED_LSN))

        assertFalse(operations.isSafeToAdvance(Lsn.valueOf(SAVED_LSN), Lsn.valueOf(UPPER_LSN)))
    }

    @Test
    fun notSafeWhenACaptureInstanceWasDropped() {
        stubServer(current = mapOf(QUIET to MIN_LSN))

        assertFalse(operations.isSafeToAdvance(Lsn.valueOf(SAVED_LSN), Lsn.valueOf(UPPER_LSN)))
    }

    @Test
    fun safeWhenACaptureInstanceWasCreatedAfterTheSavedOffset() {
        // A table added to the connection later: its start_lsn is past the saved offset, but it
        // has not changed since validation.
        stubServer(
            validated = mapOf(QUIET to MIN_LSN, BUSY to PROGRESSED_LSN),
            current = mapOf(QUIET to MIN_LSN, BUSY to PROGRESSED_LSN),
        )

        assertTrue(operations.isSafeToAdvance(Lsn.valueOf(SAVED_LSN), Lsn.valueOf(UPPER_LSN)))
    }

    @Test
    fun notSafeWithoutValidatedCaptureInstances() {
        operations.validatedStartLsns = emptyMap()

        assertFalse(operations.isSafeToAdvance(Lsn.valueOf(SAVED_LSN), Lsn.valueOf(UPPER_LSN)))
    }

    @Test
    fun resetRoundKeepsFlagOfItsOwnSyntheticOffset() {
        // Round 1 started from the saved offset.
        operations.lastLoadedOffset = offset(SAVED_LSN, changeLsn = CHANGE_LSN, eventSerialNo = 3)
        operations.validatedStartLsns = mapOf(QUIET to Lsn.valueOf(MIN_LSN))

        // Round 2: the saved offset no longer validates, so the round resets.
        every { jdbcConnectionFactory.get() } throws RuntimeException("validation failed")
        val warmStart = operations.deserializeState(state(offset(PROGRESSED_LSN)))
        assertTrue(warmStart is ResetDebeziumWarmStartState, "got $warmStart")
        assertNull(operations.lastLoadedOffset)
        assertEquals(emptyMap<String, Lsn>(), operations.validatedStartLsns)

        // The reset starts from a new synthetic offset; Debezium's heartbeat drops the flag.
        stubMaxLsn(UPPER_LSN)
        operations.generateColdStartOffset()
        val heartbeat = offset(UPPER_LSN, changeLsn = "NULL", eventSerialNo = 0)

        val saved: JsonNode =
            operations.serializeState(heartbeat, null)[MsSqlServerDebeziumOperations.MSSQL_STATE][
                MsSqlServerDebeziumOperations.MSSQL_CDC_OFFSET]
        val savedValue = Jsons.readTree(saved.elements().next().textValue())
        assertEquals(UPPER_LSN, savedValue["commit_lsn"].asText())
        assertTrue(savedValue["snapshot_completed"].asBoolean())
    }

    private fun stubServer(
        hasTransactions: Int = 0,
        reachesUpperBound: Int = 1,
        validated: Map<String, String> = mapOf(QUIET to MIN_LSN, BUSY to MIN_LSN),
        current: Map<String, String> = validated,
    ): List<PreparedStatement> {
        operations.validatedStartLsns = validated.mapValues { Lsn.valueOf(it.value) }
        val mapping =
            mockk<ResultSet>(relaxed = true) {
                every { next() } returns true
                every { getInt("has_transactions") } returns hasTransactions
                every { getInt("reaches_upper_bound") } returns reachesUpperBound
            }
        val rows = current.entries.toList()
        var row = -1
        val coverage =
            mockk<ResultSet>(relaxed = true) {
                every { next() } answers { ++row < rows.size }
                every { getString("capture_instance") } answers { rows[row].key }
                every { getBytes("start_lsn") } answers { Lsn.valueOf(rows[row].value).binary }
            }
        val mappingStatement =
            mockk<PreparedStatement>(relaxed = true) { every { executeQuery() } returns mapping }
        val coverageStatement =
            mockk<PreparedStatement>(relaxed = true) { every { executeQuery() } returns coverage }
        val connection =
            mockk<Connection>(relaxed = true) {
                every { prepareStatement(match { it.contains("lsn_time_mapping") }) } returns
                    mappingStatement
                every { prepareStatement(match { it.contains("fn_cdc_get_min_lsn") }) } returns
                    coverageStatement
            }
        every { jdbcConnectionFactory.get() } returns connection
        return listOf(mappingStatement, coverageStatement)
    }

    private fun stubMaxLsn(lsn: String) {
        val resultSet =
            mockk<ResultSet>(relaxed = true) {
                every { next() } returns true
                every { getBytes("max_lsn") } returns Lsn.valueOf(lsn).binary
            }
        val statement =
            mockk<Statement>(relaxed = true) { every { executeQuery(any()) } returns resultSet }
        val connection =
            mockk<Connection>(relaxed = true) { every { createStatement() } returns statement }
        every { jdbcConnectionFactory.get() } returns connection
    }

    private fun state(offset: DebeziumOffset): JsonNode =
        Jsons.objectNode().apply {
            set<JsonNode>(
                MsSqlServerDebeziumOperations.MSSQL_STATE,
                Jsons.objectNode().apply {
                    set<JsonNode>(
                        MsSqlServerDebeziumOperations.MSSQL_CDC_OFFSET,
                        Jsons.objectNode().apply {
                            for ((k, v) in offset.wrapped) {
                                put(Jsons.writeValueAsString(k), Jsons.writeValueAsString(v))
                            }
                        },
                    )
                },
            )
        }

    private fun offset(
        commitLsn: String,
        changeLsn: String? = null,
        eventSerialNo: Int? = null,
        snapshot: Boolean? = null,
        snapshotCompleted: Boolean? = null,
    ): DebeziumOffset {
        val key: JsonNode =
            Jsons.arrayNode()
                .add("testdb")
                .add(Jsons.objectNode().put("server", "testdb").put("database", "testdb"))
        val value: ObjectNode =
            Jsons.objectNode().apply {
                put("commit_lsn", commitLsn)
                changeLsn?.let { put("change_lsn", it) }
                eventSerialNo?.let { put("event_serial_no", it) }
                snapshot?.let { put("snapshot", it) }
                snapshotCompleted?.let { put("snapshot_completed", it) }
            }
        return DebeziumOffset(mapOf(key to value))
    }

    private fun value(offset: DebeziumOffset): ObjectNode =
        offset.wrapped.values.first() as ObjectNode

    companion object {
        const val SAVED_LSN = "0000002b:00000a30:0003"
        const val PROGRESSED_LSN = "0000002c:00000110:0004"
        const val UPPER_LSN = "0000002d:00000220:0001"
        const val CHANGE_LSN = "0000002b:00000a30:0002"
        const val MIN_LSN = "0000002a:00000100:0001"
        const val QUIET = "dbo_quiet"
        const val BUSY = "dbo_busy"
    }
}
