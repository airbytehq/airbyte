/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.check.CloudHostCheck
import io.airbyte.cdk.jdbc.SSLCertificateUtils
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class MssqlConnectionValidationTest {
    @ParameterizedTest
    @MethodSource("unsupportedKeys")
    fun `rejects unsupported JDBC keys without their values`(key: String, driverName: String) {
        val spec = specification().apply { jdbcUrlParams = "$key=value-must-stay-private" }
        val error =
            assertThrows<ConfigErrorException> {
                MsSqlServerSourceConfigurationFactory().make(spec)
            }
        // The message carries the driver's spelling, never the text the user typed.
        assertEquals("JDBC parameter '$driverName' is not supported.", error.message)
        assertNull(error.cause)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "connection.factory.class",
                "initial.statements",
                "hostname",
                "dbname",
                "driver.socketFactoryClass",
                "database.connection.factory.class",
                "notADriverProperty",
                // Java's String.trim() strips these characters and Kotlin's does not. The name
                // matches nothing, and it is never written into a URL the driver would re-read.
                "\u0001authentication",
                "socketFactoryClass\u001b",
                "x;authentication",
            ],
    )
    fun `drops settings outside the Microsoft JDBC property catalog`(key: String) {
        val baseline = MsSqlServerSourceConfigurationFactory().make(specification())
        val config =
            MsSqlServerSourceConfigurationFactory()
                .make(
                    specification().apply {
                        jdbcUrlParams = "$key=value-must-stay-private&applicationName=Reports"
                    },
                )
        // The driver ignores names it does not define, so they are not an error. They must not
        // reach Debezium either, which reads the same map.
        assertEquals(baseline.jdbcProperties.keys + "applicationName", config.jdbcProperties.keys)
        assertFalse(config.jdbcProperties.values.contains("value-must-stay-private"))
        assertEquals("Reports", config.jdbcProperties["applicationName"])
    }

    @Test
    fun `driver property catalog matches the reviewed snapshot`() {
        val catalog =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo("jdbc:sqlserver://", java.util.Properties())
                .map { it.name }
                .toSet()
        // Every name in the catalog is accepted unless MssqlConnectionValidation denies it. When
        // a driver upgrade changes this set, decide for each new name whether it loads a class,
        // reads a file, changes the authentication or contacts another endpoint, deny it if so,
        // and then update the snapshot.
        assertEquals(reviewedDriverCatalog, catalog)
    }

    @ParameterizedTest
    @ValueSource(strings = ["KeyVaultClientSecret", "keyvaultclientsecret"])
    fun `accepts the client secret key store authentication`(value: String) {
        val config =
            MsSqlServerSourceConfigurationFactory()
                .make(
                    specification().apply {
                        jdbcUrlParams =
                            "columnEncryptionSetting=Enabled&keyStoreAuthentication=$value"
                    },
                )
        assertEquals(value, config.jdbcProperties["keyStoreAuthentication"])
        assertEquals("Enabled", config.jdbcProperties["columnEncryptionSetting"])
    }

    @ParameterizedTest
    @ValueSource(strings = ["KeyVaultManagedIdentity", "JavaKeyStorePassword", "", "other"])
    fun `rejects key store authentication that uses ambient or local credentials`(value: String) {
        val error =
            assertThrows<ConfigErrorException> {
                MsSqlServerSourceConfigurationFactory()
                    .make(
                        specification().apply { jdbcUrlParams = "KEYSTOREAUTHENTICATION=$value" },
                    )
            }
        assertEquals(
            "JDBC parameter 'keyStoreAuthentication' supports only KeyVaultClientSecret.",
            error.message,
        )
        assertNull(error.cause)
    }

    @Test
    fun `canonicalizes supported JDBC keys and aliases before forwarding`() {
        val config =
            MsSqlServerSourceConfigurationFactory()
                .make(
                    specification().apply {
                        jdbcUrlParams =
                            " APPLICATIONNAME =Reports&SOCKETTIMEOUT=12&userName=custom&database=master"
                    },
                )
        assertEquals("Reports", config.jdbcProperties["applicationName"])
        assertEquals("12", config.jdbcProperties["socketTimeout"])
        assertEquals("test-user", config.jdbcProperties["user"])
        assertEquals("master", config.jdbcProperties["databaseName"])
        assertEquals(false, config.jdbcProperties.containsKey("APPLICATIONNAME"))
        assertEquals(false, config.jdbcProperties.containsKey("userName"))
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["database", "databaseName", "DATABASENAME", " DATABASE ", "databa\u017feName"],
    )
    fun `rejects custom database settings that conflict with Database`(key: String) {
        val error =
            assertThrows<ConfigErrorException> {
                MsSqlServerSourceConfigurationFactory()
                    .make(specification().apply { jdbcUrlParams = "$key=saved-db" })
            }
        assertEquals("JDBC parameter 'databaseName' must match Database.", error.message)
        assertNull(error.cause)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "MASTER"])
    fun `compares the custom database value exactly`(value: String) {
        val error =
            assertThrows<ConfigErrorException> {
                MsSqlServerSourceConfigurationFactory()
                    .make(specification().apply { jdbcUrlParams = "databaseName=$value" })
            }
        assertEquals("JDBC parameter 'databaseName' must match Database.", error.message)
        assertNull(error.cause)
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["database", "databaseName", "DATABASENAME", " DATABASE ", "databa\u017feName"],
    )
    fun `accepts matching custom database settings`(key: String) {
        val config =
            MsSqlServerSourceConfigurationFactory()
                .make(specification().apply { jdbcUrlParams = "$key=master" })
        val properties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(
                    String.format(config.jdbcUrlFmt, config.realHost, config.realPort),
                    java.util.Properties().apply { putAll(config.jdbcProperties) },
                )
                .associate { it.name to it.value }
        assertEquals("master", properties["databaseName"])
        assertFalse(config.jdbcProperties.containsKey("database"))
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "unassigned-private-fragment",
                "APPLICATIONNAME=Reports&unassigned-private-fragment&SOCKETTIMEOUT=12",
                "=unassigned-private-fragment",
            ],
    )
    fun `ignores malformed JDBC fragments without treating them as keys`(parameters: String) {
        val config =
            MsSqlServerSourceConfigurationFactory()
                .make(specification().apply { jdbcUrlParams = parameters })
        assertFalse(config.jdbcProperties.keys.any { it.contains("unassigned-private-fragment") })
        if (parameters.contains("APPLICATIONNAME")) {
            assertEquals("Reports", config.jdbcProperties["applicationName"])
            assertEquals("12", config.jdbcProperties["socketTimeout"])
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "serverName=other.example.com",
                "SERVERNAME=other.example.com",
                "server=other.example.com",
                "portNumber=1444",
                "PORTNUMBER=1444",
                "port=1444",
            ],
    )
    fun `rejects custom endpoint settings that conflict with Host or Port`(parameter: String) {
        val error =
            assertThrows<ConfigErrorException> {
                MsSqlServerSourceConfigurationFactory()
                    .make(specification().apply { jdbcUrlParams = parameter })
            }
        val key =
            if (parameter.startsWith("port", ignoreCase = true)) "portNumber" else "serverName"
        val field = if (key == "portNumber") "Port" else "Host"
        assertEquals("JDBC parameter '$key' must match $field.", error.message)
        assertNull(error.cause)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "serverName=db.example.com",
                "SERVER=DB.EXAMPLE.COM.",
                "portNumber=1433",
                "port=01433",
                "serverName=db.example.com&portNumber=1433",
            ],
    )
    fun `matching endpoint settings do not override the connection URL`(parameters: String) {
        val config =
            MsSqlServerSourceConfigurationFactory()
                .make(specification().apply { jdbcUrlParams = parameters })
        assertFalse(config.jdbcProperties.containsKey("serverName"))
        assertFalse(config.jdbcProperties.containsKey("portNumber"))
        val properties = java.util.Properties().apply { putAll(config.jdbcProperties) }
        val url = String.format(config.jdbcUrlFmt, config.realHost, config.realPort)
        val effectiveProperties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(url, properties)
                .associate { it.name to it.value }
        assertEquals("db.example.com", effectiveProperties["serverName"])
        assertEquals("1433", effectiveProperties["portNumber"])
    }

    @Test
    fun `matching IPv6 endpoint settings use the configured connection URL`() {
        val config =
            MsSqlServerSourceConfigurationFactory()
                .make(
                    specification().apply {
                        host = "2001:db8::1"
                        jdbcUrlParams = "serverName=[2001:0db8:0:0:0:0:0:1]&portNumber=1433"
                    },
                )
        assertEquals("2001:db8::1", config.realHost)
        assertFalse(config.jdbcProperties.containsKey("serverName"))
        assertFalse(config.jdbcProperties.containsKey("portNumber"))
    }

    @ParameterizedTest
    @MethodSource("invalidHosts")
    fun `rejects invalid hosts without their values`(host: String) {
        val error =
            assertThrows<ConfigErrorException> {
                MsSqlServerSourceConfigurationFactory()
                    .make(specification().apply { this.host = host })
            }
        assertEquals("Host must be one hostname, IPv4 address, or IPv6 address.", error.message)
        assertNull(error.cause)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "db.example.com:1433",
                "[::1]:1433",
                "db/path",
                "user@db",
                "sqlserver://user@db.example.com:1433/master",
            ],
    )
    fun `points a URL or a host with a port at the Port field`(host: String) {
        val error =
            assertThrows<ConfigErrorException> {
                MsSqlServerSourceConfigurationFactory()
                    .make(specification().apply { this.host = host })
            }
        assertEquals(CloudHostCheck.HOST_SYNTAX_MESSAGE, error.message)
        assertNull(error.cause)
    }

    @ParameterizedTest
    @ValueSource(strings = ["SQLEXPRESS", "MSSQL_2022", "inst\$1", "a#b"])
    fun `splits an instance name off Host the way the driver splits its URL`(instance: String) {
        val spec = specification().apply { host = " db.example.com\\$instance " }
        val config = MsSqlServerSourceConfigurationFactory().make(spec)
        assertEquals("db.example.com", config.realHost)
        assertEquals(instance.lowercase(), config.jdbcProperties["instanceName"])
        val driver = com.microsoft.sqlserver.jdbc.SQLServerDriver()
        val effective =
            driver
                .getPropertyInfo(
                    String.format(config.jdbcUrlFmt, config.realHost, config.realPort),
                    java.util.Properties().apply { putAll(config.jdbcProperties) },
                )
                .associate { it.name to it.value }
        // Versions before 5.1.8 put Host in the URL authority, where the driver split it.
        val previous =
            driver
                .getPropertyInfo(
                    "jdbc:sqlserver://db.example.com\\$instance:1433;databaseName=master",
                    java.util.Properties().apply {
                        putAll(config.jdbcProperties - "instanceName" - "databaseName")
                    },
                )
                .associate { it.name to it.value }
        assertEquals(previous, effective)
        assertEquals(instance.lowercase(), effective["instanceName"])
    }

    @Test
    fun `a custom instanceName parameter wins over the instance in Host`() {
        val config =
            MsSqlServerSourceConfigurationFactory()
                .make(
                    specification().apply {
                        host = "db.example.com\\FROMHOST"
                        jdbcUrlParams = "instanceName=FROMPARAMS"
                    },
                )
        assertEquals("db.example.com", config.realHost)
        assertEquals("FROMPARAMS", config.jdbcProperties["instanceName"])
    }

    @ParameterizedTest
    @MethodSource("validHosts")
    fun `accepts one hostname or IP address`(host: String) {
        val spec = specification().apply { this.host = host }
        val config = MsSqlServerSourceConfigurationFactory().make(spec)
        val expectedHost = host.trim().removeSurrounding("[", "]")
        assertEquals(expectedHost, config.realHost)
        val properties = java.util.Properties().apply { putAll(config.jdbcProperties) }
        val url = String.format(config.jdbcUrlFmt, config.realHost, config.realPort)
        val driverProperties =
            com.microsoft.sqlserver.jdbc
                .SQLServerDriver()
                .getPropertyInfo(url, properties)
                .associate { it.name to it.value }
        assertEquals(expectedHost, driverProperties["serverName"])
        assertEquals("1433", driverProperties["portNumber"])
        assertEquals(spec.database, driverProperties["databaseName"])
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["db;applicationName=example", "{db}", "db}", "db\nname", "db\u0000name"],
    )
    fun `rejects database delimiters without the value`(database: String) {
        val error =
            assertThrows<ConfigErrorException> {
                MsSqlServerSourceConfigurationFactory()
                    .make(specification().apply { this.database = database })
            }
        assertEquals(
            "Database must not contain JDBC URL delimiters or control characters.",
            error.message,
        )
        assertNull(error.cause)
    }

    @Test
    fun `keeps valid custom parameters and connector authentication`() {
        val spec =
            specification().apply {
                database = "sales reports_2026%"
                username = "user;name"
                password = "literal;password"
                jdbcUrlParams =
                    "applicationName=Valid%20Name&socketTimeout=12&applicationIntent=ReadOnly"
            }
        val config = MsSqlServerSourceConfigurationFactory().make(spec)
        assertEquals("Valid Name", config.jdbcProperties["applicationName"])
        assertEquals("12", config.jdbcProperties["socketTimeout"])
        assertEquals("ReadOnly", config.jdbcProperties["applicationIntent"])
        assertEquals("SqlPassword", config.jdbcProperties["authentication"])
        assertEquals(spec.database, config.jdbcProperties["databaseName"])
        assertEquals(spec.username, config.jdbcProperties["user"])
        assertEquals(spec.password, config.jdbcProperties["password"])
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "trustServerCertificate",
                "TRUSTSERVERCERTIFICATE",
                "tRuStSeRvErCeRtIfIcAtE",
                "  trustServerCertificate  ",
            ],
    )
    fun `keeps supported TLS parameters including trustServerCertificate`(key: String) {
        val config =
            MsSqlServerSourceConfigurationFactory()
                .make(
                    specification().apply {
                        jdbcUrlParams =
                            "$key=true&encrypt=true&hostNameInCertificate=db.example.com"
                    },
                )
        assertEquals("true", config.jdbcProperties["trustServerCertificate"])
        assertEquals("true", config.jdbcProperties["encrypt"])
        assertEquals("db.example.com", config.jdbcProperties["hostNameInCertificate"])
    }

    @Test
    fun `rejects a custom trust store password and path without their values`() {
        val error =
            assertThrows<ConfigErrorException> {
                MsSqlServerSourceConfigurationFactory()
                    .make(
                        specification().apply {
                            jdbcUrlParams =
                                "trustStorePassword=private-value&trustStore=%2Ftmp%2Fcustom.jks"
                        },
                    )
            }
        assertEquals("JDBC parameter 'trustStorePassword' is not supported.", error.message)
        assertNull(error.cause)
    }

    @Test
    fun `keeps trust store properties generated from connector certificate options`() {
        mockkObject(SSLCertificateUtils)
        try {
            every { SSLCertificateUtils.keyStoreFromCertificate("test-certificate", any()) } returns
                URI.create("file:/generated/truststore.jks")
            val config =
                MsSqlServerSourceConfigurationFactory()
                    .make(
                        specification().apply {
                            encryptionJson =
                                SslVerifyCertificate().apply {
                                    certificate = "test-certificate"
                                    hostNameInCertificate = "db.example.com"
                                }
                        },
                    )
            assertEquals("/generated/truststore.jks", config.jdbcProperties["trustStore"])
            assertTrue(config.jdbcProperties["trustStorePassword"].orEmpty().isNotEmpty())
            assertEquals("db.example.com", config.jdbcProperties["hostNameInCertificate"])
            assertEquals("true", config.jdbcProperties["encrypt"])
            assertEquals("false", config.jdbcProperties["trustServerCertificate"])
        } finally {
            unmockkObject(SSLCertificateUtils)
        }
    }

    private fun specification() =
        MsSqlServerSourceConfigurationSpecification().apply {
            host = "db.example.com"
            port = 1433
            database = "master"
            username = "test-user"
            password = "test-password"
            encryptionJson =
                MsSqlServerEncryptionRequiredTrustServerCertificateConfigurationSpecification
            replicationMethodJson = UserDefinedCursor()
        }

    companion object {
        @JvmStatic
        fun unsupportedKeys(): List<Arguments> =
            listOf(
                    "authentication",
                    "trustStore",
                    "trustStorePassword",
                    "serverCertificate",
                    "clientCertificate",
                    "clientKey",
                    "keyStoreLocation",
                    "socketFactoryClass",
                    "trustManagerClass",
                    "accessTokenCallbackClass",
                    "accessTokenCallback",
                    "accessToken",
                    "gsscredential",
                    "failoverPartner",
                    "enclaveAttestationUrl",
                    "enclaveAttestationProtocol",
                    "fips",
                    "quotedIdentifier",
                    "concatNullYieldsNull",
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
                        .map { Arguments.of(it, key) }
                }

        @JvmStatic
        fun invalidHosts(): List<String> =
            listOf(
                "",
                " ",
                "db name",
                "db\\",
                "db\\in stance",
                "db\\instance;applicationName=example",
                "db\\one\\two",
                "db\\" + "a".repeat(17),
                "\\instance",
                "db1,db2",
                "db;applicationName=example",
                "db?name=value",
                "db#name",
                "-db",
                "db-",
                "db..example",
                "[127.0.0.1]",
                "2001:db8:::1",
                "2001:db8::g",
                "fe80::1%lo0",
                "256.1.1.1",
                "127.1",
                "2130706433",
                "01.2.3.4",
                "db\nname",
                "db\tname",
                "db\u0001name",
                "db{name}",
                "db=name",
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
                "db_name",
                "SQL_PROD_01.corp.example.com",
                "_sql",
                "café.example",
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

        /** The property catalog of mssql-jdbc 13.4.0.jre11. */
        val reviewedDriverCatalog: Set<String> =
            setOf(
                "applicationIntent",
                "applicationName",
                "columnEncryptionSetting",
                "enclaveAttestationUrl",
                "enclaveAttestationProtocol",
                "databaseName",
                "disableStatementPooling",
                "encrypt",
                "serverCertificate",
                "prepareMethod",
                "failoverPartner",
                "hostNameInCertificate",
                "instanceName",
                "integratedSecurity",
                "useDefaultGSSCredential",
                "keyStoreAuthentication",
                "keyStoreSecret",
                "keyStoreLocation",
                "lastUpdateCount",
                "lockTimeout",
                "loginTimeout",
                "multiSubnetFailover",
                "packetSize",
                "password",
                "portNumber",
                "queryTimeout",
                "responseBuffering",
                "selectMethod",
                "sendStringParametersAsUnicode",
                "serverNameAsACE",
                "domain",
                "serverName",
                "iPAddressPreference",
                "serverSpn",
                "realm",
                "socketFactoryClass",
                "socketFactoryConstructorArg",
                "TransparentNetworkIPResolution",
                "trustServerCertificate",
                "trustStoreType",
                "trustStore",
                "trustStorePassword",
                "trustManagerClass",
                "trustManagerConstructorArg",
                "accessTokenCallback",
                "accessTokenCallbackClass",
                "retryExec",
                "retryConn",
                "replication",
                "sendTimeAsDatetime",
                "datetimeParameterType",
                "user",
                "workstationID",
                "xopenStates",
                "authenticationScheme",
                "authentication",
                "socketTimeout",
                "fips",
                "enablePrepareOnFirstPreparedStatementCall",
                "serverPreparedStatementDiscardThreshold",
                "statementPoolingCacheSize",
                "jaasConfigurationName",
                "useDefaultJaasConfig",
                "calcBigDecimalPrecision",
                "sslProtocol",
                "cancelQueryTimeout",
                "useBulkCopyForBatchInsert",
                "bulkCopyForBatchInsertBatchSize",
                "bulkCopyForBatchInsertCheckConstraints",
                "bulkCopyForBatchInsertFireTriggers",
                "bulkCopyForBatchInsertKeepIdentity",
                "bulkCopyForBatchInsertKeepNulls",
                "bulkCopyForBatchInsertTableLock",
                "bulkCopyForBatchInsertAllowEncryptedValueModifications",
                "cacheBulkCopyMetadata",
                "vectorTypeSupport",
                "msiClientId",
                "keyVaultProviderClientId",
                "keyVaultProviderClientKey",
                "useFmtOnly",
                "keyStorePrincipalId",
                "clientCertificate",
                "clientKey",
                "clientKeyPassword",
                "delayLoadingLobs",
                "sendTemporalDataTypesAsStringForBulkCopy",
                "AADSecurePrincipalId",
                "AADSecurePrincipalSecret",
                "maxResultBuffer",
                "connectRetryCount",
                "connectRetryInterval",
                "quotedIdentifier",
                "concatNullYieldsNull",
            )
    }
}
