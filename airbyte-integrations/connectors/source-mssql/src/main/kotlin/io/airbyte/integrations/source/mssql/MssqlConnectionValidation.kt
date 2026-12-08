/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import com.google.common.net.InetAddresses
import com.microsoft.sqlserver.jdbc.SQLServerDriver
import io.airbyte.cdk.ConfigErrorException
import java.util.Properties

internal object MssqlConnectionValidation {
    private val unsupportedParameters =
        setOf(
            "authentication",
            "truststore",
            "truststorepassword",
            "servercertificate",
            "clientcertificate",
            "clientkey",
            "keystorelocation",
            "socketfactoryclass",
            "trustmanagerclass",
            "accesstokencallbackclass",
        )
    // Debezium also interprets the forwarded map, so driver-unknown keys are not pass-through
    // settings.
    private val supportedParameters =
        SQLServerDriver().getPropertyInfo("jdbc:sqlserver://", Properties()).map { it.name }
    private val parameterAliases =
        mapOf(
            "database" to "databaseName",
            "userName" to "user",
            "server" to "serverName",
            "domainName" to "domain",
            "port" to "portNumber",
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

    fun serverName(value: String, configuredHost: String) {
        val parameterHost = host(value)
        val matches =
            if (
                InetAddresses.isInetAddress(parameterHost) &&
                    InetAddresses.isInetAddress(configuredHost)
            ) {
                InetAddresses.forString(parameterHost) == InetAddresses.forString(configuredHost)
            } else {
                parameterHost
                    .removeSuffix(".")
                    .equals(configuredHost.removeSuffix("."), ignoreCase = true)
            }
        if (!matches) {
            throw ConfigErrorException("JDBC parameter 'serverName' must match Host.")
        }
    }

    fun portNumber(value: String, configuredPort: Int) {
        if (value.trim().toIntOrNull() != configuredPort) {
            throw ConfigErrorException("JDBC parameter 'portNumber' must match Port.")
        }
    }

    fun databaseName(value: String, configuredDatabase: String) {
        if (value != configuredDatabase) {
            throw ConfigErrorException("JDBC parameter 'databaseName' must match Database.")
        }
    }

    fun parameterName(value: String): String {
        val key = value.trim()
        val canonicalName =
            parameterAliases.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
                ?: supportedParameters.firstOrNull { it.equals(key, ignoreCase = true) }
        if (
            canonicalName == null ||
                unsupportedParameters.any { it.equals(canonicalName, ignoreCase = true) }
        ) {
            throw ConfigErrorException("JDBC parameter '$key' is not supported.")
        }
        return canonicalName
    }
}
