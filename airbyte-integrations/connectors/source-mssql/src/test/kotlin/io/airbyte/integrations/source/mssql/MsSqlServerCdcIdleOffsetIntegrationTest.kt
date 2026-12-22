/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.ConnectorUncleanExitException
import io.airbyte.cdk.command.CliRunnable
import io.airbyte.cdk.command.CliRunner
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.output.BufferingOutputConsumer
import io.airbyte.cdk.util.Jsons
import io.airbyte.protocol.models.v0.AirbyteStateMessage
import io.airbyte.protocol.models.v0.AirbyteStream
import io.airbyte.protocol.models.v0.AirbyteTraceMessage
import io.airbyte.protocol.models.v0.CatalogHelpers
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.airbyte.protocol.models.v0.SyncMode
import io.debezium.connector.sqlserver.Lsn
import java.sql.Connection
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.testcontainers.containers.MSSQLServerContainer

/**
 * A captured table with no changes while the rest of the database is busy: the saved CDC offset
 * must keep up with the server's max LSN, so the CDC cleanup job cannot age it out.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MsSqlServerCdcIdleOffsetIntegrationTest {

    @ParameterizedTest
    @ValueSource(ints = [500, 0])
    fun idleSyncAdvancesOffsetPastCleanup(maxIterationTransactions: Int) {
        val cdc =
            Cdc().also {
                it.maxIterationTransactions = maxIterationTransactions
                it.initialWaitingSeconds = 20
            }
        val catalog = configuredCatalog()
        val coldStart: AirbyteStateMessage = read(cdc, catalog).states().last()

        val idleAfter: AirbyteStateMessage = assertIdleSyncAdvances(cdc, catalog, coldStart)
        // A second idle sync starts from an advanced offset and moves it again.
        val idleAgain: AirbyteStateMessage = assertIdleSyncAdvances(cdc, catalog, idleAfter)

        // Cleanup moves the capture instance's low watermark past the cold-start offset, as the
        // cleanup job does once retention passes. Debezium needs the saved LSN strictly above it.
        execute(
            "EXEC sys.sp_cdc_cleanup_change_table @capture_instance = N'$CAPTURE_INSTANCE', " +
                "@low_water_mark = ${hex(commitLsn(idleAfter))}, @threshold = 5000",
        )
        val staleRead: CliRunnable =
            CliRunner.source("read", config(cdc), catalog, listOf(coldStart))
        assertThrows<ConnectorUncleanExitException> { staleRead.run() }
        val errors: List<String> =
            staleRead.results
                .traces()
                .filter { it.type == AirbyteTraceMessage.Type.ERROR }
                .map { it.error.message }
        assertTrue(
            errors.any { it.contains("Saved offset no longer present on the server") },
            "errors: $errors",
        )

        execute("INSERT INTO dbo.quiet (id, name) VALUES ($maxIterationTransactions + 100, 'new')")
        execute("EXEC sys.sp_cdc_scan")
        val resumed: BufferingOutputConsumer = assertDoesNotThrow {
            read(cdc, catalog, idleAgain)
        }
        assertNoErrors(resumed)
        assertEquals(
            listOf("new"),
            resumed.records().map { it.data["name"].asText() },
            "records: ${resumed.records()}",
        )

        // The next idle sync after a sync that read changes also advances.
        assertIdleSyncAdvances(cdc, catalog, resumed.states().last())
    }

    private fun assertIdleSyncAdvances(
        cdc: Cdc,
        catalog: ConfiguredAirbyteCatalog,
        state: AirbyteStateMessage,
    ): AirbyteStateMessage {
        addNoChangeRow()
        val maxLsn: Lsn = currentMaxLsn()
        assertTrue(
            maxLsn > commitLsn(state),
            "test setup: max LSN $maxLsn did not move past ${commitLsn(state)}",
        )
        val run: BufferingOutputConsumer = assertDoesNotThrow { read(cdc, catalog, state) }
        assertNoErrors(run)
        assertEquals(emptyList<Any>(), run.records(), "the idle sync re-read records")
        val advanced: AirbyteStateMessage = run.states().last()
        assertEquals(maxLsn, commitLsn(advanced))
        return advanced
    }

    private fun read(
        cdc: Cdc,
        catalog: ConfiguredAirbyteCatalog,
        state: AirbyteStateMessage? = null,
    ): BufferingOutputConsumer =
        CliRunner.source("read", config(cdc), catalog, listOfNotNull(state)).run()

    private fun assertNoErrors(output: BufferingOutputConsumer) {
        assertEquals(
            emptyList<AirbyteTraceMessage>(),
            output.traces().filter { it.type == AirbyteTraceMessage.Type.ERROR },
        )
    }

    private fun commitLsn(state: AirbyteStateMessage): Lsn {
        val offsetNode: JsonNode =
            state.global.sharedState[MsSqlServerDebeziumOperations.MSSQL_STATE][
                MsSqlServerDebeziumOperations.MSSQL_CDC_OFFSET]
        val value: JsonNode = Jsons.readTree(offsetNode.elements().next().textValue())
        return Lsn.valueOf(value["commit_lsn"].asText())
    }

    private fun currentMaxLsn(): Lsn =
        connection().use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT sys.fn_cdc_get_max_lsn()").use {
                    it.next()
                    Lsn.valueOf(it.getBytes(1))
                }
            }
        }

    /**
     * When captured tables see no changes, the capture job adds a `tran_id = 0x00` row to
     * `cdc.lsn_time_mapping` about every 5 minutes. That moves `sys.fn_cdc_get_max_lsn()` and the
     * cleanup low watermark, but not Debezium's read target. The test container has no SQL Agent,
     * so write the row the capture job would, at the current end of the log.
     */
    private fun addNoChangeRow() {
        execute(
            "INSERT INTO dbo.busy (note) VALUES ('activity')",
            "DECLARE @lsn binary(10) = (SELECT CONVERT(binary(10), " +
                "'0x' + REPLACE(MAX([Current LSN]), ':', ''), 1) FROM fn_dblog(NULL, NULL)); " +
                "INSERT INTO cdc.lsn_time_mapping " +
                "(start_lsn, tran_begin_time, tran_end_time, tran_id, tran_begin_lsn) " +
                "VALUES (@lsn, GETDATE(), GETDATE(), 0x00, @lsn)",
        )
    }

    private fun hex(lsn: Lsn): String = "0x" + lsn.toString().replace(":", "")

    private fun configuredCatalog(): ConfiguredAirbyteCatalog {
        val stream: AirbyteStream? =
            CliRunner.source("discover", config(Cdc()))
                .run()
                .catalogs()
                .firstOrNull()
                ?.streams
                ?.find {
                    it.namespace == "dbo" && it.name == "quiet"
                }
        assertNotNull(stream, "stream dbo.quiet not discovered")
        val configuredStream =
            CatalogHelpers.toDefaultConfiguredStream(stream)
                .withSyncMode(SyncMode.INCREMENTAL)
                .withPrimaryKey(stream!!.sourceDefinedPrimaryKey)
                .withCursorField(
                    listOf(MsSqlSourceOperations.MsSqlServerCdcMetaFields.CDC_CURSOR.id),
                )
        return ConfiguredAirbyteCatalog().withStreams(listOf(configuredStream))
    }

    companion object {
        const val CAPTURE_INSTANCE = "dbo_quiet"

        lateinit var dbContainer: MSSQLServerContainer<*>

        fun config(cdc: Cdc): MsSqlServerSourceConfigurationSpecification =
            MsSqlServerContainerFactory.config(dbContainer).also { it.setIncrementalValue(cdc) }

        fun connection(): Connection =
            JdbcConnectionFactory(MsSqlServerSourceConfigurationFactory().make(config(Cdc()))).get()

        fun execute(vararg sql: String) {
            connection().use { connection: Connection ->
                connection.isReadOnly = false
                for (statement in sql) {
                    connection.createStatement().use { it.execute(statement) }
                }
            }
        }

        @JvmStatic
        @BeforeAll
        @Timeout(value = 300)
        fun startAndProvisionTestContainer() {
            dbContainer =
                MsSqlServerContainerFactory.exclusive(
                    "mcr.microsoft.com/mssql/server:2022-latest",
                    MsSqlServerContainerFactory.WithNetwork,
                    MsSqlServerContainerFactory.WithTestDatabase,
                )
            execute(
                "EXEC sys.sp_cdc_enable_db",
                "CREATE TABLE dbo.quiet (id INT PRIMARY KEY, name NVARCHAR(20))",
                "EXEC sys.sp_cdc_enable_table @source_schema = N'dbo', " +
                    "@source_name = N'quiet', @role_name = NULL, " +
                    "@capture_instance = N'$CAPTURE_INSTANCE'",
                "INSERT INTO dbo.quiet (id, name) VALUES (1, 'one'), (2, 'two')",
                // Not CDC-enabled: log activity outside the captured tables.
                "CREATE TABLE dbo.busy (id INT IDENTITY PRIMARY KEY, note NVARCHAR(20))",
            )
            // SQL Agent is disabled in the test container, so the CDC capture job never runs.
            execute("EXEC sys.sp_cdc_scan")
        }

        @JvmStatic
        @AfterAll
        fun stopTestContainer() {
            if (::dbContainer.isInitialized) dbContainer.stop()
        }
    }
}
