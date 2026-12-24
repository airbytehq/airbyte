/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.util.Jsons
import io.airbyte.protocol.models.v0.StreamDescriptor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class MsSqlServerChangeTrackingStateValueTest {

    private val stream =
        StreamIdentifier.from(StreamDescriptor().withNamespace("dbo").withName("t"))

    private fun state(changeVersion: Long, pkValue: String? = null) =
        MsSqlServerChangeTrackingStateValue(
            changeVersion = changeVersion,
            pkName = pkValue?.let { "id" },
            pkValue = pkValue?.let(Jsons::textNode),
            schema =
                ChangeTrackingSchema(
                    objectId = 1,
                    sideTableId = -2,
                    beginVersion = changeVersion,
                    columns = listOf(ChangeTrackingSchema.Column(3, "id", "int")),
                ),
        )

    @ParameterizedTest
    @ValueSource(longs = [0, 2_147_483_648, 9_007_199_254_740_993, Long.MAX_VALUE])
    fun testRoundTrip(version: Long) {
        for (state in listOf(state(version), state(version, "x"))) {
            val json: String = Jsons.writeValueAsString(state.toOpaqueStateValue())
            assertEquals(version, Jsons.readTree(json)["change_version"].longValue())
            assertEquals(
                state,
                MsSqlServerChangeTrackingStateValue.parse(stream, Jsons.readTree(json)),
            )
        }
        assertFalse(state(version).toOpaqueStateValue().has("pk_name"))
    }

    /** Nothing was read yet. This is not the same as a snapshot which is done. */
    @Test
    fun testStartingState() {
        val starting: MsSqlServerChangeTrackingStateValue = state(5).copy(pkName = "id")
        val json: ObjectNode = starting.toOpaqueStateValue() as ObjectNode
        assertEquals("id", json["pk_name"].asText())
        // A null may be kept or dropped on the way to the platform and back.
        assertFalse(json.has("pk_val"))
        for (saved in listOf(json, json.deepCopy().putNull("pk_val"))) {
            val parsed: MsSqlServerChangeTrackingStateValue =
                MsSqlServerChangeTrackingStateValue.parse(
                    stream,
                    Jsons.readTree(Jsons.writeValueAsString(saved)),
                )!!
            assertEquals(starting, parsed)
            assertNull(parsed.pkValue)
            assertEquals(json, parsed.toOpaqueStateValue())
        }
        // Where the value comes from isn't known.
        assertThrows(ConfigErrorException::class.java) {
            MsSqlServerChangeTrackingStateValue.parse(
                stream,
                state(5, "x").copy(pkName = null).toOpaqueStateValue(),
            )
        }
    }

    @Test
    fun testStatesWithoutACheckpoint() {
        for (state in listOf(null, Jsons.nullNode(), Jsons.objectNode())) {
            assertNull(MsSqlServerChangeTrackingStateValue.parse(stream, state), "$state")
        }
    }

    @ParameterizedTest
    @CsvSource(
        // current, minimum valid, saved, snapshot, valid
        "9, 0, 5, false, true",
        "9, 5, 5, false, true",
        "9, 6, 5, false, false",
        "5, 5, 5, false, true",
        "9, 5, 5, true, true",
        "9223372036854775807, 2147483648, 2147483647, false, false",
        "9223372036854775807, 9007199254740993, 9007199254740992, false, false",
        "9223372036854775807, 9007199254740993, 9007199254740993, false, true",
    )
    fun testValidity(
        current: Long,
        minValid: Long,
        saved: Long,
        isSnapshot: Boolean,
        isValid: Boolean,
    ) {
        val problem: String? = live(current, minValid, saved).findInvalid(state(saved), isSnapshot)
        if (isValid) {
            assertNull(problem)
        } else {
            assertEquals(
                "Cannot read the changes of table [dbo].[t] made after version $saved, because " +
                    "they are older than the change retention of 2 DAYS. The minimum valid " +
                    "version is now $minValid.",
                problem,
            )
        }
    }

    @Test
    fun testAlwaysInvalid() {
        assertThrows(ConfigErrorException::class.java) {
            live(current = 4, minValid = 0, begin = 5).findInvalid(state(5), isSnapshot = false)
        }
        assertThrows(ConfigErrorException::class.java) {
            live(current = 9, minValid = 6, begin = 5).findInvalid(state(5), isSnapshot = true)
        }
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        textBlock =
            """
            int               | bigint             | true
            tinyint           | int                | true
            bigint            | int                | false
            int               | decimal(10,0)      | false
            smallmoney        | money              | true
            money             | smallmoney         | false
            money             | decimal(19,4)      | false
            real              | float              | false
            float             | real               | false
            decimal(10,0)     | numeric(12,0)      | true
            decimal(10,0)     | decimal(12,1)      | false
            decimal(10,1)     | decimal(10,0)      | false
            decimal(10,2)     | decimal(9,2)       | true
            decimal(10,2)     | decimal(12,4)      | true
            decimal(10,4)     | decimal(10,2)      | false
            datetime2(3)      | datetime2(7)       | true
            datetime2(7)      | datetime2(3)       | false
            datetime2(3)      | datetimeoffset(7)  | false
            datetime          | datetime2(7)       | false
            time(0)           | time(7)            | true
            varchar(10)       | varchar(11)        | true
            varchar(10)       | varchar(9)         | false
            varchar(10)       | varchar(max)       | true
            varchar(max)      | varchar(8000)      | false
            varchar(10)       | nvarchar(10)       | true
            varchar(10)       | nvarchar(9)        | false
            varchar(max)      | nvarchar(max)      | true
            nvarchar(10)      | varchar(20)        | false
            nvarchar(10)      | nvarchar(9)        | false
            varbinary(10)     | varbinary(20)      | true
            varbinary(10)     | varbinary(9)       | false
            text              | varchar(max)       | true
            text              | nvarchar(max)      | true
            text              | varchar(8000)      | false
            ntext             | nvarchar(max)      | true
            ntext             | nvarchar(4000)     | false
            ntext             | varchar(max)       | false
            image             | varbinary(max)     | true
            image             | varbinary(8000)    | false
            char(5)           | char(8)            | false
            char(5)           | varchar(5)         | false
            varchar(5)        | char(5)            | false
            binary(4)         | binary(8)          | false
            varchar(10)       | hierarchyid        | false
            hierarchyid       | varchar(10)        | false""",
    )
    fun testChangedType(before: String, after: String, isKept: Boolean) {
        val changes: ChangeTrackingSchema.Changes =
            schema(Triple(1, "c", after)).changesSince(schema(Triple(1, "c", before)))
        val expected = listOf("column 'c' was changed from $before to $after")
        assertEquals(if (isKept) emptyList() else expected, changes.needRefresh)
        assertEquals(if (isKept) expected else emptyList(), changes.others)
    }

    @Test
    fun testChangedColumns() {
        val saved: ChangeTrackingSchema =
            schema(Triple(1, "id", "int"), Triple(2, "a", "int"), Triple(3, "b", "int"))
        fun changes(vararg columns: Triple<Int, String, String>): Pair<String, String> =
            schema(*columns).changesSince(saved).let {
                it.needRefresh.joinToString() to it.others.joinToString()
            }
        val id = Triple(1, "id", "int")
        val a = Triple(2, "a", "int")
        val b = Triple(3, "b", "int")
        assertEquals("" to "", changes(b, id, a))
        assertEquals("" to "column 'a' is not synced any more", changes(id, b))
        assertEquals(
            "column 'c' was added or selected" to "",
            changes(id, a, b, Triple(4, "c", "int")),
        )
        // Dropped and added again.
        assertEquals(
            "column 'b' was added or selected" to "",
            changes(id, a, Triple(4, "b", "int")),
        )
        assertEquals(
            "column 'b' was renamed to 'c'" to "column 'a' is not synced any more",
            changes(id, Triple(3, "c", "int")),
        )
        assertEquals(
            "column 'a' was renamed to 'b', column 'b' was renamed to 'a'" to "",
            changes(id, a.copy(second = "b"), b.copy(second = "a")),
        )
    }

    private fun schema(vararg columns: Triple<Int, String, String>) =
        ChangeTrackingSchema(
            objectId = 1,
            sideTableId = -2,
            beginVersion = 0,
            columns.map { (id, name, type) -> ChangeTrackingSchema.Column(id, name, type) },
        )

    private fun live(current: Long, minValid: Long, begin: Long) =
        MsSqlServerLiveChangeData(
            current,
            0L,
            minValid,
            ChangeTrackedTable(
                objectId = 1,
                sideTableId = -2,
                beginVersion = begin,
                minValidVersion = minValid,
                canSelect = true,
                canViewChanges = true,
                primaryKey = listOf("id"),
            ),
            "[dbo].[t]",
            ChangeTrackingDatabase(
                name = "db",
                userName = "user",
                isReadOnly = false,
                isReadCommittedSnapshotOn = true,
                retention = java.time.Duration.ofDays(2),
                retentionSetting = "2 DAYS",
                isAutoCleanupOn = true,
            ),
        )
}
