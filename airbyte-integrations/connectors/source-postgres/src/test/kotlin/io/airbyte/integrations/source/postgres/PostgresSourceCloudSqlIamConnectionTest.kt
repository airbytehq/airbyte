/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.postgres

import com.google.auth.oauth2.AccessToken
import com.google.auth.oauth2.GoogleCredentials
import io.airbyte.cdk.TransientErrorException
import io.airbyte.cdk.command.CliRunner
import io.airbyte.integrations.source.postgres.cdc.PostgresSourceDebeziumOperations
import io.airbyte.integrations.source.postgres.cdc.ReplicationSlotManager
import io.airbyte.integrations.source.postgres.config.CLOUD_SQL_LOGIN_SCOPE
import io.airbyte.integrations.source.postgres.config.CdcReplicationMethodConfigurationSpecification
import io.airbyte.integrations.source.postgres.config.EncryptionDisable
import io.airbyte.integrations.source.postgres.config.PostgresSourceConfigurationFactory
import io.airbyte.protocol.models.v0.AirbyteErrorTraceMessage
import io.airbyte.protocol.models.v0.AirbyteTraceMessage
import io.debezium.config.Configuration
import io.debezium.connector.postgresql.PostgresConnectorConfig
import io.debezium.connector.postgresql.connection.PostgresConnection
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import java.io.IOException
import java.sql.Connection
import java.sql.DriverManager
import java.util.Date
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.testcontainers.containers.PostgreSQLContainer

class PostgresSourceCloudSqlIamConnectionTest {
    @Test
    fun allPhysicalConnectionsRequestTheCurrentToken() {
        PostgreSQLContainer<Nothing>("postgres:17-alpine").use { postgres ->
            postgres.start()
            val spec =
                PostgresSourceCdcIntegrationTest.config(postgres).apply {
                    username = "iam_reader"
                    password = null
                    database = postgres.databaseName
                    encryptionJson = EncryptionDisable
                    cloudSqlIamAuth = true
                    setIncrementalConfigurationSpecificationValue(
                        CdcReplicationMethodConfigurationSpecification().apply {
                            replicationSlot = "airbyte_slot"
                            publication = "airbyte_publication"
                        },
                    )
                }

            var token = "first-test-token"
            val credentials = mockk<GoogleCredentials>(relaxUnitFun = true)
            every { credentials.createScoped(listOf(CLOUD_SQL_LOGIN_SCOPE)) } returns credentials
            every { credentials.accessToken } answers
                {
                    AccessToken(token, Date(System.currentTimeMillis() + 60_000))
                }
            mockkStatic(GoogleCredentials::class)
            val config =
                try {
                    every { GoogleCredentials.getApplicationDefault() } returns credentials
                    PostgresSourceConfigurationFactory(featureFlags = emptySet()).make(spec)
                } finally {
                    unmockkStatic(GoogleCredentials::class)
                }
            val factory = PostgresSourceJdbcConnectionFactory(config)
            val operations =
                PostgresSourceDebeziumOperations(
                    config,
                    factory,
                    ReplicationSlotManager(config, factory),
                    null,
                )
            val debezium =
                PostgresConnectorConfig(
                    Configuration.from(operations.generateColdStartProperties(emptyList())),
                )
            DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
                .use { connection ->
                    connection.createStatement().use { statement ->
                        statement.execute(
                            "CREATE ROLE iam_reader LOGIN REPLICATION PASSWORD '$token'",
                        )
                        factory.get().use { established ->
                            token = "second-test-token"
                            statement.execute("ALTER ROLE iam_reader PASSWORD '$token'")
                            established.createStatement().use { query ->
                                query.executeQuery("SELECT current_user").use { result ->
                                    result.next()
                                    assertEquals("iam_reader", result.getString(1))
                                }
                            }
                            (factory.getReplication() as Connection).close()
                            PostgresConnection(
                                    debezium.jdbcConfig,
                                    PostgresConnection.CONNECTION_GENERAL,
                                )
                                .use {
                                    it.connect()
                                    token = "third-test-token"
                                    statement.execute("ALTER ROLE iam_reader PASSWORD '$token'")
                                    it.reconnect()
                                }
                        }
                    }
                }
            verify(exactly = 4) { credentials.refreshIfExpired() }

            every { credentials.refreshIfExpired() } throws
                IOException("sensitive credential error")
            val error = assertThrows<TransientErrorException> { factory.getReplication() }
            assertNull(error.cause)
            mockkStatic(GoogleCredentials::class)
            try {
                every { GoogleCredentials.getApplicationDefault() } returns credentials
                val output = CliRunner.source("check", spec).run()
                val trace =
                    output.traces().single { it.type == AirbyteTraceMessage.Type.ERROR }.error
                assertEquals(AirbyteErrorTraceMessage.FailureType.CONFIG_ERROR, trace.failureType)
                assertEquals(
                    "Airbyte could not obtain a Cloud SQL IAM login token. Check the Google credentials and access to the Google token service.",
                    trace.message,
                )
                assertEquals(trace.message, error.message)
            } finally {
                unmockkStatic(GoogleCredentials::class)
            }
        }
    }
}
