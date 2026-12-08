/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mssql.v2.config

import com.microsoft.sqlserver.jdbc.SQLServerDataSource
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.ssh.SshPasswordAuthTunnelMethod
import io.airbyte.cdk.ssh.createTunnelSession
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.verify
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource

class MssqlConnectionValidationTest {
    @ParameterizedTest
    @MethodSource("unsupportedKeys")
    fun `rejects unsupported JDBC keys without their values`(key: String) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                jdbcUrlParams = "$key=value-must-stay-private",
            )
        val error = assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
        assertEquals("JDBC parameter '${key.trim()}' is not supported.", error.message)
        assertNull(error.cause)
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["database", "databaseName", "DATABASE", " DatabaseName ", "databa\u017feName"],
    )
    fun `rejects conflicting database settings before creating a tunnel`(key: String) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                database = "configured-db",
                jdbcUrlParams = "$key=saved-db",
                ssh = SshPasswordAuthTunnelMethod("ssh.example.com", 22, "user", "password"),
            )
        mockkStatic(::createTunnelSession) {
            every { createTunnelSession(any(), any(), any()) } throws
                AssertionError("Unexpected tunnel creation")
            val error = assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
            assertEquals(
                "JDBC parameter '${key.trim()}' conflicts with DB Name. Update or remove it in JDBC URL Params.",
                error.message,
            )
            assertNull(error.cause)
            verify(exactly = 0) { createTunnelSession(any(), any(), any()) }
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["database", "databaseName", "DATABASE", " DatabaseName ", "databa\u017feName"],
    )
    fun `accepts matching database settings`(key: String) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                database = "configured-db",
                jdbcUrlParams = "$key=configured-db",
            )
        assertEquals("configured-db", config.toSQLServerDataSource().databaseName)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "database=saved-db;databaseName=configured-db",
                "databaseName=saved-db;DATABASE=configured-db",
                "database=saved-db;database=configured-db",
            ],
    )
    fun `checks the final database assignment`(parameters: String) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                database = "configured-db",
                jdbcUrlParams = parameters,
            )
        assertEquals("configured-db", config.toSQLServerDataSource().databaseName)
    }

    @Test
    fun `conflicting final database assignment names its setting`() {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                database = "configured-db",
                jdbcUrlParams = "database=configured-db;databaseName=saved-db",
            )
        val error = assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
        assertEquals(
            "JDBC parameter 'databaseName' conflicts with DB Name. Update or remove it in JDBC URL Params.",
            error.message,
        )
    }

    @Test
    fun `driver uses the final database URL setting`() {
        val properties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(
                    "jdbc:sqlserver://localhost:1433;databaseName=configured-db;database=saved-db",
                    java.util.Properties(),
                )
                .associate { it.name to it.value }
        assertEquals("saved-db", properties["databaseName"])
    }

    @ParameterizedTest
    @MethodSource("invalidHosts")
    fun `rejects invalid hosts without their values`(host: String) {
        val config = DataSourceFactoryTest.Fixtures.defaultConfig.copy(host = host)
        val error = assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
        assertEquals("Host must be one hostname, IPv4 address, or IPv6 address.", error.message)
        assertNull(error.cause)
    }

    @ParameterizedTest
    @MethodSource("validHosts")
    fun `accepts one hostname or IP address`(host: String) {
        val config = DataSourceFactoryTest.Fixtures.defaultConfig.copy(host = host)
        val dataSource = config.toSQLServerDataSource()
        assertEquals(host.trim().removeSurrounding("[", "]"), dataSource.serverName)
        assertEquals(config.port, dataSource.portNumber)
        assertEquals(config.database, dataSource.databaseName)
        assertEquals("NotSpecified", dataSource.authentication)
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["db;applicationName=example", "{db}", "db}", "db\nname", "db\u0000name"],
    )
    fun `rejects database delimiters without the value`(database: String) {
        val config = DataSourceFactoryTest.Fixtures.defaultConfig.copy(database = database)
        val error = assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
        assertEquals(
            "Database must not contain JDBC URL delimiters or control characters.",
            error.message,
        )
        assertNull(error.cause)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "applicationName=Valid Name&socketTimeout=12",
                "applicationName=Valid Name;socketTimeout=12",
                "applicationName={Valid; Name}&socketTimeout=12",
                "applicationName={Valid}} Name};socketTimeout=12",
            ],
    )
    fun `keeps valid parameter values literal`(parameters: String) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                database = "sales reports_2026%",
                user = "user;name",
                password = "literal;password",
                jdbcUrlParams = parameters,
            )
        val dataSource = config.toSQLServerDataSource()
        val properties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(dataSource.url, java.util.Properties())
                .associate { it.name to it.value }
        val expectedName =
            when {
                "Valid;" in parameters -> "Valid; Name"
                "Valid}}" in parameters -> "Valid} Name"
                else -> "Valid Name"
            }
        assertEquals(expectedName, properties["applicationName"])
        assertEquals("12", properties["socketTimeout"])
        assertEquals(config.database, dataSource.databaseName)
        assertEquals(config.user, dataSource.user)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "applicationName=R&D;loginTimeout=30",
                "applicationName={R&D};loginTimeout=30",
                "applicationName=R&D;loginTimeout=30;",
            ],
    )
    fun `preserves literal ampersands in legacy settings`(parameters: String) {
        val config = DataSourceFactoryTest.Fixtures.defaultConfig.copy(jdbcUrlParams = parameters)
        val driver = com.microsoft.sqlserver.jdbc.SQLServerDriver()
        val original =
            driver
                .getPropertyInfo("jdbc:sqlserver://;$parameters", java.util.Properties())
                .associate { it.name to it.value }
        val parsed =
            driver
                .getPropertyInfo(config.toSQLServerDataSource().url, java.util.Properties())
                .associate { it.name to it.value }
        assertEquals("R&D", original["applicationName"])
        assertEquals(original["applicationName"], parsed["applicationName"])
        assertEquals("30", parsed["loginTimeout"])
    }

    @ParameterizedTest
    @ValueSource(strings = ["R&D", "R&&D", "R&"])
    fun `preserves a literal ampersand in a single setting`(name: String) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                jdbcUrlParams = "applicationName=$name",
            )
        val driver = com.microsoft.sqlserver.jdbc.SQLServerDriver()
        val original =
            driver
                .getPropertyInfo("jdbc:sqlserver://;applicationName=$name", java.util.Properties())
                .associate { it.name to it.value }
        val parsed =
            driver
                .getPropertyInfo(config.toSQLServerDataSource().url, java.util.Properties())
                .associate { it.name to it.value }
        assertEquals(name, original["applicationName"])
        assertEquals(original["applicationName"], parsed["applicationName"])
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "applicationName=R&D&loginTimeout=30",
                "applicationName={R&D}&loginTimeout=30",
                "applicationName={R;D}&loginTimeout=30",
            ],
    )
    fun `keeps literal values with ampersand separators`(parameters: String) {
        val config = DataSourceFactoryTest.Fixtures.defaultConfig.copy(jdbcUrlParams = parameters)
        val parsed =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(config.toSQLServerDataSource().url, java.util.Properties())
                .associate { it.name to it.value }
        assertEquals(if ("R&D" in parameters) "R&D" else "R;D", parsed["applicationName"])
        assertEquals("30", parsed["loginTimeout"])
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "applicationName=R&D;authentication=SqlPassword",
                "applicationName={R&D}&authentication=SqlPassword",
                "applicationName=R&D&authentication=SqlPassword",
            ],
    )
    fun `rejects restricted keys after application names`(parameters: String) {
        val config = DataSourceFactoryTest.Fixtures.defaultConfig.copy(jdbcUrlParams = parameters)
        val error = assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
        assertEquals("JDBC parameter 'authentication' is not supported.", error.message)
    }

    @Test
    fun `rejects a database conflict after a legacy application name`() {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                jdbcUrlParams = "applicationName=R&D;database=saved-db",
            )
        val error = assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
        assertEquals(
            "JDBC parameter 'database' conflicts with DB Name. Update or remove it in JDBC URL Params.",
            error.message,
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            ["encrypt=true;Encrypt=false;encrypt=true", "encrypt=true&Encrypt=false&encrypt=true"],
    )
    fun `preserves the last assignment for repeated parameter names`(parameters: String) {
        val config = DataSourceFactoryTest.Fixtures.defaultConfig.copy(jdbcUrlParams = parameters)
        val properties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(config.toSQLServerDataSource().url, java.util.Properties())
                .associate { it.name to it.value }
        assertEquals("true", properties["encrypt"])
    }

    @Test
    fun `keeps TLS values literal`() {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                sslMethod =
                    EncryptedVerify(
                        trustStoreName = "store;name}",
                        trustStorePassword = "literal;password}",
                        hostNameInCertificate = "cert;name}",
                    ),
            )
        val dataSource = config.toSQLServerDataSource()
        val properties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(dataSource.url, java.util.Properties())
                .associate { it.name to it.value }
        assertEquals("", properties["trustStorePassword"])
        assertEquals("literal;password}", storedTrustStorePassword(dataSource))
        assertEquals("cert;name}", properties["hostNameInCertificate"])
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = ["store-password", "literal;password}", "R&D", "", " leading value "])
    fun `keeps configured trust store passwords literal and out of the URL`(password: String?) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                sslMethod = EncryptedVerify(trustStorePassword = password),
            )
        val dataSource = config.toSQLServerDataSource()
        assertEquals(password, storedTrustStorePassword(dataSource))
        assertFalse(
            dataSource.url.contains("trustStorePassword", ignoreCase = true),
            dataSource.url,
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["trustStorePassword", "TRUSTSTOREPASSWORD", "tru\u017ftStorePassword"])
    fun `keeps saved trust store passwords in the data source`(key: String) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                sslMethod = EncryptedVerify(trustStorePassword = "configured-password"),
                jdbcUrlParams = "$key={saved;password}}}",
            )
        val dataSource = config.toSQLServerDataSource()
        assertEquals("saved;password}", storedTrustStorePassword(dataSource))
        assertFalse(
            dataSource.url.contains("trustStorePassword", ignoreCase = true),
            dataSource.url,
        )
    }

    @Test
    fun `keeps the final saved trust store password`() {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                jdbcUrlParams =
                    "trustStorePassword=first;TRUSTSTOREPASSWORD=second;trustStorePassword=third",
            )
        val dataSource = config.toSQLServerDataSource()
        assertEquals("third", storedTrustStorePassword(dataSource))
        assertFalse(
            dataSource.url.contains("trustStorePassword", ignoreCase = true),
            dataSource.url,
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["keyStoreSecret", "KEYSTORESECRET", " keyStoreSecret ", "keyStore\u017fecret"],
    )
    fun `keeps saved key store secrets out of the URL`(key: String) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                jdbcUrlParams = "$key={saved;secret}}}",
            )
        val dataSource = config.toSQLServerDataSource()
        assertEquals("saved;secret}", storedKeyStoreSecret(dataSource))
        assertFalse(dataSource.url.contains("keyStoreSecret", ignoreCase = true), dataSource.url)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "R&D", " leading value "])
    fun `keeps saved key store secrets literal`(secret: String) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                jdbcUrlParams = "keyStoreSecret={$secret}",
            )
        val dataSource = config.toSQLServerDataSource()
        assertEquals(secret, storedKeyStoreSecret(dataSource))
        assertFalse(dataSource.url.contains("keyStoreSecret", ignoreCase = true), dataSource.url)
    }

    @Test
    fun `keeps the final saved key store secret`() {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                jdbcUrlParams = "keyStoreSecret=first;KEYSTORESECRET=second;keyStoreSecret=third",
            )
        val dataSource = config.toSQLServerDataSource()
        assertEquals("third", storedKeyStoreSecret(dataSource))
        assertFalse(dataSource.url.contains("keyStoreSecret", ignoreCase = true), dataSource.url)
    }

    @Test
    fun `leaves an absent key store secret unset`() {
        assertNull(
            storedKeyStoreSecret(
                DataSourceFactoryTest.Fixtures.defaultConfig.toSQLServerDataSource(),
            ),
        )
    }

    private fun storedKeyStoreSecret(dataSource: SQLServerDataSource): String? {
        // The driver has no getter for this setting.
        val field = SQLServerDataSource::class.java.getDeclaredField("connectionProps")
        field.isAccessible = true
        return (field.get(dataSource) as java.util.Properties).getProperty("keyStoreSecret")
    }

    @Test
    fun `secrets are absent from driver FINE records`() {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                sslMethod = EncryptedVerify(trustStorePassword = "literal;password}"),
                jdbcUrlParams = "keyStoreSecret={literal;secret}}}",
            )
        val dataSource = config.toSQLServerDataSource()
        val records = mutableListOf<String>()
        val handler =
            object : Handler() {
                override fun publish(record: LogRecord) {
                    records.add(record.message)
                }

                override fun flush() = Unit

                override fun close() = Unit
            }
        val logger = Logger.getLogger("com.microsoft.sqlserver.jdbc.internals.SQLServerDriver")
        val previousLevel = logger.level
        try {
            logger.level = Level.FINE
            logger.addHandler(handler)
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(dataSource.url, java.util.Properties())
            assertTrue(records.any { it.contains("encrypt") }, records.toString())
            assertFalse(
                records.any { it.contains("trustStorePassword", ignoreCase = true) },
                records.toString(),
            )
            assertFalse(records.any { it.contains("literal;password}") }, records.toString())
            assertFalse(
                records.any { it.contains("keyStoreSecret", ignoreCase = true) },
                records.toString(),
            )
            assertFalse(records.any { it.contains("literal;secret}") }, records.toString())
        } finally {
            logger.removeHandler(handler)
            logger.level = previousLevel
        }
    }

    private fun storedTrustStorePassword(dataSource: SQLServerDataSource): String? {
        // The driver exposes this getter only within its package.
        val getter = SQLServerDataSource::class.java.getDeclaredMethod("getTrustStorePassword")
        getter.isAccessible = true
        return getter.invoke(dataSource) as String?
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "applicationName={unclosed",
                "applicationName={closed}extra",
                "applicationName={R&D}&missing-value",
                "applicationName=R&D&=value",
                "applicationName={R&D}extra;loginTimeout=30",
                "=value",
                "missing-value",
            ],
    )
    fun `reports invalid parameter syntax without the value`(parameters: String) {
        val config = DataSourceFactoryTest.Fixtures.defaultConfig.copy(jdbcUrlParams = parameters)
        val error = assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
        assertEquals(
            "JDBC parameters must use key=value pairs separated by '&' or ';'.",
            error.message,
        )
        assertNull(error.cause)
    }

    companion object {
        @JvmStatic
        fun unsupportedKeys(): List<String> =
            listOf(
                    "authentication",
                    "socketFactoryClass",
                    "trustManagerClass",
                    "accessTokenCallbackClass",
                )
                .flatMap { key ->
                    listOf(
                            key.lowercase(),
                            key.uppercase(),
                            key.mapIndexed { index, character ->
                                    if (index % 2 == 0) character.uppercaseChar()
                                    else character.lowercaseChar()
                                }
                                .joinToString(""),
                            "  $key  ",
                            key.replace("i", "\u0130", ignoreCase = true),
                            key.replace("i", "\u0131", ignoreCase = true),
                            key.replace("s", "\u017f", ignoreCase = true),
                        )
                        .distinct()
                }

        @JvmStatic
        fun invalidHosts(): List<String> =
            listOf(
                "",
                " ",
                "db name",
                "db.example.com:1433",
                "db\\instance",
                "db1,db2",
                "db;applicationName=example",
                "db/path",
                "db?name=value",
                "db#name",
                "user@db",
                "-db",
                "db-",
                "db..example",
                "db_name",
                "[127.0.0.1]",
                "[::1]:1433",
                "2001:db8:::1",
                "2001:db8::g",
                "fe80::1%lo0",
                "256.1.1.1",
                "127.1",
                "2130706433",
                "01.2.3.4",
                "db\nname",
                "db\tname",
                "café.example",
                "db%20name",
                "a".repeat(64),
                List(5) { "a".repeat(63) }.joinToString("."),
            )

        @JvmStatic
        fun validHosts(): List<String> =
            listOf(
                "localhost",
                "db.example.com",
                "DB-1.example.com",
                "1db.example.com",
                "db.example.com.",
                "  db.example.com  ",
                "192.0.2.10",
                "0.0.0.0",
                "::1",
                "2001:db8::1",
                "[2001:db8::1]",
                "::ffff:192.0.2.10",
                "a".repeat(63) + ".example",
            )
    }
}
