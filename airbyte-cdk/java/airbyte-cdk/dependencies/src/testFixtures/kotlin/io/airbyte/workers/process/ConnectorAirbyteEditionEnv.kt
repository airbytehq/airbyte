/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.workers.process

import io.airbyte.commons.features.EnvVariableFeatureFlags

fun connectorAirbyteEditionEnv(
    defaultEdition: String?,
    connectorEnv: Map<String, String> = emptyMap(),
    getEnv: (String) -> String? = System::getenv,
): Map<String, String> {
    val editionKey = EnvVariableFeatureFlags.AIRBYTE_EDITION
    val edition =
        getEnv("JOB_DEFAULT_ENV_" + editionKey)
            ?: defaultEdition?.takeUnless { it.isBlank() }
            ?: "COMMUNITY"
    return mapOf(editionKey to edition) + connectorEnv
}
