/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.commons.features

import io.airbyte.commons.exceptions.ConfigErrorException
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullAndEmptySource
import org.junit.jupiter.params.provider.ValueSource

internal class AirbyteEditionTest {
    @ParameterizedTest
    @ValueSource(strings = ["CLOUD", "cloud", " cLoUd "])
    fun recognizesCloud(edition: String) {
        assertTrue(AirbyteEdition.isAirbyteCloud(edition))
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = [" ", "OSS", "unknown"])
    fun rejectsInvalidEdition(edition: String?) {
        val failure =
            assertThrows(ConfigErrorException::class.java) {
                AirbyteEdition.isAirbyteCloud(edition)
            }
        assertTrue(
            failure.message.orEmpty().contains("AIRBYTE_EDITION must be set to CLOUD or COMMUNITY"),
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["COMMUNITY", " cOmMuNiTy "])
    fun recognizesCommunity(edition: String) {
        assertFalse(AirbyteEdition.isAirbyteCloud(edition))
    }
}
