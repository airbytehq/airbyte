/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.clickhouse.write.load

import com.clickhouse.client.api.Client
import com.clickhouse.client.api.ClientConfigProperties
import com.clickhouse.client.api.ClientException
import com.clickhouse.client.api.DataTransferException
import com.clickhouse.client.api.data_formats.RowBinaryFormatWriter
import com.clickhouse.client.api.insert.InsertResponse
import com.clickhouse.client.api.insert.InsertSettings
import com.clickhouse.client.api.metadata.TableSchema
import com.clickhouse.client.api.query.GenericRecord
import com.clickhouse.data.ClickHouseFormat
import io.airbyte.cdk.load.data.AirbyteValue
import io.airbyte.cdk.load.data.ArrayValue
import io.airbyte.cdk.load.data.BooleanValue
import io.airbyte.cdk.load.data.DateValue
import io.airbyte.cdk.load.data.IntegerValue
import io.airbyte.cdk.load.data.NullValue
import io.airbyte.cdk.load.data.NumberValue
import io.airbyte.cdk.load.data.ObjectValue
import io.airbyte.cdk.load.data.StringValue
import io.airbyte.cdk.load.data.TimeWithTimezoneValue
import io.airbyte.cdk.load.data.TimeWithoutTimezoneValue
import io.airbyte.cdk.load.data.TimestampWithTimezoneValue
import io.airbyte.cdk.load.data.TimestampWithoutTimezoneValue
import io.airbyte.cdk.load.schema.model.TableName
import io.airbyte.cdk.load.util.serializeToString
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import io.mockk.mockk
import io.mockk.verify
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.math.BigDecimal
import java.net.ConnectException
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import javax.net.ssl.SSLException
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import org.apache.hc.core5.http.ConnectionClosedException
import org.apache.hc.core5.http.NoHttpResponseException
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

@ExtendWith(MockKExtension::class)
class BinaryRowInsertBufferTest {
    @MockK(relaxed = true) lateinit var schema: TableSchema

    @MockK lateinit var clickhouseClient: Client

    private val tableName =
        TableName(
            namespace = Fixtures.TEST_NAMESPACE,
            name = Fixtures.TEST_NAME,
        )

    private lateinit var buffer: BinaryRowInsertBuffer
    private lateinit var insertSettings: ClickhouseInsertSettings

    @BeforeEach
    fun setup() {
        every {
            clickhouseClient.getTableSchema(Fixtures.TEST_NAME, Fixtures.TEST_NAMESPACE)
        } returns schema
        stubServerVersion("22.2.2.1")
        insertSettings = ClickhouseInsertSettings(clickhouseClient)
        buffer = BinaryRowInsertBuffer(tableName, clickhouseClient, insertSettings)
    }

    private fun stubServerVersion(version: String) {
        val record = mockk<GenericRecord> { every { getString("version") } returns version }
        every { clickhouseClient.queryAll("SELECT version() AS version") } returns listOf(record)
    }

    @Test
    fun `initializes the ch row binary writer`() {
        verify { clickhouseClient.getTableSchema(Fixtures.TEST_NAME, Fixtures.TEST_NAMESPACE) }

        assertEquals(ClickHouseFormat.RowBinary, buffer.writer.format)
    }

    @ParameterizedTest
    @MethodSource("singleValueMatrix")
    fun `#accumulate writes and commits single value fields`(record: Map<String, AirbyteValue>) {
        val writer = mockk<RowBinaryFormatWriter>(relaxed = true)
        buffer.writer = writer

        buffer.accumulate(record)

        record.forEach {
            when (val abValue = it.value) {
                is NullValue -> verify { writer.setValue(it.key, null) }
                is BooleanValue -> verify { writer.setValue(it.key, abValue.value) }
                is IntegerValue -> verify { writer.setValue(it.key, abValue.value) }
                is NumberValue -> verify { writer.setValue(it.key, abValue.value) }
                is StringValue -> verify { writer.setValue(it.key, abValue.value) }
                is DateValue -> verify { writer.setValue(it.key, abValue.value) }
                is TimeWithTimezoneValue -> verify { writer.setValue(it.key, abValue.value) }
                is TimeWithoutTimezoneValue -> verify { writer.setValue(it.key, abValue.value) }
                is TimestampWithTimezoneValue -> verify { writer.setValue(it.key, abValue.value) }
                is TimestampWithoutTimezoneValue ->
                    verify { writer.setValue(it.key, abValue.value) }
                else -> {}
            }
        }

        verify { writer.commitRow() }
    }

    @ParameterizedTest
    @MethodSource("multiValueMatrix")
    fun `#accumulate serializes, writes and commits multi value fields`(
        record: Map<String, AirbyteValue>,
    ) {
        val writer = mockk<RowBinaryFormatWriter>(relaxed = true)
        buffer.writer = writer

        buffer.accumulate(record)

        record.forEach {
            when (val abValue = it.value) {
                is ObjectValue ->
                    verify { writer.setValue(it.key, abValue.values.serializeToString()) }
                is ArrayValue ->
                    verify { writer.setValue(it.key, abValue.values.serializeToString()) }
                else -> {}
            }
        }

        verify { writer.commitRow() }
    }

    @Test
    fun `flush inserts the internal buffer clickhouse`() = runTest {
        every {
            clickhouseClient.insert(
                any<String>(),
                any<InputStream>(),
                ClickHouseFormat.RowBinary,
                any(),
            )
        } returns CompletableFuture.completedFuture(mockk<InsertResponse>())

        val bufferedPayload = mockk<ByteArrayInputStream>()
        buffer.inner = mockk { every { toInputStream() } returns bufferedPayload }

        buffer.flush()

        verify {
            clickhouseClient.insert(
                "`${tableName.namespace}`.`${tableName.name}`",
                bufferedPayload,
                ClickHouseFormat.RowBinary,
                any<InsertSettings>(),
            )
        }
    }

    @Test
    fun `flush retries a broken pipe during the server version lookup`() = runTest {
        val record = mockk<GenericRecord> { every { getString("version") } returns "22.2.2.1" }
        every { clickhouseClient.queryAll("SELECT version() AS version") } throws
            ClientException("Failed to get query response", SocketException("Broken pipe")) andThen
            listOf(record)
        every {
            clickhouseClient.insert(
                any<String>(),
                any<InputStream>(),
                ClickHouseFormat.RowBinary,
                any(),
            )
        } returns CompletableFuture.completedFuture(mockk<InsertResponse>())

        buffer.flush()

        verify(exactly = 2) { clickhouseClient.queryAll("SELECT version() AS version") }
        verify(exactly = 1) {
            clickhouseClient.insert(
                any<String>(),
                any<InputStream>(),
                ClickHouseFormat.RowBinary,
                any(),
            )
        }
    }

    @Test
    fun `server version lookup runs off the calling thread`() = runTest {
        val callerThread = Thread.currentThread()
        val record = mockk<GenericRecord> { every { getString("version") } returns "22.2.2.1" }
        every { clickhouseClient.queryAll("SELECT version() AS version") } answers
            {
                assertNotSame(callerThread, Thread.currentThread())
                listOf(record)
            }

        insertSettings.forBatch()

        verify(exactly = 1) { clickhouseClient.queryAll("SELECT version() AS version") }
    }

    @ParameterizedTest
    @MethodSource("interruptedConnections")
    fun `flush retries a transport failure with the same token and payload`(cause: Exception) =
        runTest {
            val payload = byteArrayOf(1, 2, 3)
            buffer.inner.write(payload)
            val tokens = mutableListOf<UUID>()
            val response = mockk<InsertResponse>(relaxed = true)
            every {
                clickhouseClient.insert(
                    any<String>(),
                    any<InputStream>(),
                    ClickHouseFormat.RowBinary,
                    any(),
                )
            } answers
                {
                    val settings = arg<InsertSettings>(3)
                    assertNull(settings.getOption(ClientConfigProperties.RETRY_ON_FAILURE.key))
                    val tokenKey =
                        ClientConfigProperties.serverSetting("insert_deduplication_token")
                    tokens.add(UUID.fromString(settings.getOption(tokenKey) as String))
                    assertEquals(payload.toList(), arg<InputStream>(1).readAllBytes().toList())
                    if (tokens.size == 1) {
                        CompletableFuture.failedFuture(
                            DataTransferException("insert failed", cause),
                        )
                    } else {
                        CompletableFuture.completedFuture(response)
                    }
                }

            buffer.flush()

            assertEquals(listOf(tokens.first(), tokens.first()), tokens)
        }

    @Test
    fun `flush retries without a token on an older server and caches the version across buffers`() =
        runTest {
            stubServerVersion("21.8.10.19")
            val response = CompletableFuture.completedFuture(mockk<InsertResponse>())
            var attempts = 0
            every {
                clickhouseClient.insert(
                    any<String>(),
                    any<InputStream>(),
                    ClickHouseFormat.RowBinary,
                    any(),
                )
            } answers
                {
                    val settings = arg<InsertSettings>(3)
                    val tokenKey =
                        ClientConfigProperties.serverSetting("insert_deduplication_token")
                    assertNull(settings.getOption(tokenKey))
                    if (++attempts == 1) {
                        CompletableFuture.failedFuture(
                            DataTransferException("insert failed", SocketException("Broken pipe")),
                        )
                    } else {
                        response
                    }
                }

            buffer.flush()
            assertEquals(2, attempts)

            BinaryRowInsertBuffer(tableName, clickhouseClient, insertSettings).flush()
            assertEquals(3, attempts)
            verify(exactly = 1) { clickhouseClient.queryAll("SELECT version() AS version") }
        }

    @Test
    fun `flush does not retry a non-transport failure`() = runTest {
        val failure = IllegalArgumentException("invalid insert")
        every {
            clickhouseClient.insert(
                any<String>(),
                any<InputStream>(),
                ClickHouseFormat.RowBinary,
                any(),
            )
        } throws failure

        assertSame(failure, assertThrows<IllegalArgumentException> { buffer.flush() })

        verify(exactly = 1) {
            clickhouseClient.insert(
                any<String>(),
                any<InputStream>(),
                ClickHouseFormat.RowBinary,
                any(),
            )
        }
    }

    @ParameterizedTest
    @MethodSource("clientRetryFailures")
    fun `flush does not retry a failure handled by the client`(cause: Exception) = runTest {
        val failure = DataTransferException("insert failed after client retries", cause)
        every {
            clickhouseClient.insert(
                any<String>(),
                any<InputStream>(),
                ClickHouseFormat.RowBinary,
                any(),
            )
        } returns CompletableFuture.failedFuture(failure)

        assertSame(failure, assertThrows<DataTransferException> { buffer.flush() })

        verify(exactly = 1) {
            clickhouseClient.insert(
                any<String>(),
                any<InputStream>(),
                ClickHouseFormat.RowBinary,
                any(),
            )
        }
    }

    @Test
    fun `flush throws after three transport failures`() = runTest {
        val failure = DataTransferException("insert failed", SocketException("Connection reset"))
        every {
            clickhouseClient.insert(
                any<String>(),
                any<InputStream>(),
                ClickHouseFormat.RowBinary,
                any(),
            )
        } returns CompletableFuture.failedFuture(failure)

        assertSame(failure, assertThrows<DataTransferException> { buffer.flush() })

        verify(exactly = 3) {
            clickhouseClient.insert(
                any<String>(),
                any<InputStream>(),
                ClickHouseFormat.RowBinary,
                any(),
            )
        }
    }

    companion object {
        @JvmStatic
        fun interruptedConnections() =
            listOf(
                SocketException("Broken pipe"),
                ConnectionClosedException("Connection closed"),
                SSLException("Connection closed"),
            )

        @JvmStatic
        fun clientRetryFailures() =
            listOf(
                NoHttpResponseException("No response"),
                ConnectException("Connection refused"),
            )

        // these values wrap a `value` field
        @JvmStatic
        fun singleValueMatrix() =
            listOf(
                Arguments.of(
                    mapOf(
                        "field1" to Fixtures.booleanValue,
                        "field2" to Fixtures.integerValue,
                        "field3" to Fixtures.numberValue,
                        "field4" to Fixtures.stringValue,
                        "field5" to Fixtures.dateValue,
                        "field6" to Fixtures.timeWithTimezoneValue,
                        "field7" to Fixtures.timeWithoutTimezoneValue,
                        "field8" to Fixtures.timestampWithTimezoneValue,
                        "field9" to Fixtures.timestampWithoutTimezoneValue,
                        "field10" to Fixtures.nullValue,
                    ),
                ),
                Arguments.of(
                    mapOf(
                        "field1" to Fixtures.booleanValue,
                        "field2" to Fixtures.stringValue,
                        "field3" to Fixtures.timeWithTimezoneValue,
                        "field4" to Fixtures.timestampWithTimezoneValue,
                        "field5" to Fixtures.timestampWithoutTimezoneValue,
                    ),
                ),
                Arguments.of(
                    mapOf(
                        "field1" to Fixtures.booleanValue,
                        "field2" to Fixtures.integerValue,
                        "field3" to Fixtures.numberValue,
                        "field4" to Fixtures.stringValue,
                        "field5" to Fixtures.stringValue,
                        "field6" to Fixtures.stringValue,
                        "field7" to Fixtures.dateValue,
                        "field8" to Fixtures.nullValue,
                    ),
                ),
                Arguments.of(
                    mapOf(
                        "field1" to Fixtures.stringValue,
                        "field2" to Fixtures.stringValue,
                        "field3" to Fixtures.stringValue,
                        "field4" to Fixtures.stringValue,
                        "field5" to Fixtures.dateValue,
                    ),
                ),
            )

        // these values wrap a `values` field (note: differs from above)
        @JvmStatic
        fun multiValueMatrix() =
            listOf(
                Arguments.of(
                    mapOf(
                        "field1" to Fixtures.objectValue,
                        "field2" to Fixtures.arrayValue,
                    ),
                ),
                Arguments.of(
                    mapOf(
                        "field1" to Fixtures.arrayValue,
                        "field2" to Fixtures.objectValue,
                    ),
                ),
                Arguments.of(
                    mapOf(
                        "field1" to Fixtures.arrayValue,
                    ),
                ),
                Arguments.of(
                    mapOf(
                        "field1" to Fixtures.objectValue,
                    ),
                ),
            )
    }

    object Fixtures {
        const val TEST_NAMESPACE = "test_namespace_77"
        const val TEST_NAME = "test_name66"

        val booleanValue = BooleanValue(true)
        val integerValue = IntegerValue(99)
        val numberValue = NumberValue(BigDecimal.valueOf(1000))
        val stringValue = StringValue("test")
        val dateValue = DateValue("2025-06-16")
        val timeWithTimezoneValue = TimeWithTimezoneValue("15:41:36-07:00")
        val timeWithoutTimezoneValue = TimeWithoutTimezoneValue("15:41:36")
        val timestampWithTimezoneValue = TimestampWithTimezoneValue("2025-06-16T15:41:36-07:00")
        val timestampWithoutTimezoneValue = TimestampWithoutTimezoneValue("2025-06-16T15:41:36")
        val nullValue = NullValue
        val objectValue = ObjectValue(linkedMapOf("bool" to booleanValue, "str" to stringValue))
        val arrayValue = ArrayValue(listOf(integerValue, dateValue))
    }
}
