/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.host

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.command.FeatureFlag
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Checks the value of a `Host` setting before any connection is attempted.
 *
 * On Airbyte Cloud ([FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT]) two mistakes get a message of their
 * own:
 * - a loopback or unspecified address (`localhost`, `127.x.x.x`, `::1`, `0.0.0.0`, `::`) without an
 *   SSH tunnel, which Airbyte Cloud cannot reach;
 * - a URL, credentials or a `host:port` pair in place of a bare host name.
 *
 * Without that feature flag every function returns without checking anything: a self-managed
 * deployment can run next to its database.
 *
 * Rules a caller must know:
 * - Nothing calls this object for the connector. A source and a destination call it the same way,
 *   before the first connection is opened, on every operation that connects.
 * - Pass the host as the user typed it, not an address that was resolved through a tunnel.
 * - A host name is never resolved and no connection is opened.
 * - [validateHostSyntax] is the syntax half alone, with a message of the caller's choosing, for a
 *   connector that has neither an SSH tunnel setting nor a `Port` setting.
 */
object CloudHostCheck {

    /** The message for a loopback or unspecified address without an SSH tunnel. */
    const val LOCAL_HOST_MESSAGE: String =
        "Airbyte Cloud cannot reach a database on your own machine. " +
            "Use a hostname reachable from the internet, or configure an SSH tunnel."

    /** The message for a host that carries more than a host name. */
    const val HOST_SYNTAX_MESSAGE: String =
        "Enter only the hostname in Host; put the port in the Port field."

    /**
     * Runs both checks. The syntax check comes first: the user corrects what is in the field before
     * anything else.
     *
     * @param host the host as the user typed it, not an address resolved through a tunnel.
     * @param tunnelled true when the configuration has an SSH tunnel.
     * @param featureFlags the active feature flags; the check runs only with
     *   [FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT].
     * @throws ConfigErrorException with [HOST_SYNTAX_MESSAGE] when [host] carries a scheme, a path,
     *   credentials or a port, or with [LOCAL_HOST_MESSAGE] when [host] is a loopback or
     *   unspecified address and [tunnelled] is false.
     */
    fun validate(
        host: String,
        tunnelled: Boolean,
        featureFlags: Set<FeatureFlag>,
    ) {
        if (FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT !in featureFlags) {
            return
        }
        validateHostSyntax(host, featureFlags)
        if (!tunnelled && isLoopbackOrUnspecified(host.trim())) {
            throw ConfigErrorException(LOCAL_HOST_MESSAGE)
        }
    }

    /**
     * The syntax half alone, with a message of the caller's choosing. It does not check for a
     * loopback or unspecified address.
     *
     * @param host the host as the user typed it.
     * @param featureFlags the active feature flags; the check runs only with
     *   [FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT].
     * @param message the text of the [ConfigErrorException]. [HOST_SYNTAX_MESSAGE] names a `Port`
     *   field; a connector without one passes its own text.
     * @throws ConfigErrorException with [message] when [host] carries a scheme, a path, credentials
     *   or a port.
     */
    fun validateHostSyntax(
        host: String,
        featureFlags: Set<FeatureFlag>,
        message: String = HOST_SYNTAX_MESSAGE,
    ) {
        if (FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT !in featureFlags) {
            return
        }
        if (hasExtraSyntax(host.trim())) {
            throw ConfigErrorException(message)
        }
    }

    /** True when [host] carries a scheme (`://`), a path (`/`), credentials (`@`) or a port. */
    internal fun hasExtraSyntax(host: String): Boolean =
        host.contains("://") || host.contains('/') || host.contains('@') || hasPortSuffix(host)

    private fun hasPortSuffix(host: String): Boolean =
        if (host.startsWith("[")) {
            // Bracketed IPv6 literal: a port can only follow the closing bracket.
            host.contains("]:")
        } else {
            // An unbracketed IPv6 literal has at least two colons, a host:port pair exactly one.
            host.count { it == ':' } == 1
        }

    /** True for `localhost`, any `127.x.x.x`, `0.0.0.0`, `::1` and `::`, bracketed or not. */
    internal fun isLoopbackOrUnspecified(host: String): Boolean {
        if (host.equals("localhost", ignoreCase = true)) {
            return true
        }
        val literal: String = host.removeSurrounding("[", "]")
        if (IPV4_LITERAL.matches(literal)) {
            return literal.startsWith("127.") || literal == "0.0.0.0"
        }
        if (!IPV6_LITERAL.matches(literal)) {
            // A host name: it is never resolved here.
            return false
        }
        // The pattern guarantees a leading hex digit or colon and at least one colon, so
        // InetAddress parses this as an IPv6 literal and performs no DNS lookup.
        val address: InetAddress =
            try {
                InetAddress.getByName(literal)
            } catch (_: UnknownHostException) {
                return false
            }
        return address.isLoopbackAddress || address.isAnyLocalAddress
    }

    private val IPV4_LITERAL = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val IPV6_LITERAL = Regex("""[0-9A-Fa-f:][0-9A-Fa-f.]*:[0-9A-Fa-f:.]*""")
}
