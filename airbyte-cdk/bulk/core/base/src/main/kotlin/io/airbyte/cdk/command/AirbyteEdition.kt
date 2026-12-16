/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.command

import io.airbyte.cdk.SystemErrorException

object AirbyteEdition {
    /** Requires an explicit Cloud or Community edition. */
    @JvmStatic
    fun isAirbyteCloud(): Boolean = isAirbyteCloud(readEdition())

    fun readEdition(): String? = System.getenv(FeatureFlag.EnvVar.AIRBYTE_EDITION.name)

    @JvmStatic
    fun isAirbyteCloud(edition: String?): Boolean =
        when (edition?.trim()?.uppercase()) {
            "CLOUD" -> true
            "COMMUNITY" -> false
            else ->
                throw SystemErrorException(
                    "AIRBYTE_EDITION must be set to CLOUD or COMMUNITY by the platform. " +
                        "If you run the connector image manually, pass the appropriate value with Docker's -e option.",
                )
        }
}
