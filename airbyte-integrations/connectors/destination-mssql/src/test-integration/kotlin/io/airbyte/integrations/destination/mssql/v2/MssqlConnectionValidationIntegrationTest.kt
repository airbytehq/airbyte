/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mssql.v2

import io.airbyte.integrations.destination.mssql.v2.config.InsertLoadTypeConfiguration
import io.airbyte.integrations.destination.mssql.v2.config.MSSQLConfiguration
import io.airbyte.integrations.destination.mssql.v2.config.MSSQLLoadTypeConfiguration
import io.airbyte.integrations.destination.mssql.v2.config.Unencrypted
import io.airbyte.integrations.destination.mssql.v2.config.toSQLServerDataSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class MssqlConnectionValidationIntegrationTest {
    @ParameterizedTest
    @CsvSource(
        value =
            [
                "applicationName={Connection validation;test}&loginTimeout=30|Connection validation;test",
                "applicationName=R&D;loginTimeout=30;databaseName=master|R&D",
                "applicationName=R&D|R&D",
            ],
        delimiter = '|',
    )
    fun `connects with configured database and literal custom parameters`(
        parameters: String,
        applicationName: String,
    ) {
        MSSQLContainerHelper.start()
        val configuration =
            MSSQLConfiguration(
                host = MSSQLContainerHelper.getHost() + "\\SQLEXPRESS",
                port = requireNotNull(MSSQLContainerHelper.getPort()),
                database = "master",
                schema = "dbo",
                user = MSSQLContainerHelper.getUsername(),
                password = MSSQLContainerHelper.getPassword(),
                jdbcUrlParams = parameters,
                sslMethod = Unencrypted(),
                ssh = null,
                mssqlLoadTypeConfiguration =
                    MSSQLLoadTypeConfiguration(InsertLoadTypeConfiguration()),
            )
        configuration.toSQLServerDataSource().connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT DB_NAME(), APP_NAME()").use { result ->
                    check(result.next())
                    assertEquals("master", result.getString(1))
                    assertEquals(applicationName, result.getString(2))
                }
            }
        }
    }
}
