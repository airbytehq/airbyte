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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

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

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "db.example.com/d",
                "db.example.com?ssl=false",
                "db.example.com#x",
                "a&b",
                "a,b",
                "u@db.example.com",
                "db example.com",
            ],
    )
    fun hostWithUrlSyntaxIsRefused(host: String) {
        assertThrows<ConfigErrorException> { configuration(host = host) }
    }

    @Test
    fun hostNameAndIpAddressesAreAccepted() {
        for (host in listOf("db.example.com", "10.0.0.1", "::1", "[::1]")) {
            assertEquals(host, configuration(host = host).host)
        }
    }

    private fun jdbcProperties(
        jdbcUrlParams: String?,
        featureFlags: Set<FeatureFlag>,
    ): Map<String, String> =
        configuration(jdbcUrlParams = jdbcUrlParams, featureFlags = featureFlags).jdbcProperties

    companion object {
        private val CLOUD = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)

        fun configuration(
            host: String = "db.example.com",
            database: String = "d",
            jdbcUrlParams: String? = null,
            featureFlags: Set<FeatureFlag> = emptySet(),
        ): PostgresConfiguration {
            val spec =
                Jsons.readValue(
                    Jsons.writeValueAsString(
                        mapOf(
                            "host" to host,
                            "port" to 5432,
                            "database" to database,
                            "schema" to "public",
                            "username" to "u",
                            "password" to "p",
                            "jdbc_url_params" to jdbcUrlParams,
                        ),
                    ),
                    PostgresSpecificationOss::class.java,
                )
            return PostgresConfigurationFactory(featureFlags).makeWithoutExceptionHandling(spec)
        }
    }
}
