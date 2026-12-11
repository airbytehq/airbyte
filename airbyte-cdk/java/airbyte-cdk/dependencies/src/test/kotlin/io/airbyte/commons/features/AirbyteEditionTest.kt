/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */
package io.airbyte.commons.features

import org.junit.jupiter.api.Assertions.assertFalse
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
    @ValueSource(strings = [" ", "COMMUNITY", "OSS", "unknown"])
    fun treatsOtherEditionsAsNonCloud(edition: String?) {
        assertFalse(AirbyteEdition.isAirbyteCloud(edition))
    }
}
