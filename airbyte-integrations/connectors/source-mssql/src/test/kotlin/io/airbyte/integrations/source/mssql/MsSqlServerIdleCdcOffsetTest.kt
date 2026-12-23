/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.read.cdc.DebeziumOffset
import io.airbyte.cdk.util.Jsons
import io.debezium.connector.sqlserver.Lsn
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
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
                        it.replicationMethodJson = Cdc()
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
            operations.idleOffsetAdvance(heartbeat, start, Lsn.valueOf(UPPER_LSN)) { from, to ->
                checkedRange = from to to
                true
            }

        assertNotNull(advanced)
        val value = value(advanced!!)
        assertEquals(UPPER_LSN, value["commit_lsn"].asText())
        assertEquals("NULL", value["change_lsn"].asText())
        assertEquals(0, value["event_serial_no"].asInt())
        assertEquals(Lsn.valueOf(SAVED_LSN) to Lsn.valueOf(UPPER_LSN), checkedRange)
        assertEquals(heartbeat.wrapped.keys, advanced.wrapped.keys)
    }

    @Test
    fun advancesColdStartOffsetAndDropsSnapshotKey() {
        val coldStart = offset(SAVED_LSN, snapshot = true, snapshotCompleted = true)

        val advanced =
            operations.idleOffsetAdvance(coldStart, coldStart, Lsn.valueOf(UPPER_LSN), safe)

        assertNotNull(advanced)
        val value = value(advanced!!)
        assertEquals(UPPER_LSN, value["commit_lsn"].asText())
        assertFalse(value.has("snapshot"))
    }

    @Test
    fun keepsOffsetWhenTransactionMayBePartlyRead() {
        val start = offset(SAVED_LSN, changeLsn = CHANGE_LSN, eventSerialNo = 3)

        assertNull(operations.idleOffsetAdvance(start, start, Lsn.valueOf(UPPER_LSN), safe))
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

        assertNull(operations.idleOffsetAdvance(progressed, start, Lsn.valueOf(UPPER_LSN), safe))
    }

    @Test
    fun keepsOffsetWhenUpperBoundIsNotAhead() {
        val start = offset(UPPER_LSN, changeLsn = "NULL")

        assertNull(operations.idleOffsetAdvance(start, start, Lsn.valueOf(UPPER_LSN), safe))
        assertNull(operations.idleOffsetAdvance(start, start, Lsn.valueOf(SAVED_LSN), safe))
    }

    @Test
    fun doesNotQueryWhenAGuardAlreadyFails() {
        val start = offset(SAVED_LSN, changeLsn = CHANGE_LSN)

        operations.idleOffsetAdvance(start, start, Lsn.valueOf(UPPER_LSN)) { _, _ ->
            throw AssertionError("should not query")
        }
    }

    @Test
    fun markFullyReadFlagsNullOrMissingChangeLsn() {
        for (fullyRead in
            listOf(offset(SAVED_LSN, changeLsn = "NULL", eventSerialNo = 0), offset(SAVED_LSN))) {
            assertTrue(value(operations.markFullyRead(fullyRead))["snapshot_completed"].asBoolean())
        }
    }

    @Test
    fun markFullyReadLeavesPartlyReadTransactionAlone() {
        val partlyRead = offset(SAVED_LSN, changeLsn = CHANGE_LSN, eventSerialNo = 3)

        assertEquals(partlyRead, operations.markFullyRead(partlyRead))
    }

    @Test
    fun markFullyReadKeepsSnapshotInProgress() {
        val inProgress = offset(SAVED_LSN, changeLsn = "NULL", snapshotCompleted = false)

        assertEquals(inProgress, operations.markFullyRead(inProgress))
    }

    @Test
    fun safeWhenNoTransactionsAndCaptureInstancesUnchanged() {
        val statements = stubServer()

        assertTrue(operations.isSafeToAdvance(Lsn.valueOf(SAVED_LSN), Lsn.valueOf(UPPER_LSN)))
        statements.forEach { verify { it.queryTimeout = 60 } }
    }

    @Test
    fun notSafeWhenATransactionLiesInBetween() {
        stubServer(hasTransactions = true)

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
        val instances = mapOf(QUIET to MIN_LSN, BUSY to PROGRESSED_LSN)
        stubServer(validated = instances, current = instances)

        assertTrue(operations.isSafeToAdvance(Lsn.valueOf(SAVED_LSN), Lsn.valueOf(UPPER_LSN)))
    }

    @Test
    fun notSafeWithoutValidatedCaptureInstances() {
        operations.validatedStartLsns = emptyMap()

        assertFalse(operations.isSafeToAdvance(Lsn.valueOf(SAVED_LSN), Lsn.valueOf(UPPER_LSN)))
    }

    private fun stubServer(
        hasTransactions: Boolean = false,
        validated: Map<String, String> = mapOf(QUIET to MIN_LSN, BUSY to MIN_LSN),
        current: Map<String, String> = validated,
    ): List<PreparedStatement> {
        operations.validatedStartLsns = validated.mapValues { Lsn.valueOf(it.value) }
        val transactions =
            mockk<ResultSet>(relaxed = true) { every { next() } returns hasTransactions }
        val rows = current.entries.toList()
        var row = -1
        val instances =
            mockk<ResultSet>(relaxed = true) {
                every { next() } answers { ++row < rows.size }
                every { getString("capture_instance") } answers { rows[row].key }
                every { getBytes("start_lsn") } answers { Lsn.valueOf(rows[row].value).binary }
            }
        val transactionsStatement =
            mockk<PreparedStatement>(relaxed = true) {
                every { executeQuery() } returns transactions
            }
        val instancesStatement =
            mockk<PreparedStatement>(relaxed = true) { every { executeQuery() } returns instances }
        val connection =
            mockk<Connection>(relaxed = true) {
                every { prepareStatement(match { it.contains("lsn_time_mapping") }) } returns
                    transactionsStatement
                every { prepareStatement(match { it.contains("fn_cdc_get_min_lsn") }) } returns
                    instancesStatement
            }
        every { jdbcConnectionFactory.get() } returns connection
        return listOf(transactionsStatement, instancesStatement)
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
        const val MIN_LSN = "0000002a:00000100:0001"
        const val SAVED_LSN = "0000002b:00000a30:0003"
        const val PROGRESSED_LSN = "0000002c:00000110:0004"
        const val UPPER_LSN = "0000002d:00000220:0001"
        const val CHANGE_LSN = "0000002b:00000a30:0002"
        const val QUIET = "dbo_quiet"
        const val BUSY = "dbo_busy"
    }
}
