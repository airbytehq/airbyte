/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.commons.features

object AirbyteEdition {
    const val ENV_VAR = "AIRBYTE_EDITION"

    fun readEdition(): String? = readEdition(System::getenv)

    internal fun readEdition(getEnvironmentVariable: (String) -> String?): String? =
        getEnvironmentVariable(ENV_VAR)

    @JvmStatic fun isAirbyteCloud(): Boolean = isAirbyteCloud(readEdition())

    @JvmStatic
    fun isAirbyteCloud(edition: String?): Boolean =
        "CLOUD".equals(edition?.trim(), ignoreCase = true)
}
