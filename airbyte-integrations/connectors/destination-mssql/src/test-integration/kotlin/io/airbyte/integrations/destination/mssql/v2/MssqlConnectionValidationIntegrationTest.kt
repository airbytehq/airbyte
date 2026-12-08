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
import org.junit.jupiter.api.Test

class MssqlConnectionValidationIntegrationTest {
    @Test
    fun `connects with configured database and literal custom parameters`() {
        MSSQLContainerHelper.start()
        val configuration =
            MSSQLConfiguration(
                host = MSSQLContainerHelper.getHost(),
                port = requireNotNull(MSSQLContainerHelper.getPort()),
                database = "master",
                schema = "dbo",
                user = MSSQLContainerHelper.getUsername(),
                password = MSSQLContainerHelper.getPassword(),
                jdbcUrlParams = "applicationName={Connection validation;test}&loginTimeout=30",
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
                    assertEquals("Connection validation;test", result.getString(2))
                }
            }
        }
    }
}
