/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import com.fasterxml.jackson.annotation.JsonAnySetter
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.ConfigurationSpecification
import io.airbyte.cdk.command.ConfigurationSpecificationSupplier
import io.airbyte.cdk.ssh.SshTestFixture.LogCapture
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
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
 * configuration are taken, which are ignored with a warning, and what the same values do once they
 * are refused. Every configuration here is JSON text that goes through
 * [ConfigurationSpecificationSupplier], as the configuration of a connector does; the number types
 * that Jackson makes of it are asserted, not assumed.
 */
class SshConnectionOptionsTest {
    private val keys: List<String> =
        listOf(
            SshConnectionOptions.SESSION_HEARTBEAT_INTERVAL_KEY,
            SshConnectionOptions.GLOBAL_HEARTBEAT_INTERVAL_KEY,
            SshConnectionOptions.IDLE_TIMEOUT_KEY,
        )

    private val warn = SshInvalidKeepAliveValue.WARN_AND_USE_DEFAULT
    private val refuse = SshInvalidKeepAliveValue.REFUSE
    private val modes: List<SshInvalidKeepAliveValue> = listOf(warn, refuse)

    /** The settings of a configuration that has [jsonValue] for [key] and nothing else. */
    private fun read(
        key: String,
        jsonValue: String,
        mode: SshInvalidKeepAliveValue = warn,
    ): SshKeepAliveSettings =
        SshConnectionOptions.readAdditionalProperties(
            additionalPropertiesOf("""{"host":"db.internal","$key":$jsonValue}"""),
            mode,
        )

    private fun SshConnectionOptions.valueOf(key: String) =
        when (key) {
            SshConnectionOptions.SESSION_HEARTBEAT_INTERVAL_KEY -> sessionHeartbeatInterval
            SshConnectionOptions.GLOBAL_HEARTBEAT_INTERVAL_KEY -> globalHeartbeatInterval
            else -> idleTimeout
        }

    private val mustBe =
        "must be a whole number of milliseconds from 0 to 31536000000 (365 days), written as a " +
            "number without quotes"

    /** The warning for a value of [kind] that is ignored. */
    private fun ignored(key: String, kind: String): String {
        val default: Long = SshConnectionOptions.DEFAULT.valueOf(key).inWholeMilliseconds
        return "The SSH tunnel setting '$key' is ignored and its default of $default " +
            "milliseconds is used: the value $mustBe, and the configuration has $kind. " +
            "A later version will refuse such a value."
    }

    /** The message of the config error for a value of [kind] that is refused. */
    private fun refused(key: String, kind: String): String =
        "The SSH tunnel setting '$key' $mustBe; the configuration has $kind."

    private fun small(key: String, millis: Long): String =
        "The SSH tunnel setting '$key' is $millis, which is used. The unit is milliseconds: " +
            "1000 is one second."

    /** [value] is not valid for any key: ignored with one warning, or refused, by the mode. */
    private fun assertInvalid(value: Any, kind: String) {
        for (key in keys) {
            val settings = SshConnectionOptions.readAdditionalProperties(mapOf(key to value), warn)
            assertEquals(SshConnectionOptions.DEFAULT, settings.options, "$key: $kind")
            assertEquals(listOf(ignored(key, kind)), settings.warnings, "$key: $kind")
            val e: ConfigErrorException =
                assertThrows(
                    ConfigErrorException::class.java,
                    { SshConnectionOptions.readAdditionalProperties(mapOf(key to value), refuse) },
                    { "$key: $kind" },
                )
            assertEquals(refused(key, kind), e.message, "$key: $kind")
        }
    }

    /** The value that the configuration parser makes of [json], see [assertInvalid]. */
    private fun assertInvalidJson(json: String, kind: String) {
        val value: Any = additionalPropertiesOf("""{"host":"db.internal","key":$json}""")["key"]!!
        assertInvalid(value, kind)
    }

    @Test
    fun `the keys, the unit, the defaults and the mode`() {
        assertEquals(
            listOf("session_heartbeat_interval", "global_heartbeat_interval", "idle_timeout"),
            keys,
        )
        assertEquals(365.days.inWholeMilliseconds, SshConnectionOptions.MAX_MILLIS)
        assertEquals(100L, SshConnectionOptions.SMALL_MILLIS)
        assertEquals(SshConnectionOptions(1.seconds, 2.seconds, ZERO), SshConnectionOptions.DEFAULT)
        assertEquals(
            SshConnectionOptions.DEFAULT,
            SshConnectionOptions.fromAdditionalProperties(emptyMap()),
        )
        // A value that is not valid is not refused yet.
        assertEquals(warn, SshConnectionOptions.INVALID_VALUE)
        // Other keys that the specification does not declare are not looked at.
        for (mode in modes) {
            val settings =
                SshConnectionOptions.readAdditionalProperties(
                    additionalPropertiesOf(
                        """{"host":"db.internal","unknown_key":"bar","ssh_connection_options":{}}""",
                    ),
                    mode,
                )
            assertEquals(SshConnectionOptions.DEFAULT, settings.options)
            assertEquals(emptyList<String>(), settings.warnings)
        }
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
        for (mode in modes) {
            val settings = SshConnectionOptions.readAdditionalProperties(all, mode)
            assertEquals(SshConnectionOptions(5.seconds, 7.seconds, 10.minutes), settings.options)
            assertEquals(emptyList<String>(), settings.warnings)
            for (key in keys) {
                val options: SshConnectionOptions = read(key, "1500", mode).options
                for (other in keys) {
                    val expected =
                        if (other == key) 1500.milliseconds
                        else SshConnectionOptions.DEFAULT.valueOf(other)
                    assertEquals(expected, options.valueOf(other), "$other with $key set")
                }
            }
        }
    }

    @Test
    fun `a JSON number of any size and notation is taken`() {
        // JSON text, the type that Jackson makes of it, and the milliseconds.
        val cases: List<Triple<String, Class<*>, Long>> =
            listOf(
                Triple("0", Int::class.javaObjectType, 0L),
                Triple("100", Int::class.javaObjectType, 100L),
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
                for (mode in modes) {
                    val settings: SshKeepAliveSettings = read(key, json, mode)
                    assertEquals(millis.milliseconds, settings.options.valueOf(key), "$key: $json")
                    assertEquals(emptyList<String>(), settings.warnings, "$key: $json")
                }
                val options: SshConnectionOptions =
                    SshConnectionOptions.fromAdditionalProperties(
                        additionalPropertiesOf("""{"$key":$json}"""),
                    )
                assertEquals(millis.milliseconds, options.valueOf(key), "$key: $json")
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
            for (value in fiveSeconds + 100.toByte()) {
                val millis: Long = if (value is Byte) 100 else 5000
                for (mode in modes) {
                    val settings =
                        SshConnectionOptions.readAdditionalProperties(mapOf(key to value), mode)
                    assertEquals(
                        millis.milliseconds,
                        settings.options.valueOf(key),
                        "$key: ${value.javaClass}",
                    )
                    assertEquals(emptyList<String>(), settings.warnings)
                }
            }
        }
    }

    @Test
    fun `a negative, too large or fractional JSON number is ignored with a warning, or refused`() {
        // JSON text and what the warning and the config error call it.
        val cases: List<Pair<String, String>> =
            listOf(
                "-1" to "a negative number",
                "-5000" to "a negative number",
                "-3000000000" to "a negative number",
                "-0.5" to "a negative number",
                "-1e400" to "a negative number",
                "31536000001" to "a number that is too large",
                "9223372036854775807" to "a number that is too large",
                "99999999999999999999" to "a number that is too large",
                "1e400" to "a number that is too large",
                "1e1000000000" to "a number that is too large",
                "1${"0".repeat(40)}" to "a number that is too large",
                "5000.5" to "a number with a fraction",
                "0.001" to "a number with a fraction",
                "1e-400" to "a number with a fraction",
            )
        for ((json, kind) in cases) {
            assertInvalidJson(json, kind)
        }
    }

    @Test
    fun `a value that is no JSON number is ignored with a warning, or refused`() {
        // JSON text and what the warning and the config error call it.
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
        for ((json, kind) in cases) {
            assertInvalidJson(json, kind)
        }
    }

    @Test
    fun `text of the configuration is in no warning and in no config error`() {
        val text = "pasted-by-mistake"
        for (key in keys) {
            val warnings: List<String> = read(key, "\"$text\"").warnings
            assertEquals(listOf(ignored(key, "text")), warnings)
            assertFalse(warnings.single().contains(text))
            val e: ConfigErrorException =
                assertThrows(ConfigErrorException::class.java) { read(key, "\"$text\"", refuse) }
            assertFalse(e.message!!.contains(text))
            val nested: List<String> = read(key, """{"$text":["$text"]}""").warnings
            assertEquals(listOf(ignored(key, "an object")), nested)
        }
    }

    @Test
    fun `a number that is none, and a value of another type, are ignored or refused`() {
        assertInvalid(Double.NaN, "a value that is not a number")
        assertInvalid(Double.POSITIVE_INFINITY, "a value that is not a number")
        assertInvalid(Float.NEGATIVE_INFINITY, "a value that is not a number")
        assertInvalid('x', "a value that is not a number")
        assertInvalid(BigInteger.ONE.negate(), "a negative number")
        assertInvalid(Long.MIN_VALUE, "a negative number")
        assertInvalid(Long.MAX_VALUE, "a number that is too large")
        assertInvalid(5000.5, "a number with a fraction")
        assertInvalid(arrayOf(5000), "a list")
        assertInvalid(listOf(5000), "a list")
    }

    @Test
    fun `each key that is not valid has its warning and the other keys are taken`() {
        val mixed: Map<String, Any> =
            additionalPropertiesOf(
                """
                {"session_heartbeat_interval": 5000,
                 "global_heartbeat_interval": "7000",
                 "idle_timeout": 600000}
                """,
            )
        val settings = SshConnectionOptions.readAdditionalProperties(mixed, warn)
        assertEquals(SshConnectionOptions(5.seconds, 2.seconds, 10.minutes), settings.options)
        assertEquals(listOf(ignored("global_heartbeat_interval", "text")), settings.warnings)

        val none: Map<String, Any> =
            additionalPropertiesOf(
                """
                {"session_heartbeat_interval": -5000,
                 "global_heartbeat_interval": 7000.5,
                 "idle_timeout": true}
                """,
            )
        val defaults = SshConnectionOptions.readAdditionalProperties(none, warn)
        assertEquals(SshConnectionOptions.DEFAULT, defaults.options)
        assertEquals(
            listOf(
                ignored("session_heartbeat_interval", "a negative number"),
                ignored("global_heartbeat_interval", "a number with a fraction"),
                ignored("idle_timeout", "true or false"),
            ),
            defaults.warnings,
        )
        // The defaults are named in milliseconds.
        assertTrue(defaults.warnings[0].contains("its default of 1000 milliseconds is used"))
        assertTrue(defaults.warnings[1].contains("its default of 2000 milliseconds is used"))
        assertTrue(defaults.warnings[2].contains("its default of 0 milliseconds is used"))

        // Refused: the first key that is not valid, whatever the other keys are.
        val first: ConfigErrorException =
            assertThrows(ConfigErrorException::class.java) {
                SshConnectionOptions.readAdditionalProperties(none, refuse)
            }
        assertEquals(refused("session_heartbeat_interval", "a negative number"), first.message)
        val one: ConfigErrorException =
            assertThrows(ConfigErrorException::class.java) {
                SshConnectionOptions.readAdditionalProperties(mixed, refuse)
            }
        assertEquals(refused("global_heartbeat_interval", "text"), one.message)
    }

    @Test
    fun `a value from 1 to 99 is taken with a warning that the unit is milliseconds`() {
        for (mode in modes) {
            for (key in keys) {
                for (millis in listOf(1L, 5L, 30L, 99L)) {
                    val settings: SshKeepAliveSettings = read(key, "$millis", mode)
                    assertEquals(millis.milliseconds, settings.options.valueOf(key))
                    assertEquals(listOf(small(key, millis)), settings.warnings)
                }
                assertEquals(listOf(small(key, 5)), read(key, "5.0", mode).warnings)
                for (json in listOf("0", "0.0", "100", "101", "1000")) {
                    assertEquals(emptyList<String>(), read(key, json, mode).warnings, json)
                }
            }
            val all =
                SshConnectionOptions.readAdditionalProperties(
                    additionalPropertiesOf(
                        """
                        {"session_heartbeat_interval": 5,
                         "global_heartbeat_interval": 10,
                         "idle_timeout": 60}
                        """,
                    ),
                    mode,
                )
            assertEquals(
                SshConnectionOptions(5.milliseconds, 10.milliseconds, 60.milliseconds),
                all.options,
            )
            assertEquals(
                listOf(
                    small("session_heartbeat_interval", 5),
                    small("global_heartbeat_interval", 10),
                    small("idle_timeout", 60),
                ),
                all.warnings,
            )
        }
    }

    @Test
    fun `fromAdditionalProperties logs each warning once and the settings that are used`() {
        val map: Map<String, Any> =
            additionalPropertiesOf(
                """
                {"session_heartbeat_interval": "5000",
                 "global_heartbeat_interval": 50,
                 "idle_timeout": -1}
                """,
            )
        val ours = "The SSH tunnel setting '"
        LogCapture().use { logs ->
            val options: SshConnectionOptions = SshConnectionOptions.fromAdditionalProperties(map)
            // No config error: the value that is not valid keeps its default.
            assertEquals(SshConnectionOptions(1.seconds, 50.milliseconds, ZERO), options)
            assertEquals(
                listOf(
                    ignored("session_heartbeat_interval", "text"),
                    small("global_heartbeat_interval", 50),
                    ignored("idle_timeout", "a negative number"),
                ),
                logs.warnings().filter { it.startsWith(ours) },
            )
            assertEquals(
                listOf(
                    "SSH keep-alive settings of the configuration: session heartbeat interval " +
                        "1s, global heartbeat interval 50ms, idle timeout 0s.",
                ),
                logs.all().filter { it.startsWith("SSH keep-alive settings of the config") },
            )
        }
        // Nothing is logged for a configuration without the keys, or with the default values.
        LogCapture().use { logs ->
            SshConnectionOptions.fromAdditionalProperties(emptyMap())
            SshConnectionOptions.fromAdditionalProperties(
                additionalPropertiesOf(
                    """{"session_heartbeat_interval":1000,"global_heartbeat_interval":2000}""",
                ),
            )
            assertEquals(
                emptyList<String>(),
                logs.all().filter { it.startsWith(ours) || it.startsWith("SSH keep-alive") },
            )
        }
    }
}
