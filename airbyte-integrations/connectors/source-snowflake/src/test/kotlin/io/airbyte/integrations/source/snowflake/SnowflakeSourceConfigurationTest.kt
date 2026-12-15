/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.snowflake

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SnowflakeSourceConfigurationTest {

    private val factory = SnowflakeSourceConfigurationFactory()

    @Test
    fun testSchemaFilteringWithSpecifiedSchema() {
        // Test that when schema is specified, it's used as the namespace
        val spec =
            SnowflakeSourceConfigurationSpecification().apply {
                host = "test.snowflakecomputing.com"
                role = "TEST_ROLE"
                warehouse = "TEST_WAREHOUSE"
                database = "TEST_DATABASE"
                schema = "PUBLIC" // Specify a schema
                credentials =
                    UsernamePasswordCredentialsSpecification(
                        username = "testuser",
                        password = "testpass",
                    )
            }

        val config = factory.makeWithoutExceptionHandling(spec)

        // Verify that namespaces contains the database name (not schema name)
        assertEquals(setOf("TEST_DATABASE"), config.namespaces)

        // Verify that schema is stored separately in the configuration
        assertEquals("PUBLIC", config.schema)

        // Verify that schema is also set in JDBC properties
        assertEquals("PUBLIC", config.jdbcProperties["schema"])

        // Verify database is set correctly in JDBC properties
        assertEquals("TEST_DATABASE", config.jdbcProperties["db"])
    }

    @Test
    fun testSchemaFilteringWithoutSpecifiedSchema() {
        // Test that when schema is not specified, namespaces is empty (allows all schemas)
        val spec =
            SnowflakeSourceConfigurationSpecification().apply {
                host = "test.snowflakecomputing.com"
                role = "TEST_ROLE"
                warehouse = "TEST_WAREHOUSE"
                database = "TEST_DATABASE"
                schema = null // No schema specified
                credentials =
                    UsernamePasswordCredentialsSpecification(
                        username = "testuser",
                        password = "testpass",
                    )
            }

        val config = factory.makeWithoutExceptionHandling(spec)

        // Verify that namespaces contains the database name
        assertEquals(setOf("TEST_DATABASE"), config.namespaces)

        // Verify that schema field is null
        assertEquals(null, config.schema)

        // Verify that schema is not in JDBC properties
        assertTrue(!config.jdbcProperties.containsKey("schema"))

        // Verify database is still set correctly
        assertEquals("TEST_DATABASE", config.jdbcProperties["db"])
    }

    @Test
    fun testMultipleSchemasConfiguration() {
        // Test with a specific schema to ensure filtering works
        val spec1 =
            SnowflakeSourceConfigurationSpecification().apply {
                host = "test.snowflakecomputing.com"
                role = "TEST_ROLE"
                warehouse = "TEST_WAREHOUSE"
                database = "TEST_DATABASE"
                schema = "TPCH_SF1"
                credentials =
                    UsernamePasswordCredentialsSpecification(
                        username = "testuser",
                        password = "testpass",
                    )
            }

        val config1 = factory.makeWithoutExceptionHandling(spec1)
        assertEquals(setOf("TEST_DATABASE"), config1.namespaces)
        assertEquals("TPCH_SF1", config1.schema)

        // Test with another schema
        val spec2 =
            SnowflakeSourceConfigurationSpecification().apply {
                host = "test.snowflakecomputing.com"
                role = "TEST_ROLE"
                warehouse = "TEST_WAREHOUSE"
                database = "TEST_DATABASE"
                schema = "INFORMATION_SCHEMA"
                credentials =
                    UsernamePasswordCredentialsSpecification(
                        username = "testuser",
                        password = "testpass",
                    )
            }

        val config2 = factory.makeWithoutExceptionHandling(spec2)
        assertEquals(setOf("TEST_DATABASE"), config2.namespaces)
        assertEquals("INFORMATION_SCHEMA", config2.schema)
    }

    @Test
    fun testJdbcUrlParamsWithSchema() {
        // Test that JDBC URL params work alongside schema specification
        val spec =
            SnowflakeSourceConfigurationSpecification().apply {
                host = "test.snowflakecomputing.com"
                role = "TEST_ROLE"
                warehouse = "TEST_WAREHOUSE"
                database = "TEST_DATABASE"
                schema = "PUBLIC"
                jdbcUrlParams = "application=airbyte&networkTimeout=60000"
                credentials =
                    UsernamePasswordCredentialsSpecification(
                        username = "testuser",
                        password = "testpass",
                    )
            }

        val config = factory.makeWithoutExceptionHandling(spec)

        // Verify database is in namespaces, schema is separate
        assertEquals(setOf("TEST_DATABASE"), config.namespaces)
        assertEquals("PUBLIC", config.schema)

        // Verify JDBC params are parsed
        assertEquals("airbyte", config.jdbcProperties["application"])
        assertEquals("60000", config.jdbcProperties["networkTimeout"])

        // Verify schema is still in JDBC properties
        assertEquals("PUBLIC", config.jdbcProperties["schema"])
    }

    @Test
    fun testKeyPairAuthenticationWithSchema() {
        // Test that schema filtering works with key pair authentication
        val spec =
            SnowflakeSourceConfigurationSpecification().apply {
                host = "test.snowflakecomputing.com"
                role = "TEST_ROLE"
                warehouse = "TEST_WAREHOUSE"
                database = "TEST_DATABASE"
                schema = "CUSTOM_SCHEMA"
                credentials =
                    KeyPairCredentialsSpecification(
                        username = "testuser",
                        privateKey = "-----BEGIN PRIVATE KEY-----\ntest\n-----END PRIVATE KEY-----",
                        privateKeyPassword = "password",
                    )
            }

        val config = factory.makeWithoutExceptionHandling(spec)

        // Verify that namespaces contains the database, schema is separate
        assertEquals(setOf("TEST_DATABASE"), config.namespaces)
        assertEquals("CUSTOM_SCHEMA", config.schema)

        // Verify key pair settings
        assertEquals("testuser", config.jdbcProperties["user"])
        val keyFile = java.io.File(config.jdbcProperties["private_key_file"]!!)
        assertTrue(keyFile.isAbsolute, "private key must be written to an absolute temp path")
        assertTrue(keyFile.name.endsWith(".p8"))
        assertEquals(
            "-----BEGIN PRIVATE KEY-----\ntest\n-----END PRIVATE KEY-----",
            keyFile.readText(),
        )
        assertTrue(
            !java.io.File("rsa_key.p8").exists(),
            "the key must not be written into the working directory",
        )
        assertEquals("password", config.jdbcProperties["private_key_file_pwd"])
    }

    @Test
    fun testProgrammaticAccessTokenAuthenticationWithSchema() {
        val spec =
            SnowflakeSourceConfigurationSpecification().apply {
                host = "test.snowflakecomputing.com"
                role = "TEST_ROLE"
                warehouse = "TEST_WAREHOUSE"
                database = "TEST_DATABASE"
                schema = "CUSTOM_SCHEMA"
                credentials =
                    ProgrammaticAccessTokenCredentialsSpecification(
                        programmaticAccessToken = "test-token",
                    )
            }

        val config = factory.makeWithoutExceptionHandling(spec)

        assertEquals(setOf("TEST_DATABASE"), config.namespaces)
        assertEquals("CUSTOM_SCHEMA", config.schema)
        // PAT auth does not set a username; the token identifies the user to Snowflake.
        assertTrue(!config.jdbcProperties.containsKey("user"))
        assertEquals("test-token", config.jdbcProperties["token"])
        assertEquals("programmatic_access_token", config.jdbcProperties["authenticator"])
    }

    @Test
    fun testInvalidConfiguration() {
        // Test that invalid configurations throw appropriate errors
        val spec =
            SnowflakeSourceConfigurationSpecification().apply {
                host = "test.snowflakecomputing.com"
                role = "TEST_ROLE"
                warehouse = "TEST_WAREHOUSE"
                database = "TEST_DATABASE"
                checkpointTargetIntervalSeconds = -1 // Invalid value
                credentials =
                    UsernamePasswordCredentialsSpecification(
                        username = "testuser",
                        password = "testpass",
                    )
            }

        assertThrows(ConfigErrorException::class.java) {
            factory.makeWithoutExceptionHandling(spec)
        }
    }

    @Test
    fun testNormalizeHost() {
        val expected: Map<String, String> =
            mapOf(
                // Plain hosts are unchanged.
                "acct.snowflakecomputing.com" to "acct.snowflakecomputing.com",
                "acct.us-east-2.aws.snowflakecomputing.com" to
                    "acct.us-east-2.aws.snowflakecomputing.com",
                "" to "",
                // What the driver tolerates is removed.
                "  acct.snowflakecomputing.com  " to "acct.snowflakecomputing.com",
                "https://acct.snowflakecomputing.com" to "acct.snowflakecomputing.com",
                "http://acct.example.com" to "acct.example.com", // # ignore-https-check
                "https://acct.snowflakecomputing.com/" to "acct.snowflakecomputing.com",
                "acct.snowflakecomputing.com:443" to "acct.snowflakecomputing.com",
                "acct.snowflakecomputing.com/" to "acct.snowflakecomputing.com",
                "HTTPS://Acct.snowflakecomputing.com:443/" to "Acct.snowflakecomputing.com",
                " https://acct.snowflakecomputing.com:443/ " to "acct.snowflakecomputing.com",
                // What it cannot handle is kept for the syntax check.
                "https://app.snowflake.com/org/acct" to "app.snowflake.com/org/acct",
                "acct.snowflakecomputing.com/console" to "acct.snowflakecomputing.com/console",
                "acct.snowflakecomputing.com//" to "acct.snowflakecomputing.com/",
                "user@acct.snowflakecomputing.com" to "user@acct.snowflakecomputing.com",
                "https://user:pw@acct.snowflakecomputing.com" to
                    "user:pw@acct.snowflakecomputing.com",
                "acct.snowflakecomputing.com:8443" to "acct.snowflakecomputing.com:8443",
                "acct.snowflakecomputing.com:443:443" to "acct.snowflakecomputing.com:443",
                "jdbc:snowflake://acct.snowflakecomputing.com" to
                    "jdbc:snowflake://acct.snowflakecomputing.com",
                "ftp://acct.snowflakecomputing.com" to "ftp://acct.snowflakecomputing.com",
            )
        for ((raw: String, normalized: String) in expected) {
            assertEquals(
                normalized,
                SnowflakeSourceConfigurationFactory.normalizeHost(raw),
                "raw '$raw'",
            )
        }
    }

    @Test
    fun testHostIsNormalizedInTheConfigurationButNotInTheSpec() {
        val spec =
            SnowflakeSourceConfigurationSpecification().apply {
                host = "https://acct.snowflakecomputing.com:443/"
                role = "TEST_ROLE"
                warehouse = "TEST_WAREHOUSE"
                database = "TEST_DATABASE"
                credentials =
                    ProgrammaticAccessTokenCredentialsSpecification(
                        programmaticAccessToken = "test-token",
                    )
            }

        val config = factory.makeWithoutExceptionHandling(spec)

        assertEquals("acct.snowflakecomputing.com", config.realHost)
        assertEquals("https://acct.snowflakecomputing.com:443/", spec.host)
    }

    @Test
    fun testDriverHardeningProperties() {
        val spec =
            SnowflakeSourceConfigurationSpecification().apply {
                host = "test.snowflakecomputing.com"
                role = "TEST_ROLE"
                warehouse = "TEST_WAREHOUSE"
                database = "TEST_DATABASE"
                credentials =
                    UsernamePasswordCredentialsSpecification(
                        username = "testuser",
                        password = "testpass",
                    )
            }

        val config = factory.makeWithoutExceptionHandling(spec)

        // A wrong warehouse/database/schema must fail at login instead of passing CHECK.
        assertEquals("true", config.jdbcProperties["validateDefaultParameters"])
        // No instance-metadata probes on every connection.
        assertEquals("true", config.jdbcProperties["disablePlatformDetection"])
        // `_` and `%` in the schema filter are literal characters, not LIKE wildcards.
        assertEquals("false", config.jdbcProperties["ENABLE_WILDCARDS_IN_SHOW_METADATA_COMMANDS"])
        // Not a driver property; the result format is the driver default (Arrow).
        assertTrue(!config.jdbcProperties.containsKey("enableArrow"))
    }

    @Test
    fun testJdbcUrlParamsOverrideDriverDefaults() {
        val spec =
            SnowflakeSourceConfigurationSpecification().apply {
                host = "test.snowflakecomputing.com"
                role = "TEST_ROLE"
                warehouse = "TEST_WAREHOUSE"
                database = "TEST_DATABASE"
                jdbcUrlParams = "disablePlatformDetection=false&validateDefaultParameters=false"
                credentials =
                    UsernamePasswordCredentialsSpecification(
                        username = "testuser",
                        password = "testpass",
                    )
            }

        val config = factory.makeWithoutExceptionHandling(spec)

        assertEquals("false", config.jdbcProperties["disablePlatformDetection"])
        assertEquals("false", config.jdbcProperties["validateDefaultParameters"])
    }

    private fun specWithJdbcUrlParams(params: String?) =
        SnowflakeSourceConfigurationSpecification().apply {
            host = "test.snowflakecomputing.com"
            role = "TEST_ROLE"
            warehouse = "TEST_WAREHOUSE"
            database = "TEST_DATABASE"
            jdbcUrlParams = params
            credentials =
                UsernamePasswordCredentialsSpecification(
                    username = "testuser",
                    password = "testpass",
                )
        }

    private val cloudFactory =
        SnowflakeSourceConfigurationFactory(setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT))

    @Test
    fun testJdbcUrlParamNotInAllowListIsPassedWithAWarningOnCloud() {
        val config =
            cloudFactory.makeWithoutExceptionHandling(
                specWithJdbcUrlParams("validateDefaultParameters=false"),
            )

        assertEquals("false", config.jdbcProperties["validateDefaultParameters"])
    }

    @Test
    fun testAllowedJdbcUrlParamsAreAcceptedOnCloudInAnyCase() {
        val config =
            cloudFactory.makeWithoutExceptionHandling(
                specWithJdbcUrlParams("query_tag=nightly&CLIENT_SESSION_KEEP_ALIVE=true"),
            )

        assertEquals("nightly", config.jdbcProperties["query_tag"])
        assertEquals("true", config.jdbcProperties["CLIENT_SESSION_KEEP_ALIVE"])
    }

    @Test
    fun testNoJdbcUrlParamsIsAcceptedOnCloud() {
        val config = cloudFactory.makeWithoutExceptionHandling(specWithJdbcUrlParams(null))

        assertEquals("true", config.jdbcProperties["validateDefaultParameters"])
    }

    @Test
    fun testMalformedJdbcUrlParamsAreRefused() {
        assertThrows(ConfigErrorException::class.java) {
            factory.makeWithoutExceptionHandling(specWithJdbcUrlParams("application"))
        }
    }
}
