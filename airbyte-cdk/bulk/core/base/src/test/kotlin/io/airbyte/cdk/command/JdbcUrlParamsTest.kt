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

    @Test
    fun theUniversalDenyListIsLoaded() {
        assertEquals(
            setOf(
                "user",
                "password",
                "socketFactory",
                "sslfactory",
            ),
            JdbcUrlParams.universalDenied,
        )
    }

    @Test
    fun namesAreReturnedAsSpelledAndValuesAreDecoded() {
        assertEquals(
            mapOf("LoginTimeout" to "5", "any.Name_1-x" to "a=b&c %", "app" to "x", "pad" to " y "),
            JdbcUrlParams.parse(
                "LoginTimeout=5& any.Name_1-x =a%3Db%26c%20%25&app= x &pad=%20y%20&",
            ),
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "  ", "&"])
    fun anEmptyValueGivesNoProperties(jdbcUrlParams: String) {
        assertEquals(emptyMap<String, String>(), JdbcUrlParams.parse(jdbcUrlParams))
        assertEquals(
            emptyMap<String, String>(),
            JdbcUrlParams.parse(jdbcUrlParams, allowed = emptySet()),
        )
    }

    @Test
    fun aNullValueGivesNoProperties() {
        assertEquals(emptyMap<String, String>(), JdbcUrlParams.parse(null))
    }

    @Test
    fun aValueMayBeEmpty() {
        assertEquals(
            mapOf("loginTimeout" to "", "applicationName" to ""),
            JdbcUrlParams.parse("loginTimeout=&applicationName= "),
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
            JdbcUrlParams.parse("options=-c search_path=myschema&loginTimeout=5=&a=b=c;d=e"),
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
    fun aPairThatIsNotNameAndValueIsRefused(jdbcUrlParams: String) {
        val error = assertThrows<ConfigErrorException> { JdbcUrlParams.parse(jdbcUrlParams) }
        assertEquals(
            "JDBC URL parameters must be 'name=value' pairs separated by '&'.",
            error.message,
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["uſer=x", "Key=x", "login Timeout=5", "a:b=1", "a%3Db=1"])
    fun aNameWithOtherCharactersIsRefused(jdbcUrlParams: String) {
        val error = assertThrows<ConfigErrorException> { JdbcUrlParams.parse(jdbcUrlParams) }
        assertEquals(
            "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_' and '-'.",
            error.message,
        )
    }

    @Test
    fun invalidUrlEncodingIsRefusedWithoutTheValue() {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse("loginTimeout=$SECRET_VALUE%zz")
            }
        assertEquals(
            "A JDBC URL parameter value is not valid URL encoding. Write '%' as '%25'.",
            error.message,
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
                " user ",
            ],
    )
    fun aUniversallyDeniedNameIsRefused(name: String) {
        val error =
            assertThrows<ConfigErrorException> { JdbcUrlParams.parse("loginTimeout=5&$name=x") }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept.",
            error.message,
        )
    }

    @Test
    fun aUniversallyDeniedNameIsRefusedEvenWhenAllowed() {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse("user=x", allowed = setOf("loginTimeout", "user"))
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: loginTimeout.",
            error.message,
        )
    }

    @Test
    fun allowedNamesMatchInAnySpellingAndAreReturnedAsSpelled() {
        assertEquals(
            mapOf("LOGINTIMEOUT" to "5", "applicationname" to "x"),
            JdbcUrlParams.parse(
                "LOGINTIMEOUT=5&applicationname=x",
                allowed = setOf("loginTimeout", "applicationName"),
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
            ],
    )
    fun aNameOutsideTheAllowedNamesIsRefused(jdbcUrlParams: String) {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse(jdbcUrlParams, allowed = setOf("loginTimeout", "Abc"))
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: Abc, loginTimeout.",
            error.message,
        )
    }

    @Test
    fun anEmptyAllowedListRefusesEveryName() {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse("loginTimeout=5", allowed = emptySet())
            }
        assertEquals("This connector does not accept JDBC URL parameters.", error.message)
    }

    @ParameterizedTest
    @ValueSource(strings = [SECRET_NAME, "NOTALLOWEDNAME", " notallowedname "])
    fun aConnectorDeniedNameIsRefusedInAnySpelling(name: String) {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse("loginTimeout=5&$name=x", denied = setOf(SECRET_NAME))
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept.",
            error.message,
        )
    }

    @Test
    fun aConnectorDenyListAcceptsEveryOtherName() {
        assertEquals(
            mapOf("loginTimeout" to "5", "anyName" to "x"),
            JdbcUrlParams.parse("loginTimeout=5&anyName=x", denied = setOf(SECRET_NAME)),
        )
    }

    @Test
    fun aConnectorDeniedNameIsRefusedEvenWhenAllowed() {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse(
                    "$SECRET_NAME=x",
                    allowed = setOf("loginTimeout", SECRET_NAME),
                    denied = setOf(SECRET_NAME),
                )
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: loginTimeout.",
            error.message,
        )
    }

    @Test
    fun aRepeatedNameKeepsTheLastValue() {
        assertEquals(
            mapOf("loginTimeout" to "100"),
            JdbcUrlParams.parse("loginTimeout=5&loginTimeout=100"),
        )
    }

    @Test
    fun noMessageContainsTheValue() {
        val messages =
            listOf<() -> Unit>(
                    { JdbcUrlParams.parse("$SECRET_NAME=$SECRET_VALUE", allowed = setOf("a")) },
                    {
                        JdbcUrlParams.parse(
                            "$SECRET_NAME=$SECRET_VALUE",
                            denied = setOf(SECRET_NAME),
                        )
                    },
                    { JdbcUrlParams.parse(SECRET_NAME) },
                    { JdbcUrlParams.parse("$SECRET_NAME=$SECRET_VALUE%zz") },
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
    }
}
