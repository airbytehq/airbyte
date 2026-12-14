/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.destination.postgres.write.load

import io.airbyte.cdk.load.schema.model.TableName
import io.airbyte.integrations.destination.postgres.client.PostgresAirbyteClient
import io.airbyte.integrations.destination.postgres.encryption.EncryptedBytea
import io.airbyte.integrations.destination.postgres.spec.PostgresConfiguration
import io.mockk.every
import io.mockk.mockk
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class PostgresInsertBufferTest {
    private val client = mockk<PostgresAirbyteClient>()
    private val config =
        mockk<PostgresConfiguration> { every { legacyRawTablesOnly } returns false }

    private fun buffer() =
        PostgresInsertBuffer(TableName("public", "test"), listOf("email"), client, config, 1)

    @Test
    fun `BYTEA transport uses one hex encoding and temp file is private`() {
        val bytes = ByteArray(256) { it.toByte() }
        val value = EncryptedBytea.toCsvValue(bytes)
        assertEquals("\\x000102", value.value.take(8))
        val buffer = buffer()
        buffer.accumulate(mapOf("email" to value))
        val path = buffer.csvFilePath!!
        try {
            assertEquals(
                PosixFilePermissions.fromString("rw-------"),
                Files.getPosixFilePermissions(path),
            )
            assertEquals(value.value, Files.readString(path).trim())
        } finally {
            buffer.close()
        }
        assertFalse(Files.exists(path))
        assertNull(buffer.csvFilePath)
        assertThrows<IllegalArgumentException> { EncryptedBytea.toCsvValue(byteArrayOf()) }
    }

    @Test
    fun `COPY failure closes and deletes CSV without swallowing failure`() = runBlocking {
        val buffer = buffer()
        buffer.accumulate(
            mapOf("email" to EncryptedBytea.toCsvValue(byteArrayOf(0, 0xff.toByte()))),
        )
        val path = buffer.csvFilePath!!
        every { client.copyFromCsv(any(), any()) } throws
            IllegalStateException("synthetic COPY failure")
        assertThrows<IllegalStateException> { buffer.flush() }
        assertFalse(Files.exists(path))
        assertNull(buffer.csvFilePath)
        assertEquals(0, buffer.recordCount)
    }

    @Test
    fun `cancellation during COPY interrupts and removes CSV`() = runBlocking {
        val buffer = buffer()
        buffer.accumulate(mapOf("email" to EncryptedBytea.toCsvValue(byteArrayOf(1, 2))))
        val path = buffer.csvFilePath!!
        val entered = CountDownLatch(1)
        every { client.copyFromCsv(any(), any()) } answers
            {
                entered.countDown()
                Thread.sleep(30000)
            }
        val job = launch(Dispatchers.Default) { buffer.flush() }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            withTimeout(3000) { job.cancelAndJoin() }
        } finally {
            job.cancelAndJoin()
            buffer.close()
        }
        assertFalse(Files.exists(path))
    }
}
