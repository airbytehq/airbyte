/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mysql

import com.mysql.cj.util.StringUtils
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class MySqlSourceConfigurationJdbcUrlParamsTest {

    @Test
    fun allowedJdbcUrlParamsAreAcceptedOnCloud() {
        val properties =
            jdbcProperties(
                "socketTimeout=30&serverTimezone=America%2FNew_York&zeroDateTimeBehavior=CONVERT_TO_NULL",
                CLOUD,
            )
        assertEquals("30", properties["socketTimeout"])
        assertEquals("America/New_York", properties["serverTimezone"])
        assertEquals("CONVERT_TO_NULL", properties["zeroDateTimeBehavior"])
    }

    @Test
    fun jdbcUrlParamNotInAllowListIsIgnoredOnCloud() {
        val properties =
            jdbcProperties("socketTimeout=30&tinyInt1isBit=false&characterEncoding=latin1", CLOUD)
        assertEquals("30", properties["socketTimeout"])
        assertFalse(properties.containsKey("tinyInt1isBit"))
        assertFalse(properties.containsKey("characterEncoding"))
    }

    @Test
    fun connectorPropertiesAreKeptOnCloud() {
        val properties =
            jdbcProperties(
                "sslMode=DISABLED&sessionVariables=sql_select_limit%3D1&useCursorFetch=false",
                CLOUD,
            )
        assertEquals("required", properties["sslMode"])
        assertEquals("autocommit=0", properties["sessionVariables"])
        assertEquals("true", properties["useCursorFetch"])
    }

    @Test
    fun jdbcUrlParamsReplaceConnectorPropertiesOffCloud() {
        val properties = jdbcProperties("useCursorFetch=false&tinyInt1isBit=false", emptySet())
        assertEquals("false", properties["useCursorFetch"])
        assertEquals("false", properties["tinyInt1isBit"])
    }

    @Test
    fun connectorSessionVariablesFollowTheUsersOffCloud() {
        val properties =
            jdbcProperties(
                "sessionVariables=max_execution_time%3D1000%2Cautocommit%3D1",
                emptySet(),
            )
        assertEquals(
            "max_execution_time=1000,autocommit=1,autocommit=0",
            properties["sessionVariables"],
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "max_execution_time=1000;wait_timeout=60",
                "sql_mode='ANSI,STRICT_TRANS_TABLES';max_execution_time=1000",
                "sql_mode='ANSI;STRICT_TRANS_TABLES',max_execution_time=1000",
            ],
    )
    fun connectorSessionVariablesAreTheLastAssignment(userVariables: String) {
        val encoded = URLEncoder.encode(userVariables, StandardCharsets.UTF_8)
        val variables =
            jdbcProperties("sessionVariables=$encoded", emptySet())["sessionVariables"]!!
        val assignments = splitLikeTheDriver(variables)
        assertEquals(splitLikeTheDriver(userVariables) + "autocommit=0", assignments)
    }

    @Test
    fun restrictedJdbcUrlParamIsRefusedOnCloud() {
        assertThrows<ConfigErrorException> {
            jdbcProperties("socketTimeout=30&allowLoadLocalInfile=true", CLOUD)
        }
    }

    @Test
    fun malformedJdbcUrlParamsAreRefused() {
        assertThrows<ConfigErrorException> {
            jdbcProperties("socketTimeout=30&connectTimeout", CLOUD)
        }
    }

    @Test
    fun nameRepeatedWithDifferentCapitalizationIsRefused() {
        assertThrows<ConfigErrorException> {
            jdbcProperties(
                "zeroDateTimeBehavior=CONVERT_TO_NULL&zerodatetimebehavior=CONVERT_TO_NULL",
                emptySet(),
            )
        }
    }

    /** Splits `sessionVariables` into assignments the way Connector/J does before its `SET`. */
    private fun splitLikeTheDriver(variables: String): List<String> =
        StringUtils.split(variables, ",", "\"'(", "\"')", "\"'", true).flatMap {
            StringUtils.split(it, ";", "\"'(", "\"')", "\"'", true)
        }

    private fun jdbcProperties(
        jdbcUrlParams: String?,
        featureFlags: Set<FeatureFlag>,
    ): Map<String, String> {
        val spec =
            MySqlSourceConfigurationSpecification().apply {
                host = "db.example.com"
                port = 3306
                username = "airbyte"
                password = "secret"
                database = "test"
                this.jdbcUrlParams = jdbcUrlParams
                setEncryptionValue(EncryptionRequired)
                setIncrementalValue(UserDefinedCursor)
            }
        return MySqlSourceConfigurationFactory(featureFlags = featureFlags)
            .makeWithoutExceptionHandling(spec)
            .jdbcProperties
    }

    companion object {
        private val CLOUD = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
    }
}
