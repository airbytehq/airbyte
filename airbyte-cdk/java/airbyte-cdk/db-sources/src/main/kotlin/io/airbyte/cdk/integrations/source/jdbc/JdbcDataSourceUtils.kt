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

    private val PARAMETER_NAME = "^[A-Za-z0-9._\$-]+\$".toRegex()

    /**
     * `jdbc_url_params` names every connector accepts on Airbyte Cloud, in addition to its own
     * [AbstractJdbcSource.allowedJdbcUrlParams]. A name belongs here only if it is harmless with
     * every JDBC driver the connectors use.
     */
    @JvmField val GLOBAL_ALLOWED_JDBC_URL_PARAMS: Set<String> = emptySet()

    /**
     * Returns the `jdbc_url_params` pairs of [config].
     * - Ignores one leading `?`, as in a copied URL query string.
     * - Splits each pair at its first `=`, so a value may contain `=`. Rejects the config when a
     *   pair has no `=`, no name or no value. Spaces around a name are removed; a value is kept as
     *   written.
     * - With [enforceAllowedNames], which [AbstractJdbcSource] sets on Airbyte Cloud: rejects the
     *   config when a name is neither in [GLOBAL_ALLOWED_JDBC_URL_PARAMS] nor in [allowedNames], or
     *   has a character other than an ASCII letter, a digit, `.`, `_`, `-` or `$` (so that Unicode
     *   case rules cannot match a name to a listed one). Names match without regard to case.
     *   Without it, every name is accepted.
     * - Returns each name as the config spells it. When a name repeats with the same spelling, the
     *   last value replaces the earlier one.
     * - Ignores every other key of [config].
     *
     * The error messages never contain text from the config, because a parameter value can be a
     * credential.
     */
    @JvmStatic
    fun getJdbcUrlParams(
        config: JsonNode,
        parameterDelimiter: String,
        allowedNames: Set<String>,
        enforceAllowedNames: Boolean,
    ): Map<String, String> =
        getJdbcUrlParams(
            config,
            parameterDelimiter,
            allowedNames,
            enforceAllowedNames,
            GLOBAL_ALLOWED_JDBC_URL_PARAMS,
        )

    /** [getJdbcUrlParams] with the global list as a parameter, so tests can supply one. */
    internal fun getJdbcUrlParams(
        config: JsonNode,
        parameterDelimiter: String,
        allowedNames: Set<String>,
        enforceAllowedNames: Boolean,
        globalAllowedNames: Set<String>,
    ): Map<String, String> {
        val acceptedNames = globalAllowedNames + allowedNames
        val jdbcUrlParams = config.path(JdbcUtils.JDBC_URL_PARAMS_KEY).asText("")
        if (jdbcUrlParams.isBlank()) {
            return emptyMap()
        }
        val allowedLowercase = acceptedNames.map { it.lowercase(Locale.ROOT) }.toSet()
        val parameters = LinkedHashMap<String, String>()
        val pairs = jdbcUrlParams.trimStart().removePrefix("?")
        for (pair in pairs.split(parameterDelimiter.toRegex()).dropLastWhile { it.isEmpty() }) {
            val nameAndValue = pair.split("=", limit = 2)
            val name = nameAndValue[0].trim()
            if (nameAndValue.size != 2 || name.isEmpty() || nameAndValue[1].isEmpty()) {
                throw ConfigErrorException(
                    "JDBC URL parameters must be 'name=value' pairs separated by " +
                        "'$parameterDelimiter'.",
                )
            }
            if (enforceAllowedNames) {
                requireAllowedName(name, acceptedNames, allowedLowercase)
            }
            parameters[name] = nameAndValue[1]
        }
        return parameters
    }

    private fun requireAllowedName(
        name: String,
        allowedNames: Set<String>,
        allowedLowercase: Set<String>,
    ) {
        if (!PARAMETER_NAME.matches(name)) {
            throw ConfigErrorException(
                "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_', '-' and '\$'.",
            )
        }
        if (name.lowercase(Locale.ROOT) !in allowedLowercase) {
            throw ConfigErrorException(
                if (allowedNames.isEmpty()) {
                    "This connector does not accept JDBC URL parameters."
                } else {
                    "JDBC URL parameters contain a name that this connector does not accept. " +
                        "Accepted names: ${allowedNames.sorted().joinToString(", ")}."
                },
            )
        }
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
