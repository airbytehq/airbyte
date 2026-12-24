/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import io.airbyte.cdk.command.CliRunner
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.output.BufferingOutputConsumer
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage
import io.airbyte.protocol.models.v0.AirbyteStream
import io.airbyte.protocol.models.v0.AirbyteTraceMessage
import io.airbyte.protocol.models.v0.CatalogHelpers
import io.airbyte.protocol.models.v0.ConfiguredAirbyteStream
import io.airbyte.protocol.models.v0.SyncMode
import java.sql.Connection
import org.testcontainers.containers.MSSQLServerContainer

/** A SQL Server for the tests of the Change Tracking replication method, with a login [USER]. */
class ChangeTrackingTestServer private constructor() {
    private val container: MSSQLServerContainer<*> =
        MsSqlServerContainerFactory.exclusive(
            "mcr.microsoft.com/mssql/server:2022-latest",
            MsSqlServerContainerFactory.WithNetwork,
            MsSqlServerContainerFactory.WithTestDatabase,
        )

    init {
        execute("master", "CREATE LOGIN $USER WITH PASSWORD = '$PASSWORD'")
    }

    fun config(
        database: String,
        customize: MsSqlServerSourceConfigurationSpecification.() -> Unit = {},
    ): MsSqlServerSourceConfigurationSpecification =
        MsSqlServerContainerFactory.config(container).also {
            it.database = database
            it.setIncrementalValue(ChangeTracking())
            it.customize()
        }

    fun <T> connect(database: String, block: (Connection) -> T): T =
        JdbcConnectionFactory(MsSqlServerSourceConfigurationFactory().make(config(database)))
            .get()
            .use { connection: Connection ->
                connection.isReadOnly = false
                block(connection)
            }

    fun execute(database: String, vararg sql: String) {
        connect(database) { connection: Connection ->
            for (statement in sql) {
                connection.createStatement().use { it.execute(statement) }
            }
        }
    }

    /** One at a time, because SQL Server copies each from the same database. */
    @Synchronized
    fun createDatabase(database: String, changeTracking: String? = "CHANGE_RETENTION = 7 DAYS") {
        execute("master", "CREATE DATABASE ${database.quoted()}")
        if (changeTracking != null) {
            execute(
                "master",
                "ALTER DATABASE ${database.quoted()} SET CHANGE_TRACKING = ON ($changeTracking)",
            )
        }
        execute(database, "CREATE USER $USER FOR LOGIN $USER")
    }

    fun discover(
        database: String,
        customize: MsSqlServerSourceConfigurationSpecification.() -> Unit = {},
    ): Map<String, AirbyteStream> =
        CliRunner.source("discover", config(database, customize))
            .run()
            .catalogs()
            .single()
            .streams
            .associateBy { it.name }

    companion object {
        /**
         * The classes which use it may run at the same time, each in its own databases.
         * Testcontainers stops it when the tests end.
         */
        val shared: ChangeTrackingTestServer by lazy { ChangeTrackingTestServer() }

        const val USER = "airbyte_ct"
        const val PASSWORD = "Passw0rd!ct"
        const val SPECIAL_SCHEMA = "Sales Dept.x]y"
        const val SPECIAL_TABLE = "it's a \"t\".[z]"
        const val SPECIAL_PK = "p k]"
        val SPECIAL_NAME = "${SPECIAL_SCHEMA.quoted()}.${SPECIAL_TABLE.quoted()}"
    }
}

fun AirbyteStream.configured(
    syncMode: SyncMode = SyncMode.INCREMENTAL,
    cursorField: List<String> = listOf("_ab_cdc_cursor"),
): ConfiguredAirbyteStream =
    CatalogHelpers.toDefaultConfiguredStream(this)
        .withSyncMode(syncMode)
        .withPrimaryKey(sourceDefinedPrimaryKey)
        .withCursorField(cursorField)

fun BufferingOutputConsumer.errors(): List<AirbyteErrorTraceMessage> =
    traces().filter { it.type == AirbyteTraceMessage.Type.ERROR }.map { it.error }
