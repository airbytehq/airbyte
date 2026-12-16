/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.workers.process

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal class ConnectorAirbyteEditionEnvTest {
    @Test
    fun `supplies Community to test containers when the fixture edition is absent`() {
        assertEquals(
            mapOf("AIRBYTE_EDITION" to "COMMUNITY"),
            connectorAirbyteEditionEnv("") { null },
        )
    }

    @Test
    fun `falls back to the fixture edition when no prefixed override is set`() {
        assertEquals(
            mapOf("AIRBYTE_EDITION" to "CLOUD"),
            connectorAirbyteEditionEnv("CLOUD") { null },
        )
    }

    @Test
    fun `prefixed override takes precedence over the fixture edition`() {
        val env = mapOf("JOB_DEFAULT_ENV_AIRBYTE_EDITION" to "COMMUNITY")
        assertEquals(
            mapOf("AIRBYTE_EDITION" to "COMMUNITY"),
            connectorAirbyteEditionEnv("CLOUD", getEnv = env::get),
        )
    }

    @Test
    fun `explicit connector environment takes precedence over the prefixed override`() {
        val env = mapOf("JOB_DEFAULT_ENV_AIRBYTE_EDITION" to "COMMUNITY")
        val connectorEnv = mapOf("AIRBYTE_EDITION" to "CLOUD", "OTHER_KEY" to "value")
        assertEquals(connectorEnv, connectorAirbyteEditionEnv("OSS", connectorEnv, env::get))
    }
}
