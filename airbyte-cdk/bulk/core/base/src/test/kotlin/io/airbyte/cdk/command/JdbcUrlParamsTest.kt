/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.command

import io.airbyte.cdk.ConfigErrorException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class JdbcUrlParamsTest {

    private fun parse(
        jdbcUrlParams: String?,
        allowed: Set<String>,
        featureFlags: Set<FeatureFlag>,
        globalAllowed: Set<String> = JdbcUrlParams.GLOBAL_ALLOWED,
        enforcement: JdbcUrlParams.Enforcement = JdbcUrlParams.Enforcement.FAIL,
        warn: (String) -> Unit = { fail("unexpected warning") },
    ): Map<String, String> =
        JdbcUrlParams.parse(jdbcUrlParams, allowed, featureFlags, enforcement, globalAllowed, warn)

    // Parsing: the same on and off Airbyte Cloud.

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun namesAreReturnedAsSpelledAndValuesAreTrimmedAndDecoded(cloud: Boolean) {
        assertEquals(
            mapOf("LoginTimeout" to "5", "any.Name_1-x" to "a=b&c %", "app" to "x", "pad" to " y "),
            parse(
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
            parse(jdbcUrlParams, emptySet(), CLOUD),
        )
        assertEquals(
            emptyMap<String, String>(),
            parse(jdbcUrlParams, emptySet(), OSS),
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun oneLeadingQuestionMarkIsIgnored(cloud: Boolean) {
        assertEquals(
            mapOf("query_tag" to "nightly-sync", "TIMEZONE" to "UTC"),
            parse(
                " ?query_tag=nightly-sync&TIMEZONE=UTC",
                allowed = setOf("query_tag", "TIMEZONE"),
                featureFlags = flags(cloud),
            ),
        )
        assertEquals(emptyMap<String, String>(), parse("?", emptySet(), flags(cloud)))
    }

    @ParameterizedTest
    @ValueSource(strings = ["??query_tag=a", "TIMEZONE=UTC&?query_tag=a"])
    fun onCloudAQuestionMarkElsewhereIsPartOfTheName(jdbcUrlParams: String) {
        val error =
            assertThrows<ConfigErrorException> {
                parse(jdbcUrlParams, setOf("query_tag", "TIMEZONE"), CLOUD)
            }
        assertEquals(
            "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_', '-' and '\$'.",
            error.message,
        )
    }

    @Test
    fun aNullValueGivesNoProperties() {
        assertEquals(emptyMap<String, String>(), parse(null, emptySet(), CLOUD))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aValueMayBeEmpty(cloud: Boolean) {
        assertEquals(
            mapOf("loginTimeout" to "", "applicationName" to ""),
            parse(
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
            parse(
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
                    parse(jdbcUrlParams, setOf("loginTimeout"), featureFlags)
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
                parse(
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
            parse(
                "loginTimeout=5&loginTimeout=100",
                setOf("loginTimeout"),
                flags(cloud),
            ),
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aNameRepeatedWithDifferentCapitalizationIsRefused(cloud: Boolean) {
        for (enforcement in JdbcUrlParams.Enforcement.entries) {
            for (jdbcUrlParams in
                listOf(
                    "loginTimeout=5&LOGINTIMEOUT=100",
                    "loginTimeout=5&loginTimeout=6&LoginTimeout=7",
                )) {
                val error =
                    assertThrows<ConfigErrorException> {
                        parse(
                            jdbcUrlParams,
                            setOf("loginTimeout"),
                            flags(cloud),
                            enforcement = enforcement,
                        )
                    }
                assertEquals(
                    "JDBC URL parameters contain the same name more than once with different capitalization.",
                    error.message,
                )
            }
        }
    }

    // Allow list: enforced on Airbyte Cloud only.

    @Test
    fun allowedNamesMatchInAnySpellingAndAreReturnedAsSpelled() {
        assertEquals(
            mapOf("LOGINTIMEOUT" to "5", "applicationname" to "x"),
            parse(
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
                parse(jdbcUrlParams, setOf("loginTimeout", "Abc"), CLOUD)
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
                parse("loginTimeout=5", emptySet(), CLOUD)
            }
        assertEquals("This connector does not accept JDBC URL parameters.", error.message)
    }

    @ParameterizedTest
    @ValueSource(strings = ["uſer=x", "Key=x", "login Timeout=5", "a:b=1", "a%3Db=1"])
    fun onCloudANameWithOtherCharactersIsRefused(jdbcUrlParams: String) {
        val error =
            assertThrows<ConfigErrorException> {
                parse(jdbcUrlParams, setOf("user", "key", "a"), CLOUD)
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
            parse(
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
            parse(
                "LOGINTIMEOUT=5&applicationName=x",
                allowed = setOf("applicationName"),
                featureFlags = CLOUD,
                globalAllowed = setOf("loginTimeout"),
            ),
        )
        assertEquals(
            mapOf("loginTimeout" to "5"),
            parse("loginTimeout=5", emptySet(), CLOUD, setOf("loginTimeout")),
        )
    }

    @Test
    fun onCloudTheRefusalListsGlobalAndConnectorNames() {
        val error =
            assertThrows<ConfigErrorException> {
                parse("socketTimeout=5", setOf("b"), CLOUD, setOf("a"))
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
            parse(
                "loginTimeout=5&$SECRET_NAME=x&user=y&a:b=1",
                allowed = setOf("loginTimeout"),
                featureFlags = OSS,
            ),
        )
        assertEquals(
            mapOf(SECRET_NAME to "x"),
            parse("$SECRET_NAME=x", allowed = emptySet(), featureFlags = OSS),
        )
    }

    @Test
    fun onCloudWarnPassesNamesThatAreNotAcceptedAndWarnsOnce() {
        val warnings = mutableListOf<String>()
        assertEquals(
            mapOf("loginTimeout" to "5", SECRET_NAME to SECRET_VALUE, "uſer" to "x"),
            parse(
                "loginTimeout=5&$SECRET_NAME=$SECRET_VALUE&uſer=x",
                setOf("loginTimeout", "Abc"),
                CLOUD,
                enforcement = JdbcUrlParams.Enforcement.WARN,
                warn = { warnings.add(it) },
            ),
        )
        assertEquals(
            listOf(
                "JDBC URL parameters contain 2 name(s) that this connector does not accept on " +
                    "Airbyte Cloud. They are passed to the driver for now and will be refused in a " +
                    "future version. Accepted names: Abc, loginTimeout.",
            ),
            warnings,
        )
    }

    @Test
    fun onCloudWarnWithAnEmptyAllowedListSaysSo() {
        val warnings = mutableListOf<String>()
        parse(
            "loginTimeout=5",
            emptySet(),
            CLOUD,
            enforcement = JdbcUrlParams.Enforcement.WARN,
            warn = { warnings.add(it) },
        )
        assertEquals(
            listOf(
                "JDBC URL parameters contain 1 name(s) that this connector does not accept on " +
                    "Airbyte Cloud. They are passed to the driver for now and will be refused in a " +
                    "future version. This connector does not accept JDBC URL parameters.",
            ),
            warnings,
        )
    }

    @Test
    fun warnDoesNotWarnForAcceptedNamesOrOffCloud() {
        assertEquals(
            mapOf("LOGINTIMEOUT" to "5"),
            parse(
                "LOGINTIMEOUT=5",
                setOf("loginTimeout"),
                CLOUD,
                enforcement = JdbcUrlParams.Enforcement.WARN,
            ),
        )
        assertEquals(
            mapOf(SECRET_NAME to "x"),
            parse("$SECRET_NAME=x", emptySet(), OSS, enforcement = JdbcUrlParams.Enforcement.WARN),
        )
    }

    @Test
    fun warnStillRefusesMalformedPairs() {
        val error =
            assertThrows<ConfigErrorException> {
                parse(
                    "loginTimeout",
                    emptySet(),
                    CLOUD,
                    enforcement = JdbcUrlParams.Enforcement.WARN,
                )
            }
        assertEquals(
            "JDBC URL parameters must be 'name=value' pairs separated by '&'.",
            error.message,
        )
    }

    @Test
    fun thePublicParseTakesAnEnforcement() {
        assertEquals(
            mapOf(SECRET_NAME to "x"),
            JdbcUrlParams.parse(
                "$SECRET_NAME=x",
                setOf("loginTimeout"),
                CLOUD,
                JdbcUrlParams.Enforcement.WARN,
            ),
        )
        assertThrows<ConfigErrorException> {
            JdbcUrlParams.parse(
                "$SECRET_NAME=x",
                setOf("loginTimeout"),
                CLOUD,
                JdbcUrlParams.Enforcement.FAIL,
            )
        }
    }

    @Test
    fun noMessageContainsTheValue() {
        val messages =
            listOf<() -> Unit>(
                    { parse("$SECRET_NAME=$SECRET_VALUE", setOf("a"), CLOUD) },
                    { parse("$SECRET_NAME=$SECRET_VALUE", emptySet(), CLOUD) },
                    { parse(SECRET_NAME, setOf(SECRET_NAME), CLOUD) },
                    {
                        parse(
                            "$SECRET_NAME=$SECRET_VALUE%zz",
                            setOf(SECRET_NAME),
                            CLOUD,
                        )
                    },
                    {
                        parse(
                            "$SECRET_NAME=$SECRET_VALUE&${SECRET_NAME.uppercase()}=$SECRET_VALUE",
                            emptySet(),
                            OSS,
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
