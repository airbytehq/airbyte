/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.snowflake

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import net.snowflake.client.internal.core.SFSessionProperty
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class SnowflakeJdbcUrlParamsTest {

    private val cloudFactory =
        SnowflakeSourceConfigurationFactory(setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT))
    private val selfManagedFactory = SnowflakeSourceConfigurationFactory()

    private fun spec(
        params: String?,
        credentials: CredentialsSpecification =
            UsernamePasswordCredentialsSpecification(
                username = "option_user",
                password = "option_pw",
            ),
    ) =
        SnowflakeSourceConfigurationSpecification().apply {
            host = "test.snowflakecomputing.com"
            role = "OPTION_ROLE"
            warehouse = "OPTION_WAREHOUSE"
            database = "OPTION_DATABASE"
            this.credentials = credentials
            jdbcUrlParams = params
        }

    @ParameterizedTest
    @MethodSource("rejectedNames")
    fun cloudRejectsDriverPropertyThatIsNotAllowed(name: String) {
        val value = "value-that-must-not-be-printed"
        for (spelling in listOf(name, name.uppercase(), " $name ")) {
            val error =
                assertThrows(ConfigErrorException::class.java) {
                    cloudFactory.makeWithoutExceptionHandling(spec("TIMEZONE=UTC&$spelling=$value"))
                }
            assertEquals(SnowflakeJdbcUrlParams.unsupportedParameterMessage(name), error.message)
            assertFalse(error.message!!.contains(value))
        }
    }

    @ParameterizedTest
    @MethodSource("rejectedNames")
    fun selfManagedKeepsPassingTheParameterToTheDriver(name: String) {
        if (name in SIGN_IN_NAMES_SET_BY_THE_CONNECTOR) {
            return
        }
        val config = selfManagedFactory.makeWithoutExceptionHandling(spec("$name=some-value"))
        assertEquals("some-value", config.jdbcProperties[name])
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "oauth",
                "oauth_client_credentials",
                "oauth_authorization_code",
                "externalbrowser",
                "workload_identity",
                "https://example.okta.com",
                "",
            ],
    )
    fun cloudRejectsOtherAuthenticatorValues(value: String) {
        val error =
            assertThrows(ConfigErrorException::class.java) {
                cloudFactory.makeWithoutExceptionHandling(spec("authenticator=$value"))
            }
        assertEquals(SnowflakeJdbcUrlParams.UNSUPPORTED_AUTHENTICATOR_MESSAGE, error.message)
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["authent\u0131cator", "AUTHENT\u0131CATOR", "trac\u0131ng", "proxyHo\u017Ft"],
    )
    fun cloudClassifiesANameInTheFormTheDriverComparesIt(name: String) {
        assertThrows(ConfigErrorException::class.java) {
            cloudFactory.makeWithoutExceptionHandling(spec("$name=externalbrowser"))
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "snowflake",
                "SNOWFLAKE",
                "snowflake_jwt",
                "SNOWFLAKE_JWT",
                "username_password_mfa",
                "programmatic_access_token",
            ],
    )
    fun cloudAcceptsAuthenticatorValuesThatUseOnlyTheSnowflakeHost(value: String) {
        val config = cloudFactory.makeWithoutExceptionHandling(spec("authenticator=$value"))
        assertEquals(value, config.jdbcProperties["authenticator"])
    }

    @Test
    fun cloudAcceptsAllowedDriverPropertiesAndSessionParameters() {
        val params =
            "loginTimeout=30&NETWORKTIMEOUT=60&queryTimeout=0&application=my_app&maxHttpRetries=3" +
                "&HTTP_CLIENT_SOCKET_TIMEOUT=1000&http_client_connection_timeout=1000" +
                "&passcodeInPassword=true&insecureMode=true" +
                "&ENABLE_WILDCARDS_IN_SHOW_METADATA_COMMANDS=true&enablePatternSearch=true" +
                "&TIMEZONE=UTC&QUERY_TAG=a%20b&ROWS_PER_RESULTSET=10&CLIENT_SESSION_KEEP_ALIVE=true" +
                "&CLIENT_SESSION_KEEP_ALIVE_HEARTBEAT_FREQUENCY=900&JDBC_QUERY_RESULT_FORMAT=JSON" +
                "&QUOTED_IDENTIFIERS_IGNORE_CASE=true" +
                "&net.snowflake.client.jdbc.some.setting=1&hikaricp-max-wait-time=5&connectTimeout=5"
        val config = cloudFactory.makeWithoutExceptionHandling(spec(params))
        val expected: Map<String, String> =
            SnowflakeJdbcUrlParams.parse(params).associate { it.first to it.second }
        assertEquals("a b", expected["QUERY_TAG"])
        expected.forEach { (name, value) -> assertEquals(value, config.jdbcProperties[name]) }
    }

    @Test
    fun aPairStillReplacesTheWarehouseRoleSchemaAndDatabaseOptions() {
        val params = "warehouse=PAIR_WH&role=PAIR_ROLE&schema=PAIR_SCHEMA&db=PAIR_DB"
        for (factory in listOf(cloudFactory, selfManagedFactory)) {
            val config = factory.makeWithoutExceptionHandling(spec(params))
            assertEquals("PAIR_WH", config.jdbcProperties["warehouse"])
            assertEquals("PAIR_ROLE", config.jdbcProperties["role"])
            assertEquals("PAIR_SCHEMA", config.jdbcProperties["schema"])
            assertEquals("PAIR_DB", config.jdbcProperties["db"])
        }
    }

    @Test
    fun aPairReplacesTheConnectorPropertyInAnyLetterCaseAndByAlias() {
        val config =
            selfManagedFactory.makeWithoutExceptionHandling(spec("database=PAIR_DB&ROLE=PAIR_ROLE"))
        assertEquals("PAIR_DB", config.jdbcProperties["database"])
        assertNull(config.jdbcProperties["db"])
        assertEquals("PAIR_ROLE", config.jdbcProperties["ROLE"])
        assertNull(config.jdbcProperties["role"])
    }

    @Test
    fun cloudAcceptsUserAndPasswordPairsAndUsesTheAuthorizationMethodValues() {
        val config = cloudFactory.makeWithoutExceptionHandling(spec("user=pair_user&PASSWORD=x"))
        assertEquals("option_user", config.jdbcProperties["user"])
        assertEquals("option_pw", config.jdbcProperties["password"])
        assertNull(config.jdbcProperties["PASSWORD"])
    }

    @Test
    fun anInvalidPercentEncodingIsAConfigErrorWithoutTheValue() {
        for (factory in listOf(cloudFactory, selfManagedFactory)) {
            val error =
                assertThrows(ConfigErrorException::class.java) {
                    factory.makeWithoutExceptionHandling(spec("QUERY_TAG=50%zz"))
                }
            assertEquals(SnowflakeJdbcUrlParams.INVALID_ENCODING_MESSAGE, error.message)
        }
    }

    @Test
    fun theConnectorSignInReplacesPairsWithTheSameNameInAnyLetterCase() {
        val userPassword =
            selfManagedFactory.makeWithoutExceptionHandling(spec("USER=pair_user&Password=pair_pw"))
        assertEquals("option_user", userPassword.jdbcProperties["user"])
        assertEquals("option_pw", userPassword.jdbcProperties["password"])
        assertNull(userPassword.jdbcProperties["USER"])
        assertNull(userPassword.jdbcProperties["Password"])

        val token =
            selfManagedFactory.makeWithoutExceptionHandling(
                spec(
                    "AUTHENTICATOR=oauth&token=pair_token",
                    ProgrammaticAccessTokenCredentialsSpecification(
                        programmaticAccessToken = "option_token",
                    ),
                ),
            )
        assertEquals("programmatic_access_token", token.jdbcProperties["authenticator"])
        assertEquals("option_token", token.jdbcProperties["token"])
        assertNull(token.jdbcProperties["AUTHENTICATOR"])
    }

    @Test
    fun theConnectorDefaultsStayReplaceableBySelfManagedPairs() {
        val config =
            selfManagedFactory.makeWithoutExceptionHandling(
                spec("ENABLE_WILDCARDS_IN_SHOW_METADATA_COMMANDS=true"),
            )
        assertEquals("true", config.jdbcProperties["ENABLE_WILDCARDS_IN_SHOW_METADATA_COMMANDS"])
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "test.snowflakecomputing.com?authenticator=oauth",
                "test.snowflakecomputing.com#",
            ],
    )
    fun cloudRejectsAHostThatAddsUrlParts(host: String) {
        val withHost = spec(null).apply { this.host = host }
        val error =
            assertThrows(ConfigErrorException::class.java) {
                cloudFactory.makeWithoutExceptionHandling(withHost)
            }
        assertEquals(SnowflakeJdbcUrlParams.HOST_SYNTAX_MESSAGE, error.message)
        assertEquals(host, selfManagedFactory.makeWithoutExceptionHandling(withHost).realHost)
    }

    @Test
    fun malformedAndBlankPairsAreIgnored() {
        assertEquals(emptyList<Pair<String, String>>(), SnowflakeJdbcUrlParams.parse(null))
        assertEquals(emptyList<Pair<String, String>>(), SnowflakeJdbcUrlParams.parse("  "))
        assertEquals(
            listOf("a" to "1", "b" to ""),
            SnowflakeJdbcUrlParams.parse("a=1&&novalue&b=& "),
        )
    }

    /** Fails when a driver upgrade adds a connection property that has no decision here. */
    @Test
    fun everyConnectionPropertyOfTheDriverIsEitherAllowedOrRejected() {
        val undecided =
            SFSessionProperty.values()
                .flatMap { listOf(it.propertyKey) + aliasesOf(it) }
                .map { SnowflakeJdbcUrlParams.normalize(it) }
                .filterNot {
                    it in SnowflakeJdbcUrlParams.ALLOWED_DRIVER_PROPERTIES ||
                        it in SnowflakeJdbcUrlParams.REJECTED_DRIVER_PROPERTIES
                }
        assertEquals(emptyList<String>(), undecided)
        assertTrue(
            SnowflakeJdbcUrlParams.ALLOWED_DRIVER_PROPERTIES.intersect(
                    SnowflakeJdbcUrlParams.REJECTED_DRIVER_PROPERTIES,
                )
                .isEmpty(),
        )
    }

    @Test
    fun theEnumCheckSeesAliases() {
        assertEquals(listOf("db"), aliasesOf(SFSessionProperty.DATABASE))
    }

    private fun aliasesOf(property: SFSessionProperty): List<String> {
        val field = SFSessionProperty::class.java.getDeclaredField("aliases")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return (field.get(property) as Array<String>).toList()
    }

    companion object {
        private val SIGN_IN_NAMES_SET_BY_THE_CONNECTOR = setOf("user", "password", "token")

        @JvmStatic
        fun rejectedNames(): List<String> =
            SnowflakeJdbcUrlParams.REJECTED_DRIVER_PROPERTIES.filterNot { it == "authenticator" }
    }
}
