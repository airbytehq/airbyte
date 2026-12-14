/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.s3_encrypted

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog
import io.airbyte.protocol.models.v0.ConfiguredAirbyteStream
import io.airbyte.protocol.models.v0.DestinationSyncMode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class EncryptedS3CatalogTest {
    private fun stream() = ConfiguredAirbyteStream().withIncludeFiles(true)
        .withDestinationSyncMode(DestinationSyncMode.APPEND)
    private fun normalize(s: ConfiguredAirbyteStream) =
        normalizeAppendCatalog(ConfiguredAirbyteCatalog().withStreams(listOf(s)))

    @Test fun `older platform append without generations is accepted`() {
        val s = stream()
        normalize(s)
        assertEquals(0L, s.generationId)
        assertEquals(0L, s.minimumGenerationId)
        assertEquals(0L, s.syncId)
    }
    @Test fun `existing append identity is preserved`() {
        val s = stream().withGenerationId(7L).withMinimumGenerationId(0L).withSyncId(35L)
        normalize(s)
        assertEquals(7L, s.generationId)
        assertEquals(35L, s.syncId)
    }
    @Test fun `refresh and partial generation context are rejected`() {
        assertThrows(ConfigErrorException::class.java) {
            normalize(stream().withGenerationId(7L).withMinimumGenerationId(7L))
        }
        assertThrows(ConfigErrorException::class.java) { normalize(stream().withGenerationId(7L)) }
        assertThrows(ConfigErrorException::class.java) { normalize(stream().withMinimumGenerationId(0L)) }
    }
    @Test fun `overwrite and record only catalogs are rejected`() {
        assertThrows(ConfigErrorException::class.java) { normalize(stream().withDestinationSyncMode(DestinationSyncMode.OVERWRITE)) }
        assertThrows(ConfigErrorException::class.java) { normalize(stream().withIncludeFiles(false)) }
    }
}
