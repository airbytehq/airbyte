/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.integrations.source.jdbc

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.db.jdbc.JdbcUtils
import io.airbyte.cdk.db.jdbc.JdbcUtils.parseJdbcParameters
import io.airbyte.commons.exceptions.ConfigErrorException
import io.airbyte.commons.map.MoreMaps
import java.util.Locale

object JdbcDataSourceUtils {
    const val DEFAULT_JDBC_PARAMETERS_DELIMITER: String = "&"

    /**
     * Validates for duplication parameters
     *
     * @param customParameters custom connection properties map as specified by each Jdbc source
     * @param defaultParameters connection properties map as specified by each Jdbc source
     * @throws IllegalArgumentException
     */
    @JvmStatic
    fun assertCustomParametersDontOverwriteDefaultParameters(
        customParameters: Map<String, String>,
        defaultParameters: Map<String, String>,
    ) {
        for (key in defaultParameters.keys) {
            require(
                !(customParameters.containsKey(key) &&
                    customParameters[key] != defaultParameters[key]),
            ) {
                "Cannot overwrite default JDBC parameter $key"
            }
        }
    }

    /**
     * Retrieves connection_properties from config and also validates if custom jdbc_url parameters
     * overlap with the default properties
     *
     * @param config A configuration used to check Jdbc connection
     * @return A mapping of connection properties
     */
    fun getConnectionProperties(config: JsonNode): Map<String, String> {
        return getConnectionProperties(config, DEFAULT_JDBC_PARAMETERS_DELIMITER)
    }

    fun getConnectionProperties(config: JsonNode, parameterDelimiter: String): Map<String, String> {
        val customProperties =
            parseJdbcParameters(config, JdbcUtils.JDBC_URL_PARAMS_KEY, parameterDelimiter)
        val defaultProperties = getDefaultConnectionProperties(config)
        assertCustomParametersDontOverwriteDefaultParameters(customProperties, defaultProperties)
        return MoreMaps.merge(customProperties, defaultProperties)
    }

    /**
     * Returns the `jdbc_url_params` pairs of [config], checked against the connector's lists.
     *
     * With no [allowedNames] and no [deniedNames], the pairs are parsed by
     * [JdbcUtils.parseJdbcParameters], as before these lists existed.
     *
     * With either list:
     * - Rejects the config when a pair is not `name=value` with exactly one `=`, a name and a
     *   value. Spaces around a name are removed; a value is kept as written.
     * - Rejects the config when a name is in [deniedNames], or when [allowedNames] is set and the
     *   name is not in it. Names match without regard to case, because drivers commonly treat them
     *   that way. A denied name is refused even when [allowedNames] lists it.
     * - Returns each name in the spelling of [allowedNames] when it is set. When a name repeats,
     *   the last value replaces the earlier one.
     * - Ignores every other key of [config].
     *
     * The error messages never contain text from the config, because a parameter value can be a
     * credential.
     */
    @JvmStatic
    fun getJdbcUrlParams(
        config: JsonNode,
        parameterDelimiter: String,
        allowedNames: Set<String>?,
        deniedNames: Set<String>,
    ): Map<String, String> {
        if (allowedNames == null && deniedNames.isEmpty()) {
            return parseJdbcParameters(config, JdbcUtils.JDBC_URL_PARAMS_KEY, parameterDelimiter)
        }
        val jdbcUrlParams = config.path(JdbcUtils.JDBC_URL_PARAMS_KEY).asText("")
        if (jdbcUrlParams.isBlank()) {
            return emptyMap()
        }
        val deniedLowercase = deniedNames.map { it.lowercase(Locale.ROOT) }.toSet()
        val acceptedNames =
            allowedNames?.filterNot { it.lowercase(Locale.ROOT) in deniedLowercase }?.toSet()
        val acceptedByLowercase = acceptedNames?.associateBy { it.lowercase(Locale.ROOT) }
        val parameters = HashMap<String, String>()
        for (pair in
            jdbcUrlParams.split(parameterDelimiter.toRegex()).dropLastWhile { it.isEmpty() }) {
            val nameAndValue = pair.split("=")
            val name = nameAndValue[0].trim()
            if (nameAndValue.size != 2 || name.isEmpty() || nameAndValue[1].isEmpty()) {
                throw ConfigErrorException(
                    "JDBC URL parameters must be 'name=value' pairs separated by " +
                        "'$parameterDelimiter'.",
                )
            }
            val lowercaseName = name.lowercase(Locale.ROOT)
            if (lowercaseName in deniedLowercase) {
                throw ConfigErrorException(rejectedNameMessage(acceptedNames))
            }
            val acceptedName =
                if (acceptedByLowercase == null) name
                else
                    acceptedByLowercase[lowercaseName]
                        ?: throw ConfigErrorException(rejectedNameMessage(acceptedNames))
            parameters[acceptedName] = nameAndValue[1]
        }
        return parameters
    }

    private fun rejectedNameMessage(acceptedNames: Set<String>?): String =
        when {
            acceptedNames == null ->
                "JDBC URL parameters contain a name that this connector does not accept."
            acceptedNames.isEmpty() -> "This connector does not accept JDBC URL parameters."
            else ->
                "JDBC URL parameters contain a name that this connector does not accept. " +
                    "Accepted names: ${acceptedNames.sorted().joinToString(", ")}."
        }

    /**
     * Retrieves default connection_properties from config
     *
     * @param config A configuration used to check Jdbc connection
     * @return A mapping of the default connection properties
     *
     * TODO: make this method abstract and add parity features to destination connectors
     */
    @JvmStatic
    fun getDefaultConnectionProperties(config: JsonNode): Map<String, String> {
        // NOTE that Postgres returns an empty map for some reason?
        return parseJdbcParameters(
            config,
            "connection_properties",
            DEFAULT_JDBC_PARAMETERS_DELIMITER,
        )
    }
}
