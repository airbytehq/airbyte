/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.command

import io.airbyte.cdk.ConfigErrorException
import io.github.oshai.kotlinlogging.KotlinLogging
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
 * - On Airbyte Cloud ([FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT]), a name must be in [GLOBAL_ALLOWED]
 *   or in the connector's `allowed` list, and may contain only ASCII letters, digits, `.`, `_`, `-`
 *   and `$`, so that Unicode case rules cannot match a name to a listed one. Names match without
 *   regard to case. The connector's [Enforcement] decides whether a name that breaks these rules
 *   fails the configuration or is left out with a warning. Outside Airbyte Cloud every name is
 *   accepted.
 * - Each name is returned as the value spells it. When a name repeats with the same spelling, the
 *   last value replaces the earlier one. A name that repeats with different capitalization is
 *   refused, on and off Airbyte Cloud.
 *
 * Every refusal is a [ConfigErrorException], and neither refusals nor warnings contain text from
 * the value, because a parameter value can be a credential.
 */
object JdbcUrlParams {

    private val log = KotlinLogging.logger {}

    enum class Enforcement {
        REMOVE_AND_WARN,
        FAIL,
    }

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
     * @param cloudEnforcement what to do on Airbyte Cloud with a name outside the accepted names.
     */
    @JvmStatic
    fun parse(
        jdbcUrlParams: String?,
        allowed: Set<String>,
        featureFlags: Set<FeatureFlag>,
        cloudEnforcement: Enforcement,
    ): Map<String, String> =
        parse(jdbcUrlParams, allowed, featureFlags, cloudEnforcement, GLOBAL_ALLOWED)

    /** [parse] with the global list as a parameter, so tests can supply a non-empty one. */
    internal fun parse(
        jdbcUrlParams: String?,
        allowed: Set<String>,
        featureFlags: Set<FeatureFlag>,
        cloudEnforcement: Enforcement,
        globalAllowed: Set<String>,
    ): Map<String, String> {
        val accepted = globalAllowed + allowed
        if (jdbcUrlParams.isNullOrBlank()) {
            return emptyMap()
        }
        val onCloud = FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in featureFlags
        val allowedLowercase = accepted.map { it.lowercase(Locale.ROOT) }.toSet()
        val properties = LinkedHashMap<String, String>()
        val spellings = HashMap<String, String>()
        var notAccepted = 0
        val pairs = jdbcUrlParams.trim().removePrefix("?")
        for (pair in pairs.split("&").dropLastWhile { it.isEmpty() }) {
            val nameAndValue = pair.split("=", limit = 2)
            val name = nameAndValue[0].trim()
            if (nameAndValue.size != 2 || name.isEmpty()) {
                throw ConfigErrorException(
                    "JDBC URL parameters must be 'name=value' pairs separated by '&'.",
                )
            }
            var ignored = false
            if (onCloud) {
                val refusalMessage = refusal(name, accepted, allowedLowercase)
                if (refusalMessage != null) {
                    when (cloudEnforcement) {
                        Enforcement.FAIL -> throw ConfigErrorException(refusalMessage)
                        Enforcement.REMOVE_AND_WARN -> {
                            notAccepted++
                            ignored = true
                        }
                    }
                }
            }
            val previousSpelling = spellings.putIfAbsent(name.lowercase(Locale.ROOT), name)
            if (previousSpelling != null && previousSpelling != name) {
                throw ConfigErrorException(
                    "JDBC URL parameters contain the same name more than once with different capitalization.",
                )
            }
            if (!ignored) {
                properties[name] = decode(nameAndValue[1].trim())
            }
        }
        if (notAccepted > 0) {
            log.warn {
                "JDBC URL parameters contain $notAccepted name(s) that this connector does not " +
                    "accept on Airbyte Cloud. They are ignored, and a future version will " +
                    "refuse them. ${acceptedNames(accepted)}"
            }
        }
        return properties
    }

    private fun refusal(
        name: String,
        allowed: Set<String>,
        allowedLowercase: Set<String>,
    ): String? =
        when {
            !PARAMETER_NAME.matches(name) ->
                "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_', '-' and '\$'."
            name.lowercase(Locale.ROOT) in allowedLowercase -> null
            allowed.isEmpty() -> "This connector does not accept JDBC URL parameters."
            else ->
                "JDBC URL parameters contain a name that this connector does not accept. " +
                    acceptedNames(allowed)
        }

    private fun acceptedNames(allowed: Set<String>): String =
        if (allowed.isEmpty()) {
            "This connector does not accept JDBC URL parameters."
        } else {
            "Accepted names: ${allowed.sorted().joinToString(", ")}."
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
