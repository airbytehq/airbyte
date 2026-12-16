/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.cdk.command

import io.airbyte.cdk.SystemErrorException
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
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
    @ValueSource(strings = [" ", "OSS", "unknown"])
    fun rejectsInvalidEdition(edition: String?) {
        val failure =
            assertThrows(SystemErrorException::class.java) {
                AirbyteEdition.isAirbyteCloud(edition)
            }
        assertTrue(
            failure.message.orEmpty().contains("AIRBYTE_EDITION must be set to CLOUD or COMMUNITY"),
        )
        val environment = if (edition == null) emptyMap() else mapOf("AIRBYTE_EDITION" to edition)
        assertThrows(SystemErrorException::class.java) { FeatureFlag.active(environment) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["COMMUNITY", " cOmMuNiTy "])
    fun recognizesCommunity(edition: String) {
        assertFalse(AirbyteEdition.isAirbyteCloud(edition))
        assertFalse(
            FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in
                FeatureFlag.active(mapOf("AIRBYTE_EDITION" to edition)),
        )
    }

    @Test
    fun ignoresLegacyDeploymentMode() {
        assertFalse(
            FeatureFlag.AIRBYTE_CLOUD_DEPLOYMENT in
                FeatureFlag.active(
                    mapOf("AIRBYTE_EDITION" to "COMMUNITY", "DEPLOYMENT_MODE" to "CLOUD"),
                ),
        )
        assertThrows(SystemErrorException::class.java) {
            FeatureFlag.active(mapOf("DEPLOYMENT_MODE" to "CLOUD"))
        }
    }
}
