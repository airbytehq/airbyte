/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.read.MODE_PROPERTY
import io.airbyte.integrations.source.mssql.SocketTestSync.Companion.normalize
import io.airbyte.integrations.source.mssql.SocketTestSync.Record
import io.airbyte.protocol.models.v0.AirbyteMessage
import io.airbyte.protocol.models.v0.AirbyteStateMessage
import io.airbyte.protocol.models.v0.AirbyteStream
import io.airbyte.protocol.models.v0.AirbyteStreamStatusTraceMessage.AirbyteStreamStatus
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.airbyte.protocol.models.v0.ConfiguredAirbyteStream
import io.airbyte.protocol.models.v0.SyncMode
import java.math.BigDecimal
import java.time.Duration
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** Syncs over sockets with the Change Tracking replication method. */
class MsSqlServerChangeTrackingSocketIntegrationTest {
    private val server: ChangeTrackingTestServer = ChangeTrackingTestServer.shared

    private inner class Tables(val db: ChangeTrackingTestDatabase, val format: String) {
        var numSockets = 1
        var jvmArguments: List<String> = emptyList()
        var states: Map<String, AirbyteStateMessage> = emptyMap()

        /** By stream and key. */
        private val destination = mutableMapOf<String, MutableMap<Any?, Record>>()

        fun discover(): Map<String, AirbyteStream> = server.discover(db.name)

        fun sync(
            streams: Collection<ConfiguredAirbyteStream>,
            customize: MsSqlServerSourceConfigurationSpecification.() -> Unit = {},
            connectAfter: Duration? = null,
            onRecord: (SocketTestSync, Record) -> Unit = { _, _ -> },
        ): SocketTestSync {
            val sync =
                SocketTestSync(
                    format,
                    server.config(db.name, customize),
                    ConfiguredAirbyteCatalog().withStreams(streams.toList()),
                    // The platform doesn't keep the state of a full refresh which is complete.
                    streams
                        .filter { it.syncMode == SyncMode.INCREMENTAL }
                        .mapNotNull { states[it.stream.name] },
                    numSockets,
                    jvmArguments,
                    onRecord,
                    connectAfter,
                )
            states = states + sync.committed()
            return sync
        }

        /** Like a destination which deduplicates. */
        fun apply(records: List<Record>) {
            for (record in records) {
                val rows = destination.getOrPut(record.stream) { mutableMapOf() }
                val key: Any? = record.data["ID"] ?: record.data["id"]
                val known: Record? = rows[key]
                if (known?.cursor == null || known.cursor!! <= record.cursor!!) rows[key] = record
            }
        }

        fun assertComplete(stream: AirbyteStream) {
            assertEquals(
                query(stream),
                destination[stream.name]
                    .orEmpty()
                    .values
                    .filterNot { it.isDelete }
                    .map { it.data.withoutMeta() }
                    .toSet(),
                stream.name,
            )
        }

        fun query(stream: AirbyteStream): Set<Map<String, Any?>> {
            val columns: Map<String, JsonNode> = stream.columns().filterKeys { it !in META }
            return db.query(
                    "SELECT ${columns.keys.joinToString { "[$it]" }} FROM dbo.[${stream.name}]",
                ) { rs ->
                    columns
                        .map { (name, type) ->
                            name to rs.getObject(name)?.let { normalize(type, it) }
                        }
                        .toMap()
                }
                .toSet()
        }
    }

    /**
     * In a protobuf record the values have no names, so that a missing or an extra one shifts those
     * after it. The meta columns come between the uppercase and the lowercase ones, and each has a
     * neighbor of the same type here, with which it could be confused.
     */
    @ParameterizedTest
    @CsvSource("JSONL,1,1", "PROTOBUF,1,1", "PROTOBUF,4,1", "JSONL,4,4", "PROTOBUF,4,4")
    fun testEveryKindOfStream(format: String, numSockets: Int, numConnections: Int) {
        val db = ChangeTrackingTestDatabase("ct_socket_${format}_${numSockets}_$numConnections")
        val tables = Tables(db, format)
        tables.numSockets = numSockets
        val mixed =
            "[ID] INT PRIMARY KEY, [Zed] INT, [_a] INT, [_b] NVARCHAR(20), [alpha] NVARCHAR(20), " +
                "[beta] INT, [amount] DECIMAL(9, 2), [flag] BIT, [at] DATETIME2(3)"
        val rowOf = { id: Int ->
            "($id, ${id}1, ${id}2, 'b$id', ${if (id % 3 == 0) "NULL" else "'alpha$id'"}, " +
                "${id}3, $id.5, ${id % 2}, '2026-01-02T03:04:05.00$id')"
        }
        for (table in listOf("Mixed", "Full", "Empty")) db.createTable("dbo.[$table]", mixed)
        db.execute("CREATE TABLE dbo.Untracked ($mixed)")
        db.createTable("dbo.lower", "id INT PRIMARY KEY, a INT, b NVARCHAR(20)")
        db.createTable("dbo.[UPPER]", "ID INT PRIMARY KEY, A INT, B NVARCHAR(20)")
        db.createTable("dbo.Keys", "[K] NVARCHAR(20) PRIMARY KEY, [ID] INT, [z] INT")
        for (table in listOf("Mixed", "Full", "Untracked")) {
            db.execute("INSERT INTO dbo.[$table] VALUES ${(1..5).joinToString { rowOf(it) }}")
        }
        for (table in listOf("lower", "UPPER")) {
            db.execute("INSERT INTO dbo.[$table] VALUES (1, 11, 'b1'), (2, 12, 'b2')")
        }
        db.execute("INSERT INTO dbo.Keys VALUES ('abc', 1, 1), ('def', 2, 2)")
        db.execute("CREATE VIEW dbo.AView AS SELECT * FROM dbo.Mixed")

        val tracked = listOf("Mixed", "lower", "UPPER", "Empty", "Keys")
        fun configured(): Map<String, ConfiguredAirbyteStream> =
            tables.discover().mapValues { (name, stream) ->
                when (name) {
                    in tracked -> stream.configured()
                    "Untracked" -> stream.configured(cursorField = listOf("beta"))
                    else -> stream.configured(SyncMode.FULL_REFRESH, emptyList())
                }
            }
        var streams: Map<String, ConfiguredAirbyteStream> = configured()
        assertEquals(tracked.toSet() + setOf("Full", "Untracked", "AView"), streams.keys)

        fun sync(): SocketTestSync {
            val before: Map<String, AirbyteStateMessage> = tables.states
            val sync: SocketTestSync = tables.sync(streams.values, { concurrency = numConnections })
            sync.assertAllCommitted()
            tables.apply(sync.records.filter { it.stream in tracked })
            for ((name, stream) in streams) {
                val records: List<Record> = sync.records.filter { it.stream == name }
                when (name) {
                    in tracked -> {
                        tables.assertComplete(stream.stream)
                        val from: Long = before[name]?.changeVersion ?: 0
                        for (record in records) {
                            assertTrue(
                                record.cursor!! in from..tables.states[name]!!.changeVersion,
                            )
                            OffsetDateTime.parse(record.data["_ab_cdc_updated_at"] as String)
                            if (record.isDelete) {
                                OffsetDateTime.parse(record.data["_ab_cdc_deleted_at"] as String)
                            }
                        }
                    }
                    "Untracked" -> Unit
                    else -> {
                        assertEquals(
                            tables.query(stream.stream),
                            records.map { it.data.withoutMeta() }.toSet(),
                        )
                        val meta = if (name == "Full") META else emptySet()
                        assertEquals(meta, stream.stream.columns().keys.intersect(META))
                        assertTrue(records.all { row -> meta.all { row.data[it] == null } })
                    }
                }
            }
            return sync
        }
        fun SocketTestSync.of(stream: String) = records.filter { it.stream == stream }

        val snapshot: SocketTestSync = sync()
        assertEquals(
            tables.query(streams["Untracked"]!!.stream),
            snapshot.of("Untracked").map { it.data }.toSet(),
        )
        assertEquals(
            setOf(tables.states["Mixed"]!!.changeVersion),
            snapshot.of("Mixed").map { it.cursor }.toSet(),
        )
        // First the state from before the snapshot, which covers no records.
        for (stream in tracked) {
            val states: List<AirbyteStateMessage> =
                snapshot.states
                    .filter { it.stream.streamDescriptor.name == stream }
                    .sortedBy { it.additionalProperties["id"] as Int }
            assertEquals(2, states.size)
            assertEquals(0.0, states.first().sourceStats.recordCount)
            assertNotNull(states.first().stream.streamState["pk_name"])
            assertNull(states.last().stream.streamState["pk_name"])
        }

        db.execute(
            "INSERT INTO dbo.Mixed VALUES ${rowOf(6)}",
            "UPDATE dbo.Mixed SET [Zed] = -1, [_a] = NULL WHERE ID = 2",
            "DELETE FROM dbo.Mixed WHERE ID = 3",
            "UPDATE dbo.lower SET a = -1 WHERE id = 1",
            "DELETE FROM dbo.lower WHERE id = 2",
            "UPDATE dbo.[UPPER] SET B = NULL WHERE ID = 1",
            "DELETE FROM dbo.[UPPER] WHERE ID = 2",
            "INSERT INTO dbo.Empty VALUES ${rowOf(1)}",
            "INSERT INTO dbo.Untracked VALUES ${rowOf(9)}",
            "UPDATE dbo.Keys SET K = 'ABC' WHERE ID = 1",
        )
        val changes: SocketTestSync = sync()
        assertEquals(3, changes.of("Mixed").size)
        val deleted: Record = changes.of("Mixed").single { it.isDelete }
        assertEquals(
            mapOf("ID" to BigDecimal(3)),
            deleted.data.withoutMeta().filterValues { it != null },
        )
        assertEquals(listOf(BigDecimal(9)), changes.of("Untracked").map { it.data["ID"] })
        assertEquals(
            setOf("abc" to true, "ABC" to false),
            changes.of("Keys").map { it.data["K"] to it.isDelete }.toSet(),
        )

        val nothing: SocketTestSync = sync()
        assertEquals(0, nothing.records.count { it.stream in tracked })

        db.execute(
            "ALTER TABLE dbo.Mixed ADD [Added] INT DEFAULT 5 WITH VALUES, [added2] INT",
            "DELETE FROM dbo.Mixed WHERE ID = 1",
        )
        streams = configured()
        val refresh: SocketTestSync = sync()
        assertEquals(
            setOf(BigDecimal(5)),
            refresh.of("Mixed").filterNot { it.isDelete }.map { it.data["Added"] }.toSet(),
        )
        assertEquals(1, refresh.of("Mixed").count { it.isDelete })
    }

    /** What the platform sends when the user deselects a column. */
    /** The destination takes longer to connect than the source needs to find out that. */
    @ParameterizedTest
    @CsvSource("JSONL,1", "PROTOBUF,4")
    fun testNothingToRead(format: String, numSockets: Int) {
        val db = ChangeTrackingTestDatabase("ct_socket_nothing_$format")
        val tables = Tables(db, format)
        tables.numSockets = numSockets
        for (table in listOf("a", "b")) {
            db.createTable("dbo.$table", "id INT PRIMARY KEY, v INT")
            db.execute("INSERT INTO dbo.$table VALUES (1, 1), (2, 2)")
        }
        val streams: List<ConfiguredAirbyteStream> =
            tables.discover().values.map { it.configured() }
        assertEquals(4, tables.sync(streams).records.size)
        val states: Map<String, AirbyteStateMessage> = tables.states

        val sync: SocketTestSync = tables.sync(streams, connectAfter = Duration.ofSeconds(5))

        assertEquals(emptyList<String>(), sync.errors)
        assertEquals(emptyList<Record>(), sync.records)
        assertEquals(states, tables.states)
        val completed: List<String> =
            sync.messages
                .filterIsInstance<AirbyteMessage>()
                .mapNotNull { it.trace?.streamStatus }
                .filter { it.status == AirbyteStreamStatus.COMPLETE }
                .map { it.streamDescriptor.name }
        assertEquals(listOf("a", "b"), completed.sorted())
    }

    private fun ConfiguredAirbyteStream.without(vararg columns: String): ConfiguredAirbyteStream {
        val properties = stream.jsonSchema["properties"] as ObjectNode
        for (column in columns) assertNotNull(properties.remove(column), column)
        return this
    }

    @ParameterizedTest
    @CsvSource(
        "JSONL,_ab_cdc_updated_at",
        "PROTOBUF,_ab_cdc_updated_at",
        "JSONL,Zed _b beta",
        "PROTOBUF,Zed _b beta",
    )
    fun testDeselectedColumns(format: String, deselected: String) {
        val columns: Array<String> = deselected.split(" ").toTypedArray()
        val db =
            ChangeTrackingTestDatabase(
                "ct_socket_deselect_${format}_${columns.size}" + columns.first().takeLast(10),
            )
        val tables = Tables(db, format)
        db.createTable(
            "dbo.t",
            "[ID] INT PRIMARY KEY, [Yes] INT, [Zed] INT, [_a] INT, [_b] NVARCHAR(20), " +
                "[alpha] NVARCHAR(20), [beta] INT, [gamma] INT",
        )
        db.execute("INSERT INTO dbo.t VALUES (1,2,3,4,'5','6',7,8), (11,12,13,14,'15','16',17,18)")
        val stream: ConfiguredAirbyteStream =
            tables.discover().getValue("t").configured().without(*columns)
        val snapshot: SocketTestSync = tables.sync(listOf(stream))
        snapshot.assertAllCommitted()
        assertEquals(
            tables.query(stream.stream),
            snapshot.records.map { it.data.withoutMeta() }.toSet(),
        )
        val v0: Long = tables.states["t"]!!.changeVersion
        db.execute("UPDATE dbo.t SET gamma = 0 WHERE ID = 1", "DELETE FROM dbo.t WHERE ID = 11")
        val changes: SocketTestSync = tables.sync(listOf(stream))
        changes.assertAllCommitted()
        for (sync in listOf(snapshot, changes)) {
            for (record in sync.records) {
                val isDelete: Boolean = sync == changes && record.data["ID"] == BigDecimal(11)
                assertEquals(
                    if (sync == snapshot) v0 else if (isDelete) v0 + 2 else v0 + 1,
                    record.cursor,
                )
                if ("_ab_cdc_updated_at" !in columns) {
                    OffsetDateTime.parse(record.data["_ab_cdc_updated_at"] as String)
                }
                assertEquals(isDelete, record.isDelete)
            }
        }
        val upsert: Record = changes.records.single { it.data["ID"] == BigDecimal(1) }
        assertEquals(tables.query(stream.stream).single(), upsert.data.withoutMeta())
        assertEquals(2, changes.records.size)
    }

    @ParameterizedTest
    @ValueSource(strings = ["JSONL", "PROTOBUF"])
    fun testDeselectedMetaColumnsWhichAreNeeded(format: String) {
        val db = ChangeTrackingTestDatabase("ct_socket_needed_$format")
        val tables = Tables(db, format)
        db.createTable("dbo.t", "[ID] INT PRIMARY KEY, [alpha] INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 2), (3, 4)")
        fun configured(syncMode: SyncMode, vararg deselected: String): ConfiguredAirbyteStream {
            val stream: AirbyteStream = tables.discover().getValue("t")
            return when (syncMode) {
                SyncMode.INCREMENTAL -> stream.configured()
                SyncMode.FULL_REFRESH -> stream.configured(syncMode, emptyList())
            }.without(*deselected)
        }
        val cursor =
            "Column '_ab_cdc_cursor' of table [dbo].[t] is not selected. The destination needs " +
                "it to keep the latest version of each row."
        val deletedAt =
            "Column '_ab_cdc_deleted_at' of table [dbo].[t] is not selected. Without it, " +
                "deletes can't be told apart from updates."
        fun assertFails(expected: String, vararg deselected: String) {
            val sync: SocketTestSync =
                tables.sync(listOf(configured(SyncMode.INCREMENTAL, *deselected)))
            assertEquals(listOf("config_error: $expected"), sync.errors)
            assertEquals(0, sync.records.size)
            assertEquals(0, sync.states.size)
        }
        fun assertAllFail() {
            val selectIt = "Select it again in the schema of the connection."
            val selectThem = "Select them again in the schema of the connection."
            assertFails("$cursor $selectIt", "_ab_cdc_cursor")
            assertFails("$deletedAt $selectIt", "_ab_cdc_deleted_at")
            assertFails("$cursor $deletedAt $selectThem", "_ab_cdc_cursor", "_ab_cdc_deleted_at")
        }
        assertAllFail()
        // Also when the column is deselected after the first sync.
        tables.sync(listOf(configured(SyncMode.INCREMENTAL))).assertAllCommitted()
        db.execute("DELETE FROM dbo.t WHERE ID = 3")
        assertAllFail()

        // This one has no deletes.
        val fullRefresh: ConfiguredAirbyteStream =
            configured(SyncMode.FULL_REFRESH, "_ab_cdc_deleted_at")
        val sync: SocketTestSync = tables.sync(listOf(fullRefresh))
        sync.assertAllCommitted()
        assertEquals(1, sync.records.size)
        assertEquals(
            tables.query(fullRefresh.stream),
            sync.records.map { it.data.withoutMeta() }.toSet(),
        )
    }

    /**
     * The checkpoint of the snapshot must arrive although the sync fails afterwards. Each time the
     * source finds out only when it has read the changes.
     */
    @ParameterizedTest
    @CsvSource(
        "JSONL,1,disabled",
        "PROTOBUF,1,disabled",
        "PROTOBUF,3,disabled",
        "PROTOBUF,1,disabled and enabled",
        "PROTOBUF,1,truncated",
        "PROTOBUF,1,dropped",
        "PROTOBUF,1,denied",
        "PROTOBUF,1,connection lost",
        "PROTOBUF,1,column dropped",
    )
    fun testLastStateBeforeAnError(format: String, numSockets: Int, case: String) {
        val db =
            ChangeTrackingTestDatabase(
                "ct_socket_error_${format}_${numSockets}_${case.replace(" ", "_")}",
            )
        val tables = Tables(db, format)
        tables.numSockets = numSockets
        // Too big for the buffers, so that the source waits for the test, but SQL Server doesn't.
        db.createTable("dbo.t", "ID INT PRIMARY KEY, v INT, wide VARCHAR(MAX)")
        db.execute("INSERT INTO dbo.t VALUES (1, 1, ''), (2, 2, '')")
        db.execute("GRANT SELECT TO ${ChangeTrackingTestServer.USER}")
        db.execute("GRANT VIEW CHANGE TRACKING ON dbo.t TO ${ChangeTrackingTestServer.USER}")
        val asUser: MsSqlServerSourceConfigurationSpecification.() -> Unit = {
            username = ChangeTrackingTestServer.USER
            password = ChangeTrackingTestServer.PASSWORD
        }
        val streams = listOf(tables.discover().getValue("t").configured())
        val snapshot: SocketTestSync = tables.sync(streams, asUser)
        snapshot.assertAllCommitted()
        tables.apply(snapshot.records)
        // Enough for SQL Server to be still sending them when its connection is lost.
        if (case == "connection lost") {
            db.execute(
                "INSERT INTO dbo.t (ID, v) SELECT n + 2, v FROM ($NUMBERS) AS t (n, v) WHERE n <= 60",
            )
        }
        db.execute(
            "UPDATE dbo.t SET v = 3, wide = REPLICATE(CAST('x' AS VARCHAR(MAX)), 300000)",
        )
        // An unfinished snapshot, to have a checkpoint and then the changes in the same sync.
        val state: AirbyteStateMessage = tables.states.getValue("t")
        (state.stream.streamState as ObjectNode).put("pk_name", "ID").put("pk_val", 1)
        val v0: Long = state.changeVersion
        var isDone = false
        val failed: SocketTestSync =
            tables.sync(streams, asUser) { _, record ->
                if ((record.cursor ?: 0) > v0 && !isDone) {
                    isDone = true
                    when (case) {
                        "disabled" -> db.execute(DISABLE)
                        "disabled and enabled" -> db.execute(DISABLE, ENABLE)
                        "truncated" -> db.execute("TRUNCATE TABLE dbo.t")
                        "dropped" -> db.execute("DROP TABLE dbo.t")
                        "denied" ->
                            db.execute(
                                "DENY VIEW CHANGE TRACKING ON dbo.t TO " +
                                    ChangeTrackingTestServer.USER,
                            )
                        "column dropped" -> db.execute("ALTER TABLE dbo.t DROP COLUMN v")
                        "connection lost" -> killSessions(db)
                    }
                }
            }
        assertTrue(isDone)
        if (case == "column dropped") {
            // Nothing to notice before the next sync.
            failed.assertAllCommitted()
            assertEquals(2, failed.states.size)
            return
        }
        assertEquals(1, failed.errors.size)
        // Only that of the snapshot, at the version from before it.
        assertEquals(1, failed.states.size)
        val committed: JsonNode = tables.states.getValue("t").stream.streamState
        assertNull(committed["pk_name"])
        assertEquals(v0, committed["change_version"].asLong())
        if (case == "connection lost") {
            // Up to version 1.4.1 of the CDK, the last record is of the row which was being read
            // and has no values, not even a cursor. Remove the filter with version 1.4.2.
            tables.apply(failed.records.filter { it.cursor != null })
            val next: SocketTestSync = tables.sync(streams, asUser)
            next.assertAllCommitted()
            tables.apply(next.records)
            tables.assertComplete(streams.single().stream)
        }
    }

    private fun killSessions(db: ChangeTrackingTestDatabase) {
        server.connect("master") { conn ->
            val ids: List<Int> =
                conn.createStatement().use { stmt ->
                    stmt
                        .executeQuery(
                            "SELECT session_id FROM sys.dm_exec_sessions " +
                                "WHERE login_name = '${ChangeTrackingTestServer.USER}' " +
                                "AND database_id = DB_ID('${db.name}') " +
                                "AND program_name LIKE '%JDBC%'",
                        )
                        .use { rs -> buildList { while (rs.next()) add(rs.getInt(1)) } }
                }
            for (id in ids) conn.createStatement().use { it.execute("KILL $id") }
        }
    }

    /** The state from before the snapshot has to be there before any row. */
    @ParameterizedTest
    @ValueSource(strings = ["JSONL", "PROTOBUF"])
    fun testKilledBeforeTheFirstPartitionEnds(format: String) {
        val db = ChangeTrackingTestDatabase("ct_socket_kill_early_$format")
        val tables = Tables(db, format)
        db.createTable("dbo.t", "ID INT PRIMARY KEY, v INT, wide CHAR(8000) DEFAULT 'x'")
        db.execute("INSERT INTO dbo.t (ID, v) $NUMBERS")
        val v0: Long = db.currentVersion()
        val streams = listOf(tables.discover().getValue("t").configured())
        val killed: SocketTestSync =
            tables.sync(streams) { sync, _ -> if (sync.records.size == 5) sync.kill() }
        assertEquals(5, killed.records.size)
        assertEquals(1, killed.states.size)
        val firstData: Any =
            killed.messages.first { it is Record || (it as AirbyteMessage).state != null }
        assertEquals(killed.states.single(), (firstData as? AirbyteMessage)?.state)
        val committed: JsonNode = tables.states.getValue("t").stream.streamState
        assertEquals(v0, committed["change_version"].asLong())
        assertEquals("ID", committed["pk_name"].asText())
        assertNull(committed["pk_val"])
        tables.apply(killed.records)
        db.execute("DELETE FROM dbo.t WHERE ID = ${killed.records.first().data["ID"]}")
        val next: SocketTestSync = tables.sync(streams)
        next.assertAllCommitted()
        tables.apply(next.records)
        tables.assertComplete(streams.single().stream)
    }

    /**
     * All the streams start at once, and each needs a connection to find out where to start from.
     * Without taking turns there are about as many as streams.
     */
    @Test
    fun testManyStreamsWithOneConnection() {
        val db = ChangeTrackingTestDatabase("ct_socket_many")
        val tables = Tables(db, "PROTOBUF")
        val names: List<String> = (1..30).map { "t$it" }
        for (name in names) db.createTable("dbo.$name", "ID INT PRIMARY KEY, v INT")
        db.execute(*names.map { "INSERT INTO dbo.$it VALUES (1, 1), (2, 2)" }.toTypedArray())
        db.execute(
            "GRANT SELECT, VIEW CHANGE TRACKING ON SCHEMA::dbo TO ${ChangeTrackingTestServer.USER}",
        )
        val streams: List<ConfiguredAirbyteStream> =
            tables.discover().values.map { it.configured() }
        assertEquals(names.toSet(), streams.map { it.stream.name }.toSet())
        for (isSnapshot in listOf(true, false)) {
            lateinit var sync: SocketTestSync
            val numSessions: Int =
                maxSessions(db) {
                    sync =
                        tables.sync(
                            streams,
                            {
                                username = ChangeTrackingTestServer.USER
                                password = ChangeTrackingTestServer.PASSWORD
                                concurrency = 1
                            },
                        )
                }
            sync.assertAllCommitted()
            assertEquals(2 * names.size, sync.records.size)
            assertEquals(if (isSnapshot) 0 else names.size, sync.records.count { it.isDelete })
            tables.apply(sync.records)
            for (stream in streams) tables.assertComplete(stream.stream)
            // One is for the metadata and stays open. SQL Server may take a moment to notice that
            // the one of the stream before was closed.
            assertTrue(numSessions in 1..4, "$numSessions")
            db.execute(
                *names
                    .flatMap {
                        listOf(
                            "DELETE FROM dbo.$it WHERE ID = 1",
                            "UPDATE dbo.$it SET v = 3 WHERE ID = 2",
                        )
                    }
                    .toTypedArray(),
            )
        }
    }

    /** The most connections of [ChangeTrackingTestServer.USER] at the same time in [block]. */
    private fun maxSessions(db: ChangeTrackingTestDatabase, block: () -> Unit): Int {
        val isDone = AtomicBoolean()
        var max = 0
        val sampler = thread {
            server.connect("master") { conn ->
                conn
                    .prepareStatement(
                        "SELECT COUNT(*) FROM sys.dm_exec_sessions " +
                            "WHERE login_name = ? AND database_id = DB_ID(?)",
                    )
                    .use { stmt ->
                        stmt.setString(1, ChangeTrackingTestServer.USER)
                        stmt.setString(2, db.name)
                        while (!isDone.get()) {
                            stmt.executeQuery().use { rs ->
                                rs.next()
                                max = maxOf(max, rs.getInt(1))
                            }
                            Thread.sleep(1)
                        }
                    }
            }
        }
        try {
            block()
        } finally {
            isDone.set(true)
            sampler.join()
        }
        return max
    }

    /** That mode samples the table first and takes an empty one for up to date. */
    @Test
    fun testSequentialModeIsRefused() {
        val db = ChangeTrackingTestDatabase("ct_socket_sequential")
        val tables = Tables(db, "PROTOBUF")
        db.createTable("dbo.t", "ID INT PRIMARY KEY, v INT")
        db.execute("INSERT INTO dbo.t VALUES (1, 1)")
        val streams = listOf(tables.discover().getValue("t").configured())
        tables.sync(streams).assertAllCommitted()
        db.execute("DELETE FROM dbo.t")
        tables.jvmArguments = listOf("-D$MODE_PROPERTY=sequential")
        val refused: SocketTestSync = tables.sync(streams)
        assertEquals(1, refused.errors.size)
        assertTrue("sequential mode" in refused.errors.single(), refused.errors.single())
        assertEquals(0, refused.records.size)
        assertEquals(0, refused.states.size)
        tables.jvmArguments = emptyList()
        assertTrue(tables.sync(streams).records.single().isDelete)
    }

    /**
     * Snapshots in several partitions and through several sockets at once, killed again and again
     * while the tables change. A destination may or may not have kept the records which no
     * committed state covers.
     */
    @ParameterizedTest
    @CsvSource("JSONL,3", "PROTOBUF,3", "PROTOBUF,1")
    fun testKilledSnapshotsOverSeveralSockets(format: String, numSockets: Int) {
        val db = ChangeTrackingTestDatabase("ct_socket_kill_${format}_$numSockets")
        val names = listOf("One", "Two")
        for (table in names) {
            db.createTable(
                "dbo.[$table]",
                "[ID] INT PRIMARY KEY, [v] INT, [Wide] CHAR(4000) DEFAULT 'x'",
            )
            repeat(10) { i ->
                db.execute(
                    "INSERT INTO dbo.[$table] ([ID], [v]) " +
                        "SELECT n + ${i * 1000}, v FROM ($NUMBERS) AS t (n, v)",
                )
            }
        }
        val all = Tables(db, format)
        val onlyCommitted = Tables(db, format)
        val streams = names.map { all.discover().getValue(it).configured() }
        var numKills = 0
        var numStatesInTheMiddle = 0
        var maxPartitions = 0
        for (i in 1..12) {
            val isLast: Boolean = i == 12
            all.numSockets = numSockets
            val sync: SocketTestSync =
                all.sync(
                    streams,
                    {
                        checkpointTargetIntervalSeconds = 1
                        concurrency = 10
                    },
                ) { sync, _ ->
                    if (!isLast && sync.records.size == 2500) sync.kill()
                }
            all.apply(sync.records)
            onlyCommitted.apply(sync.committedRecords())
            numStatesInTheMiddle +=
                sync.committed().values.count { it.stream.streamState.hasNonNull("pk_val") }
            maxPartitions = maxOf(maxPartitions, sync.records.map { it.partitionId }.toSet().size)
            if (sync.records.size == 2500) {
                numKills++
                for (table in names) {
                    db.execute(
                        "DELETE FROM dbo.[$table] WHERE [ID] % 1000 = $i",
                        "UPDATE dbo.[$table] SET [v] = $i WHERE [ID] % 1000 BETWEEN $i AND ${i + 5}",
                        "INSERT INTO dbo.[$table] ([ID], [v]) VALUES (${100000 - i}, 0)",
                    )
                }
            } else {
                sync.assertAllCommitted()
            }
        }
        assertTrue(numKills > 3)
        assertTrue(numStatesInTheMiddle > 3)
        assertTrue(maxPartitions > numSockets)
        for (stream in streams) {
            all.assertComplete(stream.stream)
            onlyCommitted.assertComplete(stream.stream)
        }
    }

    companion object {
        private const val DISABLE = "ALTER TABLE dbo.t DISABLE CHANGE_TRACKING"
        private const val ENABLE = "ALTER TABLE dbo.t ENABLE CHANGE_TRACKING"
        private val META = setOf("_ab_cdc_cursor", "_ab_cdc_updated_at", "_ab_cdc_deleted_at")

        /** The numbers from 1 to 1000 in two columns. */
        private const val NUMBERS =
            "SELECT TOP 1000 ROW_NUMBER() OVER (ORDER BY (SELECT NULL)), " +
                "ROW_NUMBER() OVER (ORDER BY (SELECT NULL)) " +
                "FROM sys.all_objects a CROSS JOIN sys.all_objects b"

        private val AirbyteStateMessage.changeVersion: Long
            get() = stream.streamState["change_version"].asLong()

        private fun AirbyteStream.columns(): Map<String, JsonNode> =
            jsonSchema["properties"].properties().associate { it.key to it.value }

        private fun Map<String, Any?>.withoutMeta(): Map<String, Any?> = filterKeys {
            it !in META
        }
    }
}
