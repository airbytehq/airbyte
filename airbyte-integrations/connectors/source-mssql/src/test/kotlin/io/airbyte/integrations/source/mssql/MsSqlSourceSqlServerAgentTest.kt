/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.discover.JdbcMetadataQuerier
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.sql.ResultSet
import java.sql.Statement
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class MsSqlSourceSqlServerAgentTest {

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                """C:\Program Files\Microsoft SQL Server\MSSQL\Binn\SQLAGENT.EXE -i MSSQLSERVER""",
                """"C:\Program Files\Microsoft SQL Server\MSSQL\Binn\SQLAGENT.EXE" -i REPORTES""",
                """C:\SQL - Data\MSSQL\Binn\SQLAGENT.EXE -i REPORTES""",
                """C:\MSSQL\Binn\sqlagent.exe""",
                "/opt/mssql/bin/sqlagent",
            ],
    )
    fun `running agent executable passes even when the engine row appears first`(filename: String) {
        val (querier, services) = metadataQuerier(listOf(ENGINE_FILENAME, filename))
        // The numeric value determines whether the service is running.
        every { services.getInt("status") } returns 4
        every { services.getString("status_desc") } returns "En ejecución"

        querier.extraChecks()

        verify(exactly = 1) { services.getInt("status") }
        verify(exactly = 0) { services.getString("status_desc") }
    }

    @Test
    fun `stopped agent fails and reports the status description`() {
        val (querier, services) =
            metadataQuerier(listOf(ENGINE_FILENAME, """C:\MSSQL\Binn\SQLAGENT.EXE"""))
        every { services.getInt("status") } returns 1
        every { services.getString("status_desc") } returns "Detenido"

        val error = assertThrows<ConfigErrorException> { querier.extraChecks() }

        assertTrue(
            error.message.orEmpty().contains("SQL Server Agent is not running (status: Detenido)"),
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                ENGINE_FILENAME,
                """C:\SQLAgent Tools\MSSQL\Binn\sqlservr.exe -sMSSQLSERVER""",
                """C:\sqlagent.exe - Data\MSSQL\Binn\sqlservr.exe -sMSSQLSERVER""",
                "/opt/sqlagent-tools/bin/sqlservr",
                "/opt/mssql/bin/sqlagent-helper",
            ],
    )
    fun `a different executable cannot satisfy the agent check`(filename: String) {
        val (querier, services) = metadataQuerier(listOf(filename))

        val error = assertThrows<ConfigErrorException> { querier.extraChecks() }

        assertTrue(error.message.orEmpty().contains("SQL Server Agent service is not found"))
        verify(exactly = 0) { services.getInt("status") }
    }

    private fun metadataQuerier(
        filenames: List<String>,
    ): Pair<MsSqlSourceMetadataQuerier, ResultSet> {
        val base = mockk<JdbcMetadataQuerier>(relaxed = true)
        val statement = mockk<Statement>(relaxed = true)
        every { base.config.global } returns true
        every { base.conn.createStatement() } returns statement

        val edition = mockk<ResultSet>(relaxed = true)
        every {
            statement.executeQuery("SELECT ServerProperty('EngineEdition') AS EngineEdition")
        } returns edition
        every { edition.next() } returns true
        every { edition.getInt("EngineEdition") } returns 3

        val services = mockk<ResultSet>(relaxed = true)
        every {
            statement.executeQuery(
                "SELECT filename, status, status_desc FROM sys.dm_server_services",
            )
        } returns services
        every { services.next() } returnsMany (filenames.map { true } + false)
        every { services.getString("filename") } returnsMany filenames

        val database = mockk<ResultSet>(relaxed = true)
        every {
            statement.executeQuery(
                "SELECT is_cdc_enabled FROM sys.databases WHERE name = DB_NAME()",
            )
        } returns database
        every { database.next() } returns true
        every { database.getBoolean("is_cdc_enabled") } returns true

        return MsSqlSourceMetadataQuerier(base) to services
    }

    companion object {
        private const val ENGINE_FILENAME = """C:\MSSQL\Binn\sqlservr.exe -sMSSQLSERVER"""
    }
}
