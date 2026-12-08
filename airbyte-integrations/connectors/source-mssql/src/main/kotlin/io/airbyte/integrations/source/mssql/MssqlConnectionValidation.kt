/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import com.google.common.net.InetAddresses
import io.airbyte.cdk.ConfigErrorException

internal object MssqlConnectionValidation {
    private val unsupportedParameters =
        setOf(
            "authentication",
            "socketfactoryclass",
            "trustmanagerclass",
            "accesstokencallbackclass",
        )
    private val hostnameLabel = "[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?".toRegex()

    fun host(value: String): String {
        val host = value.trim()
        val address = host.removeSurrounding("[", "]")
        if (':' in address && '%' !in address && InetAddresses.isInetAddress(address)) {
            return address
        }
        if (':' !in host && InetAddresses.isInetAddress(host)) {
            return host
        }

        val name = host.removeSuffix(".")
        if (
            name.length in 1..253 &&
                !name.all { it in '0'..'9' || it == '.' } &&
                name.split('.').all { hostnameLabel.matches(it) }
        ) {
            return host
        }
        throw ConfigErrorException("Host must be one hostname, IPv4 address, or IPv6 address.")
    }

    fun database(value: String) {
        if (value.any { it in ";{}" || it.isISOControl() }) {
            throw ConfigErrorException(
                "Database must not contain JDBC URL delimiters or control characters.",
            )
        }
    }

    fun parameterName(value: String): String {
        val key = value.trim()
        if (unsupportedParameters.any { it.equals(key, ignoreCase = true) }) {
            throw ConfigErrorException("JDBC parameter '$key' is not supported.")
        }
        return key
    }
}
