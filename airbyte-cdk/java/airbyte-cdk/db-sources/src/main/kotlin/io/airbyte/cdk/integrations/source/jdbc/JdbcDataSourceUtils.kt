/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.integrations.source.jdbc

import com.fasterxml.jackson.databind.JsonNode
import io.airbyte.cdk.db.jdbc.JdbcUtils
import io.airbyte.cdk.db.jdbc.JdbcUtils.parseJdbcParameters
import io.airbyte.commons.exceptions.ConfigErrorException
import io.airbyte.commons.map.MoreMaps
import io.airbyte.commons.resources.MoreResources
import io.airbyte.commons.yaml.Yamls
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

    private const val UNIVERSAL_DENYLIST_RESOURCE =
        "io/airbyte/cdk/integrations/source/jdbc/jdbc_url_params_denylist.yaml"

    private val PARAMETER_NAME = "^[A-Za-z0-9._-]+$".toRegex()

    /**
     * `jdbc_url_params` names that no source accepts, read from [UNIVERSAL_DENYLIST_RESOURCE]. A
     * missing or unreadable file fails the connector instead of accepting every name.
     */
    @JvmStatic
    val universalDeniedJdbcUrlParams: Set<String> by lazy {
        val deny =
            Yamls.deserialize(MoreResources.readResource(UNIVERSAL_DENYLIST_RESOURCE)).path("deny")
        check(deny.isArray && deny.size() > 0) {
            "$UNIVERSAL_DENYLIST_RESOURCE must have a non-empty 'deny' list."
        }
        deny.map { it.asText() }.toSet()
    }

    /**
     * Returns the `jdbc_url_params` pairs of [config], checked against the universal deny list and
     * the connector's lists.
     * - Splits each pair at its first `=`, so a value may contain `=`. Rejects the config when a
     *   pair has no `=`, no name or no value. Spaces around a name are removed; a value is kept as
     *   written.
     * - Rejects the config when a name has a character other than an ASCII letter, a digit, `.`,
     *   `_` or `-`. This keeps Unicode case rules from matching a name to a listed one.
     * - Rejects the config when a name is in [universalDeniedJdbcUrlParams] or [deniedNames], or
     *   when [allowedNames] is set and the name is not in it. Names match without regard to case. A
     *   denied name is refused even when [allowedNames] lists it.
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
        allowedNames: Set<String>?,
        deniedNames: Set<String>,
    ): Map<String, String> {
        val jdbcUrlParams = config.path(JdbcUtils.JDBC_URL_PARAMS_KEY).asText("")
        if (jdbcUrlParams.isBlank()) {
            return emptyMap()
        }
        val deniedLowercase =
            (universalDeniedJdbcUrlParams + deniedNames).map { it.lowercase(Locale.ROOT) }.toSet()
        val acceptedNames =
            allowedNames?.filterNot { it.lowercase(Locale.ROOT) in deniedLowercase }?.toSet()
        val acceptedLowercase = acceptedNames?.map { it.lowercase(Locale.ROOT) }?.toSet()
        val parameters = LinkedHashMap<String, String>()
        for (pair in
            jdbcUrlParams.split(parameterDelimiter.toRegex()).dropLastWhile { it.isEmpty() }) {
            val nameAndValue = pair.split("=", limit = 2)
            val name = nameAndValue[0].trim()
            if (nameAndValue.size != 2 || name.isEmpty() || nameAndValue[1].isEmpty()) {
                throw ConfigErrorException(
                    "JDBC URL parameters must be 'name=value' pairs separated by " +
                        "'$parameterDelimiter'.",
                )
            }
            if (!PARAMETER_NAME.matches(name)) {
                throw ConfigErrorException(
                    "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_' " +
                        "and '-'.",
                )
            }
            val lowercaseName = name.lowercase(Locale.ROOT)
            if (
                lowercaseName in deniedLowercase ||
                    (acceptedLowercase != null && lowercaseName !in acceptedLowercase)
            ) {
                throw ConfigErrorException(rejectedNameMessage(acceptedNames))
            }
            parameters[name] = nameAndValue[1]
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
