/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.db.jdbc

import com.google.common.annotations.VisibleForTesting
import io.airbyte.commons.exceptions.ConfigErrorException
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.Locale

private val log = KotlinLogging.logger {}

/** Parses and checks the `jdbc_url_params` value of a JDBC connector's configuration. */
object JdbcUrlParams {
    private val PARAMETER_NAME = "^[A-Za-z0-9._\$-]+\$".toRegex()

    enum class Enforcement {
        IGNORE_AND_WARN,
        FAIL,
    }

    /**
     * `jdbc_url_params` names every connector accepts on Airbyte Cloud, in addition to its own
     * allow list. A name belongs here only if it is harmless with every JDBC driver the connectors
     * use.
     */
    @JvmField val GLOBAL_ALLOWED: Set<String> = emptySet()

    /**
     * Returns the pairs in [jdbcUrlParams], a connector's `jdbc_url_params` value. A `null` or
     * blank value gives no pairs.
     * - Splits the value at each `&`, as text. Ignores one leading `?`, as in a copied URL query
     *   string.
     * - Splits each pair at its first `=`, so a value may contain `=`. Refuses a pair that has no
     *   `=`, no name or no value. Spaces around a name are removed; a value is kept as written.
     * - With [checkAllowedNames], which callers set on Airbyte Cloud: a name must be in
     *   [GLOBAL_ALLOWED] or in [allowedNames], and may contain only ASCII letters, digits, `.`,
     *   `_`, `-` and `$` (so that Unicode case rules cannot match a name to a listed one). Names
     *   match without regard to case. [cloudEnforcement] decides whether a name that breaks these
     *   rules fails the configuration or is left out with a warning. Without [checkAllowedNames],
     *   every name is accepted.
     * - Returns each name as the value spells it. When a name repeats with the same spelling, the
     *   last value replaces the earlier one. Refuses a name that repeats with different
     *   capitalization, with or without [checkAllowedNames].
     *
     * Neither the error messages nor the warning contain text from the value, because a parameter
     * value can be a credential.
     */
    @JvmStatic
    fun parse(
        jdbcUrlParams: String?,
        allowedNames: Set<String>,
        checkAllowedNames: Boolean,
        cloudEnforcement: Enforcement,
    ): Map<String, String> =
        parse(jdbcUrlParams, allowedNames, checkAllowedNames, cloudEnforcement, GLOBAL_ALLOWED)

    /** [parse] with the global list as a parameter, so tests can supply one. */
    @VisibleForTesting
    fun parse(
        jdbcUrlParams: String?,
        allowedNames: Set<String>,
        checkAllowedNames: Boolean,
        cloudEnforcement: Enforcement,
        globalAllowedNames: Set<String>,
    ): Map<String, String> {
        val acceptedNames = globalAllowedNames + allowedNames
        if (jdbcUrlParams.isNullOrBlank()) {
            return emptyMap()
        }
        val allowedLowercase = acceptedNames.map { it.lowercase(Locale.ROOT) }.toSet()
        val parameters = LinkedHashMap<String, String>()
        val spellings = HashMap<String, String>()
        var notAccepted = 0
        val pairs = jdbcUrlParams.trimStart().removePrefix("?")
        for (pair in pairs.split("&").dropLastWhile { it.isEmpty() }) {
            val nameAndValue = pair.split("=", limit = 2)
            val name = nameAndValue[0].trim()
            if (nameAndValue.size != 2 || name.isEmpty() || nameAndValue[1].isEmpty()) {
                throw ConfigErrorException(
                    "JDBC URL parameters must be 'name=value' pairs separated by '&'.",
                )
            }
            var ignored = false
            if (checkAllowedNames) {
                val refusalMessage = refusal(name, acceptedNames, allowedLowercase)
                if (refusalMessage != null) {
                    when (cloudEnforcement) {
                        Enforcement.FAIL -> throw ConfigErrorException(refusalMessage)
                        Enforcement.IGNORE_AND_WARN -> {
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
                parameters[name] = nameAndValue[1]
            }
        }
        if (notAccepted > 0) {
            log.warn {
                "JDBC URL parameters contain $notAccepted name(s) that this connector does not " +
                    "accept on Airbyte Cloud. They are ignored, and a future version will " +
                    "refuse them. ${acceptedNamesText(acceptedNames)}"
            }
        }
        return parameters
    }

    private fun refusal(
        name: String,
        allowedNames: Set<String>,
        allowedLowercase: Set<String>,
    ): String? =
        when {
            !PARAMETER_NAME.matches(name) ->
                "JDBC URL parameter names may contain only ASCII letters, digits, '.', '_', '-' and '\$'."
            name.lowercase(Locale.ROOT) in allowedLowercase -> null
            allowedNames.isEmpty() -> "This connector does not accept JDBC URL parameters."
            else ->
                "JDBC URL parameters contain a name that this connector does not accept. " +
                    acceptedNamesText(allowedNames)
        }

    private fun acceptedNamesText(allowedNames: Set<String>): String =
        if (allowedNames.isEmpty()) {
            "This connector does not accept JDBC URL parameters."
        } else {
            "Accepted names: ${allowedNames.sorted().joinToString(", ")}."
        }
}
