/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.commons.features

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal class EnvVariableFeatureFlagsTest {
    @Test
    fun readsAndTrimsAirbyteEdition() {
        val featureFlags = EnvVariableFeatureFlags { key ->
            assertEquals("AIRBYTE_EDITION", key)
            " cLoUd "
        }

        assertEquals("cLoUd", featureFlags.deploymentMode())
    }

    @Test
    fun defaultsToEmptyWhenEditionIsUnset() {
        assertEquals("", EnvVariableFeatureFlags { null }.deploymentMode())
    }
}
