/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mysql

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.check.CloudHostCheck
import java.net.InetAddress
import java.net.UnknownHostException

private const val HOSTNAME_LABEL = "[A-Za-z0-9_]([A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?"
private const val HOSTNAME_MAX_LENGTH = 253
private val hostname = Regex("$HOSTNAME_LABEL(\\.$HOSTNAME_LABEL)*")
private val ipv6AddressCharacters = Regex("[0-9A-Fa-f:.]+")

/**
 * Rejects a Host value that is not one hostname or one IP address.
 *
 * The driver reads more than a name from the host part of the JDBC URL: a list of hosts, an address
 * with a port, and connection properties. The Host field accepts only:
 * - a hostname: labels of letters, digits, hyphens and underscores, separated by dots
 * - an IPv4 address
 * - an IPv6 address, with or without square brackets
 */
internal fun rejectUnsupportedHost(host: String) {
    if (host.length <= HOSTNAME_MAX_LENGTH && hostname.matches(host)) {
        return
    }
    if (isIpv6Address(host.removeSurrounding("[", "]"))) {
        return
    }
    throw ConfigErrorException(CloudHostCheck.HOST_SYNTAX_MESSAGE)
}

private fun isIpv6Address(text: String): Boolean {
    // With these characters only, getByName parses an address literal and does no name lookup.
    if (!text.contains(':') || !ipv6AddressCharacters.matches(text)) {
        return false
    }
    return try {
        InetAddress.getByName(text)
        true
    } catch (e: UnknownHostException) {
        false
    }
}
