/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.command

import io.airbyte.cdk.ConfigErrorException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class JdbcUrlParamsTest {

    // Parsing: the same on and off Airbyte Cloud.

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun namesAreReturnedAsSpelledAndValuesAreTrimmedAndDecoded(cloud: Boolean) {
        assertEquals(
            mapOf("LoginTimeout" to "5", "any.Name_1-x" to "a=b&c %", "app" to "x", "pad" to " y "),
            JdbcUrlParams.parse(
                "LoginTimeout=5& any.Name_1-x =a%3Db%26c%20%25&app= x &pad=%20y%20&",
                allowed = setOf("loginTimeout", "any.Name_1-x", "app", "pad"),
                featureFlags = flags(cloud),
            ),
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "  ", "&"])
    fun anEmptyValueGivesNoProperties(jdbcUrlParams: String) {
        assertEquals(
            emptyMap<String, String>(),
            JdbcUrlParams.parse(jdbcUrlParams, emptySet(), CLOUD),
        )
        assertEquals(
            emptyMap<String, String>(),
            JdbcUrlParams.parse(jdbcUrlParams, emptySet(), OSS),
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun oneLeadingQuestionMarkIsIgnored(cloud: Boolean) {
        assertEquals(
            mapOf("query_tag" to "nightly-sync", "TIMEZONE" to "UTC"),
            JdbcUrlParams.parse(
                " ?query_tag=nightly-sync&TIMEZONE=UTC",
                allowed = setOf("query_tag", "TIMEZONE"),
                featureFlags = flags(cloud),
            ),
        )
        assertEquals(emptyMap<String, String>(), JdbcUrlParams.parse("?", emptySet(), flags(cloud)))
    }

    @ParameterizedTest
    @ValueSource(strings = ["??query_tag=a", "TIMEZONE=UTC&?query_tag=a"])
    fun onCloudAQuestionMarkElsewhereIsPartOfTheName(jdbcUrlParams: String) {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse(jdbcUrlParams, setOf("query_tag", "TIMEZONE"), CLOUD)
            }
        assertEquals(
            "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_', '-' and '\$'.",
            error.message,
        )
    }

    @Test
    fun aNullValueGivesNoProperties() {
        assertEquals(emptyMap<String, String>(), JdbcUrlParams.parse(null, emptySet(), CLOUD))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aValueMayBeEmpty(cloud: Boolean) {
        assertEquals(
            mapOf("loginTimeout" to "", "applicationName" to ""),
            JdbcUrlParams.parse(
                "loginTimeout=&applicationName= ",
                allowed = setOf("loginTimeout", "applicationName"),
                featureFlags = flags(cloud),
            ),
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aValueMayContainEqualsSigns(cloud: Boolean) {
        assertEquals(
            mapOf(
                "options" to "-c search_path=myschema",
                "loginTimeout" to "5=",
                "a" to "b=c;d=e",
            ),
            JdbcUrlParams.parse(
                "options=-c search_path=myschema&loginTimeout=5=&a=b=c;d=e",
                allowed = setOf("options", "loginTimeout", "a"),
                featureFlags = flags(cloud),
            ),
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "loginTimeout",
                "=$SECRET_VALUE",
                " =$SECRET_VALUE",
                "loginTimeout=5&&loginTimeout=6",
                "&loginTimeout=5",
            ],
    )
    fun aPairThatIsNotNameAndValueIsRefusedOnAndOffCloud(jdbcUrlParams: String) {
        for (featureFlags in listOf(CLOUD, OSS)) {
            val error =
                assertThrows<ConfigErrorException> {
                    JdbcUrlParams.parse(jdbcUrlParams, setOf("loginTimeout"), featureFlags)
                }
            assertEquals(
                "JDBC URL parameters must be 'name=value' pairs separated by '&'.",
                error.message,
            )
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun invalidUrlEncodingIsRefusedWithoutTheValue(cloud: Boolean) {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse(
                    "loginTimeout=$SECRET_VALUE%zz",
                    setOf("loginTimeout"),
                    flags(cloud),
                )
            }
        assertEquals(
            "A JDBC URL parameter value is not valid URL encoding. Write '%' as '%25'.",
            error.message,
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aRepeatedNameKeepsTheLastValue(cloud: Boolean) {
        assertEquals(
            mapOf("loginTimeout" to "100"),
            JdbcUrlParams.parse(
                "loginTimeout=5&loginTimeout=100",
                setOf("loginTimeout"),
                flags(cloud),
            ),
        )
    }

    // Allow list: enforced on Airbyte Cloud only.

    @Test
    fun allowedNamesMatchInAnySpellingAndAreReturnedAsSpelled() {
        assertEquals(
            mapOf("LOGINTIMEOUT" to "5", "applicationname" to "x"),
            JdbcUrlParams.parse(
                "LOGINTIMEOUT=5&applicationname=x",
                allowed = setOf("loginTimeout", "applicationName"),
                featureFlags = CLOUD,
            ),
        )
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
    fun onCloudANameOutsideTheAllowedNamesIsRefused(jdbcUrlParams: String) {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse(jdbcUrlParams, setOf("loginTimeout", "Abc"), CLOUD)
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: Abc, loginTimeout.",
            error.message,
        )
    }

    @Test
    fun onCloudAnEmptyAllowedListRefusesEveryName() {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse("loginTimeout=5", emptySet(), CLOUD)
            }
        assertEquals("This connector does not accept JDBC URL parameters.", error.message)
    }

    @ParameterizedTest
    @ValueSource(strings = ["uſer=x", "Key=x", "login Timeout=5", "a:b=1", "a%3Db=1"])
    fun onCloudANameWithOtherCharactersIsRefused(jdbcUrlParams: String) {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse(jdbcUrlParams, setOf("user", "key", "a"), CLOUD)
            }
        assertEquals(
            "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_', '-' and '\$'.",
            error.message,
        )
    }

    @Test
    fun onCloudANameMayContainDollarSigns() {
        assertEquals(
            mapOf("oracle.jdbc.\$x" to "1", "A\$B" to "2"),
            JdbcUrlParams.parse(
                "oracle.jdbc.\$x=1&A\$B=2",
                setOf("oracle.jdbc.\$x", "a\$b"),
                CLOUD,
            ),
        )
    }

    @Test
    fun theGlobalListIsEmpty() {
        assertEquals(emptySet<String>(), JdbcUrlParams.GLOBAL_ALLOWED)
    }

    @Test
    fun onCloudGlobalNamesAreAcceptedWithTheConnectorNames() {
        assertEquals(
            mapOf("LOGINTIMEOUT" to "5", "applicationName" to "x"),
            JdbcUrlParams.parse(
                "LOGINTIMEOUT=5&applicationName=x",
                allowed = setOf("applicationName"),
                featureFlags = CLOUD,
                globalAllowed = setOf("loginTimeout"),
            ),
        )
        assertEquals(
            mapOf("loginTimeout" to "5"),
            JdbcUrlParams.parse("loginTimeout=5", emptySet(), CLOUD, setOf("loginTimeout")),
        )
    }

    @Test
    fun onCloudTheRefusalListsGlobalAndConnectorNames() {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse("socketTimeout=5", setOf("b"), CLOUD, setOf("a"))
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: a, b.",
            error.message,
        )
    }

    @Test
    fun offCloudEveryNameIsAccepted() {
        assertEquals(
            mapOf("loginTimeout" to "5", SECRET_NAME to "x", "user" to "y", "a:b" to "1"),
            JdbcUrlParams.parse(
                "loginTimeout=5&$SECRET_NAME=x&user=y&a:b=1",
                allowed = setOf("loginTimeout"),
                featureFlags = OSS,
            ),
        )
        assertEquals(
            mapOf(SECRET_NAME to "x"),
            JdbcUrlParams.parse("$SECRET_NAME=x", allowed = emptySet(), featureFlags = OSS),
        )
    }

    @Test
    fun noMessageContainsTheValue() {
        val messages =
            listOf<() -> Unit>(
                    { JdbcUrlParams.parse("$SECRET_NAME=$SECRET_VALUE", setOf("a"), CLOUD) },
                    { JdbcUrlParams.parse("$SECRET_NAME=$SECRET_VALUE", emptySet(), CLOUD) },
                    { JdbcUrlParams.parse(SECRET_NAME, setOf(SECRET_NAME), CLOUD) },
                    {
                        JdbcUrlParams.parse(
                            "$SECRET_NAME=$SECRET_VALUE%zz",
                            setOf(SECRET_NAME),
                            CLOUD,
                        )
                    },
                )
                .map { assertThrows<ConfigErrorException> { it() }.message!! }
        messages.forEach {
            assertFalse(it.contains(SECRET_VALUE))
            assertFalse(it.contains(SECRET_NAME))
        }
    }

    companion object {
        private const val SECRET_NAME = "notAllowedName"
        private const val SECRET_VALUE = "valueThatMustNotBeEchoed"
        private val CLOUD: Set<FeatureFlag> = setOf(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT)
        private val OSS: Set<FeatureFlag> = emptySet()

        private fun flags(cloud: Boolean): Set<FeatureFlag> = if (cloud) CLOUD else OSS
    }
}
