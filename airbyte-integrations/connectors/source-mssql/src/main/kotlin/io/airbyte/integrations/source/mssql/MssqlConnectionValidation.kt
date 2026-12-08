/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.mssql

import com.google.common.net.InetAddresses
import com.microsoft.sqlserver.jdbc.SQLServerDriver
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.check.CloudHostCheck
import java.util.Locale
import java.util.Properties

internal object MssqlConnectionValidation {
    /** The Host field split into the name or address to connect to and an optional instance. */
    data class Endpoint(val host: String, val instanceName: String?)

    const val HOST_MESSAGE: String = "Host must be one hostname, IPv4 address, or IPv6 address."

    // Names are spelled the way the driver spells them, so an error message never has to repeat
    // what the user typed.
    private val unsupportedParameters =
        setOf(
            // The connector resolves the authentication mode itself.
            "authentication",
            // Read a local file or key store.
            "trustStore",
            "trustStorePassword",
            "serverCertificate",
            "clientCertificate",
            "clientKey",
            "keyStoreLocation",
            // Load a class by name, or need an object that a string can never be.
            "socketFactoryClass",
            "trustManagerClass",
            "accessTokenCallbackClass",
            "accessTokenCallback",
            // Honoured by the driver although its property catalog does not list them.
            "accessToken",
            "gsscredential",
            // Make the driver contact an endpoint other than Host and Port.
            "failoverPartner",
            "enclaveAttestationUrl",
            "enclaveAttestationProtocol",
            // Skips the driver's host name check when the connector asks for certificate
            // verification.
            "fips",
            // Turn off session options that decide how SQL Server evaluates the queries.
            "quotedIdentifier",
            "concatNullYieldsNull",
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
    // Underscores and non-ASCII letters are not valid in DNS names, but resolvers accept them and
    // earlier versions passed them through.
    private val hostnameLabel =
        "[\\p{L}\\p{N}_](?:[\\p{L}\\p{N}_-]{0,61}[\\p{L}\\p{N}_])?".toRegex()
    private val instanceNamePattern = "[A-Za-z0-9_#\\$]{1,16}".toRegex()
    private val loggableParameterName = "[A-Za-z][A-Za-z0-9._-]{0,63}".toRegex()
    // RelationalDatabaseConnectorConfig.HOSTNAME_PATTERN in Debezium.
    private val debeziumHostname = "[a-zA-Z0-9-_.]+".toRegex()

    /** Validates the Host field, which may carry a SQL Server instance as `host\instance`. */
    fun endpoint(value: String): Endpoint {
        val trimmed = value.trim()
        val separator = trimmed.indexOf('\\')
        if (separator < 0) {
            return Endpoint(host(trimmed), null)
        }
        val instanceName = trimmed.substring(separator + 1)
        if (!instanceNamePattern.matches(instanceName)) {
            throw ConfigErrorException(HOST_MESSAGE)
        }
        // The driver lowercases an instance name it reads from a URL, as earlier versions had it.
        return Endpoint(host(trimmed.substring(0, separator)), instanceName.lowercase(Locale.US))
    }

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
        // A URL or a host:port pair is the usual mistake, so say where the port goes.
        val hasUrlOrPort =
            "://" in host ||
                '/' in host ||
                '@' in host ||
                (if (host.startsWith("[")) "]:" in host else host.count { it == ':' } == 1)
        throw ConfigErrorException(
            if (hasUrlOrPort) CloudHostCheck.HOST_SYNTAX_MESSAGE else HOST_MESSAGE,
        )
    }

    /**
     * The value for Debezium's `database.hostname`. Debezium rejects any character outside
     * `[a-zA-Z0-9-_.]` before it connects, which rules out every IPv6 literal. The driver takes the
     * real endpoint from `driver.serverName`, so this name only has to pass that check.
     */
    fun debeziumHostname(host: String): String =
        when {
            debeziumHostname.matches(host) -> host
            ':' in host -> host.replace(':', '-') + ".ipv6-literal.net"
            else -> host.replace("[^a-zA-Z0-9-_.]".toRegex(), "-")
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

    /**
     * `JavaKeyStorePassword` needs a local key store and `KeyVaultManagedIdentity` signs in with
     * whatever identity the connector's host has, so only the client secret mode is accepted.
     */
    fun keyStoreAuthentication(value: String): String {
        if (!value.trim().equals("KeyVaultClientSecret", ignoreCase = true)) {
            throw ConfigErrorException(
                "JDBC parameter 'keyStoreAuthentication' supports only KeyVaultClientSecret.",
            )
        }
        return value
    }

    /**
     * Returns the driver's own spelling of a custom parameter name, or null when the driver has no
     * such property. The driver ignores names it does not know, so the caller drops those instead
     * of forwarding them.
     */
    fun parameterName(value: String): String? {
        val key = value.trim()
        val canonicalName =
            parameterAliases.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
                ?: supportedParameters.firstOrNull { it.equals(key, ignoreCase = true) }
        val unsupported = unsupportedParameters.firstOrNull {
            it.equals(canonicalName ?: key, ignoreCase = true)
        }
        if (unsupported != null) {
            throw ConfigErrorException("JDBC parameter '$unsupported' is not supported.")
        }
        return canonicalName
    }

    /** A name is only repeated in the log when it cannot be anything but a property name. */
    fun describeIgnoredParameter(value: String): String {
        val key = value.trim()
        return if (loggableParameterName.matches(key)) "'$key'" else "with an unexpected name"
    }
}
