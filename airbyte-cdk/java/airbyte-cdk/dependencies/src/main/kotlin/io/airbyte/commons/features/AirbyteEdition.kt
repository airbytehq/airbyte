/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.commons.features

import io.airbyte.commons.exceptions.ConfigErrorException

object AirbyteEdition {
    const val ENV_VAR = "AIRBYTE_EDITION"

    fun readEdition(): String? = readEdition(System::getenv)

    internal fun readEdition(getEnvironmentVariable: (String) -> String?): String? =
        getEnvironmentVariable(ENV_VAR)

    /** Requires an explicit Cloud or Community edition. */
    @JvmStatic fun isAirbyteCloud(): Boolean = isAirbyteCloud(readEdition())

    @JvmStatic
    fun isAirbyteCloud(edition: String?): Boolean =
        when (edition?.trim()?.uppercase()) {
            "CLOUD" -> true
            "COMMUNITY" -> false
            else ->
                throw ConfigErrorException(
                    "AIRBYTE_EDITION must be set to CLOUD or COMMUNITY by the platform. " +
                        "If you run the connector image manually, pass the appropriate value with Docker's -e option.",
                )
        }
}
