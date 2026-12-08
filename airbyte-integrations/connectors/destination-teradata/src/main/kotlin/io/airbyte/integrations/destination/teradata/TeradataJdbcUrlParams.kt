/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.teradata

import io.airbyte.commons.exceptions.ConfigErrorException

/**
 * The driver parameter that the JDBC URL Params field does not accept: its value is a command that
 * the driver starts on the machine that runs the connector.
 */
private const val REJECTED_PARAMETER = "BROWSER"

/**
 * Rejects the `BROWSER` parameter in JDBC URL params. Every other name is accepted.
 *
 * The driver matches parameter names without regard to letter case, so the check does too.
 */
internal fun rejectRestrictedJdbcUrlParams(jdbcUrlParams: String) {
    for (pair in jdbcUrlParams.split("&")) {
        val name = pair.substringBefore("=").trim()
        if (name.equals(REJECTED_PARAMETER, ignoreCase = true)) {
            throw ConfigErrorException(
                "The JDBC URL parameter '$name' is not supported. Remove it from JDBC URL Params.",
            )
        }
    }
}
