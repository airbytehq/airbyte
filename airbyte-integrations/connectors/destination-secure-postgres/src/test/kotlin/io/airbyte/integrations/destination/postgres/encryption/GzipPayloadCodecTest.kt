/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class GzipPayloadCodecTest {
    @Test
    fun `large typed JSON shrinks and restores exactly`() {
        val payload =
            TypedFieldCodec().encode(
                """{"text":"${"repeated-text ".repeat(4096)}","n":12345678901234567890.1234567890,"flag":false,"nil":null}""",
                LogicalType.JSON,
            )
        val packed = GzipPayloadCodec().compress(payload)
        assertTrue(packed.size < payload.size / 10)
        GZIPInputStream(ByteArrayInputStream(packed)).use {
            assertArrayEquals(payload, it.readNBytes(payload.size + 1))
            assertEquals(-1, it.read())
        }
    }

    @Test
    fun `small payload is always gzip even when larger`() {
        val payload = TypedFieldCodec().encode("x", LogicalType.STRING)
        val packed = GzipPayloadCodec().compress(payload)
        assertTrue(packed.size > payload.size)
        assertEquals(0x1f.toByte(), packed[0])
        assertEquals(0x8b.toByte(), packed[1])
        GZIPInputStream(ByteArrayInputStream(packed)).use {
            assertArrayEquals(payload, it.readNBytes(payload.size + 1))
        }
    }

    @Test
    fun `compression validates input limits without disclosing source`() {
        val codec = GzipPayloadCodec(4)
        assertThrows<IllegalArgumentException> { GzipPayloadCodec(0) }
        assertThrows<PayloadCodecException> { codec.compress(byteArrayOf()) }
        val error =
            assertThrows<PayloadCodecException> { codec.compress("PRIVATE-CANARY".toByteArray()) }
        assertFalse(error.message!!.contains("PRIVATE-CANARY"))
        assertNull(error.cause)
        assertTrue(codec.compress(byteArrayOf(1, 2, 3, 4)).isNotEmpty())
    }
}
