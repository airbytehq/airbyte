/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import com.fasterxml.jackson.annotation.JsonAnySetter
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.ConfigurationSpecification
import io.airbyte.cdk.command.ConfigurationSpecificationSupplier
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * A specification as a source writes it: the keys that it does not declare are kept by a
 * `@JsonAnySetter`, and the source passes them to [SshConnectionOptions.fromAdditionalProperties].
 * It is no bean, so no other test of this module sees it.
 */
class KeepAliveTestSpecification : ConfigurationSpecification() {
    @JsonProperty("host") var host: String = "localhost"

    @JsonIgnore val additionalPropertiesMap = mutableMapOf<String, Any>()

    @JsonAnySetter
    fun setAdditionalProperty(name: String, value: Any) {
        additionalPropertiesMap[name] = value
    }
}

/** The additional properties of a configuration JSON, parsed as the connector parses it. */
internal fun additionalPropertiesOf(configJson: String): Map<String, Any> =
    ConfigurationSpecificationSupplier(KeepAliveTestSpecification(), configJson)
        .get()
        .additionalPropertiesMap

/**
 * [SshConnectionOptions.fromAdditionalProperties]: which values of the keep-alive keys of a
 * configuration are taken and which are refused. Every configuration here is JSON text that goes
 * through [ConfigurationSpecificationSupplier], as the configuration of a connector does; the
 * number types that Jackson makes of it are asserted, not assumed.
 */
class SshConnectionOptionsTest {
    private val keys: List<String> =
        listOf(
            SshConnectionOptions.SESSION_HEARTBEAT_INTERVAL_KEY,
            SshConnectionOptions.GLOBAL_HEARTBEAT_INTERVAL_KEY,
            SshConnectionOptions.IDLE_TIMEOUT_KEY,
        )

    /** The options of a configuration that has [jsonValue] for [key] and nothing else. */
    private fun parse(key: String, jsonValue: String): SshConnectionOptions =
        SshConnectionOptions.fromAdditionalProperties(
            additionalPropertiesOf("""{"host":"db.internal","$key":$jsonValue}"""),
        )

    private fun SshConnectionOptions.valueOf(key: String) =
        when (key) {
            SshConnectionOptions.SESSION_HEARTBEAT_INTERVAL_KEY -> sessionHeartbeatInterval
            SshConnectionOptions.GLOBAL_HEARTBEAT_INTERVAL_KEY -> globalHeartbeatInterval
            else -> idleTimeout
        }

    private fun refused(key: String, value: Any): String =
        assertThrows(ConfigErrorException::class.java) {
                SshConnectionOptions.fromAdditionalProperties(mapOf(key to value))
            }
            .message!!

    private fun message(key: String, found: String): String =
        "The SSH tunnel setting '$key' must be a whole number of milliseconds from 0 to " +
            "31536000000 (365 days), written as a number without quotes; " +
            "the configuration has $found."

    @Test
    fun `the keys, the unit and the defaults`() {
        assertEquals(
            listOf("session_heartbeat_interval", "global_heartbeat_interval", "idle_timeout"),
            keys,
        )
        assertEquals(365.days.inWholeMilliseconds, SshConnectionOptions.MAX_MILLIS)
        assertEquals(SshConnectionOptions(1.seconds, 2.seconds, ZERO), SshConnectionOptions.DEFAULT)
        assertEquals(
            SshConnectionOptions.DEFAULT,
            SshConnectionOptions.fromAdditionalProperties(emptyMap()),
        )
        // Other keys that the specification does not declare are not looked at.
        assertEquals(
            SshConnectionOptions.DEFAULT,
            SshConnectionOptions.fromAdditionalProperties(
                additionalPropertiesOf(
                    """{"host":"db.internal","unknown_key":"bar","ssh_connection_options":{}}""",
                ),
            ),
        )
    }

    @Test
    fun `a configuration overrides each setting on its own`() {
        val all: Map<String, Any> =
            additionalPropertiesOf(
                """
                {"host": "db.internal",
                 "session_heartbeat_interval": 5000,
                 "global_heartbeat_interval": 7000,
                 "idle_timeout": 600000}
                """,
            )
        assertEquals(
            SshConnectionOptions(5.seconds, 7.seconds, 10.minutes),
            SshConnectionOptions.fromAdditionalProperties(all),
        )
        for (key in keys) {
            val options: SshConnectionOptions = parse(key, "1500")
            for (other in keys) {
                val expected =
                    if (other == key) 1500.milliseconds
                    else SshConnectionOptions.DEFAULT.valueOf(other)
                assertEquals(expected, options.valueOf(other), "$other with $key set")
            }
        }
    }

    @Test
    fun `a JSON number of any size and notation is taken`() {
        // JSON text, the type that Jackson makes of it, and the milliseconds.
        val cases: List<Triple<String, Class<*>, Long>> =
            listOf(
                Triple("0", Int::class.javaObjectType, 0L),
                Triple("1", Int::class.javaObjectType, 1L),
                Triple("5000", Int::class.javaObjectType, 5_000L),
                Triple("2147483647", Int::class.javaObjectType, Int.MAX_VALUE.toLong()),
                Triple("2147483648", Long::class.javaObjectType, 2_147_483_648L),
                Triple("3000000000", Long::class.javaObjectType, 3_000_000_000L),
                Triple("31536000000", Long::class.javaObjectType, SshConnectionOptions.MAX_MILLIS),
                Triple("5000.0", BigDecimal::class.java, 5_000L),
                Triple("5e3", BigDecimal::class.java, 5_000L),
                Triple("0.0", BigDecimal::class.java, 0L),
                Triple("-0", Int::class.javaObjectType, 0L),
            )
        for (key in keys) {
            for ((json, type, millis) in cases) {
                val parsed: Any? = additionalPropertiesOf("""{"$key":$json}""")[key]
                assertInstanceOf(type, parsed, "$key: $json")
                assertEquals(millis.milliseconds, parse(key, json).valueOf(key), "$key: $json")
            }
        }
    }

    @Test
    fun `a number type that only code can pass is taken`() {
        val fiveSeconds: List<Number> =
            listOf(
                5000.toShort(),
                5000,
                5000L,
                5000f,
                5000.0,
                BigInteger.valueOf(5000),
                BigDecimal("5000"),
                BigDecimal("5000.000"),
                BigDecimal("5E+3"),
                AtomicLong(5000),
            )
        for (key in keys) {
            for (value in fiveSeconds) {
                val options = SshConnectionOptions.fromAdditionalProperties(mapOf(key to value))
                assertEquals(5.seconds, options.valueOf(key), "$key: ${value.javaClass}")
            }
            val options = SshConnectionOptions.fromAdditionalProperties(mapOf(key to 100.toByte()))
            assertEquals(100.milliseconds, options.valueOf(key))
        }
    }

    @Test
    fun `a negative, too large or fractional JSON number is a config error that names the key`() {
        // JSON text and how the message shows it.
        val cases: List<Pair<String, String>> =
            listOf(
                "-1" to "-1",
                "-5000" to "-5000",
                "-3000000000" to "-3000000000",
                "31536000001" to "31536000001",
                "9223372036854775807" to "9223372036854775807",
                "99999999999999999999" to "99999999999999999999",
                "5000.5" to "5000.5",
                "0.001" to "0.001",
                "-0.5" to "-0.5",
                "1e400" to "1E+400",
                "1e-400" to "1E-400",
                "1e1000000000" to "1E+1000000000",
                "1${"0".repeat(40)}" to "a longer number",
            )
        for (key in keys) {
            for ((json, shown) in cases) {
                val e: ConfigErrorException =
                    assertThrows(ConfigErrorException::class.java, { parse(key, json) }) {
                        "$key: $json"
                    }
                assertEquals(message(key, shown), e.message, "$key: $json")
            }
        }
    }

    @Test
    fun `a value that is no JSON number is a config error that names the key`() {
        // JSON text and what the message calls it; the text itself is not repeated.
        val cases: List<Pair<String, String>> =
            listOf(
                "\"5000\"" to "text",
                "\"3000000000\"" to "text",
                "\"5s\"" to "text",
                "\"\"" to "text",
                "true" to "true or false",
                "false" to "true or false",
                "{}" to "an object",
                "{\"millis\":5000}" to "an object",
                "[5000]" to "a list",
            )
        for (key in keys) {
            for ((json, found) in cases) {
                val e: ConfigErrorException =
                    assertThrows(ConfigErrorException::class.java, { parse(key, json) }) {
                        "$key: $json"
                    }
                assertEquals(message(key, found), e.message, "$key: $json")
            }
        }
    }

    @Test
    fun `a number that is none, and a value of another type, are config errors`() {
        for (key in keys) {
            assertEquals(message(key, "NaN"), refused(key, Double.NaN))
            assertEquals(message(key, "Infinity"), refused(key, Double.POSITIVE_INFINITY))
            assertEquals(message(key, "-Infinity"), refused(key, Float.NEGATIVE_INFINITY))
            assertEquals(message(key, "-1"), refused(key, BigInteger.ONE.negate()))
            assertEquals(message(key, "5000.5"), refused(key, 5000.5))
            assertEquals(message(key, "a list"), refused(key, arrayOf(5000)))
            assertEquals(message(key, "a value that is not a number"), refused(key, 'x'))
        }
    }

    @Test
    fun `one refused key refuses the configuration, whatever the other keys are`() {
        val e: ConfigErrorException =
            assertThrows(ConfigErrorException::class.java) {
                SshConnectionOptions.fromAdditionalProperties(
                    additionalPropertiesOf(
                        """{"session_heartbeat_interval":5000,"idle_timeout":"600000"}""",
                    ),
                )
            }
        assertEquals(message("idle_timeout", "text"), e.message)
    }
}
