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
    fun withoutListsEveryNameIsParsedAsBefore() {
        assertEquals(
            mapOf("loginTimeout" to "5", "anyName" to "a=b c", "applicationName" to "x"),
            JdbcUrlParams.parse(" loginTimeout=5&& anyName = a%3Db%20c &applicationName=x& "),
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "  ", "&", " & "])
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

    @ParameterizedTest
    @ValueSource(strings = ["loginTimeout", "=5", " =5"])
    fun aPairThatIsNotNameAndValueIsSkipped(pair: String) {
        assertEquals(
            mapOf("applicationName" to "x"),
            JdbcUrlParams.parse("$pair&applicationName=x"),
        )
    }

    @Test
    fun anEmptyValueIsKept() {
        assertEquals(mapOf("loginTimeout" to ""), JdbcUrlParams.parse("loginTimeout="))
    }

    @Test
    fun invalidUrlEncodingIsAConfigErrorWithoutTheValue() {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse("password=$SECRET_VALUE%zz")
            }
        assertFalse(error.message!!.contains(SECRET_VALUE))
    }

    @Test
    fun allowedNamesAreReturnedInTheConnectorsSpelling() {
        assertEquals(
            mapOf("loginTimeout" to "100", "applicationName" to "x"),
            JdbcUrlParams.parse(
                "LOGINTIMEOUT=5&applicationname=x&loginTimeout=100",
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
    fun aDeniedNameIsRefusedInAnySpelling(name: String) {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse(
                    "loginTimeout=5&$name=$SECRET_VALUE",
                    denied = setOf(SECRET_NAME),
                )
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept.",
            error.message,
        )
    }

    @Test
    fun aDenyListAcceptsEveryOtherName() {
        assertEquals(
            mapOf("loginTimeout" to "5", "anyName" to "x"),
            JdbcUrlParams.parse("loginTimeout=5&anyName=x", denied = setOf(SECRET_NAME)),
        )
    }

    @Test
    fun aDeniedNameIsRefusedEvenWhenAllowed() {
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

    @ParameterizedTest
    @ValueSource(strings = ["user=other", "USER=other", "Password=other"])
    fun aReservedNameIsRefused(jdbcUrlParams: String) {
        assertThrows<ConfigErrorException> {
            JdbcUrlParams.parse(jdbcUrlParams, reserved = setOf("user", "password"))
        }
    }

    @Test
    fun aReservedNameIsRefusedEvenWhenAllowed() {
        val error =
            assertThrows<ConfigErrorException> {
                JdbcUrlParams.parse(
                    "user=other",
                    allowed = setOf("user", "loginTimeout"),
                    reserved = setOf("user"),
                )
            }
        assertEquals(
            "JDBC URL parameters contain a name that this connector does not accept. " +
                "Accepted names: loginTimeout.",
            error.message,
        )
    }

    @Test
    fun noMessageContainsTheValue() {
        val messages =
            listOf(
                    { JdbcUrlParams.parse("$SECRET_NAME=$SECRET_VALUE", allowed = setOf("a")) },
                    {
                        JdbcUrlParams.parse(
                            "$SECRET_NAME=$SECRET_VALUE",
                            denied = setOf(SECRET_NAME),
                        )
                    },
                    {
                        JdbcUrlParams.parse(
                            "$SECRET_NAME=$SECRET_VALUE",
                            reserved = setOf(SECRET_NAME),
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
    }
}
