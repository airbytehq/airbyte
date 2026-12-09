/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.jdbc.JdbcConnectionFactory
import io.airbyte.cdk.jdbc.SSLCertificateUtils
import io.airbyte.cdk.ssh.TunnelSession
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.net.InetSocketAddress
import java.net.URI
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class MsSqlServerDebeziumPropertiesTest {
    @Test
    fun coldStartPropertiesUseFunctionDataQueryModeAndMaxIterationTransactions500() {
        val props = debeziumOperations().generateColdStartProperties(emptyList())
        Assertions.assertEquals("function", props["data.query.mode"])
        Assertions.assertEquals("500", props["max.iteration.transactions"])
        // cold start
        Assertions.assertEquals("recovery", props["snapshot.mode"])
    }

    @Test
    fun warmStartPropertiesUseFunctionDataQueryModeAndMaxIterationTransactions500() {
        val props = debeziumOperations().generateWarmStartProperties(emptyList())
        Assertions.assertEquals("function", props["data.query.mode"])
        Assertions.assertEquals("500", props["max.iteration.transactions"])
        // warm start
        Assertions.assertEquals("when_needed", props["snapshot.mode"])
    }

    @Test
    fun userSetMaxIterationTransactionsIsPassedToDebezium() {
        val cdc = Cdc().also { it.maxIterationTransactions = 0 }
        val props = debeziumOperations(cdc).generateWarmStartProperties(emptyList())
        Assertions.assertEquals("0", props["max.iteration.transactions"])
    }

    @Test
    fun negativeMaxIterationTransactionsIsRejected() {
        val cdc = Cdc().also { it.maxIterationTransactions = -1 }
        val negativeEx =
            Assertions.assertThrows(ConfigErrorException::class.java) {
                MsSqlServerSourceConfigurationFactory().makeWithoutExceptionHandling(cdcPojo(cdc))
            }
        Assertions.assertTrue(
            negativeEx.message?.contains("must be 0 (unbounded) or a positive number") == true,
            "Unexpected error message: ${negativeEx.message}",
        )
    }

    @Test
    fun ipv6ConnectionPropertiesKeepTheTunnelAddress() {
        val host = "2001:db8::1"
        val props = debeziumOperations(host = host).generateColdStartProperties(emptyList())
        // Debezium refuses a colon in database.hostname before it connects.
        Assertions.assertEquals("2001-db8--1.ipv6-literal.net", props["database.hostname"])
        assertDebeziumAcceptsTheEndpoint(props)
        Assertions.assertEquals(host, props["driver.serverName"])
        Assertions.assertEquals("1433", props["driver.portNumber"])
        Assertions.assertEquals("testdb", props["driver.databaseName"])
        val driverProperties =
            java.util.Properties().apply {
                props
                    .filterKeys { it.startsWith("driver.") }
                    .forEach { (key, value) ->
                        setProperty(key.removePrefix("driver."), value)
                    }
            }
        val effectiveProperties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(
                    // The URL Debezium builds from database.hostname, port and dbname.
                    "jdbc:sqlserver://${props["database.hostname"]}:1433;databaseName=testdb",
                    driverProperties,
                )
                .associate { it.name to it.value }
        Assertions.assertEquals(host, effectiveProperties["serverName"])
        Assertions.assertEquals("1433", effectiveProperties["portNumber"])
        Assertions.assertEquals("testdb", effectiveProperties["databaseName"])
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "localhost",
                "db.example.com",
                "sql_prod_01",
                "192.0.2.10",
                "::1",
                "[2001:db8::1]",
                "0:0:0:0:0:0:0:1",
                "café.example",
                "localhost\\SQLEXPRESS",
            ],
    )
    fun debeziumAcceptsEveryHostTheConnectorAccepts(host: String) {
        val operations = debeziumOperations(host = host)
        assertDebeziumAcceptsTheEndpoint(operations.generateColdStartProperties(emptyList()))
        assertDebeziumAcceptsTheEndpoint(operations.generateWarmStartProperties(emptyList()))
    }

    @Test
    fun instanceNameInHostReachesTheDriverAndNotTheDebeziumHostname() {
        val props =
            debeziumOperations(host = "localhost\\SQLEXPRESS")
                .generateColdStartProperties(emptyList())
        Assertions.assertEquals("localhost", props["database.hostname"])
        Assertions.assertEquals("localhost", props["driver.serverName"])
        Assertions.assertEquals("sqlexpress", props["driver.instanceName"])
        Assertions.assertNull(props["database.instance"])
    }

    /** Runs the checks Debezium applies to the endpoint fields before it opens a connection. */
    private fun assertDebeziumAcceptsTheEndpoint(props: Map<String, String>) {
        val results =
            io.debezium.config.Configuration.from(props)
                .validate(
                    io.debezium.config.Field.setOf(
                        io.debezium.relational.RelationalDatabaseConnectorConfig.HOSTNAME,
                        io.debezium.relational.RelationalDatabaseConnectorConfig.PORT,
                        io.debezium.connector.sqlserver.SqlServerConnectorConfig.DATABASE_NAMES,
                    ),
                )
        Assertions.assertEquals(
            emptyList<String>(),
            results.values.flatMap { it.errorMessages() },
        )
    }

    @Test
    fun supportedCustomDriverPropertiesAreForwardedWithCanonicalNames() {
        val props =
            debeziumOperations(jdbcUrlParams = "APPLICATIONNAME=Reports&SOCKETTIMEOUT=12")
                .generateColdStartProperties(emptyList())
        Assertions.assertEquals("Reports", props["driver.applicationName"])
        Assertions.assertEquals("12", props["driver.socketTimeout"])
        val jdbcConfig =
            io.debezium.connector.sqlserver
                .SqlServerConnectorConfig(
                    io.debezium.config.Configuration.from(props),
                )
                .jdbcConfig
        Assertions.assertEquals("Reports", jdbcConfig.getString("applicationName"))
        Assertions.assertNull(jdbcConfig.getConnectionFactoryClassName())
    }

    @Test
    fun customDebeziumConnectionFactoryIsNotForwarded() {
        val baseline = debeziumOperations().generateColdStartProperties(emptyList())
        val props =
            debeziumOperations(
                    jdbcUrlParams =
                        "connection.factory.class=com.example.ConnectionFactory" +
                            "&initial.statements=SELECT%201&driver.socketFactoryClass=com.example.F",
                )
                .generateColdStartProperties(emptyList())
        // Names the driver does not define are dropped, so Debezium never sees them.
        Assertions.assertEquals(baseline.keys, props.keys)
        Assertions.assertFalse(props.values.any { it.contains("com.example") })
        val jdbcConfig =
            io.debezium.connector.sqlserver
                .SqlServerConnectorConfig(
                    io.debezium.config.Configuration.from(props),
                )
                .jdbcConfig
        Assertions.assertNull(jdbcConfig.getConnectionFactoryClassName())
    }

    @Test
    fun checkAndCdcUseTheSameTunnelEndpointWithMatchingCustomSettings() {
        val parameters = "server=localhost&port=1433"
        val configuration =
            MsSqlServerSourceConfigurationFactory()
                .make(cdcPojo().apply { jdbcUrlParams = parameters })
        val tunnelHost = "127.0.0.1"
        val tunnelPort = 15433
        val directProperties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(
                    String.format(configuration.jdbcUrlFmt, tunnelHost, tunnelPort),
                    java.util.Properties().apply { putAll(configuration.jdbcProperties) },
                )
                .associate { it.name to it.value }
        val cdcProperties =
            debeziumOperations(
                    jdbcUrlParams = parameters,
                    tunnelHost = tunnelHost,
                    tunnelPort = tunnelPort,
                )
                .generateColdStartProperties(emptyList())
        Assertions.assertEquals(tunnelHost, directProperties["serverName"])
        Assertions.assertEquals(tunnelPort.toString(), directProperties["portNumber"])
        Assertions.assertEquals(directProperties["serverName"], cdcProperties["driver.serverName"])
        Assertions.assertEquals(directProperties["portNumber"], cdcProperties["driver.portNumber"])
    }

    @Test
    fun conflictingCustomEndpointIsRejectedForCdc() {
        val error =
            Assertions.assertThrows(ConfigErrorException::class.java) {
                debeziumOperations(jdbcUrlParams = "serverName=other.example.com")
            }
        Assertions.assertEquals("JDBC parameter 'serverName' must match Host.", error.message)
        Assertions.assertNull(error.cause)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "trustStore",
                "trustStorePassword",
                "serverCertificate",
                "clientCertificate",
                "clientKey",
                "keyStoreLocation",
            ],
    )
    fun customFilePropertiesAreRejectedBeforeCdcPropertiesAreBuilt(key: String) {
        val error =
            Assertions.assertThrows(ConfigErrorException::class.java) {
                debeziumOperations(jdbcUrlParams = "$key=%2Ftmp%2Fcustom-file")
            }
        Assertions.assertEquals("JDBC parameter '$key' is not supported.", error.message)
        Assertions.assertNull(error.cause)
    }

    @Test
    fun trustServerCertificateRemainsSupportedInCdcProperties() {
        val props =
            debeziumOperations(
                    jdbcUrlParams =
                        "trustServerCertificate=true&encrypt=true&hostNameInCertificate=localhost",
                )
                .generateColdStartProperties(emptyList())
        Assertions.assertEquals("true", props["driver.trustServerCertificate"])
        Assertions.assertEquals("true", props["driver.encrypt"])
        Assertions.assertEquals("localhost", props["driver.hostNameInCertificate"])
    }

    @Test
    fun connectorGeneratedTrustStorePropertiesRemainSupportedInCdc() {
        mockkObject(SSLCertificateUtils)
        try {
            every { SSLCertificateUtils.keyStoreFromCertificate("test-certificate", any()) } returns
                URI.create("file:/generated/truststore.jks")
            val props =
                debeziumOperations(
                        encryption =
                            SslVerifyCertificate().apply { certificate = "test-certificate" },
                    )
                    .generateColdStartProperties(emptyList())
            Assertions.assertEquals("/generated/truststore.jks", props["driver.trustStore"])
            Assertions.assertFalse(props["driver.trustStorePassword"].isNullOrEmpty())
            Assertions.assertEquals("true", props["driver.encrypt"])
            Assertions.assertEquals("false", props["driver.trustServerCertificate"])
        } finally {
            unmockkObject(SSLCertificateUtils)
        }
    }

    @Test
    fun conflictingCustomDatabaseIsRejectedBeforeCdcPropertiesAreBuilt() {
        val error =
            Assertions.assertThrows(ConfigErrorException::class.java) {
                debeziumOperations(jdbcUrlParams = "database=saved-db")
            }
        Assertions.assertEquals("JDBC parameter 'databaseName' must match Database.", error.message)
        Assertions.assertNull(error.cause)
    }

    @Test
    fun matchingCustomDatabaseKeepsDirectAndCdcDatabaseNames() {
        val configuration =
            MsSqlServerSourceConfigurationFactory()
                .make(cdcPojo().apply { jdbcUrlParams = "database=testdb" })
        val directProperties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(
                    String.format(
                        configuration.jdbcUrlFmt,
                        configuration.realHost,
                        configuration.realPort,
                    ),
                    java.util.Properties().apply { putAll(configuration.jdbcProperties) },
                )
                .associate { it.name to it.value }
        val cdcProperties =
            debeziumOperations(jdbcUrlParams = "database=testdb")
                .generateColdStartProperties(emptyList())
        Assertions.assertEquals("testdb", directProperties["databaseName"])
        Assertions.assertEquals(
            directProperties["databaseName"],
            cdcProperties["driver.databaseName"],
        )
        Assertions.assertEquals("testdb", cdcProperties["database.dbname"])
        Assertions.assertEquals("testdb", cdcProperties["database.names"])
    }

    private fun cdcPojo(cdc: Cdc = Cdc()): MsSqlServerSourceConfigurationSpecification =
        MsSqlServerSourceConfigurationSpecification().also {
            it.host = "localhost"
            it.port = 1433
            it.database = "testdb"
            it.username = "sa"
            it.password = "Password123!"
            it.encryptionJson =
                MsSqlServerEncryptionRequiredTrustServerCertificateConfigurationSpecification
            it.replicationMethodJson = cdc
        }

    private fun debeziumOperations(
        cdc: Cdc = Cdc(),
        host: String = "localhost",
        jdbcUrlParams: String? = null,
        tunnelHost: String? = null,
        tunnelPort: Int = 1433,
        encryption: EncryptionSpecification? = null,
    ): MsSqlServerDebeziumOperations {
        val configuration =
            MsSqlServerSourceConfigurationFactory()
                .make(
                    cdcPojo(cdc).apply {
                        this.host = host
                        this.jdbcUrlParams = jdbcUrlParams
                        if (encryption != null) {
                            encryptionJson = encryption
                        }
                    },
                )

        val tunnelSession = mockk<TunnelSession>()
        every { tunnelSession.address } returns
            // Without a tunnel the session address is the validated host, not the raw field.
            InetSocketAddress.createUnresolved(tunnelHost ?: configuration.realHost, tunnelPort)
        val jdbcConnectionFactory = mockk<JdbcConnectionFactory>()
        every { jdbcConnectionFactory.ensureTunnelSession() } returns tunnelSession

        return MsSqlServerDebeziumOperations(jdbcConnectionFactory, configuration)
    }
}
