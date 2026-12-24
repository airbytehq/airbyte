/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.ClockFactory
import io.airbyte.cdk.command.CliRunnable
import io.airbyte.cdk.command.CliRunner
import io.airbyte.cdk.output.BufferingOutputConsumer
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.SPECIAL_NAME
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.SPECIAL_TABLE
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage.FailureType
import io.airbyte.protocol.models.v0.AirbyteMessage
import io.airbyte.protocol.models.v0.AirbyteRecordMessage
import io.airbyte.protocol.models.v0.AirbyteStateMessage
import io.airbyte.protocol.models.v0.AirbyteStream
import io.airbyte.protocol.models.v0.AirbyteStreamState
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.airbyte.protocol.models.v0.StreamDescriptor
import io.airbyte.protocol.models.v0.SyncMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/** What a READ of one stream gave. */
class ChangeTrackingTestSync(
    val output: BufferingOutputConsumer,
    /** Whether the stream is a tracked table which is read incrementally. */
    isTracked: Boolean,
    isConcurrent: Boolean,
) {
    val records: List<JsonNode> = output.records().map { it.data }
    val state: JsonNode? = output.states().lastOrNull()?.stream?.streamState
    val changeVersion: Long
        get() = state!!["change_version"].asLong()

    val numDeletes: Int = records.count { it.hasNonNull("_ab_cdc_deleted_at") }
    val error: AirbyteErrorTraceMessage? = output.errors().singleOrNull()

    init {
        // Holds for every sync of a tracked table, no matter what it is for.
        if (isTracked) validate(isConcurrent)
    }

    private fun validate(isConcurrent: Boolean) {
        val pending = mutableListOf<AirbyteRecordMessage>()
        var lastState: AirbyteStateMessage? = null
        for (message in output.messages()) {
            if (message.type == AirbyteMessage.Type.RECORD) {
                val data: JsonNode = message.record.data
                assertTrue(data["_ab_cdc_cursor"].isIntegralNumber, "$data")
                assertTrue(data["_ab_cdc_cursor"].asLong() >= 0, "$data")
                assertTrue(data["_ab_cdc_updated_at"].isTextual, "$data")
                assertTrue(data.has("_ab_cdc_deleted_at"), "$data")
                pending += message.record
            } else if (message.type == AirbyteMessage.Type.STATE) {
                val version: Long = message.state.stream.streamState["change_version"].asLong()
                assertTrue(pending.all { it.data["_ab_cdc_cursor"].asLong() <= version })
                // A sync which is killed when it emits a state emits it again.
                if (!isConcurrent && (error == null || message.state != lastState)) {
                    assertEquals(
                        pending.size.toDouble(),
                        message.state.sourceStats.recordCount,
                        "record count of the state",
                    )
                }
                pending.clear()
                lastState = message.state
            }
        }
        if (error == null) {
            assertEquals(
                records.size.toDouble(),
                output.states().sumOf { it.sourceStats.recordCount },
                "record count of all the states",
            )
        }
    }

    fun keysAndCursors(key: String): List<Pair<String, Long>> = records.map {
        it[key].asText() to it["_ab_cdc_cursor"].asLong()
    }

    fun configError(): String {
        assertEquals(FailureType.CONFIG_ERROR, error?.failureType, "$error")
        return error!!.message
    }
}

/** A database on [ChangeTrackingTestServer.shared] and the syncs of its tables. */
class ChangeTrackingTestDatabase(
    val name: String,
    changeTracking: String = "CHANGE_RETENTION = 7 DAYS",
) {
    private val server: ChangeTrackingTestServer = ChangeTrackingTestServer.shared

    init {
        server.createDatabase(name, changeTracking)
    }

    fun execute(vararg sql: String) = server.execute(name, *sql)

    fun <T> connect(block: (java.sql.Connection) -> T): T = server.connect(name, block)

    fun createTable(table: String, columns: String) =
        execute("CREATE TABLE $table ($columns)", "ALTER TABLE $table ENABLE CHANGE_TRACKING")

    fun <T> query(sql: String, read: (java.sql.ResultSet) -> T): List<T> = connect { conn ->
        conn.createStatement().use { stmt ->
            stmt.executeQuery(sql).use { rs -> buildList { while (rs.next()) add(read(rs)) } }
        }
    }

    fun query(sql: String): Long = query(sql) { it.getLong(1) }.single()

    fun currentVersion(): Long = query("SELECT CHANGE_TRACKING_CURRENT_VERSION()")

    fun minValidVersion(table: String): Long =
        query("SELECT CHANGE_TRACKING_MIN_VALID_VERSION(OBJECT_ID('$table'))")

    fun beginVersion(table: String): Long =
        query(
            "SELECT begin_version FROM sys.change_tracking_tables " +
                "WHERE object_id = OBJECT_ID('$table')",
        )

    fun sideTableId(table: String): Long =
        query(
            "SELECT object_id FROM sys.internal_tables " +
                "WHERE parent_object_id = OBJECT_ID('$table') AND internal_type = 209",
        )

    fun changeVersions(table: String, key: String, since: Long): Map<String, Long> =
        query("SELECT $key, SYS_CHANGE_VERSION FROM CHANGETABLE(CHANGES $table, $since) ct") {
                it.getString(1) to it.getLong(2)
            }
            .toMap()

    fun stream(table: String): AirbyteStream = server.discover(name).getValue(table)

    fun read(
        streams: List<AirbyteStream>,
        states: List<AirbyteStateMessage>,
        cursorField: List<String>,
        syncMode: SyncMode = SyncMode.INCREMENTAL,
        resyncWhenInvalid: Boolean = false,
        splitSnapshots: Boolean = false,
        customize: MsSqlServerSourceConfigurationSpecification.() -> Unit = {},
    ): CliRunnable =
        CliRunner.source(
            "read",
            server.config(name) {
                if (resyncWhenInvalid) {
                    setIncrementalValue(
                        ChangeTracking().apply {
                            invalidChangeVersionBehavior = "Re-sync data"
                        },
                    )
                }
                if (splitSnapshots) {
                    // The size of the partitions is proportional to this and inversely
                    // proportional to the concurrency.
                    checkpointTargetIntervalSeconds = 1
                    concurrency = 10
                }
                customize()
            },
            ConfiguredAirbyteCatalog()
                .withStreams(streams.map { it.configured(syncMode, cursorField) }),
            states,
        )

    /**
     * Never throws: see [ChangeTrackingTestSync.error]. An unexpected error fails the assertions on
     * it.
     */
    fun sync(
        stream: AirbyteStream,
        state: JsonNode? = null,
        resyncWhenInvalid: Boolean = false,
        splitSnapshots: Boolean = false,
        syncMode: SyncMode = SyncMode.INCREMENTAL,
        cursorField: List<String> = listOf("_ab_cdc_cursor"),
        customize: MsSqlServerSourceConfigurationSpecification.() -> Unit = {},
        onMessage: (BufferingOutputConsumer, AirbyteMessage) -> Unit = { _, _ -> },
    ): ChangeTrackingTestSync {
        val states: List<AirbyteStateMessage> =
            listOfNotNull(state?.let { stream.stateMessage(it) })
        val cli: CliRunnable =
            read(
                listOf(stream),
                states,
                cursorField,
                syncMode,
                resyncWhenInvalid,
                splitSnapshots,
                customize,
            )
        cli.withCallback { onMessage(cli.results, it) }
        val failure: Throwable? = runCatching { cli.run() }.exceptionOrNull()
        // The other way round, the CDK leaves out a stream which doesn't match its catalog.
        if (failure != null) assertTrue(cli.results.errors().isNotEmpty(), "$failure")
        return ChangeTrackingTestSync(
            cli.results,
            isTracked =
                syncMode == SyncMode.INCREMENTAL &&
                    (cursorField.isEmpty() || cursorField == listOf("_ab_cdc_cursor")),
            isConcurrent = splitSnapshots,
        )
    }

    /** Like [sync] for several tracked tables at once, which is much faster. By name. */
    fun syncAll(
        streams: Collection<AirbyteStream>,
        states: Map<String, JsonNode> = emptyMap(),
    ): Map<String, ChangeTrackingTestSync> {
        val cli: CliRunnable =
            read(
                streams.toList(),
                streams.mapNotNull { stream ->
                    states[stream.name]?.let { stream.stateMessage(it) }
                },
                listOf("_ab_cdc_cursor"),
            )
        cli.run()
        return streams.associate { stream ->
            val output = BufferingOutputConsumer(ClockFactory().fixed())
            cli.results
                .messages()
                .filter {
                    when (it.type) {
                        AirbyteMessage.Type.RECORD -> it.record.stream == stream.name
                        AirbyteMessage.Type.STATE ->
                            it.state.stream.streamDescriptor.name == stream.name
                        else -> it.trace?.error?.message.orEmpty().contains("'dbo.${stream.name}'")
                    }
                }
                .forEach(output::accept)
            stream.name to ChangeTrackingTestSync(output, isTracked = true, isConcurrent = false)
        }
    }

    private fun AirbyteStream.stateMessage(state: JsonNode): AirbyteStateMessage =
        AirbyteStateMessage()
            .withType(AirbyteStateMessage.AirbyteStateType.STREAM)
            .withStream(
                AirbyteStreamState()
                    .withStreamDescriptor(
                        StreamDescriptor().withName(name).withNamespace(namespace),
                    )
                    .withStreamState(state),
            )

    fun assertComplete(table: String, key: String, vararg syncs: ChangeTrackingTestSync) =
        assertComplete(table, listOf(key), *syncs)

    /**
     * Applies the records like a destination which deduplicates and compares with the table: for
     * each key the highest cursor wins, and the later record if they are the same.
     */
    fun assertComplete(
        table: String,
        keys: List<String>,
        vararg syncs: ChangeTrackingTestSync,
        normalizeKey: (JsonNode) -> Any = { it },
    ) {
        // The values as the connector itself reads them in a new snapshot.
        val snapshot: ChangeTrackingTestSync = sync(streamOf(table))
        assertEquals(query("SELECT COUNT(*) FROM $table"), snapshot.records.size.toLong())
        assertComplete(snapshot, keys, *syncs, normalizeKey = normalizeKey)
    }

    fun assertComplete(
        snapshot: ChangeTrackingTestSync,
        keys: List<String>,
        vararg syncs: ChangeTrackingTestSync,
        normalizeKey: (JsonNode) -> Any = { it },
    ) {
        val destination = mutableMapOf<List<Any>, JsonNode>()
        for (record in syncs.flatMap { it.records }) {
            val key: List<Any> = keys.map { normalizeKey(record[it]) }
            val known: JsonNode? = destination[key]
            if (
                known == null ||
                    known["_ab_cdc_cursor"].asLong() <= record["_ab_cdc_cursor"].asLong()
            ) {
                destination[key] = record
            }
        }
        fun JsonNode.withoutMeta(): JsonNode =
            deepCopy<ObjectNode>()
                .remove(listOf("_ab_cdc_cursor", "_ab_cdc_updated_at", "_ab_cdc_deleted_at"))
        val actual: Map<List<Any>, JsonNode> =
            destination
                .filterValues { it["_ab_cdc_deleted_at"].isNull }
                .mapValues { it.value.withoutMeta() }
        val expected: Map<List<Any>, JsonNode> =
            snapshot.records.associate { record ->
                keys.map { normalizeKey(record[it]) } to record.withoutMeta()
            }
        assertEquals(snapshot.records.size, expected.size)
        assertEquals(emptySet<List<Any>>(), expected.keys - actual.keys, "missing")
        assertEquals(emptySet<List<Any>>(), actual.keys - expected.keys, "not deleted")
        for ((key, row) in expected) {
            // A destination keeps the columns which are not synced any more.
            val columns: List<String> = row.fieldNames().asSequence().toList()
            assertEquals(row, (actual.getValue(key) as ObjectNode).retain(columns), "stale row")
        }
    }

    private fun streamOf(table: String): AirbyteStream =
        stream(if (table == SPECIAL_NAME) SPECIAL_TABLE else table.substringAfter("."))
}
