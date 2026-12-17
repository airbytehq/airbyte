/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.postgres.spec

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import io.airbyte.cdk.load.util.Jsons
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class PostgresConfigurationFactoryTest {

    @Test
    fun noJdbcUrlParamsGivesNoProperties() {
        assertEquals(emptyMap<String, String>(), jdbcProperties(null, CLOUD))
    }

    @Test
    fun allowedJdbcUrlParamsAreAcceptedAndDecodedOnCloud() {
        assertEquals(
            mapOf("reWriteBatchedInserts" to "true", "ApplicationName" to "a b"),
            jdbcProperties("reWriteBatchedInserts=true&ApplicationName=a%20b", CLOUD),
        )
    }

    @Test
    fun jdbcUrlParamNotInAllowListIsIgnoredOnCloud() {
        assertEquals(
            mapOf("socketTimeout" to "30"),
            jdbcProperties("socketTimeout=30&sslmode=disable&options=-c%20x%3Dy", CLOUD),
        )
    }

    @Test
    fun everyJdbcUrlParamIsAcceptedOffCloud() {
        assertEquals(
            mapOf("sslmode" to "disable", "socketTimeout" to "30"),
            jdbcProperties("sslmode=disable&socketTimeout=30", emptySet()),
        )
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
        val params = jdbcUrlParams?.let { """, "jdbc_url_params": "$it"""" } ?: ""
        val json =
            """{"host": "db.example.com", "port": 5432, "database": "d", "schema": "public", """ +
                """"username": "u", "password": "p"$params}"""
        val spec = Jsons.readValue(json, PostgresSpecificationOss::class.java)
        return PostgresConfigurationFactory(featureFlags)
            .makeWithoutExceptionHandling(spec)
            .jdbcProperties
    }

    companion object {
        private val CLOUD = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
    }
}
