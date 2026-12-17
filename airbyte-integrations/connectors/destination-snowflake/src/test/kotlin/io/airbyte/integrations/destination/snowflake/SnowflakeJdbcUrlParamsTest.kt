/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.snowflake

import com.zaxxer.hikari.HikariConfig
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.integrations.destination.snowflake.spec.CdcDeletionMode
import io.airbyte.integrations.destination.snowflake.spec.SnowflakeConfiguration
import io.airbyte.integrations.destination.snowflake.spec.UsernamePasswordAuthConfiguration
import java.util.Properties
import net.snowflake.client.internal.core.SFSessionProperty
import net.snowflake.client.internal.jdbc.SnowflakeConnectString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class SnowflakeJdbcUrlParamsTest {

    private fun configuration(params: String?, host: String = "test.snowflakecomputing.com") =
        SnowflakeConfiguration(
            host = host,
            role = "OPTION_ROLE",
            warehouse = "OPTION_WAREHOUSE",
            database = "OPTION_DATABASE",
            schema = "OPTION_SCHEMA",
            username = "option_user",
            authType = UsernamePasswordAuthConfiguration(password = "option_pw"),
            cdcDeletionMode = CdcDeletionMode.HARD_DELETE,
            legacyRawTablesOnly = false,
            internalTableSchema = "airbyte_internal",
            trimSpace = true,
            jdbcUrlParams = params,
            retentionPeriodDays = 1,
        )

    private fun jdbcUrl(
        params: String?,
        edition: String,
        host: String = "test.snowflakecomputing.com",
    ) =
        SnowflakeBeanFactory().snowflakeDataSource(configuration(params, host), edition).use {
            (it as HikariConfig).jdbcUrl
        }

    @ParameterizedTest
    @MethodSource("rejectedNames")
    fun cloudRejectsDriverPropertyThatIsNotAllowed(name: String) {
        val value = "value-that-must-not-be-printed"
        for (spelling in listOf(name, name.uppercase(), " $name ")) {
            for (edition in listOf("CLOUD", "cloud", " Cloud ")) {
                val error =
                    assertThrows(ConfigErrorException::class.java) {
                        jdbcUrl("QUERY_TAG=x&$spelling=$value", edition)
                    }
                assertEquals(
                    SnowflakeJdbcUrlParams.unsupportedParameterMessage(name),
                    error.message,
                )
                assertFalse(error.message!!.contains(value))
            }
        }
    }

    @ParameterizedTest
    @MethodSource("rejectedNames")
    fun otherEditionsKeepPassingTheParameterToTheDriver(name: String) {
        for (edition in listOf("COMMUNITY", "ENTERPRISE")) {
            assertEquals(
                "jdbc:snowflake://test.snowflakecomputing.com/?" +
                    java.net.URLEncoder.encode(name, "UTF-8") +
                    "=some-value",
                jdbcUrl("$name=some-value", edition),
            )
        }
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
                jdbcUrl("authenticator=$value", "CLOUD")
            }
        assertEquals(SnowflakeJdbcUrlParams.UNSUPPORTED_AUTHENTICATOR_MESSAGE, error.message)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            ["snowflake", "SNOWFLAKE_JWT", "username_password_mfa", "programmatic_access_token"],
    )
    fun cloudAcceptsAuthenticatorValuesThatUseOnlyTheSnowflakeHost(value: String) {
        assertTrue(jdbcUrl("authenticator=$value", "CLOUD").endsWith("/?authenticator=$value"))
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["authent\u0131cator", "AUTHENT\u0131CATOR", "trac\u0131ng", "proxyHo\u017Ft"],
    )
    fun cloudClassifiesANameInTheFormTheDriverComparesIt(name: String) {
        assertThrows(ConfigErrorException::class.java) {
            jdbcUrl("$name=externalbrowser", "CLOUD")
        }
    }

    @Test
    fun cloudAcceptsTheParametersThatAreInUse() {
        val params =
            "QUERY_TAG=a%20b&maxHttpRetries=7&warehouse=W&schema=S&loginTimeout=30&connectTimeout=5" +
                "&application=my_app&CLIENT_SESSION_KEEP_ALIVE=true&hikaricp-max-total-conns=5" +
                "&hikaricp-max-wait-time=5&hikaricp-min-idle-conns=1&role=R" +
                "&HTTP_CLIENT_SOCKET_TIMEOUT=1000&insecureMode=true&JDBC_QUERY_RESULT_FORMAT=JSON" +
                "&host=h&database=D&networkTimeout=60&passcodeInPassword=true&password=p" +
                "&CLIENT_VALIDATE_DEFAULT_PARAMETERS=true&rawDataSchema=x" +
                "&HTTP_CLIENT_CONNECTION_TIMEOUT=1000&TIMEZONE=UTC"
        val url = jdbcUrl(params, "CLOUD")
        val seenByTheDriver = SnowflakeConnectString.parse(url, Properties()).parameters
        SnowflakeJdbcUrlParams.parse(params).forEach { (name, value) ->
            assertEquals(value, seenByTheDriver[name.uppercase()], name)
        }
        assertEquals("a b", seenByTheDriver["QUERY_TAG"])
    }

    @Test
    fun valuesAreEncodedSoThatTheyCannotAddParameters() {
        val url = jdbcUrl("QUERY_TAG=a%26token%3Dx%23y&novalue&&TIMEZONE=UTC", "CLOUD")
        assertEquals(
            "jdbc:snowflake://test.snowflakecomputing.com/?QUERY_TAG=a%26token%3Dx%23y&TIMEZONE=UTC",
            url,
        )
        val seenByTheDriver = SnowflakeConnectString.parse(url, Properties()).parameters
        assertEquals("a&token=x#y", seenByTheDriver["QUERY_TAG"])
        assertFalse(seenByTheDriver.containsKey("TOKEN"))
    }

    @Test
    fun anInvalidPercentEncodingIsAConfigErrorWithoutTheValue() {
        for (edition in listOf("CLOUD", "COMMUNITY")) {
            val error =
                assertThrows(ConfigErrorException::class.java) {
                    jdbcUrl("QUERY_TAG=50%zz", edition)
                }
            assertEquals(SnowflakeJdbcUrlParams.INVALID_ENCODING_MESSAGE, error.message)
        }
    }

    @Test
    fun anEncodedNameIsDecodedBeforeTheCheckAndTheUrl() {
        assertEquals(
            "jdbc:snowflake://test.snowflakecomputing.com/?QUERY_TAG=x",
            jdbcUrl("QUERY%5FTAG=x", "CLOUD"),
        )
        val error = assertThrows(ConfigErrorException::class.java) { jdbcUrl("%74oken=x", "CLOUD") }
        assertEquals(SnowflakeJdbcUrlParams.unsupportedParameterMessage("token"), error.message)
    }

    @Test
    fun aMissingValueGivesAUrlWithNoParameters() {
        assertEquals("jdbc:snowflake://test.snowflakecomputing.com/?", jdbcUrl(null, "CLOUD"))
        assertEquals("jdbc:snowflake://test.snowflakecomputing.com/?", jdbcUrl("  ", "COMMUNITY"))
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "test.snowflakecomputing.com?authenticator=oauth",
                "test.snowflakecomputing.com/?authenticator=oauth&",
                "test.snowflakecomputing.com#",
            ],
    )
    fun cloudRejectsAHostThatAddsUrlParts(host: String) {
        val error = assertThrows(ConfigErrorException::class.java) { jdbcUrl(null, "CLOUD", host) }
        assertEquals(SnowflakeJdbcUrlParams.HOST_SYNTAX_MESSAGE, error.message)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "test.snowflakecomputing.com",
                "https://test.snowflakecomputing.com",
                "test.snowflakecomputing.com:443",
                "test.privatelink.snowflakecomputing.com",
            ],
    )
    fun cloudKeepsAcceptingHostsWithoutAQueryOrFragment(host: String) {
        assertEquals("jdbc:snowflake://$host/?", jdbcUrl(null, "CLOUD", host))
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
        @JvmStatic
        fun rejectedNames(): List<String> =
            SnowflakeJdbcUrlParams.REJECTED_DRIVER_PROPERTIES.filterNot { it == "authenticator" }
    }
}
