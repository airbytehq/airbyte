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
         * @throws ConfigErrorException that names the key, for a value that is no number (text in
         *   quotes included), has a fraction, is negative or is larger than [MAX_MILLIS]
         */
        fun fromAdditionalProperties(map: Map<String, Any>): SshConnectionOptions {
            val options =
                SshConnectionOptions(
                    sessionHeartbeatInterval =
                        map.millis(SESSION_HEARTBEAT_INTERVAL_KEY)
                            ?: DEFAULT.sessionHeartbeatInterval,
                    globalHeartbeatInterval =
                        map.millis(GLOBAL_HEARTBEAT_INTERVAL_KEY)
                            ?: DEFAULT.globalHeartbeatInterval,
                    idleTimeout = map.millis(IDLE_TIMEOUT_KEY) ?: DEFAULT.idleTimeout,
                )
            if (options != DEFAULT) {
                log.info {
                    "SSH keep-alive settings of the configuration: session heartbeat interval " +
                        "${options.sessionHeartbeatInterval}, global heartbeat interval " +
                        "${options.globalHeartbeatInterval}, idle timeout ${options.idleTimeout}."
                }
            }
            return options
        }

        /** The value of [key] as a duration; null when the key is absent. */
        private fun Map<String, Any>.millis(key: String): Duration? {
            val value: Any = this[key] ?: return null
            if (value !is Number) {
                val found: String =
                    when (value) {
                        is CharSequence -> "text"
                        is Boolean -> "true or false"
                        is Map<*, *> -> "an object"
                        is Collection<*>,
                        is Array<*> -> "a list"
                        else -> "a value that is not a number"
                    }
                throw invalid(key, found)
            }
            // The text of a number is the one form that every number type has, NaN included.
            val text: String = value.toString()
            val shown: String = if (text.length <= MAX_SHOWN_LENGTH) text else "a longer number"
            val number: BigDecimal =
                try {
                    BigDecimal(text)
                } catch (e: NumberFormatException) {
                    throw invalid(key, shown)
                }
            // The range first: a number with a huge exponent is refused, not written out.
            if (number.signum() < 0 || number > BigDecimal.valueOf(MAX_MILLIS)) {
                throw invalid(key, shown)
            }
            if (number.stripTrailingZeros().scale() > 0) {
                throw invalid(key, shown)
            }
            return number.longValueExact().milliseconds
        }

        private fun invalid(key: String, found: String) =
            ConfigErrorException(
                "The SSH tunnel setting '$key' must be a whole number of milliseconds from 0 to " +
                    "$MAX_MILLIS (365 days), written as a number without quotes; " +
                    "the configuration has $found.",
            )

        private const val MAX_SHOWN_LENGTH = 30
    }
}
