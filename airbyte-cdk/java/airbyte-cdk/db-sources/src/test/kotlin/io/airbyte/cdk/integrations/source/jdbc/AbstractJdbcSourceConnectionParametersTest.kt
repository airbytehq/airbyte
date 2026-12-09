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
    fun theUniversalDenyListIsLoaded() {
        assertEquals(
            setOf(
                "user",
                "password",
                "socketFactory",
                "sslfactory",
                "javax.net.ssl.trustStore",
                "javax.net.ssl.trustStorePassword",
                "javax.net.ssl.keyStore",
                "javax.net.ssl.keyStorePassword",
            ),
            JdbcDataSourceUtils.universalDeniedJdbcUrlParams,
        )
    }

    @Test
    fun withoutListsEveryOtherNameReachesTheDataSourceAsSpelled() {
        val source = TestSource()
        source.createDatabase(config(JDBC_URL_PARAMS_KEY to "LoginTimeout=5&any.Name_1-x=a b&"))
        assertEquals(
            mapOf("LoginTimeout" to "5", "any.Name_1-x" to "a b"),
            source.dataSourceProperties(),
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "user",
                "USER",
                "Password",
                "socketfactory",
                "SSLFactory",
                "javax.net.ssl.truststore",
                "javax.net.ssl.trustStorePassword",
                "JAVAX.NET.SSL.KEYSTORE",
                "javax.net.ssl.keyStorePassword",
                " user ",
            ],
    )
    fun aUniversallyDeniedNameIsRefusedWithoutConnectorLists(name: String) {
        val source = TestSource()
        val error =
            assertThrows(ConfigErrorException::class.java) {
                source.createDatabase(config(JDBC_URL_PARAMS_KEY to "loginTimeout=5&$name=x"))
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept.",
            error.message,
        )
        assertTrue(source.dataSources.isEmpty())
    }

    @Test
    fun aUniversallyDeniedNameIsRefusedEvenWhenAllowed() {
        val source = TestSource(allowed = setOf("loginTimeout", "user"))
        val error =
            assertThrows(ConfigErrorException::class.java) {
                source.createDatabase(config(JDBC_URL_PARAMS_KEY to "user=x"))
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: loginTimeout.",
            error.message,
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["u\u017Fer=x", "\u212Aey=x", "login Timeout=5", "a:b=1", "a/b=1"])
    fun aNameWithOtherCharactersIsRefused(jdbcUrlParams: String) {
        val source = TestSource()
        val error =
            assertThrows(ConfigErrorException::class.java) {
                source.createDatabase(config(JDBC_URL_PARAMS_KEY to jdbcUrlParams))
            }
        assertEquals(
            "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_' and '-'.",
            error.message,
        )
        assertTrue(source.dataSources.isEmpty())
    }

    @Test
    fun allowedNamesMatchInAnySpellingAndReachTheDataSourceAsSpelled() {
        val source = TestSource(allowed = setOf("loginTimeout", "ApplicationName"))
        source.createDatabase(config(JDBC_URL_PARAMS_KEY to "LOGINTIMEOUT=5&applicationname=x&"))
        assertEquals(
            mapOf("LOGINTIMEOUT" to "5", "applicationname" to "x"),
            source.dataSourceProperties(),
        )
    }

    @Test
    fun spacesAroundANameAreRemovedAndTheValueIsKept() {
        val source = TestSource(allowed = setOf("loginTimeout", "ApplicationName"))
        source.createDatabase(
            config(JDBC_URL_PARAMS_KEY to "loginTimeout=5& ApplicationName =a b "),
        )
        assertEquals(
            mapOf("loginTimeout" to "5", "ApplicationName" to "a b "),
            source.dataSourceProperties(),
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun connectionPropertiesInTheSourceConfigAreIgnored(withAllowedNames: Boolean) {
        val source = TestSource(allowed = if (withAllowedNames) setOf("loginTimeout") else null)
        source.createDatabase(
            config(
                JDBC_URL_PARAMS_KEY to "loginTimeout=5",
                JdbcUtils.CONNECTION_PROPERTIES_KEY to "user=other",
            ),
        )
        assertEquals(mapOf("loginTimeout" to "5"), source.dataSourceProperties())
    }

    @Test
    fun noJdbcUrlParamsGivesNoDataSourceProperties() {
        val source = TestSource(allowed = emptySet())
        source.createDatabase(config())
        source.createDatabase(config(JDBC_URL_PARAMS_KEY to ""))
        assertEquals(2, source.dataSources.size)
        source.dataSources.forEach {
            assertTrue((it as HikariDataSource).dataSourceProperties.isEmpty)
        }
    }

    @Test
    fun anEmptyAllowedListRejectsJdbcUrlParams() {
        val source = TestSource(allowed = emptySet())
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
            ],
    )
    fun aNameOutsideTheAllowedNamesIsRejected(jdbcUrlParams: String) {
        val source = TestSource(allowed = setOf("loginTimeout", "ApplicationName"))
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
    @ValueSource(strings = ["$SECRET_NAME=$SECRET_VALUE", "NOTALLOWEDNAME=x", " notallowedname =x"])
    fun aConnectorDeniedNameIsRejectedInAnySpelling(jdbcUrlParams: String) {
        val source = TestSource(denied = setOf(SECRET_NAME))
        val error =
            assertThrows(ConfigErrorException::class.java) {
                source.createDatabase(
                    config(JDBC_URL_PARAMS_KEY to "loginTimeout=5&$jdbcUrlParams"),
                )
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept.",
            error.message,
        )
        assertTrue(source.dataSources.isEmpty())
    }

    @Test
    fun aConnectorDenyListAcceptsEveryOtherName() {
        val source = TestSource(denied = setOf(SECRET_NAME))
        source.createDatabase(config(JDBC_URL_PARAMS_KEY to "loginTimeout=5&anyName=x"))
        assertEquals(mapOf("loginTimeout" to "5", "anyName" to "x"), source.dataSourceProperties())
    }

    @Test
    fun aConnectorDeniedNameIsRejectedEvenWhenAllowed() {
        val source =
            TestSource(allowed = setOf("loginTimeout", SECRET_NAME), denied = setOf(SECRET_NAME))
        val error =
            assertThrows(ConfigErrorException::class.java) {
                source.createDatabase(config(JDBC_URL_PARAMS_KEY to "$SECRET_NAME=$SECRET_VALUE"))
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: loginTimeout.",
            error.message,
        )
        assertTrue(source.dataSources.isEmpty())
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aPairThatIsNotNameAndValueIsRejected(withAllowedNames: Boolean) {
        val malformed =
            listOf(
                "loginTimeout",
                "loginTimeout=",
                "loginTimeout=5=",
                "loginTimeout=5===",
                "=$SECRET_VALUE",
                " =$SECRET_VALUE",
                "loginTimeout=5&&loginTimeout=6",
                "&loginTimeout=5",
                SECRET_NAME,
                "loginTimeout=5=$SECRET_VALUE",
                "loginTimeout=5;$SECRET_NAME=$SECRET_VALUE",
            )
        for (jdbcUrlParams in malformed) {
            val source = TestSource(allowed = if (withAllowedNames) setOf("loginTimeout") else null)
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
    }

    @Test
    fun aRepeatedNameKeepsTheLastValue() {
        val source = TestSource(allowed = setOf("loginTimeout"))
        source.createDatabase(config(JDBC_URL_PARAMS_KEY to "loginTimeout=5&loginTimeout=100"))
        assertEquals(mapOf("loginTimeout" to "100"), source.dataSourceProperties())
    }

    @Test
    fun theDelimiterOfTheCallerSplitsThePairs() {
        val source = TestSource(allowed = setOf("a", "b"))
        source.createDatabase(config(JDBC_URL_PARAMS_KEY to "a=1;b=2"), ";")
        assertEquals(mapOf("a" to "1", "b" to "2"), source.dataSourceProperties())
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
        allowed: Set<String>? = null,
        denied: Set<String> = emptySet(),
    ) :
        AbstractJdbcSource<JDBCType>(
            DatabaseDriver.POSTGRESQL.driverClassName,
            Supplier { AdaptiveStreamingQueryConfig() },
            JdbcUtils.defaultSourceOperations,
        ) {
        // A non-null quote string keeps createDatabase from opening a connection.
        override var quoteString: String? = "\""

        override val excludedInternalNameSpaces = emptySet<String>()

        override val allowedJdbcUrlParams: Set<String>? = allowed

        override val deniedJdbcUrlParams: Set<String> = denied

        override fun toDatabaseConfig(config: JsonNode): JsonNode =
            Jsons.jsonNode(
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
