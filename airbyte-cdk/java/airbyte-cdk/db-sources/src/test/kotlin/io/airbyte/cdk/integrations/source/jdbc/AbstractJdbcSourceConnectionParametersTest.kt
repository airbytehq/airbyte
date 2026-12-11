/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.integrations.source.jdbc

import com.fasterxml.jackson.databind.JsonNode
import com.zaxxer.hikari.HikariDataSource
import io.airbyte.cdk.db.factory.DatabaseDriver
import io.airbyte.cdk.db.jdbc.JdbcUtils
import io.airbyte.cdk.db.jdbc.JdbcUtils.JDBC_URL_PARAMS_KEY
import io.airbyte.cdk.db.jdbc.streaming.AdaptiveStreamingQueryConfig
import io.airbyte.commons.exceptions.ConfigErrorException
import io.airbyte.commons.features.EnvVariableFeatureFlags
import io.airbyte.commons.features.FeatureFlags
import io.airbyte.commons.features.FeatureFlagsWrapper
import io.airbyte.commons.json.Jsons
import io.airbyte.protocol.models.v0.AirbyteStateMessage
import java.sql.JDBCType
import java.util.function.Supplier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class AbstractJdbcSourceConnectionParametersTest {

    @Test
    fun allowedNamesMatchInAnySpellingAndReachTheDataSourceAsSpelled() {
        val source = TestSource(setOf("loginTimeout", "ApplicationName"))
        source.createDatabase(config(JDBC_URL_PARAMS_KEY to "LOGINTIMEOUT=5&applicationname=x&"))
        assertEquals(
            mapOf("LOGINTIMEOUT" to "5", "applicationname" to "x"),
            source.dataSourceProperties(),
        )
    }

    @Test
    fun spacesAroundANameAreRemovedAndTheValueIsKept() {
        val source = TestSource(setOf("loginTimeout", "ApplicationName"))
        source.createDatabase(
            config(JDBC_URL_PARAMS_KEY to "loginTimeout=5& ApplicationName =a b "),
        )
        assertEquals(
            mapOf("loginTimeout" to "5", "ApplicationName" to "a b "),
            source.dataSourceProperties(),
        )
    }

    @Test
    fun aValueMayContainEqualsSigns() {
        val source = TestSource(setOf("options", "loginTimeout", "a"))
        source.createDatabase(
            config(
                JDBC_URL_PARAMS_KEY to "options=-c search_path=myschema&loginTimeout=5=&a=b=c;d=e",
            ),
        )
        assertEquals(
            mapOf(
                "options" to "-c search_path=myschema",
                "loginTimeout" to "5=",
                "a" to "b=c;d=e",
            ),
            source.dataSourceProperties(),
        )
    }

    @Test
    fun connectionPropertiesInTheSourceConfigAreIgnored() {
        val source = TestSource(setOf("loginTimeout"))
        source.createDatabase(
            config(
                JDBC_URL_PARAMS_KEY to "loginTimeout=5",
                JdbcUtils.CONNECTION_PROPERTIES_KEY to "undeclared=value",
            ),
        )
        assertEquals(mapOf("loginTimeout" to "5"), source.dataSourceProperties())
    }

    @Test
    fun noJdbcUrlParamsGivesNoDataSourceProperties() {
        val source = TestSource()
        source.createDatabase(config())
        source.createDatabase(config(JDBC_URL_PARAMS_KEY to ""))
        assertEquals(2, source.dataSources.size)
        source.dataSources.forEach {
            assertTrue((it as HikariDataSource).dataSourceProperties.isEmpty)
        }
    }

    @Test
    fun anEmptyAllowedListRejectsJdbcUrlParams() {
        val source = TestSource()
        val error =
            assertThrows(ConfigErrorException::class.java) {
                source.createDatabase(config(JDBC_URL_PARAMS_KEY to "$SECRET_NAME=$SECRET_VALUE"))
            }
        assertEquals("This connector does not accept JDBC URL parameters.", error.message)
        assertTrue(source.dataSources.isEmpty())
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "$SECRET_NAME=$SECRET_VALUE",
                "loginTimeout=5&$SECRET_NAME=$SECRET_VALUE",
                "$SECRET_NAME=$SECRET_VALUE&loginTimeout=5",
                "user=$SECRET_VALUE",
            ],
    )
    fun aNameOutsideTheAllowedNamesIsRejected(jdbcUrlParams: String) {
        val source = TestSource(setOf("loginTimeout", "ApplicationName"))
        val error =
            assertThrows(ConfigErrorException::class.java) {
                source.createDatabase(config(JDBC_URL_PARAMS_KEY to jdbcUrlParams))
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: ApplicationName, loginTimeout.",
            error.message,
        )
        assertTrue(source.dataSources.isEmpty())
    }

    @ParameterizedTest
    @ValueSource(strings = ["u\u017Fer=x", "\u212Aey=x", "login Timeout=5", "a:b=1", "a/b=1"])
    fun aNameWithOtherCharactersIsRefused(jdbcUrlParams: String) {
        val source = TestSource(setOf("user", "key", "loginTimeout", "a"))
        val error =
            assertThrows(ConfigErrorException::class.java) {
                source.createDatabase(config(JDBC_URL_PARAMS_KEY to jdbcUrlParams))
            }
        assertEquals(
            "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_', '-' and '\$'.",
            error.message,
        )
        assertTrue(source.dataSources.isEmpty())
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "loginTimeout",
                "loginTimeout=",
                "=$SECRET_VALUE",
                " =$SECRET_VALUE",
                "loginTimeout=5&&loginTimeout=6",
                "&loginTimeout=5",
                SECRET_NAME,
            ],
    )
    fun aPairThatIsNotNameAndValueIsRejected(jdbcUrlParams: String) {
        val source = TestSource(setOf("loginTimeout"))
        val error =
            assertThrows(ConfigErrorException::class.java) {
                source.createDatabase(config(JDBC_URL_PARAMS_KEY to jdbcUrlParams))
            }
        assertEquals(
            "JDBC URL parameters must be 'name=value' pairs separated by '&'.",
            error.message,
        )
        assertTrue(source.dataSources.isEmpty())
    }

    @Test
    fun onCloudANameMayContainDollarSigns() {
        val source = TestSource(setOf("oracle.jdbc.\$x", "a\$b"))
        source.createDatabase(config(JDBC_URL_PARAMS_KEY to "oracle.jdbc.\$x=1&A\$B=2"))
        assertEquals(
            mapOf("oracle.jdbc.\$x" to "1", "A\$B" to "2"),
            source.dataSourceProperties(),
        )
    }

    @Test
    fun offCloudEveryNameReachesTheDataSource() {
        val source = TestSource(setOf("loginTimeout"), cloud = false)
        source.createDatabase(
            config(JDBC_URL_PARAMS_KEY to "loginTimeout=5&$SECRET_NAME=x&user=y&a:b=1"),
        )
        assertEquals(
            mapOf("loginTimeout" to "5", SECRET_NAME to "x", "user" to "y", "a:b" to "1"),
            source.dataSourceProperties(),
        )
    }

    @Test
    fun offCloudAnEmptyAllowedListAcceptsEveryName() {
        val source = TestSource(cloud = false)
        source.createDatabase(config(JDBC_URL_PARAMS_KEY to "$SECRET_NAME=x"))
        assertEquals(mapOf(SECRET_NAME to "x"), source.dataSourceProperties())
    }

    @ParameterizedTest
    @ValueSource(strings = ["loginTimeout", "loginTimeout=", "=x", "a=1&&b=2"])
    fun offCloudAPairThatIsNotNameAndValueIsStillRejected(jdbcUrlParams: String) {
        val source = TestSource(setOf("loginTimeout"), cloud = false)
        val error =
            assertThrows(ConfigErrorException::class.java) {
                source.createDatabase(config(JDBC_URL_PARAMS_KEY to jdbcUrlParams))
            }
        assertEquals(
            "JDBC URL parameters must be 'name=value' pairs separated by '&'.",
            error.message,
        )
        assertTrue(source.dataSources.isEmpty())
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun oneLeadingQuestionMarkIsIgnored(cloud: Boolean) {
        val source = TestSource(setOf("query_tag", "TIMEZONE"), cloud)
        source.createDatabase(
            config(JDBC_URL_PARAMS_KEY to " ?query_tag=nightly-sync&TIMEZONE=UTC"),
        )
        assertEquals(
            mapOf("query_tag" to "nightly-sync", "TIMEZONE" to "UTC"),
            source.dataSourceProperties(),
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["??query_tag=a", "TIMEZONE=UTC&?query_tag=a"])
    fun onCloudAQuestionMarkElsewhereIsPartOfTheName(jdbcUrlParams: String) {
        val source = TestSource(setOf("query_tag", "TIMEZONE"))
        val error =
            assertThrows(ConfigErrorException::class.java) {
                source.createDatabase(config(JDBC_URL_PARAMS_KEY to jdbcUrlParams))
            }
        assertEquals(
            "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_', '-' and '\$'.",
            error.message,
        )
        assertTrue(source.dataSources.isEmpty())
    }

    @Test
    fun theGlobalListIsEmpty() {
        assertEquals(emptySet<String>(), JdbcDataSourceUtils.GLOBAL_ALLOWED_JDBC_URL_PARAMS)
    }

    @Test
    fun onCloudGlobalNamesAreAcceptedWithTheConnectorNames() {
        assertEquals(
            mapOf("LOGINTIMEOUT" to "5", "applicationName" to "x"),
            JdbcDataSourceUtils.getJdbcUrlParams(
                config(JDBC_URL_PARAMS_KEY to "LOGINTIMEOUT=5&applicationName=x"),
                setOf("applicationName"),
                enforceAllowedNames = true,
                globalAllowedNames = setOf("loginTimeout"),
            ),
        )
        assertEquals(
            mapOf("loginTimeout" to "5"),
            JdbcDataSourceUtils.getJdbcUrlParams(
                config(JDBC_URL_PARAMS_KEY to "loginTimeout=5"),
                emptySet(),
                enforceAllowedNames = true,
                globalAllowedNames = setOf("loginTimeout"),
            ),
        )
    }

    @Test
    fun onCloudTheRejectionListsGlobalAndConnectorNames() {
        val error =
            assertThrows(ConfigErrorException::class.java) {
                JdbcDataSourceUtils.getJdbcUrlParams(
                    config(JDBC_URL_PARAMS_KEY to "socketTimeout=5"),
                    setOf("b"),
                    enforceAllowedNames = true,
                    globalAllowedNames = setOf("a"),
                )
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: a, b.",
            error.message,
        )
    }

    @Test
    fun aRefusedNameFailsBeforeToDatabaseConfig() {
        val source = TestSource(setOf("loginTimeout"))
        val error =
            assertThrows(ConfigErrorException::class.java) {
                source.createDatabase(config(JDBC_URL_PARAMS_KEY to "socketTimeout=5"))
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: loginTimeout.",
            error.message,
        )
        assertEquals(0, source.toDatabaseConfigCalls)
    }

    @Test
    fun aRepeatedNameKeepsTheLastValue() {
        val source = TestSource(setOf("loginTimeout"))
        source.createDatabase(config(JDBC_URL_PARAMS_KEY to "loginTimeout=5&loginTimeout=100"))
        assertEquals(mapOf("loginTimeout" to "100"), source.dataSourceProperties())
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun onlyAnAmpersandSeparatesPairs(cloud: Boolean) {
        val source = TestSource(setOf("a", "b"), cloud)
        source.createDatabase(config(JDBC_URL_PARAMS_KEY to "a=1;b=2&b=1.c=2|d=3*"))
        assertEquals(mapOf("a" to "1;b=2", "b" to "1.c=2|d=3*"), source.dataSourceProperties())
    }

    private fun config(vararg extra: Pair<String, String>): JsonNode =
        Jsons.jsonNode(
            mapOf(
                JdbcUtils.HOST_KEY to "localhost",
                JdbcUtils.PORT_KEY to 5432,
                JdbcUtils.DATABASE_KEY to "db",
                JdbcUtils.USERNAME_KEY to "user",
            ) + extra,
        )

    private class TestSource(
        override val allowedJdbcUrlParams: Set<String> = emptySet(),
        cloud: Boolean = true,
    ) :
        AbstractJdbcSource<JDBCType>(
            DatabaseDriver.POSTGRESQL.driverClassName,
            Supplier { AdaptiveStreamingQueryConfig() },
            JdbcUtils.defaultSourceOperations,
        ) {
        // A non-null quote string keeps createDatabase from opening a connection.
        override var quoteString: String? = "\""

        override val excludedInternalNameSpaces = emptySet<String>()

        override val featureFlags: FeatureFlags =
            FeatureFlagsWrapper.overridingDeploymentMode(
                EnvVariableFeatureFlags(),
                if (cloud) "CLOUD" else "OSS",
            )

        var toDatabaseConfigCalls = 0

        override fun toDatabaseConfig(config: JsonNode): JsonNode {
            toDatabaseConfigCalls++
            return Jsons.jsonNode(
                mapOf(
                    JdbcUtils.USERNAME_KEY to config[JdbcUtils.USERNAME_KEY].asText(),
                    JdbcUtils.JDBC_URL_KEY to
                        String.format(
                            DatabaseDriver.POSTGRESQL.urlFormatString,
                            config[JdbcUtils.HOST_KEY].asText(),
                            config[JdbcUtils.PORT_KEY].asInt(),
                            config[JdbcUtils.DATABASE_KEY].asText(),
                        ),
                ),
            )
        }

        override fun getSupportedStateType(
            config: JsonNode?,
        ): AirbyteStateMessage.AirbyteStateType = AirbyteStateMessage.AirbyteStateType.STREAM

        fun dataSourceProperties(): Map<String, String> =
            (dataSources.single() as HikariDataSource).dataSourceProperties.entries.associate {
                it.key.toString() to it.value.toString()
            }
    }

    companion object {
        private const val SECRET_NAME = "notAllowedName"
        private const val SECRET_VALUE = "valueThatMustNotBeEchoed"
    }
}
