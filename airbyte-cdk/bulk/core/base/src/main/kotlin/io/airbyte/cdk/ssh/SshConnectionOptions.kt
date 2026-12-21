/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.github.oshai.kotlinlogging.KotlinLogging
import java.math.BigDecimal
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val log = KotlinLogging.logger {}

/**
 * Keep-alive settings of the SSH tunnel client. These can be passed in the connector configuration
 * as additional parameters, see [fromAdditionalProperties].
 */
data class SshConnectionOptions(
    val sessionHeartbeatInterval: Duration,
    val globalHeartbeatInterval: Duration,
    val idleTimeout: Duration,
) {
    companion object {
        /** Milliseconds between two session heartbeats (`SSH_MSG_IGNORE`); 0 sends none. */
        const val SESSION_HEARTBEAT_INTERVAL_KEY = "session_heartbeat_interval"

        /**
         * Milliseconds between two global keep-alive requests; 0 sends none, and then a bastion
         * that stops answering without closing the connection is not noticed.
         */
        const val GLOBAL_HEARTBEAT_INTERVAL_KEY = "global_heartbeat_interval"

        /** Milliseconds without traffic after which the session is closed; 0 is no timeout. */
        const val IDLE_TIMEOUT_KEY = "idle_timeout"

        /** The largest value that a configuration may give to a key: 365 days. */
        const val MAX_MILLIS: Long = 365L * 24 * 60 * 60 * 1000

        /**
         * What a connector gets when it passes no options, and what a configuration without the
         * additional parameters gets: a session heartbeat every second, a global keep-alive request
         * every two seconds, and no idle timeout.
         */
        val DEFAULT: SshConnectionOptions = SshConnectionOptions(1.seconds, 2.seconds, ZERO)

        /**
         * Below this, a value that is not 0 is taken and a warning says that the unit is
         * milliseconds: `5` is more likely meant as 5 seconds than as 200 keep-alives a second.
         */
        const val SMALL_MILLIS: Long = 100

        /**
         * What a value that is not valid does in [fromAdditionalProperties]. A configuration that
         * is saved with such a value worked before the values were checked, so this version warns;
         * [SshInvalidKeepAliveValue.REFUSE] here is all that a later version needs to refuse it.
         */
        internal val INVALID_VALUE: SshInvalidKeepAliveValue =
            SshInvalidKeepAliveValue.WARN_AND_USE_DEFAULT

        /**
         * Reads the keep-alive settings from the keys of a configuration that its specification
         * does not declare: [SESSION_HEARTBEAT_INTERVAL_KEY], [GLOBAL_HEARTBEAT_INTERVAL_KEY] and
         * [IDLE_TIMEOUT_KEY], at the top level of the configuration. A key that is absent keeps its
         * value of [DEFAULT].
         *
         * A value is a whole number of milliseconds from 0 to [MAX_MILLIS], of any number type: a
         * configuration is parsed by Jackson, which makes an `Int`, a `Long`, a `BigInteger` or a
         * `BigDecimal` of a JSON number, by its size and notation. `5000`, `5000.0` and `5e3` are
         * the same value.
         *
         * Any other value (text in quotes included, a negative number, a number with a fraction, a
         * larger number) is ignored: the key keeps its value of [DEFAULT], and one warning per key
         * says so and that a later version will refuse the value. A value from 1 to below
         * [SMALL_MILLIS] is taken, with a warning. Settings other than [DEFAULT] are logged.
         */
        fun fromAdditionalProperties(map: Map<String, Any>): SshConnectionOptions {
            val settings: SshKeepAliveSettings = readAdditionalProperties(map, INVALID_VALUE)
            for (warning in settings.warnings) {
                log.warn { warning }
            }
            val options: SshConnectionOptions = settings.options
            if (options != DEFAULT) {
                log.info {
                    "SSH keep-alive settings of the configuration: session heartbeat interval " +
                        "${options.sessionHeartbeatInterval}, global heartbeat interval " +
                        "${options.globalHeartbeatInterval}, idle timeout ${options.idleTimeout}."
                }
            }
            return options
        }

        /**
         * The settings of [fromAdditionalProperties] and its warnings, in the order of the keys;
         * nothing is logged.
         *
         * @throws ConfigErrorException that names the key, for a value that is not valid when
         *   [invalidValue] is [SshInvalidKeepAliveValue.REFUSE]
         */
        internal fun readAdditionalProperties(
            map: Map<String, Any>,
            invalidValue: SshInvalidKeepAliveValue,
        ): SshKeepAliveSettings {
            val warnings = mutableListOf<String>()
            fun read(key: String, default: Duration): Duration {
                val value: Any = map[key] ?: return default
                val kind: String? = invalidKind(value)
                if (kind != null) {
                    when (invalidValue) {
                        SshInvalidKeepAliveValue.REFUSE ->
                            throw SshTunnelConfigErrorException(
                                "The SSH tunnel setting '$key' $MUST_BE; the configuration has $kind.",
                            )
                        SshInvalidKeepAliveValue.WARN_AND_USE_DEFAULT ->
                            warnings.add(
                                "The SSH tunnel setting '$key' is ignored and its default of " +
                                    "${default.inWholeMilliseconds} milliseconds is used: the " +
                                    "value $MUST_BE, and the configuration has $kind. A later " +
                                    "version will refuse such a value.",
                            )
                    }
                    return default
                }
                // Valid, so in range and without a fraction, whatever its number type is.
                val millis: Long = BigDecimal(value.toString()).longValueExact()
                if (millis in 1 until SMALL_MILLIS) {
                    warnings.add(
                        "The SSH tunnel setting '$key' is $millis, which is used. The unit is " +
                            "milliseconds: 1000 is one second.",
                    )
                }
                return millis.milliseconds
            }
            val options =
                SshConnectionOptions(
                    sessionHeartbeatInterval =
                        read(SESSION_HEARTBEAT_INTERVAL_KEY, DEFAULT.sessionHeartbeatInterval),
                    globalHeartbeatInterval =
                        read(GLOBAL_HEARTBEAT_INTERVAL_KEY, DEFAULT.globalHeartbeatInterval),
                    idleTimeout = read(IDLE_TIMEOUT_KEY, DEFAULT.idleTimeout),
                )
            return SshKeepAliveSettings(options, warnings)
        }

        /**
         * What kind of value [value] is when it is no whole number of milliseconds from 0 to
         * [MAX_MILLIS], and null when it is one. The value itself is never part of the answer: it
         * comes from the configuration and goes to the log.
         */
        private fun invalidKind(value: Any): String? {
            if (value !is Number) {
                return when (value) {
                    is CharSequence -> "text"
                    is Boolean -> "true or false"
                    is Map<*, *> -> "an object"
                    is Collection<*>,
                    is Array<*> -> "a list"
                    else -> NOT_A_NUMBER
                }
            }
            // The text of a number is the one form that every number type has, NaN included.
            val number: BigDecimal =
                try {
                    BigDecimal(value.toString())
                } catch (e: NumberFormatException) {
                    return NOT_A_NUMBER
                }
            // The range first: a number with a huge exponent is never written out.
            return when {
                number.signum() < 0 -> "a negative number"
                number > BigDecimal.valueOf(MAX_MILLIS) -> "a number that is too large"
                number.stripTrailingZeros().scale() > 0 -> "a number with a fraction"
                else -> null
            }
        }

        private const val NOT_A_NUMBER = "a value that is not a number"
        private const val MUST_BE =
            "must be a whole number of milliseconds from 0 to $MAX_MILLIS (365 days), written " +
                "as a number without quotes"
    }
}

/** What [SshConnectionOptions.fromAdditionalProperties] does with a value that is not valid. */
internal enum class SshInvalidKeepAliveValue {
    /** The key keeps its default and a warning is logged, once per key. */
    WARN_AND_USE_DEFAULT,

    /** A [ConfigErrorException] that names the key. */
    REFUSE,
}

/** The keep-alive settings of a configuration, with what there is to warn about. */
internal class SshKeepAliveSettings(
    val options: SshConnectionOptions,
    val warnings: List<String>,
)
