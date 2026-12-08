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
     * Returns the `jdbc_url_params` pairs of [config].
     *
     * - Rejects the config when a pair is not `name=value` with exactly one `=`, a name and a
     *   value. A trailing `=` is not removed, because it would change the value.
     * - Rejects the config when a parameter name is not in [allowedNames]. Names match without
     *   regard to case.
     * - Returns each name in the spelling of [allowedNames]. When a name repeats, the last value
     *   replaces the earlier one.
     * - Ignores every other key of [config].
     *
     * The error messages never contain text from the config, because a parameter value can be a
     * credential.
     */
    @JvmStatic
    fun getAllowedJdbcUrlParams(
        config: JsonNode,
        parameterDelimiter: String,
        allowedNames: Set<String>,
    ): Map<String, String> {
        val jdbcUrlParams = config.path(JdbcUtils.JDBC_URL_PARAMS_KEY).asText("")
        if (jdbcUrlParams.isBlank()) {
            return emptyMap()
        }
        val allowedByLowercase = allowedNames.associateBy { it.lowercase(Locale.ROOT) }
        val parameters = HashMap<String, String>()
        for (pair in
            jdbcUrlParams.split(parameterDelimiter.toRegex()).dropLastWhile { it.isEmpty() }) {
            val nameAndValue = pair.split("=")
            if (nameAndValue.size != 2 || nameAndValue.any { it.isEmpty() }) {
                throw ConfigErrorException(
                    "JDBC URL parameters must be 'name=value' pairs separated by " +
                        "'$parameterDelimiter'.",
                )
            }
            val allowedName =
                allowedByLowercase[nameAndValue[0].lowercase(Locale.ROOT)]
                    ?: throw ConfigErrorException(
                        if (allowedNames.isEmpty()) {
                            "This connector does not accept JDBC URL parameters."
                        } else {
                            "JDBC URL parameters contain a name that this connector does not " +
                                "accept. Accepted names: " +
                                "${allowedNames.sorted().joinToString(", ")}."
                        },
                    )
            // The connector's spelling is the key, so two spellings of one name give one entry.
            parameters[allowedName] = nameAndValue[1]
        }
        return parameters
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
