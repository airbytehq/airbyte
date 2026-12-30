/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.snowflake.spec

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.integrations.destination.snowflake.cdk.SnowflakeMigratingConfigurationSpecificationSupplier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class SnowflakeConfigurationFactoryTest {

    @Test
    fun noJdbcUrlParamsGivesNoProperties() {
        assertEquals(emptyMap<String, String>(), jdbcProperties(null, CLOUD))
    }

    @Test
    fun jdbcUrlParamNotInAllowListIsIgnoredOnCloud() {
        assertEquals(
            mapOf("QUERY_TAG" to "a b"),
            jdbcProperties("QUERY_TAG=a%20b&validateDefaultParameters=false", CLOUD),
        )
    }

    @Test
    fun connectorSettingsAreNotInTheAllowList() {
        assertEquals(
            emptyMap<String, String>(),
            jdbcProperties("application=other&networkTimeout=1", CLOUD),
        )
    }

    @Test
    fun allowedJdbcUrlParamsAreAcceptedOnCloudInAnyCase() {
        assertEquals(
            mapOf("query_tag" to "t", "LOGINTIMEOUT" to "5"),
            jdbcProperties("query_tag=t&LOGINTIMEOUT=5", CLOUD),
        )
    }

    @Test
    fun everyJdbcUrlParamIsAcceptedOffCloud() {
        assertEquals(
            mapOf("validateDefaultParameters" to "false", "QUERY_TAG" to "t"),
            jdbcProperties("validateDefaultParameters=false&QUERY_TAG=t", emptySet()),
        )
    }

    @Test
    fun malformedJdbcUrlParamsAreRefused() {
        assertThrows<ConfigErrorException> { jdbcProperties("QUERY_TAG=t&loginTimeout", CLOUD) }
    }

    private fun jdbcProperties(
        jdbcUrlParams: String?,
        featureFlags: Set<FeatureFlag>,
    ): Map<String, String> {
        val params = jdbcUrlParams?.let { """, "jdbc_url_params": "$it"""" } ?: ""
        val json =
            """{"host": "testhost.snowflakecomputing.com", "role": "R", "warehouse": "W", """ +
                """"database": "D", "schema": "S", "username": "U", "credentials": """ +
                """{"auth_type": "Username and Password", "password": "p"}$params}"""
        val spec =
            SnowflakeMigratingConfigurationSpecificationSupplier(jsonPropertyValue = json).get()
        return SnowflakeConfigurationFactory(featureFlags)
            .makeWithoutExceptionHandling(spec)
            .jdbcProperties
    }

    companion object {
        private val CLOUD = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
    }
}
