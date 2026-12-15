/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.integrations.destination.jdbc

import com.fasterxml.jackson.databind.JsonNode
import com.google.common.collect.ImmutableMap
import io.airbyte.cdk.db.jdbc.JdbcDatabase
import io.airbyte.cdk.db.jdbc.JdbcUrlParams
import io.airbyte.cdk.db.jdbc.JdbcUtils
import io.airbyte.cdk.integrations.destination.StandardNameTransformer
import io.airbyte.cdk.integrations.destination.jdbc.typing_deduping.JdbcDestinationHandler
import io.airbyte.cdk.integrations.destination.jdbc.typing_deduping.JdbcSqlGenerator
import io.airbyte.commons.exceptions.ConfigErrorException
import io.airbyte.commons.features.EnvVariableFeatureFlags
import io.airbyte.commons.features.FeatureFlags
import io.airbyte.commons.features.FeatureFlagsWrapper
import io.airbyte.commons.json.Jsons
import io.airbyte.integrations.base.destination.typing_deduping.DestinationHandler
import io.airbyte.integrations.base.destination.typing_deduping.SqlGenerator
import io.airbyte.integrations.base.destination.typing_deduping.migrators.Migration
import io.airbyte.integrations.base.destination.typing_deduping.migrators.MinimumDestinationState
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

class AbstractJdbcDestinationTest {
    private fun buildConfigNoJdbcParameters(): JsonNode {
        return Jsons.jsonNode(
            ImmutableMap.of(
                JdbcUtils.HOST_KEY,
                "localhost",
                JdbcUtils.PORT_KEY,
                1337,
                JdbcUtils.USERNAME_KEY,
                "user",
                JdbcUtils.DATABASE_KEY,
                "db",
            ),
        )
    }

    private fun buildConfigWithExtraJdbcParameters(extraParam: String): JsonNode {
        return Jsons.jsonNode(
            ImmutableMap.of(
                JdbcUtils.HOST_KEY,
                "localhost",
                JdbcUtils.PORT_KEY,
                1337,
                JdbcUtils.USERNAME_KEY,
                "user",
                JdbcUtils.DATABASE_KEY,
                "db",
                JdbcUtils.JDBC_URL_PARAMS_KEY,
                extraParam,
            ),
        )
    }

    @Test
    fun testNoExtraParamsNoDefault() {
        val connectionProperties =
            TestJdbcDestination().getConnectionProperties(buildConfigNoJdbcParameters())

        val expectedProperties: Map<String, String> = ImmutableMap.of()
        Assertions.assertEquals(expectedProperties, connectionProperties)
    }

    @Test
    fun testNoExtraParamsWithDefault() {
        val defaultProperties: Map<String, String> = ImmutableMap.of("A_PARAMETER", "A_VALUE")

        val connectionProperties =
            TestJdbcDestination(defaultProperties)
                .getConnectionProperties(buildConfigNoJdbcParameters())

        Assertions.assertEquals(defaultProperties, connectionProperties)
    }

    @Test
    fun testExtraParamNoDefault() {
        val extraParam = "key1=value1&key2=value2&key3=value3"
        val connectionProperties =
            TestJdbcDestination()
                .getConnectionProperties(buildConfigWithExtraJdbcParameters(extraParam))
        val expectedProperties: Map<String, String> =
            ImmutableMap.of("key1", "value1", "key2", "value2", "key3", "value3")
        Assertions.assertEquals(expectedProperties, connectionProperties)
    }

    @Test
    fun testExtraParamWithDefault() {
        val defaultProperties: Map<String, String> = ImmutableMap.of("A_PARAMETER", "A_VALUE")
        val extraParam = "key1=value1&key2=value2&key3=value3"
        val connectionProperties =
            TestJdbcDestination(defaultProperties)
                .getConnectionProperties(buildConfigWithExtraJdbcParameters(extraParam))
        val expectedProperties: Map<String, String> =
            ImmutableMap.of(
                "A_PARAMETER",
                "A_VALUE",
                "key1",
                "value1",
                "key2",
                "value2",
                "key3",
                "value3",
            )
        Assertions.assertEquals(expectedProperties, connectionProperties)
    }

    @Test
    fun testExtraParameterEqualToDefault() {
        val defaultProperties: Map<String, String> = ImmutableMap.of("key1", "value1")
        val extraParam = "key1=value1&key2=value2&key3=value3"
        val connectionProperties =
            TestJdbcDestination(defaultProperties)
                .getConnectionProperties(buildConfigWithExtraJdbcParameters(extraParam))
        val expectedProperties: Map<String, String> =
            ImmutableMap.of("key1", "value1", "key2", "value2", "key3", "value3")
        Assertions.assertEquals(expectedProperties, connectionProperties)
    }

    @Test
    fun testExtraParameterDiffersFromDefault() {
        val defaultProperties: Map<String, String> = ImmutableMap.of("key1", "value0")
        val extraParam = "key1=value1&key2=value2&key3=value3"

        Assertions.assertThrows(IllegalArgumentException::class.java) {
            TestJdbcDestination(defaultProperties)
                .getConnectionProperties(buildConfigWithExtraJdbcParameters(extraParam))
        }
    }

    @Test
    fun testExtraParameterDiffersFromDefaultInNameCase() {
        val defaultProperties: Map<String, String> = ImmutableMap.of("key1", "value0")
        val extraParam = "KEY1=value1"

        val e =
            Assertions.assertThrows(IllegalArgumentException::class.java) {
                TestJdbcDestination(defaultProperties)
                    .getConnectionProperties(buildConfigWithExtraJdbcParameters(extraParam))
            }
        Assertions.assertEquals("Cannot overwrite default JDBC parameter key1", e.message)
    }

    @Test
    fun testInvalidExtraParam() {
        val extraParam = "key1=value1&sdf&"
        Assertions.assertThrows(ConfigErrorException::class.java) {
            TestJdbcDestination()
                .getConnectionProperties(buildConfigWithExtraJdbcParameters(extraParam))
        }
    }

    @Test
    fun onCloudAllowedNamesAreAccepted() {
        val connectionProperties =
            TestJdbcDestination(allowedJdbcUrlParams = setOf("key1", "key2"), cloud = true)
                .getConnectionProperties(buildConfigWithExtraJdbcParameters("KEY1=value1&key2=a=b"))
        Assertions.assertEquals(
            ImmutableMap.of("KEY1", "value1", "key2", "a=b"),
            connectionProperties,
        )
    }

    @Test
    fun onCloudANameOutsideTheAllowedNamesIsRefused() {
        val error =
            Assertions.assertThrows(ConfigErrorException::class.java) {
                TestJdbcDestination(allowedJdbcUrlParams = setOf("key1"), cloud = true)
                    .getConnectionProperties(
                        buildConfigWithExtraJdbcParameters("key1=value1&key2=value2"),
                    )
            }
        Assertions.assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: key1.",
            error.message,
        )
    }

    @Test
    fun onCloudRemoveAndWarnLeavesOutANameOutsideTheAllowedNames() {
        val connectionProperties =
            TestJdbcDestination(
                    allowedJdbcUrlParams = setOf("key1"),
                    jdbcUrlParamsEnforcement = JdbcUrlParams.Enforcement.REMOVE_AND_WARN,
                    cloud = true,
                )
                .getConnectionProperties(
                    buildConfigWithExtraJdbcParameters("key1=value1&key2=value2"),
                )
        Assertions.assertEquals(
            ImmutableMap.of("key1", "value1"),
            connectionProperties,
        )
    }

    @Test
    fun aRefusedNameFailsBeforeToJdbcConfig() {
        val destination = TestJdbcDestination(cloud = true)
        val error =
            Assertions.assertThrows(ConfigErrorException::class.java) {
                destination.getDataSource(buildConfigWithExtraJdbcParameters("key1=value1"))
            }
        Assertions.assertEquals(
            "This connector does not accept JDBC URL parameters.",
            error.message,
        )
        Assertions.assertEquals(0, destination.toJdbcConfigCalls)
    }

    internal class TestJdbcDestination
    @JvmOverloads
    constructor(
        private val defaultProperties: Map<String, String> = HashMap(),
        override val allowedJdbcUrlParams: Set<String> = emptySet(),
        override val jdbcUrlParamsEnforcement: JdbcUrlParams.Enforcement =
            JdbcUrlParams.Enforcement.FAIL,
        cloud: Boolean = false,
    ) : AbstractJdbcDestination<MinimumDestinationState.Impl>("", StandardNameTransformer()) {
        var toJdbcConfigCalls = 0

        override val featureFlags: FeatureFlags =
            FeatureFlagsWrapper.overridingDeploymentMode(
                EnvVariableFeatureFlags(),
                if (cloud) "CLOUD" else "OSS",
            )

        override fun getDefaultConnectionProperties(config: JsonNode): Map<String, String> {
            return defaultProperties
        }

        override fun toJdbcConfig(config: JsonNode): JsonNode {
            toJdbcConfigCalls++
            return config
        }

        override fun getSqlGenerator(config: JsonNode): JdbcSqlGenerator = mock()

        override fun getSqlOperations(config: JsonNode): SqlOperations = TestJdbcSqlOperations()

        override fun getGenerationHandler(): JdbcGenerationHandler = mock()

        override fun getDestinationHandler(
            config: JsonNode,
            databaseName: String,
            database: JdbcDatabase,
            rawTableSchema: String,
        ): JdbcDestinationHandler<MinimumDestinationState.Impl> {
            return mock()
        }

        override fun getMigrations(
            database: JdbcDatabase,
            databaseName: String,
            sqlGenerator: SqlGenerator,
            destinationHandler: DestinationHandler<MinimumDestinationState.Impl>,
        ): List<Migration<MinimumDestinationState.Impl>> {
            return emptyList()
        }

        public override fun getConnectionProperties(config: JsonNode): Map<String, String> =
            super.getConnectionProperties(config)
    }
}
