/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.command.CliRunnable
import io.airbyte.cdk.command.CliRunner
import io.airbyte.cdk.util.Jsons
import io.airbyte.integrations.source.mssql.ChangeTrackingTestDatabase as Database
import io.airbyte.integrations.source.mssql.ChangeTrackingTestSync as Sync
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage.FailureType
import io.airbyte.protocol.models.v0.AirbyteStateMessage
import io.airbyte.protocol.models.v0.AirbyteStream
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.airbyte.protocol.models.v0.SyncMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** States which were saved with another update method, sync mode or version of the connector. */
class MsSqlServerStateMismatchIntegrationTest {

    /** The state of a snapshot would otherwise be resumed, without the rows up to there. */
    @ParameterizedTest
    @CsvSource("true,true", "true,false", "false,true", "false,false")
    fun testFullRefreshIgnoresChangeTrackingState(isTracking: Boolean, isRunning: Boolean) {
        val states: List<JsonNode?> = listOf(if (isRunning) running else done)
        for (state in states + listOf(null)) {
            val sync: Sync =
                sync(
                    state,
                    listOf(),
                    if (isTracking) ChangeTracking() else UserDefinedCursor(),
                    SyncMode.FULL_REFRESH,
                )
            assertNull(sync.error)
            assertEquals(listOf(1, 2, 3, 4), sync.records.map { it["id"].asInt() })
            // From here on it is resumed as usual.
            assertEquals("primary_key", sync.state!!["state_type"].asText())
            assertEquals(4, sync.state["pk_val"].asInt())
        }
    }

    /** Otherwise nothing or only a part of the table would be read, without any error. */
    @ParameterizedTest
    @CsvSource("true,true", "true,false", "false,true", "false,false")
    fun testChangeTrackingStateWithACursorColumn(isTracking: Boolean, isRunning: Boolean) {
        val sync: Sync =
            sync(
                if (isRunning) running else done,
                listOf("v"),
                if (isTracking) ChangeTracking() else UserDefinedCursor(),
            )
        assertEquals(
            "The saved state of stream 'dbo.t' comes from a sync with Change Tracking, but " +
                if (isTracking) {
                    "the stream is now configured to use cursor column 'v'. This happens when " +
                        "Change Tracking was disabled on the table and the source schema was " +
                        "refreshed. Refresh the stream and remove its existing records to read the " +
                        "whole table again."
                } else {
                    "the update method of the source is now 'Scan Changes with User Defined " +
                        "Cursor'. Clear the connection's data to reset its state, then sync again."
                },
            sync.configError(),
        )
        assertEquals(0, sync.records.size)
        assertEquals(0, sync.output.states().size)
    }

    /** From every method and in every sync mode. */
    @Test
    fun testUnknownStateType() {
        val state: JsonNode =
            Jsons.readTree("""{"version":4,"state_type":"something_new","pk_name":"id"}""")
        for ((method, cursorField, syncMode) in
            listOf(
                Triple(ChangeTracking(), listOf("_ab_cdc_cursor"), SyncMode.INCREMENTAL),
                Triple(ChangeTracking(), listOf("v"), SyncMode.INCREMENTAL),
                Triple(UserDefinedCursor(), listOf("v"), SyncMode.INCREMENTAL),
                Triple(ChangeTracking(), listOf(), SyncMode.FULL_REFRESH),
                Triple(UserDefinedCursor(), listOf(), SyncMode.FULL_REFRESH),
            )) {
            val sync: Sync = sync(state, cursorField, method, syncMode)
            assertEquals(
                "The saved state of stream 'dbo.t' has the type 'something_new', which this " +
                    "version of the connector does not know. This happens when the state was " +
                    "saved by a newer version. Upgrade the connector, or refresh the stream " +
                    "and remove its existing records.",
                sync.configError(),
            )
            assertEquals(0, sync.records.size)
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun testFullRefreshStateWithChangeTracking(isDone: Boolean) {
        val method = ChangeTracking()
        val fullRefresh: Sync = sync(null, listOf(), method, SyncMode.FULL_REFRESH)
        val sync: Sync =
            sync(
                if (isDone) MsSqlServerJdbcStreamStateValue.snapshotCompleted
                else fullRefresh.state,
                listOf("_ab_cdc_cursor"),
                method,
            )
        assertEquals(
            "Stream 'dbo.t' is configured to use Change Tracking, but its saved state comes " +
                "from a full refresh. This happens when the sync mode was changed from full " +
                "refresh to incremental. Refresh the stream and remove its existing records to " +
                "read the whole table again.",
            sync.configError(),
        )
        assertEquals(0, sync.records.size)
        assertEquals(0, sync.output.states().size)
    }

    /** Clearing the data removes the state, so that the next sync starts from nothing. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun testSwitchBetweenCursorAndChangeTracking(isToChangeTracking: Boolean) {
        fun sync(isTracking: Boolean, state: JsonNode?): Sync =
            if (isTracking) sync(state, listOf("_ab_cdc_cursor"), ChangeTracking())
            else sync(state, listOf("v"), UserDefinedCursor())
        val before: Sync = sync(!isToChangeTracking, null)
        assertNull(before.error)
        val failed: Sync = sync(isToChangeTracking, before.state)
        if (isToChangeTracking) {
            assertEquals(
                "Stream 'dbo.t' is configured to use Change Tracking, but its saved state comes " +
                    "from a sync with a cursor column. This happens when the update method was " +
                    "changed or when Change Tracking was enabled on the table. Refresh the " +
                    "stream and remove its existing records to read the whole table again.",
                failed.configError(),
            )
        } else {
            assertTrue("Scan Changes with User Defined Cursor" in failed.configError())
        }
        assertEquals(0, failed.records.size)
        assertEquals(0, failed.output.states().size)
        // Switching back without clearing anything is fine as well.
        assertEquals(0, sync(!isToChangeTracking, before.state).records.size)

        val after: Sync = sync(isToChangeTracking, null)
        assertNull(after.error)
        assertEquals(4, after.records.size)
        assertEquals(0, sync(isToChangeTracking, after.state).records.size)
    }

    /** The CDK refuses these: the state of CDC is global and the one of the others isn't. */
    @Test
    fun testSwitchBetweenCdcAndChangeTracking() {
        val db = Database("mismatch_cdc")
        db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
        db.execute(
            "INSERT INTO dbo.t VALUES (1, 1), (2, 2)",
            "EXEC sys.sp_cdc_enable_db",
            "EXEC sys.sp_cdc_enable_table @source_schema = 'dbo', @source_name = 't', " +
                "@role_name = NULL",
            // The capture job doesn't run in the container.
            "EXEC sys.sp_cdc_scan",
        )
        fun read(
            method: IncrementalConfigurationSpecification,
            states: List<AirbyteStateMessage>,
        ): CliRunnable {
            val config: MsSqlServerSourceConfigurationSpecification =
                ChangeTrackingTestServer.shared.config(db.name) { setIncrementalValue(method) }
            val stream: AirbyteStream =
                CliRunner.source("discover", config).run().catalogs().single().streams.single {
                    it.name == "t"
                }
            return CliRunner.source(
                    "read",
                    config,
                    ConfiguredAirbyteCatalog().withStreams(listOf(stream.configured())),
                    states,
                )
                .also { runCatching { it.run() } }
        }
        val fromCdc: AirbyteStateMessage = read(Cdc(), emptyList()).results.states().last()
        assertEquals(AirbyteStateMessage.AirbyteStateType.GLOBAL, fromCdc.type)
        val fromChangeTracking: AirbyteStateMessage =
            read(ChangeTracking(), emptyList()).results.states().last()
        for ((method, state, expected) in
            listOf(
                Triple(ChangeTracking(), fromCdc, "changed from CDC to another one"),
                Triple(Cdc(), fromChangeTracking, "Clear the connection's data"),
            )) {
            val cli: CliRunnable = read(method, listOf(state))
            val error = cli.results.errors().single()
            assertEquals(FailureType.CONFIG_ERROR, error.failureType, "$error")
            assertTrue(expected in error.message, error.message)
            assertEquals(0, cli.results.records().size)
            assertEquals(0, cli.results.states().size)
            // After the data is cleared.
            assertEquals(2, read(method, emptyList()).results.records().size)
        }
    }

    /** Untracked tables have a cursor column, and their states are the same as without tracking. */
    @Test
    fun testUntrackedTableWithCursorState() {
        val cursor = listOf("v")
        for ((first, second) in
            listOf(
                ChangeTracking() to ChangeTracking(),
                ChangeTracking() to UserDefinedCursor(),
                UserDefinedCursor() to ChangeTracking(),
            )) {
            fun sync(state: JsonNode?, method: IncrementalConfigurationSpecification): Sync =
                db.sync(
                    db.stream("untracked"),
                    state,
                    cursorField = cursor,
                    customize = { setIncrementalValue(method) },
                )
            val snapshot: Sync = sync(null, first)
            val next = snapshot.records.size + 1
            db.execute("INSERT INTO dbo.untracked VALUES ($next, $next)")
            val changes: Sync = sync(snapshot.state, second)
            assertNull(changes.error)
            assertEquals(listOf(next), changes.records.map { it["id"].asInt() })
        }
    }

    private fun sync(
        state: JsonNode?,
        cursorField: List<String>,
        method: IncrementalConfigurationSpecification,
        syncMode: SyncMode = SyncMode.INCREMENTAL,
    ): Sync =
        db.sync(
            stream,
            state,
            syncMode = syncMode,
            cursorField = cursorField,
            customize = { setIncrementalValue(method) },
        )

    companion object {
        private lateinit var db: Database
        private lateinit var stream: AirbyteStream
        /** Both of them from before the last row was inserted. */
        private lateinit var done: JsonNode
        private lateinit var running: JsonNode

        @JvmStatic
        @BeforeAll
        @Timeout(value = 300)
        fun createTables() {
            db = Database("mismatch")
            db.createTable("dbo.t", "id INT PRIMARY KEY, v INT")
            db.execute("INSERT INTO dbo.t VALUES (1, 1), (2, 2), (3, 3)")
            stream = db.stream("t")
            done = db.sync(stream).state!!
            running = done.deepCopy<ObjectNode>().put("pk_name", "id").put("pk_val", 2)
            db.execute(
                "INSERT INTO dbo.t VALUES (4, 4)",
                "CREATE TABLE dbo.untracked (id INT PRIMARY KEY, v INT)",
                "INSERT INTO dbo.untracked VALUES (1, 1)",
            )
        }
    }
}
