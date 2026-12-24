/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.command.CliRunner
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.output.BufferingOutputConsumer
import io.airbyte.cdk.util.Jsons
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.PASSWORD
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.SPECIAL_NAME
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.SPECIAL_PK
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.SPECIAL_SCHEMA
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.SPECIAL_TABLE
import io.airbyte.integrations.source.mssql.ChangeTrackingTestServer.Companion.USER
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage
import io.airbyte.protocol.models.v0.AirbyteStream
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.airbyte.protocol.models.v0.StreamDescriptor
import io.airbyte.protocol.models.v0.SyncMode
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** Discovery and CHECK under the Change Tracking replication method. */
class MsSqlServerChangeTrackingIntegrationTest {

    // ---- catalog

    private data class Shape(
        val syncModes: List<SyncMode>,
        val sourceDefinedCursor: Boolean,
        val defaultCursor: List<String>,
        val primaryKey: List<List<String>>,
        val columns: Set<String>,
    )

    private fun AirbyteStream.shape() =
        Shape(
            supportedSyncModes,
            sourceDefinedCursor,
            defaultCursorField,
            sourceDefinedPrimaryKey,
            jsonSchema["properties"].fieldNames().asSequence().toSet(),
        )

    @Test
    fun testCatalogShapes() {
        val streams: Map<String, AirbyteStream> = server.discover(CATALOG_DB)
        fun tracked(columns: Set<String>, vararg primaryKey: String) =
            Shape(
                FULL_REFRESH_AND_INCREMENTAL,
                sourceDefinedCursor = true,
                defaultCursor = listOf("_ab_cdc_cursor"),
                primaryKey.map { listOf(it) },
                columns + setOf("_ab_cdc_cursor", "_ab_cdc_updated_at", "_ab_cdc_deleted_at"),
            )
        fun untracked(syncModes: List<SyncMode>, columns: Set<String>, vararg primaryKey: String) =
            Shape(
                syncModes,
                sourceDefinedCursor = false,
                defaultCursor = emptyList(),
                primaryKey.map { listOf(it) },
                columns,
            )

        assertEquals(
            mapOf(
                "tracked" to tracked(setOf("id", "v"), "id"),
                "tracked_composite" to tracked(setOf("a", "b", "v"), "b", "a"),
                SPECIAL_TABLE to tracked(setOf(SPECIAL_PK, "v"), SPECIAL_PK),
                // Without a usable key, because the CDK can't resume from a value of this type.
                "tracked_variant" to untracked(FULL_REFRESH_AND_INCREMENTAL, setOf("id", "v")),
                "untracked" to untracked(FULL_REFRESH_AND_INCREMENTAL, setOf("id", "v"), "id"),
                "no_pk" to untracked(FULL_REFRESH_AND_INCREMENTAL, setOf("id", "v")),
                "clustered_no_pk" to untracked(FULL_REFRESH_AND_INCREMENTAL, setOf("id", "v")),
                "no_cursor" to untracked(listOf(SyncMode.FULL_REFRESH), setOf("flag")),
                "tracked_view" to untracked(listOf(SyncMode.FULL_REFRESH), setOf("id", "v")),
            ),
            streams.mapValues { it.value.shape() },
        )
        val schema = streams.getValue("tracked").jsonSchema["properties"]
        for ((column, type) in
            listOf(
                "_ab_cdc_cursor" to """{"type":"number","airbyte_type":"integer"}""",
                "_ab_cdc_updated_at" to """{"type":"string"}""",
                "_ab_cdc_deleted_at" to """{"type":"string"}""",
            )) {
            assertEquals(Jsons.readTree(type), schema[column], column)
        }
    }

    /** The tracked tables of the same database get no special treatment by the other method. */
    @Test
    fun testStandardCatalogIsUnaffected() {
        val streams: Map<String, AirbyteStream> =
            server.discover(CATALOG_DB) { setIncrementalValue(UserDefinedCursor()) }
        for (name in listOf("tracked", "tracked_view")) {
            val shape: Shape = streams.getValue(name).shape()
            assertEquals(FULL_REFRESH_AND_INCREMENTAL, shape.syncModes, name)
            assertFalse(shape.sourceDefinedCursor, name)
            assertEquals(setOf("id", "v"), shape.columns, name)
        }
    }

    @Test
    fun testTrackedTablesMetadata() {
        val tables: Map<StreamIdentifier, ChangeTrackedTable> =
            JdbcConnectionFactory(
                    MsSqlServerSourceConfigurationFactory().make(server.config(CATALOG_DB)),
                )
                .get()
                .use(::queryChangeTrackedTables)
        fun id(schema: String, name: String) =
            StreamIdentifier.from(StreamDescriptor().withNamespace(schema).withName(name))
        assertEquals(
            setOf(
                id("dbo", "tracked"),
                id("dbo", "tracked_composite"),
                id("dbo", "tracked_variant"),
                id(SPECIAL_SCHEMA, SPECIAL_TABLE),
            ),
            tables.keys,
        )
        // In key order, which is not the order of the columns.
        assertEquals(listOf("b", "a"), tables.getValue(id("dbo", "tracked_composite")).primaryKey)
        for ((id, table) in tables) {
            assertTrue(table.canSelect && table.canViewChanges, "$id")
            assertNotNull(table.sideTableId, "$id")
            assertEquals(0L, table.minValidVersion, "$id")
        }
    }

    // ---- CHECK

    /** Follows the advice of each message, word for word, until CHECK passes. */
    @Test
    fun testCheckMessagesLeadToAWorkingSetup() {
        val database = "ct ]setup"
        server.createDatabase(database, changeTracking = null)
        server.execute(
            database,
            "CREATE TABLE dbo.t (id INT PRIMARY KEY)",
            "CREATE SCHEMA ${SPECIAL_SCHEMA.quoted()}",
            "CREATE TABLE $SPECIAL_NAME (id INT PRIMARY KEY)",
            "GRANT SELECT TO $USER",
        )

        val off: String = checkFails(database)
        assertEquals(
            "Change Tracking is not enabled for database [ct ]]setup]. Run `ALTER DATABASE " +
                "[ct ]]setup] SET CHANGE_TRACKING = ON (CHANGE_RETENTION = 7 DAYS, " +
                "AUTO_CLEANUP = ON)`.",
            off,
        )
        server.execute(database, off.statements().single())

        val noTable: String = checkFails(database)
        assertEquals(
            "User [$USER] cannot read any table with Change Tracking enabled in the selected " +
                "schemas of database [ct ]]setup]. For each table to sync, run `ALTER TABLE " +
                "<schema>.<table> ENABLE CHANGE_TRACKING` (the table needs a primary key) and " +
                "`GRANT SELECT, VIEW CHANGE TRACKING ON <schema>.<table> TO [$USER]`.",
            noTable,
        )
        server.execute(
            database,
            noTable.statements().first().replace("<schema>.<table>", SPECIAL_NAME),
        )

        val denied: String = checkFails(database)
        assertEquals(
            "User [$USER] does not have the VIEW CHANGE TRACKING permission on $SPECIAL_NAME. " +
                "Run `GRANT VIEW CHANGE TRACKING ON $SPECIAL_NAME TO [$USER]` for each table, or " +
                "`GRANT VIEW CHANGE TRACKING ON SCHEMA::${SPECIAL_SCHEMA.quoted()} TO [$USER]` " +
                "for all tables of a schema.",
            denied,
        )
        val (tableGrant: String, schemaGrant: String) = denied.statements()
        server.execute(database, tableGrant)
        checkSucceeds(database)

        server.execute(database, tableGrant.replace("GRANT", "REVOKE"))
        assertEquals(denied, checkFails(database))
        server.execute(database, schemaGrant)
        checkSucceeds(database)

        // The other statement of the "no table" message, on a table the user could not read yet.
        server.execute(
            database,
            "REVOKE SELECT TO $USER",
            "REVOKE VIEW CHANGE TRACKING ON SCHEMA::${SPECIAL_SCHEMA.quoted()} TO $USER",
            "ALTER TABLE dbo.t ENABLE CHANGE_TRACKING",
            // Listed by discovery although nothing can be selected from it.
            "GRANT INSERT ON $SPECIAL_NAME TO $USER",
        )
        assertEquals(noTable, checkFails(database))
        server.execute(database, noTable.statements().last().replace("<schema>.<table>", "dbo.t"))
        checkSucceeds(database)
    }

    /** The user needs SELECT on the primary key columns, no matter where it was granted. */
    @Test
    fun testCheckAcceptsEveryFormOfSelectGrant() {
        val database = "ct_grants"
        server.createDatabase(database)
        server.execute(
            database,
            "CREATE SCHEMA ${SPECIAL_SCHEMA.quoted()}",
            "CREATE TABLE $SPECIAL_NAME (${SPECIAL_PK.quoted()} INT, [b.c] INT, v INT, " +
                "PRIMARY KEY ([b.c], ${SPECIAL_PK.quoted()}))",
            "ALTER TABLE $SPECIAL_NAME ENABLE CHANGE_TRACKING",
            "GRANT VIEW CHANGE TRACKING ON $SPECIAL_NAME TO $USER",
        )
        for ((grant, isEnough) in
            listOf(
                "SELECT ON $SPECIAL_NAME" to true,
                "SELECT ON SCHEMA::${SPECIAL_SCHEMA.quoted()}" to true,
                "SELECT" to true,
                "SELECT ON $SPECIAL_NAME (${SPECIAL_PK.quoted()}, [b.c])" to true,
                "SELECT ON $SPECIAL_NAME (${SPECIAL_PK.quoted()})" to false,
                "SELECT ON $SPECIAL_NAME ([b.c], v)" to false,
            )) {
            server.execute(database, "GRANT $grant TO $USER")
            if (isEnough) {
                checkSucceeds(database)
            } else {
                assertTrue(
                    checkFails(database).startsWith("User [$USER] cannot read any table"),
                    grant,
                )
            }
            server.execute(database, "REVOKE $grant TO $USER")
        }
    }

    @Test
    fun testCheckFailsOnReadOnlyDatabase() {
        val database = "ct_read_only"
        server.createDatabase(database)
        server.execute(
            database,
            "CREATE TABLE dbo.t (id INT PRIMARY KEY)",
            "ALTER TABLE dbo.t ENABLE CHANGE_TRACKING",
            "GRANT SELECT, VIEW CHANGE TRACKING ON dbo.t TO $USER",
        )
        checkSucceeds(database)
        server.execute("master", "ALTER DATABASE $database SET READ_ONLY WITH ROLLBACK IMMEDIATE")
        assertEquals(
            "Change Tracking cannot be read from database [ct_read_only] because it is read-only " +
                "on this connection, as on a secondary replica. Set Host to the address of the " +
                "primary replica, and remove `applicationIntent=ReadOnly` from JDBC URL Params " +
                "if it is there.",
            checkFails(database),
        )
    }

    @Test
    fun testCheckIgnoresTrackedTablesOutsideTheSelectedSchemas() {
        checkSucceeds(CATALOG_DB) { schemas = arrayOf("dbo") }
        assertTrue(
            checkFails(CATALOG_DB) { schemas = arrayOf("untracked_only") }
                .startsWith("User [$USER] cannot read any table with Change Tracking enabled"),
        )
    }

    @Test
    fun testCheckListsTwentyTablesAtMost() {
        val database = "ct_many"
        server.createDatabase(database)
        val tables: List<String> = (10..31).map { "[dbo].[t$it]" }
        for (table in tables) {
            server.execute(
                database,
                "CREATE TABLE $table (id INT PRIMARY KEY)",
                "ALTER TABLE $table ENABLE CHANGE_TRACKING",
            )
        }
        server.execute(
            database,
            "GRANT SELECT TO $USER",
            "GRANT VIEW CHANGE TRACKING ON [t10] TO $USER",
        )
        val message: String = checkFails(database)
        assertTrue(
            message.startsWith(
                "User [$USER] does not have the VIEW CHANGE TRACKING permission on " +
                    "${tables.subList(1, 21).joinToString()} and 1 more. Run ",
            ),
            message,
        )
    }

    @Test
    fun testCheckOnlyWarnsAboutRiskySettings() {
        val database = "ct_risky"
        server.createDatabase(database, "CHANGE_RETENTION = 1 MINUTES, AUTO_CLEANUP = OFF")
        server.execute(
            database,
            "CREATE TABLE dbo.t (id INT PRIMARY KEY)",
            "ALTER TABLE dbo.t ENABLE CHANGE_TRACKING",
            "GRANT SELECT, VIEW CHANGE TRACKING ON dbo.t TO $USER",
        )
        checkSucceeds(database)

        fun settings(): ChangeTrackingDatabase =
            JdbcConnectionFactory(
                    MsSqlServerSourceConfigurationFactory().make(server.config(database)),
                )
                .get()
                .use(::queryChangeTrackingDatabase)
        val before: ChangeTrackingDatabase = settings()
        assertEquals(Duration.ofMinutes(1), before.retention)
        val warnings: List<String> = before.warnings()
        val changeTrackingStatement =
            "ALTER DATABASE [ct_risky] SET CHANGE_TRACKING (CHANGE_RETENTION = 7 DAYS, " +
                "AUTO_CLEANUP = ON)"
        assertEquals(
            listOf(
                "Change Tracking keeps the changes of database [ct_risky] for only 1 MINUTES. A " +
                    "stream must be read again in full when its changes expire before they are " +
                    "synced. Run `$changeTrackingStatement`.",
                "Change Tracking auto-cleanup is off for database [ct_risky], so the tracked " +
                    "changes grow without limit. Run `$changeTrackingStatement`.",
                "READ_COMMITTED_SNAPSHOT is off for database [ct_risky], so syncs wait for every " +
                    "open transaction on the tables they read. Run `ALTER DATABASE [ct_risky] " +
                    "SET READ_COMMITTED_SNAPSHOT ON`.",
            ),
            warnings,
        )
        for (warning in warnings) {
            server.execute("master", warning.statements().single())
        }
        assertEquals(emptyList<String>(), settings().warnings())

        // Turning auto-cleanup on must not shorten a long retention.
        server.execute(
            "master",
            "ALTER DATABASE ct_risky SET CHANGE_TRACKING (CHANGE_RETENTION = 14 DAYS, " +
                "AUTO_CLEANUP = OFF)",
        )
        server.execute("master", settings().warnings().single().statements().single())
        assertEquals(emptyList<String>(), settings().warnings())
        assertEquals(Duration.ofDays(14), settings().retention)
    }

    // ---- READ

    @Test
    fun testOtherReadsUseTheExistingPaths() {
        val streams: Map<String, AirbyteStream> = server.discover(CATALOG_DB)
        for ((name, syncMode, cursorField) in
            listOf(
                Triple("tracked", SyncMode.FULL_REFRESH, emptyList()),
                Triple(SPECIAL_TABLE, SyncMode.FULL_REFRESH, emptyList()),
                Triple("tracked_view", SyncMode.FULL_REFRESH, emptyList()),
                Triple("untracked", SyncMode.INCREMENTAL, listOf("v")),
            )) {
            val output: BufferingOutputConsumer =
                CliRunner.source(
                        "read",
                        server.config(CATALOG_DB),
                        ConfiguredAirbyteCatalog()
                            .withStreams(
                                listOf(streams.getValue(name).configured(syncMode, cursorField)),
                            ),
                    )
                    .run()
            assertEquals(emptyList<AirbyteErrorTraceMessage>(), output.errors(), name)
            assertEquals(listOf(1), output.records().map { it.data["v"].asInt() }, name)
            assertFalse(output.records().any { it.data.has("_ab_cdc_cursor") }, name)
        }
    }

    // ---- helpers

    private fun check(
        database: String,
        customize: MsSqlServerSourceConfigurationSpecification.() -> Unit,
    ): BufferingOutputConsumer =
        CliRunner.source(
                "check",
                server.config(database) {
                    username = USER
                    password = PASSWORD
                    customize()
                },
            )
            .run()

    private fun checkSucceeds(
        database: String,
        customize: MsSqlServerSourceConfigurationSpecification.() -> Unit = {},
    ) {
        val status: AirbyteConnectionStatus = check(database, customize).statuses().single()
        assertEquals(AirbyteConnectionStatus.Status.SUCCEEDED, status.status, status.message)
    }

    /** Returns the message as the user gets it, after the connector's exception classifiers. */
    private fun checkFails(
        database: String,
        customize: MsSqlServerSourceConfigurationSpecification.() -> Unit = {},
    ): String {
        val output: BufferingOutputConsumer = check(database, customize)
        val status: AirbyteConnectionStatus = output.statuses().single()
        assertEquals(AirbyteConnectionStatus.Status.FAILED, status.status)
        val error: AirbyteErrorTraceMessage = output.errors().single()
        assertEquals(AirbyteErrorTraceMessage.FailureType.CONFIG_ERROR, error.failureType)
        // The message was thrown as is; every other exception has a different class name here.
        assertEquals("io.airbyte.cdk.ConfigErrorException: ${error.message}", error.internalMessage)
        assertEquals(
            "Could not connect with provided configuration. Error: ${error.message}",
            status.message,
        )
        return error.message
    }

    /** The statements which a message tells the user to run. */
    private fun String.statements(): List<String> =
        Regex("`([^`]*)`").findAll(this).map { it.groupValues[1] }.toList()

    companion object {
        const val CATALOG_DB = "ct_catalog"
        val FULL_REFRESH_AND_INCREMENTAL = listOf(SyncMode.FULL_REFRESH, SyncMode.INCREMENTAL)

        private val server: ChangeTrackingTestServer by lazy { ChangeTrackingTestServer.shared }

        @JvmStatic
        @BeforeAll
        @Timeout(value = 300)
        fun startAndProvisionTestContainer() {
            server.createDatabase(CATALOG_DB)
            server.execute(
                CATALOG_DB,
                "CREATE TABLE dbo.tracked (id INT PRIMARY KEY, v INT)",
                "ALTER TABLE dbo.tracked ENABLE CHANGE_TRACKING",
                "CREATE TABLE dbo.tracked_variant (id SQL_VARIANT PRIMARY KEY, v INT)",
                "ALTER TABLE dbo.tracked_variant ENABLE CHANGE_TRACKING",
                "CREATE TABLE dbo.tracked_composite (a INT, b INT, v INT, PRIMARY KEY (b, a))",
                "ALTER TABLE dbo.tracked_composite ENABLE CHANGE_TRACKING",
                "CREATE SCHEMA ${SPECIAL_SCHEMA.quoted()}",
                "CREATE TABLE $SPECIAL_NAME (${SPECIAL_PK.quoted()} INT PRIMARY KEY, v INT)",
                "ALTER TABLE $SPECIAL_NAME ENABLE CHANGE_TRACKING",
                "CREATE SCHEMA untracked_only",
                "CREATE TABLE untracked_only.untracked (id INT PRIMARY KEY, v INT)",
                "CREATE TABLE dbo.no_pk (id INT, v INT)",
                "CREATE TABLE dbo.clustered_no_pk (id INT NOT NULL, v INT)",
                "CREATE UNIQUE CLUSTERED INDEX ci ON dbo.clustered_no_pk (id)",
                "CREATE TABLE dbo.no_cursor (flag BIT)",
                "CREATE VIEW dbo.tracked_view AS SELECT id, v FROM dbo.tracked",
                "GRANT SELECT, VIEW CHANGE TRACKING ON SCHEMA::dbo TO $USER",
                "GRANT SELECT ON SCHEMA::untracked_only TO $USER",
            )
            for (table in listOf("dbo.tracked", SPECIAL_NAME, "untracked_only.untracked")) {
                server.execute(CATALOG_DB, "INSERT INTO $table VALUES (10, 1)")
            }
        }
    }
}
