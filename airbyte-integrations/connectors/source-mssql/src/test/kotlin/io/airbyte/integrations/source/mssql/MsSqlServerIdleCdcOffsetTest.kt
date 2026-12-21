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
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MsSqlServerIdleCdcOffsetTest {

    private val operations =
        MsSqlServerDebeziumOperations(
            mockk<JdbcConnectionFactory>(),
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

    private val noTransactions: (Lsn, Lsn) -> Boolean = { _, _ -> false }

    @Test
    fun advancesHeartbeatOffsetToUpperBound() {
        val start = offset(SAVED_LSN, changeLsn = CHANGE_LSN, eventSerialNo = 3)
        val heartbeat = offset(SAVED_LSN, changeLsn = "NULL", eventSerialNo = 0)
        var checkedRange: Pair<Lsn, Lsn>? = null

        val advanced =
            operations.idleOffsetAdvance(heartbeat, start, Lsn.valueOf(UPPER_LSN)) { after, upTo ->
                checkedRange = after to upTo
                false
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
                noTransactions,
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
            operations.idleOffsetAdvance(start, start, Lsn.valueOf(UPPER_LSN), noTransactions),
        )
    }

    @Test
    fun keepsOffsetWhenTransactionsExistBeforeUpperBound() {
        val start = offset(SAVED_LSN, changeLsn = "NULL")

        assertNull(
            operations.idleOffsetAdvance(start, start, Lsn.valueOf(UPPER_LSN)) { _, _ -> true },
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
                noTransactions,
            ),
        )
    }

    @Test
    fun keepsOffsetWhenUpperBoundIsNotAhead() {
        val start = offset(UPPER_LSN, changeLsn = "NULL")

        assertNull(
            operations.idleOffsetAdvance(start, start, Lsn.valueOf(UPPER_LSN), noTransactions),
        )
        assertNull(
            operations.idleOffsetAdvance(start, start, Lsn.valueOf(SAVED_LSN), noTransactions),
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
    }
}
