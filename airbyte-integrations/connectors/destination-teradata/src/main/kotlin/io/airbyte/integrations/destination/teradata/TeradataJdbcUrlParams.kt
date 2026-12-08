/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.teradata

import io.airbyte.commons.exceptions.ConfigErrorException

/**
 * Driver parameters that the JDBC URL Params field does not accept:
 * - `BROWSER` is a command that the driver starts on the machine that runs the connector.
 * - `ELICIT_FILE_PATH` is a directory of that machine from which the driver sends the files that
 *   the database asks for.
 * - `CODE_APPEND_FILE` is a file of that machine to which the driver writes.
 */
private val rejectedParameters = setOf("BROWSER", "ELICIT_FILE_PATH", "CODE_APPEND_FILE")

private const val LOGON_MECHANISM_PARAMETER = "LOGMECH"

/** With this logon mechanism the driver starts a browser command, also without `BROWSER`. */
private const val BROWSER_LOGON_MECHANISM = "BROWSER"

/**
 * Rejects the restricted JDBC URL params. Every other name and value is accepted.
 *
 * - A name in [rejectedParameters] is rejected.
 * - `LOGMECH=BROWSER` is rejected. Other values of `LOGMECH` are accepted.
 *
 * The driver matches parameter names and the logon mechanism without regard to letter case, so the
 * check does too.
 */
internal fun rejectRestrictedJdbcUrlParams(jdbcUrlParams: String) {
    for (pair in jdbcUrlParams.split("&")) {
        val name = pair.substringBefore("=").trim()
        val value = pair.substringAfter("=", "").trim()
        val isBrowserLogon =
            name.equals(LOGON_MECHANISM_PARAMETER, ignoreCase = true) &&
                value.equals(BROWSER_LOGON_MECHANISM, ignoreCase = true)
        if (name.uppercase() in rejectedParameters || isBrowserLogon) {
            throw ConfigErrorException(
                "The JDBC URL parameter '$name' is not supported. Remove it from JDBC URL Params.",
            )
        }
    }
}
