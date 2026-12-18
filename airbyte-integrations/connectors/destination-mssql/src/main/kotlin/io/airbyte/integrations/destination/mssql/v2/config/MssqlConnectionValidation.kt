/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mssql.v2.config

import com.google.common.net.InetAddresses
import io.airbyte.cdk.ConfigErrorException

internal object MssqlConnectionValidation {
    private val unsupportedParameters =
        setOf(
            "socketfactoryclass",
            "trustmanagerclass",
            "accesstokencallbackclass",
            "accessTokenCallback",
            "gsscredential",
            "failoverPartner",
            "enclaveAttestationUrl",
            "enclaveAttestationProtocol",
        )

    /** Each of these names a file on the connector's file system. */
    private val fileParameters =
        setOf(
            "trustStore",
            "serverCertificate",
            "clientCertificate",
            "clientKey",
            "keyStoreLocation",
        )
    private val hostnameLabel =
        "[\\p{L}\\p{N}_](?:[\\p{L}\\p{N}_-]{0,61}[\\p{L}\\p{N}_])?".toRegex()
    private val parameterKey = "[A-Za-z][A-Za-z0-9]*".toRegex()
    private val instanceName = "[A-Za-z0-9_.-]{1,128}".toRegex()
    private val authenticationModes =
        setOf(
            "NotSpecified",
            "SqlPassword",
            "ActiveDirectoryPassword",
            "ActiveDirectoryServicePrincipal",
        )

    fun host(value: String): String {
        val host = value.trim()
        val server = host.substringBefore('\\')
        if ('\\' in host && !instanceName.matches(host.substringAfter('\\'))) {
            throw ConfigErrorException(
                "Host must contain one hostname and an optional instance name.",
            )
        }
        val address = server.removeSurrounding("[", "]")
        if (':' in address && '%' !in address && InetAddresses.isInetAddress(address)) {
            return address
        }
        if (':' !in server && InetAddresses.isInetAddress(server)) {
            return host
        }

        val name = server.removeSuffix(".")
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

    fun validateDatabaseOverride(parameters: Map<String, String>, database: String) {
        val override =
            parameters.entries.lastOrNull { (key, _) ->
                key.equals("database", ignoreCase = true) ||
                    key.equals("databaseName", ignoreCase = true)
            } ?: return
        if (override.value != database) {
            throw ConfigErrorException(
                "JDBC parameter '${override.key}' conflicts with DB Name. Update or remove it in JDBC URL Params.",
            )
        }
    }

    fun parameterName(value: String): String {
        val key = value.trim()
        if (!parameterKey.matches(key)) {
            throw ConfigErrorException(
                "JDBC parameter names must start with an ASCII letter and contain only ASCII letters and digits.",
            )
        }
        if (unsupportedParameters.any { it.equals(key, ignoreCase = true) }) {
            throw ConfigErrorException("JDBC parameter '$key' is not supported.")
        }
        if (fileParameters.any { it.equals(key, ignoreCase = true) }) {
            val alternative =
                if (key.equals("trustStore", ignoreCase = true)) {
                    " To verify the server with your own certificate, set SSL Method to " +
                        "Encrypted (verify certificate) and paste the certificate into Certificate."
                } else {
                    ""
                }
            throw ConfigErrorException(
                "JDBC parameter '$key' is not supported, because it names a file on the " +
                    "connector's file system.$alternative",
            )
        }
        return key
    }

    fun parameterValue(key: String, value: String) {
        val allowed =
            when {
                key.equals("authentication", ignoreCase = true) ->
                    authenticationModes.any { it.equals(value, ignoreCase = true) }
                key.equals("fips", ignoreCase = true) -> value.equals("false", ignoreCase = true)
                // JavaKeyStorePassword reads a key store file, which keyStoreLocation would name.
                key.equals("keyStoreAuthentication", ignoreCase = true) ->
                    value.equals("KeyVaultClientSecret", ignoreCase = true)
                else -> true
            }
        if (!allowed) throw ConfigErrorException("JDBC parameter '$key' has an unsupported value.")
    }

    fun validateEndpointOverrides(
        parameters: Map<String, String>,
        configuredHost: String,
        configuredPort: Int,
    ) {
        parameters.entries
            .lastOrNull { (key, _) -> key.equals("server", true) || key.equals("serverName", true) }
            ?.let { (key, value) ->
                val saved = host(value)
                val expected = host(configuredHost)
                val matches =
                    if (
                        InetAddresses.isInetAddress(saved) && InetAddresses.isInetAddress(expected)
                    ) {
                        InetAddresses.forString(saved) == InetAddresses.forString(expected)
                    } else saved.removeSuffix(".").equals(expected.removeSuffix("."), true)
                if (!matches)
                    throw ConfigErrorException(
                        "JDBC parameter '$key' conflicts with Host. Update or remove it in JDBC URL Params.",
                    )
            }
        parameters.entries
            .lastOrNull { (key, _) -> key.equals("port", true) || key.equals("portNumber", true) }
            ?.let { (key, value) ->
                if (value.trim().toIntOrNull() != configuredPort)
                    throw ConfigErrorException(
                        "JDBC parameter '$key' conflicts with Port. Update or remove it in JDBC URL Params.",
                    )
            }
    }

    fun jdbcParameters(value: String?): Map<String, String> {
        val input = value.orEmpty()
        val separator = parameterSeparator(input)
        val properties = linkedMapOf<String, String>()
        var position = 0
        while (position < input.length) {
            while (
                position < input.length &&
                    (input[position].isWhitespace() || input[position] == separator)
            ) {
                position++
            }
            if (position == input.length) break

            val keyStart = position
            while (
                position < input.length && input[position] != '=' && input[position] != separator
            ) {
                position++
            }
            val rawKey = input.substring(keyStart, position)
            if (rawKey.isBlank() || position == input.length || input[position] != '=') {
                throw invalidParameters()
            }
            val key = parameterName(rawKey)
            position++
            while (position < input.length && input[position].isWhitespace()) position++

            val parameterValue = StringBuilder()
            if (position < input.length && input[position] == '{') {
                position++
                var closed = false
                while (position < input.length) {
                    val character = input[position++]
                    if (character != '}') {
                        parameterValue.append(character)
                    } else if (position < input.length && input[position] == '}') {
                        parameterValue.append('}')
                        position++
                    } else {
                        closed = true
                        break
                    }
                }
                if (!closed) throw invalidParameters()
                while (position < input.length && input[position].isWhitespace()) position++
                if (position < input.length && input[position] != separator)
                    throw invalidParameters()
            } else {
                val valueStart = position
                while (position < input.length && !isValueSeparator(input, position, separator)) {
                    position++
                }
                parameterValue.append(input.substring(valueStart, position).trim())
            }
            this.parameterValue(key, parameterValue.toString())
            properties.remove(key)
            properties[key] = parameterValue.toString()
        }
        return properties
    }

    private fun isValueSeparator(input: String, position: Int, separator: Char): Boolean {
        if (input[position] != separator) return false
        if (separator == ';') return true

        // A literal ampersand does not start another key=value pair.
        val nextEquals = input.indexOf('=', position + 1)
        val nextAmpersand = input.indexOf('&', position + 1)
        return nextEquals >= 0 && (nextAmpersand < 0 || nextEquals < nextAmpersand)
    }

    private fun parameterSeparator(input: String): Char {
        // Unescaped semicolons identify legacy settings, whose values can contain ampersands.
        var position = 0
        var braced = false
        var valueStart = false
        var readingKey = true
        while (position < input.length) {
            val character = input[position]
            if (braced) {
                if (character == '}') {
                    if (position + 1 < input.length && input[position + 1] == '}') {
                        position++
                    } else {
                        braced = false
                    }
                }
            } else if (character == ';') {
                return ';'
            } else if (character == '&') {
                readingKey = true
                valueStart = false
            } else if (character == '=' && readingKey) {
                valueStart = true
                readingKey = false
            } else if (valueStart && !character.isWhitespace()) {
                braced = character == '{'
                valueStart = false
            }
            position++
        }
        return '&'
    }

    fun jdbcUrlValue(value: String): String = "{" + value.replace("}", "}}") + "}"

    private fun invalidParameters() =
        ConfigErrorException("JDBC parameters must use key=value pairs separated by '&' or ';'.")
}
