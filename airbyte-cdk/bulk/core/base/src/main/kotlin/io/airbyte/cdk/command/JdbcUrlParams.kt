/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.command

import io.airbyte.cdk.ConfigErrorException
import io.github.oshai.kotlinlogging.KotlinLogging
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

private val log = KotlinLogging.logger {}

/**
 * Parses the `jdbc_url_params` value of a connector configuration into driver properties.
 *
 * The value is `name=value` pairs separated by `&`. Spaces around the whole value, each name and
 * each value are removed, and each value is URL-decoded. A pair without `=` or without a name is
 * skipped with a warning.
 *
 * A connector can restrict the names it passes to its driver. Names are compared without regard to
 * case in every list, because drivers commonly treat them that way.
 * - [allowed]: when set, a name outside it is refused, and the result uses the spelling of
 *   [allowed]. The default, `null`, accepts every name.
 * - [denied]: a name in it is refused, even when [allowed] lists it.
 * - [reserved]: names of properties the connector sets itself. A name in it is refused, so that a
 *   user pair cannot replace the connector's value.
 *
 * With the default arguments the result is the same as the parsing that bulk JDBC connectors did on
 * their own, except that a pair whose name is blank is skipped and a value that is not valid URL
 * encoding is a [ConfigErrorException]. Messages, in errors and in logs, never contain text from
 * the value, because a parameter value can be a credential.
 */
object JdbcUrlParams {

    private val PAIR = "^([^=]+)=(.*)$".toRegex()

    @JvmStatic
    @JvmOverloads
    fun parse(
        jdbcUrlParams: String?,
        allowed: Set<String>? = null,
        denied: Set<String> = emptySet(),
        reserved: Set<String> = emptySet(),
    ): Map<String, String> {
        val refused = (denied + reserved).map { it.lowercase(Locale.ROOT) }.toSet()
        val accepted = allowed?.filterNot { it.lowercase(Locale.ROOT) in refused }?.toSet()
        val acceptedByLowercase = accepted?.associateBy { it.lowercase(Locale.ROOT) }
        val properties = LinkedHashMap<String, String>()
        for (pair in (jdbcUrlParams ?: "").trim().split("&")) {
            if (pair.isBlank()) {
                continue
            }
            val match = PAIR.matchEntire(pair)
            val name = match?.groupValues?.get(1)?.trim()
            if (match == null || name.isNullOrEmpty()) {
                log.warn { "Ignoring a JDBC URL parameter that is not a 'name=value' pair." }
                continue
            }
            val lowercaseName = name.lowercase(Locale.ROOT)
            if (lowercaseName in refused) {
                throw ConfigErrorException(rejectedNameMessage(accepted))
            }
            val acceptedName =
                if (acceptedByLowercase == null) {
                    name
                } else {
                    acceptedByLowercase[lowercaseName]
                        ?: throw ConfigErrorException(rejectedNameMessage(accepted))
                }
            properties[acceptedName] = decode(match.groupValues[2].trim())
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
