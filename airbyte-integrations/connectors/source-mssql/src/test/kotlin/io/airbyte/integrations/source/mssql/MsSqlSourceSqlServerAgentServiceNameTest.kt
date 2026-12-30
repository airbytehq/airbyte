/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.discover.JdbcMetadataQuerier
import io.airbyte.cdk.util.Jsons
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Statement
import java.util.stream.Stream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class MsSqlSourceSqlServerAgentServiceNameTest {

    @Test
    fun `configured service name is bound literally and a localized running status passes`() {
        val conn = mockk<Connection>()
        val name = "Agent d'équipe (prod_%[1])"
        val query = mockAgentLookup(conn, name, 4)
        val cdcQuery = mockk<ResultSet>(relaxed = true)
        every { cdcQuery.next() } returns true
        every { cdcQuery.getBoolean("is_cdc_enabled") } returns true
        val querier = metadataQuerier(conn, "  $name  ")
        val statement = conn.createStatement()
        every {
            statement.executeQuery(
                "SELECT is_cdc_enabled FROM sys.databases WHERE name = DB_NAME()",
            )
        } returns cdcQuery

        querier.extraChecks()

        verify(exactly = 1) { query.setNString(1, name) }
    }

    @ParameterizedTest
    @MethodSource("failedAgentStatuses")
    fun `configured agent must exist and be running`(status: Int?, expectedMessage: String) {
        val conn = mockk<Connection>()
        val name = "Agente SQL Server (MSSQLSERVER)"
        mockAgentLookup(conn, name, status)

        val error =
            assertThrows(ConfigErrorException::class.java) {
                metadataQuerier(conn, name).extraChecks()
            }

        assertTrue(error.message.orEmpty().contains(expectedMessage))
    }

    @ParameterizedTest
    @MethodSource("automaticDetectionSettings")
    fun `an omitted or blank service name uses automatic detection`(serviceName: String?) {
        val conn = mockk<Connection>()
        val result = mockk<ResultSet>(relaxed = true)
        val query = mockk<PreparedStatement>(relaxed = true)
        every {
            conn.prepareStatement(MsSqlSourceMetadataQuerier.SQL_SERVER_AGENT_SERVICE_QUERY)
        } returns query
        every { query.executeQuery() } returns result
        every { result.next() } returns false

        val error =
            assertThrows(ConfigErrorException::class.java) {
                metadataQuerier(conn, serviceName).extraChecks()
            }

        assertTrue(error.message.orEmpty().contains("If the service uses a localized name"))
    }

    private fun metadataQuerier(
        conn: Connection,
        serviceName: String?,
    ): MsSqlSourceMetadataQuerier {
        val json =
            Jsons.objectNode().apply {
                put("host", "localhost")
                put("port", 1433)
                put("database", "testdb")
                put("username", "sa")
                put("password", "test")
                putObject("ssl_mode").put("mode", "encrypted_trust_server_certificate")
                val replication = putObject("replication_method").put("method", "CDC")
                if (serviceName != null) {
                    replication.put("sql_server_agent_service_name", serviceName)
                }
            }
        val pojo = Jsons.treeToValue(json, MsSqlServerSourceConfigurationSpecification::class.java)
        val config = MsSqlServerSourceConfigurationFactory().makeWithoutExceptionHandling(pojo)
        val base = mockk<JdbcMetadataQuerier>(relaxed = true)
        every { base.config } returns config
        every { base.conn } returns conn
        val statement = mockk<Statement>(relaxed = true)
        val editionResult = mockk<ResultSet>(relaxed = true)
        every { conn.createStatement() } returns statement
        every {
            statement.executeQuery("SELECT ServerProperty('EngineEdition') AS EngineEdition")
        } returns editionResult
        every { editionResult.next() } returns true
        every { editionResult.getInt("EngineEdition") } returns 3
        return MsSqlSourceMetadataQuerier(base)
    }

    private fun mockAgentLookup(
        conn: Connection,
        serviceName: String,
        status: Int?,
    ): PreparedStatement {
        val query = mockk<PreparedStatement>(relaxUnitFun = true)
        val result = mockk<ResultSet>(relaxed = true)
        every {
            conn.prepareStatement(
                "SELECT status, status_desc FROM sys.dm_server_services WHERE servicename = ?",
            )
        } returns query
        every { query.setNString(1, serviceName) } returns Unit
        every { query.executeQuery() } returns result
        every { result.next() } returns (status != null)
        every { result.getInt("status") } returns (status ?: 0)
        every { result.getString("status_desc") } returns "Detenido"
        return query
    }

    @ParameterizedTest
    @MethodSource("serviceNameCases")
    fun `LIKE patterns match localized SQL Server Agent service names`(
        serviceName: String,
        expectedMatch: Boolean,
    ) {
        // Patterns are read back out of the query the connector actually runs, so this fails if the
        // query stops using them.
        val patterns = likePatternsInAgentQuery()
        val matches = patterns.any { pattern ->
            serviceName.matches(
                pattern.split("%").joinToString(".*") { Regex.escape(it) }.toRegex(),
            )
        }
        assertEquals(expectedMatch, matches) { "patterns=$patterns serviceName='$serviceName'" }
    }

    companion object {
        @JvmStatic
        fun automaticDetectionSettings(): Stream<Arguments> =
            Stream.of(Arguments.of(null), Arguments.of("   "))

        @JvmStatic
        fun failedAgentStatuses(): Stream<Arguments> =
            Stream.of(
                Arguments.of(null, "Check that SQL Server Agent Service Name matches"),
                Arguments.of(1, "SQL Server Agent is not running (status: Detenido)"),
            )

        /** Extracts every `LIKE '...'` literal from the production agent-service query. */
        private fun likePatternsInAgentQuery(): List<String> =
            Regex("LIKE N?'([^']*)'")
                .findAll(MsSqlSourceMetadataQuerier.SQL_SERVER_AGENT_SERVICE_QUERY)
                .map { it.groupValues[1] }
                .toList()

        @JvmStatic
        fun serviceNameCases(): Stream<Arguments> =
            Stream.of(
                Arguments.of("SQL Server Agent", true),
                Arguments.of("SQL Server-Agent", true),
                Arguments.of("SQL Server  Agent", true),
                Arguments.of("SQL Server Agent (MSSQLSERVER)", true),
                Arguments.of("SQL Server-Agent (MSSQLSERVER)", true),
                Arguments.of("SQL Server Agent (EXPRESS)", true),
                Arguments.of("SQL Server 代理", true),
                Arguments.of("SQL Server 代理 (MSSQLSERVER)", true),
                Arguments.of("Agente SQL Server (MSSQLSERVER)", true),
                Arguments.of("Agente SQL Server (REPORTES)", true),
                Arguments.of("SQL Server (Agente SQL Server)", false),
                Arguments.of("SQL Server (SQL Server 代理)", false),
                Arguments.of("SQL Server (Agent)", false),
                Arguments.of("SQL Server (MSSQLSERVER)", false),
                Arguments.of("SQL Server (EXPRESS)", false),
                Arguments.of("SQL Server Browser", false),
                Arguments.of("SQL Agent", false),
                Arguments.of("Agent", false),
                Arguments.of("", false),
                Arguments.of("Unrelated Service", false),
            )
    }
}
