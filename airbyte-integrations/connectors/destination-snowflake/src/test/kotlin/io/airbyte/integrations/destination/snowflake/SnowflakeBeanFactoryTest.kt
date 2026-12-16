/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.snowflake

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.airbyte.integrations.destination.snowflake.schema.toSnowflakeCompatibleName
import io.airbyte.integrations.destination.snowflake.spec.CdcDeletionMode
import io.airbyte.integrations.destination.snowflake.spec.KeyPairAuthConfiguration
import io.airbyte.integrations.destination.snowflake.spec.ProgrammaticAccessTokenAuthConfiguration
import io.airbyte.integrations.destination.snowflake.spec.SnowflakeConfiguration
import io.airbyte.integrations.destination.snowflake.spec.UsernamePasswordAuthConfiguration
import java.io.File
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Security
import java.util.logging.Level
import kotlin.time.DurationUnit
import kotlin.time.toDuration
import net.snowflake.client.api.driver.SnowflakeDriver
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openssl.PKCS8Generator
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8EncryptorBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

internal class SnowflakeBeanFactoryTest {

    @Test
    fun testSnowflakePrivateKeyParserSupportsSnowflakeEncryptedKeyFormat() {
        val previousProperty = System.setProperty("net.snowflake.jdbc.enableBouncyCastle", "TRUE")
        try {
            Security.addProvider(BouncyCastleProvider())
            val privateKeyFile = File.createTempFile("snowflake-private-key", ".p8")
            privateKeyFile.deleteOnExit()
            val privateKeyPassword = "test-private-key-password"
            privateKeyFile.writeText(
                generateEncryptedPkcs8PrivateKey(privateKeyPassword),
                StandardCharsets.UTF_8,
            )

            val snowflakeConfiguration =
                snowflakeConfiguration(
                    authType =
                        KeyPairAuthConfiguration(
                            privateKey = privateKeyFile.readText(StandardCharsets.UTF_8),
                            privateKeyPassword = privateKeyPassword,
                        ),
                )
            val factory = SnowflakeBeanFactory()

            val dataSource =
                factory.snowflakeDataSource(
                    snowflakeConfiguration = snowflakeConfiguration,
                    airbyteEdition = "OSS",
                )

            dataSource.close()
        } finally {
            if (previousProperty == null) {
                System.clearProperty("net.snowflake.jdbc.enableBouncyCastle")
            } else {
                System.setProperty("net.snowflake.jdbc.enableBouncyCastle", previousProperty)
            }
        }
    }

    @ParameterizedTest
    @CsvSource(value = ["OSS", "CLOUD", "ENTERPRISE"])
    fun testCreateSnowflakeDataSourcePrivateKeyAuth(airbyteEdition: String) {
        val privateKey = "test-private-key"
        val privateKeyPassword = "test-private-key-password"
        val authType =
            KeyPairAuthConfiguration(
                privateKey = privateKey,
                privateKeyPassword = privateKeyPassword,
            )
        val database = "test-database"
        val host = "test-account.test-host"
        val jdbcProperties = mapOf("QUERY_TAG" to "test-tag")
        val role = "test-role"
        val schema = "test-schema"
        val username = "test-username"
        val warehouse = "test-warehouse"
        val snowflakeConfiguration =
            SnowflakeConfiguration(
                host = host,
                role = role,
                warehouse = warehouse,
                database = database,
                schema = schema,
                username = username,
                authType = authType,
                cdcDeletionMode = CdcDeletionMode.HARD_DELETE,
                legacyRawTablesOnly = false,
                internalTableSchema = "snowflake",
                trimSpace = true,
                jdbcProperties = jdbcProperties,
                retentionPeriodDays = 1,
            )
        val factory = SnowflakeBeanFactory()
        val dataSource =
            factory.snowflakeDataSource(
                snowflakeConfiguration = snowflakeConfiguration,
                airbyteEdition = airbyteEdition,
            )
        try {
            assertEquals(HikariDataSource::class, dataSource::class)
            assertEquals(
                DATA_SOURCE_CONNECTION_TIMEOUT_MS,
                (dataSource as HikariConfig).connectionTimeout,
            )
            assertEquals(10, (dataSource as HikariConfig).maximumPoolSize)
            assertEquals(0, (dataSource as HikariConfig).minimumIdle)
            assertEquals(DATA_SOURCE_IDLE_TIMEOUT_MS, (dataSource as HikariConfig).idleTimeout)
            assertEquals(-1, (dataSource as HikariConfig).initializationFailTimeout)
            assertEquals(
                DATA_SOURCE_CONNECTION_TIMEOUT_MS + 10000L,
                (dataSource as HikariConfig).leakDetectionThreshold,
            )
            assertEquals(
                DATA_SOURCE_IDLE_TIMEOUT_MS + 10000L,
                (dataSource as HikariConfig).maxLifetime,
            )
            assertEquals(
                SnowflakeDriver::class.qualifiedName,
                (dataSource as HikariConfig).driverClassName,
            )
            assertEquals(
                "jdbc:snowflake://${snowflakeConfiguration.host}/",
                (dataSource as HikariConfig).jdbcUrl,
            )
            val privateKeyFilePath =
                (dataSource as HikariConfig)
                    .dataSourceProperties[DATA_SOURCE_PROPERTY_PRIVATE_KEY_FILE]
                    as String
            assert(privateKeyFilePath.endsWith(".p8")) {
                "Expected private key file path to end with .p8, but was: $privateKeyFilePath"
            }
            assert(File(privateKeyFilePath).exists()) {
                "Expected private key file to exist at: $privateKeyFilePath"
            }
            assertEquals(
                privateKeyPassword,
                (dataSource as HikariConfig)
                    .dataSourceProperties[DATA_SOURCE_PROPERTY_PRIVATE_KEY_PASSWORD],
            )
            assertEquals(
                Level.SEVERE.name,
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_TRACING],
            )
            assertEquals(
                warehouse,
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_WAREHOUSE],
            )
            assertEquals(
                database,
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_DATABASE],
            )
            assertEquals(
                role,
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_ROLE],
            )
            assertEquals(
                schema.toSnowflakeCompatibleName(),
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_SCHEMA],
            )
            assertEquals(
                NETWORK_TIMEOUT_MINUTES.toDuration(DurationUnit.MINUTES).inWholeSeconds.toInt(),
                (dataSource as HikariConfig)
                    .dataSourceProperties[DATA_SOURCE_PROPERTY_NETWORK_TIMEOUT],
            )
            assertEquals(
                0,
                (dataSource as HikariConfig)
                    .dataSourceProperties[DATA_SOURCE_PROPERTY_MULTI_STATEMENT_COUNT],
            )
            assertEquals(
                "airbyte_${airbyteEdition.lowercase()}",
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_APPLICATION],
            )
            assertEquals(
                JSON_FORMAT,
                (dataSource as HikariConfig)
                    .dataSourceProperties[DATA_SOURCE_PROPERTY_JDBC_QUERY_RESULT_FORMAT],
            )
            assertEquals(
                "true",
                (dataSource as HikariConfig)
                    .dataSourceProperties[DATA_SOURCE_PROPERTY_ABORT_DETACHED_QUERY],
            )
            assertEquals(username, (dataSource as HikariConfig).username)
        } finally {
            dataSource.close()
        }
    }

    @Test
    fun testJdbcPropertiesAreDataSourceProperties() {
        val dataSource =
            SnowflakeBeanFactory()
                .snowflakeDataSource(
                    snowflakeConfiguration =
                        snowflakeConfiguration(
                            authType = KeyPairAuthConfiguration("test-private-key", null),
                            jdbcProperties = mapOf("QUERY_TAG" to "a b", "loginTimeout" to "5"),
                        ),
                    airbyteEdition = "OSS",
                )
        try {
            assertEquals("a b", dataSource.dataSourceProperties["QUERY_TAG"])
            assertEquals("5", dataSource.dataSourceProperties["loginTimeout"])
        } finally {
            dataSource.close()
        }
    }

    @Test
    fun testConnectorPropertiesTakePrecedenceOverJdbcPropertiesInAnyCase() {
        val dataSource =
            SnowflakeBeanFactory()
                .snowflakeDataSource(
                    snowflakeConfiguration =
                        snowflakeConfiguration(
                            authType = KeyPairAuthConfiguration("test-private-key", null),
                            jdbcProperties =
                                mapOf(
                                    "APPLICATION" to "other",
                                    "networktimeout" to "1",
                                    "Warehouse" to "other",
                                    "USER" to "other",
                                ),
                        ),
                    airbyteEdition = "OSS",
                )
        try {
            val properties = dataSource.dataSourceProperties
            assertEquals("airbyte_oss", properties[DATA_SOURCE_PROPERTY_APPLICATION])
            assertEquals("test-warehouse", properties[DATA_SOURCE_PROPERTY_WAREHOUSE])
            assertEquals(
                setOf(DATA_SOURCE_PROPERTY_APPLICATION, DATA_SOURCE_PROPERTY_NETWORK_TIMEOUT),
                properties.keys
                    .map { it.toString() }
                    .filter { it.equals("application", true) || it.equals("networkTimeout", true) }
                    .toSet(),
            )
            assertNull(properties["Warehouse"])
            assertNull(properties["USER"])
        } finally {
            dataSource.close()
        }
    }

    private fun snowflakeConfiguration(
        authType: KeyPairAuthConfiguration,
        jdbcProperties: Map<String, String> = mapOf("QUERY_TAG" to "test-tag"),
    ): SnowflakeConfiguration =
        SnowflakeConfiguration(
            host = "test-account.test-host",
            role = "test-role",
            warehouse = "test-warehouse",
            database = "test-database",
            schema = "test-schema",
            username = "test-username",
            authType = authType,
            cdcDeletionMode = CdcDeletionMode.HARD_DELETE,
            legacyRawTablesOnly = false,
            internalTableSchema = "snowflake",
            trimSpace = true,
            jdbcProperties = jdbcProperties,
            retentionPeriodDays = 1,
        )

    private fun generateEncryptedPkcs8PrivateKey(password: String): String {
        val keyPair: KeyPair =
            KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val privateKeyInfo = PrivateKeyInfo.getInstance(keyPair.private.encoded)
        val encryptor =
            JceOpenSSLPKCS8EncryptorBuilder(PKCS8Generator.DES3_CBC)
                .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                .setPRF(PKCS8Generator.PRF_HMACSHA256)
                .setPassword(password.toCharArray())
                .build()
        return StringWriter().use { stringWriter ->
            JcaPEMWriter(stringWriter).use { pemWriter ->
                pemWriter.writeObject(PKCS8Generator(privateKeyInfo, encryptor))
            }
            stringWriter.toString()
        }
    }

    @ParameterizedTest
    @CsvSource(value = ["COMMUNITY", "CLOUD", "ENTERPRISE"])
    fun testCreateSnowflakeDataSourceUsernamePasswordAuth(airbyteEdition: String) {
        val password = "test-password"
        val authType =
            UsernamePasswordAuthConfiguration(
                password = password,
            )
        val database = "test-database"
        val host = "test-account.test-host"
        val jdbcProperties = mapOf("QUERY_TAG" to "test-tag")
        val role = "test-role"
        val schema = "test-schema"
        val username = "test-username"
        val warehouse = "test-warehouse"
        val snowflakeConfiguration =
            SnowflakeConfiguration(
                host = host,
                role = role,
                warehouse = warehouse,
                database = database,
                schema = schema,
                username = username,
                authType = authType,
                cdcDeletionMode = CdcDeletionMode.HARD_DELETE,
                legacyRawTablesOnly = false,
                internalTableSchema = "snowflake",
                trimSpace = true,
                jdbcProperties = jdbcProperties,
                retentionPeriodDays = 1,
            )
        val factory = SnowflakeBeanFactory()
        val dataSource =
            factory.snowflakeDataSource(
                snowflakeConfiguration = snowflakeConfiguration,
                airbyteEdition = airbyteEdition,
            )
        try {
            assertEquals(HikariDataSource::class, dataSource::class)
            assertEquals(
                DATA_SOURCE_CONNECTION_TIMEOUT_MS,
                (dataSource as HikariConfig).connectionTimeout,
            )
            assertEquals(10, (dataSource as HikariConfig).maximumPoolSize)
            assertEquals(0, (dataSource as HikariConfig).minimumIdle)
            assertEquals(DATA_SOURCE_IDLE_TIMEOUT_MS, (dataSource as HikariConfig).idleTimeout)
            assertEquals(-1, (dataSource as HikariConfig).initializationFailTimeout)
            assertEquals(
                DATA_SOURCE_CONNECTION_TIMEOUT_MS + 10000L,
                (dataSource as HikariConfig).leakDetectionThreshold,
            )
            assertEquals(
                DATA_SOURCE_IDLE_TIMEOUT_MS + 10000L,
                (dataSource as HikariConfig).maxLifetime,
            )
            assertEquals(
                SnowflakeDriver::class.qualifiedName,
                (dataSource as HikariConfig).driverClassName,
            )
            assertEquals(
                "jdbc:snowflake://${snowflakeConfiguration.host}/",
                (dataSource as HikariConfig).jdbcUrl,
            )
            assertEquals(
                Level.SEVERE.name,
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_TRACING],
            )
            assertEquals(
                warehouse,
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_WAREHOUSE],
            )
            assertEquals(
                database,
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_DATABASE],
            )
            assertEquals(
                role,
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_ROLE],
            )
            assertEquals(
                schema.toSnowflakeCompatibleName(),
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_SCHEMA],
            )
            assertEquals(
                NETWORK_TIMEOUT_MINUTES.toDuration(DurationUnit.MINUTES).inWholeSeconds.toInt(),
                (dataSource as HikariConfig)
                    .dataSourceProperties[DATA_SOURCE_PROPERTY_NETWORK_TIMEOUT],
            )
            assertEquals(
                0,
                (dataSource as HikariConfig)
                    .dataSourceProperties[DATA_SOURCE_PROPERTY_MULTI_STATEMENT_COUNT],
            )
            assertEquals(
                "airbyte_${airbyteEdition.lowercase()}",
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_APPLICATION],
            )
            assertEquals(
                JSON_FORMAT,
                (dataSource as HikariConfig)
                    .dataSourceProperties[DATA_SOURCE_PROPERTY_JDBC_QUERY_RESULT_FORMAT],
            )
            assertEquals(
                "true",
                (dataSource as HikariConfig)
                    .dataSourceProperties[DATA_SOURCE_PROPERTY_ABORT_DETACHED_QUERY],
            )
            assertEquals(username, (dataSource as HikariConfig).username)
            assertEquals(password, (dataSource as HikariConfig).password)
        } finally {
            dataSource.close()
        }
    }

    @ParameterizedTest
    @CsvSource(value = ["COMMUNITY", "CLOUD", "ENTERPRISE"])
    fun testCreateSnowflakeDataSourceProgrammaticAccessTokenAuth(airbyteEdition: String) {
        val programmaticAccessToken = "test-programmatic-access-token"
        val username = "test-username"
        val snowflakeConfiguration =
            SnowflakeConfiguration(
                host = "test-account.test-host",
                role = "test-role",
                warehouse = "test-warehouse",
                database = "test-database",
                schema = "test-schema",
                username = username,
                authType =
                    ProgrammaticAccessTokenAuthConfiguration(
                        programmaticAccessToken = programmaticAccessToken,
                    ),
                cdcDeletionMode = CdcDeletionMode.HARD_DELETE,
                legacyRawTablesOnly = false,
                internalTableSchema = "snowflake",
                trimSpace = true,
                jdbcProperties = mapOf("QUERY_TAG" to "test-tag"),
                retentionPeriodDays = 1,
            )
        val factory = SnowflakeBeanFactory()
        val dataSource =
            factory.snowflakeDataSource(
                snowflakeConfiguration = snowflakeConfiguration,
                airbyteEdition = airbyteEdition,
            )
        try {
            assertEquals(HikariDataSource::class, dataSource::class)
            assertEquals(
                "jdbc:snowflake://${snowflakeConfiguration.host}/",
                (dataSource as HikariConfig).jdbcUrl,
            )
            // The token is passed to the driver in place of a password.
            assertEquals(username, (dataSource as HikariConfig).username)
            assertEquals(programmaticAccessToken, (dataSource as HikariConfig).password)
            assertNull(
                (dataSource as HikariConfig)
                    .dataSourceProperties[DATA_SOURCE_PROPERTY_PRIVATE_KEY_FILE],
            )
            assertNull(
                (dataSource as HikariConfig)
                    .dataSourceProperties[DATA_SOURCE_PROPERTY_PRIVATE_KEY_PASSWORD],
            )
            assertEquals(
                "airbyte_${airbyteEdition.lowercase()}",
                (dataSource as HikariConfig).dataSourceProperties[DATA_SOURCE_PROPERTY_APPLICATION],
            )
        } finally {
            dataSource.close()
        }
    }
}
