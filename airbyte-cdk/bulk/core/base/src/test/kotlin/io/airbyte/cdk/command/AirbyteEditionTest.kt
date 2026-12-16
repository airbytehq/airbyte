/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.command

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullAndEmptySource
import org.junit.jupiter.params.provider.ValueSource

class AirbyteEditionTest {
    @ParameterizedTest
    @ValueSource(strings = ["CLOUD", "cloud", " cLoUd "])
    fun recognizesCloud(edition: String) {
        assertTrue(AirbyteEdition.isAirbyteCloud(edition))
        assertTrue(
            FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in
                FeatureFlag.active(mapOf("AIRBYTE_EDITION" to edition)),
        )
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = [" ", "COMMUNITY", "OSS", "unknown"])
    fun treatsOtherEditionsAsNonCloud(edition: String?) {
        assertFalse(AirbyteEdition.isAirbyteCloud(edition))
        val environment = if (edition == null) emptyMap() else mapOf("AIRBYTE_EDITION" to edition)
        assertFalse(FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in FeatureFlag.active(environment))
    }

    @Test
    fun ignoresLegacyDeploymentMode() {
        assertFalse(
            FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in
                FeatureFlag.active(mapOf("DEPLOYMENT_MODE" to "CLOUD")),
        )
    }
}
