/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.command

object AirbyteEdition {
    /** Only Cloud selects Cloud behavior; missing or other values use OSS behavior. */
    @JvmStatic fun isAirbyteCloud(): Boolean = isAirbyteCloud(readEdition())

    fun readEdition(): String? = System.getenv(FeatureFlag.EnvVar.AIRBYTE_EDITION.name)

    @JvmStatic
    fun isAirbyteCloud(edition: String?): Boolean =
        "CLOUD".equals(edition?.trim(), ignoreCase = true)
}
