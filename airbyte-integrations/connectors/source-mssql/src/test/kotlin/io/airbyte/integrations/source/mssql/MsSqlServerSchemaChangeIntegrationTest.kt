/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.command.CliRunnable
import io.airbyte.cdk.util.Jsons
import io.airbyte.integrations.source.mssql.ChangeTrackingTestDatabase as Database
import io.airbyte.integrations.source.mssql.ChangeTrackingTestSync as Sync
import io.airbyte.protocol.models.v0.AirbyteMessage
import io.airbyte.protocol.models.v0.AirbyteStateMessage
import io.airbyte.protocol.models.v0.AirbyteStream
import io.airbyte.protocol.models.v0.SyncMode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource

/** Changes to the columns of tracked tables, which SQL Server itself doesn't track. */
class MsSqlServerSchemaChangeIntegrationTest {

    /**
     * Each case is a table whose columns are changed after its first sync. Then there is a sync
     * with the catalog from before the change, one with the refreshed catalog, and one more. Before
     * each of them some rows are changed as well.
     *
     * All the tables are synced together, once for all the cases, because that is much faster.
     */
    enum class Case(
        val whatHappens: Outcome,
        /** How the connector describes the change. */
        val difference: String,
        /** `T` is the name of the table. */
        vararg val ddl: String,
    ) {
        ADD_NULLABLE(
            Outcome.READ_AGAIN_WITH_NEW_CATALOG,
            "column 'c' was added or selected",
            "ALTER TABLE T ADD c INT NULL",
        ),
        ADD_WITH_DEFAULT(
            Outcome.READ_AGAIN_WITH_NEW_CATALOG,
            "column 'c' was added or selected",
            "ALTER TABLE T ADD c INT NOT NULL DEFAULT 7",
        ),
        ADD_COMPUTED(
            Outcome.READ_AGAIN_WITH_NEW_CATALOG,
            "column 'c' was added or selected",
            "ALTER TABLE T ADD c AS v * 2",
        ),
        RENAME(
            Outcome.LEFT_OUT_THEN_READ_AGAIN,
            "column 'v' was renamed to 'w'",
            "EXEC sp_rename 'T.v', 'w', 'COLUMN'",
        ),
        RENAME_KEY(
            Outcome.LEFT_OUT_THEN_READ_AGAIN,
            "column 'id' was renamed to 'key'",
            "EXEC sp_rename 'T.id', 'key', 'COLUMN'",
        ),
        ANOTHER_AIRBYTE_TYPE(
            Outcome.LEFT_OUT_THEN_READ_AGAIN,
            "column 'v' was changed from int to varchar(20)",
            "ALTER TABLE T ALTER COLUMN v VARCHAR(20)",
        ),
        INTEGER_TO_NUMBER(
            Outcome.LEFT_OUT_THEN_READ_AGAIN,
            "column 'n' was changed from decimal(10,0) to decimal(12,2)",
            "ALTER TABLE T ALTER COLUMN n DECIMAL(12, 2)",
        ),

        // The catalog stays the same.
        SWAP_NAMES(
            Outcome.READ_AGAIN,
            "column 'v' was renamed to 'v2', column 'v2' was renamed to 'v'",
            "EXEC sp_rename 'T.v', 'x', 'COLUMN'",
            "EXEC sp_rename 'T.v2', 'v', 'COLUMN'",
            "EXEC sp_rename 'T.x', 'v2', 'COLUMN'",
        ),
        DROP_AND_ADD(
            Outcome.READ_AGAIN,
            "column 'v' was added or selected",
            "ALTER TABLE T DROP COLUMN v",
            "ALTER TABLE T ADD v INT",
        ),
        SMALLER_SCALE(
            Outcome.READ_AGAIN,
            "column 'd' was changed from decimal(10,4) to decimal(10,2)",
            "ALTER TABLE T ALTER COLUMN d DECIMAL(10, 2)",
        ),
        ROUNDED_TIME(
            Outcome.READ_AGAIN,
            "column 'ts' was changed from datetime2(7) to datetime2(3)",
            "ALTER TABLE T ALTER COLUMN ts DATETIME2(3)",
        ),
        CODE_PAGE(
            Outcome.READ_AGAIN,
            "column 's' was changed from nvarchar(10) to varchar(10)",
            "ALTER TABLE T ALTER COLUMN s VARCHAR(10)",
        ),
        // Blanks and zeros at the end are cut off without an error.
        SHORTER_VARCHAR(
            Outcome.READ_AGAIN,
            "column 'vc' was changed from varchar(20) to varchar(2)",
            "ALTER TABLE T ALTER COLUMN vc VARCHAR(2)",
        ),
        SHORTER_NVARCHAR(
            Outcome.READ_AGAIN,
            "column 's' was changed from nvarchar(10) to nvarchar(4)",
            "ALTER TABLE T ALTER COLUMN s NVARCHAR(4)",
        ),
        SHORTER_VARBINARY(
            Outcome.READ_AGAIN,
            "column 'vb' was changed from varbinary(10) to varbinary(1)",
            "ALTER TABLE T ALTER COLUMN vb VARBINARY(1)",
        ),
        TEXT_TO_VARCHAR(
            Outcome.READ_AGAIN,
            "column 'tx' was changed from text to varchar(1)",
            "ALTER TABLE T ALTER COLUMN tx VARCHAR(1)",
        ),
        LONGER_PADDING(
            Outcome.READ_AGAIN,
            "column 'ch' was changed from char(5) to char(8)",
            "ALTER TABLE T ALTER COLUMN ch CHAR(8)",
        ),
        WIDEN_INTEGER(
            Outcome.NOT_READ_AGAIN,
            "column 'v' was changed from int to bigint",
            "ALTER TABLE T ALTER COLUMN v BIGINT",
        ),
        WIDEN_DECIMAL(
            Outcome.NOT_READ_AGAIN,
            "column 'd' was changed from decimal(10,4) to numeric(12,5)",
            "ALTER TABLE T ALTER COLUMN d NUMERIC(12, 5)",
        ),
        TO_NVARCHAR(
            Outcome.NOT_READ_AGAIN,
            "column 'vc' was changed from varchar(20) to nvarchar(30)",
            "ALTER TABLE T ALTER COLUMN vc NVARCHAR(30)",
        ),
        LONGER_NVARCHAR(
            Outcome.NOT_READ_AGAIN,
            "column 's' was changed from nvarchar(10) to nvarchar(max)",
            "ALTER TABLE T ALTER COLUMN s NVARCHAR(MAX)",
        ),
        LONGER_VARCHAR(
            Outcome.NOT_READ_AGAIN,
            "column 'vc' was changed from varchar(20) to varchar(max)",
            "ALTER TABLE T ALTER COLUMN vc VARCHAR(MAX)",
        ),
        TEXT_TO_MAX(
            Outcome.NOT_READ_AGAIN,
            "column 'tx' was changed from text to varchar(max)",
            "ALTER TABLE T ALTER COLUMN tx VARCHAR(MAX)",
        ),
        ALIAS_TYPE(
            Outcome.NOT_READ_AGAIN,
            "",
            "CREATE TYPE dbo.an_alias FROM INT",
            "ALTER TABLE T ALTER COLUMN v an_alias",
        ),
        NOT_NULL_AND_INDEX(
            Outcome.NOT_READ_AGAIN,
            "",
            "ALTER TABLE T ALTER COLUMN v INT NOT NULL",
            "CREATE INDEX i ON T (v)",
        ),
        DROP(
            Outcome.LEFT_OUT_THEN_NOT_READ_AGAIN,
            "column 'v' is not synced any more",
            "ALTER TABLE T DROP COLUMN v",
        );

        val table: String = "t_" + name.lowercase()
        val key: String
            get() = if (this == RENAME_KEY) "key" else "id"
    }

    enum class Outcome {
        READ_AGAIN,
        READ_AGAIN_WITH_NEW_CATALOG,
        LEFT_OUT_THEN_READ_AGAIN,
        LEFT_OUT_THEN_NOT_READ_AGAIN,
        NOT_READ_AGAIN,
    }

    /** All the syncs of all the cases, by table. */
    private class CaseSyncs {
        private val db = Database("schema_change_cases")

        private fun execute(vararg sql: String) =
            db.execute(
                *Case.entries
                    .flatMap { case ->
                        sql.map { it.replaceTable(case.table).replace("[key]", "[${case.key}]") }
                    }
                    .toTypedArray(),
            )

        private fun discover(): List<AirbyteStream> =
            ChangeTrackingTestServer.shared.discover(db.name).values.toList()

        private fun states(vararg syncs: Map<String, Sync>): Map<String, JsonNode> =
            syncs.flatMap { it.entries }.mapNotNull { (k, v) -> v.state?.let { k to it } }.toMap()

        val first: Map<String, Sync>
        val withOldCatalog: Map<String, Sync>
        val withNewCatalog: Map<String, Sync>
        val next: Map<String, Sync>
        /** The tables at the end. */
        val snapshots: Map<String, Sync>
        val schemas: Map<String, ChangeTrackingSchema>
        /** The version up to which each sync reads. */
        val versions = mutableListOf<Long>()

        init {
            for (case in Case.entries) db.createTable(case.table, null)
            val oldCatalog: List<AirbyteStream> = discover()
            first = db.syncAll(oldCatalog)
            versions += db.currentVersion()

            for (case in Case.entries) {
                db.execute(*case.ddl.map { it.replaceTable(case.table) }.toTypedArray())
            }
            assertEquals(versions.last(), db.currentVersion(), "a change was tracked")
            schemas = Case.entries.associate { it.table to db.schema(it.table) }
            execute("DELETE FROM T WHERE [key] = 1", "UPDATE T SET v3 = 20 WHERE [key] = 2")
            withOldCatalog = db.syncAll(oldCatalog, states(first))
            versions += db.currentVersion()

            execute("DELETE FROM T WHERE [key] = 3", "UPDATE T SET v3 = 40 WHERE [key] = 4")
            val newCatalog: List<AirbyteStream> = discover()
            withNewCatalog = db.syncAll(newCatalog, states(first, withOldCatalog))
            versions += db.currentVersion()

            execute("UPDATE T SET v3 = 50 WHERE [key] = 5")
            next = db.syncAll(newCatalog, states(first, withOldCatalog, withNewCatalog))
            versions += db.currentVersion()
            snapshots = db.syncAll(newCatalog)
        }
    }

    @ParameterizedTest
    @EnumSource
    fun testChangeOfColumns(case: Case) {
        val first: Sync = caseSyncs.first.getValue(case.table)
        val withOldCatalog: Sync = caseSyncs.withOldCatalog.getValue(case.table)
        val withNewCatalog: Sync = caseSyncs.withNewCatalog.getValue(case.table)
        val next: Sync = caseSyncs.next.getValue(case.table)
        val schema: ChangeTrackingSchema = caseSyncs.schemas.getValue(case.table)
        val changes: ChangeTrackingSchema.Changes = schema.changesSince(savedSchema(first.state!!))
        val isLeftOut: Boolean =
            case.whatHappens == Outcome.LEFT_OUT_THEN_READ_AGAIN ||
                case.whatHappens == Outcome.LEFT_OUT_THEN_NOT_READ_AGAIN
        val isReadAgain: Boolean =
            case.whatHappens != Outcome.NOT_READ_AGAIN &&
                case.whatHappens != Outcome.LEFT_OUT_THEN_NOT_READ_AGAIN
        assertEquals(
            case.difference,
            (if (isReadAgain) changes.needRefresh else changes.others).joinToString(),
        )
        assertEquals(isReadAgain, changes.needRefresh.isNotEmpty())

        fun Sync.keys(isDelete: Boolean): List<Int> =
            records
                .filter { it["_ab_cdc_deleted_at"].isNull != isDelete }
                .map { it[case.key].asInt() }
                .sorted()
        // The changes, then the whole table at the version up to which they were read.
        fun assertReadAgain(sync: Sync, version: Long, deletes: List<Int>, rows: List<Int>) {
            assertNull(sync.error)
            assertEquals(deletes, sync.keys(isDelete = true))
            assertEquals(
                rows.map { it.toString() to version },
                sync.keysAndCursors(case.key).takeLast(rows.size).sortedBy { it.first },
            )
            val states: List<JsonNode> = sync.output.states().map { it.stream.streamState }
            assertEquals(2, states.size)
            assertEquals(case.key, states.first()["pk_name"].asText())
            assertFalse(states.first().has("pk_val"))
            assertFalse(states.last().has("pk_name"))
            for (state in states) {
                assertEquals(version, state["change_version"].asLong())
                assertEquals(schema, savedSchema(state))
            }
        }
        fun assertChangesOnly(sync: Sync, version: Long, deletes: List<Int>, upserts: List<Int>) {
            assertNull(sync.error)
            assertEquals(deletes, sync.keys(isDelete = true))
            assertEquals(upserts, sync.keys(isDelete = false))
            assertEquals(version, sync.changeVersion)
            assertEquals(1, sync.output.states().size)
        }

        val (_, version1: Long, version2: Long, version3: Long) = caseSyncs.versions
        if (isLeftOut) {
            assertTrue("dbo.${case.table}" in withOldCatalog.error!!.message)
            assertEquals(0, withOldCatalog.records.size)
            assertEquals(0, withOldCatalog.output.states().size)
        }
        when (case.whatHappens) {
            Outcome.READ_AGAIN -> {
                assertReadAgain(withOldCatalog, version1, listOf(1), listOf(2, 3, 4, 5))
                assertChangesOnly(withNewCatalog, version2, listOf(3), listOf(4))
            }
            Outcome.READ_AGAIN_WITH_NEW_CATALOG -> {
                assertChangesOnly(withOldCatalog, version1, listOf(1), listOf(2))
                assertFalse(withOldCatalog.records.any { it.has("c") })
                assertReadAgain(withNewCatalog, version2, listOf(3), listOf(2, 4, 5))
            }
            Outcome.LEFT_OUT_THEN_READ_AGAIN ->
                assertReadAgain(withNewCatalog, version2, listOf(1, 3), listOf(2, 4, 5))
            Outcome.LEFT_OUT_THEN_NOT_READ_AGAIN ->
                assertChangesOnly(withNewCatalog, version2, listOf(1, 3), listOf(2, 4))
            Outcome.NOT_READ_AGAIN -> {
                assertChangesOnly(withOldCatalog, version1, listOf(1), listOf(2))
                assertChangesOnly(withNewCatalog, version2, listOf(3), listOf(4))
            }
        }
        // The change doesn't count as one again.
        assertChangesOnly(next, version3, emptyList(), listOf(5))
        assertEquals(schema, savedSchema(next.state!!))
        // The destination knows the rows from before under another key.
        val known: List<Sync> = if (case == Case.RENAME_KEY) emptyList() else listOf(first)
        db.assertComplete(
            caseSyncs.snapshots.getValue(case.table),
            listOf(case.key),
            *(known + withOldCatalog + withNewCatalog + next).toTypedArray(),
        )
    }

    /** The state records which columns the rows were sent with. */
    @Test
    fun testDeselectedAndSelectedAgain() {
        val table = createTable("select")
        val all: AirbyteStream = db.stream(table)
        val some: AirbyteStream = db.stream(table)
        (some.jsonSchema["properties"] as ObjectNode).remove("v")
        val syncs = mutableListOf(db.sync(all))
        // Without any change in between, the rows are still up to date.
        assertEquals(0, db.sync(some, syncs.last().state).records.size)
        assertEquals(0, db.sync(all, syncs.last().state).records.size)

        db.execute(
            "UPDATE dbo.$table SET v = 20 WHERE id = 2",
            "DELETE FROM dbo.$table WHERE id = 1",
        )
        syncs += db.sync(some, syncs.last().state)
        assertEquals(2, syncs.last().records.size)
        assertFalse(syncs.last().records.any { it.has("v") })
        // This change would be lost if the state still had the column.
        db.execute("DELETE FROM dbo.$table WHERE id = 3")
        syncs += db.sync(all, syncs.last().state)
        assertEquals(1, syncs.last().numDeletes)
        assertEquals(4, syncs.last().records.size)
        assertContinues(table, "id", all, syncs)
    }

    /** Its state is kept, so the changes in the meantime are read. */
    @Test
    fun testStreamDeselectedAndSelectedAgain() {
        val tables: List<String> = listOf(createTable("stream a"), createTable("stream b"))
        val (a: AirbyteStream, b: AirbyteStream) = tables.map { db.stream(it) }
        fun read(streams: List<AirbyteStream>, states: List<AirbyteStateMessage>): CliRunnable =
            db.read(streams, states, listOf("_ab_cdc_cursor")).also { it.run() }
        fun CliRunnable.lastStates(): Map<String, AirbyteStateMessage> =
            results.states().associateBy { it.stream.streamDescriptor.name }
        var states: Map<String, AirbyteStateMessage> = read(listOf(a, b), emptyList()).lastStates()
        for (table in tables) {
            db.execute("DELETE FROM dbo.$table WHERE id = 1", "ALTER TABLE dbo.$table ADD c INT")
        }
        val onlyA: CliRunnable = read(listOf(a), states.values.toList())
        assertEquals(setOf(a.name), onlyA.results.records().map { it.stream }.toSet())
        states = states + onlyA.lastStates()
        for (table in tables) db.execute("UPDATE dbo.$table SET v = 20 WHERE id = 2")
        val both: CliRunnable = read(listOf(a, b), states.values.toList())
        assertEquals(
            listOf("${a.name} 2", "${b.name} 1", "${b.name} 2"),
            both.results.records().map { "${it.stream} ${it.data["id"]}" }.sorted(),
        )
    }

    // ---- interrupted

    /**
     * Interrupts the sync which reads the table again after one of its messages: 2 changes, a
     * state, 4 rows and another state. Until the last one the state must say that a snapshot is
     * owed, or old rows never get the new column.
     */
    @ParameterizedTest
    @CsvSource("2,false", "3,false", "3,true", "5,false", "8,false")
    fun testKilledWhileTheTableIsReadAgain(killAfter: Int, isChangedAgain: Boolean) {
        // Wide enough for each record to be flushed when it is read.
        val table = createTable("kill", "wide VARCHAR(MAX) DEFAULT REPLICATE('x', 8000)")
        val syncs = mutableListOf(db.sync(db.stream(table)))
        db.execute(
            "ALTER TABLE dbo.$table ADD c INT NOT NULL DEFAULT 7",
            "DELETE FROM dbo.$table WHERE id = 1",
            "UPDATE dbo.$table SET v = 20 WHERE id = 2",
        )
        val numMessages = AtomicInteger()
        syncs +=
            db.sync(db.stream(table), syncs.last().state) { _, message ->
                if (
                    (message.type == AirbyteMessage.Type.RECORD ||
                        message.type == AirbyteMessage.Type.STATE) &&
                        numMessages.incrementAndGet() == killAfter
                ) {
                    throw RuntimeException("killed")
                }
            }
        assertNotNull(syncs.last().error)
        val states: List<JsonNode> =
            syncs.last().output.states().map { it.stream.streamState }.distinct()
        assertEquals(if (killAfter < 3) 0 else if (killAfter < 8) 1 else 2, states.size)
        // The new column comes together with the snapshot which is owed.
        if (states.isNotEmpty()) {
            assertTrue("c" in savedSchema(states.first()).names())
            assertEquals("id", states.first()["pk_name"].asText())
            assertFalse(states.first().has("pk_val"))
        }
        // Rows which were already sent, and rows which were not.
        db.execute(
            "DELETE FROM dbo.$table WHERE id IN (2, 5)",
            "UPDATE dbo.$table SET v = 40 WHERE id = 4",
        )
        if (isChangedAgain) db.execute("ALTER TABLE dbo.$table ADD c2 INT NOT NULL DEFAULT 8")
        val stream: AirbyteStream = db.stream(table)
        syncs += db.sync(stream, states.lastOrNull() ?: syncs.first().state)
        assertNull(syncs.last().error)
        assertEquals(db.currentVersion(), syncs.last().changeVersion)
        assertContinues(table, "id", stream, syncs)
    }

    /**
     * A snapshot which was interrupted after row 2 starts again, but from the same version. Row 1
     * is deleted in between.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        textBlock =
            """
            add column     | ALTER TABLE T ADD c INT NOT NULL DEFAULT 7
            rename column  | EXEC sp_rename 'T.v', 'w', 'COLUMN'
            rename key     | EXEC sp_rename 'T.id', 'key', 'COLUMN'""",
    )
    fun testChangedWhileTheSnapshotIsInterrupted(case: String, ddl: String) {
        val table = createTable("interrupted $case")
        val key: String = if (case == "rename key") "key" else "id"
        val done: Sync = db.sync(db.stream(table))
        val running: ObjectNode = done.state!!.deepCopy()
        running.put("pk_name", "id").put("pk_val", 2)
        db.execute(ddl.replaceTable(table))
        db.execute("DELETE FROM dbo.$table WHERE [$key] = 1")
        val stream: AirbyteStream = db.stream(table)
        val sync: Sync = db.sync(stream, running)
        assertNull(sync.error)
        assertEquals(
            listOf("2", "3", "4", "5").map { it to done.changeVersion } +
                listOf("1" to db.currentVersion()),
            sync.keysAndCursors(key),
        )
        assertEquals(1, sync.numDeletes)
        // The new columns come with the version of the snapshot, and before its first row.
        val starting: JsonNode = sync.output.states().first().stream.streamState
        assertEquals(done.changeVersion, starting["change_version"].asLong())
        assertFalse(starting.has("pk_val"))
        assertEquals(db.schema(table), savedSchema(starting))
        assertContinues(table, key, stream, mutableListOf(sync))
    }

    /** What was selected changes, but the rows which were sent are up to date. */
    @Test
    fun testInterruptedSnapshotIsResumedWithFewerColumns() {
        val table = createTable("interrupted deselect")
        val stream: AirbyteStream = db.stream(table)
        val running: ObjectNode = db.sync(stream).state!!.deepCopy()
        running.put("pk_name", "id").put("pk_val", 2)
        val some: AirbyteStream = db.stream(table)
        (some.jsonSchema["properties"] as ObjectNode).remove("v")
        val sync: Sync = db.sync(some, running)
        assertEquals(listOf("3", "4", "5"), sync.keysAndCursors("id").map { it.first })
        assertTrue(sync.output.states().none { "v" in savedSchema(it.stream.streamState).names() })
        // Rows 3 to 5 don't have it.
        assertEquals(5, db.sync(stream, sync.state).records.size)
    }

    /**
     * The snapshot is split by the clustered index, which isn't the primary key here. The rows were
     * sent up to 9. With another type or another column, the rest may not be what comes after 9.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        textBlock =
            """
            INT         | ALTER TABLE T ALTER COLUMN c VARCHAR(9) NOT NULL
            VARCHAR(9)  | ALTER TABLE T ALTER COLUMN c NVARCHAR(9) NOT NULL
            INT         | EXEC sp_rename 'T.c', 'old', 'COLUMN'; ALTER TABLE T ADD c AS -old PERSISTED NOT NULL""",
    )
    fun testSplitColumnChangedWhileTheSnapshotIsInterrupted(type: String, ddl: String) {
        val table = "split_${ddl.hashCode().toUInt()}"
        db.createTable("dbo.$table", "id INT PRIMARY KEY NONCLUSTERED, c $type NOT NULL, v INT")
        db.execute(
            "CREATE UNIQUE CLUSTERED INDEX ci ON dbo.$table (c)",
            "INSERT INTO dbo.$table VALUES (1, 8, 1), (2, 9, 2), (3, 10, 3), (4, 11, 4)",
        )
        val running: ObjectNode = db.sync(db.stream(table)).state!!.deepCopy()
        running.put("pk_name", "c")
        if (type == "INT") running.put("pk_val", 9) else running.put("pk_val", "9")
        db.execute("DROP INDEX ci ON dbo.$table")
        db.execute(*ddl.split("; ").map { it.replaceTable(table) }.toTypedArray())
        db.execute(
            "CREATE UNIQUE CLUSTERED INDEX ci ON dbo.$table (c)",
            "DELETE FROM dbo.$table WHERE id = 1",
        )
        val sync: Sync = db.sync(db.stream(table), running)
        assertNull(sync.error)
        assertEquals(
            listOf("2", "3", "4").map { it to running["change_version"].asLong() },
            sync.keysAndCursors("id").take(3).sortedBy { it.first },
        )
        assertEquals(listOf("1" to db.currentVersion()), sync.keysAndCursors("id").drop(3))
        db.assertComplete("dbo.$table", "id", sync)
    }

    // ---- during the read

    /** Between the checks and the first row. SQL Server itself reports the error. */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        textBlock =
            """
            ALTER TABLE T DROP COLUMN v          | SQL Server cannot find a column of a table or view to sync.
            EXEC sp_rename 'T.v', 'w', 'COLUMN'  | SQL Server cannot find a column of a table or view to sync.
            DROP TABLE T                         | a required table or view does not exist in the database.""",
    )
    fun testColumnOrTableGoneDuringTheRead(ddl: String, expected: String) {
        val table = createTable("during ${ddl.hashCode().toUInt()}")
        val stream: AirbyteStream = db.stream(table)
        val isDone = AtomicBoolean()
        val sync: Sync =
            db.sync(stream) { _, message ->
                if (
                    message.type == AirbyteMessage.Type.STATE && isDone.compareAndSet(false, true)
                ) {
                    db.execute(ddl.replaceTable(table))
                }
            }
        assertTrue(expected in sync.configError(), sync.error!!.message)
        assertEquals(0, sync.records.size)
        assertEquals(1, sync.output.states().size)
        // Found before anything is read.
        val next: Sync = db.sync(stream, sync.state)
        assertTrue("dbo.$table" in next.configError(), next.error!!.message)
        assertEquals(0, next.output.states().size)
        if (ddl.startsWith("DROP")) return
        val refreshed: Sync = db.sync(db.stream(table), sync.state)
        assertNull(refreshed.error)
        db.assertComplete("dbo.$table", "id", refreshed)
    }

    /** The rows are complete for the catalog. The column comes with the next one. */
    @Test
    fun testColumnAddedDuringTheSnapshot() {
        val table = createTable("during add")
        val stream: AirbyteStream = db.stream(table)
        val isDone = AtomicBoolean()
        val snapshot: Sync =
            db.sync(stream) { _, message ->
                if (
                    message.type == AirbyteMessage.Type.STATE && isDone.compareAndSet(false, true)
                ) {
                    db.execute("ALTER TABLE dbo.$table ADD c INT NOT NULL DEFAULT 7")
                }
            }
        assertNull(snapshot.error)
        assertEquals(5, snapshot.records.size)
        assertEquals(0, db.sync(stream, snapshot.state).records.size)
        val refresh: Sync = db.sync(db.stream(table), snapshot.state)
        assertEquals(5, refresh.records.size)
        db.assertComplete("dbo.$table", "id", refresh)
    }

    /** The other methods get this error too. It was a system error before there was a rule. */
    @Test
    fun testViewOfAColumnWhichIsGoneWithoutChangeTracking() {
        val table = createTable("of view")
        db.execute("CREATE VIEW dbo.[$table view] AS SELECT id, v FROM dbo.$table")
        val stream: AirbyteStream = db.stream("$table view")
        db.execute("ALTER TABLE dbo.$table DROP COLUMN v")
        val sync: Sync =
            db.sync(
                stream,
                syncMode = SyncMode.FULL_REFRESH,
                cursorField = emptyList(),
                customize = { setIncrementalValue(UserDefinedCursor()) },
            )
        assertTrue("correct the view" in sync.configError(), sync.error!!.message)
    }

    // ---- helpers

    /** The CDK looks at every table of the database each time. */
    @AfterEach
    fun dropTables() {
        val tables: List<String> = db.query("SELECT name FROM sys.tables") { it.getString(1) }
        db.execute(*tables.map { "DROP TABLE dbo.[$it]" }.toTypedArray())
    }

    private fun createTable(case: String, moreColumns: String? = null): String =
        "t_${case.replace(' ', '_')}".also { db.createTable(it, moreColumns) }

    /** Whatever was changed doesn't count as a change again. */
    private fun assertContinues(
        table: String,
        key: String,
        stream: AirbyteStream,
        syncs: MutableList<Sync>,
    ) {
        db.execute("UPDATE dbo.$table SET v3 = v3 + 1 WHERE [$key] = 4")
        syncs += db.sync(stream, syncs.last().state)
        assertEquals(listOf("4" to db.currentVersion()), syncs.last().keysAndCursors(key))
        db.assertComplete("dbo.$table", key, *syncs.toTypedArray())
    }

    companion object {
        private lateinit var db: Database
        private val caseSyncs: CaseSyncs by lazy { CaseSyncs() }

        /** With five rows. */
        private fun Database.createTable(table: String, moreColumns: String?) {
            val columns =
                "id INT PRIMARY KEY, v INT, v2 INT DEFAULT -1, v3 INT DEFAULT 0, " +
                    "n DECIMAL(10, 0), d DECIMAL(10, 4), ts DATETIME2(7), s NVARCHAR(10), " +
                    "ch CHAR(5), vc VARCHAR(20), vb VARBINARY(10), tx TEXT"
            createTable("dbo.$table", listOfNotNull(columns, moreColumns).joinToString())
            execute(
                "INSERT INTO dbo.$table (id, v, n, d, ts, s, ch, vc, vb, tx) SELECT value, value, 5, " +
                    "1.2345, '2026-01-02T03:04:05.1234567', N'ключ  ', 'x', 'y  ', 0x0100, 'z  ' " +
                    "FROM GENERATE_SERIES(1, 5)",
            )
        }

        /** Of all the columns of the table. */
        private fun Database.schema(table: String): ChangeTrackingSchema = connect { connection ->
            val objectId: Int = query("SELECT OBJECT_ID('dbo.$table')").toInt()
            ChangeTrackingSchema(
                objectId,
                sideTableId("dbo.$table").toInt(),
                beginVersion("dbo.$table"),
                queryColumns(connection, objectId).values.map { it.first },
            )
        }

        private fun savedSchema(state: JsonNode): ChangeTrackingSchema =
            Jsons.treeToValue(state["schema"], ChangeTrackingSchema::class.java)

        private fun ChangeTrackingSchema.names(): List<String> = columns.map { it.name }

        private fun String.replaceTable(table: String): String =
            replace(Regex("\\bT\\b"), "dbo.$table")

        @JvmStatic
        @BeforeAll
        @Timeout(value = 300)
        fun createDatabase() {
            db = Database("schema_changes")
        }
    }
}
