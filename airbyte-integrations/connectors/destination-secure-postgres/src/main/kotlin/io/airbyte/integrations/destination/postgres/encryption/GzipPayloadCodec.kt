/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.encryption

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream

/** Development contract: every encrypted typed payload is one gzip member, never raw Protobuf. */
class GzipPayloadCodec(private val maxPayloadBytes: Int = 16 * 1024 * 1024) {
    init {
        require(maxPayloadBytes > 0)
    }

    fun compress(payload: ByteArray): ByteArray {
        if (payload.isEmpty() || payload.size > maxPayloadBytes) invalid()
        try {
            val output = ByteArrayOutputStream()
            GZIPOutputStream(output).use { it.write(payload) }
            return output.toByteArray()
        } catch (_: IOException) {
            invalid()
        }
    }

    private fun invalid(): Nothing =
        throw PayloadCodecException("Invalid compressed payload")
}
