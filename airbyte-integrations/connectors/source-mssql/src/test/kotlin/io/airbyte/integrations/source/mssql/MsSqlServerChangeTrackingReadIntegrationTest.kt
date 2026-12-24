/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.ClockFactory
import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.command.CliRunnable
import io.airbyte.cdk.data.CdcOffsetDateTimeCodec
import io.airbyte.cdk.data.LongCodec
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.jdbc.DefaultJdbcConstants
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.jdbc.LongFieldType
import io.airbyte.cdk.output.BufferingOutputConsumer
import io.airbyte.cdk.output.DataChannelFormat
import io.airbyte.cdk.output.DataChannelMedium
import io.airbyte.cdk.output.sockets.toJson
import io.airbyte.cdk.output.sockets.toProtobuf
import io.airbyte.cdk.read.ConcurrencyResource
import io.airbyte.cdk.read.ConfiguredSyncMode
import io.airbyte.cdk.read.DefaultJdbcSharedState
import io.airbyte.cdk.read.JdbcSelectQuerier
import io.airbyte.cdk.read.ResourceAcquirer
import io.airbyte.cdk.read.SelectQuerier
import io.airbyte.cdk.read.SelectQuery
import io.airbyte.cdk.read.StateManager
import io.airbyte.cdk.read.Stream
import io.airbyte.cdk.read.StreamFeedBootstrap
import io.airbyte.cdk.util.Jsons
import io.airbyte.integrations.source.mssql.ChangeTrackingTestDatabase as Database
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.PASSWORD
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.SPECIAL_NAME
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.SPECIAL_PK
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.SPECIAL_SCHEMA
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.SPECIAL_TABLE
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.USER
import io.airbyte.integrations.source.mssql.ChangeTrackingTestSync as Sync
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage.FailureType
import io.airbyte.protocol.models.v0.AirbyteMessage
import io.airbyte.protocol.models.v0.AirbyteStateMessage
import io.airbyte.protocol.models.v0.AirbyteStream
import io.airbyte.protocol.models.v0.StreamDescriptor
import io.airbyte.protocol.protobuf.AirbyteRecordMessage.AirbyteRecordMessageProtobuf
import io.airbyte.protocol.protobuf.AirbyteRecordMessage.AirbyteValueProtobuf
import java.lang.reflect.Proxy
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.function.Executable
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** Incremental syncs of tracked tables under the Change Tracking replication method. */
class MsSqlServerChangeTrackingReadIntegrationTest {

    // ---- snapshot

    @Test
    fun testSnapshotThenChanges() {
        val db = Database("ct_changes")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v VARCHAR(10)")
        db.createTable("dbo.other", "id INT PRIMARY KEY")
        db.execute("INSERT INTO dbo.t VALUES (1, 'a'), (2, 'b'), (3, 'c'), (4, 'd'), (5, 'e')")
        val v0: Long = db.currentVersion()
        val stream: AirbyteStream = db.stream("t")

        val snapshot: Sync = db.sync(stream)
        assertEquals((1..5).map { "$it" to v0 }, snapshot.keysAndCursors("id"))
        assertTrue(snapshot.records.all { it["_ab_cdc_deleted_at"].isNull })
        assertEquals(
            Jsons.readTree(
                """{"version":3,"state_type":"change_tracking","change_version":$v0,
                "schema":{
                    "object_id":${db.query("SELECT OBJECT_ID('dbo.t')")},
                    "side_table_id":${db.sideTableId("dbo.t")},
                    "begin_version":0,
                    "columns":[{"id":1,"name":"id","type":"int"},{"id":2,"name":"v","type":"varchar(10)"}]
                }}""",
            ),
            snapshot.state,
        )

        // Nothing has changed, then something has but in another table.
        val upToDate: Sync = db.sync(stream, snapshot.state)
        assertEquals(0, upToDate.records.size)
        assertEquals(snapshot.state, upToDate.state ?: snapshot.state)
        db.execute("INSERT INTO dbo.other VALUES (1)")
        val nothingForThisTable: Sync = db.sync(stream, snapshot.state)
        assertEquals(0, nothingForThisTable.records.size)
        assertEquals(v0 + 1, nothingForThisTable.changeVersion)

        db.execute(
            "INSERT INTO dbo.t VALUES (6, 'f')",
            "UPDATE dbo.t SET v = 'B' WHERE id = 2",
            "DELETE FROM dbo.t WHERE id = 3",
            // Reads as a delete and an insert.
            "UPDATE dbo.t SET id = 40 WHERE id = 4",
            "DELETE FROM dbo.t WHERE id = 5",
            "INSERT INTO dbo.t VALUES (5, 'again')",
            // Never seen by Airbyte.
            "INSERT INTO dbo.t VALUES (7, 'g')",
            "DELETE FROM dbo.t WHERE id = 7",
            // Its first version is not visible any more.
            "UPDATE dbo.t SET v = 'x' WHERE id = 1",
            "UPDATE dbo.t SET v = 'y' WHERE id = 1",
        )
        val expectedVersions: Map<String, Long> = db.changeVersions("dbo.t", "ct.id", v0)
        val changes: Sync = db.sync(stream, nothingForThisTable.state)
        assertEquals(expectedVersions, changes.keysAndCursors("id").toMap())
        assertEquals(8, changes.records.size)
        assertEquals(db.currentVersion(), changes.changeVersion)
        assertEquals(1, changes.output.states().size)
        assertEquals(
            mapOf("1" to "y", "2" to "B", "40" to "d", "5" to "again", "6" to "f"),
            changes.records
                .filter { it["_ab_cdc_deleted_at"].isNull }
                .associate { it["id"].asText() to it["v"].asText() },
        )
        for (deleted in changes.records.filterNot { it["_ab_cdc_deleted_at"].isNull }) {
            assertTrue(deleted["id"].asInt() in setOf(3, 4, 7), "$deleted")
            assertTrue(deleted["v"].isNull, "$deleted")
            assertEquals(deleted["_ab_cdc_updated_at"], deleted["_ab_cdc_deleted_at"])
        }
        db.assertComplete("dbo.t", "id", snapshot, changes)

        // Without its cursor field in the catalog, the stream is read in the same way.
        val withoutCursorField: Sync =
            db.sync(stream, nothingForThisTable.state, cursorField = emptyList())
        assertEquals(
            changes.keysAndCursors("id").toMap(),
            withoutCursorField.keysAndCursors("id").toMap(),
        )
        assertEquals(changes.numDeletes, withoutCursorField.numDeletes)
        assertEquals(
            withoutCursorField.changeVersion,
            db.sync(stream, cursorField = emptyList()).changeVersion,
        )
    }

    @Test
    fun testEmptyTable() {
        val db = Database("ct_empty")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        val stream: AirbyteStream = db.stream("t")
        val empty: Sync = db.sync(stream)
        assertEquals(0, empty.records.size)
        assertEquals(0L, empty.changeVersion)
        assertEquals(0, db.sync(stream, empty.state).records.size)

        db.execute("INSERT INTO dbo.t VALUES (1, 1)", "INSERT INTO dbo.t VALUES (2, 2)")
        val inserts: Sync = db.sync(stream, empty.state)
        assertEquals(
            listOf("1" to 1L, "2" to 2L),
            inserts.keysAndCursors("id").sortedBy { it.first },
        )

        db.execute("DELETE FROM dbo.t")
        val deletes: Sync = db.sync(stream, inserts.state)
        assertEquals(2, deletes.numDeletes)
        db.assertComplete("dbo.t", "id", inserts, deletes)
    }

    /** The order of the key differs from the one of the columns, and every name needs quoting. */
    @Test
    fun testCompositePrimaryKeyWithSpecialNames() {
        val db = Database("ct ]composite")
        val pk2 = "[b.c]"
        val pk1: String = SPECIAL_PK.quoted()
        db.execute("CREATE SCHEMA ${SPECIAL_SCHEMA.quoted()}")
        db.createTable(
            SPECIAL_NAME,
            "$pk1 VARCHAR(5), [v]]'s] INT, $pk2 INT, PRIMARY KEY ($pk2, $pk1)",
        )
        db.execute(
            "INSERT INTO $SPECIAL_NAME VALUES ('x', 1, 1), ('y', 2, 1), ('x', 3, 2), ('y', 4, 2)",
        )
        val stream: AirbyteStream = db.stream(SPECIAL_TABLE)
        val snapshot: Sync = db.sync(stream)
        assertEquals(4, snapshot.records.size)
        db.execute(
            "DELETE FROM $SPECIAL_NAME WHERE $pk1 = 'x' AND $pk2 = 1",
            "UPDATE $SPECIAL_NAME SET [v]]'s] = 20 WHERE $pk1 = 'y' AND $pk2 = 1",
            "UPDATE $SPECIAL_NAME SET $pk2 = 3 WHERE $pk1 = 'x' AND $pk2 = 2",
        )
        val changes: Sync = db.sync(stream, snapshot.state)
        assertEquals(
            setOf("x,1,true", "y,1,false", "x,2,true", "x,3,false"),
            changes.records
                .map {
                    "${it[SPECIAL_PK].asText()},${it["b.c"]},${!it["_ab_cdc_deleted_at"].isNull}"
                }
                .toSet(),
        )
        assertEquals(4, changes.records.size)
        db.assertComplete(SPECIAL_NAME, listOf(SPECIAL_PK, "b.c"), snapshot, changes)
    }

    /**
     * Kills a snapshot after each of its checkpoints, changes the table, and resumes. The values
     * are given as a function of `n`, which is a BIGINT.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        textBlock =
            """
            BIGINT              | n - 500
            INT, b              | n / 10
            DECIMAL(38, 10)     | n * 1.5 - 700
            FLOAT               | n / 7.0
            VARCHAR(20)         | CONCAT('k ', n % 7, '-', n)
            NVARCHAR(20)        | CONCAT(N'ключ''', n)
            UNIQUEIDENTIFIER    | CAST(HASHBYTES('MD5', CAST(n AS VARCHAR(9))) AS UNIQUEIDENTIFIER)
            VARBINARY(8)        | CAST(n * 7919 % 5003 AS VARBINARY(8))
            DATE                | DATEADD(DAY, n, '1999-12-01')
            DATETIME            | DATEADD(MILLISECOND, n * 10, '1999-12-31T23:59:55')
            DATETIME2(7)        | DATEADD(NANOSECOND, n * 1100, CAST('1999-12-31T23:59:55' AS DATETIME2(7)))
            DATETIMEOFFSET(7)   | DATEADD(NANOSECOND, n * 1700, CAST('1999-12-31T23:59:55+02:00' AS DATETIMEOFFSET(7)))
            HIERARCHYID         | CAST(CONCAT('/', n, '/') AS HIERARCHYID)""",
    )
    fun testKilledSnapshotResumesWithoutLoss(type: String, expression: String) {
        val db = Database("ct_kill_${type.filter { it.isLetterOrDigit() }}")
        val isComposite: Boolean = type.endsWith(", b")
        val keyColumns: List<String> = if (isComposite) listOf("a", "b") else listOf("a")
        db.createTable(
            "dbo.t",
            "a ${type.removeSuffix(", b")}, b BIGINT, touched INT, wide CHAR(7900) DEFAULT 'x', " +
                "PRIMARY KEY (${keyColumns.joinToString()})",
        )
        db.execute(
            "INSERT INTO dbo.t (a, b, touched) SELECT $expression, n, 0 FROM (" +
                "SELECT CAST(value AS BIGINT) AS n FROM GENERATE_SERIES(1, 1100)) AS series",
        )
        val v0: Long = db.currentVersion()
        val stream: AirbyteStream = db.stream("t")

        // First without interruption.
        val full: Sync = db.sync(stream, splitSnapshots = true)
        assertEquals(1100, full.records.size)
        val states: List<JsonNode> = full.output.states().map { it.stream.streamState }
        assertTrue(states.size >= 3, "the snapshot was read in ${states.size} partition(s)")
        assertTrue(states.dropLast(1).all { it["pk_name"].asText() == "a" })
        assertTrue(states.all { it["change_version"].asLong() == v0 })

        // Then killed twice, the second time in the rest of the snapshot or just after it. The
        // table changes in between, both in rows which were sent and in rows which were not.
        val runs = mutableListOf<Sync>()
        for (n in listOf(2000, 2001)) {
            val isKilled = AtomicBoolean()
            runs +=
                db.sync(stream, runs.lastOrNull()?.state, splitSnapshots = true) { _, message ->
                    // Not after the one from before the snapshot.
                    if (
                        message.type == AirbyteMessage.Type.STATE &&
                            message.state.sourceStats.recordCount > 0 &&
                            isKilled.compareAndSet(false, true)
                    ) {
                        throw RuntimeException("killed")
                    }
                }
            assertNotNull(runs.last().error)
            assertEquals(v0, runs.last().changeVersion)
            val key: String = expression.replace(Regex("\\bn\\b"), "CAST($n AS BIGINT)")
            db.execute(
                "DELETE FROM dbo.t WHERE b % 10 = ${n % 10}",
                "UPDATE dbo.t SET touched = touched + 1 WHERE b % 10 = 5",
                "INSERT INTO dbo.t (a, b, touched) SELECT $key, $n, 0",
            )
        }
        assertEquals("a", runs.first().state!!["pk_name"].asText())
        assertTrue(runs.first().records.all { it["_ab_cdc_cursor"].asLong() == v0 })
        // The snapshot still has its own version.
        assertTrue(runs.last().records.isNotEmpty())
        assertTrue(runs.last().records.all { it["_ab_cdc_cursor"].asLong() == v0 })
        runs += db.sync(stream, runs.last().state, splitSnapshots = true)
        assertNull(runs.last().error)
        assertEquals(db.currentVersion(), runs.last().changeVersion)
        db.assertComplete("dbo.t", keyColumns, *runs.toTypedArray())
    }

    /** Bounds on a nullable column would leave out the row where it is null. */
    @Test
    fun testClusteredIndexOnNullableColumn() {
        val db = Database("ct_nullable")
        db.createTable(
            "dbo.t",
            "id INT PRIMARY KEY NONCLUSTERED, c INT NULL, wide CHAR(7900) DEFAULT 'x'",
        )
        db.execute(
            "CREATE UNIQUE CLUSTERED INDEX ci ON dbo.t (c)",
            "INSERT INTO dbo.t (id, c) SELECT value, NULLIF(value, 7) " +
                "FROM GENERATE_SERIES(1, 1100)",
        )
        val snapshot: Sync = db.sync(db.stream("t"), splitSnapshots = true)
        assertTrue(snapshot.output.states().size > 1)
        assertEquals("id", snapshot.output.states().first().stream.streamState["pk_name"].asText())
        assertEquals(1100, snapshot.records.size)
        db.assertComplete("dbo.t", "id", snapshot)
    }

    /** The clustered index was changed while the snapshot was interrupted. */
    @Test
    fun testSnapshotResumesWithTheColumnInTheState() {
        val db = Database("ct_resume_column")
        db.createTable("dbo.t", "id INT PRIMARY KEY NONCLUSTERED, c INT NOT NULL")
        db.execute("INSERT INTO dbo.t VALUES (1, 30), (2, 20), (3, 10)")
        val stream: AirbyteStream = db.stream("t")
        val state: ObjectNode = db.sync(stream).state!!.deepCopy()
        db.execute(
            "DELETE FROM dbo.t WHERE id = 1",
            "CREATE UNIQUE CLUSTERED INDEX ci ON dbo.t (c)",
        )

        val resumed: Sync = db.sync(stream, state.put("pk_name", "id").put("pk_val", 2))
        assertEquals(
            listOf(3 to false, 1 to true),
            resumed.records.map { it["id"].asInt() to !it["_ab_cdc_deleted_at"].isNull },
        )
        // Without that column the whole table is read, but at the same version: otherwise the
        // delete would be missed.
        val restarted: Sync = db.sync(stream, state.put("pk_name", "gone").put("pk_val", 2))
        assertEquals(
            setOf(3 to false, 2 to false, 1 to true),
            restarted.records.map { it["id"].asInt() to !it["_ab_cdc_deleted_at"].isNull }.toSet(),
        )
    }

    /** An empty object is what the CDK emits for a stream without a checkpoint. */
    @Test
    fun testStatesWithoutACheckpointAreAColdStart() {
        val db = Database("ct_no_state")
        db.createTable("dbo.t", "id INT PRIMARY KEY")
        db.execute("INSERT INTO dbo.t VALUES (1), (2)")
        val stream: AirbyteStream = db.stream("t")
        for (state in listOf(null, Jsons.objectNode())) {
            val sync: Sync = db.sync(stream, state)
            assertEquals(listOf("1" to 1L, "2" to 1L), sync.keysAndCursors("id"), "$state")
            assertEquals(1L, sync.changeVersion, "$state")
        }
    }

    // ---- change read

    /** A change read isn't resumable: the next sync repeats all of it. */
    @Test
    fun testKilledChangeReadIsRepeated() {
        val db = Database("ct_kill_changes")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t SELECT value, 0 FROM GENERATE_SERIES(1, 30000)")
        val stream: AirbyteStream = db.stream("t")
        val snapshot: Sync = db.sync(stream)
        db.execute(
            "UPDATE dbo.t SET v = 1 WHERE id <= 20000",
            "DELETE FROM dbo.t WHERE id % 4 = 0",
        )
        val killed: Sync =
            db.sync(stream, snapshot.state) { output, message ->
                if (message.type == AirbyteMessage.Type.RECORD && output.records().size == 10_000) {
                    throw RuntimeException("killed")
                }
            }
        assertNotNull(killed.error)
        assertEquals(10_000, killed.records.size)
        assertEquals(0, killed.output.states().size)

        val start = Instant.now()
        val repeated: Sync = db.sync(stream, snapshot.state)
        println("The repeated read took ${Duration.between(start, Instant.now())}.")
        assertEquals(22_500, repeated.records.size)
        assertEquals(7_500, repeated.numDeletes)
        db.assertComplete("dbo.t", "id", snapshot, killed, repeated)
    }

    @Test
    fun testReadEndsWhileTheTableKeepsChanging() {
        val db = Database("ct_writers")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t SELECT value, 0 FROM GENERATE_SERIES(1, 1000)")
        val stream: AirbyteStream = db.stream("t")
        val stop = AtomicBoolean()
        val numCommits = AtomicInteger()
        val writers: List<Thread> =
            (0..2).map { writer ->
                thread {
                    db.connect { connection ->
                        connection.createStatement().use { stmt ->
                            var n = 0
                            while (!stop.get()) {
                                val id: Int = 1 + (n++ * 3 + writer) % 1500
                                stmt.execute(
                                    when (n % 5) {
                                        0 -> "DELETE FROM dbo.t WHERE id = $id"
                                        else ->
                                            "UPDATE dbo.t SET v = v + 1 WHERE id = $id " +
                                                "IF @@ROWCOUNT = 0 INSERT INTO dbo.t VALUES ($id, 0)"
                                    },
                                )
                                numCommits.incrementAndGet()
                            }
                        }
                    }
                }
            }
        val syncs = mutableListOf<Sync>()
        try {
            repeat(6) {
                val before: Long = db.currentVersion()
                val sync: Sync = db.sync(stream, syncs.lastOrNull()?.state)
                assertNull(sync.error)
                // One round, up to a version which was current when it started. The snapshot has
                // another state before the rows.
                assertEquals(if (syncs.isEmpty()) 2 else 1, sync.output.states().size)
                assertTrue(sync.records.isNotEmpty())
                assertTrue(sync.changeVersion in before until db.currentVersion())
                syncs += sync
            }
        } finally {
            stop.set(true)
            writers.forEach { it.join() }
        }
        assertTrue(numCommits.get() > 100, "${numCommits.get()} commits")
        syncs += db.sync(stream, syncs.last().state)
        db.assertComplete("dbo.t", "id", *syncs.toTypedArray())
    }

    /**
     * These rows always change again between the reading of the current version and the query. They
     * must not wait until they are left alone. Without READ_COMMITTED_SNAPSHOT, a read may last as
     * long as the writes, so these end by themselves.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun testRowsWhichNeverRestAreRead(isReadCommittedSnapshotOn: Boolean) {
        val db = Database("ct_hot_$isReadCommittedSnapshotOn")
        if (isReadCommittedSnapshotOn) {
            server.execute("master", "ALTER DATABASE [${db.name}] SET READ_COMMITTED_SNAPSHOT ON")
        }
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t SELECT value, 0 FROM GENERATE_SERIES(1, 9)")
        val stream: AirbyteStream = db.stream("t")
        val syncs = mutableListOf(db.sync(stream))
        val writers: List<Thread> =
            listOf(1, 5).map { firstId ->
                thread {
                    db.execute(
                        """
                        SET NOCOUNT ON;
                        DECLARE @end DATETIME2 = DATEADD(SECOND, 15, SYSUTCDATETIME()), @n INT = 0;
                        WHILE SYSUTCDATETIME() < @end
                        BEGIN
                            SET @n += 1;
                            DECLARE @id INT = $firstId + @n % 4;
                            IF @n % 10 = 0
                            BEGIN
                                DELETE FROM dbo.t WHERE id = @id;
                                INSERT INTO dbo.t VALUES (@id, @n);
                            END
                            ELSE UPDATE dbo.t SET v = @n WHERE id = @id;
                        END""",
                    )
                }
            }
        while (db.currentVersion() < syncs.first().changeVersion + 1000) Thread.sleep(10)
        while (writers.all { it.isAlive }) {
            val sync: Sync = db.sync(stream, syncs.last().state)
            assertNull(sync.error)
            assertEquals(
                (1..8).map { "$it" },
                sync.keysAndCursors("id").map { it.first }.sorted(),
                "sync ${syncs.size}",
            )
            syncs += sync
        }
        writers.forEach { it.join() }
        assertTrue(syncs.size > 2, "${syncs.size} syncs")
        syncs += db.sync(stream, syncs.last().state)
        db.assertComplete("dbo.t", "id", *syncs.toTypedArray())
    }

    /** The cursor is never above the version which is saved, and the next sync sends them again. */
    @Test
    fun testChangesAfterTheVersionReadUpTo() {
        val db = Database("ct_capped")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 0), (2, 0), (3, 0), (4, 0)")
        val stream: AirbyteStream = db.stream("t")
        val first: Sync = db.sync(stream)
        db.execute("UPDATE dbo.t SET v = 1 WHERE id = 1", "UPDATE dbo.t SET v = 1 WHERE id = 2")
        val version: Long = db.currentVersion()
        // As if that sync had been interrupted at the end of the snapshot, so that this one emits a
        // state after it has read the current version and before it reads the changes.
        val state: ObjectNode = first.state!!.deepCopy()
        state.put("pk_name", "id").put("pk_val", 4)
        val isDone = AtomicBoolean()
        val second: Sync =
            db.sync(stream, state) { _, message ->
                if (
                    message.type == AirbyteMessage.Type.STATE && isDone.compareAndSet(false, true)
                ) {
                    db.execute(
                        "UPDATE dbo.t SET v = 2 WHERE id = 2",
                        "DELETE FROM dbo.t WHERE id = 3",
                        "UPDATE dbo.t SET v = 2 WHERE id = 4",
                        "INSERT INTO dbo.t VALUES (5, 2)",
                    )
                }
            }
        assertNull(second.error)
        assertEquals(version, second.changeVersion)
        assertEquals(
            listOf("1" to version - 1, "2" to version, "3" to version, "4" to version) +
                listOf("5" to version),
            second.keysAndCursors("id").sortedBy { it.first },
        )
        assertEquals(1, second.numDeletes)
        db.assertComplete("dbo.t", "id", first, second)

        val third: Sync = db.sync(stream, second.state)
        assertEquals(
            db.changeVersions("dbo.t", "ct.id", version),
            third.keysAndCursors("id").toMap(),
        )
        assertEquals(setOf("2", "3", "4", "5"), third.keysAndCursors("id").map { it.first }.toSet())
        assertTrue(third.keysAndCursors("id").all { it.second > version })
        assertEquals(1, third.numDeletes)
        db.assertComplete("dbo.t", "id", first, second, third)
    }

    /** Each case makes the saved version invalid in a different way. */
    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "truncated",
                "disabled",
                "disabled twice, up to date",
                "truncated, up to date",
                "recreated",
                "expired",
            ],
    )
    fun testInvalidSavedVersion(case: String) {
        val db = Database("ct_invalid_${case.filter { it.isLetter() }}")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 1), (2, 2)")
        if (case == "expired") {
            // Moves the minimum valid version, so that an older one can be made up below.
            db.execute(DISABLE, ENABLE, "UPDATE dbo.t SET v = 0")
        }
        if (case == "disabled twice, up to date") {
            db.execute(DISABLE, ENABLE)
        }
        val stream: AirbyteStream = db.stream("t")
        var state: JsonNode = db.sync(stream).state!!
        val minValidVersionBefore: Long = db.minValidVersion("dbo.t")
        val versionBefore: Long = db.currentVersion()
        val reason: String =
            when (case) {
                "truncated" -> {
                    db.execute("UPDATE dbo.t SET v = 3", "TRUNCATE TABLE dbo.t")
                    db.execute("INSERT INTO dbo.t VALUES (1, 10), (3, 3)")
                    "the table was truncated"
                }
                "truncated, up to date" -> {
                    db.execute("TRUNCATE TABLE dbo.t")
                    // This check alone would pass.
                    assertTrue(db.minValidVersion("dbo.t") <= state["change_version"].asLong())
                    "the table was truncated"
                }
                "disabled" -> {
                    db.execute(DISABLE, "DELETE FROM dbo.t WHERE id = 2", ENABLE)
                    db.execute("INSERT INTO dbo.t VALUES (3, 3)")
                    "Change Tracking was disabled and enabled again on the table"
                }
                "disabled twice, up to date" -> {
                    db.execute(DISABLE, "DELETE FROM dbo.t WHERE id = 2", ENABLE)
                    // Only the side table tells.
                    assertEquals(versionBefore, db.currentVersion())
                    assertEquals(minValidVersionBefore, db.minValidVersion("dbo.t"))
                    assertEquals(
                        state["schema"]["begin_version"].asLong(),
                        db.beginVersion("dbo.t"),
                    )
                    "Change Tracking was disabled and enabled again on the table"
                }
                "recreated" -> {
                    db.execute("DROP TABLE dbo.t")
                    db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
                    db.execute("INSERT INTO dbo.t VALUES (3, 3)")
                    "the table was dropped and created again"
                }
                else -> {
                    state =
                        state
                            .deepCopy<ObjectNode>()
                            .put("change_version", minValidVersionBefore - 1)
                    "they are older than the change retention of 7 DAYS"
                }
            }
        val saved: Long = state["change_version"].asLong()

        val failed: Sync = db.sync(stream, state)
        assertEquals(
            "Cannot read the changes of table [dbo].[t] made after version $saved, because " +
                "$reason. The minimum valid version is now ${db.minValidVersion("dbo.t")}. " +
                "Refresh the stream and remove its existing records to read the whole table again. " +
                "Or set Invalid Change Version Behavior to 'Re-sync data' to have the table read " +
                "again automatically; rows deleted in the meantime then remain in the " +
                "destination. If the changes expired, also sync more often or raise the " +
                "change retention.",
            failed.configError(),
        )
        assertEquals(0, failed.records.size)
        assertEquals(0, failed.output.states().size)

        val resync: Sync = db.sync(stream, state, resyncWhenInvalid = true)
        assertNull(resync.error)
        assertEquals(db.currentVersion(), resync.changeVersion)
        // Before and after the rows.
        assertEquals(2, resync.output.states().size)
        assertTrue(
            resync.records.all {
                it["_ab_cdc_cursor"].asLong() == db.currentVersion() &&
                    it["_ab_cdc_deleted_at"].isNull
            },
        )
        db.assertComplete("dbo.t", "id", resync)
        // And from there on as usual.
        db.execute("INSERT INTO dbo.t VALUES (100, 100)")
        val next: Sync = db.sync(stream, resync.state)
        assertEquals(listOf("100" to db.currentVersion()), next.keysAndCursors("id"))
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun testRestoredDatabaseAlwaysFails(resyncWhenInvalid: Boolean) {
        val db = Database("ct_restored_$resyncWhenInvalid")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 1)")
        val stream: AirbyteStream = db.stream("t")
        db.execute("BACKUP DATABASE [${db.name}] TO DISK = '/tmp/${db.name}.bak'")
        db.execute("UPDATE dbo.t SET v = 2", "UPDATE dbo.t SET v = 3")
        val state: JsonNode = db.sync(stream).state!!
        server.execute(
            "master",
            "ALTER DATABASE [${db.name}] SET SINGLE_USER WITH ROLLBACK IMMEDIATE",
            "RESTORE DATABASE [${db.name}] FROM DISK = '/tmp/${db.name}.bak' WITH REPLACE",
            "ALTER DATABASE [${db.name}] SET MULTI_USER",
        )
        val sync: Sync = db.sync(stream, state, resyncWhenInvalid = resyncWhenInvalid)
        assertEquals(
            "The last sync of table [dbo].[t] ended at change version 3, but the current version " +
                "of database [${db.name}] is 1. This happens when the database is restored from " +
                "a backup or fails over with data loss. Refresh the stream and remove its " +
                "existing records to read the whole table again.",
            sync.configError(),
        )
        assertEquals(0, sync.records.size)
    }

    /**
     * Reading the table again would fail in the same way, so this doesn't depend on the setting.
     */
    @ParameterizedTest
    @CsvSource("true, 1", "false, 1", "true,", "false,")
    fun testSnapshotLongerThanTheRetentionFails(resyncWhenInvalid: Boolean, pkValue: Int?) {
        val db = Database("ct_slow_snapshot_${resyncWhenInvalid}_$pkValue")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 1), (2, 2)", DISABLE, ENABLE)
        val stream: AirbyteStream = db.stream("t")
        val state: ObjectNode = db.sync(stream).state!!.deepCopy()
        state.put("change_version", 0).put("pk_name", "id").put("pk_val", pkValue)
        val sync: Sync = db.sync(stream, state, resyncWhenInvalid = resyncWhenInvalid)
        assertEquals(
            "SQL Server removed changes of table [dbo].[t] before the whole table was read: the " +
                "read started at change version 0 and the minimum valid version is now 1. The " +
                "change retention of 7 DAYS is shorter than the time since that read started. " +
                "Raise the retention with `ALTER DATABASE [${db.name}] SET CHANGE_TRACKING " +
                "(CHANGE_RETENTION = <number> DAYS, AUTO_CLEANUP = ON)`, then refresh the stream " +
                "and remove its existing records.",
            sync.configError(),
        )
        assertEquals(0, sync.records.size)
    }

    /** The rows are out when this is found, but the version isn't saved. */
    @ParameterizedTest
    @CsvSource("snapshot,false", "snapshot,true", "changes,false", "changes,true")
    fun testInvalidatedDuringTheRead(phase: String, resyncWhenInvalid: Boolean) {
        val db = Database("ct_during_${phase}_$resyncWhenInvalid")
        // Wide enough for each record to be flushed when it is read.
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT, wide CHAR(8000) DEFAULT 'x'")
        db.execute("INSERT INTO dbo.t (id, v) VALUES (1, 1), (2, 2)")
        val stream: AirbyteStream = db.stream("t")
        var state: JsonNode? = null
        if (phase == "changes") {
            state = db.sync(stream).state
            db.execute("UPDATE dbo.t SET v = 3")
        }
        val saved: Long = db.currentVersion() - (if (state == null) 0 else 1)
        val interrupted: Sync =
            db.sync(stream, state, resyncWhenInvalid = resyncWhenInvalid) { output, message ->
                if (message.type == AirbyteMessage.Type.RECORD && output.records().size == 1) {
                    db.execute(DISABLE, "DELETE FROM dbo.t WHERE id = 1", ENABLE)
                }
            }
        assertEquals(2, interrupted.records.size)
        // At most the version from before the snapshot.
        assertEquals(if (state == null) 1 else 0, interrupted.output.states().size)
        val error: AirbyteErrorTraceMessage = interrupted.error!!
        val problem =
            "Cannot read the changes of table [dbo].[t] made after version $saved, because " +
                "Change Tracking was disabled and enabled again on the table. The minimum valid " +
                "version is now ${db.minValidVersion("dbo.t")}. "
        if (resyncWhenInvalid) {
            assertEquals(FailureType.TRANSIENT_ERROR, error.failureType)
            assertEquals(
                problem + "The next attempt will read the whole table again.",
                error.message,
            )
        } else {
            assertTrue(
                interrupted.configError().startsWith(problem + "Refresh the stream and remove"),
            )
        }
        val next: Sync =
            db.sync(stream, interrupted.state ?: state, resyncWhenInvalid = resyncWhenInvalid)
        if (resyncWhenInvalid) {
            assertEquals(listOf("2" to db.currentVersion()), next.keysAndCursors("id"))
        } else {
            next.configError()
        }
    }

    // ---- interrupted before the first partition of a snapshot ends

    /**
     * The version which a snapshot starts from must be saved before any row goes out. Otherwise the
     * next attempt starts from a newer one, and misses the deletes of rows which were already sent.
     */
    @ParameterizedTest
    @ValueSource(strings = ["no state", "empty state", "re-sync"])
    fun testKilledBeforeTheFirstPartitionEnds(case: String) {
        val db = Database("ct_kill_early_${case.filter { it.isLetter() }}")
        // Wide enough for each record to be flushed when it is read.
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT, wide CHAR(8000) DEFAULT 'x'")
        db.execute("INSERT INTO dbo.t (id, v) VALUES (1, 1), (2, 2), (3, 3)")
        val stream: AirbyteStream = db.stream("t")
        val runs = mutableListOf<Sync>()
        var state: JsonNode? = if (case == "empty state") Jsons.objectNode() else null
        if (case == "re-sync") {
            runs += db.sync(stream)
            state = runs.last().state
            db.execute(DISABLE, ENABLE, "UPDATE dbo.t SET v = 10")
        }
        val v0: Long = db.currentVersion()
        runs +=
            db.sync(stream, state, resyncWhenInvalid = true) { output, message ->
                if (message.type == AirbyteMessage.Type.RECORD && output.records().size == 2) {
                    throw RuntimeException("killed")
                }
            }
        assertNotNull(runs.last().error)
        val sent: Int = runs.last().records.first()["id"].asInt()
        state = runs.last().state ?: state
        db.execute("DELETE FROM dbo.t WHERE id = $sent", "INSERT INTO dbo.t (id) VALUES (4)")

        runs += db.sync(stream, state, resyncWhenInvalid = true)
        assertNull(runs.last().error)
        runs += db.sync(stream, runs.last().state, resyncWhenInvalid = true)
        assertNull(runs.last().error)
        db.assertComplete("dbo.t", "id", *runs.toTypedArray())
        assertEquals(v0, state!!["change_version"].asLong())
    }

    /** Checked with a table which has rows, one which is empty, and one which is read again. */
    @Test
    fun testStartingStateComesBeforeTheRows() {
        val db = Database("ct_starting_state")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        val stream: AirbyteStream = db.stream("t")
        fun assertStartsWithState(sync: Sync, numRecords: Int) {
            assertNull(sync.error)
            assertEquals(numRecords, sync.records.size)
            val first: AirbyteMessage =
                sync.output.messages().first {
                    it.type == AirbyteMessage.Type.RECORD || it.type == AirbyteMessage.Type.STATE
                }
            assertEquals(AirbyteMessage.Type.STATE, first.type)
            assertEquals(0.0, first.state.sourceStats.recordCount)
            val starting: ObjectNode = first.state.stream.streamState as ObjectNode
            assertEquals("id", starting["pk_name"]?.asText())
            assertFalse(starting.has("pk_val"))
            assertEquals(2, sync.output.states().size)
            // The other one only differs in that the snapshot is done.
            assertEquals(sync.state, starting.deepCopy().without<ObjectNode>("pk_name"))
        }
        val empty: Sync = db.sync(stream)
        assertStartsWithState(empty, 0)
        db.execute("INSERT INTO dbo.t VALUES (1, 1), (2, 2)")
        assertEquals(2, db.sync(stream, empty.state).records.size)
        val snapshot: Sync = db.sync(stream)
        assertStartsWithState(snapshot, 2)
        db.execute("TRUNCATE TABLE dbo.t", "INSERT INTO dbo.t VALUES (3, 3)")
        assertStartsWithState(db.sync(stream, snapshot.state, resyncWhenInvalid = true), 1)
    }

    /** The state is as old as the snapshot, so its version may have expired. */
    @Test
    fun testResumeFromTheStartingState() {
        val db = Database("ct_resume_start")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 1), (2, 2)")
        val stream: AirbyteStream = db.stream("t")
        val snapshot: Sync = db.sync(stream)
        val starting: ObjectNode = snapshot.state!!.deepCopy()
        starting.put("pk_name", "id")
        db.execute("DELETE FROM dbo.t WHERE id = 1", "UPDATE dbo.t SET v = 3")
        for (state in listOf(starting, starting.deepCopy().putNull("pk_val"))) {
            val resumed: Sync = db.sync(stream, state)
            assertNull(resumed.error)
            // First the table at the old version, then the changes since then.
            assertEquals(
                listOf("2" to snapshot.changeVersion),
                resumed.keysAndCursors("id").take(1),
            )
            assertEquals(3, resumed.records.size)
            assertEquals(db.currentVersion(), resumed.changeVersion)
            db.assertComplete("dbo.t", "id", snapshot, resumed)
        }
        db.execute(DISABLE, ENABLE)
        assertTrue(
            "disabled and enabled again" in db.sync(stream, starting).configError(),
        )
    }

    // ---- keys which are equal for SQL Server but emitted differently

    /**
     * Each value replaces the previous one in the same key. The destination may tell them apart, so
     * the records are applied both ways: comparing keys exactly, and like SQL Server. All the
     * tables are synced together because that is much faster.
     */
    @Test
    fun testRespelledKeys() {
        val db = Database("ct_respelled")
        val values: Map<String, List<String>> =
            listOf(
                    listOf("NVARCHAR(20)", "N'abc'", "N'ABC'", "N'Abc'"),
                    listOf("VARCHAR(20)", "'abc'", "'abc '", "'abc  '"),
                    listOf("CHAR(5)", "'abc'", "'ABC'", "'aBC'"),
                    listOf("SYSNAME", "N'abc'", "N'ABC '", "N'abc '"),
                    listOf("VARBINARY(8)", "0x01", "0x0100", "0x010000"),
                    listOf(
                        "DATETIMEOFFSET(3)",
                        "'2026-01-01T00:00:00+00:00'",
                        "'2026-01-01T02:00:00+02:00'",
                        "'2025-12-31T23:00:00-01:00'",
                    ),
                )
                .mapIndexed { i, (type, a, b, c) ->
                    val table = "t${i}_${type.filter { it.isLetterOrDigit() }}"
                    db.createTable("dbo.$table", "k $type, v INT, n INT, PRIMARY KEY (n, k)")
                    table to listOf(a, b, c)
                }
                .toMap()
        fun respell(n: Int, value: String) = "UPDATE T SET k = $value WHERE n = $n"
        fun delete(n: Int) = "DELETE FROM T WHERE n = $n"
        fun insert(n: Int, value: String) = "INSERT INTO T VALUES ($value, 0, $n)"
        val windows: List<(String, String, String) -> List<String>> =
            listOf(
                { a, _, _ -> (1..8).map { insert(it, a) } },
                { a, b, c ->
                    listOf(
                        respell(1, b),
                        respell(2, b),
                        respell(2, c),
                        delete(3),
                        insert(3, b),
                        respell(4, b),
                        delete(4),
                        "UPDATE T SET v = 1 WHERE n = 5",
                        respell(5, c),
                        respell(6, b),
                        respell(6, a),
                        insert(9, a),
                        respell(9, b),
                    )
                },
                { a, _, c ->
                    listOf(delete(1), respell(2, a), delete(3), insert(3, c), "UPDATE T SET v = 2")
                },
                { _, _, _ -> listOf(delete(2), delete(3), delete(5), delete(6), delete(9)) },
            )
        val streams: List<AirbyteStream> = server.discover(db.name).values.toList()
        val syncs = mutableListOf<Map<String, Sync>>()
        for (window in windows) {
            for ((table, spellings) in values) {
                val (a: String, b: String, c: String) = spellings
                db.execute(
                    *window(a, b, c)
                        .map { it.replace(Regex("\\bT\\b"), "dbo.$table") }
                        .toTypedArray(),
                )
            }
            syncs +=
                db.syncAll(streams, syncs.lastOrNull().orEmpty().mapValues { it.value.state!! })
            val snapshots: Map<String, Sync> = db.syncAll(streams)
            assertAll(
                values.keys.map { table ->
                    Executable {
                        val all: Array<Sync> = syncs.map { it.getValue(table) }.toTypedArray()
                        val snapshot: Sync = snapshots.getValue(table)
                        db.assertComplete(snapshot, listOf("n", "k"), *all)
                        db.assertComplete(snapshot, listOf("n"), *all)
                    }
                },
            )
        }
        assertAll(
            values.keys.map { table ->
                Executable {
                    // Row 1 of the first changes: the old spelling is deleted, just below the new
                    // one.
                    val records: List<JsonNode> =
                        syncs[1].getValue(table).records.filter { it["n"].asInt() == 1 }
                    val (deletes: List<JsonNode>, upserts: List<JsonNode>) =
                        records.partition { !it["_ab_cdc_deleted_at"].isNull }
                    assertEquals(1, upserts.size)
                    assertEquals(1, deletes.size)
                    assertEquals(
                        upserts.single()["_ab_cdc_cursor"].asLong() - 1,
                        deletes.single()["_ab_cdc_cursor"].asLong(),
                    )
                    assertTrue(deletes.single()["v"].isNull)
                    // A row whose key was not respelled gives one record.
                    assertEquals(
                        1,
                        syncs[2].getValue(table).records.count { it["n"].asInt() == 7 },
                    )
                }
            },
        )
    }

    /** Any order of changes to a table whose key is a single column. */
    @Test
    fun testRandomChangesOfRespelledKeys() {
        val db = Database("ct_respelled_random")
        db.createTable("dbo.t", "k NVARCHAR(20) PRIMARY KEY, v INT")
        val random = Random(20261223)
        fun spelling(id: Int): String =
            "abc$id".map { if (random.nextBoolean()) it.uppercaseChar() else it }.joinToString("") +
                " ".repeat(random.nextInt(3))
        val stream: AirbyteStream = db.stream("t")
        val syncs = mutableListOf<Sync>()
        repeat(6) {
            db.execute(
                *(1..80)
                    .map {
                        val id: Int = random.nextInt(25)
                        when (random.nextInt(4)) {
                            0 -> "DELETE FROM dbo.t WHERE k = 'abc$id'"
                            1 -> "UPDATE dbo.t SET v = v + 1 WHERE k = 'abc$id'"
                            2 -> "UPDATE dbo.t SET k = '${spelling(id)}' WHERE k = 'abc$id'"
                            else ->
                                "IF NOT EXISTS (SELECT 1 FROM dbo.t WHERE k = 'abc$id') " +
                                    "INSERT INTO dbo.t VALUES ('${spelling(id)}', 0)"
                        }
                    }
                    .toTypedArray(),
            )
            syncs += db.sync(stream, syncs.lastOrNull()?.state)
            assertNull(syncs.last().error)
            val snapshot: Sync = db.sync(stream)
            db.assertComplete(snapshot, listOf("k"), *syncs.toTypedArray())
            db.assertComplete(snapshot, listOf("k"), *syncs.toTypedArray()) {
                it.asText().lowercase().trimEnd()
            }
        }
    }

    /**
     * The second time is between the reading of the current version and the query. The row is sent
     * at once, with the spelling that it has by then.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun testKeyRespelledBeforeAndAfterTheVersionReadUpTo(isDeletedInTheEnd: Boolean) {
        val db = Database("ct_respelled_later_$isDeletedInTheEnd")
        db.createTable("dbo.t", "k VARCHAR(10) PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES ('abc', 1), ('def', 1)")
        val stream: AirbyteStream = db.stream("t")
        val first: Sync = db.sync(stream)
        // As if that had been interrupted, so that the next sync reads the table, then the changes.
        val state: ObjectNode = first.state!!.deepCopy()
        state.put("pk_name", "k").put("pk_val", "a")
        db.execute("UPDATE dbo.t SET k = 'Abc' WHERE k = 'abc'")
        val isDone = AtomicBoolean()
        val second: Sync =
            db.sync(stream, state) { _, message ->
                if (
                    message.type == AirbyteMessage.Type.STATE &&
                        !message.state.stream.streamState.has("pk_name") &&
                        isDone.compareAndSet(false, true)
                ) {
                    db.execute("UPDATE dbo.t SET k = 'ABC' WHERE k = 'abc'")
                    if (isDeletedInTheEnd) db.execute("DELETE FROM dbo.t WHERE k = 'abc'")
                }
            }
        assertTrue(isDone.get())
        assertNull(second.error)
        val version: Long = second.changeVersion
        assertTrue(version < db.currentVersion())
        assertEquals(
            // The first one is from the snapshot.
            mapOf("Abc" to first.changeVersion) +
                if (isDeletedInTheEnd) mapOf("abc" to version)
                else mapOf("abc" to version - 1, "ABC" to version),
            second.records
                .filter { it["k"].asText() != "def" }
                .associate { it["k"].asText() to it["_ab_cdc_cursor"].asLong() },
        )
        assertEquals(1, second.numDeletes)
        val third: Sync = db.sync(stream, second.state)
        db.assertComplete("dbo.t", "k", first, second, third)
        db.assertComplete("dbo.t", listOf("k"), first, second, third) { it.asText().lowercase() }
    }

    // ---- changes to the table at a bad moment

    /** Otherwise the snapshot would start from a version which is already too old. */
    @Test
    fun testTruncatedWhileTheVersionsAreRead() {
        val db = Database("ct_truncated_at_start")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 1)")
        val id: StreamIdentifier =
            StreamIdentifier.from(StreamDescriptor().withNamespace("dbo").withName("t"))
        for (maxTruncates in listOf(1, Int.MAX_VALUE)) {
            var numTruncates = 0
            val live: MsSqlServerLiveChangeData = db.connect { connection ->
                val truncating =
                    Proxy.newProxyInstance(
                        javaClass.classLoader,
                        arrayOf(java.sql.Connection::class.java),
                    ) { _, method, args ->
                        if (method.name == "prepareStatement" && numTruncates < maxTruncates) {
                            numTruncates++
                            db.execute("INSERT INTO dbo.t VALUES (2, 2)", "TRUNCATE TABLE dbo.t")
                        }
                        method.invoke(connection, *(args ?: emptyArray()))
                    } as java.sql.Connection
                queryLiveChangeData(truncating, id)
            }
            if (maxTruncates == 1) {
                assertTrue(live.minValidVersion <= live.currentVersion)
                assertEquals(db.beginVersion("dbo.t"), live.table.beginVersion)
            } else {
                // Doesn't go on forever.
                assertTrue(numTruncates in 2..10, "$numTruncates")
            }
        }
    }

    /** After the versions were found to be valid, and before the changes are read. */
    @Test
    fun testDisabledBeforeTheChangesAreRead() {
        val db = Database("ct_disabled_late")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 1), (2, 2)")
        val stream: AirbyteStream = db.stream("t")
        val state: ObjectNode = db.sync(stream).state!!.deepCopy()
        db.execute("UPDATE dbo.t SET v = 3")
        val sync: Sync =
            db.sync(stream, state.put("pk_name", "id").put("pk_val", 1)) { _, message ->
                if (message.type == AirbyteMessage.Type.STATE) db.execute(DISABLE)
            }
        assertEquals(1, sync.records.size)
        assertTrue("ENABLE CHANGE_TRACKING" in sync.configError(), sync.error!!.message)
    }

    /** In socket mode the last checkpoint of a stream needs its version even without any change. */
    @Test
    fun testVersionIsSetForAnUpToDateStream() {
        val db = Database("ct_up_to_date")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 1)")
        val state: JsonNode = db.sync(db.stream("t")).state!!
        val (partition, bootstrap) = createPartition(db, state)
        assertNull(partition)
        val operations = bootstrap.metaFieldDecorator as MsSqlSourceOperations
        val stream: Stream = bootstrap.feed
        assertEquals(state["change_version"].asLong(), operations.snapshotVersions[stream.id])
        // This is what fails without it.
        assertEquals(setOf(stream.id), bootstrap.streamRecordConsumers().keys)
    }

    /** See [MsSqlServerJdbcStreamState.isVersionVisible]. */
    @Test
    fun testNothingIsReadRightAfterTheVersion() {
        val db = Database("ct_version_margin")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 1)")
        val upToDate: ObjectNode = db.sync(db.stream("t")).state!!.deepCopy()
        val unfinished: ObjectNode = upToDate.deepCopy().put("pk_name", "id")
        // Nothing to wait for: this only saves the version.
        val start: MsSqlServerJdbcPartition = createPartition(db, null).first!!
        assertTrue(start is MsSqlServerJdbcChangeTrackingSnapshotStartPartition)
        start.tryAcquireResourcesForCreator()!!.close()

        fun assertWaits(state: JsonNode) {
            val before: Long = System.nanoTime()
            val partition: MsSqlServerJdbcPartition = createPartition(db, state).first!!
            val streamState: MsSqlServerJdbcStreamState = partition.streamState
            assertTrue(streamState.versionReadAt!! in before..System.nanoTime())
            // Far enough ahead for the time which this test takes not to matter.
            streamState.versionReadAt = System.nanoTime() + Duration.ofHours(1).toNanos()
            assertNull(partition.tryAcquireResourcesForCreator())
            // Not from when it was really read, which may be long ago by now.
            val readAt: Long = System.nanoTime()
            streamState.versionReadAt = readAt
            while (partition.tryAcquireResourcesForCreator()?.close() == null) Thread.sleep(1)
            val waited: Duration = Duration.ofNanos(System.nanoTime() - readAt)
            assertTrue(waited >= Duration.ofMillis(100), "$waited")
        }
        assertWaits(unfinished)
        db.execute("UPDATE dbo.t SET v = 2")
        assertWaits(upToDate)
    }

    private fun createPartition(
        db: Database,
        state: JsonNode?,
    ): Pair<MsSqlServerJdbcPartition?, StreamFeedBootstrap> {
        val configuration = MsSqlServerSourceConfigurationFactory().make(server.config(db.name))
        val operations = MsSqlSourceOperations({ configuration })
        val id = EmittedField("id", io.airbyte.cdk.jdbc.IntFieldType)
        val stream =
            Stream(
                StreamIdentifier.from(StreamDescriptor().withNamespace("dbo").withName("t")),
                setOf(id),
                ConfiguredSyncMode.INCREMENTAL,
                listOf(id),
                MsSqlSourceOperations.MsSqlServerCdcMetaFields.CDC_CURSOR,
                operations.globalMetaFields,
            )
        val bootstrap =
            StreamFeedBootstrap(
                BufferingOutputConsumer(ClockFactory().fixed()),
                operations,
                StateManager(initialStreamStates = mapOf(stream to state)),
                stream,
                DataChannelFormat.JSONL,
                DataChannelMedium.STDIO,
                8192,
                ClockFactory().fixed(),
            )
        val factory =
            MsSqlServerJdbcPartitionFactory(
                DefaultJdbcSharedState(
                    configuration,
                    JdbcSelectQuerier(JdbcConnectionFactory(configuration)),
                    DefaultJdbcConstants(),
                    ConcurrencyResource(configuration),
                    ResourceAcquirer(emptyList()),
                ),
                operations,
                configuration,
                MsSqlServerJdbcPartitionFactoryTest.metadataQuerierFactory,
            )
        return factory.create(bootstrap) to bootstrap
    }

    // ---- errors at the start

    /** Grants and settings may change after CHECK. */
    @Test
    fun testTrackingOffOrDenied() {
        val db = Database("ct_denied")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute(
            "INSERT INTO dbo.t VALUES (1, 1)",
            "GRANT SELECT, VIEW CHANGE TRACKING ON dbo.t TO $USER",
        )
        val stream: AirbyteStream = db.stream("t")
        val asUser: MsSqlServerSourceConfigurationSpecification.() -> Unit = {
            username = USER
            password = PASSWORD
        }
        val state: JsonNode? = db.sync(stream, customize = asUser).state
        db.execute("UPDATE dbo.t SET v = 2")
        assertEquals(1, db.sync(stream, state, customize = asUser).records.size)

        db.execute("REVOKE VIEW CHANGE TRACKING ON dbo.t TO $USER")
        for (s in listOf(null, state)) {
            assertEquals(
                "User [$USER] does not have the VIEW CHANGE TRACKING permission on [dbo].[t]. " +
                    "Run `GRANT VIEW CHANGE TRACKING ON [dbo].[t] TO [$USER]`.",
                db.sync(stream, s, customize = asUser).configError(),
            )
        }
        db.execute(DISABLE)
        for (s in listOf(null, state)) {
            assertEquals(
                "Change Tracking is not enabled for table [dbo].[t]. Run `ALTER TABLE " +
                    "[dbo].[t] ENABLE CHANGE_TRACKING`. To sync the table with a cursor column " +
                    "instead, refresh the source schema and choose one.",
                db.sync(stream, s, resyncWhenInvalid = true).configError(),
            )
        }
        server.execute("master", "ALTER DATABASE [${db.name}] SET CHANGE_TRACKING = OFF")
        assertEquals(
            "Change Tracking is not enabled for database [ct_denied]. Run `ALTER DATABASE " +
                "[ct_denied] SET CHANGE_TRACKING = ON (CHANGE_RETENTION = 7 DAYS, " +
                "AUTO_CLEANUP = ON)`.",
            db.sync(stream, state).configError(),
        )
    }

    /** SELECT on some columns is enough as long as the others aren't in the catalog. */
    @Test
    fun testColumnLevelGrant() {
        val db = Database("ct_column_grant")
        db.createTable("dbo.t", "secret INT, id INT PRIMARY KEY, v INT")
        db.execute(
            "INSERT INTO dbo.t VALUES (0, 1, 1), (0, 2, 2)",
            "GRANT SELECT ON dbo.t (id, v) TO $USER",
            "GRANT VIEW CHANGE TRACKING ON dbo.t TO $USER",
        )
        val stream: AirbyteStream = db.stream("t")
        (stream.jsonSchema["properties"] as ObjectNode).remove("secret")
        val asUser: MsSqlServerSourceConfigurationSpecification.() -> Unit = {
            username = USER
            password = PASSWORD
        }
        val snapshot: Sync = db.sync(stream, customize = asUser)
        assertNull(snapshot.error)
        assertEquals(2, snapshot.records.size)
        db.execute("DELETE FROM dbo.t WHERE id = 1")
        val changes: Sync = db.sync(stream, snapshot.state, customize = asUser)
        assertEquals(1, changes.numDeletes)
        assertEquals(1, changes.records.size)
    }

    /** Neither a cold start nor a sync by cursor, whatever the setting. */
    @Test
    fun testStatesOfOtherMethodsFail() {
        val db = Database("ct_foreign_state")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 1)")
        val stream: AirbyteStream = db.stream("t")
        val cursor =
            "a sync with a cursor column. This happens when the update method was changed or " +
                "when Change Tracking was enabled on the table."
        val fullRefresh =
            "a full refresh. This happens when the sync mode was changed from full refresh to " +
                "incremental."
        for ((state, origin) in
            listOf(
                """{"version":3,"state_type":"cursor_based","cursor_field":["v"],"cursor":1}""" to
                    cursor,
                """{"version":3,"state_type":"primary_key","pk_name":"id","pk_val":1,
                    "incremental_state":{"state_type":"cursor_based","cursor_field":["v"]}}""" to
                    cursor,
                """{"cursor":"1"}""" to cursor,
                """{"version":3,"state_type":"primary_key","pk_name":"id","pk_val":1}""" to
                    fullRefresh,
                """{"version":2,"state_type":"ordered_column","ordered_col":"id"}""" to fullRefresh,
            )) {
            val sync: Sync = db.sync(stream, Jsons.readTree(state), resyncWhenInvalid = true)
            assertEquals(
                "Stream 'dbo.t' is configured to use Change Tracking, but its saved state comes " +
                    "from $origin Refresh the stream and remove its existing records to read the " +
                    "whole table again.",
                sync.configError(),
                state,
            )
            assertEquals(0, sync.records.size, state)
        }
        val valid: JsonNode = db.sync(stream).state!!
        for (invalid in
            listOf(
                valid.deepCopy<ObjectNode>().put("change_version", -1),
                valid.deepCopy<ObjectNode>().without("change_version"),
                valid.deepCopy<ObjectNode>().without("schema"),
                valid.deepCopy<ObjectNode>().put("pk_val", 1),
            )) {
            assertEquals(
                "The saved Change Tracking state of stream 'dbo.t' is not valid. Refresh the " +
                    "stream and remove its existing records to read the whole table again.",
                db.sync(stream, invalid, resyncWhenInvalid = true).configError(),
            )
        }
    }

    /** The others still complete, and what they emit can be fed back. */
    @Test
    fun testOneStreamFailsWithoutTheOthers() {
        val db = Database("ct_two_streams")
        for (table in listOf("bad", "good", "new")) {
            db.createTable("dbo.$table", "id INT PRIMARY KEY")
            db.execute("INSERT INTO dbo.$table VALUES (1)")
        }
        val streams: Map<String, AirbyteStream> = server.discover(db.name)
        val catalog: List<AirbyteStream> = listOf("bad", "good", "new").map(streams::getValue)
        val first: BufferingOutputConsumer =
            db.read(catalog.take(2), emptyList(), emptyList()).also { it.runnable.run() }.results
        db.execute("TRUNCATE TABLE dbo.bad", "INSERT INTO dbo.good VALUES (2)")
        val cli: CliRunnable = db.read(catalog, first.lastStates(), emptyList())
        runCatching { cli.run() }
        assertEquals(1, cli.results.errors().size)
        assertEquals(
            listOf("good:2", "new:1"),
            cli.results.records().map { "${it.stream}:${it.data["id"]}" }.sorted(),
        )
        // The platform keeps the states of the streams which emitted none.
        val states: List<AirbyteStateMessage> =
            (first.lastStates() + cli.results.lastStates())
                .associateBy { it.stream.streamDescriptor }
                .values
                .toList()
        db.execute("INSERT INTO dbo.new VALUES (2)")
        val next: CliRunnable = db.read(catalog, states, emptyList(), resyncWhenInvalid = true)
        next.run()
        assertEquals(
            listOf("new:2"),
            next.results.records().map { "${it.stream}:${it.data["id"]}" }.sorted(),
        )
    }

    // ---- cursor values

    /** Far more changes than a test can make: the server itself gets and returns these versions. */
    @ParameterizedTest
    @ValueSource(longs = [0, 2_147_483_648, 9_007_199_254_740_993, Long.MAX_VALUE])
    fun testBigVersionsAsParametersAndColumns(version: Long) {
        val time: OffsetDateTime = OffsetDateTime.parse("2026-01-02T03:04:05.123456Z")
        val columns: List<EmittedField> =
            listOf(
                EmittedField("_ab_cdc_cursor", LongFieldType),
                EmittedField("_ab_cdc_deleted_at", CdcTimestampFieldType()),
                EmittedField("_ab_cdc_updated_at", CdcTimestampFieldType()),
                EmittedField("text", io.airbyte.cdk.jdbc.StringFieldType),
            )
        val query =
            SelectQuery(
                "SELECT v.version, CASE WHEN 1 = 0 THEN ? END, ?, CAST(v.version AS VARCHAR(20)) " +
                    "FROM (SELECT CAST($version AS BIGINT) AS version) AS v WHERE v.version <= ?",
                columns,
                listOf(
                    SelectQuery.Binding(
                        CdcOffsetDateTimeCodec.encode(time),
                        columns[1].type.cast(),
                    ),
                    SelectQuery.Binding(
                        CdcOffsetDateTimeCodec.encode(time),
                        columns[2].type.cast(),
                    ),
                    SelectQuery.Binding(LongCodec.encode(version), LongFieldType),
                ),
            )
        val row: SelectQuerier.ResultRow =
            JdbcSelectQuerier(
                    JdbcConnectionFactory(
                        MsSqlServerSourceConfigurationFactory().make(server.config("master")),
                    ),
                )
                .executeQuery(query)
                .use { it.next() }
        assertTrue(row.changes.isEmpty())
        assertEquals(
            """{"_ab_cdc_cursor":$version,"_ab_cdc_deleted_at":null,""" +
                """"_ab_cdc_updated_at":"2026-01-02T03:04:05.123456Z","text":"$version"}""",
            row.data.toJson().toString(),
        )
        val builder = AirbyteRecordMessageProtobuf.newBuilder()
        repeat(4) { builder.addData(AirbyteValueProtobuf.newBuilder().setString("?")) }
        row.data.toProtobuf(columns.toSet(), builder, AirbyteValueProtobuf.newBuilder())
        assertEquals(version, builder.getData(0).integer)
        assertTrue(builder.getData(1).hasNull())
        assertEquals("2026-01-02T03:04:05.123456Z", builder.getData(2).string)
    }

    private fun io.airbyte.cdk.discover.FieldType.cast() = this as CdcTimestampFieldType

    // ---- cleanup

    /**
     * SQL Server removes expired changes every 30 minutes only, so this isn't run by default. It
     * also needs `-PJunitMethodExecutionTimeout=45m` on the Gradle command line.
     */
    @Test
    @EnabledIfEnvironmentVariable(named = "MSSQL_CHANGE_TRACKING_CLEANUP_TEST", matches = "true")
    fun testRealCleanup() {
        val db = Database("ct_cleanup", "CHANGE_RETENTION = 1 MINUTES, AUTO_CLEANUP = ON")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 1), (2, 2), (3, 3)")
        val stream: AirbyteStream = db.stream("t")
        val snapshot: Sync = db.sync(stream)
        db.execute("UPDATE dbo.t SET v = 0 WHERE id = 1", "DELETE FROM dbo.t WHERE id = 2")
        val saved: Long = snapshot.changeVersion
        assertEquals(2, db.changeVersions("dbo.t", "ct.id", saved).size)
        // Without this, a run on SQL Server 2022 saw no cleanup in 40 minutes.
        db.execute("CHECKPOINT")
        val deadline: Instant = Instant.now().plus(Duration.ofMinutes(40))
        while (db.minValidVersion("dbo.t") <= saved) {
            assertTrue(Instant.now() < deadline, "no cleanup")
            Thread.sleep(15_000)
        }
        // SQL Server doesn't complain: it returns the changes which it still has.
        db.execute("UPDATE dbo.t SET v = 30 WHERE id = 3")
        println(
            "Minimum valid version ${db.minValidVersion("dbo.t")}, changes since $saved: " +
                "${db.changeVersions("dbo.t", "ct.id", saved)}",
        )
        assertTrue(db.changeVersions("dbo.t", "ct.id", saved).size < 3)
        assertTrue(
            "older than the change retention" in db.sync(stream, snapshot.state).configError(),
        )
        val running: ObjectNode = snapshot.state!!.deepCopy()
        running.put("pk_name", "id").put("pk_val", 1)
        assertTrue("before the whole table was read" in db.sync(stream, running).configError())
        val resync: Sync = db.sync(stream, snapshot.state, resyncWhenInvalid = true)
        assertNull(resync.error)
        db.assertComplete("dbo.t", "id", resync)
    }

    // ---- helpers

    private fun BufferingOutputConsumer.lastStates(): List<AirbyteStateMessage> =
        states().associateBy { it.stream.streamDescriptor }.values.toList()

    companion object {
        private const val DISABLE = "ALTER TABLE dbo.t DISABLE CHANGE_TRACKING"
        private const val ENABLE = "ALTER TABLE dbo.t ENABLE CHANGE_TRACKING"

        private val server: ChangeTrackingTestServer by lazy { ChangeTrackingTestServer.shared }

        @JvmStatic
        @BeforeAll
        @Timeout(value = 300)
        fun startServer() {
            server
        }
    }
}
