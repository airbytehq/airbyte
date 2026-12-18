/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.postgres.config

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class PostgresSourceConfigurationJdbcUrlParamsTest {

    @Test
    fun allowedJdbcUrlParamsAreAcceptedOnCloud() {
        val properties = jdbcProperties("socketTimeout=30&ApplicationName=a%20b", CLOUD)
        assertEquals("30", properties["socketTimeout"])
        assertEquals("a b", properties["ApplicationName"])
    }

    @Test
    fun jdbcUrlParamNotInAllowListIsIgnoredOnCloud() {
        val properties = jdbcProperties("socketTimeout=30&options=-c%20search_path%3Dx", CLOUD)
        assertEquals("30", properties["socketTimeout"])
        assertFalse(properties.containsKey("options"))
    }

    @Test
    fun sslModeFromJdbcUrlParamsIsIgnoredOnCloud() {
        assertEquals("require", jdbcProperties("sslmode=disable", CLOUD)["sslmode"])
    }

    @Test
    fun jdbcUrlParamsReplaceConnectorPropertiesOffCloud() {
        val properties = jdbcProperties("sslmode=disable&prepareThreshold=5", emptySet())
        assertEquals("disable", properties["sslmode"])
        assertEquals("5", properties["prepareThreshold"])
    }

    @Test
    fun connectorDefaultsApplyWithoutJdbcUrlParams() {
        val properties = jdbcProperties(null, CLOUD)
        assertEquals("0", properties["prepareThreshold"])
        assertEquals("true", properties["tcpKeepAlive"])
    }

    @Test
    fun malformedJdbcUrlParamsAreRefused() {
        assertThrows<ConfigErrorException> {
            jdbcProperties("socketTimeout=30&loginTimeout", CLOUD)
        }
    }

    private fun jdbcProperties(
        jdbcUrlParams: String?,
        featureFlags: Set<FeatureFlag>,
    ): Map<String, String> {
        val spec =
            PostgresSourceConfigurationSpecification().apply {
                host = "db.example.com"
                port = 5432
                username = "airbyte"
                password = "secret"
                database = "test"
                schemas = listOf("public")
                this.jdbcUrlParams = jdbcUrlParams
                encryptionJson = EncryptionRequire
                setIncrementalConfigurationSpecificationValue(
                    StandardReplicationMethodConfigurationSpecification,
                )
            }
        return PostgresSourceConfigurationFactory(featureFlags = featureFlags)
            .makeWithoutExceptionHandling(spec)
            .jdbcProperties
    }

    companion object {
        private val CLOUD = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
    }
}
