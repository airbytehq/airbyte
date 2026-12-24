/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integrations.source.mssql

import com.fasterxml.jackson.databind.node.ObjectNode
import io.airbyte.cdk.StreamIdentifier
import io.airbyte.cdk.discover.DataOrMetaField
import io.airbyte.cdk.discover.EmittedField
import io.airbyte.cdk.discover.MetaField
import io.airbyte.cdk.jdbc.IntFieldType
import io.airbyte.cdk.output.sockets.FieldValueEncoder
import io.airbyte.cdk.output.sockets.NativeRecordPayload
import io.airbyte.cdk.output.sockets.toJson
import io.airbyte.cdk.output.sockets.toProtobuf
import io.airbyte.cdk.read.ConfiguredSyncMode
import io.airbyte.cdk.read.Stream
import io.airbyte.cdk.util.Jsons
import io.airbyte.protocol.models.v0.StreamDescriptor
import io.airbyte.protocol.protobuf.AirbyteRecordMessage.AirbyteRecordMessageProtobuf
import io.airbyte.protocol.protobuf.AirbyteRecordMessage.AirbyteValueProtobuf
import jakarta.inject.Provider
import java.time.OffsetDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** The meta fields of [MsSqlSourceOperations] depend on the replication method. */
class MsSqlSourceOperationsMetaFieldTest {

    private val snapshotVersions = MsSqlServerSnapshotVersions()

    private fun operations(method: IncrementalConfigurationSpecification) =
        MsSqlSourceOperations(
            Provider {
                MsSqlServerSourceConfigurationFactory()
                    .make(
                        MsSqlServerSourceConfigurationSpecification().apply {
                            host = "localhost"
                            database = "master"
                            username = "sa"
                            password = "Password123!"
                            setIncrementalValue(method)
                        },
                    )
            },
            snapshotVersions,
        )

    private fun MsSqlSourceOperations.json(): ObjectNode =
        Jsons.objectNode().also { decorateRecordData(TIMESTAMP, null, stream, it) }

    private fun MsSqlSourceOperations.payload(): NativeRecordPayload =
        mutableMapOf<String, FieldValueEncoder<*>>().also {
            decorateRecordData(TIMESTAMP, null, stream, it)
        }

    @ParameterizedTest
    // Beyond 32 bits, beyond the integers a double can hold, and the largest version.
    @ValueSource(longs = [0, 2_147_483_648, 9_007_199_254_740_993, Long.MAX_VALUE])
    fun testChangeTracking(version: Long) {
        val operations: MsSqlSourceOperations = operations(ChangeTracking())
        snapshotVersions[stream.id] = version

        assertEquals("_ab_cdc_cursor", operations.globalCursor.id)
        assertEquals(
            setOf("_ab_cdc_cursor", "_ab_cdc_updated_at", "_ab_cdc_deleted_at"),
            operations.globalMetaFields.map { it.id }.toSet(),
        )
        val expected: ObjectNode =
            Jsons.readTree(
                """{
                "_ab_cdc_cursor":$version,
                "_ab_cdc_updated_at":"2026-01-02T03:04:05.123456Z",
                "_ab_cdc_deleted_at":null
                }""",
            ) as ObjectNode
        assertEquals(expected.toString(), operations.json().toString())
        assertEquals(expected.toString(), operations.payload().toJson().toString())

        // The layout which the destination expects: every column, sorted by name.
        val schema: Set<DataOrMetaField> = stream.schema + operations.globalMetaFields
        val builder = AirbyteRecordMessageProtobuf.newBuilder()
        repeat(schema.size) { builder.addData(AirbyteValueProtobuf.newBuilder().setString("?")) }
        operations.payload().toProtobuf(schema, builder, AirbyteValueProtobuf.newBuilder())
        assertEquals(version, builder.getData(0).integer)
        assertTrue(builder.getData(1).hasNull())
        assertEquals("2026-01-02T03:04:05.123456Z", builder.getData(2).string)
        assertEquals("?", builder.getData(3).string)
    }

    @Test
    fun testChangeTrackingNeverEmitsAMissingOrInvalidCursor() {
        val operations: MsSqlSourceOperations = operations(ChangeTracking())
        assertThrows(IllegalStateException::class.java) { operations.json() }
        assertThrows(IllegalStateException::class.java) { operations.payload() }
        assertThrows(IllegalStateException::class.java) { snapshotVersions[stream.id] = -1L }
    }

    @Test
    fun testOtherMethodsAreUnaffected() {
        snapshotVersions[stream.id] = 7L
        for (operations in
            listOf(operations(UserDefinedCursor()), operations(Cdc()), MsSqlSourceOperations())) {
            assertEquals("_ab_cdc_cursor", operations.globalCursor.id)
            assertEquals(
                listOf(
                    "_ab_cdc_updated_at",
                    "_ab_cdc_deleted_at",
                    "_ab_cdc_cursor",
                    "_ab_cdc_event_serial_no",
                    "_ab_cdc_lsn",
                ),
                operations.globalMetaFields.map(MetaField::id),
            )
            val expected =
                """{"_ab_cdc_updated_at":"2026-01-02T03:04:05.123456Z","_ab_cdc_lsn":null}"""
            assertEquals(expected, operations.json().toString())
            assertEquals(expected, operations.payload().toJson().toString())
        }
    }

    companion object {
        val TIMESTAMP: OffsetDateTime = OffsetDateTime.parse("2026-01-02T03:04:05.123456Z")
        val stream =
            Stream(
                StreamIdentifier.from(StreamDescriptor().withNamespace("dbo").withName("t")),
                setOf(EmittedField("id", IntFieldType)),
                ConfiguredSyncMode.INCREMENTAL,
                configuredPrimaryKey = null,
                MsSqlSourceOperations.MsSqlServerCdcMetaFields.CDC_CURSOR,
            )
    }
}
