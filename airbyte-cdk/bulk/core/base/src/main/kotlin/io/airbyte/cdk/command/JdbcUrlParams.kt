/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.command

import io.airbyte.cdk.ConfigErrorException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Parses the `jdbc_url_params` value of a connector configuration into driver properties.
 * - The value is `name=value` pairs separated by `&`. One leading `?`, as in a copied URL query
 *   string, is ignored. A trailing `&` is allowed. Each pair is split at its first `=`, so a value
 *   may contain `=` or be empty. A pair without `=` or without a name is refused.
 * - Spaces around a name and around a value are removed. The value is then URL-decoded, so `%26`,
 *   `%3D`, `%25` and `%20` stand for `&`, `=`, `%` and a space.
 * - On Airbyte Cloud ([FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT]), a name that is neither in
 *   [GLOBAL_ALLOWED] nor in the connector's `allowed` list is refused. Names match without regard
 *   to case. A name may contain only ASCII letters, digits, `.`, `_`, `-` and `$`, so that Unicode
 *   case rules cannot match a name to a listed one. Outside Airbyte Cloud every name is accepted.
 * - Each name is returned as the value spells it. When a name repeats with the same spelling, the
 *   last value replaces the earlier one.
 *
 * Every refusal is a [ConfigErrorException] whose message contains no text from the value, because
 * a parameter value can be a credential.
 */
object JdbcUrlParams {

    private val PARAMETER_NAME = "^[A-Za-z0-9._\$-]+\$".toRegex()

    /**
     * Names every connector accepts on Airbyte Cloud, in addition to its own `allowed` list. A name
     * belongs here only if it is harmless with every JDBC driver the connectors use.
     */
    val GLOBAL_ALLOWED: Set<String> = emptySet()

    /**
     * Returns the driver properties in [jdbcUrlParams].
     *
     * @param allowed the names the connector accepts on Airbyte Cloud in addition to
     *   [GLOBAL_ALLOWED]; a connector that accepts no other names passes an empty set.
     * @param featureFlags the active feature flags; [allowed] is enforced only with
     *   [FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT].
     */
    @JvmStatic
    fun parse(
        jdbcUrlParams: String?,
        allowed: Set<String>,
        featureFlags: Set<FeatureFlag>,
    ): Map<String, String> = parse(jdbcUrlParams, allowed, featureFlags, GLOBAL_ALLOWED)

    /** [parse] with the global list as a parameter, so tests can supply a non-empty one. */
    internal fun parse(
        jdbcUrlParams: String?,
        allowed: Set<String>,
        featureFlags: Set<FeatureFlag>,
        globalAllowed: Set<String>,
    ): Map<String, String> {
        val accepted = globalAllowed + allowed
        if (jdbcUrlParams.isNullOrBlank()) {
            return emptyMap()
        }
        val enforceAllowed = FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags
        val allowedLowercase = accepted.map { it.lowercase(Locale.ROOT) }.toSet()
        val properties = LinkedHashMap<String, String>()
        val pairs = jdbcUrlParams.trim().removePrefix("?")
        for (pair in pairs.split("&").dropLastWhile { it.isEmpty() }) {
            val nameAndValue = pair.split("=", limit = 2)
            val name = nameAndValue[0].trim()
            if (nameAndValue.size != 2 || name.isEmpty()) {
                throw ConfigErrorException(
                    "JDBC URL parameters must be 'name=value' pairs separated by '&'.",
                )
            }
            if (enforceAllowed) {
                requireAllowed(name, accepted, allowedLowercase)
            }
            properties[name] = decode(nameAndValue[1].trim())
        }
        return properties
    }

    private fun requireAllowed(name: String, allowed: Set<String>, allowedLowercase: Set<String>) {
        if (!PARAMETER_NAME.matches(name)) {
            throw ConfigErrorException(
                "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_', '-' and '\$'.",
            )
        }
        if (name.lowercase(Locale.ROOT) !in allowedLowercase) {
            throw ConfigErrorException(
                if (allowed.isEmpty()) {
                    "This connector does not accept JDBC URL parameters."
                } else {
                    "JDBC URL parameters contain a name that this connector does not accept. " +
                        "Accepted names: ${allowed.sorted().joinToString(", ")}."
                },
            )
        }
    }

    private fun decode(value: String): String =
        try {
            URLDecoder.decode(value, StandardCharsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            throw ConfigErrorException(
                "A JDBC URL parameter value is not valid URL encoding. Write '%' as '%25'.",
            )
        }
}
