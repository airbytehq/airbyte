/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mssql.v2.config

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
        if (unsupportedParameters.any { it.equals(key, ignoreCase = true) }) {
            throw ConfigErrorException("JDBC parameter '$key' is not supported.")
        }
        return key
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
            val key = parameterName(input.substring(keyStart, position))
            if (key.isEmpty() || position == input.length || input[position] != '=') {
                throw invalidParameters()
            }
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
            } else if (character == '=') {
                valueStart = true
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
