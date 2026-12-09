/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.command

import com.fasterxml.jackson.dataformat.yaml.YAMLMapper
import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.util.ResourceUtils
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Parses the `jdbc_url_params` value of a connector configuration into driver properties.
 * - The value is `name=value` pairs separated by `&`. A trailing `&` is allowed. Each pair is split
 *   at its first `=`, so a value may contain `=` or be empty. A pair without `=` or without a name
 *   is refused.
 * - Spaces around a name and around a value are removed. The value is then URL-decoded, so `%26`,
 *   `%3D`, `%25` and `%20` stand for `&`, `=`, `%` and a space.
 * - A name may contain only ASCII letters, digits, `.`, `_` and `-`. This keeps Unicode case rules
 *   from matching a name to a listed one.
 * - A name in [universalDenied] or in the connector's `denied` list is refused. When the connector
 *   gives an `allowed` list, any other name is refused. A denied name is refused even when
 *   `allowed` lists it. Names match without regard to case.
 * - Each name is returned as the value spells it. When a name repeats with the same spelling, the
 *   last value replaces the earlier one.
 *
 * Every refusal is a [ConfigErrorException] whose message contains no text from the value, because
 * a parameter value can be a credential.
 */
object JdbcUrlParams {

    private const val UNIVERSAL_DENYLIST_RESOURCE =
        "io/airbyte/cdk/command/jdbc_url_params_denylist.yaml"

    private val PARAMETER_NAME = "^[A-Za-z0-9._-]+$".toRegex()

    /**
     * Names that no connector accepts, read from [UNIVERSAL_DENYLIST_RESOURCE]. A missing or
     * unreadable file fails the connector instead of accepting every name.
     */
    @JvmStatic
    val universalDenied: Set<String> by lazy {
        val deny =
            YAMLMapper()
                .readTree(ResourceUtils.readResource(UNIVERSAL_DENYLIST_RESOURCE))
                .path("deny")
        check(deny.isArray && deny.size() > 0) {
            "$UNIVERSAL_DENYLIST_RESOURCE must have a non-empty 'deny' list."
        }
        deny.map { it.asText() }.toSet()
    }

    @JvmStatic
    @JvmOverloads
    fun parse(
        jdbcUrlParams: String?,
        allowed: Set<String>? = null,
        denied: Set<String> = emptySet(),
    ): Map<String, String> {
        if (jdbcUrlParams.isNullOrBlank()) {
            return emptyMap()
        }
        val deniedLowercase = (universalDenied + denied).map { it.lowercase(Locale.ROOT) }.toSet()
        val accepted = allowed?.filterNot { it.lowercase(Locale.ROOT) in deniedLowercase }?.toSet()
        val acceptedLowercase = accepted?.map { it.lowercase(Locale.ROOT) }?.toSet()
        val properties = LinkedHashMap<String, String>()
        for (pair in jdbcUrlParams.split("&").dropLastWhile { it.isEmpty() }) {
            val nameAndValue = pair.split("=", limit = 2)
            val name = nameAndValue[0].trim()
            if (nameAndValue.size != 2 || name.isEmpty()) {
                throw ConfigErrorException(
                    "JDBC URL parameters must be 'name=value' pairs separated by '&'.",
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
                throw ConfigErrorException(rejectedNameMessage(accepted))
            }
            properties[name] = decode(nameAndValue[1].trim())
        }
        return properties
    }

    private fun decode(value: String): String =
        try {
            URLDecoder.decode(value, StandardCharsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            throw ConfigErrorException(
                "A JDBC URL parameter value is not valid URL encoding. Write '%' as '%25'.",
            )
        }

    private fun rejectedNameMessage(accepted: Set<String>?): String =
        when {
            accepted == null ->
                "JDBC URL parameters contain a name that this connector does not accept."
            accepted.isEmpty() -> "This connector does not accept JDBC URL parameters."
            else ->
                "JDBC URL parameters contain a name that this connector does not accept. " +
                    "Accepted names: ${accepted.sorted().joinToString(", ")}."
        }
}
