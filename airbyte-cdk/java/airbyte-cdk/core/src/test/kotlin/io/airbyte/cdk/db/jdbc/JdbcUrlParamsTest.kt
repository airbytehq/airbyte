/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.db.jdbc

import io.airbyte.commons.exceptions.ConfigErrorException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource

class JdbcUrlParamsTest {

    private fun parse(
        jdbcUrlParams: String?,
        allowedNames: Set<String>,
        checkAllowedNames: Boolean,
        globalAllowedNames: Set<String> = JdbcUrlParams.GLOBAL_ALLOWED,
        enforcement: JdbcUrlParams.Enforcement = JdbcUrlParams.Enforcement.FAIL,
        warn: (String) -> Unit = { fail("unexpected warning") },
    ): Map<String, String> =
        JdbcUrlParams.parse(
            jdbcUrlParams,
            allowedNames,
            checkAllowedNames,
            enforcement,
            globalAllowedNames,
            warn,
        )

    @Test
    fun allowedNamesMatchInAnyCaseAndAreReturnedAsSpelled() {
        assertEquals(
            mapOf("LOGINTIMEOUT" to "5", "applicationname" to "x"),
            parse(
                "LOGINTIMEOUT=5&applicationname=x&",
                setOf("loginTimeout", "ApplicationName"),
                ENFORCED,
            ),
        )
    }

    @Test
    fun spacesAroundANameAreRemovedAndTheValueIsKept() {
        assertEquals(
            mapOf("loginTimeout" to "5", "ApplicationName" to "a b "),
            parse(
                "loginTimeout=5& ApplicationName =a b ",
                setOf("loginTimeout", "ApplicationName"),
                ENFORCED,
            ),
        )
    }

    @Test
    fun aValueMayContainEqualsSigns() {
        assertEquals(
            mapOf(
                "options" to "-c search_path=myschema",
                "loginTimeout" to "5=",
                "a" to "b=c;d=e",
            ),
            parse(
                "options=-c search_path=myschema&loginTimeout=5=&a=b=c;d=e",
                setOf("options", "loginTimeout", "a"),
                ENFORCED,
            ),
        )
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = ["", "  "])
    fun aNullOrBlankValueGivesNoPairs(jdbcUrlParams: String?) {
        for (enforced in listOf(ENFORCED, NOT_ENFORCED)) {
            assertEquals(
                emptyMap<String, String>(),
                parse(jdbcUrlParams, emptySet(), enforced),
            )
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun onlyAnAmpersandSeparatesPairs(enforced: Boolean) {
        assertEquals(
            mapOf("a" to "1;b=2", "b" to "1.c=2|d=3*"),
            parse("a=1;b=2&b=1.c=2|d=3*", setOf("a", "b"), enforced),
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun oneLeadingQuestionMarkIsIgnored(enforced: Boolean) {
        assertEquals(
            mapOf("query_tag" to "nightly-sync", "TIMEZONE" to "UTC"),
            parse(
                " ?query_tag=nightly-sync&TIMEZONE=UTC",
                setOf("query_tag", "TIMEZONE"),
                enforced,
            ),
        )
    }

    @Test
    fun aRepeatedNameKeepsTheLastValue() {
        assertEquals(
            mapOf("loginTimeout" to "100"),
            parse("loginTimeout=5&loginTimeout=100", setOf("loginTimeout"), ENFORCED),
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "loginTimeout=5&LOGINTIMEOUT=100",
                "loginTimeout=5&loginTimeout=6&LoginTimeout=7",
            ],
    )
    fun aNameRepeatedWithDifferentCapitalizationIsRefusedWithOrWithoutEnforcement(
        jdbcUrlParams: String,
    ) {
        for (enforced in listOf(ENFORCED, NOT_ENFORCED)) {
            val error =
                assertThrows(ConfigErrorException::class.java) {
                    parse(jdbcUrlParams, setOf("loginTimeout"), enforced)
                }
            assertEquals(
                "JDBC URL parameters contain the same name more than once with different capitalization.",
                error.message,
            )
        }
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
    fun aPairThatIsNotNameAndValueIsRefusedWithOrWithoutEnforcement(jdbcUrlParams: String) {
        for (enforced in listOf(ENFORCED, NOT_ENFORCED)) {
            val error =
                assertThrows(ConfigErrorException::class.java) {
                    parse(jdbcUrlParams, setOf("loginTimeout"), enforced)
                }
            assertEquals(
                "JDBC URL parameters must be 'name=value' pairs separated by '&'.",
                error.message,
            )
        }
    }

    @Test
    fun anEmptyAllowedListRefusesEveryName() {
        val error =
            assertThrows(ConfigErrorException::class.java) {
                parse("$SECRET_NAME=$SECRET_VALUE", emptySet(), ENFORCED)
            }
        assertEquals("This connector does not accept JDBC URL parameters.", error.message)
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
    fun aNameOutsideTheAllowedNamesIsRefused(jdbcUrlParams: String) {
        val error =
            assertThrows(ConfigErrorException::class.java) {
                parse(
                    jdbcUrlParams,
                    setOf("loginTimeout", "ApplicationName"),
                    ENFORCED,
                )
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: ApplicationName, loginTimeout.",
            error.message,
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "uſer=x",
                "Key=x",
                "login Timeout=5",
                "a:b=1",
                "a/b=1",
                "??query_tag=a",
                "TIMEZONE=UTC&?query_tag=a",
            ],
    )
    fun aNameWithOtherCharactersIsRefused(jdbcUrlParams: String) {
        val error =
            assertThrows(ConfigErrorException::class.java) {
                parse(
                    jdbcUrlParams,
                    setOf("user", "key", "loginTimeout", "a", "query_tag", "TIMEZONE"),
                    ENFORCED,
                )
            }
        assertEquals(
            "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_', '-' and '\$'.",
            error.message,
        )
    }

    @Test
    fun aNameMayContainDollarSigns() {
        assertEquals(
            mapOf("oracle.jdbc.\$x" to "1", "A\$B" to "2"),
            parse(
                "oracle.jdbc.\$x=1&A\$B=2",
                setOf("oracle.jdbc.\$x", "a\$b"),
                ENFORCED,
            ),
        )
    }

    @Test
    fun withoutEnforcementEveryNameIsAccepted() {
        assertEquals(
            mapOf("loginTimeout" to "5", SECRET_NAME to "x", "user" to "y", "a:b" to "1"),
            parse(
                "loginTimeout=5&$SECRET_NAME=x&user=y&a:b=1",
                setOf("loginTimeout"),
                NOT_ENFORCED,
            ),
        )
        assertEquals(
            mapOf(SECRET_NAME to "x"),
            parse("$SECRET_NAME=x", emptySet(), NOT_ENFORCED),
        )
    }

    @Test
    fun theGlobalListIsEmpty() {
        assertEquals(emptySet<String>(), JdbcUrlParams.GLOBAL_ALLOWED)
    }

    @Test
    fun globalNamesAreAcceptedWithTheConnectorNames() {
        assertEquals(
            mapOf("LOGINTIMEOUT" to "5", "applicationName" to "x"),
            parse(
                "LOGINTIMEOUT=5&applicationName=x",
                setOf("applicationName"),
                ENFORCED,
                globalAllowedNames = setOf("loginTimeout"),
            ),
        )
        assertEquals(
            mapOf("loginTimeout" to "5"),
            parse(
                "loginTimeout=5",
                emptySet(),
                ENFORCED,
                globalAllowedNames = setOf("loginTimeout"),
            ),
        )
    }

    @Test
    fun theRefusalListsGlobalAndConnectorNames() {
        val error =
            assertThrows(ConfigErrorException::class.java) {
                parse(
                    "socketTimeout=5",
                    setOf("b"),
                    ENFORCED,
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
    fun withCheckingWarnPassesNamesThatAreNotAcceptedAndWarnsOnce() {
        val warnings = mutableListOf<String>()
        assertEquals(
            mapOf("loginTimeout" to "5", SECRET_NAME to SECRET_VALUE, "uſer" to "x"),
            parse(
                "loginTimeout=5&$SECRET_NAME=$SECRET_VALUE&uſer=x",
                setOf("loginTimeout", "ApplicationName"),
                ENFORCED,
                enforcement = JdbcUrlParams.Enforcement.WARN,
                warn = { warnings.add(it) },
            ),
        )
        assertEquals(
            listOf(
                "JDBC URL parameters contain 2 name(s) that this connector does not accept on " +
                    "Airbyte Cloud. They are passed to the driver for now and will be refused in a " +
                    "future version. Accepted names: ApplicationName, loginTimeout.",
            ),
            warnings,
        )
    }

    @Test
    fun withCheckingWarnAndAnEmptyAllowedListSaysSo() {
        val warnings = mutableListOf<String>()
        parse(
            "loginTimeout=5",
            emptySet(),
            ENFORCED,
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
    fun warnDoesNotWarnForAcceptedNamesOrWithoutChecking() {
        assertEquals(
            mapOf("LOGINTIMEOUT" to "5"),
            parse(
                "LOGINTIMEOUT=5",
                setOf("loginTimeout"),
                ENFORCED,
                enforcement = JdbcUrlParams.Enforcement.WARN,
            ),
        )
        assertEquals(
            mapOf(SECRET_NAME to "x"),
            parse(
                "$SECRET_NAME=x",
                emptySet(),
                NOT_ENFORCED,
                enforcement = JdbcUrlParams.Enforcement.WARN,
            ),
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["loginTimeout", "loginTimeout=5&LOGINTIMEOUT=6"])
    fun warnStillRefusesMalformedPairsAndCaseRepeats(jdbcUrlParams: String) {
        assertThrows(ConfigErrorException::class.java) {
            parse(
                jdbcUrlParams,
                setOf("loginTimeout"),
                ENFORCED,
                enforcement = JdbcUrlParams.Enforcement.WARN,
            )
        }
    }

    @Test
    fun thePublicParseTakesAnEnforcement() {
        assertEquals(
            mapOf(SECRET_NAME to "x"),
            JdbcUrlParams.parse(
                "$SECRET_NAME=x",
                setOf("loginTimeout"),
                ENFORCED,
                JdbcUrlParams.Enforcement.WARN,
            ),
        )
        assertThrows(ConfigErrorException::class.java) {
            JdbcUrlParams.parse(
                "$SECRET_NAME=x",
                setOf("loginTimeout"),
                ENFORCED,
                JdbcUrlParams.Enforcement.FAIL,
            )
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "$SECRET_NAME=$SECRET_VALUE",
                "loginTimeout=$SECRET_VALUE&$SECRET_NAME",
                "uſer=$SECRET_VALUE",
                "loginTimeout=$SECRET_VALUE&LOGINTIMEOUT=$SECRET_VALUE",
            ],
    )
    fun noMessageContainsTheValue(jdbcUrlParams: String) {
        val error =
            assertThrows(ConfigErrorException::class.java) {
                parse(jdbcUrlParams, setOf("loginTimeout"), ENFORCED)
            }
        assertFalse(error.message!!.contains(SECRET_VALUE))
        assertFalse(error.message!!.contains(SECRET_NAME))
    }

    companion object {
        private const val ENFORCED = true
        private const val NOT_ENFORCED = false
        private const val SECRET_NAME = "notAllowedName"
        private const val SECRET_VALUE = "valueThatMustNotBeEchoed"
    }
}
