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
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.parallel.ResourceLock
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
        val expected =
            if (key.trim().matches("[A-Za-z][A-Za-z0-9]*".toRegex()))
                "JDBC parameter '${key.trim()}' is not supported."
            else
                "JDBC parameter names must start with an ASCII letter and contain only ASCII letters and digits."
        assertEquals(expected, error.message)
        assertNull(error.cause)
    }

    /** Saved configurations use these parameters, so they stay accepted. */
    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "trustStore",
                "TRUSTSTORE",
                "trustStoreType",
                "TRUSTSTORETYPE",
                "serverCertificate",
                "SERVERCERTIFICATE",
                "clientCertificate",
                "CLIENTCERTIFICATE",
                "clientKey",
                "CLIENTKEY",
                "keyStoreLocation",
                "KEYSTORELOCATION",
            ],
    )
    fun `accepts JDBC parameters that name a file or a trust store`(key: String) {
        for (sslMethod in listOf(Unencrypted(), EncryptedTrust(), EncryptedVerify())) {
            val config =
                DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                    sslMethod = sslMethod,
                    jdbcUrlParams = "loginTimeout=30;$key=/saved/value",
                )
            val dataSource = config.toSQLServerDataSource()
            assertTrue(dataSource.url.contains(";$key={/saved/value}"), dataSource.url)
            val properties =
                com.microsoft.sqlserver.jdbc
                    .SQLServerDriver()
                    .getPropertyInfo(dataSource.url, java.util.Properties())
                    .associate { it.name.lowercase() to it.value }
            assertEquals("/saved/value", properties[key.lowercase()])
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["JavaKeyStorePassword", "javakeystorepassword"])
    fun `accepts the key store authentication that uses a key store file`(value: String) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                jdbcUrlParams =
                    "keyStoreAuthentication=$value;keyStoreLocation=/saved/keys.jks;keyStoreSecret=saved-secret",
            )
        val dataSource = config.toSQLServerDataSource()
        assertTrue(dataSource.url.contains(";keyStoreAuthentication={$value}"), dataSource.url)
        assertTrue(dataSource.url.contains(";keyStoreLocation={/saved/keys.jks}"), dataSource.url)
        assertEquals("saved-secret", storedKeyStoreSecret(dataSource))
    }

    @Test
    fun `names the deprecated JDBC parameters without their values`() {
        val parameters =
            MssqlConnectionValidation.jdbcParameters(
                "loginTimeout=30;TRUSTSTORE=/private/store.p12;trustStorePassword=private-password;" +
                    "truststoretype=PKCS12;serverCertificate=/private/server.pem;" +
                    "clientCertificate=/private/client.pem;clientKey=/private/client.key;" +
                    "keyStoreLocation=/private/keys.jks;keyStoreSecret=private-secret",
            )
        val names = deprecatedFileParameterNames(parameters)
        assertEquals(
            listOf(
                "trustStore",
                "trustStoreType",
                "trustStorePassword",
                "serverCertificate",
                "clientCertificate",
                "clientKey",
                "keyStoreLocation",
            ),
            names,
        )
        assertFalse(names.any { "private" in it || "PKCS12" in it }, names.toString())
    }

    @Test
    fun `names only the deprecated JDBC parameters that are set`() {
        assertEquals(
            listOf("trustStore", "clientKey"),
            deprecatedFileParameterNames(
                MssqlConnectionValidation.jdbcParameters(
                    "clientKey=/private/a.key&trustStore=/private/a.p12&trustSTORE=/private/b.p12",
                ),
            ),
        )
        assertEquals(
            emptyList<String>(),
            deprecatedFileParameterNames(
                MssqlConnectionValidation.jdbcParameters(
                    "loginTimeout=30;keyStoreAuthentication=JavaKeyStorePassword;keyStoreSecret=x",
                ),
            ),
        )
        assertEquals(emptyList<String>(), deprecatedFileParameterNames(emptyMap()))
    }

    // Static mocks are global: tests that mock the tunnel must not overlap.
    @ResourceLock("createTunnelSession")
    @ParameterizedTest
    @ValueSource(
        strings = ["database", "databaseName", "DATABASE", " DatabaseName "],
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
        strings = ["database", "databaseName", "DATABASE", " DatabaseName "],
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
                "applicationName=R&D;authentication=ActiveDirectoryManagedIdentity",
                "applicationName={R&D}&authentication=ActiveDirectoryManagedIdentity",
                "applicationName=R&D&authentication=ActiveDirectoryManagedIdentity",
            ],
    )
    fun `rejects restricted keys after application names`(parameters: String) {
        val config = DataSourceFactoryTest.Fixtures.defaultConfig.copy(jdbcUrlParams = parameters)
        val error = assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
        assertEquals("JDBC parameter 'authentication' has an unsupported value.", error.message)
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
        // Without a JDBC trust store the two saved trust store settings are not sent to the driver.
        assertEquals("", properties["trustStorePassword"])
        assertNull(storedTrustStorePassword(dataSource))
        assertFalse(dataSource.url.contains("trustStore", ignoreCase = true), dataSource.url)
        assertEquals("cert;name}", properties["hostNameInCertificate"])
    }

    /** The driver would apply the password to Java's own trust store and fail on a wrong one. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = ["store-password", "literal;password}", "R&D", "", " leading value "])
    fun `does not send the configured trust store password without a JDBC trust store`(
        password: String?,
    ) {
        for (parameters in listOf(null, "loginTimeout=30", "trustStoreType=PKCS12")) {
            val config =
                DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                    sslMethod = EncryptedVerify(trustStorePassword = password),
                    jdbcUrlParams = parameters,
                )
            val dataSource = config.toSQLServerDataSource()
            assertNull(storedTrustStorePassword(dataSource))
            assertFalse(
                dataSource.url.contains("trustStorePassword", ignoreCase = true),
                dataSource.url,
            )
            assertTrue(dataSource.trustStore.isNullOrEmpty(), dataSource.trustStore)
        }
    }

    /** A saved configuration can name the store in JDBC URL Params and keep its password here. */
    @ParameterizedTest
    @ValueSource(strings = ["store-password", "literal;password}", "R&D", "", " leading value "])
    fun `sends the configured trust store password with a JDBC trust store`(password: String) {
        for (key in listOf("trustStore", "TRUSTSTORE")) {
            val config =
                DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                    sslMethod = EncryptedVerify(trustStorePassword = password),
                    jdbcUrlParams = "$key=/saved/store.p12;trustStoreType=PKCS12",
                )
            val dataSource = config.toSQLServerDataSource()
            assertEquals(password, storedTrustStorePassword(dataSource))
            assertFalse(
                dataSource.url.contains("trustStorePassword", ignoreCase = true),
                dataSource.url,
            )
            assertTrue(dataSource.url.contains(";$key={/saved/store.p12}"), dataSource.url)
            assertTrue(dataSource.url.contains(";trustStoreType={PKCS12}"), dataSource.url)
        }
    }

    @Test
    fun `sends no trust store password when none is configured`() {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                sslMethod = EncryptedVerify(),
                jdbcUrlParams = "trustStore=/saved/store.jks",
            )
        val dataSource = config.toSQLServerDataSource()
        assertNull(storedTrustStorePassword(dataSource))
        assertTrue(dataSource.url.contains(";trustStore={/saved/store.jks}"), dataSource.url)
    }

    @ParameterizedTest
    @ValueSource(strings = ["trustStorePassword", "TRUSTSTOREPASSWORD"])
    fun `the JDBC trust store password wins over the configured one`(key: String) {
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                sslMethod = EncryptedVerify(trustStorePassword = "configured-password"),
                jdbcUrlParams = "trustStore=/saved/store.p12;$key=jdbc-password",
            )
        val dataSource = config.toSQLServerDataSource()
        assertEquals("jdbc-password", storedTrustStorePassword(dataSource))
        assertFalse(dataSource.url.contains("password", ignoreCase = true), dataSource.url)
        assertTrue(dataSource.url.contains(";trustStore={/saved/store.p12}"), dataSource.url)
    }

    @Test
    fun `never sends the configured trust store name`() {
        for (parameters in
            listOf(null, "trustStore=/saved/store.p12", "trustStorePassword=jdbc-password")) {
            val config =
                DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                    sslMethod =
                        EncryptedVerify(
                            trustStoreName = "configured-name",
                            trustStorePassword = "configured-password",
                        ),
                    jdbcUrlParams = parameters,
                )
            val dataSource = config.toSQLServerDataSource()
            assertFalse(
                dataSource.url.contains("trustStoreName", ignoreCase = true),
                dataSource.url,
            )
            assertFalse(dataSource.url.contains("configured", ignoreCase = true), dataSource.url)
            assertNotEquals("configured-name", dataSource.trustStore)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["trustStorePassword", "TRUSTSTOREPASSWORD"])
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
        strings = ["keyStoreSecret", "KEYSTORESECRET", " keyStoreSecret "],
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
                jdbcUrlParams =
                    "keyStoreSecret={literal;secret}}};clientKeyPassword={literal;client}}};keyVaultProviderClientKey={literal;vault}}};accessToken={literal;token}}}",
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
            assertFalse(
                records.any {
                    it.contains("clientKeyPassword", true) || it.contains("literal;client}")
                },
                records.toString(),
            )
            assertFalse(
                records.any {
                    it.contains("keyVaultProviderClientKey", true) || it.contains("literal;vault}")
                },
                records.toString(),
            )
            assertFalse(
                records.any { it.contains("accessToken", true) || it.contains("literal;token}") },
                records.toString(),
            )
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

    @ParameterizedTest
    @MethodSource("controlCharacterKeys")
    fun `rejects control characters around parameter keys`(key: String) {
        for (separator in listOf('&', ';')) {
            val config =
                DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                    jdbcUrlParams =
                        "applicationName=Reports${separator}${key}=ActiveDirectoryManagedIdentity",
                )
            assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "authentication",
                "socketFactoryClass",
                "trustManagerClass",
                "accessTokenCallbackClass",
            ],
    )
    fun `rejects restricted settings after an embedded equals and brace`(key: String) {
        val input = "a=x={&;$key=ActiveDirectoryManagedIdentity&z=}"
        assertThrows<ConfigErrorException> {
            DataSourceFactoryTest.Fixtures.defaultConfig
                .copy(jdbcUrlParams = input)
                .toSQLServerDataSource()
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "databa\u017feName",
                "tru\u017ftStorePassword",
                "keyStore\u017fecret",
                "key{name",
                "key.name",
            ],
    )
    fun `rejects parameter names outside ASCII letters and digits`(key: String) {
        val error =
            assertThrows<ConfigErrorException> {
                DataSourceFactoryTest.Fixtures.defaultConfig
                    .copy(jdbcUrlParams = "$key=value")
                    .toSQLServerDataSource()
            }
        assertEquals(
            "JDBC parameter names must start with an ASCII letter and contain only ASCII letters and digits.",
            error.message,
        )
    }

    @Test
    fun `keeps an unbraced embedded equals and brace literal`() {
        val dataSource =
            DataSourceFactoryTest.Fixtures.defaultConfig
                .copy(
                    jdbcUrlParams = "applicationName=x={&;socketTimeout=12",
                )
                .toSQLServerDataSource()
        val properties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(dataSource.url, java.util.Properties())
                .associate { it.name to it.value }
        assertEquals("x={&", properties["applicationName"])
        assertEquals("12", properties["socketTimeout"])
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "NotSpecified",
                "SqlPassword",
                "ActiveDirectoryPassword",
                "ActiveDirectoryServicePrincipal",
                "sqlpassword",
            ],
    )
    fun `accepts authentication with supplied credentials`(mode: String) {
        val dataSource =
            DataSourceFactoryTest.Fixtures.defaultConfig
                .copy(jdbcUrlParams = "authentication=$mode")
                .toSQLServerDataSource()
        val properties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(dataSource.url, java.util.Properties())
                .associate { it.name to it.value }
        assertEquals(mode, properties["authentication"])
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "ActiveDirectoryManagedIdentity",
                "ActiveDirectoryDefault",
                "ActiveDirectoryIntegrated",
                "ActiveDirectoryInteractive",
                "ActiveDirectoryServicePrincipalCertificate",
                "",
            ],
    )
    fun `rejects other custom authentication modes`(mode: String) {
        val error =
            assertThrows<ConfigErrorException> {
                DataSourceFactoryTest.Fixtures.defaultConfig
                    .copy(jdbcUrlParams = "authentication=$mode")
                    .toSQLServerDataSource()
            }
        assertEquals("JDBC parameter 'authentication' has an unsupported value.", error.message)
    }

    @Test
    fun `keeps a non-ASCII hostname accepted by the pinned URL parser`() {
        val properties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo("jdbc:sqlserver://café.example:1433", java.util.Properties())
                .associate { it.name to it.value }
        val source =
            DataSourceFactoryTest.Fixtures.defaultConfig
                .copy(host = "café.example")
                .toSQLServerDataSource()
        assertEquals("café.example", properties["serverName"])
        assertEquals(properties["serverName"], source.serverName)
    }

    @Test
    fun `keeps the named instance separate from the connection host`() {
        val dataSource =
            DataSourceFactoryTest.Fixtures.defaultConfig
                .copy(host = "my_host\\SQLEXPRESS")
                .toSQLServerDataSource()
        assertEquals("my_host", dataSource.serverName)
        assertEquals("SQLEXPRESS", dataSource.instanceName)
    }

    // Static mocks are global: tests that mock the tunnel must not overlap.
    @ResourceLock("createTunnelSession")
    @ParameterizedTest
    @ValueSource(
        strings = ["server", "serverName", "port", "portNumber", "SERVERNAME", "PORTNUMBER"],
    )
    fun `rejects endpoint conflicts before opening a tunnel`(key: String) {
        val value = if (key.startsWith("port", true)) "9999" else "other.example.com"
        val config =
            DataSourceFactoryTest.Fixtures.defaultConfig.copy(
                jdbcUrlParams = "$key=$value",
                ssh = SshPasswordAuthTunnelMethod("ssh.example.com", 22, "user", "password"),
            )
        mockkStatic(::createTunnelSession) {
            val error = assertThrows<ConfigErrorException> { config.toSQLServerDataSource() }
            val field = if (key.startsWith("port", true)) "Port" else "Host"
            assertEquals(
                "JDBC parameter '$key' conflicts with $field. Update or remove it in JDBC URL Params.",
                error.message,
            )
            verify(exactly = 0) { createTunnelSession(any(), any(), any()) }
        }
    }

    @Test
    fun `accepts matching endpoint aliases`() {
        val config = DataSourceFactoryTest.Fixtures.defaultConfig
        val source =
            config
                .copy(jdbcUrlParams = "server=${config.host};port=${config.port}")
                .toSQLServerDataSource()
        assertEquals(config.host, source.serverName)
        assertEquals(config.port, source.portNumber)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "literal;password}", "R&D"])
    fun `keeps custom key credentials out of the URL`(value: String) {
        val dataSource =
            DataSourceFactoryTest.Fixtures.defaultConfig
                .copy(
                    jdbcUrlParams =
                        "CLIENTKEYPASSWORD=${MssqlConnectionValidation.jdbcUrlValue(value)};keyVaultProviderClientKey=${MssqlConnectionValidation.jdbcUrlValue(value)}",
                )
                .toSQLServerDataSource()
        assertFalse(dataSource.url.contains("clientKeyPassword", true), dataSource.url)
        assertFalse(dataSource.url.contains("keyVaultProviderClientKey", true), dataSource.url)
        val field =
            SQLServerDataSource::class.java.getDeclaredField("connectionProps").apply {
                isAccessible = true
            }
        assertEquals(
            value,
            (field.get(dataSource) as java.util.Properties).getProperty("clientKeyPassword"),
        )
        assertEquals(
            value,
            (field.get(dataSource) as java.util.Properties).getProperty(
                "keyVaultProviderClientKey",
            ),
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "failoverPartner=other",
                "accessTokenCallback=callback",
                "gsscredential=credential",
                "enclaveAttestationUrl=https://example.com",
                "enclaveAttestationProtocol=HGS",
                "fips=true",
                "keyStoreAuthentication=KeyVaultManagedIdentity",
            ],
    )
    fun `rejects additional unsupported driver settings`(parameters: String) {
        assertThrows<ConfigErrorException> {
            DataSourceFactoryTest.Fixtures.defaultConfig
                .copy(jdbcUrlParams = parameters)
                .toSQLServerDataSource()
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "literal;token}", "R&D"])
    fun `keeps explicit access tokens out of the URL`(value: String) {
        val dataSource =
            DataSourceFactoryTest.Fixtures.defaultConfig
                .copy(
                    jdbcUrlParams = "ACCESSTOKEN=${MssqlConnectionValidation.jdbcUrlValue(value)}",
                )
                .toSQLServerDataSource()
        assertEquals(value, dataSource.accessToken)
        assertFalse(dataSource.url.contains("accessToken", true), dataSource.url)
    }

    @Test
    fun `preserves explicit key vault credentials and session defaults`() {
        DataSourceFactoryTest.Fixtures.defaultConfig
            .copy(
                jdbcUrlParams =
                    "keyStoreAuthentication=KeyVaultClientSecret;keyStorePrincipalId=id;keyStoreSecret=secret;keyVaultProviderClientId=id;keyVaultProviderClientKey=secret;fips=false",
            )
            .toSQLServerDataSource()
    }

    @Test
    fun `driver catalog changes require an explicit review`() {
        val expected =
            listOf(
                    "AADSecurePrincipalId",
                    "AADSecurePrincipalSecret",
                    "TransparentNetworkIPResolution",
                    "accessTokenCallback",
                    "accessTokenCallbackClass",
                    "applicationIntent",
                    "applicationName",
                    "authentication",
                    "authenticationScheme",
                    "bulkCopyForBatchInsertAllowEncryptedValueModifications",
                    "bulkCopyForBatchInsertBatchSize",
                    "bulkCopyForBatchInsertCheckConstraints",
                    "bulkCopyForBatchInsertFireTriggers",
                    "bulkCopyForBatchInsertKeepIdentity",
                    "bulkCopyForBatchInsertKeepNulls",
                    "bulkCopyForBatchInsertTableLock",
                    "cacheBulkCopyMetadata",
                    "calcBigDecimalPrecision",
                    "cancelQueryTimeout",
                    "clientCertificate",
                    "clientKey",
                    "clientKeyPassword",
                    "columnEncryptionSetting",
                    "connectRetryCount",
                    "connectRetryInterval",
                    "databaseName",
                    "datetimeParameterType",
                    "delayLoadingLobs",
                    "disableStatementPooling",
                    "domain",
                    "enablePrepareOnFirstPreparedStatementCall",
                    "enclaveAttestationProtocol",
                    "enclaveAttestationUrl",
                    "encrypt",
                    "failoverPartner",
                    "fips",
                    "hostNameInCertificate",
                    "iPAddressPreference",
                    "instanceName",
                    "integratedSecurity",
                    "jaasConfigurationName",
                    "keyStoreAuthentication",
                    "keyStoreLocation",
                    "keyStorePrincipalId",
                    "keyStoreSecret",
                    "keyVaultProviderClientId",
                    "keyVaultProviderClientKey",
                    "lastUpdateCount",
                    "lockTimeout",
                    "loginTimeout",
                    "maxResultBuffer",
                    "msiClientId",
                    "multiSubnetFailover",
                    "packetSize",
                    "password",
                    "portNumber",
                    "prepareMethod",
                    "queryTimeout",
                    "realm",
                    "replication",
                    "responseBuffering",
                    "retryConn",
                    "retryExec",
                    "selectMethod",
                    "sendStringParametersAsUnicode",
                    "sendTemporalDataTypesAsStringForBulkCopy",
                    "sendTimeAsDatetime",
                    "serverCertificate",
                    "serverName",
                    "serverNameAsACE",
                    "serverPreparedStatementDiscardThreshold",
                    "serverSpn",
                    "socketFactoryClass",
                    "socketFactoryConstructorArg",
                    "socketTimeout",
                    "sslProtocol",
                    "statementPoolingCacheSize",
                    "trustManagerClass",
                    "trustManagerConstructorArg",
                    "trustServerCertificate",
                    "trustStore",
                    "trustStorePassword",
                    "trustStoreType",
                    "useBulkCopyForBatchInsert",
                    "useDefaultGSSCredential",
                    "useDefaultJaasConfig",
                    "useFmtOnly",
                    "user",
                    "workstationID",
                    "xopenStates",
                )
                .sorted()
        val actual =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo("jdbc:sqlserver://", java.util.Properties())
                .map { it.name }
                .sorted()
        assertEquals(expected, actual)
    }

    companion object {
        @JvmStatic
        fun controlCharacterKeys(): List<String> =
            ((0..8) + (14..27)).flatMap { code ->
                listOf(
                        "authentication",
                        "socketFactoryClass",
                        "trustManagerClass",
                        "accessTokenCallbackClass",
                    )
                    .flatMap { key -> listOf("${code.toChar()}$key", "$key${code.toChar()}") }
            }

        @JvmStatic
        fun unsupportedKeys(): List<String> =
            listOf(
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
                "db1,db2",
                "db;applicationName=example",
                "db/path",
                "db?name=value",
                "db#name",
                "user@db",
                "-db",
                "db-",
                "db..example",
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
                "db%20name",
                "a".repeat(64),
                List(5) { "a".repeat(63) }.joinToString("."),
            )

        @JvmStatic
        fun validHosts(): List<String> =
            listOf(
                "localhost",
                "sql_server",
                "my_db.internal.example.com",
                "café.example",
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
